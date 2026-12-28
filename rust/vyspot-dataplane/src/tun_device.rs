use std::collections::VecDeque;
use std::io;
use std::os::fd::{AsRawFd, FromRawFd, IntoRawFd, OwnedFd, RawFd};

use smoltcp::phy::{self, Device, DeviceCapabilities, Medium};
use smoltcp::time::Instant as SmolInstant;
use tokio::io::unix::AsyncFd;

pub const MAX_BATCH_PACKETS: usize = 64;

pub struct AsyncTunFd {
    inner: AsyncFd<OwnedFd>,
}

fn describe_fd(fd: RawFd) -> String {
    let target = std::fs::read_link(format!("/proc/self/fd/{fd}"))
        .map(|p| p.display().to_string())
        .unwrap_or_else(|e| format!("readlink_err({e})"));
    let mut st: libc::stat = unsafe { std::mem::zeroed() };
    let mode_str = if unsafe { libc::fstat(fd, &mut st) } == 0 {
        format!("mode=0o{:o}", st.st_mode)
    } else {
        format!("fstat_err({})", io::Error::last_os_error())
    };
    format!("fd={fd} target={target} {mode_str}")
}

impl AsyncTunFd {
    /// Takes ownership of `fd`, puts it into `O_NONBLOCK` mode, and registers it with Tokio `AsyncFd`.
    /// On error, does NOT close `fd` so the caller retains ownership and can close it safely without double-close.
    pub fn from_raw_fd(fd: RawFd) -> io::Result<Self> {
        if fd < 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("tunFd must be >= 0 (got {fd})"),
            ));
        }

        let flags = unsafe { libc::fcntl(fd, libc::F_GETFL) };
        if flags < 0 {
            let err = io::Error::last_os_error();
            return Err(io::Error::new(
                err.kind(),
                format!("fcntl(F_GETFL) failed ({}): {err}", describe_fd(fd)),
            ));
        }
        if (flags & libc::O_NONBLOCK) == 0 {
            let rc = unsafe { libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK) };
            if rc < 0 {
                let err = io::Error::last_os_error();
                return Err(io::Error::new(
                    err.kind(),
                    format!(
                        "fcntl(F_SETFL, O_NONBLOCK) failed ({}, flags=0x{flags:x}): {err}",
                        describe_fd(fd)
                    ),
                ));
            }
        }

        let owned = unsafe { OwnedFd::from_raw_fd(fd) };
        // SAFETY: `OwnedFd` exclusively owns `fd` and closes it only after `AsyncFd` deregisters on drop.
        let inner = match unsafe { AsyncFd::register(owned) } {
            Ok(registered) => registered,
            Err(reg_err) => {
                // Release ownership back to caller so Kotlin's cleanup never triggers an fdsan double-close.
                let (returned_fd, io_err) = reg_err.into_parts();
                let err_msg = format!(
                    "AsyncFd::register failed ({}, flags=0x{flags:x}): {io_err}",
                    describe_fd(fd)
                );
                let io_kind = io_err.kind();
                let _ = returned_fd.into_raw_fd();
                return Err(io::Error::new(io_kind, err_msg));
            }
        };
        Ok(Self { inner })
    }

    /// Reads at least 1 and up to `MAX_BATCH_PACKETS` (64) raw IP packets in a single readiness wakeup.
    pub async fn read_batch(
        &self,
        out_batch: &mut Vec<Vec<u8>>,
        scratch: &mut [u8],
    ) -> io::Result<usize> {
        out_batch.clear();
        loop {
            let mut guard = self.inner.readable().await?;
            let raw_fd = guard.get_inner().as_raw_fd();

            while out_batch.len() < MAX_BATCH_PACKETS {
                let rc = unsafe {
                    libc::read(
                        raw_fd,
                        scratch.as_mut_ptr().cast::<libc::c_void>(),
                        scratch.len(),
                    )
                };
                if rc > 0 {
                    let n = rc as usize;
                    out_batch.push(scratch[..n].to_vec());
                } else if rc == 0 {
                    return if out_batch.is_empty() {
                        Err(io::Error::new(
                            io::ErrorKind::UnexpectedEof,
                            "tunFd closed (EOF)",
                        ))
                    } else {
                        Ok(out_batch.len())
                    };
                } else {
                    let err = io::Error::last_os_error();
                    if err.raw_os_error() == Some(libc::EINTR) {
                        continue;
                    }
                    if err.kind() == io::ErrorKind::WouldBlock {
                        guard.clear_ready();
                        break;
                    }
                    return if out_batch.is_empty() {
                        Err(err)
                    } else {
                        Ok(out_batch.len())
                    };
                }
            }

            if !out_batch.is_empty() {
                return Ok(out_batch.len());
            }
        }
    }

    /// Writes a single raw IP packet to `tunFd`, waiting for writability on `EAGAIN`/`EWOULDBLOCK`.
    pub async fn write_packet(&self, packet: &[u8]) -> io::Result<()> {
        if packet.is_empty() {
            return Ok(());
        }
        loop {
            let mut guard = self.inner.writable().await?;
            let raw_fd = guard.get_inner().as_raw_fd();
            match guard.try_io(|_| {
                let rc = unsafe {
                    libc::write(
                        raw_fd,
                        packet.as_ptr().cast::<libc::c_void>(),
                        packet.len(),
                    )
                };
                if rc >= 0 {
                    Ok(rc as usize)
                } else {
                    let err = io::Error::last_os_error();
                    if err.raw_os_error() == Some(libc::EINTR) {
                        Err(io::Error::from(io::ErrorKind::WouldBlock))
                    } else {
                        Err(err)
                    }
                }
            }) {
                Ok(Ok(_written)) => return Ok(()),
                Ok(Err(e)) => return Err(e),
                Err(_would_block) => continue,
            }
        }
    }
}

/// In-memory IP packet queue bridging `AsyncTunFd` and `smoltcp::iface::Interface` (`Medium::Ip`).
pub struct SmolTunDevice {
    mtu: usize,
    rx_queue: VecDeque<Vec<u8>>,
    tx_queue: VecDeque<Vec<u8>>,
}

impl SmolTunDevice {
    pub fn new(mtu: u16) -> Self {
        Self {
            mtu: usize::from(mtu.max(1280)),
            rx_queue: VecDeque::with_capacity(MAX_BATCH_PACKETS),
            tx_queue: VecDeque::with_capacity(MAX_BATCH_PACKETS * 2),
        }
    }

    pub fn push_rx(&mut self, packet: Vec<u8>) {
        self.rx_queue.push_back(packet);
    }

    pub fn pop_tx(&mut self) -> Option<Vec<u8>> {
        self.tx_queue.pop_front()
    }

    pub fn has_tx(&self) -> bool {
        !self.tx_queue.is_empty()
    }
}

pub struct TunRxToken(Vec<u8>);

impl phy::RxToken for TunRxToken {
    fn consume<R, F>(self, f: F) -> R
    where
        F: FnOnce(&[u8]) -> R,
    {
        f(&self.0)
    }
}

pub struct TunTxToken<'a>(&'a mut VecDeque<Vec<u8>>);

impl phy::TxToken for TunTxToken<'_> {
    fn consume<R, F>(self, len: usize, f: F) -> R
    where
        F: FnOnce(&mut [u8]) -> R,
    {
        let mut buf = vec![0u8; len];
        let res = f(&mut buf);
        self.0.push_back(buf);
        res
    }
}

impl Device for SmolTunDevice {
    type RxToken<'a>
        = TunRxToken
    where
        Self: 'a;
    type TxToken<'a>
        = TunTxToken<'a>
    where
        Self: 'a;

    fn receive(&mut self, _timestamp: SmolInstant) -> Option<(Self::RxToken<'_>, Self::TxToken<'_>)> {
        let pkt = self.rx_queue.pop_front()?;
        Some((TunRxToken(pkt), TunTxToken(&mut self.tx_queue)))
    }

    fn transmit(&mut self, _timestamp: SmolInstant) -> Option<Self::TxToken<'_>> {
        Some(TunTxToken(&mut self.tx_queue))
    }

    fn capabilities(&self) -> DeviceCapabilities {
        let mut caps = DeviceCapabilities::default();
        caps.medium = Medium::Ip;
        caps.max_transmission_unit = self.mtu;
        caps.max_burst_size = Some(MAX_BATCH_PACKETS);
        caps
    }
}
