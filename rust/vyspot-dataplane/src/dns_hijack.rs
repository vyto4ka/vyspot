use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;

use tokio::net::TcpStream;
use tokio::sync::{mpsc, watch, Semaphore};

use crate::egress_android::{connect_bound_tcp, create_bound_udp, NORMALIZED_HOP_LIMIT};
use crate::icmp_handler::{
    internet_checksum, transport_checksum_ipv4, transport_checksum_ipv6, IPPROTO_TCP,
};
use crate::socks5_upstream::{
    connect_tcp as socks5_connect_tcp, Socks5Target, UdpAssociateSession,
};
use crate::stats::SharedStats;
use crate::udp_nat::{build_udp_ip_packet, parse_udp_packet, UdpEgressBackend};

pub const DNS_PORT: u16 = 53;
pub const DOT_PORT: u16 = 853;
const DNS_UDP_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_CONCURRENT_DNS_UDP: usize = 256;

#[derive(Debug, PartialEq, Eq)]
pub enum DotCheckResult {
    Pass,
    DropPacket,
    RejectWithPacket(Vec<u8>),
}

/// Checks if a raw IPv4/IPv6 packet targets DoT port 853 when `block_dot_853 == true`.
/// - TCP `:853` -> generates an immediate RFC 793 `TCP RST` (`TTL/HLIM = 64`).
/// - UDP `:853` -> drops the packet.
pub fn inspect_dot_853(packet: &[u8], block_dot_853: bool) -> DotCheckResult {
    if !block_dot_853 || packet.is_empty() {
        return DotCheckResult::Pass;
    }

    if let Some(udp) = parse_udp_packet(packet) {
        if udp.dst.port() == DOT_PORT {
            return DotCheckResult::DropPacket;
        }
        return DotCheckResult::Pass;
    }

    if let Some(dst_port) = peek_tcp_dst_port(packet) {
        if dst_port == DOT_PORT {
            return match build_tcp_rst(packet) {
                Some(rst) => DotCheckResult::RejectWithPacket(rst),
                None => DotCheckResult::DropPacket,
            };
        }
    }

    DotCheckResult::Pass
}

pub fn peek_tcp_dst_port(packet: &[u8]) -> Option<u16> {
    if packet.is_empty() {
        return None;
    }
    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            let frag = u16::from_be_bytes([packet.get(6).copied()?, packet.get(7).copied()?]);
            if ihl < 20 || (frag & 0x1fff) != 0 || packet.len() < ihl + 20 || packet[9] != IPPROTO_TCP
            {
                return None;
            }
            Some(u16::from_be_bytes([packet[ihl + 2], packet[ihl + 3]]))
        }
        6 => {
            if packet.len() < 60 || packet[6] != IPPROTO_TCP {
                return None;
            }
            Some(u16::from_be_bytes([packet[42], packet[43]]))
        }
        _ => None,
    }
}

/// Builds a valid IPv4 or IPv6 `TCP RST` / `RST|ACK` packet with `TTL/HLIM = 64`.
pub fn build_tcp_rst(packet: &[u8]) -> Option<Vec<u8>> {
    if packet.is_empty() {
        return None;
    }
    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            if ihl < 20 || packet.len() < ihl + 20 || packet[9] != IPPROTO_TCP {
                return None;
            }
            let total_len = usize::from(u16::from_be_bytes([packet[2], packet[3]])).min(packet.len());
            if total_len < ihl + 20 {
                return None;
            }
            let src_ip = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
            let dst_ip = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
            if src_ip.is_unspecified() || dst_ip.is_unspecified() {
                return None;
            }
            let tcp = &packet[ihl..total_len];
            let tcp_rst = build_tcp_rst_segment(tcp)?;

            let mut out = vec![0u8; 40];
            out[0] = 0x45;
            out[2..4].copy_from_slice(&40u16.to_be_bytes());
            out[8] = NORMALIZED_HOP_LIMIT;
            out[9] = IPPROTO_TCP;
            out[12..16].copy_from_slice(&dst_ip.octets());
            out[16..20].copy_from_slice(&src_ip.octets());
            let ip_csum = internet_checksum(&[&out[..20]]);
            out[10..12].copy_from_slice(&ip_csum.to_be_bytes());

            out[20..40].copy_from_slice(&tcp_rst);
            let tcp_csum = transport_checksum_ipv4(dst_ip, src_ip, IPPROTO_TCP, &out[20..40]);
            out[36..38].copy_from_slice(&tcp_csum.to_be_bytes());
            Some(out)
        }
        6 => {
            if packet.len() < 60 || packet[6] != IPPROTO_TCP {
                return None;
            }
            let payload_len = usize::from(u16::from_be_bytes([packet[4], packet[5]]));
            let total_len = (40 + payload_len).min(packet.len());
            if total_len < 60 {
                return None;
            }
            let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).ok()?);
            let dst_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[24..40]).ok()?);
            if src_ip.is_unspecified() || dst_ip.is_unspecified() {
                return None;
            }
            let tcp = &packet[40..total_len];
            let tcp_rst = build_tcp_rst_segment(tcp)?;

            let mut out = vec![0u8; 60];
            out[0] = 0x60;
            out[4..6].copy_from_slice(&20u16.to_be_bytes());
            out[6] = IPPROTO_TCP;
            out[7] = NORMALIZED_HOP_LIMIT;
            out[8..24].copy_from_slice(&dst_ip.octets());
            out[24..40].copy_from_slice(&src_ip.octets());

            out[40..60].copy_from_slice(&tcp_rst);
            let tcp_csum = transport_checksum_ipv6(dst_ip, src_ip, IPPROTO_TCP, &out[40..60]);
            out[56..58].copy_from_slice(&tcp_csum.to_be_bytes());
            Some(out)
        }
        _ => None,
    }
}

fn build_tcp_rst_segment(in_tcp: &[u8]) -> Option<[u8; 20]> {
    if in_tcp.len() < 20 {
        return None;
    }
    let flags = in_tcp[13];
    // Never respond to an RST with another RST
    if (flags & 0x04) != 0 {
        return None;
    }
    let data_offset = ((in_tcp[12] >> 4) as usize) * 4;
    if data_offset < 20 || in_tcp.len() < data_offset {
        return None;
    }

    let src_port = u16::from_be_bytes([in_tcp[0], in_tcp[1]]);
    let dst_port = u16::from_be_bytes([in_tcp[2], in_tcp[3]]);
    let in_seq = u32::from_be_bytes([in_tcp[4], in_tcp[5], in_tcp[6], in_tcp[7]]);
    let in_ack = u32::from_be_bytes([in_tcp[8], in_tcp[9], in_tcp[10], in_tcp[11]]);

    let payload_len = (in_tcp.len() - data_offset) as u32;
    let syn_len = u32::from((flags & 0x02) != 0);
    let fin_len = u32::from((flags & 0x01) != 0);
    let seg_len = payload_len + syn_len + fin_len;

    let (out_seq, out_ack, out_flags) = if (flags & 0x10) != 0 {
        (in_ack, 0u32, 0x04u8)
    } else {
        (0u32, in_seq.wrapping_add(seg_len.max(1)), 0x14u8)
    };

    let mut seg = [0u8; 20];
    seg[0..2].copy_from_slice(&dst_port.to_be_bytes());
    seg[2..4].copy_from_slice(&src_port.to_be_bytes());
    seg[4..8].copy_from_slice(&out_seq.to_be_bytes());
    seg[8..12].copy_from_slice(&out_ack.to_be_bytes());
    seg[12] = 5 << 4;
    seg[13] = out_flags;
    Some(seg)
}

pub struct DnsHijacker {
    dns_target: Arc<RwLock<SocketAddr>>,
    backend: UdpEgressBackend,
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    epoch_rx: watch::Receiver<u64>,
    tun_tx: mpsc::Sender<Vec<u8>>,
    stats: Arc<SharedStats>,
    udp_limiter: Arc<Semaphore>,
}

impl DnsHijacker {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        dns_target: Arc<RwLock<SocketAddr>>,
        backend: UdpEgressBackend,
        egress_gate: Arc<AtomicBool>,
        vpn_net_handle: Arc<AtomicU64>,
        epoch_rx: watch::Receiver<u64>,
        tun_tx: mpsc::Sender<Vec<u8>>,
        stats: Arc<SharedStats>,
    ) -> Arc<Self> {
        Arc::new(Self {
            dns_target,
            backend,
            egress_gate,
            vpn_net_handle,
            epoch_rx,
            tun_tx,
            stats,
            udp_limiter: Arc::new(Semaphore::new(MAX_CONCURRENT_DNS_UDP)),
        })
    }

    #[inline]
    pub fn current_dns_target(&self) -> SocketAddr {
        self.dns_target
            .read()
            .map(|g| *g)
            .unwrap_or_else(|_| SocketAddr::new(IpAddr::V4(Ipv4Addr::new(172, 19, 0, 2)), 53))
    }

    /// Intercepts a `UDP *:53` query and forwards it on a dedicated short-lived socket to `dnsTarget`,
    /// rewriting the reply source back to `original_dst` (`<client_queried_dns_ip>:53`).
    pub fn handle_udp_dns_query(
        self: &Arc<Self>,
        client_src: SocketAddr,
        original_dst: SocketAddr,
        query_payload: &[u8],
    ) {
        if !self.egress_gate.load(Ordering::Acquire) {
            self.stats.inc_dropped_gate();
            return;
        }
        let permit = match Arc::clone(&self.udp_limiter).try_acquire_owned() {
            Ok(p) => p,
            Err(_) => return,
        };

        let target_dns = self.current_dns_target();
        let net_handle = self.vpn_net_handle.load(Ordering::Acquire);
        let backend = self.backend.clone();
        let egress_gate = Arc::clone(&self.egress_gate);
        let mut epoch_rx = self.epoch_rx.clone();
        let start_epoch = *epoch_rx.borrow();
        let tun_tx = self.tun_tx.clone();
        let stats = Arc::clone(&self.stats);
        let query = query_payload.to_vec();

        stats.add_tx_bytes(query.len() as u64);

        tokio::spawn(async move {
            let _permit = permit;
            let exchange = async {
                match backend {
                    UdpEgressBackend::Vpn => {
                        let sock = create_bound_udp(target_dns.is_ipv6(), net_handle)?;
                        sock.send_to(&query, target_dns).await?;
                        let mut buf = vec![0u8; 4096];
                        let (n, _from) = sock.recv_from(&mut buf).await?;
                        buf.truncate(n);
                        Ok::<Vec<u8>, io::Error>(buf)
                    }
                    UdpEgressBackend::Socks5(cfg) => {
                        let sess = UdpAssociateSession::connect(&cfg, net_handle).await?;
                        sess.send_to(target_dns, &query).await?;
                        let mut buf = vec![0u8; 4096];
                        let (n, _from) = sess.recv_from(&mut buf).await?;
                        buf.truncate(n);
                        Ok::<Vec<u8>, io::Error>(buf)
                    }
                }
            };

            let resp = tokio::select! {
                biased;
                changed = epoch_rx.changed() => {
                    if changed.is_err() || *epoch_rx.borrow() != start_epoch {
                        return;
                    }
                    return;
                }
                res = tokio::time::timeout(DNS_UDP_TIMEOUT, exchange) => {
                    match res {
                        Ok(Ok(bytes)) => bytes,
                        Ok(Err(e)) => {
                            stats.set_last_error(format!("DNS UDP forward failed: {e}"));
                            return;
                        }
                        Err(_) => return,
                    }
                }
            };

            if !egress_gate.load(Ordering::Acquire) {
                stats.inc_dropped_gate();
                return;
            }

            if let Some(pkt) = build_udp_ip_packet(original_dst, client_src, &resp) {
                stats.add_rx_bytes(resp.len() as u64);
                let _ = tun_tx.send(pkt).await;
            }
        });
    }

    /// Opens an isolated TCP connection to the current `dnsTarget` for intercepted `TCP *:53` flows.
    pub async fn connect_tcp_dns(&self) -> io::Result<TcpStream> {
        if !self.egress_gate.load(Ordering::Acquire) {
            self.stats.inc_dropped_gate();
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "EgressGate closed",
            ));
        }
        let target_dns = self.current_dns_target();
        let net_handle = self.vpn_net_handle.load(Ordering::Acquire);
        match &self.backend {
            UdpEgressBackend::Vpn => connect_bound_tcp(target_dns, net_handle).await,
            UdpEgressBackend::Socks5(cfg) => {
                socks5_connect_tcp(cfg, &Socks5Target::Addr(target_dns), net_handle).await
            }
        }
    }
}

/// Minimal RFC 1035 DNS A-record lookup over a network-bound UDP socket to `dns_target`
/// (used by `fallback_server` when `vpn_net_handle != 0` so FakeIP resolution works).
pub async fn resolve_host_via_bound_dns(
    host: &str,
    port: u16,
    dns_target: SocketAddr,
    net_handle: u64,
) -> io::Result<SocketAddr> {
    if let Ok(ip) = host.parse::<IpAddr>() {
        return Ok(SocketAddr::new(ip, port));
    }

    if net_handle != 0 {
        if let Ok(ip) = query_dns_a_record(host, dns_target, net_handle).await {
            return Ok(SocketAddr::new(IpAddr::V4(ip), port));
        }
    }

    tokio::net::lookup_host((host, port))
        .await?
        .next()
        .ok_or_else(|| io::Error::new(io::ErrorKind::AddrNotAvailable, "DNS resolution empty"))
}

async fn query_dns_a_record(
    domain: &str,
    dns_target: SocketAddr,
    net_handle: u64,
) -> io::Result<Ipv4Addr> {
    let trimmed = domain.trim_end_matches('.');
    if trimmed.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "empty domain"));
    }

    let mut pkt = Vec::with_capacity(64);
    let txid: u16 = 0x5659;
    pkt.extend_from_slice(&txid.to_be_bytes());
    pkt.extend_from_slice(&0x0100u16.to_be_bytes()); // RD=1
    pkt.extend_from_slice(&1u16.to_be_bytes()); // QDCOUNT=1
    pkt.extend_from_slice(&[0, 0, 0, 0, 0, 0]); // AN/NS/AR=0

    for label in trimmed.split('.') {
        let lb = label.as_bytes();
        if lb.is_empty() || lb.len() > 63 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid DNS label",
            ));
        }
        pkt.push(lb.len() as u8);
        pkt.extend_from_slice(lb);
    }
    pkt.push(0);
    pkt.extend_from_slice(&1u16.to_be_bytes()); // QTYPE = A
    pkt.extend_from_slice(&1u16.to_be_bytes()); // QCLASS = IN

    let sock = create_bound_udp(dns_target.is_ipv6(), net_handle)?;
    sock.send_to(&pkt, dns_target).await?;
    let mut resp = [0u8; 1500];
    let (n, _) = tokio::time::timeout(DNS_UDP_TIMEOUT, sock.recv_from(&mut resp))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "DNS lookup timed out"))??;

    parse_first_a_record(&resp[..n], txid)
        .ok_or_else(|| io::Error::new(io::ErrorKind::AddrNotAvailable, "no A record in response"))
}

fn skip_dns_name(msg: &[u8], mut pos: usize) -> Option<usize> {
    let mut jumps = 0usize;
    loop {
        let b = *msg.get(pos)?;
        if b == 0 {
            return Some(pos + 1);
        }
        if (b & 0xc0) == 0xc0 {
            let _ = msg.get(pos + 1)?;
            return Some(pos + 2);
        }
        let len = usize::from(b);
        pos = pos.checked_add(1 + len)?;
        jumps += 1;
        if jumps > 128 || pos > msg.len() {
            return None;
        }
    }
}

fn parse_first_a_record(msg: &[u8], expected_txid: u16) -> Option<Ipv4Addr> {
    if msg.len() < 12 {
        return None;
    }
    let txid = u16::from_be_bytes([msg[0], msg[1]]);
    if txid != expected_txid || (msg[3] & 0x0f) != 0 {
        return None;
    }
    let qdcount = u16::from_be_bytes([msg[4], msg[5]]);
    let ancount = u16::from_be_bytes([msg[6], msg[7]]);
    let mut pos = 12usize;

    for _ in 0..qdcount {
        pos = skip_dns_name(msg, pos)?.checked_add(4)?;
        if pos > msg.len() {
            return None;
        }
    }

    for _ in 0..ancount {
        pos = skip_dns_name(msg, pos)?;
        if pos + 10 > msg.len() {
            return None;
        }
        let rtype = u16::from_be_bytes([msg[pos], msg[pos + 1]]);
        let rclass = u16::from_be_bytes([msg[pos + 2], msg[pos + 3]]);
        let rdlen = usize::from(u16::from_be_bytes([msg[pos + 8], msg[pos + 9]]));
        pos += 10;
        if pos + rdlen > msg.len() {
            return None;
        }
        if rtype == 1 && rclass == 1 && rdlen == 4 {
            return Some(Ipv4Addr::new(
                msg[pos],
                msg[pos + 1],
                msg[pos + 2],
                msg[pos + 3],
            ));
        }
        pos += rdlen;
    }
    None
}
