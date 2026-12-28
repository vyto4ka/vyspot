package com.vyto4ka.vyspot.privilege

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Optionally resets `adb_wifi_enabled = 0` and `development_settings_enabled = 0` right after
 * `VyspotShellHelper` (`UID 2000`) has detached via `setsid`, keeping banking/corporate apps happy.
 */
object StealthDevOptions {

    const val GLOBAL_ADB_WIFI_ENABLED = "adb_wifi_enabled"
    const val GLOBAL_DEV_SETTINGS_ENABLED = "development_settings_enabled"

    fun hasWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS,
        ) == PackageManager.PERMISSION_GRANTED

    fun applyStealthHide(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return runCatching {
            val resolver = context.contentResolver
            Settings.Global.putInt(resolver, GLOBAL_ADB_WIFI_ENABLED, 0)
            Settings.Global.putInt(resolver, GLOBAL_DEV_SETTINGS_ENABLED, 0)
            true
        }.getOrDefault(false)
    }
}
