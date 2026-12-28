use std::io;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};
use std::os::fd::AsRawFd;
use std::time::Duration;

use socket2::{Domain, Protocol, SockAddr, Socket, Type};
use tokio::net::{TcpSocket, TcpStream, UdpSocket};

pub const NORMALIZED_HOP_LIMIT: u8 = 64;
const TCP_CONNECT_TIMEOUT: Duration = Duration::from_secs(10);

#[cfg(target_os = "android")]
mod imp {
    use std::io;
    use std::os::fd::RawFd;
    use std::sync::OnceLock;

    type AndroidSetSockNetworkFn = unsafe extern "C" fn(u64, libc::c_int) -> libc::c_int;

    static SET_SOCK_NETWORK: OnceLock<Result<AndroidSetSockNetworkFn, String>> = OnceLock::new();

    fn resolve_setsocknetwork() -> Result<AndroidSetSockNetworkFn, io::Error> {
        let res = SET_SOCK_NETWORK.get_or_init(|| unsafe {
            let handle = libc::dlopen(c"libandroid.so".as_ptr(), libc::RTLD_NOW);
            if handle.is_null() {
                return Err("dlopen(libandroid.so) returned null".to_string());
            }
            let sym = libc::dlsym(handle, c"android_setsocknetwork".as_ptr());
            if sym.is_null() {
                return Err("dlsym(android_setsocknetwork) returned null".to_string());
            }
            let func: AndroidSetSockNetworkFn = std::mem::transmute(sym);
            Ok(func)
        });

        match res {
            Ok(f) => Ok(*f),
            Err(msg) => Err(io::Error::new(io::ErrorKind::Unsupported, msg.clone())),
        }
    }

    pub fn bind_socket_to_network(fd: RawFd, net_handle: u64) -> io::Result<()> {
        if fd < 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid socket fd",
            ));
        }
        if net_handle == 0 {
            return Ok(());
        }
        let func = resolve_setsocknetwork()?;
        let rc = unsafe { func(net_handle, fd) };
        if rc == 0 {
            Ok(())
        } else if rc < 0 {
            Err(io::Error::from_raw_os_error(-rc))
        } else {
            Err(io::Error::last_os_error())
        }
    }
}

#[cfg(not(target_os = "android"))]
mod imp {
    use std::io;
    use std::os::fd::RawFd;

    pub fn bind_socket_to_network(fd: RawFd, _net_handle: u64) -> io::Result<()> {
        if fd < 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid socket fd",
            ));
        }
        Ok(())
    }
}

pub use imp::bind_socket_to_network;

pub fn configure_egress_socket_hop_limit(socket: &Socket, is_ipv6: bool) -> io::Result<()> {
    let hops = u32::from(NORMALIZED_HOP_LIMIT);
    if is_ipv6 {
        socket.set_unicast_hops_v6(hops)
    } else {
        socket.set_ttl_v4(hops)
    }
}

pub async fn connect_bound_tcp(target: SocketAddr, net_handle: u64) -> io::Result<TcpStream> {
    let domain = if target.is_ipv6() {
        Domain::IPV6
    } else {
        Domain::IPV4
    };
    let raw_sock = Socket::new(domain, Type::STREAM, Some(Protocol::TCP))?;
    raw_sock.set_nonblocking(true)?;
    let _ = raw_sock.set_tcp_nodelay(true);
    configure_egress_socket_hop_limit(&raw_sock, target.is_ipv6())?;

    if !target.ip().is_loopback() && net_handle != 0 {
        bind_socket_to_network(raw_sock.as_raw_fd(), net_handle)?;
    }

    let std_stream: std::net::TcpStream = raw_sock.into();
    let tcp_sock = TcpSocket::from_std_stream(std_stream);
    tokio::time::timeout(TCP_CONNECT_TIMEOUT, tcp_sock.connect(target))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "upstream TCP connect timed out"))?
}

pub fn create_bound_udp(is_ipv6: bool, net_handle: u64) -> io::Result<UdpSocket> {
    let domain = if is_ipv6 { Domain::IPV6 } else { Domain::IPV4 };
    let raw_sock = Socket::new(domain, Type::DGRAM, Some(Protocol::UDP))?;
    raw_sock.set_nonblocking(true)?;
    configure_egress_socket_hop_limit(&raw_sock, is_ipv6)?;

    if net_handle != 0 {
        bind_socket_to_network(raw_sock.as_raw_fd(), net_handle)?;
    }

    let bind_addr = if is_ipv6 {
        SocketAddr::new(Ipv6Addr::UNSPECIFIED.into(), 0)
    } else {
        SocketAddr::new(Ipv4Addr::UNSPECIFIED.into(), 0)
    };
    raw_sock.bind(&SockAddr::from(bind_addr))?;

    let std_udp: std::net::UdpSocket = raw_sock.into();
    UdpSocket::from_std(std_udp)
}

/// Ensures outgoing packets injected into `testtunN` carry `TTL = 64` (IPv4) or `HLIM = 64` (IPv6).
pub fn normalize_packet_hop_limit(packet: &mut [u8]) {
    if packet.is_empty() {
        return;
    }
    match packet[0] >> 4 {
        4 => {
            let ihl = ((packet[0] & 0x0f) as usize) * 4;
            if packet.len() < ihl || ihl < 20 {
                return;
            }
            if packet[8] == NORMALIZED_HOP_LIMIT {
                return;
            }
            packet[8] = NORMALIZED_HOP_LIMIT;
            packet[10] = 0;
            packet[11] = 0;
            let csum = crate::icmp_handler::internet_checksum(&[&packet[..ihl]]);
            let [hi, lo] = csum.to_be_bytes();
            packet[10] = hi;
            packet[11] = lo;
        }
        6 if packet.len() >= 40 => {
            packet[7] = NORMALIZED_HOP_LIMIT;
        }
        _ => {}
    }
}
