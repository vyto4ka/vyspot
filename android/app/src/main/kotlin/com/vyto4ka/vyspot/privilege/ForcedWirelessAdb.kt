package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.vyto4ka.vyspot.service.VyspotStateStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cold-start Wireless ADB bootstrap without an external Wi-Fi router (ported from Shizuku-Next).
 *
 * Supported strictly on Android 11..16 (`Build.VERSION.SDK_INT in 30..36`) when `WRITE_SECURE_SETTINGS`
 * is granted and no active Wi-Fi connection exists. Disabled on API 37+ due to `AdbWifiNetworkMonitor`.
 */
object ForcedWirelessAdb {

    const val SERVICE_ADB_TLS_CONNECT = "_adb-tls-connect._tcp"
    private const val BURST_ITERATIONS = 80
    private const val BURST_INTERVAL_MS = 20L

    data class DiscoveredEndpoint(
        val host: String,
        val port: Int,
    )

    internal fun isColdStartSupportedForSdk(sdkInt: Int): Boolean = sdkInt in 30..36

    fun isWifiCurrentlyConnected(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = runCatching { cm.activeNetwork }.getOrNull() ?: return false
        val caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull() ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * Temporarily opens a `LocalOnlyHotspotReservation` (respecting `isStaApConcurrencySupported`),
     * bursts `Settings.Global.putInt("adb_wifi_enabled", 1)` every 20 ms for up to 80 passes while
     * hunting `_adb-tls-connect._tcp` over NSD, runs [onEndpointReady] to spawn `helper.dex`,
     * and guarantees reservation teardown in `finally`.
     */
    suspend fun <T> runColdStartWithBootstrap(
        context: Context,
        onEndpointReady: suspend (DiscoveredEndpoint) -> T,
    ): T? {
        if (!isColdStartSupportedForSdk(Build.VERSION.SDK_INT)) {
            return null
        }
        if (!StealthDevOptions.hasWriteSecureSettings(context)) {
            return null
        }

        val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)
            ?: return null

        // Avoid tearing down an active STA connection if chip lacks STA+AP concurrency
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val staApConcurrent = runCatching { wifiManager.isStaApConcurrencySupported }.getOrDefault(false)
            if (!staApConcurrent && isWifiCurrentlyConnected(context)) {
                return null
            }
        }

        val reservationDeferred = CompletableDeferred<WifiManager.LocalOnlyHotspotReservation?>()
        val mainHandler = Handler(Looper.getMainLooper())

        val startedCall = runCatching {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        reservationDeferred.complete(reservation)
                    }

                    override fun onFailed(reason: Int) {
                        reservationDeferred.complete(null)
                    }

                    override fun onStopped() {
                        if (!reservationDeferred.isCompleted) {
                            reservationDeferred.complete(null)
                        }
                    }
                },
                mainHandler,
            )
            true
        }.getOrDefault(false)

        if (!startedCall) return null

        val reservation = withTimeoutOrNull(4_000L) { reservationDeferred.await() } ?: return null
        VyspotStateStore.log("Cold-start LocalOnlyHotspot active, hunting Wireless ADB port", notify = false)

        try {
            val endpoint = huntConnectPortWithBurst(context) ?: return null
            return onEndpointReady(endpoint)
        } finally {
            withContext(Dispatchers.Main) {
                runCatching { reservation.close() }
            }
            VyspotStateStore.log("Cold-start LocalOnlyHotspot closed", notify = false)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun huntConnectPortWithBurst(context: Context): DiscoveredEndpoint? {
        val nsdManager = context.getSystemService(NsdManager::class.java) ?: return null
        val found = CompletableDeferred<DiscoveredEndpoint>()

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) = Unit
            override fun onServiceLost(service: NsdServiceInfo?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                runCatching { nsdManager.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null || found.isCompleted) return
                runCatching {
                    nsdManager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                            override fun onServiceResolved(resolved: NsdServiceInfo?) {
                                val port = resolved?.port ?: return
                                val host = resolved.host?.hostAddress ?: "127.0.0.1"
                                if (port > 0) {
                                    found.complete(DiscoveredEndpoint(host = host, port = port))
                                }
                            }
                        },
                    )
                }
            }
        }

        val started = runCatching {
            nsdManager.discoverServices(SERVICE_ADB_TLS_CONNECT, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            true
        }.getOrDefault(false)
        if (!started) return null

        return try {
            val resolver = context.contentResolver
            for (i in 0 until BURST_ITERATIONS) {
                if (found.isCompleted) break
                runCatching {
                    Settings.Global.putInt(resolver, StealthDevOptions.GLOBAL_ADB_WIFI_ENABLED, 1)
                }
                delay(BURST_INTERVAL_MS)
            }
            withTimeoutOrNull(2_500L) { found.await() }
        } finally {
            runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
        }
    }
}
