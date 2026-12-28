package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Process
import android.provider.Settings
import com.vyto4ka.vyspot.service.VyspotSettingsData
import com.vyto4ka.vyspot.service.VyspotStateStore
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Built-in Wireless ADB client powered by `libadb-android:3.1.1` + `conscrypt-android:2.5.3`.
 *
 * Enforces strict invariants:
 * - Never touches `adb tcpip` or `adb_wifi_enabled` if `ShizukuBridge.isRunning()` is true.
 * - Switches `adbd` to `tcpip:<adbTcpPort>` STRICTLY BEFORE spawning `setsid app_process ... VyspotShellMain`,
 *   so `adbd` restarting onto TCP never tears down the newly spawned `UID 2000` helper process.
 * - Transfers `helper.dex` over PTY-safe chunked ASCII Base64 with explicit sentinel + spawn ACK
 *   before closing `AdbStream` (which lacks half-close).
 * - Immediately grants `WRITE_SECURE_SETTINGS` via `CODE_GRANT_PERMISSIONS` and applies optional `StealthDevOptions`.
 */
object BuiltinAdbStarter {

    const val SERVICE_ADB_TLS_PAIRING = "_adb-tls-pairing._tcp"
    const val SERVICE_ADB_TLS_CONNECT = "_adb-tls-connect._tcp"
    internal const val LOOPBACK_HOST = "127.0.0.1"
    private const val ADB_STREAM_CHUNK_BYTES = 2048

    private val mutex = Mutex()

    data class AdbEndpoint(
        val host: String,
        val port: Int,
    )

    fun openWirelessDebuggingSettings(context: Context): Boolean {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(devIntent) }.isSuccess) {
            return true
        }
        val fallback = Intent(Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }

    /**
     * Pairs with Android Wireless Debugging using the user-supplied 6-digit PIN,
     * connects to `_adb-tls-connect._tcp`, switches `tcpip:<adbTcpPort>` strictly before spawning `helper.dex`,
     * self-grants `WRITE_SECURE_SETTINGS`, and optionally hides Developer Options.
     */
    suspend fun pairAndBootstrap(
        context: Context,
        pinCode: String,
        knownPairingEndpoint: AdbEndpoint? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleanPin = pinCode.trim()
            if (!cleanPin.matches(Regex("^\\d{6}$"))) {
                return@withLock Result.failure(IllegalArgumentException("PIN must be 6 digits"))
            }
            if (ShizukuBridge.isRunning()) {
                return@withLock Result.failure(IllegalStateException("External Shizuku is active; built-in ADB skipped"))
            }

            val settings = VyspotStateStore.getSettings(context)
            // Prefer a fresh NSD lookup in case the user closed and reopened the pairing dialog (new port).
            val pairingEndpoint = discoverNsdService(context, SERVICE_ADB_TLS_PAIRING, timeoutMs = 1_800L)
                ?: knownPairingEndpoint
                ?: discoverNsdService(context, SERVICE_ADB_TLS_PAIRING, timeoutMs = 5_000L)
                ?: return@withLock Result.failure(IllegalStateException("Wireless Debugging pairing port not found"))

            val manager = AdbKeyStore.getConnectionManager(context)
            runCatching { if (manager.isConnected) manager.disconnect() }

            val pairedOk = try {
                pairWithLoopbackFallback(manager, pairingEndpoint, cleanPin)
            } catch (err: Throwable) {
                return@withLock Result.failure(err)
            }

            if (!pairedOk) {
                return@withLock Result.failure(IllegalStateException("SPAKE2+ pairing rejected by adbd"))
            }

            VyspotStateStore.setAdbPaired(context, true)
            VyspotStateStore.log("Wireless ADB paired on ${pairingEndpoint.host}:${pairingEndpoint.port}")

            val spawned = connectAndSpawnLocked(
                context = context,
                manager = manager,
                settings = settings,
                allowColdStart = false,
            )
            if (!spawned) {
                return@withLock Result.failure(IllegalStateException("Paired, but failed to spawn vyspot_helper"))
            }

            Result.success(Unit)
        }
    }

    private fun pairWithLoopbackFallback(
        manager: AbsAdbConnectionManager,
        endpoint: AdbEndpoint,
        pinCode: String,
    ): Boolean {
        return try {
            manager.pair(endpoint.host, endpoint.port, pinCode)
        } catch (err: Throwable) {
            val isSocketConnectFailure = err is SocketException || err is SocketTimeoutException ||
                err.cause is SocketException || err.cause is SocketTimeoutException
            if (isSocketConnectFailure && endpoint.host != LOOPBACK_HOST) {
                manager.pair(LOOPBACK_HOST, endpoint.port, pinCode)
            } else {
                throw err
            }
        }
    }

    /**
     * Connects to local `adbd` (`127.0.0.1:<adbTcpPort>` -> NSD TLS connect -> optional `ForcedWirelessAdb` cold start)
     * and spawns `helper.dex`.
     */
    suspend fun ensureHelperViaBuiltinAdb(
        context: Context,
        settings: VyspotSettingsData,
        allowColdStart: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (ShizukuBridge.isRunning()) {
            // Hard invariant: never touch adb tcpip or adb_wifi_enabled when external Shizuku is alive
            return@withContext false
        }
        mutex.withLock {
            if (HelperClient.isAlive()) return@withLock true
            val manager = AdbKeyStore.getConnectionManager(context)
            connectAndSpawnLocked(
                context = context,
                manager = manager,
                settings = settings,
                allowColdStart = allowColdStart,
            )
        }
    }

    private suspend fun connectAndSpawnLocked(
        context: Context,
        manager: AbsAdbConnectionManager,
        settings: VyspotSettingsData,
        allowColdStart: Boolean,
    ): Boolean {
        if (ShizukuBridge.isRunning()) return false

        val tcpPort = settings.adbTcpPort.coerceIn(1024, 65535)

        // 1. Fast path: already switched local TCP port 127.0.0.1:<adbTcpPort>
        if (tryConnectEndpoint(manager, LOOPBACK_HOST, tcpPort)) {
            VyspotStateStore.log("Connected to local adbd $LOOPBACK_HOST:$tcpPort", notify = false)
            if (spawnOnActiveConnection(context, manager, settings)) {
                return true
            }
        }

        // 2. NSD Wireless TLS connect (_adb-tls-connect._tcp)
        val tlsEndpoint = discoverNsdService(context, SERVICE_ADB_TLS_CONNECT, timeoutMs = 5_000L)
        if (tlsEndpoint != null && tryConnectEndpoint(manager, tlsEndpoint.host, tlsEndpoint.port)) {
            VyspotStateStore.log("Connected to Wireless TLS adbd ${tlsEndpoint.host}:${tlsEndpoint.port}", notify = false)
            return switchTcpipBeforeSpawn(context, manager, settings, tlsEndpoint)
        }

        // 3. Cold start without Wi-Fi (API 30..36 + WRITE_SECURE_SETTINGS + no Wi-Fi)
        if (allowColdStart) {
            val coldResult = ForcedWirelessAdb.runColdStartWithBootstrap(context) { discovered ->
                val ep = AdbEndpoint(discovered.host, discovered.port)
                if (tryConnectEndpoint(manager, ep.host, ep.port)) {
                    switchTcpipBeforeSpawn(context, manager, settings, ep)
                } else {
                    false
                }
            }
            if (coldResult == true) {
                return true
            }
        }

        return false
    }

    /**
     * Switches `adbd` to `tcpip:<adbTcpPort>` STRICTLY BEFORE spawning `setsid app_process ... VyspotShellMain`,
     * reconnects to `127.0.0.1:<adbTcpPort>` (or falls back to TLS endpoint if OEM blocks tcpip),
     * and then spawns `helper.dex`.
     */
    private suspend fun switchTcpipBeforeSpawn(
        context: Context,
        manager: AbsAdbConnectionManager,
        settings: VyspotSettingsData,
        originalTlsEndpoint: AdbEndpoint,
    ): Boolean {
        if (ShizukuBridge.isRunning()) return false

        val tcpPort = settings.adbTcpPort.coerceIn(1024, 65535)
        if (originalTlsEndpoint.port != tcpPort) {
            val switched = runCatching {
                manager.openStream("tcpip:$tcpPort").use { /* wait for adbd ack/close */ }
                true
            }.getOrDefault(false)

            if (switched) {
                runCatching { manager.disconnect() }
                var reconnected = false
                for (attempt in 0 until 6) {
                    delay(250L)
                    if (tryConnectEndpoint(manager, LOOPBACK_HOST, tcpPort)) {
                        reconnected = true
                        break
                    }
                }
                if (!reconnected) {
                    val fallbackTls = discoverNsdService(context, SERVICE_ADB_TLS_CONNECT, timeoutMs = 3_000L)
                        ?: originalTlsEndpoint
                    if (!tryConnectEndpoint(manager, fallbackTls.host, fallbackTls.port)) {
                        return false
                    }
                }
            }
        }

        return spawnOnActiveConnection(context, manager, settings)
    }

    private fun spawnOnActiveConnection(
        context: Context,
        manager: AbsAdbConnectionManager,
        settings: VyspotSettingsData,
    ): Boolean {
        val dexBytes = runCatching { HelperClient.loadHelperDexBytes(context) }.getOrNull()
            ?: return false
        val payloadBytes = HelperClient.encodeAdbBase64Payload(dexBytes)
        val (token, latch) = HelperClient.prepareNewHandshake(context)
        val shellCmd = HelperClient.buildAdbBase64StageAndSpawnShellCommand(
            appUid = Process.myUid(),
            sessionToken = token,
            packageName = context.packageName,
        )

        val sent = runCatching {
            manager.openStream("shell:$shellCmd").use { stream ->
                val spawnAck = CountDownLatch(1)
                val readerThread = thread(start = true, isDaemon = true, name = "vyspot-adb-drain") {
                    val buf = ByteArray(512)
                    val tail = StringBuilder(512)
                    runCatching {
                        val input = stream.openInputStream()
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                tail.append(String(buf, 0, n, Charsets.UTF_8))
                                if (tail.indexOf(HelperClient.ADB_SPAWN_ACK_MARKER) >= 0) {
                                    spawnAck.countDown()
                                }
                                if (tail.length > 256) {
                                    tail.delete(0, tail.length - 128)
                                }
                            }
                        }
                    }
                    // If peer closed cleanly after finishing the command, release wait immediately.
                    spawnAck.countDown()
                }

                val out = stream.openOutputStream()
                var offset = 0
                var writeErr: Throwable? = null
                while (offset < payloadBytes.size) {
                    val len = minOf(ADB_STREAM_CHUNK_BYTES, payloadBytes.size - offset)
                    try {
                        out.write(payloadBytes, offset, len)
                        offset += len
                        out.flush()
                    } catch (err: Throwable) {
                        writeErr = err
                        break
                    }
                }

                val acked = spawnAck.await(5, TimeUnit.SECONDS)
                runCatching { readerThread.join(200) }
                if (writeErr != null && offset < payloadBytes.size && !acked) {
                    throw writeErr
                }
                acked
            }
        }.getOrDefault(false)

        runCatching { manager.disconnect() }

        if (!sent) return false
        val alive = HelperClient.awaitHandshake(latch, timeoutMs = 8_000L)
        if (!alive) return false

        VyspotStateStore.setAdbPaired(context, true)

        // Immediately self-grant WRITE_SECURE_SETTINGS for future cold starts & stealth option
        val grantRes = HelperClient.grantWriteSecureSettings()
        if (grantRes.ok) {
            VyspotStateStore.log("Granted WRITE_SECURE_SETTINGS via UID 2000 helper", notify = false)
        }

        if (settings.stealthDevOptions) {
            if (StealthDevOptions.applyStealthHide(context)) {
                VyspotStateStore.log("Stealth mode applied (Developer Options hidden)", notify = false)
            }
        }

        return true
    }

    private fun tryConnectEndpoint(
        manager: AbsAdbConnectionManager,
        host: String,
        port: Int,
    ): Boolean {
        if (connectOnce(manager, host, port)) {
            return true
        }
        if (host != LOOPBACK_HOST) {
            return connectOnce(manager, LOOPBACK_HOST, port)
        }
        return false
    }

    private fun connectOnce(
        manager: AbsAdbConnectionManager,
        host: String,
        port: Int,
    ): Boolean {
        runCatching {
            if (manager.isConnected) {
                manager.disconnect()
            }
        }
        return runCatching {
            manager.connect(host, port) && manager.isConnected
        }.getOrDefault(false)
    }

    internal fun isLocalInterfaceAddress(address: InetAddress?): Boolean {
        if (address == null || address.isLoopbackAddress) return true
        val targetBytes = address.address ?: return false
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching true
            for (nif in Collections.list(interfaces)) {
                for (candidate in Collections.list(nif.inetAddresses)) {
                    if (candidate.address?.contentEquals(targetBytes) == true) {
                        return@runCatching true
                    }
                }
            }
            false
        }.getOrDefault(true)
    }

    internal fun normalizeHostAddress(address: InetAddress?): String {
        if (address == null || address.isLoopbackAddress || address.isLinkLocalAddress) {
            return LOOPBACK_HOST
        }
        val raw = address.hostAddress?.substringBefore('%')?.trim().orEmpty()
        return raw.ifEmpty { LOOPBACK_HOST }
    }

    @Suppress("DEPRECATION")
    suspend fun discoverNsdService(
        context: Context,
        serviceType: String,
        timeoutMs: Long,
    ): AdbEndpoint? {
        val nsdManager = context.getSystemService(NsdManager::class.java) ?: return null
        val deferred = CompletableDeferred<AdbEndpoint>()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) = Unit
            override fun onServiceLost(service: NsdServiceInfo?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                runCatching { nsdManager.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null || deferred.isCompleted) return
                runCatching {
                    nsdManager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                            override fun onServiceResolved(resolved: NsdServiceInfo?) {
                                val port = resolved?.port ?: return
                                if (port <= 0) return
                                val hostAddr = resolved.host
                                if (!isLocalInterfaceAddress(hostAddr)) return
                                deferred.complete(
                                    AdbEndpoint(
                                        host = normalizeHostAddress(hostAddr),
                                        port = port,
                                    ),
                                )
                            }
                        },
                    )
                }
            }
        }

        val started = runCatching {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            true
        }.getOrDefault(false)
        if (!started) return null

        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
    }
}
