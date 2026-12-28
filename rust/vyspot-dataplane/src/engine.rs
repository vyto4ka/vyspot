use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

use serde::{Deserialize, Deserializer, Serialize};
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::{mpsc, watch, Notify};
use tokio::task::JoinHandle;

use crate::dns_hijack::{inspect_dot_853, DnsHijacker, DotCheckResult, DNS_PORT};
use crate::fallback_server::{FallbackEgressMode, FallbackServerHandle};
use crate::icmp_handler::{
    check_mtu_and_build_ptb, handle_icmp_packet, IPPROTO_ICMP, IPPROTO_ICMPV6,
};
use crate::socks5_upstream::Socks5Config;
use crate::stats::{DataplaneStats, SharedStats};
use crate::tcp_relay::{is_tcp_packet, TcpRelayStack, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6};
use crate::tun_device::{AsyncTunFd, MAX_BATCH_PACKETS};
use crate::udp_nat::{parse_udp_packet, UdpEgressBackend, UdpNatManager, UdpNatMode};

fn deserialize_net_handle<'de, D>(deserializer: D) -> Result<u64, D::Error>
where
    D: Deserializer<'de>,
{
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum SignedOrUnsigned {
        U(u64),
        I(i64),
    }

    match SignedOrUnsigned::deserialize(deserializer)? {
        SignedOrUnsigned::U(v) => Ok(v),
        SignedOrUnsigned::I(v) => Ok(v as u64),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DataplaneConfig {
    pub tun_fd: i32,
    pub mtu: u16,
    pub ipv6_enabled: bool,
    pub upstream_mode: String,
    #[serde(deserialize_with = "deserialize_net_handle")]
    pub vpn_net_handle: u64,
    pub dns_target: String,
    pub block_dot_853: bool,
    pub udp_nat_mode: String,
    pub egress_gate_open: bool,
    pub socks5_addr: String,
    pub socks5_user: String,
    pub socks5_pass: String,
    pub fallback_enabled: bool,
    pub fallback_listen_addr: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UpstreamMode {
    Vpn,
    Socks5,
    FallbackOnly,
}

impl UpstreamMode {
    pub fn parse(s: &str) -> Result<Self, String> {
        match s {
            "vpn" => Ok(Self::Vpn),
            "socks5" => Ok(Self::Socks5),
            "fallback_only" => Ok(Self::FallbackOnly),
            other => Err(format!("invalid upstreamMode: {other}")),
        }
    }
}

pub fn parse_dns_socket_addr(raw: &str) -> Result<SocketAddr, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(SocketAddr::new(
            IpAddr::V4(Ipv4Addr::new(172, 19, 0, 2)),
            DNS_PORT,
        ));
    }
    if let Ok(sa) = trimmed.parse::<SocketAddr>() {
        return Ok(sa);
    }
    if let Ok(ip) = trimmed.parse::<IpAddr>() {
        return Ok(SocketAddr::new(ip, DNS_PORT));
    }
    Err(format!("invalid dnsTarget address: {trimmed}"))
}

pub struct DataplaneEngine {
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    dns_target: Arc<RwLock<SocketAddr>>,
    epoch: AtomicU64,
    epoch_tx: watch::Sender<u64>,
    shutdown_tx: watch::Sender<bool>,
    reactor_notify: Arc<Notify>,
    stats: Arc<SharedStats>,
    fallback_local_addr: Option<SocketAddr>,
    fallback_handle: Mutex<Option<FallbackServerHandle>>,
    reactor_task: Mutex<Option<JoinHandle<()>>>,
    runtime: Mutex<Option<Runtime>>,
}

impl DataplaneEngine {
    pub fn start(config: DataplaneConfig) -> Result<Self, String> {
        let upstream_mode = UpstreamMode::parse(&config.upstream_mode)?;
        let udp_nat_mode = UdpNatMode::parse(&config.udp_nat_mode)?;
        let mtu = config.mtu.clamp(1280, 1500);
        let dns_addr = parse_dns_socket_addr(&config.dns_target)?;

        if upstream_mode != UpstreamMode::FallbackOnly && config.tun_fd < 0 {
            return Err("tunFd must be >= 0 when upstreamMode != fallback_only".to_string());
        }

        let socks5_cfg = if upstream_mode == UpstreamMode::Socks5
            || (upstream_mode == UpstreamMode::FallbackOnly
                && config.vpn_net_handle == 0
                && !config.socks5_addr.trim().is_empty())
        {
            let server_addr: SocketAddr = config
                .socks5_addr
                .trim()
                .parse()
                .map_err(|e| format!("invalid socks5Addr '{}': {e}", config.socks5_addr))?;
            Some(Socks5Config {
                server_addr,
                username: config.socks5_user.clone(),
                password: config.socks5_pass.clone(),
            })
        } else {
            None
        };

        let should_run_fallback =
            config.fallback_enabled || upstream_mode == UpstreamMode::FallbackOnly;
        let fallback_listen: Option<SocketAddr> = if should_run_fallback {
            Some(
                config
                    .fallback_listen_addr
                    .trim()
                    .parse()
                    .map_err(|e| {
                        format!(
                            "invalid fallbackListenAddr '{}': {e}",
                            config.fallback_listen_addr
                        )
                    })?,
            )
        } else {
            None
        };

        let runtime = RuntimeBuilder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .thread_name("vyspot-dp")
            .build()
            .map_err(|e| format!("failed to build tokio runtime: {e}"))?;

        let egress_gate = Arc::new(AtomicBool::new(config.egress_gate_open));
        let vpn_net_handle = Arc::new(AtomicU64::new(config.vpn_net_handle));
        let dns_target = Arc::new(RwLock::new(dns_addr));
        let (epoch_tx, epoch_rx) = watch::channel(1u64);
        let (shutdown_tx, shutdown_rx) = watch::channel(false);
        let reactor_notify = Arc::new(Notify::new());
        let stats = SharedStats::new();

        let mut fallback_handle: Option<FallbackServerHandle> = None;
        let mut fallback_local_addr: Option<SocketAddr> = None;

        if let Some(listen_addr) = fallback_listen {
            let fb_mode = match &socks5_cfg {
                Some(cfg) => FallbackEgressMode::Socks5Chain(cfg.clone()),
                None => FallbackEgressMode::BoundNetwork,
            };
            let fb_dns = Arc::clone(&dns_target);
            let fb_gate = Arc::clone(&egress_gate);
            let fb_handle = Arc::clone(&vpn_net_handle);
            let fb_epoch = epoch_rx.clone();
            let fb_stats = Arc::clone(&stats);

            let started = block_on_runtime(&runtime, async move {
                FallbackServerHandle::start(
                    listen_addr,
                    fb_mode,
                    fb_dns,
                    fb_gate,
                    fb_handle,
                    fb_epoch,
                    fb_stats,
                )
                .await
            })
            .map_err(|e| format!("failed to start fallback server on {listen_addr}: {e}"));

            match started {
                Ok(h) => {
                    fallback_local_addr = Some(h.local_addr());
                    fallback_handle = Some(h);
                }
                Err(err_msg) => {
                    shutdown_runtime_safely(Some(runtime));
                    return Err(err_msg);
                }
            }
        }

        let reactor_task = if upstream_mode != UpstreamMode::FallbackOnly {
            let backend = match (&upstream_mode, &socks5_cfg) {
                (UpstreamMode::Socks5, Some(cfg)) => UdpEgressBackend::Socks5(cfg.clone()),
                _ => UdpEgressBackend::Vpn,
            };

            let tun_fd = config.tun_fd;
            let ipv6_enabled = config.ipv6_enabled;
            let block_dot_853 = config.block_dot_853;
            let r_gate = Arc::clone(&egress_gate);
            let r_net_handle = Arc::clone(&vpn_net_handle);
            let r_dns = Arc::clone(&dns_target);
            let r_epoch = epoch_rx.clone();
            let r_shutdown = shutdown_rx.clone();
            let r_notify = Arc::clone(&reactor_notify);
            let r_stats = Arc::clone(&stats);

            let tun_res = block_on_runtime(&runtime, async move { AsyncTunFd::from_raw_fd(tun_fd) });
            let async_tun = match tun_res {
                Ok(t) => t,
                Err(e) => {
                    if let Some(fb) = fallback_handle.take() {
                        block_on_runtime(&runtime, fb.stop());
                    }
                    shutdown_runtime_safely(Some(runtime));
                    return Err(format!("failed to wrap tunFd {tun_fd} in AsyncFd: {e}"));
                }
            };

            let handle = runtime.spawn(run_tun_reactor(
                async_tun,
                mtu,
                ipv6_enabled,
                block_dot_853,
                udp_nat_mode,
                backend,
                r_dns,
                r_gate,
                r_net_handle,
                r_epoch,
                r_shutdown,
                r_notify,
                r_stats,
            ));
            Some(handle)
        } else {
            None
        };

        Ok(Self {
            egress_gate,
            vpn_net_handle,
            dns_target,
            epoch: AtomicU64::new(1),
            epoch_tx,
            shutdown_tx,
            reactor_notify,
            stats,
            fallback_local_addr,
            fallback_handle: Mutex::new(fallback_handle),
            reactor_task: Mutex::new(reactor_task),
            runtime: Mutex::new(Some(runtime)),
        })
    }

    pub fn update_upstream(
        &self,
        new_vpn_net_handle: u64,
        new_dns_target: &str,
        gate_open: bool,
    ) -> Result<(), String> {
        let parsed_dns = parse_dns_socket_addr(new_dns_target)?;
        if let Ok(mut guard) = self.dns_target.write() {
            *guard = parsed_dns;
        } else {
            return Err("dns_target lock poisoned".to_string());
        }

        let prev_gate = self.egress_gate.swap(gate_open, Ordering::AcqRel);
        let prev_handle = self
            .vpn_net_handle
            .swap(new_vpn_net_handle, Ordering::AcqRel);

        if prev_handle != new_vpn_net_handle || (prev_gate && !gate_open) {
            let next_epoch = self.epoch.fetch_add(1, Ordering::AcqRel) + 1;
            let _ = self.epoch_tx.send(next_epoch);
        }
        self.reactor_notify.notify_one();
        Ok(())
    }

    pub fn stats_snapshot(&self) -> DataplaneStats {
        self.stats.snapshot()
    }

    pub fn stats_json(&self) -> String {
        serde_json::to_string(&self.stats.snapshot()).unwrap_or_else(|_| {
            r#"{"rxBytes":0,"txBytes":0,"activeTcp":0,"activeUdp":0,"droppedGatePackets":0,"fallbackRunning":false,"lastError":"stats serialization error"}"#.to_string()
        })
    }

    pub fn fallback_local_addr(&self) -> Option<SocketAddr> {
        self.fallback_local_addr
    }

    pub fn stop(&self) {
        let _ = self.shutdown_tx.send(true);
        self.reactor_notify.notify_one();

        let fb = self
            .fallback_handle
            .lock()
            .ok()
            .and_then(|mut g| g.take());
        let reactor = self.reactor_task.lock().ok().and_then(|mut g| g.take());
        let rt = self.runtime.lock().ok().and_then(|mut g| g.take());

        if let Some(runtime) = rt {
            let _ = std::thread::spawn(move || {
                runtime.block_on(async move {
                    if let Some(fb_handle) = fb {
                        fb_handle.stop().await;
                    }
                    if let Some(task) = reactor {
                        let _ = tokio::time::timeout(Duration::from_secs(2), task).await;
                    }
                });
                runtime.shutdown_timeout(Duration::from_secs(2));
            })
            .join();
        }
    }
}

impl Drop for DataplaneEngine {
    fn drop(&mut self) {
        self.stop();
    }
}

fn block_on_runtime<F>(runtime: &Runtime, fut: F) -> F::Output
where
    F: std::future::Future + Send,
    F::Output: Send,
{
    if tokio::runtime::Handle::try_current().is_ok() {
        std::thread::scope(|s| {
            s.spawn(|| runtime.block_on(fut))
                .join()
                .expect("runtime init thread panicked")
        })
    } else {
        runtime.block_on(fut)
    }
}

fn shutdown_runtime_safely(rt: Option<Runtime>) {
    if let Some(runtime) = rt {
        let _ = std::thread::spawn(move || {
            runtime.shutdown_timeout(Duration::from_secs(1));
        })
        .join();
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_tun_reactor(
    tun: AsyncTunFd,
    mtu: u16,
    ipv6_enabled: bool,
    block_dot_853: bool,
    udp_nat_mode: UdpNatMode,
    backend: UdpEgressBackend,
    dns_target: Arc<RwLock<SocketAddr>>,
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    mut epoch_rx: watch::Receiver<u64>,
    mut shutdown_rx: watch::Receiver<bool>,
    reactor_notify: Arc<Notify>,
    stats: Arc<SharedStats>,
) {
    let (tun_tx, mut tun_rx) = mpsc::channel::<Vec<u8>>(1024);

    let dns_hijacker = DnsHijacker::new(
        Arc::clone(&dns_target),
        backend.clone(),
        Arc::clone(&egress_gate),
        Arc::clone(&vpn_net_handle),
        epoch_rx.clone(),
        tun_tx.clone(),
        Arc::clone(&stats),
    );

    let udp_nat = UdpNatManager::new(
        udp_nat_mode,
        backend.clone(),
        Arc::clone(&egress_gate),
        Arc::clone(&vpn_net_handle),
        epoch_rx.clone(),
        tun_tx,
        Arc::clone(&stats),
    );

    let mut tcp_stack = TcpRelayStack::new(
        mtu,
        ipv6_enabled,
        backend,
        Arc::clone(&dns_hijacker),
        Arc::clone(&egress_gate),
        Arc::clone(&vpn_net_handle),
        epoch_rx.clone(),
        Arc::clone(&reactor_notify),
        Arc::clone(&stats),
    );

    let mut rx_batch: Vec<Vec<u8>> = Vec::with_capacity(MAX_BATCH_PACKETS);
    let mut read_scratch = vec![0u8; 65536];
    let mut out_pkts: Vec<Vec<u8>> = Vec::with_capacity(MAX_BATCH_PACKETS * 2);
    let mut sweep_interval = tokio::time::interval(Duration::from_secs(5));
    sweep_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        let poll_wait = tcp_stack
            .poll_delay()
            .unwrap_or(Duration::from_millis(500))
            .min(Duration::from_millis(500));

        tokio::select! {
            biased;

            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
            }

            changed = epoch_rx.changed() => {
                if changed.is_err() {
                    break;
                }
                udp_nat.clear_all().await;
                out_pkts.clear();
                tcp_stack.drive_and_collect_tx(&mut out_pkts);
                for pkt in out_pkts.drain(..) {
                    if tun.write_packet(&pkt).await.is_err() {
                        break;
                    }
                }
            }

            batch_res = tun.read_batch(&mut rx_batch, &mut read_scratch) => {
                let count = match batch_res {
                    Ok(c) => c,
                    Err(e) => {
                        stats.set_last_error(format!("tunFd read stopped: {e}"));
                        break;
                    }
                };
                if count == 0 {
                    continue;
                }

                out_pkts.clear();
                let gate_open = egress_gate.load(Ordering::Acquire);

                for pkt in rx_batch.drain(..) {
                    if pkt.is_empty() {
                        continue;
                    }
                    let version = pkt[0] >> 4;
                    if version != 4 && version != 6 {
                        continue;
                    }
                    if version == 6 && !ipv6_enabled {
                        continue;
                    }

                    if !gate_open {
                        stats.inc_dropped_gate();
                        continue;
                    }

                    if let Some(ptb) =
                        check_mtu_and_build_ptb(&pkt, mtu, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6)
                    {
                        out_pkts.push(ptb);
                        continue;
                    }

                    let proto = if version == 4 {
                        if pkt.len() < 20 {
                            continue;
                        }
                        pkt[9]
                    } else {
                        if pkt.len() < 40 {
                            continue;
                        }
                        pkt[6]
                    };

                    if proto == IPPROTO_ICMP || proto == IPPROTO_ICMPV6 {
                        if let Some(reply) = handle_icmp_packet(&pkt, gate_open, &stats) {
                            out_pkts.push(reply);
                        }
                        continue;
                    }

                    match inspect_dot_853(&pkt, block_dot_853) {
                        DotCheckResult::DropPacket => continue,
                        DotCheckResult::RejectWithPacket(rst) => {
                            out_pkts.push(rst);
                            continue;
                        }
                        DotCheckResult::Pass => {}
                    }

                    if let Some(udp) = parse_udp_packet(&pkt) {
                        if udp.dst.port() == DNS_PORT {
                            dns_hijacker.handle_udp_dns_query(udp.src, udp.dst, udp.payload);
                        } else {
                            udp_nat.handle_outbound(udp.src, udp.dst, udp.payload).await;
                        }
                        continue;
                    }

                    if is_tcp_packet(&pkt) {
                        tcp_stack.ingest_tcp_packet(pkt);
                    }
                }

                tcp_stack.drive_and_collect_tx(&mut out_pkts);
                for out_pkt in out_pkts.drain(..) {
                    if let Err(e) = tun.write_packet(&out_pkt).await {
                        stats.set_last_error(format!("tunFd write failed: {e}"));
                        break;
                    }
                }
            }

            Some(first_rev_pkt) = tun_rx.recv() => {
                if let Err(e) = tun.write_packet(&first_rev_pkt).await {
                    stats.set_last_error(format!("tunFd reverse write failed: {e}"));
                    break;
                }
                for _ in 1..MAX_BATCH_PACKETS {
                    match tun_rx.try_recv() {
                        Ok(pkt) => {
                            if tun.write_packet(&pkt).await.is_err() {
                                break;
                            }
                        }
                        Err(_) => break,
                    }
                }
            }

            _ = reactor_notify.notified() => {
                out_pkts.clear();
                tcp_stack.drive_and_collect_tx(&mut out_pkts);
                for out_pkt in out_pkts.drain(..) {
                    if tun.write_packet(&out_pkt).await.is_err() {
                        break;
                    }
                }
            }

            _ = tokio::time::sleep(poll_wait) => {
                out_pkts.clear();
                tcp_stack.drive_and_collect_tx(&mut out_pkts);
                for out_pkt in out_pkts.drain(..) {
                    if tun.write_packet(&out_pkt).await.is_err() {
                        break;
                    }
                }
            }

            _ = sweep_interval.tick() => {
                udp_nat.sweep_expired().await;
            }
        }
    }

    udp_nat.clear_all().await;
    out_pkts.clear();
    tcp_stack.abort_all(&mut out_pkts);
    for pkt in out_pkts {
        let _ = tun.write_packet(&pkt).await;
    }
}
