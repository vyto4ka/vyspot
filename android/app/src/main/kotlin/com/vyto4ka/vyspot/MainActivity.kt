package com.vyto4ka.vyspot

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.vyto4ka.vyspot.doctor.OemAutostart
import com.vyto4ka.vyspot.doctor.ServiceDoctor
import com.vyto4ka.vyspot.privilege.AdbPairingNotification
import com.vyto4ka.vyspot.privilege.BuiltinAdbStarter
import com.vyto4ka.vyspot.privilege.HelperClient
import com.vyto4ka.vyspot.privilege.PrivilegeCoordinator
import com.vyto4ka.vyspot.privilege.ShizukuBridge
import com.vyto4ka.vyspot.service.SessionSnapshot
import com.vyto4ka.vyspot.service.SessionStateMachine
import com.vyto4ka.vyspot.service.UpstreamMonitor
import com.vyto4ka.vyspot.service.VyspotForegroundService
import com.vyto4ka.vyspot.service.VyspotSettingsData
import com.vyto4ka.vyspot.service.VyspotStateStore
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import rikka.shizuku.Shizuku

/**
 * Flutter host Activity implementing:
 * - Pre-`super.onCreate` window surface background sync (HyperOS white gesture bar fix)
 * - `NativeHelper.avoidEfficiencyCores()` on `onResume` + `+1000 ms` (120 Hz big.LITTLE shader smoothness)
 * - 3-tier Material You seed fallback (`system_accent1_500` -> `theme_customization_overlay_packages` -> `WallpaperManager`)
 * - All `MethodChannel("com.vyto4ka.vyspot/methods")` calls and `EventChannel("com.vyto4ka.vyspot/events")` streaming.
 */
class MainActivity : FlutterActivity() {

    companion object {
        const val METHOD_CHANNEL_NAME = "com.vyto4ka.vyspot/methods"
        const val EVENT_CHANNEL_NAME = "com.vyto4ka.vyspot/events"
        const val REQUEST_CODE_POST_NOTIFICATIONS = 7301

        private const val PREFS_WINDOW = "vyspot_window"
        private const val KEY_WINDOW_SURFACE_ARGB = "window_surface_argb"
        private const val KEY_NOTIF_PERM_REQUESTED_ONCE = "notif_perm_requested_once"

        internal fun parseThemeHex(raw: String?): Int? {
            val hex = raw?.trim()?.removePrefix("#") ?: return null
            val parsed = when (hex.length) {
                6 -> hex.toLongOrNull(16)?.or(0xFF000000L)
                8 -> hex.toLongOrNull(16)
                else -> null
            } ?: return null
            return parsed.toInt()
        }
    }

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var methodChannel: MethodChannel? = null
    private var eventChannel: EventChannel? = null
    private var pendingNotificationPermissionResult: MethodChannel.Result? = null

    @Volatile
    private var eventSink: EventChannel.EventSink? = null

    @Volatile
    private var uiVisible: Boolean = true

    private var uiTickerJob: Job? = null

    private val storeSnapshotListener: (String) -> Unit = { json ->
        mainScope.launch {
            eventSink?.success(json)
        }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == ShizukuBridge.REQUEST_CODE_SHIZUKU_PERMISSION) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            VyspotStateStore.log(
                if (granted) "Shizuku permission granted" else "Shizuku permission denied",
                notify = false,
            )
            mainScope.launch(Dispatchers.IO) {
                if (granted) {
                    PrivilegeCoordinator.ensureHelper(applicationContext)
                } else {
                    PrivilegeCoordinator.refreshState(applicationContext)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val cachedSurface = readCachedWindowSurface()
        if (cachedSurface != null) {
            runCatching { window?.setBackgroundDrawable(ColorDrawable(cachedSurface)) }
        }
        super.onCreate(savedInstanceState)
        if (cachedSurface != null) {
            runCatching { window?.setBackgroundDrawable(ColorDrawable(cachedSurface)) }
        }

        VyspotStateStore.ensureInitialized(applicationContext)
        HelperClient.ensureFallbackReceiverRegistered(applicationContext)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }
    }

    override fun onResume() {
        super.onResume()
        NativeHelper.avoidEfficiencyCores()
        mainScope.launch {
            delay(1_000L)
            NativeHelper.avoidEfficiencyCores()
        }
        refreshDoctorAsync()
        if (uiVisible) {
            ensureUiTickerRunning()
        }
    }

    override fun onDestroy() {
        uiTickerJob?.cancel()
        uiTickerJob = null
        pendingNotificationPermissionResult?.let { pending ->
            runCatching {
                pending.success(mapOf("granted" to false, "permanentlyDenied" to false))
            }
        }
        pendingNotificationPermissionResult = null
        VyspotStateStore.removeSnapshotListener(storeSnapshotListener)
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        methodChannel?.setMethodCallHandler(null)
        eventChannel?.setStreamHandler(null)
        mainScope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_POST_NOTIFICATIONS) {
            val doctor = ServiceDoctor.inspect(applicationContext)
            VyspotStateStore.updateDoctor(notify = true, snapshot = doctor)
            val wasRequestedBefore = getSharedPreferences(VyspotStateStore.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_NOTIF_PERM_REQUESTED_ONCE, false)
            val permanentlyDenied = !doctor.notificationsGranted && (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    (wasRequestedBefore &&
                        !ActivityCompat.shouldShowRequestPermissionRationale(
                            this,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ))
                )
            val pending = pendingNotificationPermissionResult
            pendingNotificationPermissionResult = null
            pending?.let { res ->
                runCatching {
                    res.success(
                        mapOf(
                            "granted" to doctor.notificationsGranted,
                            "permanentlyDenied" to permanentlyDenied,
                        ),
                    )
                }
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        methodChannel = MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            METHOD_CHANNEL_NAME,
        ).also { channel ->
            channel.setMethodCallHandler(::handleMethodCall)
        }

        eventChannel = EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            EVENT_CHANNEL_NAME,
        ).also { channel ->
            channel.setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    eventSink = events
                    VyspotStateStore.addSnapshotListener(storeSnapshotListener)
                    events?.success(VyspotStateStore.snapshotJson(applicationContext))
                    if (uiVisible) {
                        ensureUiTickerRunning()
                    }
                }

                override fun onCancel(arguments: Any?) {
                    VyspotStateStore.removeSnapshotListener(storeSnapshotListener)
                    eventSink = null
                    uiTickerJob?.cancel()
                    uiTickerJob = null
                }
            })
        }
    }

    private fun handleMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "getInitialSnapshot" -> {
                mainScope.launch {
                    val json = withContext(Dispatchers.IO) {
                        val settings = VyspotStateStore.getSettings(applicationContext)
                        val priv = PrivilegeCoordinator.refreshState(applicationContext)
                        val upstreamEval = UpstreamMonitor.evaluate(
                            applicationContext,
                            settings,
                            performActiveProbes = false,
                        )
                        val doctor = ServiceDoctor.inspect(applicationContext)
                        VyspotStateStore.updateComposite(
                            notify = false,
                            upstream = upstreamEval.snapshot,
                            privilege = priv,
                            doctor = doctor,
                        )
                    }
                    result.success(json)
                }
            }

            "startSession" -> {
                val rawMap = call.arguments as? Map<*, *>
                val settings = VyspotSettingsData.fromMap(rawMap)
                mainScope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        SessionStateMachine.startSession(applicationContext, settings)
                    }
                    if (outcome.ok) {
                        VyspotForegroundService.launchHostOnly(applicationContext)
                    }
                    result.success(outcome.toResultMap())
                }
            }

            "stopSession" -> {
                mainScope.launch {
                    val stopped = withContext(Dispatchers.IO) {
                        SessionStateMachine.stopSession(applicationContext)
                    }
                    VyspotForegroundService.launchStop(applicationContext)
                    result.success(stopped)
                }
            }

            "saveSettings" -> {
                val rawMap = call.arguments as? Map<*, *>
                val parsed = VyspotSettingsData.fromMap(rawMap)
                VyspotStateStore.saveSettings(applicationContext, parsed, notify = true)
                result.success(true)
            }

            "runProbe" -> {
                mainScope.launch {
                    val snapshotJson = withContext(Dispatchers.IO) {
                        SessionStateMachine.refreshFullProbe(applicationContext)
                    }
                    result.success(snapshotJson)
                }
            }

            "requestShizukuPermission" -> {
                val requested = ShizukuBridge.requestPermission()
                if (ShizukuBridge.isPermissionGranted()) {
                    mainScope.launch(Dispatchers.IO) {
                        PrivilegeCoordinator.ensureHelper(applicationContext)
                    }
                }
                result.success(requested)
            }

            "requestRootPermission" -> {
                mainScope.launch {
                    val (ok, detail) = withContext(Dispatchers.IO) {
                        PrivilegeCoordinator.requestRootPermission(applicationContext)
                    }
                    result.success(mapOf("ok" to ok, "detail" to detail))
                }
            }

            "requestNotificationPermission" -> {
                handleRequestNotificationPermission(result)
            }

            "openNotificationSettings" -> {
                result.success(ServiceDoctor.openNotificationSettings(this))
            }

            "startWirelessAdbPairing" -> {
                val started = AdbPairingNotification.startPairingFlow(applicationContext)
                result.success(started)
            }

            "openWirelessDebuggingSettings" -> {
                result.success(BuiltinAdbStarter.openWirelessDebuggingSettings(this))
            }

            "openKeqdroid" -> {
                result.success(UpstreamMonitor.openKeqdroid(this))
            }

            "requestIgnoreBatteryOptimizations" -> {
                result.success(ServiceDoctor.requestIgnoreBatteryOptimizations(this))
            }

            "openOemAutostart" -> {
                result.success(OemAutostart.open(this))
            }

            "clearLogs" -> {
                VyspotStateStore.clearLogs(notify = true)
                result.success(true)
            }

            "setUiVisible" -> {
                val visible = (call.arguments as? Boolean) ?: true
                uiVisible = visible
                if (visible) {
                    eventSink?.success(VyspotStateStore.snapshotJson(applicationContext))
                    refreshDoctorAsync()
                    ensureUiTickerRunning()
                } else {
                    uiTickerJob?.cancel()
                    uiTickerJob = null
                }
                result.success(null)
            }

            "getSystemThemeSeed" -> {
                result.success(resolveSystemThemeSeed())
            }

            "syncWindowSurface" -> {
                val argb = when (val arg = call.arguments) {
                    is Number -> arg.toInt()
                    is Map<*, *> -> (arg["argb"] as? Number)?.toInt()
                    else -> null
                }
                if (argb != null) {
                    cacheWindowSurface(argb)
                    runCatching { window?.setBackgroundDrawable(ColorDrawable(argb)) }
                }
                result.success(null)
            }

            else -> result.notImplemented()
        }
    }

    private fun handleRequestNotificationPermission(result: MethodChannel.Result) {
        val doctor = ServiceDoctor.inspect(applicationContext)
        VyspotStateStore.updateDoctor(notify = true, snapshot = doctor)
        if (doctor.notificationsGranted) {
            result.success(mapOf("granted" to true, "permanentlyDenied" to false))
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            getSharedPreferences(VyspotStateStore.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_NOTIF_PERM_REQUESTED_ONCE, true)
                .apply()

            pendingNotificationPermissionResult?.let { previous ->
                runCatching {
                    previous.success(mapOf("granted" to false, "permanentlyDenied" to false))
                }
            }
            pendingNotificationPermissionResult = result

            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_CODE_POST_NOTIFICATIONS,
            )
            return
        }

        // Runtime permission is either already granted (with app notifications disabled in settings)
        // or API < 33 where notifications can only be re-enabled in system settings.
        result.success(mapOf("granted" to false, "permanentlyDenied" to true))
    }

    private fun refreshDoctorAsync() {
        mainScope.launch(Dispatchers.IO) {
            val doctor = ServiceDoctor.inspect(applicationContext)
            VyspotStateStore.updateDoctor(notify = true, snapshot = doctor)
        }
    }

    private fun ensureUiTickerRunning() {
        if (!uiVisible || eventSink == null) return
        if (uiTickerJob?.isActive == true) return

        uiTickerJob = mainScope.launch {
            while (isActive && uiVisible && eventSink != null) {
                delay(1_000L)
                if (!uiVisible) break
                val sink = eventSink ?: break
                val session = VyspotStateStore.getSession()
                if (session.isActive || session.phase == SessionSnapshot.PHASE_STARTING) {
                    sink.success(VyspotStateStore.snapshotJson(applicationContext))
                }
            }
        }
    }

    /**
     * Three-tier Material You seed color fallback:
     * 1. `android.R.color.system_accent1_500` (API 31+)
     * 2. `Settings.Secure("theme_customization_overlay_packages")` JSON (`system_palette` / `accent_color`)
     * 3. `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)` primary color (API 27+)
     */
    private fun resolveSystemThemeSeed(): Int? {
        readSystemAccentResource()?.let { return it }
        readThemeOverlaySettingSeed()?.let { return it }
        return readWallpaperPrimarySeed()
    }

    private fun readSystemAccentResource(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            resources.getColor(android.R.color.system_accent1_500, theme)
        }.getOrNull()?.takeIf { it != 0 }
    }

    private fun readThemeOverlaySettingSeed(): Int? = runCatching {
        val raw = Settings.Secure.getString(
            contentResolver,
            "theme_customization_overlay_packages",
        )
        if (raw.isNullOrBlank()) return null
        val json = JSONObject(raw)
        val hex = json.optString("android.theme.customization.system_palette")
            .ifBlank { json.optString("android.theme.customization.accent_color") }
        parseThemeHex(hex)
    }.getOrNull()

    private fun readWallpaperPrimarySeed(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        return runCatching {
            WallpaperManager.getInstance(this)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor
                ?.toArgb()
        }.getOrNull()
    }

    private fun readCachedWindowSurface(): Int? {
        val prefs = getSharedPreferences(PREFS_WINDOW, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_WINDOW_SURFACE_ARGB)) return null
        return prefs.getInt(KEY_WINDOW_SURFACE_ARGB, 0)
    }

    private fun cacheWindowSurface(argb: Int) {
        getSharedPreferences(PREFS_WINDOW, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_WINDOW_SURFACE_ARGB, argb)
            .apply()
    }
}
