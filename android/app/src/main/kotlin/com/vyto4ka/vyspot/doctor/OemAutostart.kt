package com.vyto4ka.vyspot.doctor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * OEM background autostart activity resolver ported from Lemonochka/keqdroid.
 */
object OemAutostart {

    private class Vendor(
        val brands: Set<String>,
        val screens: List<Pair<String, String>>,
    )

    private val vendors = listOf(
        Vendor(
            setOf("xiaomi", "redmi", "poco"),
            listOf(
                "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            ),
        ),
        Vendor(
            setOf("oppo", "realme", "oneplus"),
            listOf(
                "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
                "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
                "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
            ),
        ),
        Vendor(
            setOf("vivo", "iqoo"),
            listOf(
                "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
                "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            ),
        ),
        Vendor(
            setOf("huawei", "honor"),
            listOf(
                "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
            ),
        ),
        Vendor(
            setOf("asus"),
            listOf(
                "com.asus.mobilemanager" to "com.asus.mobilemanager.autostart.AutoStartActivity",
            ),
        ),
    )

    const val KIND_NONE = "none"
    const val KIND_SCREEN = "screen"
    const val KIND_APP_DETAILS = "appDetails"

    internal fun screensFor(brand: String, manufacturer: String): List<Pair<String, String>>? {
        val names = setOf(brand.trim().lowercase(), manufacturer.trim().lowercase())
        return vendors.firstOrNull { v -> v.brands.any { it in names } }?.screens
    }

    private fun vendorScreens(): List<Pair<String, String>>? =
        screensFor(Build.BRAND ?: "", Build.MANUFACTURER ?: "")

    private fun resolvedScreens(context: Context): List<Intent> =
        vendorScreens().orEmpty().mapNotNull { (pkg, cls) ->
            val intent = Intent()
                .setComponent(ComponentName(pkg, cls))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val info = runCatching { context.packageManager.resolveActivity(intent, 0) }.getOrNull()
            intent.takeIf { info?.activityInfo?.exported == true }
        }

    fun isAvailableForDevice(
        brand: String = Build.BRAND ?: "",
        manufacturer: String = Build.MANUFACTURER ?: "",
    ): Boolean = screensFor(brand, manufacturer) != null

    fun kind(context: Context): String = when {
        vendorScreens() == null -> KIND_NONE
        resolvedScreens(context).isNotEmpty() -> KIND_SCREEN
        else -> KIND_APP_DETAILS
    }

    fun open(context: Context): Boolean {
        for (intent in resolvedScreens(context)) {
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return true
            }
        }
        return runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }
}
