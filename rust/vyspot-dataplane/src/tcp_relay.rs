use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use smoltcp::iface::{Config, Interface, SocketHandle, SocketSet};
use smoltcp::socket::tcp::{Socket as TcpSocket, SocketBuffer, State as TcpState};
use smoltcp::time::{Duration as SmolDuration, Instant as SmolInstant};
use smoltcp::wire::{HardwareAddress, IpAddress, IpCidr};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::{mpsc, watch, Notify};
use tokio::task::JoinHandle;

use crate::dns_hijack::{DnsHijacker, DNS_PORT};
use crate::egress_android::{connect_bound_tcp, normalize_packet_hop_limit, NORMALIZED_HOP_LIMIT};
use crate::icmp_handler::{transport_checksum_ipv4, transport_checksum_ipv6, IPPROTO_TCP};
use crate::socks5_upstream::{connect_tcp as socks5_connect_tcp, Socks5Target};
use crate::stats::{ActiveTcpGuard, SharedStats};
use crate::tun_device::SmolTunDevice;
use crate::udp_nat::UdpEgressBackend;

pub const TUN_ROUTER_IPV4: Ipv4Addr = Ipv4Addr::new(192, 0, 2, 1);
pub const TUN_ROUTER_IPV6: Ipv6Addr = Ipv6Addr::new(0x2001, 0x0db8, 1, 0, 0, 0, 0, 1);

const TCP_SOCKET_BUF_SIZE: usize = 65536;
const RELAY_CHUNK_SIZE: usize = 16384;
const RELAY_CHANNEL_CAPACITY: usize = 4;
const MAX_TCP_SESSIONS: usize = 1024;
const TCP_SYN_TIMEOUT: Duration = Duration::from_secs(15);
const TCP_IDLE_TIMEOUT: Duration = Duration::from_secs(300);

/// Clamps the TCP `MSS` option in transit `SYN` and `SYN-ACK` packets to:
/// - `mtu - 40` for IPv4 (e.g. `1360` at `MTU=1400`)
/// - `mtu - 60` for IPv6 (e.g. `1340` at `MTU=1400`)
///
/// Recomputes the TCP checksum and returns `true` if MSS was modified.
pub fn clamp_tcp_mss(packet: &mut [u8], mtu: u16) -> bool {
    if packet.is_empty() {
        return false;
    }

    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            if ihl < 20 || packet.len() < ihl + 24 || packet[9] != IPPROTO_TCP {
                return false;
            }
            let frag = u16::from_be_bytes([packet[6], packet[7]]);
            if (frag & 0x1fff) != 0 {
                return false;
            }
            let total_len = usize::from(u16::from_be_bytes([packet[2], packet[3]]));
            if total_len < ihl + 24 || total_len > packet.len() {
                return false;
            }
            let src_ip = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
            let dst_ip = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
            let target_mss = mtu.saturating_sub(40).max(536);

            let tcp = &mut packet[ihl..total_len];
            if rewrite_tcp_segment_mss(tcp, target_mss) {
                tcp[16] = 0;
                tcp[17] = 0;
                let csum = transport_checksum_ipv4(src_ip, dst_ip, IPPROTO_TCP, tcp);
                tcp[16..18].copy_from_slice(&csum.to_be_bytes());
                true
            } else {
                false
            }
        }
        6 => {
            if packet.len() < 64 || packet[6] != IPPROTO_TCP {
                return false;
            }
            let payload_len = usize::from(u16::from_be_bytes([packet[4], packet[5]]));
            let total_len = 40 + payload_len;
            if payload_len < 24 || total_len > packet.len() {
                return false;
            }
            let oct_src: [u8; 16] = match packet[8..24].try_into() {
                Ok(v) => v,
                Err(_) => return false,
            };
            let oct_dst: [u8; 16] = match packet[24..40].try_into() {
                Ok(v) => v,
                Err(_) => return false,
            };
            let src_ip = Ipv6Addr::from(oct_src);
            let dst_ip = Ipv6Addr::from(oct_dst);
            let target_mss = mtu.saturating_sub(60).max(1220);

            let tcp = &mut packet[40..total_len];
            if rewrite_tcp_segment_mss(tcp, target_mss) {
                tcp[16] = 0;
                tcp[17] = 0;
                let csum = transport_checksum_ipv6(src_ip, dst_ip, IPPROTO_TCP, tcp);
                tcp[16..18].copy_from_slice(&csum.to_be_bytes());
                true
            } else {
                false
            }
        }
        _ => false,
    }
}

fn rewrite_tcp_segment_mss(tcp: &mut [u8], target_mss: u16) -> bool {
    if tcp.len() < 24 {
        return false;
    }
    let flags = tcp[13];
    // Must have SYN bit set (matches SYN and SYN-ACK)
    if (flags & 0x02) == 0 {
        return false;
    }
    let data_offset = ((tcp[12] >> 4) as usize) * 4;
    if data_offset <= 20 || data_offset > tcp.len() {
        return false;
    }

    let mut pos = 20usize;
    while pos < data_offset {
        let kind = tcp[pos];
        if kind == 0 {
            break;
        }
        if kind == 1 {
            pos += 1;
            continue;
        }
        if pos + 1 >= data_offset {
            break;
        }
        let opt_len = usize::from(tcp[pos + 1]);
        if opt_len < 2 || pos + opt_len > data_offset {
            break;
        }
        if kind == 2 && opt_len == 4 {
            let current_mss = u16::from_be_bytes([tcp[pos + 2], tcp[pos + 3]]);
            if current_mss > target_mss {
                tcp[pos + 2..pos + 4].copy_from_slice(&target_mss.to_be_bytes());
                return true;
            }
            return false;
        }
        pos += opt_len;
    }
    false
}

pub fn is_tcp_packet(packet: &[u8]) -> bool {
    if packet.is_empty() {
        return false;
    }
    match packet[0] >> 4 {
        4 => packet.len() >= 40 && packet[9] == IPPROTO_TCP,
        6 => packet.len() >= 60 && packet[6] == IPPROTO_TCP,
        _ => false,
    }
}

fn inspect_initial_tcp_syn(packet: &[u8], ipv6_enabled: bool) -> Option<(SocketAddr, SocketAddr)> {
    if packet.is_empty() {
        return None;
    }
    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            let frag = u16::from_be_bytes([packet.get(6).copied()?, packet.get(7).copied()?]);
            if ihl < 20
                || (frag & 0x1fff) != 0
                || packet.len() < ihl + 20
                || packet[9] != IPPROTO_TCP
            {
                return None;
            }
            let src_ip = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
            let dst_ip = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
            if src_ip.is_unspecified()
                || src_ip.is_multicast()
                || src_ip.is_broadcast()
                || dst_ip.is_unspecified()
                || dst_ip.is_multicast()
                || dst_ip.is_broadcast()
            {
                return None;
            }
            let tcp = &packet[ihl..];
            let flags = tcp[13];
            // SYN set, ACK/RST/FIN clear
            if (flags & 0x17) != 0x02 {
                return None;
            }
            let src_port = u16::from_be_bytes([tcp[0], tcp[1]]);
            let dst_port = u16::from_be_bytes([tcp[2], tcp[3]]);
            if src_port == 0 || dst_port == 0 {
                return None;
            }
            Some((
                SocketAddr::new(IpAddr::V4(src_ip), src_port),
                SocketAddr::new(IpAddr::V4(dst_ip), dst_port),
            ))
        }
        6 if ipv6_enabled => {
            if packet.len() < 60 || packet[6] != IPPROTO_TCP {
                return None;
            }
            let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).ok()?);
            let dst_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[24..40]).ok()?);
            if src_ip.is_unspecified()
                || src_ip.is_multicast()
                || dst_ip.is_unspecified()
                || dst_ip.is_multicast()
            {
                return None;
            }
            let tcp = &packet[40..];
            let flags = tcp[13];
            if (flags & 0x17) != 0x02 {
                return None;
            }
            let src_port = u16::from_be_bytes([tcp[0], tcp[1]]);
            let dst_port = u16::from_be_bytes([tcp[2], tcp[3]]);
            if src_port == 0 || dst_port == 0 {
                return None;
            }
            Some((
                SocketAddr::new(IpAddr::V6(src_ip), src_port),
                SocketAddr::new(IpAddr::V6(dst_ip), dst_port),
            ))
        }
        _ => None,
    }
}

fn to_smol_ip(ip: IpAddr) -> IpAddress {
    match ip {
        IpAddr::V4(v4) => IpAddress::Ipv4(v4),
        IpAddr::V6(v6) => IpAddress::Ipv6(v6),
    }
}

enum UpstreamMsg {
    Data(Vec<u8>),
    Eof,
    Reset,
}

struct TcpSession {
    client_addr: SocketAddr,
    target_addr: SocketAddr,
    epoch: u64,
    created_at: Instant,
    last_activity: Instant,
    handshake_done: bool,
    client_eof_sent: bool,
    upstream_eof: bool,
    upstream_closed: bool,
    pending_to_client: Vec<u8>,
    pending_offset: usize,
    to_upstream_tx: Option<mpsc::Sender<Vec<u8>>>,
    from_upstream_rx: mpsc::Receiver<UpstreamMsg>,
    upstream_task: JoinHandle<()>,
    _tcp_guard: ActiveTcpGuard,
}

impl Drop for TcpSession {
    fn drop(&mut self) {
        self.upstream_task.abort();
    }
}

pub struct TcpRelayStack {
    mtu: u16,
    ipv6_enabled: bool,
    start_instant: Instant,
    device: SmolTunDevice,
    iface: Interface,
    sockets: SocketSet<'static>,
    sessions: HashMap<SocketHandle, TcpSession>,
    tuple_index: HashMap<(SocketAddr, SocketAddr), SocketHandle>,
    backend: UdpEgressBackend,
    dns_hijacker: Arc<DnsHijacker>,
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    epoch_rx: watch::Receiver<u64>,
    reactor_notify: Arc<Notify>,
    stats: Arc<SharedStats>,
    recv_scratch: Vec<u8>,
}

impl TcpRelayStack {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        mtu: u16,
        ipv6_enabled: bool,
        backend: UdpEgressBackend,
        dns_hijacker: Arc<DnsHijacker>,
        egress_gate: Arc<AtomicBool>,
        vpn_net_handle: Arc<AtomicU64>,
        epoch_rx: watch::Receiver<u64>,
        reactor_notify: Arc<Notify>,
        stats: Arc<SharedStats>,
    ) -> Self {
        let mut device = SmolTunDevice::new(mtu);
        let mut cfg = Config::new(HardwareAddress::Ip);
        cfg.random_seed = 0x5659_5350_4f54_2026;

        let mut iface = Interface::new(cfg, &mut device, SmolInstant::from_millis(0));
        iface.set_any_ip(true);
        iface.update_ip_addrs(|addrs| {
            let _ = addrs.push(IpCidr::new(IpAddress::Ipv4(TUN_ROUTER_IPV4), 30));
            if ipv6_enabled {
                let _ = addrs.push(IpCidr::new(IpAddress::Ipv6(TUN_ROUTER_IPV6), 64));
            }
        });
        let _ = iface.routes_mut().add_default_ipv4_route(TUN_ROUTER_IPV4);
        if ipv6_enabled {
            let _ = iface.routes_mut().add_default_ipv6_route(TUN_ROUTER_IPV6);
        }

        Self {
            mtu,
            ipv6_enabled,
            start_instant: Instant::now(),
            device,
            iface,
            sockets: SocketSet::new(Vec::new()),
            sessions: HashMap::new(),
            tuple_index: HashMap::new(),
            backend,
            dns_hijacker,
            egress_gate,
            vpn_net_handle,
            epoch_rx,
            reactor_notify,
            stats,
            recv_scratch: vec![0u8; RELAY_CHUNK_SIZE],
        }
    }

    #[inline]
    fn smol_now(&self) -> SmolInstant {
        SmolInstant::from_millis(self.start_instant.elapsed().as_millis() as i64)
    }

    /// Processes a single incoming client TCP packet: clamps MSS, allocates a dynamic AnyIP
    /// listening socket on initial SYN if needed, and feeds the packet into `smoltcp`.
    pub fn ingest_tcp_packet(&mut self, mut packet: Vec<u8>) {
        if !self.ipv6_enabled && !packet.is_empty() && (packet[0] >> 4) == 6 {
            return;
        }

        clamp_tcp_mss(&mut packet, self.mtu);

        if let Some((client_addr, target_addr)) =
            inspect_initial_tcp_syn(&packet, self.ipv6_enabled)
        {
            if !self.tuple_index.contains_key(&(client_addr, target_addr))
                && self.sessions.len() < MAX_TCP_SESSIONS
            {
                self.create_listening_session(client_addr, target_addr);
            }
        }

        let now = self.smol_now();
        self.device.push_rx(packet);
        let _ = self
            .iface
            .poll_ingress_single(now, &mut self.device, &mut self.sockets);
    }

    fn create_listening_session(&mut self, client_addr: SocketAddr, target_addr: SocketAddr) {
        let rx_buf = SocketBuffer::new(vec![0u8; TCP_SOCKET_BUF_SIZE]);
        let tx_buf = SocketBuffer::new(vec![0u8; TCP_SOCKET_BUF_SIZE]);
        let mut sock = TcpSocket::new(rx_buf, tx_buf);
        sock.set_hop_limit(Some(NORMALIZED_HOP_LIMIT));
        sock.set_nagle_enabled(false);
        sock.set_ack_delay(None);
        sock.set_timeout(Some(SmolDuration::from_secs(300)));
        sock.set_keep_alive(Some(SmolDuration::from_secs(60)));

        if sock
            .listen((to_smol_ip(target_addr.ip()), target_addr.port()))
            .is_err()
        {
            return;
        }

        let handle = self.sockets.add(sock);
        let epoch = *self.epoch_rx.borrow();
        let (to_up_tx, to_up_rx) = mpsc::channel::<Vec<u8>>(RELAY_CHANNEL_CAPACITY);
        let (from_up_tx, from_up_rx) = mpsc::channel::<UpstreamMsg>(RELAY_CHANNEL_CAPACITY);

        let upstream_task = self.spawn_upstream_worker(target_addr, epoch, to_up_rx, from_up_tx);

        let now = Instant::now();
        let session = TcpSession {
            client_addr,
            target_addr,
            epoch,
            created_at: now,
            last_activity: now,
            handshake_done: false,
            client_eof_sent: false,
            upstream_eof: false,
            upstream_closed: false,
            pending_to_client: Vec::new(),
            pending_offset: 0,
            to_upstream_tx: Some(to_up_tx),
            from_upstream_rx: from_up_rx,
            upstream_task,
            _tcp_guard: self.stats.track_tcp(),
        };

        self.tuple_index.insert((client_addr, target_addr), handle);
        self.sessions.insert(handle, session);
    }

    fn spawn_upstream_worker(
        &self,
        target_addr: SocketAddr,
        session_epoch: u64,
        mut to_up_rx: mpsc::Receiver<Vec<u8>>,
        from_up_tx: mpsc::Sender<UpstreamMsg>,
    ) -> JoinHandle<()> {
        let backend = self.backend.clone();
        let dns_hijacker = Arc::clone(&self.dns_hijacker);
        let egress_gate = Arc::clone(&self.egress_gate);
        let vpn_net_handle = Arc::clone(&self.vpn_net_handle);
        let mut epoch_rx = self.epoch_rx.clone();
        let notify = Arc::clone(&self.reactor_notify);
        let stats = Arc::clone(&self.stats);

        tokio::spawn(async move {
            if !egress_gate.load(Ordering::Acquire) {
                stats.inc_dropped_gate();
                let _ = from_up_tx.send(UpstreamMsg::Reset).await;
                notify.notify_one();
                return;
            }

            let connect_res = if target_addr.port() == DNS_PORT {
                dns_hijacker.connect_tcp_dns().await
            } else {
                let net_handle = vpn_net_handle.load(Ordering::Acquire);
                match &backend {
                    UdpEgressBackend::Vpn => connect_bound_tcp(target_addr, net_handle).await,
                    UdpEgressBackend::Socks5(cfg) => {
                        socks5_connect_tcp(cfg, &Socks5Target::Addr(target_addr), net_handle).await
                    }
                }
            };

            let stream = match connect_res {
                Ok(s) => s,
                Err(e) => {
                    stats.set_last_error(format!(
                        "TCP upstream connect to {target_addr} failed: {e}"
                    ));
                    let _ = from_up_tx.send(UpstreamMsg::Reset).await;
                    notify.notify_one();
                    return;
                }
            };

            let (mut reader, mut writer) = stream.into_split();

            let writer_task = tokio::spawn(async move {
                while let Some(chunk) = to_up_rx.recv().await {
                    if writer.write_all(&chunk).await.is_err() {
                        return Err(());
                    }
                }
                let _ = writer.shutdown().await;
                Ok(())
            });

            let mut read_buf = vec![0u8; RELAY_CHUNK_SIZE];
            loop {
                tokio::select! {
                    biased;
                    changed = epoch_rx.changed() => {
                        if changed.is_err() || *epoch_rx.borrow() != session_epoch {
                            let _ = from_up_tx.send(UpstreamMsg::Reset).await;
                            notify.notify_one();
                            break;
                        }
                    }
                    res = reader.read(&mut read_buf) => {
                        match res {
                            Ok(0) => {
                                let _ = from_up_tx.send(UpstreamMsg::Eof).await;
                                notify.notify_one();
                                break;
                            }
                            Ok(n) => {
                                if !egress_gate.load(Ordering::Acquire) {
                                    stats.inc_dropped_gate();
                                    let _ = from_up_tx.send(UpstreamMsg::Reset).await;
                                    notify.notify_one();
                                    break;
                                }
                                if from_up_tx.send(UpstreamMsg::Data(read_buf[..n].to_vec())).await.is_err() {
                                    break;
                                }
                                notify.notify_one();
                            }
                            Err(_) => {
                                let _ = from_up_tx.send(UpstreamMsg::Reset).await;
                                notify.notify_one();
                                break;
                            }
                        }
                    }
                }
            }

            let _ = tokio::time::timeout(Duration::from_secs(5), writer_task).await;
        })
    }

    /// Pumps bidirectional TCP buffers with window backpressure, runs `smoltcp` egress,
    /// applies MSS clamping + `TTL/HLIM = 64` normalization to outgoing packets, and cleans up closed sockets.
    pub fn drive_and_collect_tx(&mut self, out_packets: &mut Vec<Vec<u8>>) {
        let now = Instant::now();
        let gate_open = self.egress_gate.load(Ordering::Acquire);
        let current_epoch = *self.epoch_rx.borrow();

        for (&handle, session) in &mut self.sessions {
            let sock = self.sockets.get_mut::<TcpSocket>(handle);

            if !gate_open || session.epoch != current_epoch {
                sock.abort();
                continue;
            }

            if !session.handshake_done
                && matches!(
                    sock.state(),
                    TcpState::Established
                        | TcpState::CloseWait
                        | TcpState::FinWait1
                        | TcpState::FinWait2
                )
            {
                session.handshake_done = true;
                session.last_activity = now;
            }

            // Timeouts
            if !session.handshake_done && now.duration_since(session.created_at) >= TCP_SYN_TIMEOUT
            {
                sock.abort();
                continue;
            }
            if now.duration_since(session.last_activity) >= TCP_IDLE_TIMEOUT {
                sock.abort();
                continue;
            }

            // 1. Client -> Upstream (bounded channel backpressure)
            while sock.can_recv() {
                let mut closed_channel = false;
                let mut stalled = false;
                if let Some(tx) = &session.to_upstream_tx {
                    match tx.try_reserve() {
                        Ok(permit) => match sock.recv_slice(&mut self.recv_scratch) {
                            Ok(n) if n > 0 => {
                                self.stats.add_tx_bytes(n as u64);
                                session.last_activity = now;
                                permit.send(self.recv_scratch[..n].to_vec());
                            }
                            _ => stalled = true,
                        },
                        Err(mpsc::error::TrySendError::Full(_)) => {
                            // Upstream TCP write buffer is full: keep bytes in smoltcp RX buffer
                            // so smoltcp shrinks/zeros the advertised TCP window to the client.
                            stalled = true;
                        }
                        Err(mpsc::error::TrySendError::Closed(_)) => {
                            closed_channel = true;
                        }
                    }
                } else {
                    break;
                }
                if closed_channel {
                    session.to_upstream_tx = None;
                    break;
                }
                if stalled {
                    break;
                }
            }

            if session.handshake_done && !session.client_eof_sent && !sock.may_recv() {
                session.to_upstream_tx = None;
                session.client_eof_sent = true;
            }

            // 2. Upstream -> Client (drain pending slice first, then pop channel)
            let mut reset_requested = false;
            loop {
                if session.pending_offset < session.pending_to_client.len() {
                    if !sock.can_send() {
                        break;
                    }
                    match sock.send_slice(&session.pending_to_client[session.pending_offset..]) {
                        Ok(written) if written > 0 => {
                            session.pending_offset += written;
                            session.last_activity = now;
                            self.stats.add_rx_bytes(written as u64);
                            if session.pending_offset >= session.pending_to_client.len() {
                                session.pending_to_client.clear();
                                session.pending_offset = 0;
                            } else {
                                break;
                            }
                        }
                        _ => break,
                    }
                }

                if session.upstream_eof {
                    if !session.upstream_closed && sock.may_send() {
                        sock.close();
                        session.upstream_closed = true;
                    }
                    break;
                }

                match session.from_upstream_rx.try_recv() {
                    Ok(UpstreamMsg::Data(chunk)) => {
                        session.pending_to_client = chunk;
                        session.pending_offset = 0;
                    }
                    Ok(UpstreamMsg::Eof) => {
                        session.upstream_eof = true;
                        if !session.upstream_closed && sock.may_send() {
                            sock.close();
                            session.upstream_closed = true;
                        }
                        break;
                    }
                    Ok(UpstreamMsg::Reset) => {
                        reset_requested = true;
                        break;
                    }
                    Err(mpsc::error::TryRecvError::Empty) => break,
                    Err(mpsc::error::TryRecvError::Disconnected) => {
                        session.upstream_eof = true;
                        if !session.upstream_closed && sock.may_send() {
                            sock.close();
                            session.upstream_closed = true;
                        }
                        break;
                    }
                }
            }

            if reset_requested {
                sock.abort();
            }
        }

        // Run smoltcp egress so queued segments, ACKs, FINs, and pending RSTs are emitted.
        let smol_now = self.smol_now();
        let _ = self
            .iface
            .poll_egress(smol_now, &mut self.device, &mut self.sockets);

        while let Some(mut pkt) = self.device.pop_tx() {
            clamp_tcp_mss(&mut pkt, self.mtu);
            normalize_packet_hop_limit(&mut pkt);
            out_packets.push(pkt);
        }

        // Garbage-collect sockets that have fully transitioned to Closed (after RST dispatch)
        // or completed TimeWait.
        let mut to_remove = Vec::new();
        for &handle in self.sessions.keys() {
            let sock = self.sockets.get::<TcpSocket>(handle);
            if sock.state() == TcpState::Closed && sock.local_endpoint().is_none() {
                to_remove.push(handle);
            } else if sock.state() == TcpState::Listen {
                // Listening socket that did not match a valid SYN in ingest_tcp_packet
                to_remove.push(handle);
            }
        }

        for handle in to_remove {
            if let Some(sess) = self.sessions.remove(&handle) {
                self.tuple_index
                    .remove(&(sess.client_addr, sess.target_addr));
            }
            self.sockets.remove(handle);
        }
    }

    pub fn poll_delay(&mut self) -> Option<Duration> {
        if self.device.has_tx() {
            return Some(Duration::ZERO);
        }
        let smol_now = self.smol_now();
        self.iface
            .poll_delay(smol_now, &self.sockets)
            .map(|d| Duration::from_micros(d.total_micros()))
    }

    pub fn abort_all(&mut self, out_packets: &mut Vec<Vec<u8>>) {
        for &handle in self.sessions.keys() {
            let sock = self.sockets.get_mut::<TcpSocket>(handle);
            sock.abort();
        }
        let smol_now = self.smol_now();
        let _ = self
            .iface
            .poll_egress(smol_now, &mut self.device, &mut self.sockets);
        while let Some(mut pkt) = self.device.pop_tx() {
            normalize_packet_hop_limit(&mut pkt);
            out_packets.push(pkt);
        }
        for (handle, _) in self.sessions.drain() {
            self.sockets.remove(handle);
        }
        self.tuple_index.clear();
    }
}
