package com.vyto4ka.vyspot.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.vyto4ka.vyspot.privilege.HelperClient
import java.net.ConnectException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Upstream VPN (`com.keqdroid.keqdroid` or generic `VpnService`) and SOCKS5 (`127.0.0.1:1080`) monitor,
 * including two-step `Self-Probe` against `keqdroid` `OwnerGuard` (`keqdroid:outside-vpn` / `RejectTCPBeforeHandshake`).
 */
object UpstreamMonitor {

    const val KEQDROID_PACKAGE = "com.keqdroid.keqdroid"
    const val KEQDROID_TUN_IPV4 = "172.19.0.1"
    const val KEQDROID_TUN_DNS = "172.19.0.2"
    const val DEFAULT_TUN_MTU = 1400
    const val SELF_PROBE_HOST = "1.1.1.1"
    const val SELF_PROBE_PORT = 443
    const val SELF_PROBE_TIMEOUT_MS = 750
    const val SPLIT_RST_THRESHOLD_MS = 20L

    enum class SelfProbeResult {
        Allowed,
        SplitExcluded,
        VpnInactive,
    }

    enum class TcpProbeOutcome {
        Connected,
        Refused,
        TimedOut,
        OtherError,
        Skipped,
    }

    data class ActiveVpnDetails(
        val network: Network?,
        val networkHandle: Long,
        val vpnActive: Boolean,
        val vpnMtu: Int,
        val vpnHasIpv6: Boolean,
        val vpnDns: String,
        val hasKeqdroidSignature: Boolean,
    )

    data class UpstreamEvaluation(
        val snapshot: UpstreamSnapshot,
        val vpnDetails: ActiveVpnDetails,
        val selfProbeResult: SelfProbeResult,
    )

    /**
     * Pure classification logic for the two-step `Self-Probe` against `keqdroid:outside-vpn`.
     *
     * Step 1: If `UID 2000` (`helperVpnOwnerPackage`) sees `com.keqdroid.keqdroid` owning an active VPN
     *         while our `App UID` cannot see `TRANSPORT_VPN`, Android's per-app VPN exclusion hid the
     *         tunnel from our UID -> [SelfProbeResult.SplitExcluded].
     * Step 2: If `App UID` sees `TRANSPORT_VPN`, a non-DNS TCP probe (`1.1.1.1:443`) bound via
     *         `vpnNetwork.bindSocket(socket)` checks for an instant local `ECONNREFUSED` (`< 20 ms`),
     *         which is the signature of `RejectTCPBeforeHandshake` in `keqdroid`'s `OwnerGuard` ->
     *         [SelfProbeResult.SplitExcluded].
     */
    internal fun classifySelfProbe(
        appSeesVpnTransport: Boolean,
        helperVpnOwnerPackage: String,
        isKeqdroidSignature: Boolean,
        tcpOutcome: TcpProbeOutcome,
        tcpElapsedMs: Long,
    ): SelfProbeResult {
        val ownerTrimmed = helperVpnOwnerPackage.trim()
        val isKeqdroidVpn = ownerTrimmed == KEQDROID_PACKAGE || isKeqdroidSignature

        if (!appSeesVpnTransport) {
            return if (ownerTrimmed == KEQDROID_PACKAGE) {
                SelfProbeResult.SplitExcluded
            } else {
                SelfProbeResult.VpnInactive
            }
        }

        if (isKeqdroidVpn &&
            tcpOutcome == TcpProbeOutcome.Refused &&
            tcpElapsedMs in 0 until SPLIT_RST_THRESHOLD_MS
        ) {
            return SelfProbeResult.SplitExcluded
        }

        return SelfProbeResult.Allowed
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean =
        readPackageInfo(context, packageName) != null

    fun readPackageVersion(context: Context, packageName: String): String =
        readPackageInfo(context, packageName)?.versionName.orEmpty()

    private fun readPackageInfo(context: Context, packageName: String): PackageInfo? =
        runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        }.getOrNull()

    fun openKeqdroid(context: Context): Boolean {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(KEQDROID_PACKAGE)
            ?: pm.getLeanbackLaunchIntentForPackage(KEQDROID_PACKAGE)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    /**
     * Reads active `TRANSPORT_VPN` visible to `App UID`.
     * Importantly inspects `cm.activeNetwork` first so per-app VPN exclusion (`disallowAllowed`) is accurately reflected.
     */
    fun readActiveVpn(context: Context): ActiveVpnDetails {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return ActiveVpnDetails(
                network = null,
                networkHandle = 0L,
                vpnActive = false,
                vpnMtu = DEFAULT_TUN_MTU,
                vpnHasIpv6 = false,
                vpnDns = KEQDROID_TUN_DNS,
                hasKeqdroidSignature = false,
            )

        val activeNet = runCatching { cm.activeNetwork }.getOrNull()
        val activeCaps = activeNet?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }

        val vpnNetwork: Network? = if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            activeNet
        } else {
            // Secondary lookup only when default network isn't set or OEM reports VPN separately while still routing UID
            @Suppress("DEPRECATION")
            runCatching {
                cm.allNetworks.firstOrNull { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    caps != null &&
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                        cm.getLinkProperties(net)?.routes?.any { it.isDefaultRoute } == true &&
                        activeNet == net
                }
            }.getOrNull()
        }

        if (vpnNetwork == null) {
            return ActiveVpnDetails(
                network = null,
                networkHandle = 0L,
                vpnActive = false,
                vpnMtu = DEFAULT_TUN_MTU,
                vpnHasIpv6 = false,
                vpnDns = KEQDROID_TUN_DNS,
                hasKeqdroidSignature = false,
            )
        }

        val lp: LinkProperties? = runCatching { cm.getLinkProperties(vpnNetwork) }.getOrNull()
        val mtu = lp?.mtu?.takeIf { it in 1280..1500 } ?: DEFAULT_TUN_MTU
        val hasIpv6Default = lp?.routes?.any { route ->
            route.isDefaultRoute && route.destination.address is Inet6Address
        } == true

        val dnsServers = lp?.dnsServers.orEmpty()
        val primaryDns = dnsServers.firstOrNull { it is Inet4Address }?.hostAddress
            ?: dnsServers.firstOrNull()?.hostAddress?.substringBefore('%')
            ?: KEQDROID_TUN_DNS

        val hasKeqdroidAddr = lp?.linkAddresses?.any { la ->
            la.address.hostAddress == KEQDROID_TUN_IPV4
        } == true
        val hasKeqdroidDns = dnsServers.any { it.hostAddress == KEQDROID_TUN_DNS }

        return ActiveVpnDetails(
            network = vpnNetwork,
            networkHandle = vpnNetwork.networkHandle,
            vpnActive = true,
            vpnMtu = mtu,
            vpnHasIpv6 = hasIpv6Default,
            vpnDns = primaryDns,
            hasKeqdroidSignature = hasKeqdroidAddr || hasKeqdroidDns,
        )
    }

    /**
     * Runs the two-step `Self-Probe` against `keqdroid:outside-vpn` (`OwnerGuard`).
     */
    fun runTwoStepSelfProbe(
        vpnDetails: ActiveVpnDetails,
        helperVpnOwnerPackage: String,
        performTcpCheck: Boolean = true,
    ): SelfProbeResult {
        if (!vpnDetails.vpnActive || vpnDetails.network == null) {
            return classifySelfProbe(
                appSeesVpnTransport = false,
                helperVpnOwnerPackage = helperVpnOwnerPackage,
                isKeqdroidSignature = vpnDetails.hasKeqdroidSignature,
                tcpOutcome = TcpProbeOutcome.Skipped,
                tcpElapsedMs = 0L,
            )
        }

        val isKeqdroidVpn =
            helperVpnOwnerPackage.trim() == KEQDROID_PACKAGE || vpnDetails.hasKeqdroidSignature

        if (!performTcpCheck || !isKeqdroidVpn) {
            return classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = helperVpnOwnerPackage,
                isKeqdroidSignature = vpnDetails.hasKeqdroidSignature,
                tcpOutcome = TcpProbeOutcome.Skipped,
                tcpElapsedMs = 0L,
            )
        }

        val (outcome, elapsedMs) = executeBoundTcpProbe(vpnDetails.network)
        return classifySelfProbe(
            appSeesVpnTransport = true,
            helperVpnOwnerPackage = helperVpnOwnerPackage,
            isKeqdroidSignature = vpnDetails.hasKeqdroidSignature,
            tcpOutcome = outcome,
            tcpElapsedMs = elapsedMs,
        )
    }

    private fun executeBoundTcpProbe(vpnNetwork: Network): Pair<TcpProbeOutcome, Long> {
        val socket = Socket()
        val startNanos = SystemClock.elapsedRealtimeNanos()
        return try {
            socket.tcpNoDelay = true
            vpnNetwork.bindSocket(socket)
            socket.connect(InetSocketAddress(SELF_PROBE_HOST, SELF_PROBE_PORT), SELF_PROBE_TIMEOUT_MS)
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L
            TcpProbeOutcome.Connected to elapsedMs
        } catch (e: SocketTimeoutException) {
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L
            TcpProbeOutcome.TimedOut to elapsedMs
        } catch (e: ConnectException) {
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L
            val msg = e.message.orEmpty().lowercase()
            val isRefused = msg.contains("refused") || msg.contains("econnrefused") || msg.contains("reset")
            val outcome = if (isRefused) TcpProbeOutcome.Refused else TcpProbeOutcome.OtherError
            outcome to elapsedMs
        } catch (_: Throwable) {
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L
            TcpProbeOutcome.OtherError to elapsedMs
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Validates SOCKS5 server reachability on `host:port` by sending RFC 1928 version 0x05 greeting.
     */
    fun probeSocks5(host: String, port: Int, timeoutMs: Int = 600): Boolean {
        if (host.isBlank() || port !in 1..65535) return false
        return runCatching {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(host.trim(), port), timeoutMs)
                val out = socket.getOutputStream()
                // VER = 0x05, NMETHODS = 2, METHODS = [0x00 (NO AUTH), 0x02 (USERNAME/PASSWORD)]
                out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
                out.flush()
                val input = socket.getInputStream()
                val ver = input.read()
                val method = input.read()
                ver == 0x05 && method >= 0
            }
        }.getOrDefault(false)
    }

    /**
     * Full evaluation of upstream state (`keqdroid` package, `TRANSPORT_VPN`, `Self-Probe`, `SOCKS5`).
     */
    fun evaluate(
        context: Context,
        settings: VyspotSettingsData,
        performActiveProbes: Boolean = true,
    ): UpstreamEvaluation {
        val keqdroidInstalled = isPackageInstalled(context, KEQDROID_PACKAGE)
        val keqdroidVersion = if (keqdroidInstalled) {
            readPackageVersion(context, KEQDROID_PACKAGE)
        } else {
            ""
        }

        val vpnDetails = readActiveVpn(context)
        val helperOwner = if (HelperClient.isAlive()) {
            HelperClient.getVpnOwnerPackage()
        } else {
            ""
        }

        val effectiveOwner = when {
            helperOwner.isNotBlank() -> helperOwner
            vpnDetails.vpnActive && vpnDetails.hasKeqdroidSignature && keqdroidInstalled -> KEQDROID_PACKAGE
            else -> ""
        }

        val selfProbe = runTwoStepSelfProbe(
            vpnDetails = vpnDetails,
            helperVpnOwnerPackage = effectiveOwner,
            performTcpCheck = performActiveProbes && settings.upstreamMode == "vpn",
        )

        val socks5Reachable = if (performActiveProbes || settings.upstreamMode == "socks5") {
            probeSocks5(settings.socks5Host, settings.socks5Port)
        } else {
            false
        }

        val isKeqdroidTun = (vpnDetails.vpnActive || effectiveOwner == KEQDROID_PACKAGE) &&
            (effectiveOwner == KEQDROID_PACKAGE || vpnDetails.hasKeqdroidSignature)

        val snapshot = UpstreamSnapshot(
            keqdroidInstalled = keqdroidInstalled,
            keqdroidVersion = keqdroidVersion,
            vpnActive = vpnDetails.vpnActive,
            vpnOwnerPackage = effectiveOwner,
            isKeqdroidTun = isKeqdroidTun,
            vpnMtu = vpnDetails.vpnMtu,
            vpnHasIpv6 = vpnDetails.vpnHasIpv6,
            vpnDns = vpnDetails.vpnDns,
            splitExcludedWarning = selfProbe == SelfProbeResult.SplitExcluded,
            socks5Reachable = socks5Reachable,
        )

        return UpstreamEvaluation(
            snapshot = snapshot,
            vpnDetails = vpnDetails,
            selfProbeResult = selfProbe,
        )
    }

    fun resolveDnsTarget(settings: VyspotSettingsData, vpnDetails: ActiveVpnDetails): String {
        val custom = settings.customDns.trim()
        if (custom.isNotEmpty()) {
            return if (custom.contains(':') && !custom.startsWith('[')) {
                val colonCount = custom.count { it == ':' }
                if (colonCount == 1) custom else "[$custom]:53"
            } else if (custom.startsWith('[')) {
                if (custom.contains("]:")) custom else "$custom:53"
            } else {
                "$custom:53"
            }
        }
        val baseDns = if (settings.upstreamMode == "vpn" && vpnDetails.vpnActive) {
            vpnDetails.vpnDns
        } else {
            KEQDROID_TUN_DNS
        }
        return if (baseDns.contains(':')) "[$baseDns]:53" else "$baseDns:53"
    }
}
