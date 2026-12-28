use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;
use tokio::task::JoinHandle;

use crate::dns_hijack::resolve_host_via_bound_dns;
use crate::egress_android::connect_bound_tcp;
use crate::socks5_upstream::{
    connect_tcp as socks5_connect_tcp, Socks5Config, Socks5Target,
};
use crate::stats::SharedStats;

const MAX_HTTP_HEADER_BYTES: usize = 8192;
const IO_BUF_SIZE: usize = 16384;
const HANDSHAKE_READ_TIMEOUT: Duration = Duration::from_secs(15);

#[derive(Clone)]
pub enum FallbackEgressMode {
    BoundNetwork,
    Socks5Chain(Socks5Config),
}

pub struct FallbackServerHandle {
    local_addr: SocketAddr,
    shutdown_tx: watch::Sender<bool>,
    accept_task: JoinHandle<()>,
    stats: Arc<SharedStats>,
}

impl FallbackServerHandle {
    #[allow(clippy::too_many_arguments)]
    pub async fn start(
        listen_addr: SocketAddr,
        egress_mode: FallbackEgressMode,
        dns_target: Arc<RwLock<SocketAddr>>,
        egress_gate: Arc<AtomicBool>,
        vpn_net_handle: Arc<AtomicU64>,
        epoch_rx: watch::Receiver<u64>,
        stats: Arc<SharedStats>,
    ) -> io::Result<Self> {
        let listener = TcpListener::bind(listen_addr).await?;
        let local_addr = listener.local_addr()?;
        let (shutdown_tx, mut shutdown_rx) = watch::channel(false);

        stats.set_fallback_running(true);
        let loop_stats = Arc::clone(&stats);

        let ctx = Arc::new(FallbackContext {
            egress_mode,
            dns_target,
            egress_gate,
            vpn_net_handle,
            epoch_rx,
            stats: Arc::clone(&stats),
        });

        let accept_task = tokio::spawn(async move {
            loop {
                tokio::select! {
                    biased;
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    accepted = listener.accept() => {
                        match accepted {
                            Ok((stream, _peer)) => {
                                let _ = stream.set_nodelay(true);
                                let conn_ctx = Arc::clone(&ctx);
                                let conn_shutdown = shutdown_rx.clone();
                                tokio::spawn(async move {
                                    let _ = handle_client(stream, conn_ctx, conn_shutdown).await;
                                });
                            }
                            Err(e) => {
                                loop_stats.set_last_error(format!("fallback accept error: {e}"));
                                tokio::time::sleep(Duration::from_millis(50)).await;
                            }
                        }
                    }
                }
            }
            loop_stats.set_fallback_running(false);
        });

        Ok(Self {
            local_addr,
            shutdown_tx,
            accept_task,
            stats,
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub async fn stop(self) {
        let _ = self.shutdown_tx.send(true);
        let _ = tokio::time::timeout(Duration::from_secs(2), self.accept_task).await;
        self.stats.set_fallback_running(false);
    }
}

struct FallbackContext {
    egress_mode: FallbackEgressMode,
    dns_target: Arc<RwLock<SocketAddr>>,
    egress_gate: Arc<AtomicBool>,
    vpn_net_handle: Arc<AtomicU64>,
    epoch_rx: watch::Receiver<u64>,
    stats: Arc<SharedStats>,
}

impl FallbackContext {
    async fn connect_target(&self, target: Socks5Target) -> io::Result<TcpStream> {
        if !self.egress_gate.load(Ordering::Acquire) {
            self.stats.inc_dropped_gate();
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "EgressGate is closed",
            ));
        }

        let net_handle = self.vpn_net_handle.load(Ordering::Acquire);
        match &self.egress_mode {
            FallbackEgressMode::Socks5Chain(cfg) => {
                socks5_connect_tcp(cfg, &target, net_handle).await
            }
            FallbackEgressMode::BoundNetwork => {
                let addr = match target {
                    Socks5Target::Addr(a) => a,
                    Socks5Target::Domain(host, port) => {
                        let dns = self
                            .dns_target
                            .read()
                            .map(|g| *g)
                            .unwrap_or_else(|_| {
                                SocketAddr::new(IpAddr::V4(Ipv4Addr::new(172, 19, 0, 2)), 53)
                            });
                        resolve_host_via_bound_dns(&host, port, dns, net_handle).await?
                    }
                };
                connect_bound_tcp(addr, net_handle).await
            }
        }
    }
}

async fn handle_client(
    mut client: TcpStream,
    ctx: Arc<FallbackContext>,
    shutdown_rx: watch::Receiver<bool>,
) -> io::Result<()> {
    let mut first = [0u8; 1];
    let n = tokio::time::timeout(HANDSHAKE_READ_TIMEOUT, client.peek(&mut first))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "client greeting timed out"))??;
    if n == 0 {
        return Ok(());
    }

    if first[0] == 0x05 {
        handle_socks5_client(&mut client, &ctx, shutdown_rx).await
    } else {
        handle_http_client(&mut client, &ctx, shutdown_rx).await
    }
}

async fn handle_socks5_client(
    client: &mut TcpStream,
    ctx: &Arc<FallbackContext>,
    shutdown_rx: watch::Receiver<bool>,
) -> io::Result<()> {
    let mut hdr = [0u8; 2];
    tokio::time::timeout(HANDSHAKE_READ_TIMEOUT, client.read_exact(&mut hdr))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "SOCKS5 header timeout"))??;
    if hdr[0] != 0x05 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "not SOCKS5"));
    }
    let nmethods = usize::from(hdr[1]);
    let mut methods = vec![0u8; nmethods];
    client.read_exact(&mut methods).await?;

    if !methods.contains(&0x00) {
        let _ = client.write_all(&[0x05, 0xff]).await;
        return Ok(());
    }
    client.write_all(&[0x05, 0x00]).await?;

    let mut req_head = [0u8; 4];
    tokio::time::timeout(HANDSHAKE_READ_TIMEOUT, client.read_exact(&mut req_head))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "SOCKS5 request timeout"))??;

    if req_head[0] != 0x05 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "bad SOCKS5 request version",
        ));
    }
    if req_head[1] != 0x01 {
        // Command not supported
        let _ = client
            .write_all(&[0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
            .await;
        return Ok(());
    }

    let target = match req_head[3] {
        0x01 => {
            let mut b = [0u8; 6];
            client.read_exact(&mut b).await?;
            let ip = Ipv4Addr::new(b[0], b[1], b[2], b[3]);
            let port = u16::from_be_bytes([b[4], b[5]]);
            Socks5Target::Addr(SocketAddr::new(IpAddr::V4(ip), port))
        }
        0x04 => {
            let mut b = [0u8; 18];
            client.read_exact(&mut b).await?;
            let oct: [u8; 16] = b[0..16].try_into().expect("16 bytes");
            let ip = Ipv6Addr::from(oct);
            let port = u16::from_be_bytes([b[16], b[17]]);
            Socks5Target::Addr(SocketAddr::new(IpAddr::V6(ip), port))
        }
        0x03 => {
            let mut l = [0u8; 1];
            client.read_exact(&mut l).await?;
            let dlen = usize::from(l[0]);
            let mut b = vec![0u8; dlen + 2];
            client.read_exact(&mut b).await?;
            let domain = String::from_utf8(b[..dlen].to_vec())
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
            let port = u16::from_be_bytes([b[dlen], b[dlen + 1]]);
            Socks5Target::Domain(domain, port)
        }
        _ => {
            let _ = client
                .write_all(&[0x05, 0x08, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                .await;
            return Ok(());
        }
    };

    let start_epoch = *ctx.epoch_rx.borrow();
    let mut upstream = match ctx.connect_target(target).await {
        Ok(s) => s,
        Err(e) => {
            let rep = if e.kind() == io::ErrorKind::PermissionDenied {
                0x02
            } else {
                0x05
            };
            let _ = client
                .write_all(&[0x05, rep, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                .await;
            return Err(e);
        }
    };

    client
        .write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
        .await?;

    let _guard = ctx.stats.track_tcp();
    relay_bidirectional(client, &mut upstream, ctx, start_epoch, shutdown_rx).await
}

async fn handle_http_client(
    client: &mut TcpStream,
    ctx: &Arc<FallbackContext>,
    shutdown_rx: watch::Receiver<bool>,
) -> io::Result<()> {
    let mut buf = Vec::with_capacity(1024);
    let mut chunk = [0u8; 1024];

    let header_end = loop {
        if buf.len() >= MAX_HTTP_HEADER_BYTES {
            let _ = client
                .write_all(b"HTTP/1.1 431 Request Header Fields Too Large\r\nConnection: close\r\n\r\n")
                .await;
            return Ok(());
        }
        let n = tokio::time::timeout(HANDSHAKE_READ_TIMEOUT, client.read(&mut chunk))
            .await
            .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "HTTP header timeout"))??;
        if n == 0 {
            return Ok(());
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(pos) = find_crlf_crlf(&buf) {
            break pos;
        }
    };

    let header_str = match std::str::from_utf8(&buf[..header_end]) {
        Ok(s) => s,
        Err(_) => {
            let _ = client
                .write_all(b"HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n")
                .await;
            return Ok(());
        }
    };

    let mut lines = header_str.split("\r\n");
    let Some(request_line) = lines.next() else {
        return Ok(());
    };
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let raw_target = parts.next().unwrap_or("");

    let mut host_header: Option<&str> = None;
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            if k.trim().eq_ignore_ascii_case("host") {
                host_header = Some(v.trim());
                break;
            }
        }
    }

    // 1. PAC file serving (`GET /proxy.pac` or `GET /wpad.dat`)
    if (method.eq_ignore_ascii_case("GET") || method.eq_ignore_ascii_case("HEAD"))
        && (raw_target.starts_with("/proxy.pac") || raw_target.starts_with("/wpad.dat"))
    {
        let local_addr = client.local_addr()?;
        let proxy_authority = build_pac_authority(host_header, local_addr);
        let pac_body = generate_pac_script(&proxy_authority);
        let resp_head = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: application/x-ns-proxy-autoconfig\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
            pac_body.len()
        );
        client.write_all(resp_head.as_bytes()).await?;
        if method.eq_ignore_ascii_case("GET") {
            client.write_all(pac_body.as_bytes()).await?;
        }
        return Ok(());
    }

    // 2. HTTP CONNECT tunnel (`CONNECT host:port HTTP/1.1`)
    if method.eq_ignore_ascii_case("CONNECT") {
        let Some(target) = parse_host_port(raw_target, 443) else {
            let _ = client
                .write_all(b"HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n")
                .await;
            return Ok(());
        };

        let start_epoch = *ctx.epoch_rx.borrow();
        let mut upstream = match ctx.connect_target(target).await {
            Ok(s) => s,
            Err(e) => {
                let status = if e.kind() == io::ErrorKind::PermissionDenied {
                    b"HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\n\r\n".as_slice()
                } else {
                    b"HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".as_slice()
                };
                let _ = client.write_all(status).await;
                return Err(e);
            }
        };

        client
            .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await?;

        let leftover = &buf[header_end + 4..];
        if !leftover.is_empty() {
            upstream.write_all(leftover).await?;
            ctx.stats.add_tx_bytes(leftover.len() as u64);
        }

        let _guard = ctx.stats.track_tcp();
        return relay_bidirectional(client, &mut upstream, ctx, start_epoch, shutdown_rx).await;
    }

    // 3. Standard plain-HTTP proxy request (`GET http://host:port/path HTTP/1.1`)
    if let Some(rest) = raw_target.strip_prefix("http://") {
        let (authority, path) = match rest.find('/') {
            Some(idx) => (&rest[..idx], &rest[idx..]),
            None => (rest, "/"),
        };
        if let Some(target) = parse_host_port(authority, 80) {
            let start_epoch = *ctx.epoch_rx.borrow();
            let mut upstream = match ctx.connect_target(target).await {
                Ok(s) => s,
                Err(e) => {
                    let _ = client
                        .write_all(b"HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n")
                        .await;
                    return Err(e);
                }
            };

            let mut forwarded = format!("{method} {path} HTTP/1.1\r\n");
            for line in header_str.split("\r\n").skip(1) {
                if !line.to_ascii_lowercase().starts_with("proxy-connection:") {
                    forwarded.push_str(line);
                    forwarded.push_str("\r\n");
                }
            }
            forwarded.push_str("\r\n");
            upstream.write_all(forwarded.as_bytes()).await?;
            let leftover = &buf[header_end + 4..];
            if !leftover.is_empty() {
                upstream.write_all(leftover).await?;
            }
            ctx.stats
                .add_tx_bytes((forwarded.len() + leftover.len()) as u64);

            let _guard = ctx.stats.track_tcp();
            return relay_bidirectional(client, &mut upstream, ctx, start_epoch, shutdown_rx).await;
        }
    }

    let _ = client
        .write_all(b"HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\n\r\n")
        .await;
    Ok(())
}

fn find_crlf_crlf(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

pub fn generate_pac_script(proxy_authority: &str) -> String {
    format!(
        "function FindProxyForURL(url, host) {{\n  if (host === \"localhost\" || host === \"127.0.0.1\" || host === \"::1\" || isPlainHostName(host) || shExpMatch(host, \"*.local\")) {{\n    return \"DIRECT\";\n  }}\n  return \"PROXY {proxy_authority}; SOCKS5 {proxy_authority}\";\n}}\n"
    )
}

fn build_pac_authority(host_header: Option<&str>, local_addr: SocketAddr) -> String {
    let port = local_addr.port();
    if let Some(raw_host) = host_header {
        if !raw_host.is_empty() {
            if raw_host.starts_with('[') {
                if let Some(end_bracket) = raw_host.find(']') {
                    return format!("{}:{port}", &raw_host[..=end_bracket]);
                }
            }
            let host_only = raw_host.split(':').next().unwrap_or(raw_host);
            if !host_only.is_empty() {
                return format!("{host_only}:{port}");
            }
        }
    }
    match local_addr.ip() {
        IpAddr::V4(ip) => format!("{ip}:{port}"),
        IpAddr::V6(ip) => format!("[{ip}]:{port}"),
    }
}

pub fn parse_host_port(input: &str, default_port: u16) -> Option<Socks5Target> {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Ok(sa) = trimmed.parse::<SocketAddr>() {
        return Some(Socks5Target::Addr(sa));
    }
    if let Some(rest) = trimmed.strip_prefix('[') {
        let end = rest.find(']')?;
        let ip_str = &rest[..end];
        let after = &rest[end + 1..];
        let port = if let Some(p_str) = after.strip_prefix(':') {
            p_str.parse::<u16>().ok()?
        } else if after.is_empty() {
            default_port
        } else {
            return None;
        };
        let ipv6 = ip_str.parse::<Ipv6Addr>().ok()?;
        return Some(Socks5Target::Addr(SocketAddr::new(IpAddr::V6(ipv6), port)));
    }
    let (host, port) = match trimmed.rsplit_once(':') {
        Some((h, p)) => (h, p.parse::<u16>().ok()?),
        None => (trimmed, default_port),
    };
    if host.is_empty() || port == 0 {
        return None;
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        Some(Socks5Target::Addr(SocketAddr::new(ip, port)))
    } else {
        Some(Socks5Target::Domain(host.to_string(), port))
    }
}

async fn relay_bidirectional(
    client: &mut TcpStream,
    upstream: &mut TcpStream,
    ctx: &FallbackContext,
    start_epoch: u64,
    mut shutdown_rx: watch::Receiver<bool>,
) -> io::Result<()> {
    let mut epoch_rx = ctx.epoch_rx.clone();
    let (mut c_read, mut c_write) = client.split();
    let (mut u_read, mut u_write) = upstream.split();

    let mut c_buf = vec![0u8; IO_BUF_SIZE];
    let mut u_buf = vec![0u8; IO_BUF_SIZE];
    let mut c_eof = false;
    let mut u_eof = false;

    while !(c_eof && u_eof) {
        tokio::select! {
            biased;
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
            }
            changed = epoch_rx.changed() => {
                if changed.is_err() || *epoch_rx.borrow() != start_epoch {
                    break;
                }
            }
            res = c_read.read(&mut c_buf), if !c_eof => {
                let n = res?;
                if n == 0 {
                    c_eof = true;
                    let _ = u_write.shutdown().await;
                } else {
                    if !ctx.egress_gate.load(Ordering::Acquire) {
                        ctx.stats.inc_dropped_gate();
                        break;
                    }
                    u_write.write_all(&c_buf[..n]).await?;
                    ctx.stats.add_tx_bytes(n as u64);
                }
            }
            res = u_read.read(&mut u_buf), if !u_eof => {
                let n = res?;
                if n == 0 {
                    u_eof = true;
                    let _ = c_write.shutdown().await;
                } else {
                    if !ctx.egress_gate.load(Ordering::Acquire) {
                        ctx.stats.inc_dropped_gate();
                        break;
                    }
                    c_write.write_all(&u_buf[..n]).await?;
                    ctx.stats.add_rx_bytes(n as u64);
                }
            }
        }
    }

    Ok(())
}
