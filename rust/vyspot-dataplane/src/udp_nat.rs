use std::collections::{BTreeMap, HashMap};
use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use tokio::net::UdpSocket;
use tokio::sync::{mpsc, watch, Mutex};
use tokio::task::JoinHandle;

use crate::egress_android::{create_bound_udp, NORMALIZED_HOP_LIMIT};
use crate::icmp_handler::{
    internet_checksum, transport_checksum_ipv4, transport_checksum_ipv6, IPPROTO_UDP,
};
use crate::socks5_upstream::{Socks5Config, UdpAssociateSession};
use crate::stats::SharedStats;

pub const MAX_UDP_SESSIONS: usize = 4096;
pub const UDP_ONE_WAY_TIMEOUT: Duration = Duration::from_secs(12);
pub const UDP_BIDIRECTIONAL_TIMEOUT: Duration = Duration::from_secs(90);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UdpNatMode {
    Eim,
    PerDst,
}

impl UdpNatMode {
    pub fn parse(s: &str) -> Result<Self, String> {
        match s {
            "eim" => Ok(Self::Eim),
            "per_dst" => Ok(Self::PerDst),
            other => Err(format!("invalid udpNatMode: {other}")),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum NatKey {
    Eim { client: SocketAddr },
    PerDst { client: SocketAddr, dst: SocketAddr },
}

impl NatKey {
    pub fn new(mode: UdpNatMode, client: SocketAddr, dst: SocketAddr) -> Self {
        match mode {
            UdpNatMode::Eim => Self::Eim { client },
            UdpNatMode::PerDst => Self::PerDst { client, dst },
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct ParsedUdpPacket<'a> {
    pub src: SocketAddr,
    pub dst: SocketAddr,
    pub payload: &'a [u8],
}

pub fn parse_udp_packet(packet: &[u8]) -> Option<ParsedUdpPacket<'_>> {
    if packet.is_empty() {
        return None;
    }
    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            if ihl < 20 || packet.len() < ihl + 8 || packet[9] != IPPROTO_UDP {
                return None;
            }
            // Ignore non-first or fragmented IPv4 datagrams without UDP header
            let frag_field = u16::from_be_bytes([packet[6], packet[7]]);
            if (frag_field & 0x1fff) != 0 {
                return None;
            }
            let total_len = usize::from(u16::from_be_bytes([packet[2], packet[3]]));
            if total_len < ihl + 8 || total_len > packet.len() {
                return None;
            }
            let src_ip = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
            let dst_ip = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
            let udp = &packet[ihl..total_len];
            let src_port = u16::from_be_bytes([udp[0], udp[1]]);
            let dst_port = u16::from_be_bytes([udp[2], udp[3]]);
            let udp_len = usize::from(u16::from_be_bytes([udp[4], udp[5]]));
            if udp_len < 8 || udp_len > udp.len() {
                return None;
            }
            Some(ParsedUdpPacket {
                src: SocketAddr::new(IpAddr::V4(src_ip), src_port),
                dst: SocketAddr::new(IpAddr::V4(dst_ip), dst_port),
                payload: &udp[8..udp_len],
            })
        }
        6 => {
            if packet.len() < 48 || packet[6] != IPPROTO_UDP {
                return None;
            }
            let payload_len = usize::from(u16::from_be_bytes([packet[4], packet[5]]));
            let total_len = 40 + payload_len;
            if payload_len < 8 || total_len > packet.len() {
                return None;
            }
            let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).ok()?);
            let dst_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[24..40]).ok()?);
            let udp = &packet[40..total_len];
            let src_port = u16::from_be_bytes([udp[0], udp[1]]);
            let dst_port = u16::from_be_bytes([udp[2], udp[3]]);
            let udp_len = usize::from(u16::from_be_bytes([udp[4], udp[5]]));
            if udp_len < 8 || udp_len > udp.len() {
                return None;
            }
            Some(ParsedUdpPacket {
                src: SocketAddr::new(IpAddr::V6(src_ip), src_port),
                dst: SocketAddr::new(IpAddr::V6(dst_ip), dst_port),
                payload: &udp[8..udp_len],
            })
        }
        _ => None,
    }
}

/// Builds a complete IPv4 or IPv6 + UDP packet with `TTL/HLIM = 64` and valid checksums.
pub fn build_udp_ip_packet(src: SocketAddr, dst: SocketAddr, payload: &[u8]) -> Option<Vec<u8>> {
    match (src, dst) {
        (SocketAddr::V4(src_v4), SocketAddr::V4(dst_v4)) => {
            let udp_len = 8usize.checked_add(payload.len())?;
            let total_len = 20usize.checked_add(udp_len)?;
            if total_len > u16::MAX as usize {
                return None;
            }

            let mut pkt = vec![0u8; total_len];
            pkt[0] = 0x45;
            pkt[2..4].copy_from_slice(&(total_len as u16).to_be_bytes());
            pkt[8] = NORMALIZED_HOP_LIMIT;
            pkt[9] = IPPROTO_UDP;
            pkt[12..16].copy_from_slice(&src_v4.ip().octets());
            pkt[16..20].copy_from_slice(&dst_v4.ip().octets());
            let ip_csum = internet_checksum(&[&pkt[..20]]);
            pkt[10..12].copy_from_slice(&ip_csum.to_be_bytes());

            pkt[20..22].copy_from_slice(&src_v4.port().to_be_bytes());
            pkt[22..24].copy_from_slice(&dst_v4.port().to_be_bytes());
            pkt[24..26].copy_from_slice(&(udp_len as u16).to_be_bytes());
            pkt[28..total_len].copy_from_slice(payload);

            let mut udp_csum =
                transport_checksum_ipv4(*src_v4.ip(), *dst_v4.ip(), IPPROTO_UDP, &pkt[20..]);
            if udp_csum == 0 {
                udp_csum = 0xffff;
            }
            pkt[26..28].copy_from_slice(&udp_csum.to_be_bytes());
            Some(pkt)
        }
        (SocketAddr::V6(src_v6), SocketAddr::V6(dst_v6)) => {
            let udp_len = 8usize.checked_add(payload.len())?;
            if udp_len > u16::MAX as usize {
                return None;
            }
            let total_len = 40 + udp_len;

            let mut pkt = vec![0u8; total_len];
            pkt[0] = 0x60;
            pkt[4..6].copy_from_slice(&(udp_len as u16).to_be_bytes());
            pkt[6] = IPPROTO_UDP;
            pkt[7] = NORMALIZED_HOP_LIMIT;
            pkt[8..24].copy_from_slice(&src_v6.ip().octets());
            pkt[24..40].copy_from_slice(&dst_v6.ip().octets());

            pkt[40..42].copy_from_slice(&src_v6.port().to_be_bytes());
            pkt[42..44].copy_from_slice(&dst_v6.port().to_be_bytes());
            pkt[44..46].copy_from_slice(&(udp_len as u16).to_be_bytes());
            pkt[48..total_len].copy_from_slice(payload);

            let mut udp_csum =
                transport_checksum_ipv6(*src_v6.ip(), *dst_v6.ip(), IPPROTO_UDP, &pkt[40..]);
            if udp_csum == 0 {
                udp_csum = 0xffff;
            }
            pkt[46..48].copy_from_slice(&udp_csum.to_be_bytes());
            Some(pkt)
        }
        _ => None,
    }
}

pub struct NatTracker {
    pub last_seen_ms: AtomicU64,
    pub bidirectional: AtomicBool,
    pub epoch: u64,
}

impl NatTracker {
    pub fn new(now_ms: u64, epoch: u64) -> Arc<Self> {
        Arc::new(Self {
            last_seen_ms: AtomicU64::new(now_ms),
            bidirectional: AtomicBool::new(false),
            epoch,
        })
    }

    pub fn touch_outbound(&self, now_ms: u64) {
        self.last_seen_ms.store(now_ms, Ordering::Relaxed);
    }

    pub fn touch_inbound(&self, now_ms: u64) {
        self.bidirectional.store(true, Ordering::Relaxed);
        self.last_seen_ms.store(now_ms, Ordering::Relaxed);
    }

    pub fn is_expired(&self, now_ms: u64) -> bool {
        let last = self.last_seen_ms.load(Ordering::Relaxed);
        let elapsed_ms = now_ms.saturating_sub(last);
        let limit_ms = if self.bidirectional.load(Ordering::Relaxed) {
            UDP_BIDIRECTIONAL_TIMEOUT.as_millis() as u64
        } else {
            UDP_ONE_WAY_TIMEOUT.as_millis() as u64
        };
        elapsed_ms >= limit_ms
    }
}

struct LruSlot<V> {
    seq: u64,
    tracker: Arc<NatTracker>,
    value: V,
}

/// Deterministic LRU NAT table with configurable max capacity (4096 in production) and
/// dual timeouts (12s one-way, 90s bidirectional).
pub struct LruNatTable<V> {
    max_capacity: usize,
    next_seq: u64,
    entries: HashMap<NatKey, LruSlot<V>>,
    order: BTreeMap<u64, NatKey>,
}

impl<V> LruNatTable<V> {
    pub fn new(max_capacity: usize) -> Self {
        Self {
            max_capacity: max_capacity.max(1),
            next_seq: 1,
            entries: HashMap::new(),
            order: BTreeMap::new(),
        }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn get_and_touch(&mut self, key: &NatKey, now_ms: u64) -> Option<(&V, &Arc<NatTracker>)> {
        let slot = self.entries.get_mut(key)?;
        self.order.remove(&slot.seq);
        let new_seq = self.next_seq;
        self.next_seq += 1;
        slot.seq = new_seq;
        slot.tracker.touch_outbound(now_ms);
        self.order.insert(new_seq, *key);
        Some((&slot.value, &slot.tracker))
    }

    pub fn remove(&mut self, key: &NatKey) -> Option<V> {
        let slot = self.entries.remove(key)?;
        self.order.remove(&slot.seq);
        Some(slot.value)
    }

    /// Inserts `(key, tracker, value)`. If the table was full, evicts and returns the LRU entry.
    pub fn insert(
        &mut self,
        key: NatKey,
        tracker: Arc<NatTracker>,
        value: V,
    ) -> Option<(NatKey, V)> {
        if let Some(old_slot) = self.entries.remove(&key) {
            self.order.remove(&old_slot.seq);
            let seq = self.next_seq;
            self.next_seq += 1;
            self.order.insert(seq, key);
            self.entries.insert(
                key,
                LruSlot {
                    seq,
                    tracker,
                    value,
                },
            );
            return Some((key, old_slot.value));
        }

        let mut evicted = None;
        if self.entries.len() >= self.max_capacity {
            if let Some((_oldest_seq, oldest_key)) = self.order.pop_first() {
                if let Some(old_slot) = self.entries.remove(&oldest_key) {
                    evicted = Some((oldest_key, old_slot.value));
                }
            }
        }

        let seq = self.next_seq;
        self.next_seq += 1;
        self.order.insert(seq, key);
        self.entries.insert(
            key,
            LruSlot {
                seq,
                tracker,
                value,
            },
        );
        evicted
    }

    pub fn sweep_expired(&mut self, now_ms: u64) -> Vec<(NatKey, V)> {
        let expired_keys: Vec<NatKey> = self
            .entries
            .iter()
            .filter_map(|(k, slot)| {
                if slot.tracker.is_expired(now_ms) {
                    Some(*k)
                } else {
                    None
                }
            })
            .collect();

        let mut removed = Vec::with_capacity(expired_keys.len());
        for k in expired_keys {
            if let Some(v) = self.remove(&k) {
                removed.push((k, v));
            }
        }
        removed
    }

    pub fn clear(&mut self) -> Vec<V> {
        self.order.clear();
        self.entries.drain().map(|(_, s)| s.value).collect()
    }
}

enum UdpUpstreamTransport {
    Direct(Arc<UdpSocket>),
    Socks5(Arc<UdpAssociateSession>),
}

impl UdpUpstreamTransport {
    async fn send_to(&self, dst: SocketAddr, payload: &[u8]) -> io::Result<usize> {
        match self {
            Self::Direct(sock) => sock.send_to(payload, dst).await,
            Self::Socks5(sess) => sess.send_to(dst, payload).await,
        }
    }

    async fn recv_from(&self, buf: &mut [u8]) -> io::Result<(usize, SocketAddr)> {
        match self {
            Self::Direct(sock) => sock.recv_from(buf).await,
            Self::Socks5(sess) => sess.recv_from(buf).await,
        }
    }
}

struct UdpNatSession {
    transport: Arc<UdpUpstreamTransport>,
    reader_task: JoinHandle<()>,
}

impl Drop for UdpNatSession {
    fn drop(&mut self) {
        self.reader_task.abort();
    }
}

#[derive(Clone)]
pub enum UdpEgressBackend {
    Vpn,
    Socks5(Socks5Config),
}

pub struct UdpNatManager {
    mode: UdpNatMode,
    backend: UdpEgressBackend,
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    epoch_rx: watch::Receiver<u64>,
    tun_tx: mpsc::Sender<Vec<u8>>,
    stats: Arc<SharedStats>,
    start_instant: Instant,
    table: Mutex<LruNatTable<Arc<UdpNatSession>>>,
}

impl UdpNatManager {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        mode: UdpNatMode,
        backend: UdpEgressBackend,
        egress_gate: Arc<AtomicBool>,
        vpn_net_handle: Arc<AtomicU64>,
        epoch_rx: watch::Receiver<u64>,
        tun_tx: mpsc::Sender<Vec<u8>>,
        stats: Arc<SharedStats>,
    ) -> Arc<Self> {
        Arc::new(Self {
            mode,
            backend,
            egress_gate,
            vpn_net_handle,
            epoch_rx,
            tun_tx,
            stats,
            start_instant: Instant::now(),
            table: Mutex::new(LruNatTable::new(MAX_UDP_SESSIONS)),
        })
    }

    #[inline]
    fn now_ms(&self) -> u64 {
        self.start_instant.elapsed().as_millis() as u64
    }

    pub async fn handle_outbound(&self, client: SocketAddr, dst: SocketAddr, payload: &[u8]) {
        if !self.egress_gate.load(Ordering::Acquire) {
            self.stats.inc_dropped_gate();
            return;
        }

        let current_epoch = *self.epoch_rx.borrow();
        let now_ms = self.now_ms();
        let key = NatKey::new(self.mode, client, dst);

        let existing_transport = {
            let mut guard = self.table.lock().await;
            if let Some((sess, tracker)) = guard.get_and_touch(&key, now_ms) {
                if tracker.epoch == current_epoch {
                    Some(Arc::clone(&sess.transport))
                } else {
                    let _ = guard.remove(&key);
                    self.stats.set_active_udp(guard.len());
                    None
                }
            } else {
                None
            }
        };

        let transport = if let Some(t) = existing_transport {
            t
        } else {
            let net_handle = self.vpn_net_handle.load(Ordering::Acquire);
            let created = match &self.backend {
                UdpEgressBackend::Vpn => create_bound_udp(dst.is_ipv6(), net_handle)
                    .map(|s| Arc::new(UdpUpstreamTransport::Direct(Arc::new(s)))),
                UdpEgressBackend::Socks5(cfg) => UdpAssociateSession::connect(cfg, net_handle)
                    .await
                    .map(|s| Arc::new(UdpUpstreamTransport::Socks5(Arc::new(s)))),
            };

            let transport = match created {
                Ok(t) => t,
                Err(e) => {
                    self.stats
                        .set_last_error(format!("UDP NAT socket creation failed: {e}"));
                    return;
                }
            };

            let tracker = NatTracker::new(now_ms, current_epoch);
            let reader_task = self.spawn_reverse_reader(
                client,
                if self.mode == UdpNatMode::PerDst {
                    Some(dst)
                } else {
                    None
                },
                Arc::clone(&transport),
                Arc::clone(&tracker),
            );

            let session = Arc::new(UdpNatSession {
                transport: Arc::clone(&transport),
                reader_task,
            });

            let mut guard = self.table.lock().await;
            let _evicted = guard.insert(key, tracker, session);
            self.stats.set_active_udp(guard.len());
            transport
        };

        match transport.send_to(dst, payload).await {
            Ok(_) => {
                self.stats.add_tx_bytes(payload.len() as u64);
            }
            Err(e) => {
                self.stats
                    .set_last_error(format!("UDP NAT send failed: {e}"));
            }
        }
    }

    fn spawn_reverse_reader(
        &self,
        client_addr: SocketAddr,
        expected_remote: Option<SocketAddr>,
        transport: Arc<UdpUpstreamTransport>,
        tracker: Arc<NatTracker>,
    ) -> JoinHandle<()> {
        let egress_gate = Arc::clone(&self.egress_gate);
        let mut epoch_rx = self.epoch_rx.clone();
        let session_epoch = tracker.epoch;
        let tun_tx = self.tun_tx.clone();
        let stats = Arc::clone(&self.stats);
        let start_instant = self.start_instant;

        tokio::spawn(async move {
            let mut buf = vec![0u8; 65535];
            loop {
                tokio::select! {
                    biased;
                    changed = epoch_rx.changed() => {
                        if changed.is_err() || *epoch_rx.borrow() != session_epoch {
                            break;
                        }
                    }
                    res = transport.recv_from(&mut buf) => {
                        let (n, remote_src) = match res {
                            Ok(v) => v,
                            Err(_) => break,
                        };
                        if !egress_gate.load(Ordering::Acquire) {
                            stats.inc_dropped_gate();
                            continue;
                        }
                        if let Some(expected) = expected_remote {
                            if remote_src != expected {
                                continue;
                            }
                        }
                        let now_ms = start_instant.elapsed().as_millis() as u64;
                        tracker.touch_inbound(now_ms);
                        if let Some(pkt) = build_udp_ip_packet(remote_src, client_addr, &buf[..n]) {
                            stats.add_rx_bytes(n as u64);
                            if tun_tx.send(pkt).await.is_err() {
                                break;
                            }
                        }
                    }
                }
            }
        })
    }

    pub async fn sweep_expired(&self) {
        let now_ms = self.now_ms();
        let mut guard = self.table.lock().await;
        let _removed = guard.sweep_expired(now_ms);
        self.stats.set_active_udp(guard.len());
    }

    pub async fn clear_all(&self) {
        let mut guard = self.table.lock().await;
        let _dropped = guard.clear();
        self.stats.set_active_udp(0);
    }
}
