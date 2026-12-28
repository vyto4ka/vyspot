use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct DataplaneStats {
    pub rx_bytes: u64,
    pub tx_bytes: u64,
    pub active_tcp: usize,
    pub active_udp: usize,
    pub dropped_gate_packets: u64,
    pub fallback_running: bool,
    pub last_error: String,
}

#[derive(Debug, Default)]
pub struct SharedStats {
    rx_bytes: AtomicU64,
    tx_bytes: AtomicU64,
    active_tcp: AtomicUsize,
    active_udp: AtomicUsize,
    dropped_gate_packets: AtomicU64,
    fallback_running: AtomicBool,
    last_error: RwLock<String>,
}

impl SharedStats {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    #[inline]
    pub fn add_rx_bytes(&self, n: u64) {
        self.rx_bytes.fetch_add(n, Ordering::Relaxed);
    }

    #[inline]
    pub fn add_tx_bytes(&self, n: u64) {
        self.tx_bytes.fetch_add(n, Ordering::Relaxed);
    }

    #[inline]
    pub fn inc_dropped_gate(&self) {
        self.dropped_gate_packets.fetch_add(1, Ordering::Relaxed);
    }

    #[inline]
    pub fn set_active_udp(&self, count: usize) {
        self.active_udp.store(count, Ordering::Relaxed);
    }

    #[inline]
    pub fn set_fallback_running(&self, running: bool) {
        self.fallback_running.store(running, Ordering::Release);
    }

    pub fn set_last_error(&self, msg: impl Into<String>) {
        if let Ok(mut guard) = self.last_error.write() {
            *guard = msg.into();
        }
    }

    pub fn track_tcp(self: &Arc<Self>) -> ActiveTcpGuard {
        self.active_tcp.fetch_add(1, Ordering::Relaxed);
        ActiveTcpGuard {
            stats: Arc::clone(self),
        }
    }

    pub fn snapshot(&self) -> DataplaneStats {
        let last_error = self
            .last_error
            .read()
            .map(|g| g.clone())
            .unwrap_or_default();
        DataplaneStats {
            rx_bytes: self.rx_bytes.load(Ordering::Relaxed),
            tx_bytes: self.tx_bytes.load(Ordering::Relaxed),
            active_tcp: self.active_tcp.load(Ordering::Relaxed),
            active_udp: self.active_udp.load(Ordering::Relaxed),
            dropped_gate_packets: self.dropped_gate_packets.load(Ordering::Relaxed),
            fallback_running: self.fallback_running.load(Ordering::Acquire),
            last_error,
        }
    }
}

pub struct ActiveTcpGuard {
    stats: Arc<SharedStats>,
}

impl Drop for ActiveTcpGuard {
    fn drop(&mut self) {
        self.stats.active_tcp.fetch_sub(1, Ordering::Relaxed);
    }
}
