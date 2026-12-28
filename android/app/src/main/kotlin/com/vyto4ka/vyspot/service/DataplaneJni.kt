package com.vyto4ka.vyspot.service

/**
 * JNI bridge to `libvyspot_dataplane.so` (Rust userspace TCP/UDP/DNS/ICMP relay + Local Proxy Fallback).
 * Matches docs/CONTRACTS.md Section 1.
 */
object DataplaneJni {
    val isLoaded: Boolean = runCatching {
        System.loadLibrary("vyspot_dataplane")
        true
    }.getOrDefault(false)

    external fun nativeStart(configJson: String): Long

    external fun nativeUpdateUpstream(
        handle: Long,
        vpnNetHandle: Long,
        dnsTarget: String,
        gateOpen: Boolean,
    ): Boolean

    external fun nativeGetStatsJson(handle: Long): String

    external fun nativeStop(handle: Long)
}
