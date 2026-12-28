package com.vyto4ka.vyspot.doctor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vyto4ka.vyspot.service.DoctorSnapshot
import com.vyto4ka.vyspot.service.UpstreamMonitor

/**
 * Inspects Android power management, notifications, Phantom Process Killer, and OEM autostart state.
 */
object ServiceDoctor {

    private const val KEY_MONITOR_PHANTOM_PROCS = "settings_enable_monitor_phantom_procs"

    fun inspect(context: Context): DoctorSnapshot {
        val powerManager = context.getSystemService(PowerManager::class.java)
        val vyspotUnrestricted = runCatching {
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        }.getOrDefault(false)

        val keqdroidInstalled = UpstreamMonitor.isPackageInstalled(
            context,
            UpstreamMonitor.KEQDROID_PACKAGE,
        )
        val keqdroidUnrestricted = if (keqdroidInstalled) {
            runCatching {
                powerManager?.isIgnoringBatteryOptimizations(UpstreamMonitor.KEQDROID_PACKAGE) ?: false
            }.getOrDefault(false)
        } else {
            false
        }

        val notificationsEnabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)

        val postNotificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val notificationsGranted = notificationsEnabled && postNotificationsGranted

        val phantomKillerDisabled = isPhantomProcessKillerDisabled(context)
        val brand = Build.BRAND ?: ""
        val manufacturer = Build.MANUFACTURER ?: ""
        val oemAvailable = OemAutostart.isAvailableForDevice(brand, manufacturer)

        return DoctorSnapshot(
            vyspotBatteryUnrestricted = vyspotUnrestricted,
            keqdroidBatteryUnrestricted = keqdroidUnrestricted,
            notificationsGranted = notificationsGranted,
            phantomKillerDisabled = phantomKillerDisabled,
            oemAutostartAvailable = oemAvailable,
            oemManufacturer = manufacturer.ifBlank { brand },
        )
    }

    /**
     * Android 12..13L (API 31..33) introduced Phantom Process Killer (`settings_enable_monitor_phantom_procs`).
     * On API < 31 or API >= 34 (where Android added a developer toggle / relaxed shell rules when disabled),
     * we check Global settings flag `settings_enable_monitor_phantom_procs` ("false" or "0" => disabled).
     */
    fun isPhantomProcessKillerDisabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true
        }
        val rawGlobal = runCatching {
            Settings.Global.getString(context.contentResolver, KEY_MONITOR_PHANTOM_PROCS)
        }.getOrNull()

        return classifyPhantomMonitorFlag(rawGlobal, Build.VERSION.SDK_INT)
    }

    internal fun classifyPhantomMonitorFlag(rawFlag: String?, sdkInt: Int): Boolean {
        if (sdkInt < Build.VERSION_CODES.S) return true
        if (rawFlag.isNullOrBlank()) {
            // Default on Android 14+ does not kill setsid shell helpers as aggressively unless explicitly enabled,
            // whereas on Android 12/13 (API 31..33) unset means phantom monitor is active by default.
            return sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        }
        val normalized = rawFlag.trim().lowercase()
        return normalized == "false" || normalized == "0"
    }

    fun openNotificationSettings(context: Context): Boolean {
        val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(notifIntent)
            true
        }.getOrDefault(false)
        if (opened) return true

        val detailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(detailsIntent)
            true
        }.getOrDefault(false)
    }

    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) {
            return true
        }
        val directResult = runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
        if (directResult) return true

        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }
}
