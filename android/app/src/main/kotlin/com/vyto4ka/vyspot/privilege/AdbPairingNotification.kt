package com.vyto4ka.vyspot.privilege

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.vyto4ka.vyspot.R
import com.vyto4ka.vyspot.service.VyspotStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manages NSD discovery for `_adb-tls-pairing._tcp` and posts a high-importance notification
 * with a `RemoteInput` field for one-time manual entry of the 6-digit Wireless Debugging PIN
 * (strictly without `BIND_ACCESSIBILITY_SERVICE`).
 */
object AdbPairingNotification {

    const val CHANNEL_ID = "vyspot_adb_pairing"
    const val NOTIFICATION_ID = 7202
    const val ACTION_SUBMIT_PIN = "com.vyto4ka.vyspot.action.ADB_SUBMIT_PIN"
    const val KEY_REMOTE_INPUT_PIN = "vyspot_adb_pin"
    private const val DISCOVERY_WINDOW_MS = 120_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var discoveryJob: Job? = null

    @Volatile
    internal var lastDiscoveredPairingEndpoint: BuiltinAdbStarter.AdbEndpoint? = null

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notif_channel_adb_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notif_channel_adb_desc)
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun startPairingFlow(context: Context): Boolean {
        val appCtx = context.applicationContext
        ensureChannel(appCtx)
        lastDiscoveredPairingEndpoint = null

        VyspotStateStore.updatePrivilege { it.copy(pairingInProgress = true) }
        VyspotStateStore.log("Started Wireless ADB pairing NSD search")

        postPinPromptNotification(
            context = appCtx,
            title = appCtx.getString(R.string.notif_adb_searching_title),
            text = appCtx.getString(R.string.notif_adb_searching_text),
        )

        startContinuousPairingDiscovery(appCtx)
        return true
    }

    @Suppress("DEPRECATION")
    private fun startContinuousPairingDiscovery(appCtx: Context) {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            val nsdManager = appCtx.getSystemService(NsdManager::class.java) ?: return@launch
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String?) = Unit
                override fun onServiceLost(service: NsdServiceInfo?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    runCatching { nsdManager.stopServiceDiscovery(this) }
                }
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    if (serviceInfo == null) return
                    runCatching {
                        nsdManager.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                                override fun onServiceResolved(resolved: NsdServiceInfo?) {
                                    val port = resolved?.port ?: return
                                    if (port <= 0) return
                                    val hostAddr = resolved.host
                                    if (!BuiltinAdbStarter.isLocalInterfaceAddress(hostAddr)) return
                                    val endpoint = BuiltinAdbStarter.AdbEndpoint(
                                        host = BuiltinAdbStarter.normalizeHostAddress(hostAddr),
                                        port = port,
                                    )
                                    val prev = lastDiscoveredPairingEndpoint
                                    lastDiscoveredPairingEndpoint = endpoint
                                    if (prev?.port != endpoint.port) {
                                        VyspotStateStore.log("Found Wireless ADB pairing port ${endpoint.host}:${endpoint.port}")
                                        postPinPromptNotification(
                                            context = appCtx,
                                            title = appCtx.getString(R.string.notif_adb_found_title),
                                            text = appCtx.getString(R.string.notif_adb_found_text, endpoint.port),
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }

            val started = runCatching {
                nsdManager.discoverServices(
                    BuiltinAdbStarter.SERVICE_ADB_TLS_PAIRING,
                    NsdManager.PROTOCOL_DNS_SD,
                    listener,
                )
                true
            }.getOrDefault(false)
            if (!started) return@launch

            try {
                delay(DISCOVERY_WINDOW_MS)
            } finally {
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
        }
    }

    internal fun handleSubmittedPin(context: Context, pinCode: String, pendingResult: BroadcastReceiver.PendingResult) {
        val appCtx = context.applicationContext
        ensureChannel(appCtx)
        discoveryJob?.cancel()

        postStatusNotification(
            context = appCtx,
            text = appCtx.getString(R.string.notif_adb_pairing_progress),
            ongoing = true,
        )

        scope.launch {
            try {
                val res = BuiltinAdbStarter.pairAndBootstrap(
                    context = appCtx,
                    pinCode = pinCode,
                    knownPairingEndpoint = lastDiscoveredPairingEndpoint,
                )
                PrivilegeCoordinator.refreshState(appCtx)

                if (res.isSuccess) {
                    VyspotStateStore.updatePrivilege { it.copy(pairingInProgress = false) }
                    postStatusNotification(
                        context = appCtx,
                        text = appCtx.getString(R.string.notif_adb_paired_ok),
                        ongoing = false,
                    )
                } else {
                    val reason = res.exceptionOrNull()?.message ?: "unknown error"
                    VyspotStateStore.log("Wireless ADB pairing failed: $reason")
                    lastDiscoveredPairingEndpoint = null
                    postPinPromptNotification(
                        context = appCtx,
                        title = appCtx.getString(R.string.notif_adb_found_title),
                        text = appCtx.getString(R.string.notif_adb_paired_fail, reason),
                    )
                    // Resume NSD discovery so reopening the pairing dialog immediately tracks the new port.
                    startContinuousPairingDiscovery(appCtx)
                }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private fun canPostNotifications(context: Context, kind: String): Boolean {
        val enabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
        if (!enabled) {
            VyspotStateStore.log(
                "Skipping ADB $kind notification: notifications are disabled for vyspot in Android settings",
            )
        }
        return enabled
    }

    private fun postPinPromptNotification(context: Context, title: String, text: String) {
        if (!canPostNotifications(context, "pairing PIN prompt")) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val remoteInput = RemoteInput.Builder(KEY_REMOTE_INPUT_PIN)
            .setLabel(context.getString(R.string.notif_adb_input_hint))
            .build()

        val replyIntent = Intent(context, AdbPairingReceiver::class.java).apply {
            action = ACTION_SUBMIT_PIN
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getBroadcast(context, 0, replyIntent, flags)

        val pairAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            context.getString(R.string.notif_adb_action_pair),
            replyPendingIntent,
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOngoing(false)
            .setAutoCancel(false)
            .addAction(pairAction)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun postStatusNotification(context: Context, text: String, ongoing: Boolean) {
        if (!canPostNotifications(context, "pairing status")) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }
}

/**
 * Non-exported `BroadcastReceiver` handling the 6-digit Wireless ADB PIN from `RemoteInput`.
 */
class AdbPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != AdbPairingNotification.ACTION_SUBMIT_PIN) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val pin = results.getCharSequence(AdbPairingNotification.KEY_REMOTE_INPUT_PIN)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (pin.isEmpty()) return
        val pendingResult = goAsync()
        AdbPairingNotification.handleSubmittedPin(context, pin, pendingResult)
    }
}
