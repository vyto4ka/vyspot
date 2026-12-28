package com.vyto4ka.vyspot.service

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

data class SessionSnapshot(
    val phase: String = PHASE_IDLE,
    val ifaceName: String = "",
    val activeChannels: List<String> = emptyList(),
    val mtu: Int = 1400,
    val ipv6Active: Boolean = false,
    val dnsTarget: String = "172.19.0.2:53",
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxBps: Long = 0L,
    val txBps: Long = 0L,
    val activeTcp: Int = 0,
    val activeUdp: Int = 0,
    val uptimeSec: Long = 0L,
    val fallbackEndpoint: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
) {
    val isActive: Boolean
        get() = phase == PHASE_RUNNING || phase == PHASE_RECONNECTING

    fun toJson(): JSONObject = JSONObject().apply {
        put("phase", phase)
        put("ifaceName", ifaceName)
        put("activeChannels", JSONArray(activeChannels))
        put("mtu", mtu)
        put("ipv6Active", ipv6Active)
        put("dnsTarget", dnsTarget)
        put("rxBytes", rxBytes)
        put("txBytes", txBytes)
        put("rxBps", rxBps)
        put("txBps", txBps)
        put("activeTcp", activeTcp)
        put("activeUdp", activeUdp)
        put("uptimeSec", uptimeSec)
        put("fallbackEndpoint", fallbackEndpoint)
        put("errorCode", errorCode)
        put("errorMessage", errorMessage)
    }

    companion object {
        const val PHASE_IDLE = "idle"
        const val PHASE_STARTING = "starting"
        const val PHASE_RUNNING = "running"
        const val PHASE_RECONNECTING = "reconnecting"
        const val PHASE_STOPPING = "stopping"
        const val PHASE_ERROR = "error"
    }
}

data class UpstreamSnapshot(
    val keqdroidInstalled: Boolean = false,
    val keqdroidVersion: String = "",
    val vpnActive: Boolean = false,
    val vpnOwnerPackage: String = "",
    val isKeqdroidTun: Boolean = false,
    val vpnMtu: Int = 1400,
    val vpnHasIpv6: Boolean = false,
    val vpnDns: String = "172.19.0.2",
    val splitExcludedWarning: Boolean = false,
    val socks5Reachable: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("keqdroidInstalled", keqdroidInstalled)
        put("keqdroidVersion", keqdroidVersion)
        put("vpnActive", vpnActive)
        put("vpnOwnerPackage", vpnOwnerPackage)
        put("isKeqdroidTun", isKeqdroidTun)
        put("vpnMtu", vpnMtu)
        put("vpnHasIpv6", vpnHasIpv6)
        put("vpnDns", vpnDns)
        put("splitExcludedWarning", splitExcludedWarning)
        put("socks5Reachable", socks5Reachable)
    }
}

data class PrivilegeSnapshot(
    val activeSource: String = SOURCE_NONE,
    val helperAlive: Boolean = false,
    val helperUid: Int = -1,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val adbPaired: Boolean = false,
    val pairingInProgress: Boolean = false,
    val writeSecureGranted: Boolean = false,
    val rootAvailable: Boolean = false,
    val rootGranted: Boolean = false,
    val rootDetail: String = "",
    val probeSupported: Boolean = false,
    val probeDetail: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("activeSource", activeSource)
        put("helperAlive", helperAlive)
        put("helperUid", helperUid)
        put("shizukuRunning", shizukuRunning)
        put("shizukuGranted", shizukuGranted)
        put("adbPaired", adbPaired)
        put("pairingInProgress", pairingInProgress)
        put("writeSecureGranted", writeSecureGranted)
        put("rootAvailable", rootAvailable)
        put("rootGranted", rootGranted)
        put("rootDetail", rootDetail)
        put("probeSupported", probeSupported)
        put("probeDetail", probeDetail)
    }

    companion object {
        const val SOURCE_NONE = "none"
        const val SOURCE_HELPER = "helper"
        const val SOURCE_SHIZUKU = "shizuku"
        const val SOURCE_ADB = "adb"
        const val SOURCE_ROOT = "root"
    }
}

data class DoctorSnapshot(
    val vyspotBatteryUnrestricted: Boolean = false,
    val keqdroidBatteryUnrestricted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val phantomKillerDisabled: Boolean = true,
    val oemAutostartAvailable: Boolean = false,
    val oemManufacturer: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("vyspotBatteryUnrestricted", vyspotBatteryUnrestricted)
        put("keqdroidBatteryUnrestricted", keqdroidBatteryUnrestricted)
        put("notificationsGranted", notificationsGranted)
        put("phantomKillerDisabled", phantomKillerDisabled)
        put("oemAutostartAvailable", oemAutostartAvailable)
        put("oemManufacturer", oemManufacturer)
    }
}

data class ClientSnapshot(
    val ip: String,
    val mac: String,
    val iface: String,
    val state: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ip", ip)
        put("mac", mac)
        put("iface", iface)
        put("state", state)
    }

    companion object {
        fun parseArrayJson(rawJson: String?): List<ClientSnapshot> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val ip = obj.optString("ip", "").trim()
                        if (ip.isEmpty()) continue
                        add(
                            ClientSnapshot(
                                ip = ip,
                                mac = obj.optString("mac", "").trim(),
                                iface = obj.optString("iface", "").trim(),
                                state = obj.optString("state", "").trim(),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class VyspotSettingsData(
    val channels: List<String> = listOf("wifi"),
    val upstreamMode: String = "vpn",
    val socks5Host: String = "127.0.0.1",
    val socks5Port: Int = 1080,
    val socks5User: String = "",
    val socks5Pass: String = "",
    val killSwitch: Boolean = true,
    val graceWindowMs: Int = 3000,
    val mtuMode: String = "auto",
    val customMtu: Int = 1400,
    val allowIpv6: Boolean = true,
    val customDns: String = "",
    val blockDot853: Boolean = true,
    val udpNatMode: String = "eim",
    val privilegeMode: String = "auto",
    val adbTcpPort: Int = 5555,
    val coldStartNoWifi: Boolean = true,
    val stealthDevOptions: Boolean = false,
    val fallbackPort: Int = 10800,
    val themePreset: String = "dynamic",
    val amoledBlack: Boolean = false,
    val fontFamily: String = "Rubik",
    val localeCode: String = "system",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("channels", JSONArray(channels))
        put("upstreamMode", upstreamMode)
        put("socks5Host", socks5Host)
        put("socks5Port", socks5Port)
        put("socks5User", socks5User)
        put("socks5Pass", socks5Pass)
        put("killSwitch", killSwitch)
        put("graceWindowMs", graceWindowMs)
        put("mtuMode", mtuMode)
        put("customMtu", customMtu)
        put("allowIpv6", allowIpv6)
        put("customDns", customDns)
        put("blockDot853", blockDot853)
        put("udpNatMode", udpNatMode)
        put("privilegeMode", privilegeMode)
        put("adbTcpPort", adbTcpPort)
        put("coldStartNoWifi", coldStartNoWifi)
        put("stealthDevOptions", stealthDevOptions)
        put("fallbackPort", fallbackPort)
        put("themePreset", themePreset)
        put("amoledBlack", amoledBlack)
        put("fontFamily", fontFamily)
        put("localeCode", localeCode)
    }

    companion object {
        private val VALID_CHANNELS = setOf("wifi", "usb", "ethernet")
        private val VALID_UPSTREAM_MODES = setOf("vpn", "socks5", "fallback_only")
        private val VALID_UDP_NAT_MODES = setOf("eim", "per_dst")
        private val VALID_PRIVILEGE_MODES = setOf("auto", "shizuku", "adb", "root")

        fun fromMap(map: Map<*, *>?): VyspotSettingsData {
            if (map == null) return VyspotSettingsData()
            return fromJson(JSONObject(map))
        }

        fun fromJson(json: JSONObject?): VyspotSettingsData {
            if (json == null) return VyspotSettingsData()
            val defaults = VyspotSettingsData()

            val parsedChannels = json.optJSONArray("channels")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim().lowercase()
                        if (item in VALID_CHANNELS && item !in this) {
                            add(item)
                        }
                    }
                }
            }?.takeIf { it.isNotEmpty() } ?: defaults.channels

            val upstreamMode = json.optString("upstreamMode", defaults.upstreamMode)
                .takeIf { it in VALID_UPSTREAM_MODES } ?: defaults.upstreamMode

            val udpNatMode = json.optString("udpNatMode", defaults.udpNatMode)
                .takeIf { it in VALID_UDP_NAT_MODES } ?: defaults.udpNatMode

            val privilegeMode = json.optString("privilegeMode", defaults.privilegeMode)
                .takeIf { it in VALID_PRIVILEGE_MODES } ?: defaults.privilegeMode

            return VyspotSettingsData(
                channels = parsedChannels,
                upstreamMode = upstreamMode,
                socks5Host = json.optString("socks5Host", defaults.socks5Host).trim().ifEmpty { defaults.socks5Host },
                socks5Port = json.optInt("socks5Port", defaults.socks5Port).coerceIn(1, 65535),
                socks5User = json.optString("socks5User", defaults.socks5User),
                socks5Pass = json.optString("socks5Pass", defaults.socks5Pass),
                killSwitch = json.optBoolean("killSwitch", defaults.killSwitch),
                graceWindowMs = json.optInt("graceWindowMs", defaults.graceWindowMs).coerceIn(0, 30_000),
                mtuMode = json.optString("mtuMode", defaults.mtuMode).ifBlank { defaults.mtuMode },
                customMtu = json.optInt("customMtu", defaults.customMtu).coerceIn(1280, 1500),
                allowIpv6 = json.optBoolean("allowIpv6", defaults.allowIpv6),
                customDns = json.optString("customDns", defaults.customDns).trim(),
                blockDot853 = json.optBoolean("blockDot853", defaults.blockDot853),
                udpNatMode = udpNatMode,
                privilegeMode = privilegeMode,
                adbTcpPort = json.optInt("adbTcpPort", defaults.adbTcpPort).coerceIn(1024, 65535),
                coldStartNoWifi = json.optBoolean("coldStartNoWifi", defaults.coldStartNoWifi),
                stealthDevOptions = json.optBoolean("stealthDevOptions", defaults.stealthDevOptions),
                fallbackPort = json.optInt("fallbackPort", defaults.fallbackPort).coerceIn(1024, 65535),
                themePreset = json.optString("themePreset", defaults.themePreset).ifBlank { defaults.themePreset },
                amoledBlack = json.optBoolean("amoledBlack", defaults.amoledBlack),
                fontFamily = json.optString("fontFamily", defaults.fontFamily).ifBlank { defaults.fontFamily },
                localeCode = json.optString("localeCode", defaults.localeCode).ifBlank { defaults.localeCode },
            )
        }
    }
}

data class AppSnapshotData(
    val session: SessionSnapshot = SessionSnapshot(),
    val upstream: UpstreamSnapshot = UpstreamSnapshot(),
    val privilege: PrivilegeSnapshot = PrivilegeSnapshot(),
    val doctor: DoctorSnapshot = DoctorSnapshot(),
    val clients: List<ClientSnapshot> = emptyList(),
    val settings: VyspotSettingsData = VyspotSettingsData(),
    val logs: List<String> = emptyList(),
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("session", session.toJson())
        put("upstream", upstream.toJson())
        put("privilege", privilege.toJson())
        put("doctor", doctor.toJson())
        put("clients", JSONArray().apply { clients.forEach { put(it.toJson()) } })
        put("settings", settings.toJson())
        put("logs", JSONArray(logs))
    }

    fun toJsonString(): String = toJsonObject().toString()
}

/**
 * Thread-safe singleton store for VyspotSettings (SharedPreferences),
 * 200-line timestamped ring buffer logs, and reactive AppSnapshot broadcasting.
 */
object VyspotStateStore {

    const val PREFS_NAME = "vyspot_store"
    const val KEY_SETTINGS_JSON = "settings_json"
    const val KEY_ADB_PAIRED = "adb_paired"
    const val KEY_BOOT_WARMUP_ENABLED = "boot_warmup_enabled"
    const val KEY_LIVE_PHASE = "live_phase"
    const val MAX_LOG_LINES = 500

    const val ACTION_STATE_CHANGED = "com.vyto4ka.vyspot.action.STATE_CHANGED"

    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    private val lock = Any()
    private var initialized = false
    private var appPrefs: SharedPreferences? = null

    private var sessionState = SessionSnapshot()
    private var upstreamState = UpstreamSnapshot()
    private var privilegeState = PrivilegeSnapshot()
    private var doctorState = DoctorSnapshot()
    private var clientsState: List<ClientSnapshot> = emptyList()
    private var settingsState = VyspotSettingsData()
    private val logRing = ArrayDeque<String>(MAX_LOG_LINES)

    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun ensureInitialized(context: Context) {
        synchronized(lock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            appPrefs = prefs
            val rawSettings = prefs.getString(KEY_SETTINGS_JSON, null)
            if (!rawSettings.isNullOrBlank()) {
                runCatching { JSONObject(rawSettings) }.getOrNull()?.let {
                    settingsState = VyspotSettingsData.fromJson(it)
                }
            }
            val adbPaired = prefs.getBoolean(KEY_ADB_PAIRED, false)
            privilegeState = privilegeState.copy(adbPaired = adbPaired)
            if (logRing.isEmpty()) {
                val envInfo = runCatching {
                    val abis = android.os.Build.SUPPORTED_ABIS?.joinToString(",") ?: "?"
                    "device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, " +
                        "android=${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), " +
                        "abis=$abis, dataplaneLoaded=${DataplaneJni.isLoaded}" +
                        if (DataplaneJni.loadError.isNotEmpty()) " (${DataplaneJni.loadError})" else ""
                }.getOrDefault("env=unknown")
                appendLogLocked("vyspot initialized: $envInfo")
            }
            initialized = true
        }
    }

    fun addSnapshotListener(listener: (String) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeSnapshotListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    fun getSettings(context: Context? = null): VyspotSettingsData {
        if (context != null) ensureInitialized(context)
        return synchronized(lock) { settingsState }
    }

    fun saveSettings(context: Context?, newSettings: VyspotSettingsData, notify: Boolean = true) {
        if (context != null) ensureInitialized(context)
        val snapshotJson: String
        synchronized(lock) {
            settingsState = newSettings
            appPrefs?.edit()?.putString(KEY_SETTINGS_JSON, newSettings.toJson().toString())?.apply()
            snapshotJson = buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun setAdbPaired(context: Context?, paired: Boolean) {
        if (context != null) ensureInitialized(context)
        val snapshotJson: String
        synchronized(lock) {
            appPrefs?.edit()?.putBoolean(KEY_ADB_PAIRED, paired)?.apply()
            privilegeState = privilegeState.copy(adbPaired = paired)
            snapshotJson = buildSnapshotLocked().toJsonString()
        }
        dispatchSnapshot(snapshotJson)
    }

    fun isAdbPaired(context: Context? = null): Boolean {
        if (context != null) ensureInitialized(context)
        return synchronized(lock) { privilegeState.adbPaired }
    }

    fun getSession(): SessionSnapshot = synchronized(lock) { sessionState }

    fun getPrivilege(): PrivilegeSnapshot = synchronized(lock) { privilegeState }

    fun getUpstream(): UpstreamSnapshot = synchronized(lock) { upstreamState }

    fun updateSession(
        context: Context? = null,
        notify: Boolean = true,
        transform: (SessionSnapshot) -> SessionSnapshot,
    ) {
        if (context != null) ensureInitialized(context)
        val snapshotJson: String
        val oldPhase: String
        val newPhase: String
        synchronized(lock) {
            oldPhase = sessionState.phase
            sessionState = transform(sessionState)
            newPhase = sessionState.phase
            if (oldPhase != newPhase) {
                appPrefs?.edit()?.putString(KEY_LIVE_PHASE, newPhase)?.apply()
            }
            snapshotJson = buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun updateUpstream(notify: Boolean = true, transform: (UpstreamSnapshot) -> UpstreamSnapshot) {
        val snapshotJson = synchronized(lock) {
            upstreamState = transform(upstreamState)
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun updatePrivilege(notify: Boolean = true, transform: (PrivilegeSnapshot) -> PrivilegeSnapshot) {
        val snapshotJson = synchronized(lock) {
            privilegeState = transform(privilegeState)
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun updateDoctor(notify: Boolean = true, snapshot: DoctorSnapshot) {
        val snapshotJson = synchronized(lock) {
            doctorState = snapshot
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun updateClients(notify: Boolean = true, clients: List<ClientSnapshot>) {
        val snapshotJson = synchronized(lock) {
            clientsState = clients
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun updateComposite(
        notify: Boolean = true,
        session: SessionSnapshot? = null,
        upstream: UpstreamSnapshot? = null,
        privilege: PrivilegeSnapshot? = null,
        doctor: DoctorSnapshot? = null,
        clients: List<ClientSnapshot>? = null,
    ): String {
        val snapshotJson = synchronized(lock) {
            if (session != null) {
                if (sessionState.phase != session.phase) {
                    appPrefs?.edit()?.putString(KEY_LIVE_PHASE, session.phase)?.apply()
                }
                sessionState = session
            }
            if (upstream != null) upstreamState = upstream
            if (privilege != null) privilegeState = privilege
            if (doctor != null) doctorState = doctor
            if (clients != null) clientsState = clients
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
        return snapshotJson
    }

    fun log(message: String, notify: Boolean = true) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val snapshotJson = synchronized(lock) {
            appendLogLocked(clean)
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun clearLogs(notify: Boolean = true) {
        val snapshotJson = synchronized(lock) {
            logRing.clear()
            appendLogLocked("logs cleared")
            buildSnapshotLocked().toJsonString()
        }
        if (notify) dispatchSnapshot(snapshotJson)
    }

    fun formatLogEntry(message: String, time: LocalTime = LocalTime.now()): String {
        val ts = TIME_FMT.format(time)
        return "[$ts] $message"
    }

    fun snapshotData(context: Context? = null): AppSnapshotData {
        if (context != null) ensureInitialized(context)
        return synchronized(lock) { buildSnapshotLocked() }
    }

    fun snapshotJson(context: Context? = null): String = snapshotData(context).toJsonString()

    fun persistedPhase(context: Context): String {
        ensureInitialized(context)
        val inMemory = synchronized(lock) { sessionState.phase }
        if (inMemory != SessionSnapshot.PHASE_IDLE) return inMemory
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LIVE_PHASE, SessionSnapshot.PHASE_IDLE)
            ?: SessionSnapshot.PHASE_IDLE
    }

    private fun appendLogLocked(message: String) {
        if (logRing.size >= MAX_LOG_LINES) {
            logRing.removeFirst()
        }
        val formatted = formatLogEntry(message)
        logRing.addLast(formatted)
        runCatching { android.util.Log.i("vyspot", message) }
    }

    private fun buildSnapshotLocked(): AppSnapshotData = AppSnapshotData(
        session = sessionState,
        upstream = upstreamState,
        privilege = privilegeState,
        doctor = doctorState,
        clients = clientsState.toList(),
        settings = settingsState,
        logs = logRing.toList(),
    )

    private fun dispatchSnapshot(json: String) {
        for (listener in listeners) {
            runCatching { listener(json) }
        }
    }
}
