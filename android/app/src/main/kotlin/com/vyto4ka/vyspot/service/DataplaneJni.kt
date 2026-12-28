package com.vyto4ka.vyspot.service

import android.os.Build

/**
 * JNI bridge to `libvyspot_dataplane.so` (Rust userspace TCP/UDP/DNS/ICMP relay + Local Proxy Fallback).
 * Matches docs/CONTRACTS.md Section 1.
 */
object DataplaneJni {
    data class StartResult(
        val handle: Long,
        val errorDetail: String = "",
    )

    private val loadResult: Pair<Boolean, String> = try {
        System.loadLibrary("vyspot_dataplane")
        true to ""
    } catch (err: Throwable) {
        val abis = runCatching { Build.SUPPORTED_ABIS?.joinToString(",") }.getOrNull().orEmpty()
        false to "loadLibrary(vyspot_dataplane) failed (${err.javaClass.simpleName}: ${err.message}; abis=$abis)"
    }

    val isLoaded: Boolean = loadResult.first
    val loadError: String = loadResult.second

    @JvmStatic
    fun interpretStartHandle(
        handle: Long,
        lastErrorProvider: () -> String,
    ): StartResult {
        if (handle != 0L) {
            return StartResult(handle = handle)
        }
        val nativeErr = runCatching { lastErrorProvider() }
            .getOrElse { e -> "nativeGetLastStartError failed: ${e.javaClass.simpleName}: ${e.message}" }
            .trim()
        return StartResult(
            handle = 0L,
            errorDetail = nativeErr.ifEmpty { "nativeStart returned 0 (0x0) with empty lastError" },
        )
    }

    fun startWithDetail(configJson: String): StartResult {
        if (!isLoaded) {
            return StartResult(
                handle = 0L,
                errorDetail = loadError.ifEmpty { "libvyspot_dataplane.so not loaded" },
            )
        }
        return try {
            val handle = nativeStart(configJson)
            interpretStartHandle(handle) { nativeGetLastStartError() }
        } catch (err: Throwable) {
            StartResult(
                handle = 0L,
                errorDetail = "JNI nativeStart threw ${err.javaClass.simpleName}: ${err.message}",
            )
        }
    }

    external fun nativeStart(configJson: String): Long

    external fun nativeGetLastStartError(): String

    external fun nativeUpdateUpstream(
        handle: Long,
        vpnNetHandle: Long,
        dnsTarget: String,
        gateOpen: Boolean,
    ): Boolean

    external fun nativeGetStatsJson(handle: Long): String

    external fun nativeStop(handle: Long)
}
