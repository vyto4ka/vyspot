package com.vyto4ka.vyspot.quick

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vyto4ka.vyspot.privilege.PrivilegeCoordinator
import com.vyto4ka.vyspot.privilege.ShizukuBridge
import com.vyto4ka.vyspot.privilege.StealthDevOptions
import com.vyto4ka.vyspot.service.VyspotStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` for optional cold-start warmup of `helper.dex`
 * (`UID 2000`) when previously paired or when Shizuku / Root is already active.
 */
class BootReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val appCtx = context.applicationContext
        VyspotStateStore.ensureInitialized(appCtx)
        val settings = VyspotStateStore.getSettings(appCtx)
        HotspotQuickTileService.requestTileSync(appCtx)

        val canAttemptWarmup = ShizukuBridge.isPermissionGranted() ||
            (settings.privilegeMode == "root" && PrivilegeCoordinator.wasRootGrantedBefore(appCtx)) ||
            (settings.coldStartNoWifi &&
                VyspotStateStore.isAdbPaired(appCtx) &&
                StealthDevOptions.hasWriteSecureSettings(appCtx))

        if (!canAttemptWarmup) return

        val pendingResult = goAsync()
        scope.launch {
            try {
                val ok = PrivilegeCoordinator.ensureHelper(appCtx, settings)
                if (ok) {
                    VyspotStateStore.log("Boot warmup: vyspot_helper ready after $action")
                }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }
}
