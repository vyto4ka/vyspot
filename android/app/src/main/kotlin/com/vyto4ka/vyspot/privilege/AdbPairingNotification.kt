package com.vyto4ka.vyspot.privilege

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.vyto4ka.vyspot.R
import com.vyto4ka.vyspot.service.VyspotStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            val endpoint = BuiltinAdbStarter.discoverNsdService(
                context = appCtx,
                serviceType = BuiltinAdbStarter.SERVICE_ADB_TLS_PAIRING,
                timeoutMs = 90_000L,
            )
            if (endpoint != null) {
                lastDiscoveredPairingEndpoint = endpoint
                VyspotStateStore.log("Found Wireless ADB pairing port ${endpoint.host}:${endpoint.port}")
                postPinPromptNotification(
                    context = appCtx,
                    title = appCtx.getString(R.string.notif_adb_found_title),
                    text = appCtx.getString(R.string.notif_adb_found_text, endpoint.port),
                )
            }
        }
        return true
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
                VyspotStateStore.updatePrivilege { it.copy(pairingInProgress = false) }
                PrivilegeCoordinator.refreshState(appCtx)

                if (res.isSuccess) {
                    postStatusNotification(
                        context = appCtx,
                        text = appCtx.getString(R.string.notif_adb_paired_ok),
                        ongoing = false,
                    )
                } else {
                    val reason = res.exceptionOrNull()?.message ?: "unknown error"
                    VyspotStateStore.log("Wireless ADB pairing failed: $reason")
                    postPinPromptNotification(
                        context = appCtx,
                        title = appCtx.getString(R.string.notif_adb_found_title),
                        text = appCtx.getString(R.string.notif_adb_paired_fail, reason),
                    )
                }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private fun postPinPromptNotification(context: Context, title: String, text: String) {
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
