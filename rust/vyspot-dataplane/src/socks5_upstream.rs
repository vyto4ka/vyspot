use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::time::Duration;

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};

use crate::egress_android::{connect_bound_tcp, create_bound_udp};

const SOCKS5_VER: u8 = 0x05;
const AUTH_NONE: u8 = 0x00;
const AUTH_USERPASS: u8 = 0x02;
const AUTH_NO_ACCEPTABLE: u8 = 0xff;
const USERPASS_VER: u8 = 0x01;

const CMD_CONNECT: u8 = 0x01;
const CMD_UDP_ASSOCIATE: u8 = 0x03;

const ATYP_IPV4: u8 = 0x01;
const ATYP_DOMAIN: u8 = 0x03;
const ATYP_IPV6: u8 = 0x04;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);

#[derive(Debug, Clone)]
pub struct Socks5Config {
    pub server_addr: SocketAddr,
    pub username: String,
    pub password: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Socks5Target {
    Addr(SocketAddr),
    Domain(String, u16),
}

impl From<SocketAddr> for Socks5Target {
    fn from(addr: SocketAddr) -> Self {
        Self::Addr(addr)
    }
}

impl Socks5Target {
    pub fn write_into(&self, out: &mut Vec<u8>) -> io::Result<()> {
        match self {
            Self::Addr(SocketAddr::V4(v4)) => {
                out.push(ATYP_IPV4);
                out.extend_from_slice(&v4.ip().octets());
                out.extend_from_slice(&v4.port().to_be_bytes());
            }
            Self::Addr(SocketAddr::V6(v6)) => {
                out.push(ATYP_IPV6);
                out.extend_from_slice(&v6.ip().octets());
                out.extend_from_slice(&v6.port().to_be_bytes());
            }
            Self::Domain(domain, port) => {
                let bytes = domain.as_bytes();
                if bytes.is_empty() || bytes.len() > 255 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidInput,
                        "SOCKS5 domain length must be 1..=255",
                    ));
                }
                out.push(ATYP_DOMAIN);
                out.push(bytes.len() as u8);
                out.extend_from_slice(bytes);
                out.extend_from_slice(&port.to_be_bytes());
            }
        }
        Ok(())
    }
}

async fn negotiate_auth(stream: &mut TcpStream, cfg: &Socks5Config) -> io::Result<()> {
    let has_creds = !cfg.username.is_empty() || !cfg.password.is_empty();
    if has_creds {
        stream
            .write_all(&[SOCKS5_VER, 0x02, AUTH_NONE, AUTH_USERPASS])
            .await?;
    } else {
        stream.write_all(&[SOCKS5_VER, 0x01, AUTH_NONE]).await?;
    }

    let mut method_resp = [0u8; 2];
    stream.read_exact(&mut method_resp).await?;
    if method_resp[0] != SOCKS5_VER {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "invalid SOCKS5 version in greeting reply",
        ));
    }

    match method_resp[1] {
        AUTH_NONE => Ok(()),
        AUTH_USERPASS => {
            let ubytes = cfg.username.as_bytes();
            let pbytes = cfg.password.as_bytes();
            if ubytes.len() > 255 || pbytes.len() > 255 {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidInput,
                    "SOCKS5 credentials exceed 255 bytes",
                ));
            }
            let mut req = Vec::with_capacity(3 + ubytes.len() + pbytes.len());
            req.push(USERPASS_VER);
            req.push(ubytes.len() as u8);
            req.extend_from_slice(ubytes);
            req.push(pbytes.len() as u8);
            req.extend_from_slice(pbytes);
            stream.write_all(&req).await?;

            let mut auth_resp = [0u8; 2];
            stream.read_exact(&mut auth_resp).await?;
            if auth_resp[0] != USERPASS_VER || auth_resp[1] != 0x00 {
                return Err(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    "SOCKS5 RFC 1929 authentication failed",
                ));
            }
            Ok(())
        }
        AUTH_NO_ACCEPTABLE => Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "SOCKS5 server rejected authentication methods",
        )),
        other => Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("unsupported SOCKS5 auth method: 0x{other:02x}"),
        )),
    }
}

async fn read_socks5_reply_addr(stream: &mut TcpStream) -> io::Result<Socks5Target> {
    let mut head = [0u8; 4];
    stream.read_exact(&mut head).await?;
    if head[0] != SOCKS5_VER {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "invalid SOCKS5 reply version",
        ));
    }
    if head[1] != 0x00 {
        return Err(io::Error::new(
            io::ErrorKind::ConnectionRefused,
            format!("SOCKS5 command rejected with REP=0x{:02x}", head[1]),
        ));
    }

    match head[3] {
        ATYP_IPV4 => {
            let mut buf = [0u8; 6];
            stream.read_exact(&mut buf).await?;
            let ip = Ipv4Addr::new(buf[0], buf[1], buf[2], buf[3]);
            let port = u16::from_be_bytes([buf[4], buf[5]]);
            Ok(Socks5Target::Addr(SocketAddr::new(IpAddr::V4(ip), port)))
        }
        ATYP_IPV6 => {
            let mut buf = [0u8; 18];
            stream.read_exact(&mut buf).await?;
            let octets: [u8; 16] = buf[0..16].try_into().expect("16 bytes");
            let ip = Ipv6Addr::from(octets);
            let port = u16::from_be_bytes([buf[16], buf[17]]);
            Ok(Socks5Target::Addr(SocketAddr::new(IpAddr::V6(ip), port)))
        }
        ATYP_DOMAIN => {
            let mut len_buf = [0u8; 1];
            stream.read_exact(&mut len_buf).await?;
            let dlen = usize::from(len_buf[0]);
            let mut buf = vec![0u8; dlen + 2];
            stream.read_exact(&mut buf).await?;
            let domain = String::from_utf8(buf[..dlen].to_vec())
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
            let port = u16::from_be_bytes([buf[dlen], buf[dlen + 1]]);
            Ok(Socks5Target::Domain(domain, port))
        }
        atyp => Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("unknown SOCKS5 ATYP=0x{atyp:02x}"),
        )),
    }
}

pub async fn connect_tcp(
    cfg: &Socks5Config,
    target: &Socks5Target,
    net_handle: u64,
) -> io::Result<TcpStream> {
    let mut stream = connect_bound_tcp(cfg.server_addr, net_handle).await?;
    tokio::time::timeout(HANDSHAKE_TIMEOUT, async {
        negotiate_auth(&mut stream, cfg).await?;

        let mut req = Vec::with_capacity(32);
        req.extend_from_slice(&[SOCKS5_VER, CMD_CONNECT, 0x00]);
        target.write_into(&mut req)?;
        stream.write_all(&req).await?;

        let _bound = read_socks5_reply_addr(&mut stream).await?;
        Ok::<(), io::Error>(())
    })
    .await
    .map_err(|_| {
        io::Error::new(
            io::ErrorKind::TimedOut,
            "SOCKS5 CONNECT handshake timed out",
        )
    })??;

    Ok(stream)
}

pub struct UdpAssociateSession {
    _control_stream: TcpStream,
    udp_socket: UdpSocket,
    relay_addr: SocketAddr,
}

impl UdpAssociateSession {
    pub async fn connect(cfg: &Socks5Config, net_handle: u64) -> io::Result<Self> {
        let mut control = connect_bound_tcp(cfg.server_addr, net_handle).await?;
        let bound_target = tokio::time::timeout(HANDSHAKE_TIMEOUT, async {
            negotiate_auth(&mut control, cfg).await?;

            let mut req = Vec::with_capacity(24);
            req.extend_from_slice(&[SOCKS5_VER, CMD_UDP_ASSOCIATE, 0x00]);
            let unspec = if cfg.server_addr.is_ipv6() {
                SocketAddr::new(IpAddr::V6(Ipv6Addr::UNSPECIFIED), 0)
            } else {
                SocketAddr::new(IpAddr::V4(Ipv4Addr::UNSPECIFIED), 0)
            };
            Socks5Target::Addr(unspec).write_into(&mut req)?;
            control.write_all(&req).await?;

            read_socks5_reply_addr(&mut control).await
        })
        .await
        .map_err(|_| {
            io::Error::new(
                io::ErrorKind::TimedOut,
                "SOCKS5 UDP ASSOCIATE handshake timed out",
            )
        })??;

        let relay_addr = match bound_target {
            Socks5Target::Addr(addr) => {
                if addr.port() == 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "SOCKS5 UDP ASSOCIATE returned port 0",
                    ));
                }
                let ip = if addr.ip().is_unspecified() {
                    cfg.server_addr.ip()
                } else {
                    addr.ip()
                };
                SocketAddr::new(ip, addr.port())
            }
            Socks5Target::Domain(host, port) => {
                let resolved = tokio::net::lookup_host((host.as_str(), port))
                    .await?
                    .next()
                    .ok_or_else(|| {
                        io::Error::new(
                            io::ErrorKind::AddrNotAvailable,
                            "failed to resolve SOCKS5 UDP relay domain",
                        )
                    })?;
                resolved
            }
        };

        let bind_handle = if relay_addr.ip().is_loopback() {
            0
        } else {
            net_handle
        };
        let udp_socket = create_bound_udp(relay_addr.is_ipv6(), bind_handle)?;

        Ok(Self {
            _control_stream: control,
            udp_socket,
            relay_addr,
        })
    }

    pub fn relay_addr(&self) -> SocketAddr {
        self.relay_addr
    }

    pub fn encode_udp_frame(target: &Socks5Target, payload: &[u8]) -> io::Result<Vec<u8>> {
        let mut frame = Vec::with_capacity(24 + payload.len());
        // RSV (2 bytes = 0x0000), FRAG (1 byte = 0x00)
        frame.extend_from_slice(&[0x00, 0x00, 0x00]);
        target.write_into(&mut frame)?;
        frame.extend_from_slice(payload);
        Ok(frame)
    }

    pub fn decode_udp_frame(frame: &[u8]) -> io::Result<(Socks5Target, &[u8])> {
        if frame.len() < 4 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "SOCKS5 UDP frame shorter than 4 bytes",
            ));
        }
        if frame[2] != 0x00 {
            return Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "fragmented SOCKS5 UDP frames are not supported",
            ));
        }

        match frame[3] {
            ATYP_IPV4 => {
                if frame.len() < 10 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "truncated SOCKS5 IPv4 UDP frame",
                    ));
                }
                let ip = Ipv4Addr::new(frame[4], frame[5], frame[6], frame[7]);
                let port = u16::from_be_bytes([frame[8], frame[9]]);
                Ok((
                    Socks5Target::Addr(SocketAddr::new(IpAddr::V4(ip), port)),
                    &frame[10..],
                ))
            }
            ATYP_IPV6 => {
                if frame.len() < 22 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "truncated SOCKS5 IPv6 UDP frame",
                    ));
                }
                let octets: [u8; 16] = frame[4..20].try_into().expect("16 bytes");
                let ip = Ipv6Addr::from(octets);
                let port = u16::from_be_bytes([frame[20], frame[21]]);
                Ok((
                    Socks5Target::Addr(SocketAddr::new(IpAddr::V6(ip), port)),
                    &frame[22..],
                ))
            }
            ATYP_DOMAIN => {
                if frame.len() < 5 {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "truncated SOCKS5 domain UDP frame",
                    ));
                }
                let dlen = usize::from(frame[4]);
                let header_end = 5 + dlen + 2;
                if frame.len() < header_end {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "truncated SOCKS5 domain UDP header",
                    ));
                }
                let domain = String::from_utf8(frame[5..5 + dlen].to_vec())
                    .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
                let port = u16::from_be_bytes([frame[5 + dlen], frame[5 + dlen + 1]]);
                Ok((Socks5Target::Domain(domain, port), &frame[header_end..]))
            }
            atyp => Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("unknown SOCKS5 UDP ATYP=0x{atyp:02x}"),
            )),
        }
    }

    pub async fn send_to(&self, target: SocketAddr, payload: &[u8]) -> io::Result<usize> {
        let frame = Self::encode_udp_frame(&Socks5Target::Addr(target), payload)?;
        self.udp_socket.send_to(&frame, self.relay_addr).await?;
        Ok(payload.len())
    }

    pub async fn recv_from(&self, out_buf: &mut [u8]) -> io::Result<(usize, SocketAddr)> {
        let mut raw = vec![0u8; out_buf.len() + 264];
        let (n, _peer) = self.udp_socket.recv_from(&mut raw).await?;
        let (target, payload) = Self::decode_udp_frame(&raw[..n])?;
        let src_addr = match target {
            Socks5Target::Addr(addr) => addr,
            Socks5Target::Domain(_, port) => SocketAddr::new(self.relay_addr.ip(), port),
        };
        let copy_len = payload.len().min(out_buf.len());
        out_buf[..copy_len].copy_from_slice(&payload[..copy_len]);
        Ok((copy_len, src_addr))
    }
}
