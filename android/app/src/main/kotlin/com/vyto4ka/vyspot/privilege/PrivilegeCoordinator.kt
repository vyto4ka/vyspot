package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.os.Build
import android.os.Process
import com.vyto4ka.vyspot.service.PrivilegeSnapshot
import com.vyto4ka.vyspot.service.VyspotSettingsData
import com.vyto4ka.vyspot.service.VyspotStateStore
import java.io.File

/**
 * Coordinates privileged `UID 2000` / `UID 0` execution across the strict 4-tier cascade:
 * 1. Already connected live `HelperClient` (`ping()`)
 * 2. External `Shizuku-API` (`Shizuku.pingBinder() == true` — NEVER touches `adb tcpip` or `adb_wifi_enabled`!)
 * 3. Root (`RootShell` — Magisk / KernelSU / SukiSU / APatch / SuperSU / LineageOS `su`)
 * 4. Built-in `BuiltinAdbStarter` (`127.0.0.1:<adbTcpPort>` -> NSD TLS connect -> `ForcedWirelessAdb` on API 30..36)
 */
object PrivilegeCoordinator {

    private const val KEY_ROOT_GRANTED_ONCE = "root_granted_once"

    @Volatile
    private var rootGrantedInitialized = false

    @Volatile
    private var rootGrantedCached = false

    @Volatile
    private var lastRootDetail: String = ""

    sealed class PrivilegePlan {
        data object UseExistingHelper : PrivilegePlan()
        data object SpawnViaShizuku : PrivilegePlan()
        data object RequestShizukuPermission : PrivilegePlan()
        data object SpawnViaRoot : PrivilegePlan()
        data class SpawnViaBuiltinAdb(
            val allowTcpipSwitch: Boolean,
            val allowColdStartNoWifi: Boolean,
        ) : PrivilegePlan()
        data class Unavailable(val reason: String) : PrivilegePlan()
    }

    /**
     * Pure, deterministic privilege source selection covered by JVM unit tests.
     *
     * Key invariants:
     * - When `privilegeMode == "root"`, [SpawnViaRoot] is ALWAYS selected regardless of [rootAvailable],
     *   because KernelSU / SukiSU / APatch hide `su` from `stat`/`File.exists()` until `execve("su", ...)`.
     * - When [shizukuRunning] is `true`, [SpawnViaBuiltinAdb] (`adb tcpip` / `adb_wifi_enabled`)
     *   is NEVER selected under any `privilegeMode`, protecting the user's live Shizuku daemon.
     * - Cold start without Wi-Fi (`allowColdStartNoWifi`) is ONLY enabled for `sdkInt in 30..36`
     *   (disabled on `sdkInt < 30` and `sdkInt >= 37`) when `!wifiConnected && writeSecureGranted && coldStartSetting`.
     */
    internal fun selectPrivilegePlan(
        privilegeMode: String,
        helperAlive: Boolean,
        shizukuRunning: Boolean,
        shizukuGranted: Boolean,
        rootAvailable: Boolean,
        writeSecureGranted: Boolean,
        wifiConnected: Boolean,
        coldStartSetting: Boolean,
        sdkInt: Int,
    ): PrivilegePlan {
        if (helperAlive) {
            return PrivilegePlan.UseExistingHelper
        }

        val mode = privilegeMode.trim().lowercase()

        if (mode == "root") {
            return PrivilegePlan.SpawnViaRoot
        }

        // Strict Shizuku protection invariant: if Shizuku binder is alive, NEVER select BuiltinAdb / adb tcpip!
        if (shizukuRunning) {
            return when {
                shizukuGranted -> PrivilegePlan.SpawnViaShizuku
                mode == "auto" && rootAvailable -> PrivilegePlan.SpawnViaRoot
                else -> PrivilegePlan.RequestShizukuPermission
            }
        }

        if (mode == "shizuku") {
            return PrivilegePlan.Unavailable("Shizuku service is not running")
        }

        if (mode == "auto" && rootAvailable) {
            return PrivilegePlan.SpawnViaRoot
        }

        // Built-in Wireless ADB path (only reachable when shizukuRunning == false)
        val coldStartAllowed = coldStartSetting &&
            writeSecureGranted &&
            !wifiConnected &&
            ForcedWirelessAdb.isColdStartSupportedForSdk(sdkInt)

        return PrivilegePlan.SpawnViaBuiltinAdb(
            allowTcpipSwitch = true,
            allowColdStartNoWifi = coldStartAllowed,
        )
    }

    /**
     * Returns whether root was previously granted at least once (persisted in SharedPreferences)
     * so `BootReceiver` never triggers unsolicited background `su` prompts.
     */
    fun wasRootGrantedBefore(context: Context): Boolean {
        if (rootGrantedInitialized) return rootGrantedCached
        val stored = runCatching {
            context.applicationContext
                .getSharedPreferences(VyspotStateStore.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ROOT_GRANTED_ONCE, false)
        }.getOrDefault(false)
        rootGrantedCached = stored
        rootGrantedInitialized = true
        return stored
    }

    private fun setRootGrantedPersisted(context: Context, granted: Boolean) {
        rootGrantedCached = granted
        rootGrantedInitialized = true
        runCatching {
            context.applicationContext
                .getSharedPreferences(VyspotStateStore.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ROOT_GRANTED_ONCE, granted)
                .apply()
        }
    }

    /**
     * Explicitly requests root permission, spawns `VyspotShellMain` under `UID 0`,
     * runs `HelperClient.runProbe()`, and refreshes `PrivilegeSnapshot` for UI.
     */
    fun requestRootPermission(context: Context): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        HelperClient.ensureFallbackReceiverRegistered(appCtx)

        val existingPing = HelperClient.ping()
        if (existingPing != null && existingPing.uid == 0) {
            setRootGrantedPersisted(appCtx, true)
            lastRootDetail = ""
            refreshState(appCtx, lastSourceHint = PrivilegeSnapshot.SOURCE_ROOT)
            return true to "ok"
        }

        VyspotStateStore.log("Requesting root permission via su", notify = false)
        val (ok, detail) = spawnHelperViaRoot(appCtx)
        if (ok) {
            setRootGrantedPersisted(appCtx, true)
            lastRootDetail = ""
            VyspotStateStore.log("Root permission granted and helper.dex started (UID 0)", notify = false)
            refreshState(appCtx, lastSourceHint = PrivilegeSnapshot.SOURCE_ROOT)
            return true to "ok"
        }

        setRootGrantedPersisted(appCtx, false)
        lastRootDetail = detail
        VyspotStateStore.log("Root permission request failed: $detail", notify = false)
        refreshState(appCtx)
        return false to detail
    }

    /**
     * Ensures `VyspotShellHelper` (`UID 2000` / `UID 0`) is running and responsive over Binder IPC.
     */
    suspend fun ensureHelper(
        context: Context,
        settings: VyspotSettingsData = VyspotStateStore.getSettings(context),
    ): Boolean {
        val appCtx = context.applicationContext
        HelperClient.ensureFallbackReceiverRegistered(appCtx)

        val shizukuRunning = ShizukuBridge.isRunning()
        val shizukuGranted = shizukuRunning && ShizukuBridge.isPermissionGranted()
        val rootAvail = RootShell.hasSuBinaryHint() || wasRootGrantedBefore(appCtx)
        val writeSecure = StealthDevOptions.hasWriteSecureSettings(appCtx)
        val wifiConnected = ForcedWirelessAdb.isWifiCurrentlyConnected(appCtx)

        val plan = selectPrivilegePlan(
            privilegeMode = settings.privilegeMode,
            helperAlive = HelperClient.isAlive(),
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
            rootAvailable = rootAvail,
            writeSecureGranted = writeSecure,
            wifiConnected = wifiConnected,
            coldStartSetting = settings.coldStartNoWifi,
            sdkInt = Build.VERSION.SDK_INT,
        )

        var effectivePlan: PrivilegePlan = plan
        val ok = when (plan) {
            is PrivilegePlan.UseExistingHelper -> true

            is PrivilegePlan.SpawnViaShizuku -> {
                VyspotStateStore.log("Spawning helper.dex via external Shizuku-API", notify = false)
                ShizukuBridge.spawnHelper(appCtx)
            }

            is PrivilegePlan.RequestShizukuPermission -> {
                VyspotStateStore.log("Shizuku is running, requesting Shizuku permission", notify = false)
                ShizukuBridge.requestPermission()
                false
            }

            is PrivilegePlan.SpawnViaRoot -> {
                VyspotStateStore.log("Spawning helper.dex via root (su)", notify = false)
                val (rootOk, rootDetail) = spawnHelperViaRoot(appCtx)
                if (rootOk) {
                    setRootGrantedPersisted(appCtx, true)
                    lastRootDetail = ""
                    VyspotStateStore.updatePrivilege(notify = false) {
                        it.copy(rootGranted = true, rootDetail = "", rootAvailable = true)
                    }
                    true
                } else {
                    setRootGrantedPersisted(appCtx, false)
                    lastRootDetail = rootDetail
                    VyspotStateStore.log("Root spawn failed: $rootDetail", notify = false)
                    VyspotStateStore.updatePrivilege(notify = false) {
                        it.copy(rootGranted = false, rootDetail = rootDetail)
                    }
                    // Cascade fallback in auto mode: try BuiltinAdb ONLY when external Shizuku is NOT running.
                    if (settings.privilegeMode.trim().lowercase() == "auto" && !shizukuRunning) {
                        VyspotStateStore.log(
                            "Root unavailable in auto mode; falling back to built-in Wireless ADB",
                            notify = false,
                        )
                        val coldStartAllowed = settings.coldStartNoWifi &&
                            writeSecure &&
                            !wifiConnected &&
                            ForcedWirelessAdb.isColdStartSupportedForSdk(Build.VERSION.SDK_INT)
                        val fallbackPlan = PrivilegePlan.SpawnViaBuiltinAdb(
                            allowTcpipSwitch = true,
                            allowColdStartNoWifi = coldStartAllowed,
                        )
                        val adbOk = BuiltinAdbStarter.ensureHelperViaBuiltinAdb(
                            context = appCtx,
                            settings = settings,
                            allowColdStart = coldStartAllowed,
                        )
                        if (adbOk) {
                            effectivePlan = fallbackPlan
                        }
                        adbOk
                    } else {
                        false
                    }
                }
            }

            is PrivilegePlan.SpawnViaBuiltinAdb -> {
                VyspotStateStore.log("Connecting built-in Wireless ADB to start helper.dex", notify = false)
                BuiltinAdbStarter.ensureHelperViaBuiltinAdb(
                    context = appCtx,
                    settings = settings,
                    allowColdStart = plan.allowColdStartNoWifi,
                )
            }

            is PrivilegePlan.Unavailable -> {
                VyspotStateStore.log("Privilege source unavailable: ${plan.reason}", notify = false)
                false
            }
        }

        refreshState(appCtx, lastSourceHint = planToSourceTag(effectivePlan, ok))
        return ok
    }

    fun refreshState(context: Context, lastSourceHint: String? = null): PrivilegeSnapshot {
        val appCtx = context.applicationContext
        val ping = HelperClient.ping()
        val helperAlive = ping != null
        val probe = if (helperAlive) HelperClient.runProbe() else null

        if (ping?.uid == 0) {
            setRootGrantedPersisted(appCtx, true)
            lastRootDetail = ""
        } else {
            wasRootGrantedBefore(appCtx)
        }

        val shizukuRunning = ShizukuBridge.isRunning()
        val shizukuGranted = shizukuRunning && ShizukuBridge.isPermissionGranted()
        val rootGranted = (ping?.uid == 0) || rootGrantedCached
        val rootAvail = RootShell.hasSuBinaryHint() || (ping?.uid == 0) || rootGrantedCached
        val rootDetail = if (ping?.uid == 0) "" else lastRootDetail
        val writeSecure = StealthDevOptions.hasWriteSecureSettings(appCtx)
        val prev = VyspotStateStore.getPrivilege()

        val activeSource = when {
            lastSourceHint != null && helperAlive -> lastSourceHint
            ping != null && ping.uid == 0 -> PrivilegeSnapshot.SOURCE_ROOT
            helperAlive && prev.activeSource != PrivilegeSnapshot.SOURCE_NONE -> prev.activeSource
            helperAlive && shizukuGranted -> PrivilegeSnapshot.SOURCE_SHIZUKU
            helperAlive -> PrivilegeSnapshot.SOURCE_HELPER
            shizukuGranted -> PrivilegeSnapshot.SOURCE_SHIZUKU
            else -> PrivilegeSnapshot.SOURCE_NONE
        }

        val snap = PrivilegeSnapshot(
            activeSource = activeSource,
            helperAlive = helperAlive,
            helperUid = ping?.uid ?: -1,
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
            adbPaired = VyspotStateStore.isAdbPaired(appCtx),
            pairingInProgress = prev.pairingInProgress,
            writeSecureGranted = writeSecure,
            rootAvailable = rootAvail,
            rootGranted = rootGranted,
            rootDetail = rootDetail,
            probeSupported = probe?.supported ?: prev.probeSupported,
            probeDetail = probe?.detail ?: prev.probeDetail,
        )
        VyspotStateStore.updatePrivilege(notify = true) { snap }
        return snap
    }

    private fun planToSourceTag(plan: PrivilegePlan, succeeded: Boolean): String? {
        if (!succeeded) return null
        return when (plan) {
            is PrivilegePlan.UseExistingHelper -> PrivilegeSnapshot.SOURCE_HELPER
            is PrivilegePlan.SpawnViaShizuku -> PrivilegeSnapshot.SOURCE_SHIZUKU
            is PrivilegePlan.SpawnViaRoot -> PrivilegeSnapshot.SOURCE_ROOT
            is PrivilegePlan.SpawnViaBuiltinAdb -> PrivilegeSnapshot.SOURCE_ADB
            else -> null
        }
    }

    private fun spawnHelperViaRoot(context: Context): Pair<Boolean, String> {
        val dexBytes = runCatching { HelperClient.loadHelperDexBytes(context) }.getOrNull()
            ?: return false to "Failed to load helper.dex from APK assets"

        val cachedDex = File(context.cacheDir, "helper.dex")
        if (!cachedDex.isFile || cachedDex.length() == 0L) {
            val staged = runCatching {
                if (cachedDex.exists()) cachedDex.setWritable(true, true)
                cachedDex.writeBytes(dexBytes)
                cachedDex.setReadable(true, false)
                cachedDex.setWritable(false, false)
                true
            }.getOrDefault(false)
            if (!staged || !cachedDex.isFile) {
                return false to "Failed to stage helper.dex in app cache directory"
            }
        }

        val (token, latch) = HelperClient.prepareNewHandshake(context)
        val (launched, detail) = RootShell.spawnHelper(
            context = context,
            cacheDexPath = cachedDex.absolutePath,
            appUid = Process.myUid(),
            packageName = context.packageName,
            sessionToken = token,
        )
        if (!launched) {
            return false to detail
        }

        val alive = HelperClient.awaitHandshake(latch, timeoutMs = 8_000L)
        if (!alive) {
            return false to "Root command succeeded, but vyspot_helper failed to register over Binder IPC within 8s"
        }
        return true to "ok"
    }
}
