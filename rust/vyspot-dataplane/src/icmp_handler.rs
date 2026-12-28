use std::net::{Ipv4Addr, Ipv6Addr};

use crate::egress_android::NORMALIZED_HOP_LIMIT;
use crate::stats::SharedStats;

pub const IPPROTO_ICMP: u8 = 1;
pub const IPPROTO_TCP: u8 = 6;
pub const IPPROTO_UDP: u8 = 17;
pub const IPPROTO_ICMPV6: u8 = 58;

/// RFC 1071 ones-complement checksum across arbitrary byte slices (preserving byte alignment).
pub fn internet_checksum(chunks: &[&[u8]]) -> u16 {
    let mut sum: u32 = 0;
    let mut leftover: Option<u8> = None;

    for chunk in chunks {
        let mut slice = *chunk;
        if let Some(prev) = leftover.take() {
            if let Some((&first, rest)) = slice.split_first() {
                sum += u32::from(u16::from_be_bytes([prev, first]));
                slice = rest;
            } else {
                leftover = Some(prev);
                continue;
            }
        }

        let (pairs, rem) = slice.as_chunks::<2>();
        for &pair in pairs {
            sum += u32::from(u16::from_be_bytes(pair));
        }
        if let Some(&byte) = rem.first() {
            leftover = Some(byte);
        }
    }

    if let Some(last) = leftover {
        sum += u32::from(u16::from_be_bytes([last, 0]));
    }

    while (sum >> 16) != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }

    !(sum as u16)
}

pub fn transport_checksum_ipv4(src: Ipv4Addr, dst: Ipv4Addr, protocol: u8, segment: &[u8]) -> u16 {
    let mut pseudo = [0u8; 12];
    pseudo[0..4].copy_from_slice(&src.octets());
    pseudo[4..8].copy_from_slice(&dst.octets());
    pseudo[8] = 0;
    pseudo[9] = protocol;
    pseudo[10..12].copy_from_slice(&(segment.len() as u16).to_be_bytes());
    internet_checksum(&[&pseudo, segment])
}

pub fn transport_checksum_ipv6(
    src: Ipv6Addr,
    dst: Ipv6Addr,
    next_header: u8,
    segment: &[u8],
) -> u16 {
    let mut pseudo = [0u8; 40];
    pseudo[0..16].copy_from_slice(&src.octets());
    pseudo[16..32].copy_from_slice(&dst.octets());
    pseudo[32..36].copy_from_slice(&(segment.len() as u32).to_be_bytes());
    pseudo[39] = next_header;
    internet_checksum(&[&pseudo, segment])
}

/// Synthesizes local `ICMP Echo Reply` (IPv4) or `ICMPv6 Echo Reply` (IPv6) with `TTL/HLIM = 64`
/// when `egress_gate_open == true`. Drops and increments `droppedGatePackets` when `false`.
pub fn handle_icmp_packet(
    packet: &[u8],
    egress_gate_open: bool,
    stats: &SharedStats,
) -> Option<Vec<u8>> {
    if packet.is_empty() {
        return None;
    }

    match packet[0] >> 4 {
        4 => handle_icmpv4_echo(packet, egress_gate_open, stats),
        6 => handle_icmpv6_echo(packet, egress_gate_open, stats),
        _ => None,
    }
}

fn handle_icmpv4_echo(
    packet: &[u8],
    egress_gate_open: bool,
    stats: &SharedStats,
) -> Option<Vec<u8>> {
    let ihl = ((packet[0] & 0x0f) as usize) * 4;
    if ihl < 20 || packet.len() < ihl + 8 {
        return None;
    }
    if packet[9] != IPPROTO_ICMP {
        return None;
    }
    let total_len = usize::from(u16::from_be_bytes([packet[2], packet[3]]));
    if total_len < ihl + 8 || total_len > packet.len() {
        return None;
    }

    let icmp = &packet[ihl..total_len];
    // Type 8, Code 0 = Echo Request
    if icmp[0] != 8 || icmp[1] != 0 {
        return None;
    }
    if internet_checksum(&[icmp]) != 0 {
        return None;
    }

    if !egress_gate_open {
        stats.inc_dropped_gate();
        return None;
    }

    let src_ip = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
    let dst_ip = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
    if src_ip.is_unspecified() || src_ip.is_multicast() || src_ip.is_broadcast() {
        return None;
    }

    let reply_total_len = 20 + icmp.len();
    let mut reply = vec![0u8; reply_total_len];

    // IPv4 Header (20 bytes, no options)
    reply[0] = 0x45;
    reply[1] = packet[1];
    reply[2..4].copy_from_slice(&(reply_total_len as u16).to_be_bytes());
    reply[4..6].copy_from_slice(&packet[4..6]);
    reply[6..8].copy_from_slice(&[0x00, 0x00]);
    reply[8] = NORMALIZED_HOP_LIMIT;
    reply[9] = IPPROTO_ICMP;
    reply[12..16].copy_from_slice(&dst_ip.octets());
    reply[16..20].copy_from_slice(&src_ip.octets());

    let ip_csum = internet_checksum(&[&reply[..20]]);
    reply[10..12].copy_from_slice(&ip_csum.to_be_bytes());

    // ICMP Echo Reply (Type 0, Code 0)
    let reply_icmp = &mut reply[20..];
    reply_icmp.copy_from_slice(icmp);
    reply_icmp[0] = 0;
    reply_icmp[1] = 0;
    reply_icmp[2] = 0;
    reply_icmp[3] = 0;
    let icmp_csum = internet_checksum(&[reply_icmp]);
    reply_icmp[2..4].copy_from_slice(&icmp_csum.to_be_bytes());

    Some(reply)
}

fn handle_icmpv6_echo(
    packet: &[u8],
    egress_gate_open: bool,
    stats: &SharedStats,
) -> Option<Vec<u8>> {
    if packet.len() < 48 {
        return None;
    }
    if packet[6] != IPPROTO_ICMPV6 {
        return None;
    }
    let payload_len = usize::from(u16::from_be_bytes([packet[4], packet[5]]));
    let total_len = 40 + payload_len;
    if payload_len < 8 || total_len > packet.len() {
        return None;
    }

    let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).ok()?);
    let dst_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[24..40]).ok()?);
    if src_ip.is_unspecified() || src_ip.is_multicast() || dst_ip.is_multicast() {
        return None;
    }

    let icmp6 = &packet[40..total_len];
    // Type 128, Code 0 = ICMPv6 Echo Request
    if icmp6[0] != 128 || icmp6[1] != 0 {
        return None;
    }
    if transport_checksum_ipv6(src_ip, dst_ip, IPPROTO_ICMPV6, icmp6) != 0 {
        return None;
    }

    if !egress_gate_open {
        stats.inc_dropped_gate();
        return None;
    }

    let mut reply = vec![0u8; total_len];
    reply[0..4].copy_from_slice(&packet[0..4]);
    reply[0] = (reply[0] & 0x0f) | 0x60;
    reply[4..6].copy_from_slice(&(payload_len as u16).to_be_bytes());
    reply[6] = IPPROTO_ICMPV6;
    reply[7] = NORMALIZED_HOP_LIMIT;
    reply[8..24].copy_from_slice(&dst_ip.octets());
    reply[24..40].copy_from_slice(&src_ip.octets());

    // ICMPv6 Echo Reply (Type 129, Code 0)
    reply[40..total_len].copy_from_slice(icmp6);
    reply[40] = 129;
    reply[41] = 0;
    reply[42] = 0;
    reply[43] = 0;
    let csum = transport_checksum_ipv6(dst_ip, src_ip, IPPROTO_ICMPV6, &reply[40..total_len]);
    reply[42..44].copy_from_slice(&csum.to_be_bytes());

    Some(reply)
}

/// Checks if an incoming packet exceeds `mtu` and generates:
/// - IPv4 (`DF=1`): `ICMP Destination Unreachable (Fragmentation Needed, Type 3, Code 4, next-hop MTU)`
/// - IPv6: `ICMPv6 Packet Too Big (Type 2, Code 0, MTU)`
pub fn check_mtu_and_build_ptb(
    packet: &[u8],
    mtu: u16,
    router_v4: Ipv4Addr,
    router_v6: Ipv6Addr,
) -> Option<Vec<u8>> {
    if packet.len() <= usize::from(mtu) || packet.is_empty() {
        return None;
    }

    match packet[0] >> 4 {
        4 => build_ipv4_frag_needed(packet, mtu, router_v4),
        6 => build_ipv6_packet_too_big(packet, mtu, router_v6),
        _ => None,
    }
}

fn build_ipv4_frag_needed(packet: &[u8], mtu: u16, router_v4: Ipv4Addr) -> Option<Vec<u8>> {
    let ihl = ((packet[0] & 0x0f) as usize) * 4;
    if ihl < 20 || packet.len() < ihl + 8 {
        return None;
    }
    let total_len = usize::from(u16::from_be_bytes([packet[2], packet[3]])).min(packet.len());
    if total_len <= usize::from(mtu) {
        return None;
    }
    // Check DF bit (bit 14 in big-endian flags+frag_offset, i.e. 0x40 in packet[6])
    let df_set = (packet[6] & 0x40) != 0;
    let frag_offset = u16::from_be_bytes([packet[6], packet[7]]) & 0x1fff;
    if !df_set || frag_offset != 0 {
        return None;
    }

    let orig_src = Ipv4Addr::new(packet[12], packet[13], packet[14], packet[15]);
    let orig_dst = Ipv4Addr::new(packet[16], packet[17], packet[18], packet[19]);
    if orig_src.is_unspecified()
        || orig_src.is_multicast()
        || orig_src.is_broadcast()
        || orig_dst.is_multicast()
        || orig_dst.is_broadcast()
    {
        return None;
    }

    // Never reply with ICMP error to another ICMP error (allow Echo Request type 8)
    if packet[9] == IPPROTO_ICMP && packet[ihl] != 8 {
        return None;
    }

    // RFC 1812: include as much of original packet as fits within 576 bytes total IPv4 datagram
    let max_quote = (576usize.saturating_sub(20 + 8)).min(usize::from(mtu).saturating_sub(28));
    let quote_len = total_len.min(max_quote);
    let reply_len = 20 + 8 + quote_len;
    let mut reply = vec![0u8; reply_len];

    reply[0] = 0x45;
    reply[1] = 0xc0;
    reply[2..4].copy_from_slice(&(reply_len as u16).to_be_bytes());
    reply[8] = NORMALIZED_HOP_LIMIT;
    reply[9] = IPPROTO_ICMP;
    reply[12..16].copy_from_slice(&router_v4.octets());
    reply[16..20].copy_from_slice(&orig_src.octets());
    let ip_csum = internet_checksum(&[&reply[..20]]);
    reply[10..12].copy_from_slice(&ip_csum.to_be_bytes());

    // ICMP Type 3 (Destination Unreachable), Code 4 (Fragmentation Needed and DF set)
    reply[20] = 3;
    reply[21] = 4;
    // bytes 22..24 checksum (0 initially), bytes 24..26 unused (0), bytes 26..28 Next-Hop MTU
    reply[26..28].copy_from_slice(&mtu.to_be_bytes());
    reply[28..reply_len].copy_from_slice(&packet[..quote_len]);

    let icmp_csum = internet_checksum(&[&reply[20..reply_len]]);
    reply[22..24].copy_from_slice(&icmp_csum.to_be_bytes());

    Some(reply)
}

fn build_ipv6_packet_too_big(packet: &[u8], mtu: u16, router_v6: Ipv6Addr) -> Option<Vec<u8>> {
    if packet.len() < 40 {
        return None;
    }
    let payload_len = usize::from(u16::from_be_bytes([packet[4], packet[5]]));
    let total_len = (40 + payload_len).min(packet.len());
    if total_len <= usize::from(mtu) {
        return None;
    }

    let orig_src = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).ok()?);
    let orig_dst = Ipv6Addr::from(<[u8; 16]>::try_from(&packet[24..40]).ok()?);
    if orig_src.is_unspecified() || orig_src.is_multicast() || orig_dst.is_multicast() {
        return None;
    }

    // RFC 4443 § 2.4(e): do not send ICMPv6 error in response to ICMPv6 error (types 0..127)
    if packet[6] == IPPROTO_ICMPV6 && total_len >= 41 && packet[40] < 128 {
        return None;
    }

    // RFC 4443: total IPv6 ICMPv6 PTB must not exceed IPV6_MIN_MTU (1280)
    let max_quote = 1280usize - 40 - 8;
    let quote_len = total_len.min(max_quote);
    let icmp_len = 8 + quote_len;
    let reply_len = 40 + icmp_len;
    let mut reply = vec![0u8; reply_len];

    reply[0] = 0x60;
    reply[4..6].copy_from_slice(&(icmp_len as u16).to_be_bytes());
    reply[6] = IPPROTO_ICMPV6;
    reply[7] = NORMALIZED_HOP_LIMIT;
    reply[8..24].copy_from_slice(&router_v6.octets());
    reply[24..40].copy_from_slice(&orig_src.octets());

    // ICMPv6 Type 2 (Packet Too Big), Code 0, 32-bit MTU
    reply[40] = 2;
    reply[41] = 0;
    reply[44..48].copy_from_slice(&u32::from(mtu).to_be_bytes());
    reply[48..reply_len].copy_from_slice(&packet[..quote_len]);

    let csum = transport_checksum_ipv6(router_v6, orig_src, IPPROTO_ICMPV6, &reply[40..reply_len]);
    reply[42..44].copy_from_slice(&csum.to_be_bytes());

    Some(reply)
}
