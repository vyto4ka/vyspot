pub mod dns_hijack;
pub mod egress_android;
pub mod engine;
pub mod fallback_server;
pub mod icmp_handler;
pub mod socks5_upstream;
pub mod stats;
pub mod tcp_relay;
pub mod tun_device;
pub mod udp_nat;

use std::collections::hash_map::Entry;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::engine::{DataplaneConfig, DataplaneEngine};
use crate::stats::DataplaneStats;

static LAST_START_ERROR: Mutex<String> = Mutex::new(String::new());
static NEXT_ENGINE_HANDLE: AtomicI64 = AtomicI64::new(1);
static ENGINE_REGISTRY: OnceLock<Mutex<HashMap<i64, Arc<DataplaneEngine>>>> = OnceLock::new();

fn engine_registry() -> &'static Mutex<HashMap<i64, Arc<DataplaneEngine>>> {
    ENGINE_REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

pub(crate) fn register_engine(engine: DataplaneEngine) -> i64 {
    let engine = Arc::new(engine);
    let mut map = engine_registry()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    loop {
        let candidate = NEXT_ENGINE_HANDLE.fetch_add(1, Ordering::Relaxed);
        if candidate <= 0 {
            let _ = NEXT_ENGINE_HANDLE.compare_exchange(
                candidate.wrapping_add(1),
                1,
                Ordering::Relaxed,
                Ordering::Relaxed,
            );
            continue;
        }
        if let Entry::Vacant(entry) = map.entry(candidate) {
            entry.insert(engine);
            return candidate;
        }
    }
}

pub(crate) fn get_engine(handle: i64) -> Option<Arc<DataplaneEngine>> {
    if handle <= 0 {
        return None;
    }
    let map = engine_registry()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    map.get(&handle).cloned()
}

pub(crate) fn remove_engine(handle: i64) -> Option<Arc<DataplaneEngine>> {
    if handle <= 0 {
        return None;
    }
    let mut map = engine_registry()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    map.remove(&handle)
}

pub fn set_last_start_error(msg: impl Into<String>) {
    if let Ok(mut guard) = LAST_START_ERROR.lock() {
        *guard = msg.into();
    }
}

pub fn get_last_start_error() -> String {
    LAST_START_ERROR
        .lock()
        .map(|g| g.clone())
        .unwrap_or_default()
}

fn format_panic_payload(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        format!("Rust panic: {s}")
    } else if let Some(s) = payload.downcast_ref::<String>() {
        format!("Rust panic: {s}")
    } else {
        "Rust panic (non-string payload)".to_string()
    }
}

fn default_error_stats_json(err_msg: &str) -> String {
    let stats = DataplaneStats {
        last_error: err_msg.to_string(),
        ..DataplaneStats::default()
    };
    serde_json::to_string(&stats).unwrap_or_else(|_| {
        r#"{"rxBytes":0,"txBytes":0,"activeTcp":0,"activeUdp":0,"droppedGatePackets":0,"fallbackRunning":false,"lastError":"error"}"#.to_string()
    })
}

#[no_mangle]
pub extern "system" fn Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStart<'local>(
    mut env: JNIEnv<'local>,
    _this_or_class: JObject<'local>,
    config_json: JString<'local>,
) -> jlong {
    set_last_start_error("");
    let result = catch_unwind(AssertUnwindSafe(|| -> jlong {
        if config_json.is_null() {
            set_last_start_error("configJson is null");
            return 0;
        }
        let raw_json = match env.get_string(&config_json) {
            Ok(s) => s,
            Err(e) => {
                set_last_start_error(format!("JNI get_string(configJson) failed: {e}"));
                return 0;
            }
        };
        let json_str = match raw_json.to_str() {
            Ok(s) => s,
            Err(e) => {
                set_last_start_error(format!("configJson UTF-8 decode failed: {e}"));
                return 0;
            }
        };
        let cfg = match serde_json::from_str::<DataplaneConfig>(json_str) {
            Ok(c) => c,
            Err(e) => {
                set_last_start_error(format!("DataplaneConfig JSON parse failed: {e}"));
                return 0;
            }
        };
        match DataplaneEngine::start(cfg) {
            Ok(engine) => register_engine(engine) as jlong,
            Err(err) => {
                set_last_start_error(err);
                0
            }
        }
    }));

    match result {
        Ok(handle) => handle,
        Err(panic_payload) => {
            set_last_start_error(format_panic_payload(panic_payload));
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeGetLastStartError<
    'local,
>(
    env: JNIEnv<'local>,
    _this_or_class: JObject<'local>,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| -> jstring {
        let msg = get_last_start_error();
        match env.new_string(msg) {
            Ok(jstr) => jstr.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));

    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeUpdateUpstream<'local>(
    mut env: JNIEnv<'local>,
    _this_or_class: JObject<'local>,
    handle: jlong,
    vpn_net_handle: jlong,
    dns_target: JString<'local>,
    gate_open: jboolean,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| -> jboolean {
        if dns_target.is_null() {
            return JNI_FALSE;
        }
        let Some(engine) = get_engine(handle) else {
            return JNI_FALSE;
        };
        let Ok(raw_dns) = env.get_string(&dns_target) else {
            return JNI_FALSE;
        };
        let Ok(dns_str) = raw_dns.to_str() else {
            return JNI_FALSE;
        };
        match engine.update_upstream(vpn_net_handle as u64, dns_str, gate_open != JNI_FALSE) {
            Ok(()) => JNI_TRUE,
            Err(_) => JNI_FALSE,
        }
    }));

    result.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeGetStatsJson<'local>(
    env: JNIEnv<'local>,
    _this_or_class: JObject<'local>,
    handle: jlong,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| -> jstring {
        let json = match get_engine(handle) {
            Some(engine) => engine.stats_json(),
            None => default_error_stats_json(""),
        };

        match env.new_string(json) {
            Ok(jstr) => jstr.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));

    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStop<'local>(
    _env: JNIEnv<'local>,
    _this_or_class: JObject<'local>,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Some(engine) = remove_engine(handle) {
            engine.stop();
        }
    }));
}

#[cfg(test)]
mod tests {
    use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};
    use std::os::fd::RawFd;
    use std::time::Duration;

    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::{TcpListener, TcpStream, UdpSocket};

    use crate::dns_hijack::{inspect_dot_853, DotCheckResult};
    use crate::egress_android::NORMALIZED_HOP_LIMIT;
    use crate::engine::{DataplaneConfig, DataplaneEngine};
    use crate::icmp_handler::{
        check_mtu_and_build_ptb, handle_icmp_packet, internet_checksum, transport_checksum_ipv4,
        transport_checksum_ipv6, IPPROTO_ICMP, IPPROTO_ICMPV6, IPPROTO_TCP,
    };
    use crate::socks5_upstream::{
        connect_tcp as socks5_connect_tcp, Socks5Config, Socks5Target, UdpAssociateSession,
    };
    use crate::stats::{DataplaneStats, SharedStats};
    use crate::tcp_relay::{clamp_tcp_mss, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6};
    use crate::udp_nat::{
        build_udp_ip_packet, parse_udp_packet, LruNatTable, NatKey, NatTracker, UdpNatMode,
    };

    fn make_ipv4_tcp_syn(
        src: SocketAddr,
        dst: SocketAddr,
        seq: u32,
        mss: Option<u16>,
        flags: u8,
        ack: u32,
        payload: &[u8],
    ) -> Vec<u8> {
        let (SocketAddr::V4(s4), SocketAddr::V4(d4)) = (src, dst) else {
            panic!("expected IPv4");
        };
        let opt_len = if mss.is_some() { 4usize } else { 0usize };
        let tcp_hdr_len = 20 + opt_len;
        let tcp_len = tcp_hdr_len + payload.len();
        let total_len = 20 + tcp_len;

        let mut pkt = vec![0u8; total_len];
        pkt[0] = 0x45;
        pkt[2..4].copy_from_slice(&(total_len as u16).to_be_bytes());
        pkt[6] = 0x40; // DF=1
        pkt[8] = 128; // Windows-like TTL before normalization
        pkt[9] = IPPROTO_TCP;
        pkt[12..16].copy_from_slice(&s4.ip().octets());
        pkt[16..20].copy_from_slice(&d4.ip().octets());
        let ip_csum = internet_checksum(&[&pkt[..20]]);
        pkt[10..12].copy_from_slice(&ip_csum.to_be_bytes());

        let tcp = &mut pkt[20..];
        tcp[0..2].copy_from_slice(&s4.port().to_be_bytes());
        tcp[2..4].copy_from_slice(&d4.port().to_be_bytes());
        tcp[4..8].copy_from_slice(&seq.to_be_bytes());
        tcp[8..12].copy_from_slice(&ack.to_be_bytes());
        tcp[12] = ((tcp_hdr_len / 4) as u8) << 4;
        tcp[13] = flags;
        tcp[14..16].copy_from_slice(&65535u16.to_be_bytes());
        if let Some(m) = mss {
            tcp[20] = 2;
            tcp[21] = 4;
            tcp[22..24].copy_from_slice(&m.to_be_bytes());
        }
        tcp[tcp_hdr_len..].copy_from_slice(payload);
        let tcp_csum = transport_checksum_ipv4(*s4.ip(), *d4.ip(), IPPROTO_TCP, tcp);
        tcp[16..18].copy_from_slice(&tcp_csum.to_be_bytes());
        pkt
    }

    fn make_ipv6_tcp_syn(
        src: Ipv6Addr,
        sport: u16,
        dst: Ipv6Addr,
        dport: u16,
        mss: u16,
    ) -> Vec<u8> {
        let tcp_len = 24usize;
        let mut pkt = vec![0u8; 40 + tcp_len];
        pkt[0] = 0x60;
        pkt[4..6].copy_from_slice(&(tcp_len as u16).to_be_bytes());
        pkt[6] = IPPROTO_TCP;
        pkt[7] = 64;
        pkt[8..24].copy_from_slice(&src.octets());
        pkt[24..40].copy_from_slice(&dst.octets());

        let tcp = &mut pkt[40..];
        tcp[0..2].copy_from_slice(&sport.to_be_bytes());
        tcp[2..4].copy_from_slice(&dport.to_be_bytes());
        tcp[4..8].copy_from_slice(&1000u32.to_be_bytes());
        tcp[12] = 6 << 4;
        tcp[13] = 0x02; // SYN
        tcp[14..16].copy_from_slice(&65535u16.to_be_bytes());
        tcp[20] = 2;
        tcp[21] = 4;
        tcp[22..24].copy_from_slice(&mss.to_be_bytes());
        let csum = transport_checksum_ipv6(src, dst, IPPROTO_TCP, tcp);
        tcp[16..18].copy_from_slice(&csum.to_be_bytes());
        pkt
    }

    fn make_icmpv4_echo_request(
        src: Ipv4Addr,
        dst: Ipv4Addr,
        id: u16,
        seq: u16,
        data: &[u8],
    ) -> Vec<u8> {
        let icmp_len = 8 + data.len();
        let total = 20 + icmp_len;
        let mut pkt = vec![0u8; total];
        pkt[0] = 0x45;
        pkt[2..4].copy_from_slice(&(total as u16).to_be_bytes());
        pkt[6] = 0x40; // DF=1
        pkt[8] = 128;
        pkt[9] = IPPROTO_ICMP;
        pkt[12..16].copy_from_slice(&src.octets());
        pkt[16..20].copy_from_slice(&dst.octets());
        let ip_csum = internet_checksum(&[&pkt[..20]]);
        pkt[10..12].copy_from_slice(&ip_csum.to_be_bytes());

        pkt[20] = 8;
        pkt[21] = 0;
        pkt[24..26].copy_from_slice(&id.to_be_bytes());
        pkt[26..28].copy_from_slice(&seq.to_be_bytes());
        pkt[28..].copy_from_slice(data);
        let icmp_csum = internet_checksum(&[&pkt[20..]]);
        pkt[22..24].copy_from_slice(&icmp_csum.to_be_bytes());
        pkt
    }

    fn make_icmpv6_echo_request(
        src: Ipv6Addr,
        dst: Ipv6Addr,
        id: u16,
        seq: u16,
        data: &[u8],
    ) -> Vec<u8> {
        let icmp_len = 8 + data.len();
        let mut pkt = vec![0u8; 40 + icmp_len];
        pkt[0] = 0x60;
        pkt[4..6].copy_from_slice(&(icmp_len as u16).to_be_bytes());
        pkt[6] = IPPROTO_ICMPV6;
        pkt[7] = 128;
        pkt[8..24].copy_from_slice(&src.octets());
        pkt[24..40].copy_from_slice(&dst.octets());

        pkt[40] = 128;
        pkt[41] = 0;
        pkt[44..46].copy_from_slice(&id.to_be_bytes());
        pkt[46..48].copy_from_slice(&seq.to_be_bytes());
        pkt[48..].copy_from_slice(data);
        let csum = transport_checksum_ipv6(src, dst, IPPROTO_ICMPV6, &pkt[40..]);
        pkt[42..44].copy_from_slice(&csum.to_be_bytes());
        pkt
    }

    #[test]
    fn contracts_json_roundtrip_matches_schema() {
        let raw_cfg = r#"{
            "tunFd": 42,
            "mtu": 1400,
            "ipv6Enabled": false,
            "upstreamMode": "vpn",
            "vpnNetHandle": 432902426637,
            "dnsTarget": "172.19.0.2:53",
            "blockDot853": true,
            "udpNatMode": "eim",
            "egressGateOpen": true,
            "socks5Addr": "127.0.0.1:1080",
            "socks5User": "",
            "socks5Pass": "",
            "fallbackEnabled": false,
            "fallbackListenAddr": "0.0.0.0:10800"
        }"#;

        let cfg: DataplaneConfig =
            serde_json::from_str(raw_cfg).expect("valid DataplaneConfig JSON");
        assert_eq!(cfg.tun_fd, 42);
        assert_eq!(cfg.mtu, 1400);
        assert!(!cfg.ipv6_enabled);
        assert_eq!(cfg.upstream_mode, "vpn");
        assert_eq!(cfg.vpn_net_handle, 432_902_426_637);
        assert_eq!(cfg.dns_target, "172.19.0.2:53");
        assert!(cfg.block_dot_853);
        assert_eq!(cfg.udp_nat_mode, "eim");
        assert!(cfg.egress_gate_open);
        assert_eq!(cfg.socks5_addr, "127.0.0.1:1080");
        assert_eq!(cfg.fallback_listen_addr, "0.0.0.0:10800");

        let serialized_cfg = serde_json::to_value(&cfg).expect("serialize DataplaneConfig");
        assert_eq!(serialized_cfg["tunFd"], 42);
        assert_eq!(serialized_cfg["vpnNetHandle"], 432_902_426_637u64);
        assert_eq!(serialized_cfg["blockDot853"], true);

        let stats = DataplaneStats {
            rx_bytes: 1024,
            tx_bytes: 2048,
            active_tcp: 3,
            active_udp: 5,
            dropped_gate_packets: 7,
            fallback_running: true,
            last_error: String::new(),
        };
        let stats_val = serde_json::to_value(&stats).expect("serialize DataplaneStats");
        assert_eq!(stats_val["rxBytes"], 1024);
        assert_eq!(stats_val["txBytes"], 2048);
        assert_eq!(stats_val["activeTcp"], 3);
        assert_eq!(stats_val["activeUdp"], 5);
        assert_eq!(stats_val["droppedGatePackets"], 7);
        assert_eq!(stats_val["fallbackRunning"], true);
        assert_eq!(stats_val["lastError"], "");
    }

    #[test]
    fn tcp_mss_clamping_ipv4_and_ipv6_preserves_checksum() {
        let src4: SocketAddr = "192.168.43.10:54321".parse().unwrap();
        let dst4: SocketAddr = "1.1.1.1:443".parse().unwrap();
        let mut syn4 = make_ipv4_tcp_syn(src4, dst4, 42, Some(1460), 0x02, 0, &[]);
        assert!(clamp_tcp_mss(&mut syn4, 1400));
        assert_eq!(u16::from_be_bytes([syn4[42], syn4[43]]), 1360);
        assert_eq!(
            transport_checksum_ipv4(
                Ipv4Addr::new(192, 168, 43, 10),
                Ipv4Addr::new(1, 1, 1, 1),
                IPPROTO_TCP,
                &syn4[20..]
            ),
            0
        );
        // Smaller MSS (1200) must not be inflated
        let mut small_syn4 = make_ipv4_tcp_syn(src4, dst4, 42, Some(1200), 0x02, 0, &[]);
        assert!(!clamp_tcp_mss(&mut small_syn4, 1400));
        assert_eq!(u16::from_be_bytes([small_syn4[42], small_syn4[43]]), 1200);

        // IPv6 MSS 1440 -> 1340 at MTU=1400
        let s6: Ipv6Addr = "2001:db8:1::55".parse().unwrap();
        let d6: Ipv6Addr = "2606:4700:4700::1111".parse().unwrap();
        let mut syn6 = make_ipv6_tcp_syn(s6, 51000, d6, 443, 1440);
        assert!(clamp_tcp_mss(&mut syn6, 1400));
        assert_eq!(u16::from_be_bytes([syn6[62], syn6[63]]), 1340);
        assert_eq!(transport_checksum_ipv6(s6, d6, IPPROTO_TCP, &syn6[40..]), 0);
    }

    #[test]
    fn synthetic_icmp_v4_v6_echo_gate_and_ptb() {
        let stats = SharedStats::new();
        let s4 = Ipv4Addr::new(192, 168, 43, 25);
        let d4 = Ipv4Addr::new(8, 8, 8, 8);
        let req4 = make_icmpv4_echo_request(s4, d4, 0x1234, 7, b"vyspot-ping");

        // Closed EgressGate drops and increments counter
        assert!(handle_icmp_packet(&req4, false, &stats).is_none());
        assert_eq!(stats.snapshot().dropped_gate_packets, 1);

        // Open EgressGate synthesizes Echo Reply with TTL=64 and valid checksums
        let rep4 = handle_icmp_packet(&req4, true, &stats).expect("ICMPv4 reply");
        assert_eq!(rep4[8], NORMALIZED_HOP_LIMIT);
        assert_eq!(&rep4[12..16], &d4.octets());
        assert_eq!(&rep4[16..20], &s4.octets());
        assert_eq!(internet_checksum(&[&rep4[..20]]), 0);
        assert_eq!(rep4[20], 0); // Echo Reply
        assert_eq!(internet_checksum(&[&rep4[20..]]), 0);
        assert_eq!(&rep4[28..], b"vyspot-ping");

        // ICMPv6 Echo Reply with HLIM=64
        let s6: Ipv6Addr = "2001:db8:1::99".parse().unwrap();
        let d6: Ipv6Addr = "2001:4860:4860::8888".parse().unwrap();
        let req6 = make_icmpv6_echo_request(s6, d6, 0xabcd, 9, b"ping6-payload");
        assert!(handle_icmp_packet(&req6, false, &stats).is_none());
        assert_eq!(stats.snapshot().dropped_gate_packets, 2);

        let rep6 = handle_icmp_packet(&req6, true, &stats).expect("ICMPv6 reply");
        assert_eq!(rep6[7], NORMALIZED_HOP_LIMIT);
        assert_eq!(&rep6[8..24], &d6.octets());
        assert_eq!(&rep6[24..40], &s6.octets());
        assert_eq!(rep6[40], 129); // ICMPv6 Echo Reply
        assert_eq!(
            transport_checksum_ipv6(d6, s6, IPPROTO_ICMPV6, &rep6[40..]),
            0
        );
        assert_eq!(&rep6[48..], b"ping6-payload");

        // Path MTU Discovery: oversized DF=1 IPv4 packet (> 1400) -> ICMP Type 3 Code 4 MTU=1400
        let big_payload = vec![0x55u8; 1450];
        let big_v4 = make_icmpv4_echo_request(s4, d4, 1, 1, &big_payload);
        let ptb4 = check_mtu_and_build_ptb(&big_v4, 1400, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6)
            .expect("PTB v4");
        assert_eq!(ptb4[8], NORMALIZED_HOP_LIMIT);
        assert_eq!(ptb4[20], 3);
        assert_eq!(ptb4[21], 4);
        assert_eq!(u16::from_be_bytes([ptb4[26], ptb4[27]]), 1400);
        assert_eq!(internet_checksum(&[&ptb4[20..]]), 0);

        // Oversized IPv6 packet (> 1400) -> ICMPv6 Type 2 Code 0 MTU=1400
        let big_v6 = make_icmpv6_echo_request(s6, d6, 1, 1, &big_payload);
        let ptb6 = check_mtu_and_build_ptb(&big_v6, 1400, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6)
            .expect("PTB v6");
        assert_eq!(ptb6[7], NORMALIZED_HOP_LIMIT);
        assert_eq!(ptb6[40], 2);
        assert_eq!(ptb6[41], 0);
        assert_eq!(
            u32::from_be_bytes([ptb6[44], ptb6[45], ptb6[46], ptb6[47]]),
            1400
        );
        assert_eq!(
            transport_checksum_ipv6(TUN_ROUTER_IPV6, s6, IPPROTO_ICMPV6, &ptb6[40..]),
            0
        );
    }

    #[test]
    fn udp_nat_eim_vs_per_dst_lru_and_timeouts() {
        let client: SocketAddr = "192.168.43.10:50000".parse().unwrap();
        let dst_a: SocketAddr = "1.1.1.1:3478".parse().unwrap();
        let dst_b: SocketAddr = "8.8.4.4:3478".parse().unwrap();

        // EIM maps both destinations to the exact same NAT key for the client port
        let eim_a = NatKey::new(UdpNatMode::Eim, client, dst_a);
        let eim_b = NatKey::new(UdpNatMode::Eim, client, dst_b);
        assert_eq!(eim_a, eim_b);

        // PerDst separates keys per 4-tuple
        let pd_a = NatKey::new(UdpNatMode::PerDst, client, dst_a);
        let pd_b = NatKey::new(UdpNatMode::PerDst, client, dst_b);
        assert_ne!(pd_a, pd_b);

        // LRU eviction test at capacity 3
        let mut table = LruNatTable::<u32>::new(3);
        let k1 = NatKey::new(
            UdpNatMode::Eim,
            "192.168.43.10:1001".parse().unwrap(),
            dst_a,
        );
        let k2 = NatKey::new(
            UdpNatMode::Eim,
            "192.168.43.10:1002".parse().unwrap(),
            dst_a,
        );
        let k3 = NatKey::new(
            UdpNatMode::Eim,
            "192.168.43.10:1003".parse().unwrap(),
            dst_a,
        );
        let k4 = NatKey::new(
            UdpNatMode::Eim,
            "192.168.43.10:1004".parse().unwrap(),
            dst_a,
        );

        assert!(table.insert(k1, NatTracker::new(0, 1), 1).is_none());
        assert!(table.insert(k2, NatTracker::new(0, 1), 2).is_none());
        assert!(table.insert(k3, NatTracker::new(0, 1), 3).is_none());

        // Touch k1 so k2 becomes the least-recently-used entry
        assert!(table.get_and_touch(&k1, 100).is_some());

        let evicted = table
            .insert(k4, NatTracker::new(200, 1), 4)
            .expect("LRU eviction");
        assert_eq!(evicted.0, k2);
        assert_eq!(evicted.1, 2);
        assert_eq!(table.len(), 3);

        // Mark k1 as bidirectional (90s timeout), keep k3/k4 one-way (12s timeout)
        let (_, k1_tracker) = table.get_and_touch(&k1, 1_000).unwrap();
        k1_tracker.touch_inbound(1_000);

        // At t = 13_500ms: one-way entries k3 (0ms) and k4 (200ms) expire (>= 12s), bidirectional k1 survives
        let expired = table.sweep_expired(13_500);
        assert_eq!(expired.len(), 2);
        assert_eq!(table.len(), 1);
        assert!(table.get_and_touch(&k1, 13_500).is_some());

        // At t = 104_000ms (> 90s after 13_500ms): bidirectional k1 expires
        let expired_bi = table.sweep_expired(104_000);
        assert_eq!(expired_bi.len(), 1);
        assert!(table.is_empty());
    }

    #[test]
    fn dot_853_blocks_udp_and_generates_tcp_rst() {
        let client: SocketAddr = "192.168.43.11:51234".parse().unwrap();
        let dot_server: SocketAddr = "1.1.1.1:853".parse().unwrap();

        let udp_dot = build_udp_ip_packet(client, dot_server, b"dot-quic").unwrap();
        assert_eq!(inspect_dot_853(&udp_dot, true), DotCheckResult::DropPacket);
        assert_eq!(inspect_dot_853(&udp_dot, false), DotCheckResult::Pass);

        let tcp_dot = make_ipv4_tcp_syn(client, dot_server, 7000, Some(1460), 0x02, 0, &[]);
        match inspect_dot_853(&tcp_dot, true) {
            DotCheckResult::RejectWithPacket(rst) => {
                assert_eq!(rst[8], NORMALIZED_HOP_LIMIT);
                assert_eq!(&rst[12..16], &[1, 1, 1, 1]);
                assert_eq!(&rst[16..20], &[192, 168, 43, 11]);
                assert_eq!(rst[33] & 0x04, 0x04); // RST bit set
                assert_eq!(
                    transport_checksum_ipv4(
                        Ipv4Addr::new(1, 1, 1, 1),
                        Ipv4Addr::new(192, 168, 43, 11),
                        IPPROTO_TCP,
                        &rst[20..]
                    ),
                    0
                );
            }
            other => panic!("expected TCP RST for DoT :853, got {other:?}"),
        }
    }

    #[tokio::test]
    async fn socks5_upstream_connect_and_udp_associate_work() {
        // Target TCP echo server
        let tcp_echo = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tcp_echo_addr = tcp_echo.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = tcp_echo.accept().await {
                let mut b = [0u8; 64];
                if let Ok(n) = s.read(&mut b).await {
                    let _ = s.write_all(&b[..n]).await;
                }
            }
        });

        // Target UDP echo server
        let udp_echo = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let udp_echo_addr = udp_echo.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 256];
            if let Ok((n, peer)) = udp_echo.recv_from(&mut b).await {
                let _ = udp_echo.send_to(&b[..n], peer).await;
            }
        });

        // Mock SOCKS5 server supporting RFC 1929 auth, CONNECT (0x01) and UDP ASSOCIATE (0x03)
        let socks_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let socks_addr = socks_listener.local_addr().unwrap();
        tokio::spawn(async move {
            for _ in 0..2 {
                let (mut c, _) = socks_listener.accept().await.unwrap();
                tokio::spawn(async move {
                    let mut g = [0u8; 2];
                    c.read_exact(&mut g).await.unwrap();
                    let mut methods = vec![0u8; usize::from(g[1])];
                    c.read_exact(&mut methods).await.unwrap();
                    assert!(methods.contains(&0x02));
                    c.write_all(&[0x05, 0x02]).await.unwrap();

                    // Read RFC 1929 username/password
                    let mut ver_ulen = [0u8; 2];
                    c.read_exact(&mut ver_ulen).await.unwrap();
                    let mut user = vec![0u8; usize::from(ver_ulen[1])];
                    c.read_exact(&mut user).await.unwrap();
                    let mut plen = [0u8; 1];
                    c.read_exact(&mut plen).await.unwrap();
                    let mut pass = vec![0u8; usize::from(plen[0])];
                    c.read_exact(&mut pass).await.unwrap();
                    assert_eq!(&user, b"vyuser");
                    assert_eq!(&pass, b"vypass");
                    c.write_all(&[0x01, 0x00]).await.unwrap();

                    let mut req = [0u8; 10];
                    c.read_exact(&mut req).await.unwrap();
                    let cmd = req[1];
                    let target_ip = Ipv4Addr::new(req[4], req[5], req[6], req[7]);
                    let target_port = u16::from_be_bytes([req[8], req[9]]);

                    if cmd == 0x01 {
                        let mut out = TcpStream::connect((target_ip, target_port)).await.unwrap();
                        c.write_all(&[0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0])
                            .await
                            .unwrap();
                        let _ = tokio::io::copy_bidirectional(&mut c, &mut out).await;
                    } else if cmd == 0x03 {
                        let relay = UdpSocket::bind("127.0.0.1:0").await.unwrap();
                        let rport = relay.local_addr().unwrap().port();
                        let mut rep = vec![0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0];
                        rep.extend_from_slice(&rport.to_be_bytes());
                        c.write_all(&rep).await.unwrap();

                        let mut ubuf = [0u8; 512];
                        let (n, client_udp_addr) = relay.recv_from(&mut ubuf).await.unwrap();
                        let (dst_target, data) =
                            UdpAssociateSession::decode_udp_frame(&ubuf[..n]).unwrap();
                        let Socks5Target::Addr(dst_sa) = dst_target else {
                            panic!("expected addr");
                        };
                        let upstream_udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
                        upstream_udp.send_to(data, dst_sa).await.unwrap();
                        let (rn, rsrc) = upstream_udp.recv_from(&mut ubuf).await.unwrap();
                        let wrapped = UdpAssociateSession::encode_udp_frame(
                            &Socks5Target::Addr(rsrc),
                            &ubuf[..rn],
                        )
                        .unwrap();
                        relay.send_to(&wrapped, client_udp_addr).await.unwrap();
                        // Hold control TCP open until client drops
                        let mut dummy = [0u8; 1];
                        let _ = c.read(&mut dummy).await;
                    }
                });
            }
        });

        let cfg = Socks5Config {
            server_addr: socks_addr,
            username: "vyuser".to_string(),
            password: "vypass".to_string(),
        };

        // 1. Test SOCKS5 CONNECT
        let mut s = socks5_connect_tcp(&cfg, &Socks5Target::Addr(tcp_echo_addr), 0)
            .await
            .unwrap();
        s.write_all(b"hello-socks5-tcp").await.unwrap();
        let mut rbuf = [0u8; 16];
        s.read_exact(&mut rbuf).await.unwrap();
        assert_eq!(&rbuf, b"hello-socks5-tcp");

        // 2. Test SOCKS5 UDP ASSOCIATE
        let udp_sess = UdpAssociateSession::connect(&cfg, 0).await.unwrap();
        udp_sess
            .send_to(udp_echo_addr, b"hello-socks5-udp")
            .await
            .unwrap();
        let mut uout = [0u8; 64];
        let (un, usrc) = udp_sess.recv_from(&mut uout).await.unwrap();
        assert_eq!(usrc, udp_echo_addr);
        assert_eq!(&uout[..un], b"hello-socks5-udp");
    }

    #[tokio::test]
    async fn fallback_server_handles_pac_http_connect_and_socks5_on_one_port() {
        let target_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let target_addr = target_listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut s, _)) = target_listener.accept().await {
                tokio::spawn(async move {
                    let mut b = [0u8; 128];
                    if let Ok(n) = s.read(&mut b).await {
                        let _ = s.write_all(&b[..n]).await;
                    }
                });
            }
        });

        let cfg = DataplaneConfig {
            tun_fd: -1,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "fallback_only".to_string(),
            vpn_net_handle: 0,
            dns_target: "127.0.0.1:53".to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: true,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start fallback_only engine");
        let fb_addr = engine.fallback_local_addr().expect("fallback local addr");
        assert!(engine.stats_snapshot().fallback_running);

        // 1. GET /proxy.pac
        {
            let mut c = TcpStream::connect(fb_addr).await.unwrap();
            let req = format!(
                "GET /proxy.pac HTTP/1.1\r\nHost: 192.168.43.1:{}\r\n\r\n",
                fb_addr.port()
            );
            c.write_all(req.as_bytes()).await.unwrap();
            let mut resp = Vec::new();
            c.read_to_end(&mut resp).await.unwrap();
            let text = String::from_utf8(resp).unwrap();
            assert!(text.starts_with("HTTP/1.1 200 OK"));
            assert!(text.contains("FindProxyForURL"));
            assert!(text.contains(&format!("192.168.43.1:{}", fb_addr.port())));
        }

        // 2. HTTP CONNECT
        {
            let mut c = TcpStream::connect(fb_addr).await.unwrap();
            let req = format!("CONNECT {target_addr} HTTP/1.1\r\nHost: {target_addr}\r\n\r\n");
            c.write_all(req.as_bytes()).await.unwrap();
            let mut hdr = [0u8; 39];
            c.read_exact(&mut hdr).await.unwrap();
            assert_eq!(&hdr, b"HTTP/1.1 200 Connection Established\r\n\r\n");

            c.write_all(b"via-http-connect").await.unwrap();
            let mut echo = [0u8; 16];
            c.read_exact(&mut echo).await.unwrap();
            assert_eq!(&echo, b"via-http-connect");
        }

        // 3. SOCKS5 CONNECT on the exact same port
        {
            let fb_socks = Socks5Config {
                server_addr: fb_addr,
                username: String::new(),
                password: String::new(),
            };
            let mut c = socks5_connect_tcp(&fb_socks, &Socks5Target::Addr(target_addr), 0)
                .await
                .unwrap();
            c.write_all(b"via-socks5-fb").await.unwrap();
            let mut echo = [0u8; 13];
            c.read_exact(&mut echo).await.unwrap();
            assert_eq!(&echo, b"via-socks5-fb");
        }

        // 4. Closing EgressGate rejects new tunnels and increments droppedGatePackets
        engine
            .update_upstream(0, "127.0.0.1:53", false)
            .expect("close gate");
        {
            let mut c = TcpStream::connect(fb_addr).await.unwrap();
            let req = format!("CONNECT {target_addr} HTTP/1.1\r\n\r\n");
            c.write_all(req.as_bytes()).await.unwrap();
            let mut resp = Vec::new();
            c.read_to_end(&mut resp).await.unwrap();
            let text = String::from_utf8_lossy(&resp);
            assert!(text.contains("503 Service Unavailable"));
        }
        assert!(engine.stats_snapshot().dropped_gate_packets >= 1);

        engine.stop();
    }

    fn create_dgram_socketpair() -> (RawFd, RawFd) {
        let mut fds = [0 as libc::c_int; 2];
        let rc = unsafe {
            libc::socketpair(
                libc::AF_UNIX,
                libc::SOCK_DGRAM | libc::SOCK_NONBLOCK,
                0,
                fds.as_mut_ptr(),
            )
        };
        assert_eq!(rc, 0, "socketpair failed");
        (fds[0], fds[1])
    }

    async fn read_tun_pkt(client_tun: &tokio::io::unix::AsyncFd<std::os::fd::OwnedFd>) -> Vec<u8> {
        use std::os::fd::AsRawFd;
        let mut buf = vec![0u8; 4096];
        tokio::time::timeout(Duration::from_secs(3), async {
            loop {
                let mut guard = client_tun.readable().await.unwrap();
                let fd = guard.get_inner().as_raw_fd();
                let n = unsafe { libc::read(fd, buf.as_mut_ptr().cast(), buf.len()) };
                if n > 0 {
                    buf.truncate(n as usize);
                    return buf;
                }
                guard.clear_ready();
            }
        })
        .await
        .expect("timed out waiting for packet from simulated tunFd")
    }

    async fn write_tun_pkt(
        client_tun: &tokio::io::unix::AsyncFd<std::os::fd::OwnedFd>,
        pkt: &[u8],
    ) {
        use std::os::fd::AsRawFd;
        let guard = client_tun.writable().await.unwrap();
        let fd = guard.get_inner().as_raw_fd();
        let n = unsafe { libc::write(fd, pkt.as_ptr().cast(), pkt.len()) };
        assert_eq!(n, pkt.len() as isize);
    }

    #[tokio::test]
    async fn end_to_end_engine_over_simulated_tun_socketpair() {
        use std::os::fd::{FromRawFd, OwnedFd};

        // 1. Mock internal VPN DNS server (stands in for 172.19.0.2:53)
        let mock_dns = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let mock_dns_addr = mock_dns.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 512];
            if let Ok((n, peer)) = mock_dns.recv_from(&mut b).await {
                let mut reply = b[..n].to_vec();
                reply.extend_from_slice(b"-FAKEIP-198.18.0.10");
                let _ = mock_dns.send_to(&reply, peer).await;
            }
        });

        // 2. Mock external UDP server
        let udp_srv = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let udp_srv_addr = udp_srv.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 512];
            if let Ok((n, peer)) = udp_srv.recv_from(&mut b).await {
                let mut out = b"UDP_ACK:".to_vec();
                out.extend_from_slice(&b[..n]);
                let _ = udp_srv.send_to(&out, peer).await;
            }
        });

        // 3. Mock external TCP server
        let tcp_srv = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tcp_srv_addr = tcp_srv.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = tcp_srv.accept().await {
                let mut b = [0u8; 64];
                let n = s.read(&mut b).await.unwrap();
                assert_eq!(&b[..n], b"PING_OVER_SMOLTCP");
                s.write_all(b"PONG_FROM_UPSTREAM").await.unwrap();
                let _ = s.shutdown().await;
            }
        });

        let (client_raw_fd, engine_tun_fd) = create_dgram_socketpair();
        let client_tun =
            unsafe { tokio::io::unix::AsyncFd::register(OwnedFd::from_raw_fd(client_raw_fd)) }
                .unwrap();

        let cfg = DataplaneConfig {
            tun_fd: engine_tun_fd,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 0,
            dns_target: mock_dns_addr.to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start dataplane engine");

        // A. ICMP Echo through tunFd -> synthetic Echo Reply with TTL=64
        let ping_pkt = make_icmpv4_echo_request(
            Ipv4Addr::new(192, 168, 43, 50),
            Ipv4Addr::new(8, 8, 8, 8),
            0x42,
            1,
            b"tun-icmp-check",
        );
        write_tun_pkt(&client_tun, &ping_pkt).await;
        let pong_pkt = read_tun_pkt(&client_tun).await;
        assert_eq!(pong_pkt[8], 64);
        assert_eq!(pong_pkt[20], 0);
        assert_eq!(&pong_pkt[28..], b"tun-icmp-check");

        // B. DoT :853 TCP SYN -> immediate TCP RST
        let dot_syn = make_ipv4_tcp_syn(
            "192.168.43.50:53000".parse().unwrap(),
            "8.8.8.8:853".parse().unwrap(),
            100,
            Some(1460),
            0x02,
            0,
            &[],
        );
        write_tun_pkt(&client_tun, &dot_syn).await;
        let dot_rst = read_tun_pkt(&client_tun).await;
        assert_eq!(dot_rst[8], 64);
        assert_ne!(dot_rst[33] & 0x04, 0);

        // C. UDP *:53 hijack: client queries 8.8.8.8:53 -> forwarded to mock_dns_addr -> reply spoofed from 8.8.8.8:53
        let client_dns_src: SocketAddr = "192.168.43.50:54053".parse().unwrap();
        let external_dns: SocketAddr = "8.8.8.8:53".parse().unwrap();
        let dns_query_pkt =
            build_udp_ip_packet(client_dns_src, external_dns, b"Q:keqdroid.test").unwrap();
        write_tun_pkt(&client_tun, &dns_query_pkt).await;
        let dns_resp_pkt = read_tun_pkt(&client_tun).await;
        assert_eq!(dns_resp_pkt[8], 64);
        let parsed_dns = parse_udp_packet(&dns_resp_pkt).expect("valid UDP DNS reply");
        assert_eq!(parsed_dns.src, external_dns);
        assert_eq!(parsed_dns.dst, client_dns_src);
        assert_eq!(parsed_dns.payload, b"Q:keqdroid.test-FAKEIP-198.18.0.10");

        // D. Regular UDP NAT flow
        let client_udp_src: SocketAddr = "192.168.43.50:55000".parse().unwrap();
        let udp_pkt = build_udp_ip_packet(client_udp_src, udp_srv_addr, b"game-frame").unwrap();
        write_tun_pkt(&client_tun, &udp_pkt).await;
        let udp_reply_pkt = read_tun_pkt(&client_tun).await;
        assert_eq!(udp_reply_pkt[8], 64);
        let parsed_udp = parse_udp_packet(&udp_reply_pkt).expect("valid UDP NAT reply");
        assert_eq!(parsed_udp.src, udp_srv_addr);
        assert_eq!(parsed_udp.dst, client_udp_src);
        assert_eq!(parsed_udp.payload, b"UDP_ACK:game-frame");

        // E. Full TCP 3-way handshake + data relay through smoltcp AnyIP + clamped SYN-ACK MSS=1360
        let client_tcp_src: SocketAddr = "192.168.43.50:56000".parse().unwrap();
        let client_isn: u32 = 10_000;
        let syn_pkt = make_ipv4_tcp_syn(
            client_tcp_src,
            tcp_srv_addr,
            client_isn,
            Some(1460),
            0x02,
            0,
            &[],
        );
        write_tun_pkt(&client_tun, &syn_pkt).await;

        let syn_ack = read_tun_pkt(&client_tun).await;
        assert_eq!(syn_ack[8], 64);
        let sa_ihl = ((syn_ack[0] & 0x0f) as usize) * 4;
        let sa_tcp = &syn_ack[sa_ihl..];
        assert_eq!(sa_tcp[13] & 0x12, 0x12); // SYN | ACK
        let server_isn = u32::from_be_bytes([sa_tcp[4], sa_tcp[5], sa_tcp[6], sa_tcp[7]]);
        let acked = u32::from_be_bytes([sa_tcp[8], sa_tcp[9], sa_tcp[10], sa_tcp[11]]);
        assert_eq!(acked, client_isn + 1);
        // Verify SYN-ACK MSS option was clamped to 1360 (MTU 1400 - 40)
        assert_eq!(sa_tcp[20], 2);
        assert_eq!(sa_tcp[21], 4);
        assert_eq!(u16::from_be_bytes([sa_tcp[22], sa_tcp[23]]), 1360);

        // Send 3rd handshake ACK + PSH payload
        let psh_ack = make_ipv4_tcp_syn(
            client_tcp_src,
            tcp_srv_addr,
            client_isn + 1,
            None,
            0x18, // PSH | ACK
            server_isn + 1,
            b"PING_OVER_SMOLTCP",
        );
        write_tun_pkt(&client_tun, &psh_ack).await;

        // Read TCP packets until we receive the payload "PONG_FROM_UPSTREAM"
        let mut collected = Vec::new();
        for _ in 0..6 {
            let seg_pkt = read_tun_pkt(&client_tun).await;
            assert_eq!(seg_pkt[8], 64);
            let ihl = ((seg_pkt[0] & 0x0f) as usize) * 4;
            let tlen = usize::from(u16::from_be_bytes([seg_pkt[2], seg_pkt[3]]));
            let tcp = &seg_pkt[ihl..tlen];
            let doff = ((tcp[12] >> 4) as usize) * 4;
            if tlen > ihl + doff {
                collected.extend_from_slice(&tcp[doff..]);
                if collected == b"PONG_FROM_UPSTREAM" {
                    break;
                }
            }
        }
        assert_eq!(collected, b"PONG_FROM_UPSTREAM");

        // F. Close EgressGate via update_upstream -> packets dropped immediately
        engine
            .update_upstream(99, &mock_dns_addr.to_string(), false)
            .expect("close gate");
        tokio::time::sleep(Duration::from_millis(30)).await;
        write_tun_pkt(&client_tun, &ping_pkt).await;
        tokio::time::sleep(Duration::from_millis(50)).await;

        let snap = engine.stats_snapshot();
        assert!(snap.tx_bytes > 0);
        assert!(snap.rx_bytes > 0);
        assert!(snap.dropped_gate_packets >= 1);

        engine.stop();
    }

    #[tokio::test]
    async fn tcp_dns_53_hijack_and_dual_stack_ipv6_over_tun() {
        use std::os::fd::{FromRawFd, OwnedFd};

        // Mock TCP DNS server standing in for 172.19.0.2:53
        let tcp_dns = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tcp_dns_addr = tcp_dns.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = tcp_dns.accept().await {
                let mut b = [0u8; 64];
                let n = s.read(&mut b).await.unwrap();
                assert_eq!(&b[..n], b"TCP_DNS_QUERY");
                s.write_all(b"TCP_DNS_FAKEIP_RESP").await.unwrap();
                let _ = s.shutdown().await;
            }
        });

        let (client_raw_fd, engine_tun_fd) = create_dgram_socketpair();
        let client_tun =
            unsafe { tokio::io::unix::AsyncFd::register(OwnedFd::from_raw_fd(client_raw_fd)) }
                .unwrap();

        let cfg = DataplaneConfig {
            tun_fd: engine_tun_fd,
            mtu: 1400,
            ipv6_enabled: true,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 0,
            dns_target: tcp_dns_addr.to_string(),
            block_dot_853: true,
            udp_nat_mode: "per_dst".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start dual-stack engine");

        // 1. ICMPv6 Echo Request over Dual-Stack tunFd -> ICMPv6 Echo Reply with HLIM=64
        let c6: Ipv6Addr = "2001:db8:1::77".parse().unwrap();
        let d6: Ipv6Addr = "2606:4700:4700::1111".parse().unwrap();
        let ping6 = make_icmpv6_echo_request(c6, d6, 0x99, 2, b"dualstack-v6");
        write_tun_pkt(&client_tun, &ping6).await;
        let pong6 = read_tun_pkt(&client_tun).await;
        assert_eq!(pong6[7], 64);
        assert_eq!(pong6[40], 129);
        assert_eq!(&pong6[48..], b"dualstack-v6");

        // 2. Client connects via TCP to 1.1.1.1:53 -> intercepted to tcp_dns_addr -> response spoofed from 1.1.1.1:53
        let c_addr: SocketAddr = "192.168.43.77:57053".parse().unwrap();
        let public_dns: SocketAddr = "1.1.1.1:53".parse().unwrap();
        let isn: u32 = 50_000;
        let syn = make_ipv4_tcp_syn(c_addr, public_dns, isn, Some(1460), 0x02, 0, &[]);
        write_tun_pkt(&client_tun, &syn).await;

        let syn_ack = read_tun_pkt(&client_tun).await;
        assert_eq!(&syn_ack[12..16], &[1, 1, 1, 1]);
        let sa_ihl = ((syn_ack[0] & 0x0f) as usize) * 4;
        let sa_tcp = &syn_ack[sa_ihl..];
        let srv_isn = u32::from_be_bytes([sa_tcp[4], sa_tcp[5], sa_tcp[6], sa_tcp[7]]);

        let psh_ack = make_ipv4_tcp_syn(
            c_addr,
            public_dns,
            isn + 1,
            None,
            0x18,
            srv_isn + 1,
            b"TCP_DNS_QUERY",
        );
        write_tun_pkt(&client_tun, &psh_ack).await;

        let mut got = Vec::new();
        for _ in 0..6 {
            let pkt = read_tun_pkt(&client_tun).await;
            assert_eq!(&pkt[12..16], &[1, 1, 1, 1]);
            let ihl = ((pkt[0] & 0x0f) as usize) * 4;
            let tlen = usize::from(u16::from_be_bytes([pkt[2], pkt[3]]));
            let tcp = &pkt[ihl..tlen];
            let doff = ((tcp[12] >> 4) as usize) * 4;
            if tlen > ihl + doff {
                got.extend_from_slice(&tcp[doff..]);
                if got == b"TCP_DNS_FAKEIP_RESP" {
                    break;
                }
            }
        }
        assert_eq!(got, b"TCP_DNS_FAKEIP_RESP");

        engine.stop();
    }

    #[test]
    fn async_tun_register_error_reports_fd_details_and_preserves_fd_ownership() {
        use std::os::fd::AsRawFd;

        // /dev/null is not epollable (EPERM), so AsyncFd::register must fail with rich fd diagnostics
        // AND must leave the caller's fd open so Kotlin's cleanup never triggers an fdsan double-close.
        let file = std::fs::File::open("/dev/null").expect("open /dev/null");
        let raw_fd = file.as_raw_fd();

        let cfg = DataplaneConfig {
            tun_fd: raw_fd,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 0,
            dns_target: "172.19.0.2:53".to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let err = DataplaneEngine::start(cfg)
            .err()
            .expect("starting on non-epollable /dev/null must fail");
        assert!(
            err.contains("AsyncFd::register failed"),
            "unexpected err: {err}"
        );
        assert!(
            err.contains(&format!("fd={raw_fd}")),
            "missing fd in err: {err}"
        );
        assert!(err.contains("/dev/null"), "missing target in err: {err}");

        // Verify fd is still valid and was NOT closed inside Rust
        let flags_after = unsafe { libc::fcntl(raw_fd, libc::F_GETFL) };
        assert!(
            flags_after >= 0,
            "Rust must not close raw_fd on start failure"
        );
        drop(file);

        crate::set_last_start_error(err.clone());
        assert_eq!(crate::get_last_start_error(), err);
    }

    #[test]
    fn engine_handle_registry_lifecycle_and_safety() {
        let make_fallback_cfg = || DataplaneConfig {
            tun_fd: -1,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "fallback_only".to_string(),
            vpn_net_handle: 0,
            dns_target: "127.0.0.1:53".to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: true,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let e1 = DataplaneEngine::start(make_fallback_cfg()).expect("start engine 1");
        let e2 = DataplaneEngine::start(make_fallback_cfg()).expect("start engine 2");

        let h1 = crate::register_engine(e1);
        let h2 = crate::register_engine(e2);
        assert!(h1 >= 1, "handle 1 must be positive, got {h1}");
        assert!(h2 > h1, "handles must strictly increase: h1={h1}, h2={h2}");

        // Invalid / unknown handles must never resolve or panic
        assert!(crate::get_engine(0).is_none());
        assert!(crate::get_engine(-1).is_none());
        assert!(crate::get_engine(i64::MIN).is_none());
        assert!(crate::get_engine(i64::MAX).is_none());
        assert!(crate::get_engine(h2 + 10_000).is_none());
        assert!(crate::remove_engine(0).is_none());
        assert!(crate::remove_engine(-42).is_none());

        // Valid handle supports update_upstream and stats_json safely
        let got1 = crate::get_engine(h1).expect("h1 must be registered");
        got1.update_upstream(777, "172.19.0.2:53", true)
            .expect("update_upstream on registered handle");
        let stats_val: serde_json::Value =
            serde_json::from_str(&got1.stats_json()).expect("valid stats JSON");
        assert_eq!(stats_val["fallbackRunning"], true);
        drop(got1);

        // Removing handle is idempotent and cleanly stops the engine without affecting h2
        let removed1 = crate::remove_engine(h1).expect("first remove of h1 succeeds");
        removed1.stop();
        assert!(crate::get_engine(h1).is_none());
        assert!(crate::remove_engine(h1).is_none());

        assert!(crate::get_engine(h2).is_some());
        let removed2 = crate::remove_engine(h2).expect("first remove of h2 succeeds");
        removed2.stop();
        assert!(crate::remove_engine(h2).is_none());
    }

    #[tokio::test]
    async fn egress_gate_closed_drops_traffic_and_blocks_egress() {
        use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

        let mock_dns = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let mock_dns_addr = mock_dns.local_addr().unwrap();

        let mock_udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let mock_udp_addr = mock_udp.local_addr().unwrap();

        let (client_raw_fd, engine_tun_fd) = create_dgram_socketpair();
        let client_tun =
            unsafe { tokio::io::unix::AsyncFd::register(OwnedFd::from_raw_fd(client_raw_fd)) }
                .unwrap();

        let cfg = DataplaneConfig {
            tun_fd: engine_tun_fd,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 0,
            dns_target: mock_dns_addr.to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: false,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start engine with closed gate");

        let client_ip = Ipv4Addr::new(192, 168, 43, 60);
        let icmp_pkt =
            make_icmpv4_echo_request(client_ip, Ipv4Addr::new(8, 8, 8, 8), 1, 1, b"gate");
        let dns_pkt = build_udp_ip_packet(
            SocketAddr::new(client_ip.into(), 50053),
            "8.8.8.8:53".parse().unwrap(),
            b"blocked-dns",
        )
        .unwrap();
        let udp_pkt = build_udp_ip_packet(
            SocketAddr::new(client_ip.into(), 50054),
            mock_udp_addr,
            b"blocked-udp",
        )
        .unwrap();
        let tcp_syn = make_ipv4_tcp_syn(
            SocketAddr::new(client_ip.into(), 50055),
            "1.1.1.1:443".parse().unwrap(),
            100,
            Some(1460),
            0x02,
            0,
            &[],
        );

        write_tun_pkt(&client_tun, &icmp_pkt).await;
        write_tun_pkt(&client_tun, &dns_pkt).await;
        write_tun_pkt(&client_tun, &udp_pkt).await;
        write_tun_pkt(&client_tun, &tcp_syn).await;

        let mut dropped = 0u64;
        for _ in 0..100 {
            dropped = engine.stats_snapshot().dropped_gate_packets;
            if dropped >= 4 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        assert_eq!(
            dropped, 4,
            "all 4 IPv4 packets must be dropped by closed gate"
        );

        // Nothing may escape to upstream DNS or UDP servers
        let mut buf = [0u8; 256];
        assert!(
            tokio::time::timeout(Duration::from_millis(120), mock_dns.recv_from(&mut buf))
                .await
                .is_err(),
            "DNS query must not leave device while gate is closed"
        );
        assert!(
            tokio::time::timeout(Duration::from_millis(120), mock_udp.recv_from(&mut buf))
                .await
                .is_err(),
            "UDP packet must not leave device while gate is closed"
        );

        // No synthetic replies should be written back to client_tun
        let n = unsafe {
            libc::read(
                client_tun.get_ref().as_raw_fd(),
                buf.as_mut_ptr().cast(),
                buf.len(),
            )
        };
        assert_eq!(n, -1, "client_tun must remain silent while gate is closed");
        assert_eq!(
            std::io::Error::last_os_error().kind(),
            std::io::ErrorKind::WouldBlock
        );

        engine.stop();
    }

    #[tokio::test]
    async fn update_upstream_hot_repinning_switches_dns_handle_and_gate() {
        use std::os::fd::{FromRawFd, OwnedFd};

        let dns1 = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let dns1_addr = dns1.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 512];
            while let Ok((n, peer)) = dns1.recv_from(&mut b).await {
                let mut reply = b"DNS1:".to_vec();
                reply.extend_from_slice(&b[..n]);
                let _ = dns1.send_to(&reply, peer).await;
            }
        });

        let dns2_udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let dns2_udp_addr = dns2_udp.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 512];
            while let Ok((n, peer)) = dns2_udp.recv_from(&mut b).await {
                let mut reply = b"DNS2_UDP:".to_vec();
                reply.extend_from_slice(&b[..n]);
                let _ = dns2_udp.send_to(&reply, peer).await;
            }
        });

        let dns3_tcp = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let dns3_tcp_addr = dns3_tcp.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = dns3_tcp.accept().await {
                let mut b = [0u8; 64];
                if let Ok(n) = s.read(&mut b).await {
                    let mut reply = b"DNS3_TCP:".to_vec();
                    reply.extend_from_slice(&b[..n]);
                    let _ = s.write_all(&reply).await;
                    let _ = s.shutdown().await;
                }
            }
        });

        let udp_srv = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let udp_srv_addr = udp_srv.local_addr().unwrap();
        tokio::spawn(async move {
            let mut b = [0u8; 512];
            while let Ok((n, peer)) = udp_srv.recv_from(&mut b).await {
                let mut reply = b"UDP:".to_vec();
                reply.extend_from_slice(&b[..n]);
                let _ = udp_srv.send_to(&reply, peer).await;
            }
        });

        let (client_raw_fd, engine_tun_fd) = create_dgram_socketpair();
        let client_tun =
            unsafe { tokio::io::unix::AsyncFd::register(OwnedFd::from_raw_fd(client_raw_fd)) }
                .unwrap();

        let cfg = DataplaneConfig {
            tun_fd: engine_tun_fd,
            mtu: 1400,
            ipv6_enabled: false,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 100,
            dns_target: dns1_addr.to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: false,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start engine for hot re-pinning");
        let client_dns: SocketAddr = "192.168.43.80:53100".parse().unwrap();
        let external_dns: SocketAddr = "8.8.8.8:53".parse().unwrap();

        // 1. Gate starts closed -> DNS query dropped
        let q0 = build_udp_ip_packet(client_dns, external_dns, b"while-closed").unwrap();
        write_tun_pkt(&client_tun, &q0).await;
        for _ in 0..50 {
            if engine.stats_snapshot().dropped_gate_packets >= 1 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        assert!(engine.stats_snapshot().dropped_gate_packets >= 1);

        // 2. Open gate targeting dns1
        engine
            .update_upstream(100, &dns1_addr.to_string(), true)
            .expect("open gate on dns1");
        let q1 = build_udp_ip_packet(client_dns, external_dns, b"first").unwrap();
        write_tun_pkt(&client_tun, &q1).await;
        let r1 = read_tun_pkt(&client_tun).await;
        let parsed1 = parse_udp_packet(&r1).expect("dns1 reply");
        assert_eq!(parsed1.payload, b"DNS1:first");

        // 3. Hot re-pin #1: change vpn_net_handle (100 -> 200, increments epoch) and switch dns_target to dns2_udp
        engine
            .update_upstream(200, &dns2_udp_addr.to_string(), true)
            .expect("hot re-pin to dns2_udp");

        // Verify UDP *:53 hijack continues cleanly after epoch increment
        let q2 = build_udp_ip_packet(client_dns, external_dns, b"second").unwrap();
        write_tun_pkt(&client_tun, &q2).await;
        let r2 = read_tun_pkt(&client_tun).await;
        let parsed2 = parse_udp_packet(&r2).expect("dns2_udp reply after hot re-pinning");
        assert_eq!(parsed2.payload, b"DNS2_UDP:second");

        // Verify UDP NAT continues cleanly on the new epoch
        let client_udp: SocketAddr = "192.168.43.80:55200".parse().unwrap();
        let u_pkt = build_udp_ip_packet(client_udp, udp_srv_addr, b"post-repin").unwrap();
        write_tun_pkt(&client_tun, &u_pkt).await;
        let u_resp = read_tun_pkt(&client_tun).await;
        let parsed_u = parse_udp_packet(&u_resp).expect("post-repin UDP reply");
        assert_eq!(parsed_u.payload, b"UDP:post-repin");

        // 4. Hot re-pin #2: switch to dns3_tcp and verify TCP *:53 hijack
        engine
            .update_upstream(300, &dns3_tcp_addr.to_string(), true)
            .expect("hot re-pin to dns3_tcp");

        let tcp_client: SocketAddr = "192.168.43.80:57253".parse().unwrap();
        let isn: u32 = 80_000;
        let syn = make_ipv4_tcp_syn(tcp_client, external_dns, isn, Some(1460), 0x02, 0, &[]);
        write_tun_pkt(&client_tun, &syn).await;
        let syn_ack = read_tun_pkt(&client_tun).await;
        let sa_ihl = ((syn_ack[0] & 0x0f) as usize) * 4;
        let sa_tcp = &syn_ack[sa_ihl..];
        let srv_isn = u32::from_be_bytes([sa_tcp[4], sa_tcp[5], sa_tcp[6], sa_tcp[7]]);

        let psh_ack = make_ipv4_tcp_syn(
            tcp_client,
            external_dns,
            isn + 1,
            None,
            0x18,
            srv_isn + 1,
            b"third",
        );
        write_tun_pkt(&client_tun, &psh_ack).await;

        let mut got = Vec::new();
        for _ in 0..6 {
            let pkt = read_tun_pkt(&client_tun).await;
            let ihl = ((pkt[0] & 0x0f) as usize) * 4;
            let tlen = usize::from(u16::from_be_bytes([pkt[2], pkt[3]]));
            let tcp = &pkt[ihl..tlen];
            let doff = ((tcp[12] >> 4) as usize) * 4;
            if tlen > ihl + doff {
                got.extend_from_slice(&tcp[doff..]);
                if got == b"DNS3_TCP:third" {
                    break;
                }
            }
        }
        assert_eq!(got, b"DNS3_TCP:third");

        // 5. Invalid DNS target must return Err without breaking engine
        assert!(engine
            .update_upstream(300, "invalid-dns-target", true)
            .is_err());

        // 6. Close gate again -> subsequent traffic dropped
        engine
            .update_upstream(0, &dns2_udp_addr.to_string(), false)
            .expect("close gate again");
        let dropped_before = engine.stats_snapshot().dropped_gate_packets;
        let q3 = build_udp_ip_packet(client_dns, external_dns, b"after-close").unwrap();
        write_tun_pkt(&client_tun, &q3).await;
        for _ in 0..50 {
            if engine.stats_snapshot().dropped_gate_packets > dropped_before {
                break;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        assert!(engine.stats_snapshot().dropped_gate_packets > dropped_before);

        // 7. Reopen gate with a new vpn_net_handle -> UDP DNS :53 recovers cleanly
        engine
            .update_upstream(400, &dns2_udp_addr.to_string(), true)
            .expect("reopen gate after reconnect");
        let q4 = build_udp_ip_packet(client_dns, external_dns, b"reopened").unwrap();
        write_tun_pkt(&client_tun, &q4).await;
        let mut reopened_payload = None;
        for _ in 0..8 {
            let pkt = read_tun_pkt(&client_tun).await;
            if let Some(udp) = parse_udp_packet(&pkt) {
                if udp.src == external_dns && udp.dst == client_dns {
                    reopened_payload = Some(udp.payload.to_vec());
                    break;
                }
            }
        }
        assert_eq!(
            reopened_payload.as_deref(),
            Some(&b"DNS2_UDP:reopened"[..]),
            "dns2_udp reply after reopen"
        );

        engine.stop();
    }

    #[tokio::test]
    async fn socks5_rfc1929_auth_success_and_rejection() {
        let tcp_echo = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tcp_echo_addr = tcp_echo.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = tcp_echo.accept().await {
                let mut b = [0u8; 64];
                if let Ok(n) = s.read(&mut b).await {
                    let _ = s.write_all(&b[..n]).await;
                }
            }
        });

        let socks_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let socks_addr = socks_listener.local_addr().unwrap();
        tokio::spawn(async move {
            for _ in 0..3 {
                let (mut c, _) = socks_listener.accept().await.unwrap();
                tokio::spawn(async move {
                    let mut g = [0u8; 2];
                    if c.read_exact(&mut g).await.is_err() {
                        return;
                    }
                    let mut methods = vec![0u8; usize::from(g[1])];
                    if c.read_exact(&mut methods).await.is_err() {
                        return;
                    }
                    if !methods.contains(&0x02) {
                        let _ = c.write_all(&[0x05, 0xff]).await;
                        return;
                    }
                    c.write_all(&[0x05, 0x02]).await.unwrap();

                    let mut hdr = [0u8; 2];
                    c.read_exact(&mut hdr).await.unwrap();
                    assert_eq!(hdr[0], 0x01);
                    let mut user = vec![0u8; usize::from(hdr[1])];
                    c.read_exact(&mut user).await.unwrap();
                    let mut plen = [0u8; 1];
                    c.read_exact(&mut plen).await.unwrap();
                    let mut pass = vec![0u8; usize::from(plen[0])];
                    c.read_exact(&mut pass).await.unwrap();

                    if user == b"alice" && pass == b"secret123" {
                        c.write_all(&[0x01, 0x00]).await.unwrap();
                        let mut req = [0u8; 10];
                        c.read_exact(&mut req).await.unwrap();
                        let target_ip = Ipv4Addr::new(req[4], req[5], req[6], req[7]);
                        let target_port = u16::from_be_bytes([req[8], req[9]]);
                        let mut out = TcpStream::connect((target_ip, target_port)).await.unwrap();
                        c.write_all(&[0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0])
                            .await
                            .unwrap();
                        let _ = tokio::io::copy_bidirectional(&mut c, &mut out).await;
                    } else {
                        let _ = c.write_all(&[0x01, 0x01]).await;
                    }
                });
            }
        });

        // 1. Valid RFC 1929 credentials succeed
        let ok_cfg = Socks5Config {
            server_addr: socks_addr,
            username: "alice".to_string(),
            password: "secret123".to_string(),
        };
        let mut s = socks5_connect_tcp(&ok_cfg, &Socks5Target::Addr(tcp_echo_addr), 0)
            .await
            .expect("valid RFC 1929 auth must succeed");
        s.write_all(b"rfc1929-ok").await.unwrap();
        let mut echo = [0u8; 10];
        s.read_exact(&mut echo).await.unwrap();
        assert_eq!(&echo, b"rfc1929-ok");

        // 2. Wrong password rejected with PermissionDenied
        let bad_pass_cfg = Socks5Config {
            server_addr: socks_addr,
            username: "alice".to_string(),
            password: "wrong".to_string(),
        };
        let err = socks5_connect_tcp(&bad_pass_cfg, &Socks5Target::Addr(tcp_echo_addr), 0)
            .await
            .expect_err("wrong RFC 1929 password must fail");
        assert_eq!(err.kind(), std::io::ErrorKind::PermissionDenied);

        // 3. No credentials offered when server requires 0x02 -> PermissionDenied (0xFF)
        let no_auth_cfg = Socks5Config {
            server_addr: socks_addr,
            username: String::new(),
            password: String::new(),
        };
        let err_no_auth = socks5_connect_tcp(&no_auth_cfg, &Socks5Target::Addr(tcp_echo_addr), 0)
            .await
            .expect_err("missing auth method must be rejected");
        assert_eq!(err_no_auth.kind(), std::io::ErrorKind::PermissionDenied);
    }

    #[tokio::test]
    async fn malformed_and_truncated_ip_packets_do_not_panic() {
        use std::os::fd::{FromRawFd, OwnedFd};

        let mut truncated_mss_tcp = vec![0u8; 42];
        truncated_mss_tcp[0] = 0x45;
        truncated_mss_tcp[2..4].copy_from_slice(&42u16.to_be_bytes());
        truncated_mss_tcp[9] = IPPROTO_TCP;
        truncated_mss_tcp[32] = 6 << 4; // 24-byte TCP header (claims 4 bytes of options, only 2 exist)
        truncated_mss_tcp[33] = 0x02; // SYN
        truncated_mss_tcp[40] = 2; // MSS option kind
        truncated_mss_tcp[41] = 4; // MSS option len, missing 2 value bytes

        let mut bad_udp_len = vec![0u8; 28];
        bad_udp_len[0] = 0x45;
        bad_udp_len[2..4].copy_from_slice(&28u16.to_be_bytes());
        bad_udp_len[9] = 17;
        bad_udp_len[24..26].copy_from_slice(&9999u16.to_be_bytes());

        let mut bad_ipv6_len = vec![0u8; 42];
        bad_ipv6_len[0] = 0x60;
        bad_ipv6_len[4..6].copy_from_slice(&65535u16.to_be_bytes());
        bad_ipv6_len[6] = IPPROTO_TCP;

        let malformed_samples: Vec<Vec<u8>> = vec![
            vec![],
            vec![0x00],
            vec![0x45],
            vec![0x60],
            vec![0xff],
            vec![0x45; 10],
            vec![0x45; 19],
            {
                // IPv4 IHL < 5
                let mut p = vec![0u8; 20];
                p[0] = 0x42;
                p
            },
            {
                // IPv4 IHL = 15 (60 bytes) with only 20 bytes present
                let mut p = vec![0u8; 20];
                p[0] = 0x4f;
                p[9] = IPPROTO_TCP;
                p
            },
            {
                // IPv4 total_len smaller than header
                let mut p = vec![0u8; 24];
                p[0] = 0x45;
                p[2..4].copy_from_slice(&10u16.to_be_bytes());
                p[9] = 17;
                p
            },
            {
                // IPv4 ICMP truncated header
                let mut p = vec![0u8; 24];
                p[0] = 0x45;
                p[2..4].copy_from_slice(&24u16.to_be_bytes());
                p[9] = IPPROTO_ICMP;
                p[20] = 8;
                p
            },
            {
                // IPv4 TCP with data_offset = 0
                let mut p = vec![0u8; 40];
                p[0] = 0x45;
                p[2..4].copy_from_slice(&40u16.to_be_bytes());
                p[9] = IPPROTO_TCP;
                p[32] = 0;
                p
            },
            truncated_mss_tcp,
            bad_udp_len,
            vec![0x60; 20],
            vec![0x60; 39],
            bad_ipv6_len,
            {
                // IPv6 truncated ICMPv6
                let mut p = vec![0u8; 42];
                p[0] = 0x60;
                p[4..6].copy_from_slice(&2u16.to_be_bytes());
                p[6] = IPPROTO_ICMPV6;
                p[40] = 128;
                p
            },
        ];

        // 1. Direct parser/handler resilience
        let stats = SharedStats::new();
        for pkt in &malformed_samples {
            let mut copy = pkt.clone();
            let _ = clamp_tcp_mss(&mut copy, 1400);
            let _ = handle_icmp_packet(pkt, true, &stats);
            let _ = check_mtu_and_build_ptb(pkt, 1400, TUN_ROUTER_IPV4, TUN_ROUTER_IPV6);
            let _ = inspect_dot_853(pkt, true);
            let _ = parse_udp_packet(pkt);
        }

        // 2. Live reactor resilience: feed all non-empty malformed frames, then confirm valid ICMP still succeeds
        let (client_raw_fd, engine_tun_fd) = create_dgram_socketpair();
        let client_tun =
            unsafe { tokio::io::unix::AsyncFd::register(OwnedFd::from_raw_fd(client_raw_fd)) }
                .unwrap();

        let cfg = DataplaneConfig {
            tun_fd: engine_tun_fd,
            mtu: 1400,
            ipv6_enabled: true,
            upstream_mode: "vpn".to_string(),
            vpn_net_handle: 0,
            dns_target: "127.0.0.1:53".to_string(),
            block_dot_853: true,
            udp_nat_mode: "eim".to_string(),
            egress_gate_open: true,
            socks5_addr: String::new(),
            socks5_user: String::new(),
            socks5_pass: String::new(),
            fallback_enabled: false,
            fallback_listen_addr: "127.0.0.1:0".to_string(),
        };

        let engine = DataplaneEngine::start(cfg).expect("start engine for fuzz resilience");
        for pkt in &malformed_samples {
            if !pkt.is_empty() {
                write_tun_pkt(&client_tun, pkt).await;
            }
        }

        let valid_ping = make_icmpv4_echo_request(
            Ipv4Addr::new(192, 168, 43, 99),
            Ipv4Addr::new(1, 1, 1, 1),
            0x77,
            3,
            b"still-alive",
        );
        write_tun_pkt(&client_tun, &valid_ping).await;
        let reply = read_tun_pkt(&client_tun).await;
        assert_eq!(reply[8], 64);
        assert_eq!(reply[20], 0);
        assert_eq!(&reply[28..], b"still-alive");

        engine.stop();
    }
}
