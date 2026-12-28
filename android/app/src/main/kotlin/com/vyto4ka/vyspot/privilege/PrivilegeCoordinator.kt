package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.os.Build
import android.os.Process
import com.vyto4ka.vyspot.service.PrivilegeSnapshot
import com.vyto4ka.vyspot.service.VyspotSettingsData
import com.vyto4ka.vyspot.service.VyspotStateStore
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Coordinates privileged `UID 2000` / `UID 0` execution across the strict 4-tier cascade:
 * 1. Already connected live `HelperClient` (`ping()`)
 * 2. External `Shizuku-API` (`Shizuku.pingBinder() == true` — NEVER touches `adb tcpip` or `adb_wifi_enabled`!)
 * 3. `su -c` (when `privilegeMode` is `"root"` or `"auto"` and `su` is available)
 * 4. Built-in `BuiltinAdbStarter` (`127.0.0.1:<adbTcpPort>` -> NSD TLS connect -> `ForcedWirelessAdb` on API 30..36)
 */
object PrivilegeCoordinator {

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
            return if (rootAvailable) {
                PrivilegePlan.SpawnViaRoot
            } else {
                PrivilegePlan.Unavailable("Root (su) is not available on this device")
            }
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
     * Ensures `VyspotShellHelper` (`UID 2000` / `UID 0`) is running and responsive over Binder IPC.
     */
    suspend fun ensureHelper(
        context: Context,
        settings: VyspotSettingsData = VyspotStateStore.getSettings(context),
    ): Boolean {
        HelperClient.ensureFallbackReceiverRegistered(context)

        val shizukuRunning = ShizukuBridge.isRunning()
        val shizukuGranted = shizukuRunning && ShizukuBridge.isPermissionGranted()
        val rootAvail = isSuBinaryPresent()
        val writeSecure = StealthDevOptions.hasWriteSecureSettings(context)
        val wifiConnected = ForcedWirelessAdb.isWifiCurrentlyConnected(context)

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

        val ok = when (plan) {
            is PrivilegePlan.UseExistingHelper -> true

            is PrivilegePlan.SpawnViaShizuku -> {
                VyspotStateStore.log("Spawning helper.dex via external Shizuku-API", notify = false)
                ShizukuBridge.spawnHelper(context)
            }

            is PrivilegePlan.RequestShizukuPermission -> {
                VyspotStateStore.log("Shizuku is running, requesting Shizuku permission", notify = false)
                ShizukuBridge.requestPermission()
                false
            }

            is PrivilegePlan.SpawnViaRoot -> {
                VyspotStateStore.log("Spawning helper.dex via root (su)", notify = false)
                spawnHelperViaSu(context)
            }

            is PrivilegePlan.SpawnViaBuiltinAdb -> {
                VyspotStateStore.log("Connecting built-in Wireless ADB to start helper.dex", notify = false)
                BuiltinAdbStarter.ensureHelperViaBuiltinAdb(
                    context = context,
                    settings = settings,
                    allowColdStart = plan.allowColdStartNoWifi,
                )
            }

            is PrivilegePlan.Unavailable -> {
                VyspotStateStore.log("Privilege source unavailable: ${plan.reason}", notify = false)
                false
            }
        }

        refreshState(context, lastSourceHint = planToSourceTag(plan, ok))
        return ok
    }

    fun refreshState(context: Context, lastSourceHint: String? = null): PrivilegeSnapshot {
        val ping = HelperClient.ping()
        val helperAlive = ping != null
        val probe = if (helperAlive) HelperClient.runProbe() else null

        val shizukuRunning = ShizukuBridge.isRunning()
        val shizukuGranted = shizukuRunning && ShizukuBridge.isPermissionGranted()
        val rootAvail = isSuBinaryPresent()
        val writeSecure = StealthDevOptions.hasWriteSecureSettings(context)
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
            adbPaired = VyspotStateStore.isAdbPaired(context),
            pairingInProgress = prev.pairingInProgress,
            writeSecureGranted = writeSecure,
            rootAvailable = rootAvail,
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

    private fun isSuBinaryPresent(): Boolean {
        val paths = arrayOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )
        return paths.any { runCatching { File(it).exists() }.getOrDefault(false) }
    }

    private fun spawnHelperViaSu(context: Context): Boolean {
        val dexBytes = runCatching { HelperClient.loadHelperDexBytes(context) }.getOrNull()
            ?: return false
        val (token, latch) = HelperClient.prepareNewHandshake(context)
        val cmd = HelperClient.buildStageAndSpawnShellCommand(
            appUid = Process.myUid(),
            sessionToken = token,
            packageName = context.packageName,
        )

        val launched = runCatching {
            val proc = ProcessBuilder("su", "-c", cmd).start()
            proc.outputStream.use { out ->
                out.write(dexBytes)
                out.flush()
            }
            runCatching { proc.waitFor(4, TimeUnit.SECONDS) }
            true
        }.getOrDefault(false)

        if (!launched) return false
        return HelperClient.awaitHandshake(latch, timeoutMs = 8_000L)
    }
}
