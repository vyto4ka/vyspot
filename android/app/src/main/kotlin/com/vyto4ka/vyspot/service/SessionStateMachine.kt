package com.vyto4ka.vyspot.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.vyto4ka.vyspot.doctor.ServiceDoctor
import com.vyto4ka.vyspot.privilege.HelperClient
import com.vyto4ka.vyspot.privilege.PrivilegeCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Thread-safe session state machine orchestrating:
 * - `PrivilegeCoordinator` + `HelperClient` (`testtunN`, `setPreferTestNetworks`, `startTethering`)
 * - `UpstreamMonitor` + two-step `Self-Probe` against `keqdroid:outside-vpn`
 * - `DataplaneJni` (`libvyspot_dataplane.so`)
 * - `< 1 ms` `EgressGate` Kill Switch & `Hot Re-pinning` via `ConnectivityManager.NetworkCallback`
 * - Guaranteed idempotent rollback on stop or failure.
 */
object SessionStateMachine {

    const val ERR_PRIVILEGE_UNAVAILABLE = "ERR_PRIVILEGE_UNAVAILABLE"
    const val ERR_TEST_NETWORK_UNSUPPORTED = "ERR_TEST_NETWORK_UNSUPPORTED"
    const val ERR_KEQDROID_SPLIT_EXCLUDED = "ERR_KEQDROID_SPLIT_EXCLUDED"
    const val ERR_VPN_INACTIVE = "ERR_VPN_INACTIVE"
    const val ERR_SOCKS5_UNREACHABLE = "ERR_SOCKS5_UNREACHABLE"
    const val ERR_TEST_TUN_FAILED = "ERR_TEST_TUN_FAILED"
    const val ERR_DATAPLANE_START_FAILED = "ERR_DATAPLANE_START_FAILED"
    const val ERR_PREFER_TEST_FAILED = "ERR_PREFER_TEST_FAILED"
    const val ERR_TETHERING_FAILED = "ERR_TETHERING_FAILED"
    const val ERR_UPSTREAM_LOST = "ERR_UPSTREAM_LOST"

    data class StartOutcome(
        val ok: Boolean,
        val errorCode: String = "",
        val message: String = "",
    ) {
        fun toResultMap(): Map<String, Any> = if (ok) {
            mapOf("ok" to true)
        } else {
            mapOf(
                "ok" to false,
                "errorCode" to errorCode,
                "message" to message,
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var dataplaneHandle: Long = 0L

    @Volatile
    private var heldTunPfd: ParcelFileDescriptor? = null

    @Volatile
    private var usedHelperControlPlane: Boolean = false

    @Volatile
    private var activeVpnNetHandle: Long = 0L

    @Volatile
    private var activeDnsTarget: String = "172.19.0.2:53"

    @Volatile
    private var sessionStartedElapsedMs: Long = 0L

    @Volatile
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var graceTimerJob: Job? = null

    @Volatile
    private var telemetryLoopJob: Job? = null

    @Volatile
    var onServiceStopRequested: (() -> Unit)? = null

    internal fun buildDataplaneConfigJson(
        tunFd: Int,
        mtu: Int,
        ipv6Enabled: Boolean,
        upstreamMode: String,
        vpnNetHandle: Long,
        dnsTarget: String,
        settings: VyspotSettingsData,
        fallbackEnabled: Boolean,
    ): String = JSONObject().apply {
        put("tunFd", tunFd)
        put("mtu", mtu)
        put("ipv6Enabled", ipv6Enabled)
        put("upstreamMode", upstreamMode)
        put("vpnNetHandle", vpnNetHandle)
        put("dnsTarget", dnsTarget)
        put("blockDot853", settings.blockDot853)
        put("udpNatMode", settings.udpNatMode)
        put("egressGateOpen", true)
        put("socks5Addr", "${settings.socks5Host}:${settings.socks5Port}")
        put("socks5User", settings.socks5User)
        put("socks5Pass", settings.socks5Pass)
        put("fallbackEnabled", fallbackEnabled)
        put("fallbackListenAddr", "0.0.0.0:${settings.fallbackPort}")
    }.toString()

    suspend fun startSession(
        context: Context,
        overrideSettings: VyspotSettingsData? = null,
    ): StartOutcome = mutex.withLock {
        val appCtx = context.applicationContext
        VyspotStateStore.ensureInitialized(appCtx)
        if (overrideSettings != null) {
            VyspotStateStore.saveSettings(appCtx, overrideSettings, notify = false)
        }
        val settings = VyspotStateStore.getSettings(appCtx)

        val currentPhase = VyspotStateStore.getSession().phase
        if (currentPhase == SessionSnapshot.PHASE_RUNNING || currentPhase == SessionSnapshot.PHASE_RECONNECTING) {
            return@withLock StartOutcome(ok = true)
        }

        // Clean any leftover handles from a previous interrupted run
        rollbackInternalLocked(appCtx)

        VyspotStateStore.updateSession(appCtx) {
            SessionSnapshot(
                phase = SessionSnapshot.PHASE_STARTING,
                mtu = settings.customMtu,
                errorCode = "",
                errorMessage = "",
            )
        }
        VyspotStateStore.log(
            "Starting vyspot session (mode=${settings.upstreamMode}, channels=${settings.channels.joinToString(",")}, " +
                "privMode=${settings.privilegeMode}, mtuMode=${settings.mtuMode}/${settings.customMtu}, " +
                "allowIpv6=${settings.allowIpv6}, dataplaneLoaded=${DataplaneJni.isLoaded}" +
                (if (DataplaneJni.loadError.isNotEmpty()) ", loadErr=${DataplaneJni.loadError}" else "") + ")",
        )

        VyspotStateStore.updateDoctor(notify = false, snapshot = ServiceDoctor.inspect(appCtx))

        if (settings.upstreamMode == "fallback_only") {
            return@withLock startFallbackOnlyLocked(appCtx, settings)
        }

        // 1. Ensure UID 2000 / UID 0 helper
        val helperReady = PrivilegeCoordinator.ensureHelper(appCtx, settings)
        val helperAlive = HelperClient.isAlive()
        val privAfterHelper = VyspotStateStore.getPrivilege()
        VyspotStateStore.log(
            "Step 1/7 Helper: ready=$helperReady, alive=$helperAlive, source=${privAfterHelper.activeSource}, uid=${privAfterHelper.helperUid}",
            notify = false,
        )
        if (!helperReady || !helperAlive) {
            return@withLock failStartLocked(
                appCtx,
                ERR_PRIVILEGE_UNAVAILABLE,
                "Privileged helper (UID 2000 / Shizuku / Wireless ADB / Root) is not connected (source=${privAfterHelper.activeSource})",
            )
        }

        // 2. Run TestNetworkManager capability probe
        val probe = HelperClient.runProbe()
        PrivilegeCoordinator.refreshState(appCtx)
        VyspotStateStore.log(
            "Step 2/7 Probe: supported=${probe?.supported}, hasTestNet=${probe?.hasTestNetwork}, " +
                "hasPreferTest=${probe?.hasPreferTestNetworks}, sdk=${probe?.sdkInt}, uid=${probe?.uid}, detail=${probe?.detail}",
            notify = false,
        )
        if (probe != null && !probe.supported) {
            return@withLock failStartLocked(
                appCtx,
                ERR_TEST_NETWORK_UNSUPPORTED,
                "TestNetwork tethering API unsupported on this firmware: ${probe.detail}",
            )
        }

        // 3. Validate upstream (VPN + two-step Self-Probe, or SOCKS5)
        val upstreamEval = UpstreamMonitor.evaluate(appCtx, settings, performActiveProbes = true)
        VyspotStateStore.updateUpstream(notify = false) { upstreamEval.snapshot }
        VyspotStateStore.log(
            "Step 3/7 Upstream: vpnActive=${upstreamEval.vpnDetails.vpnActive}, owner=${upstreamEval.snapshot.vpnOwnerPackage}, " +
                "netHandle=${upstreamEval.vpnDetails.networkHandle}, vpnMtu=${upstreamEval.vpnDetails.vpnMtu}, " +
                "ipv6=${upstreamEval.vpnDetails.vpnHasIpv6}, dns=${upstreamEval.vpnDetails.vpnDns}, " +
                "selfProbe=${upstreamEval.selfProbeResult}, socks5Ok=${upstreamEval.snapshot.socks5Reachable}",
            notify = false,
        )

        when (settings.upstreamMode) {
            "vpn" -> {
                if (upstreamEval.selfProbeResult == UpstreamMonitor.SelfProbeResult.SplitExcluded) {
                    return@withLock failStartLocked(
                        appCtx,
                        ERR_KEQDROID_SPLIT_EXCLUDED,
                        "vyspot is excluded from keqdroid per-app VPN (outside-vpn). Include vyspot in keqdroid split tunneling.",
                    )
                }
                if (!upstreamEval.vpnDetails.vpnActive || upstreamEval.vpnDetails.networkHandle == 0L) {
                    return@withLock failStartLocked(
                        appCtx,
                        ERR_VPN_INACTIVE,
                        "No active system VPN tunnel detected. Connect keqdroid or switch upstream mode.",
                    )
                }
            }

            "socks5" -> {
                if (!upstreamEval.snapshot.socks5Reachable) {
                    return@withLock failStartLocked(
                        appCtx,
                        ERR_SOCKS5_UNREACHABLE,
                        "SOCKS5 proxy ${settings.socks5Host}:${settings.socks5Port} is unreachable. Enable LAN proxy in keqdroid.",
                    )
                }
            }
        }

        val resolvedMtu = if (settings.mtuMode == "auto" && settings.upstreamMode == "vpn") {
            upstreamEval.vpnDetails.vpnMtu.coerceIn(1280, 1500)
        } else {
            settings.customMtu.coerceIn(1280, 1500)
        }

        // Conditional IPv6 on testtunN: prevent SLAAC RA delays when upstream TUN is IPv4-only
        val resolvedIpv6 = settings.allowIpv6 &&
            (settings.upstreamMode == "vpn" && upstreamEval.vpnDetails.vpnHasIpv6)

        val resolvedDns = UpstreamMonitor.resolveDnsTarget(settings, upstreamEval.vpnDetails)
        val vpnHandle = if (settings.upstreamMode == "vpn") upstreamEval.vpnDetails.networkHandle else 0L

        // 4. Create testtunN via UID 2000 helper
        val tunRes = HelperClient.setupTestTun(resolvedMtu, resolvedIpv6)
        VyspotStateStore.log(
            "Step 4/7 setupTestTun(mtu=$resolvedMtu, ipv6=$resolvedIpv6): ok=${tunRes.ok}, " +
                "iface=${tunRes.ifaceName}, pfdFd=${tunRes.pfd?.fd ?: -1}, err=${tunRes.errorMessage}",
            notify = false,
        )
        if (!tunRes.ok || tunRes.pfd == null) {
            return@withLock failStartLocked(
                appCtx,
                ERR_TEST_TUN_FAILED,
                tunRes.errorMessage.ifEmpty { "Failed to setup TestNetwork TUN interface" },
            )
        }
        heldTunPfd = tunRes.pfd
        usedHelperControlPlane = true

        // 5. Duplicate FD cleanly and detach raw descriptor for Rust Dataplane ownership
        val rustTunFd = runCatching {
            ParcelFileDescriptor.dup(tunRes.pfd.fileDescriptor).detachFd()
        }.getOrElse { err ->
            rollbackInternalLocked(appCtx)
            return@withLock failStartLocked(
                appCtx,
                ERR_TEST_TUN_FAILED,
                "Failed to dup testtunN file descriptor (${err.javaClass.simpleName}: ${err.message})",
            )
        }

        val configJson = buildDataplaneConfigJson(
            tunFd = rustTunFd,
            mtu = resolvedMtu,
            ipv6Enabled = resolvedIpv6,
            upstreamMode = settings.upstreamMode,
            vpnNetHandle = vpnHandle,
            dnsTarget = resolvedDns,
            settings = settings,
            fallbackEnabled = false,
        )
        VyspotStateStore.log(
            "Step 5/7 nativeStart: rustTunFd=$rustTunFd, mtu=$resolvedMtu, ipv6=$resolvedIpv6, " +
                "mode=${settings.upstreamMode}, vpnHandle=$vpnHandle, dns=$resolvedDns, udpNat=${settings.udpNatMode}",
            notify = false,
        )

        val startRes = DataplaneJni.startWithDetail(configJson)
        if (startRes.handle == 0L) {
            runCatching { ParcelFileDescriptor.adoptFd(rustTunFd).close() }
            rollbackInternalLocked(appCtx)
            val detail = startRes.errorDetail.ifEmpty { "Failed to initialize Rust userspace dataplane engine" }
            return@withLock failStartLocked(
                appCtx,
                ERR_DATAPLANE_START_FAILED,
                detail,
            )
        }
        dataplaneHandle = startRes.handle
        activeVpnNetHandle = vpnHandle
        activeDnsTarget = resolvedDns
        VyspotStateStore.log("Step 5/7 nativeStart OK: handle=${startRes.handle}", notify = false)

        // 6. Enable setPreferTestNetworks(true) in AOSP Tethering
        val preferRes = HelperClient.setPreferTestNetworks(true)
        VyspotStateStore.log(
            "Step 6/7 setPreferTestNetworks(true): ok=${preferRes.ok}, msg=${preferRes.message}",
            notify = false,
        )
        if (!preferRes.ok) {
            rollbackInternalLocked(appCtx)
            return@withLock failStartLocked(
                appCtx,
                ERR_PREFER_TEST_FAILED,
                "setPreferTestNetworks(true) failed: ${preferRes.message}",
            )
        }

        // 7. Start selected tethering channels (wifi -> 0, usb -> 1, ethernet -> 5)
        val startedChannels = mutableListOf<String>()
        var lastTetherError = ""
        for (channel in settings.channels) {
            val tetherType = HelperClient.channelToTetheringType(channel) ?: continue
            val tRes = HelperClient.startTethering(tetherType)
            VyspotStateStore.log(
                "Step 7/7 startTethering($channel, type=$tetherType): ok=${tRes.ok}, msg=${tRes.message}",
                notify = false,
            )
            if (tRes.ok) {
                startedChannels.add(channel)
            } else {
                lastTetherError = tRes.message
            }
        }

        if (startedChannels.isEmpty()) {
            rollbackInternalLocked(appCtx)
            return@withLock failStartLocked(
                appCtx,
                ERR_TETHERING_FAILED,
                lastTetherError.ifEmpty { "Failed to activate selected tethering channels" },
            )
        }

        sessionStartedElapsedMs = SystemClock.elapsedRealtime()

        if (settings.upstreamMode == "vpn") {
            registerVpnWatcherLocked(appCtx)
        }
        startTelemetryLoopLocked(appCtx)

        VyspotStateStore.updateSession(appCtx) {
            SessionSnapshot(
                phase = SessionSnapshot.PHASE_RUNNING,
                ifaceName = tunRes.ifaceName,
                activeChannels = startedChannels,
                mtu = resolvedMtu,
                ipv6Active = resolvedIpv6,
                dnsTarget = resolvedDns,
                fallbackEndpoint = "",
                errorCode = "",
                errorMessage = "",
            )
        }
        VyspotStateStore.log("Session active on ${tunRes.ifaceName} (MTU=$resolvedMtu, channels=${startedChannels.joinToString(",")})")
        StartOutcome(ok = true)
    }

    private fun startFallbackOnlyLocked(
        appCtx: Context,
        settings: VyspotSettingsData,
    ): StartOutcome {
        val upstreamEval = UpstreamMonitor.evaluate(appCtx, settings, performActiveProbes = true)
        VyspotStateStore.updateUpstream(notify = false) { upstreamEval.snapshot }

        if (upstreamEval.selfProbeResult == UpstreamMonitor.SelfProbeResult.SplitExcluded) {
            return failStartLocked(
                appCtx,
                ERR_KEQDROID_SPLIT_EXCLUDED,
                "vyspot is excluded from keqdroid per-app VPN (outside-vpn).",
            )
        }

        val vpnHandle = if (upstreamEval.vpnDetails.vpnActive) upstreamEval.vpnDetails.networkHandle else 0L
        val resolvedDns = UpstreamMonitor.resolveDnsTarget(settings, upstreamEval.vpnDetails)
        val configJson = buildDataplaneConfigJson(
            tunFd = -1,
            mtu = settings.customMtu.coerceIn(1280, 1500),
            ipv6Enabled = settings.allowIpv6,
            upstreamMode = "fallback_only",
            vpnNetHandle = vpnHandle,
            dnsTarget = resolvedDns,
            settings = settings,
            fallbackEnabled = true,
        )

        val startRes = DataplaneJni.startWithDetail(configJson)
        if (startRes.handle == 0L) {
            val detail = startRes.errorDetail.ifEmpty {
                "Failed to bind Local Proxy Fallback on port ${settings.fallbackPort}"
            }
            return failStartLocked(
                appCtx,
                ERR_DATAPLANE_START_FAILED,
                detail,
            )
        }

        dataplaneHandle = startRes.handle
        usedHelperControlPlane = false
        activeVpnNetHandle = vpnHandle
        activeDnsTarget = resolvedDns
        sessionStartedElapsedMs = SystemClock.elapsedRealtime()

        val lanIp = detectHotspotLanIpv4()
        val endpoint = "$lanIp:${settings.fallbackPort}"
        startTelemetryLoopLocked(appCtx)

        VyspotStateStore.updateSession(appCtx) {
            SessionSnapshot(
                phase = SessionSnapshot.PHASE_RUNNING,
                ifaceName = "lo-proxy",
                activeChannels = settings.channels,
                mtu = settings.customMtu,
                ipv6Active = false,
                dnsTarget = resolvedDns,
                fallbackEndpoint = endpoint,
                errorCode = "",
                errorMessage = "",
            )
        }
        VyspotStateStore.log("Local Proxy Fallback active on $endpoint (PAC: http://$endpoint/proxy.pac)")
        return StartOutcome(ok = true)
    }

    suspend fun stopSession(
        context: Context,
        errorCode: String = "",
        errorMessage: String = "",
    ): Boolean = mutex.withLock {
        val appCtx = context.applicationContext
        VyspotStateStore.updateSession(appCtx) {
            it.copy(phase = SessionSnapshot.PHASE_STOPPING)
        }
        rollbackInternalLocked(appCtx)

        val targetPhase = if (errorCode.isNotEmpty()) {
            SessionSnapshot.PHASE_ERROR
        } else {
            SessionSnapshot.PHASE_IDLE
        }

        VyspotStateStore.updateSession(appCtx) {
            SessionSnapshot(
                phase = targetPhase,
                mtu = VyspotStateStore.getSettings(appCtx).customMtu,
                errorCode = errorCode,
                errorMessage = errorMessage,
            )
        }
        VyspotStateStore.updateClients(notify = true, clients = emptyList())
        if (errorCode.isNotEmpty()) {
            VyspotStateStore.log("Session stopped with $errorCode: $errorMessage")
        } else {
            VyspotStateStore.log("Session stopped cleanly")
        }
        onServiceStopRequested?.invoke()
        true
    }

    /**
     * Synchronous emergency teardown invoked from `VyspotForegroundService.onDestroy()`.
     */
    fun emergencyStopBlocking(context: Context) {
        val appCtx = context.applicationContext
        rollbackInternalLocked(appCtx)
        val cur = VyspotStateStore.getSession()
        if (cur.phase != SessionSnapshot.PHASE_ERROR) {
            VyspotStateStore.updateSession(appCtx) {
                SessionSnapshot(phase = SessionSnapshot.PHASE_IDLE)
            }
        }
    }

    suspend fun refreshFullProbe(context: Context): String {
        val appCtx = context.applicationContext
        VyspotStateStore.ensureInitialized(appCtx)
        val settings = VyspotStateStore.getSettings(appCtx)
        val priv = PrivilegeCoordinator.refreshState(appCtx)
        val upstreamEval = UpstreamMonitor.evaluate(appCtx, settings, performActiveProbes = true)
        val doctor = ServiceDoctor.inspect(appCtx)
        val clients = if (priv.helperAlive) HelperClient.readNeighbors() else emptyList()
        return VyspotStateStore.updateComposite(
            notify = true,
            upstream = upstreamEval.snapshot,
            privilege = priv,
            doctor = doctor,
            clients = clients,
        )
    }

    private fun registerVpnWatcherLocked(appCtx: Context) {
        unregisterVpnWatcherLocked(appCtx)
        val cm = appCtx.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                handleVpnLost(appCtx, network)
            }

            override fun onAvailable(network: Network) {
                handleVpnRecoveredOrUpdated(appCtx)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                handleVpnRecoveredOrUpdated(appCtx)
            }
        }

        val registered = runCatching {
            cm.registerNetworkCallback(request, callback)
            true
        }.getOrDefault(false)
        if (registered) {
            vpnCallback = callback
        }
    }

    private fun unregisterVpnWatcherLocked(appCtx: Context) {
        graceTimerJob?.cancel()
        graceTimerJob = null
        val cb = vpnCallback ?: return
        vpnCallback = null
        val cm = appCtx.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun handleVpnLost(appCtx: Context, lostNetwork: Network) {
        val handle = dataplaneHandle
        if (handle == 0L) return

        // Close EgressGate atomically in < 1 ms BEFORE evaluating anything else
        if (DataplaneJni.isLoaded) {
            DataplaneJni.nativeUpdateUpstream(handle, 0L, activeDnsTarget, false)
        }

        val stillActiveVpn = UpstreamMonitor.readActiveVpn(appCtx)
        if (stillActiveVpn.vpnActive &&
            stillActiveVpn.networkHandle != 0L &&
            stillActiveVpn.networkHandle != lostNetwork.networkHandle
        ) {
            // Seamless replacement tunnel already up; re-verify via Self-Probe
            handleVpnRecoveredOrUpdated(appCtx)
            return
        }

        activeVpnNetHandle = 0L
        val settings = VyspotStateStore.getSettings(appCtx)
        VyspotStateStore.updateSession(appCtx) { cur ->
            if (cur.isActive) cur.copy(phase = SessionSnapshot.PHASE_RECONNECTING) else cur
        }
        VyspotStateStore.log("VPN upstream lost — EgressGate closed, waiting ${settings.graceWindowMs} ms")

        graceTimerJob?.cancel()
        graceTimerJob = scope.launch {
            delay(settings.graceWindowMs.toLong().coerceAtLeast(0L))
            val latestVpn = UpstreamMonitor.readActiveVpn(appCtx)
            if (!latestVpn.vpnActive) {
                if (settings.killSwitch) {
                    stopSession(
                        context = appCtx,
                        errorCode = ERR_UPSTREAM_LOST,
                        errorMessage = "VPN upstream lost for > ${settings.graceWindowMs} ms (Kill Switch)",
                    )
                }
            }
        }
    }

    private fun handleVpnRecoveredOrUpdated(appCtx: Context) {
        scope.launch {
            val handle = dataplaneHandle
            if (handle == 0L) return@launch
            val settings = VyspotStateStore.getSettings(appCtx)
            if (settings.upstreamMode != "vpn") return@launch

            val eval = UpstreamMonitor.evaluate(appCtx, settings, performActiveProbes = true)
            VyspotStateStore.updateUpstream(notify = false) { eval.snapshot }

            if (eval.selfProbeResult == UpstreamMonitor.SelfProbeResult.SplitExcluded) {
                if (DataplaneJni.isLoaded) {
                    DataplaneJni.nativeUpdateUpstream(handle, 0L, activeDnsTarget, false)
                }
                stopSession(
                    context = appCtx,
                    errorCode = ERR_KEQDROID_SPLIT_EXCLUDED,
                    errorMessage = "vyspot was excluded from keqdroid split tunnel during reconnect",
                )
                return@launch
            }

            if (eval.vpnDetails.vpnActive && eval.vpnDetails.networkHandle != 0L) {
                graceTimerJob?.cancel()
                graceTimerJob = null
                val newHandle = eval.vpnDetails.networkHandle
                val newDns = UpstreamMonitor.resolveDnsTarget(settings, eval.vpnDetails)
                val changed = newHandle != activeVpnNetHandle || newDns != activeDnsTarget
                activeVpnNetHandle = newHandle
                activeDnsTarget = newDns

                if (DataplaneJni.isLoaded) {
                    DataplaneJni.nativeUpdateUpstream(handle, newHandle, newDns, true)
                }
                VyspotStateStore.updateSession(appCtx) { cur ->
                    if (cur.phase == SessionSnapshot.PHASE_RECONNECTING || changed) {
                        cur.copy(
                            phase = SessionSnapshot.PHASE_RUNNING,
                            dnsTarget = newDns,
                        )
                    } else {
                        cur
                    }
                }
                if (changed) {
                    VyspotStateStore.log("Hot Re-pinning: switched upstream to vpnHandle=$newHandle, dns=$newDns")
                }
            }
        }
    }

    private fun startTelemetryLoopLocked(appCtx: Context) {
        telemetryLoopJob?.cancel()
        telemetryLoopJob = scope.launch {
            var prevRx = 0L
            var prevTx = 0L
            var prevTickMs = SystemClock.elapsedRealtime()
            var tickCounter = 0

            while (isActive && dataplaneHandle != 0L) {
                delay(1_000L)
                val handle = dataplaneHandle
                if (handle == 0L) break

                val nowMs = SystemClock.elapsedRealtime()
                val dtMs = (nowMs - prevTickMs).coerceAtLeast(1L)
                prevTickMs = nowMs

                val statsJson = if (DataplaneJni.isLoaded) {
                    runCatching { DataplaneJni.nativeGetStatsJson(handle) }.getOrDefault("{}")
                } else {
                    "{}"
                }
                val obj = runCatching { JSONObject(statsJson) }.getOrNull()
                val rxBytes = obj?.optLong("rxBytes", 0L) ?: 0L
                val txBytes = obj?.optLong("txBytes", 0L) ?: 0L
                val activeTcp = obj?.optInt("activeTcp", 0) ?: 0
                val activeUdp = obj?.optInt("activeUdp", 0) ?: 0

                val rxBps = ((rxBytes - prevRx).coerceAtLeast(0L) * 1_000L) / dtMs
                val txBps = ((txBytes - prevTx).coerceAtLeast(0L) * 1_000L) / dtMs
                prevRx = rxBytes
                prevTx = txBytes

                val uptimeSec = ((nowMs - sessionStartedElapsedMs).coerceAtLeast(0L)) / 1_000L

                tickCounter++
                if (tickCounter % 3 == 0 && usedHelperControlPlane && HelperClient.isAlive()) {
                    val neighbors = HelperClient.readNeighbors()
                    VyspotStateStore.updateClients(notify = false, clients = neighbors)
                }

                // Do not wake EventChannel listeners when UI is hidden in background;
                // MainActivity's 1 Hz foreground ticker streams snapshots when uiVisible == true.
                VyspotStateStore.updateSession(appCtx, notify = false) { cur ->
                    if (!cur.isActive) cur else cur.copy(
                        rxBytes = rxBytes,
                        txBytes = txBytes,
                        rxBps = rxBps,
                        txBps = txBps,
                        activeTcp = activeTcp,
                        activeUdp = activeUdp,
                        uptimeSec = uptimeSec,
                    )
                }
            }
        }
    }

    private fun rollbackInternalLocked(appCtx: Context) {
        telemetryLoopJob?.cancel()
        telemetryLoopJob = null
        unregisterVpnWatcherLocked(appCtx)

        val handle = dataplaneHandle
        dataplaneHandle = 0L
        if (handle != 0L && DataplaneJni.isLoaded) {
            runCatching { DataplaneJni.nativeStop(handle) }
        }

        val pfd = heldTunPfd
        heldTunPfd = null
        if (pfd != null) {
            runCatching { pfd.close() }
        }

        if (usedHelperControlPlane || HelperClient.isAlive()) {
            usedHelperControlPlane = false
            runCatching { HelperClient.stopTethering(HelperClient.TETHERING_STOP_ALL) }
            runCatching { HelperClient.setPreferTestNetworks(false) }
            runCatching { HelperClient.teardownTestTun() }
        }
        activeVpnNetHandle = 0L
    }

    private fun failStartLocked(
        appCtx: Context,
        errorCode: String,
        message: String,
    ): StartOutcome {
        VyspotStateStore.updateSession(appCtx) {
            SessionSnapshot(
                phase = SessionSnapshot.PHASE_ERROR,
                mtu = VyspotStateStore.getSettings(appCtx).customMtu,
                errorCode = errorCode,
                errorMessage = message,
            )
        }
        VyspotStateStore.log("Start failed [$errorCode]: $message")
        onServiceStopRequested?.invoke()
        return StartOutcome(ok = false, errorCode = errorCode, message = message)
    }

    private fun detectHotspotLanIpv4(): String {
        val preferredPrefixes = listOf("ap", "wlan", "swlan", "softap", "rndis", "ncm", "usb", "eth")
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (nif in Collections.list(ifaces)) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("testtun") || name.startsWith("rmnet")) continue
                val rank = preferredPrefixes.indexOfFirst { name.startsWith(it) }.let {
                    if (it >= 0) it else preferredPrefixes.size
                }
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("172.19.0.") && !ip.startsWith("192.0.2.")) {
                            candidates.add(rank to ip)
                        }
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second ?: "192.168.43.1"
    }
}
