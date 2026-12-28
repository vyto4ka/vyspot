package com.vyto4ka.vyspot.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vyto4ka.vyspot.MainActivity
import com.vyto4ka.vyspot.R
import com.vyto4ka.vyspot.quick.HotspotQuickTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service (`foregroundServiceType="specialUse"`) hosting the active `vyspot` tethering session,
 * holding the open `testtunN` descriptor, updating persistent notification, and guaranteeing rollback in `onDestroy()`.
 */
class VyspotForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "vyspot_session_fgs"
        const val NOTIFICATION_ID = 7201

        const val ACTION_START = "com.vyto4ka.vyspot.action.START_SESSION"
        const val ACTION_STOP = "com.vyto4ka.vyspot.action.STOP_SESSION"
        const val ACTION_TOGGLE = "com.vyto4ka.vyspot.action.TOGGLE_SESSION"
        const val ACTION_HOST_ONLY = "com.vyto4ka.vyspot.action.HOST_FOREGROUND"

        @Volatile
        var isForegroundInstanceRunning: Boolean = false
            private set

        fun startIntent(context: Context): Intent =
            Intent(context, VyspotForegroundService::class.java).setAction(ACTION_START)

        fun hostIntent(context: Context): Intent =
            Intent(context, VyspotForegroundService::class.java).setAction(ACTION_HOST_ONLY)

        fun stopIntent(context: Context): Intent =
            Intent(context, VyspotForegroundService::class.java).setAction(ACTION_STOP)

        fun launchHostOnly(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context.applicationContext, hostIntent(context))
            true
        }.getOrDefault(false)

        fun launchStart(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context.applicationContext, startIntent(context))
            true
        }.getOrDefault(false)

        fun launchStop(context: Context): Boolean = runCatching {
            context.applicationContext.startService(stopIntent(context))
            true
        }.getOrDefault(false)
    }

    inner class LocalBinder : Binder() {
        fun getService(): VyspotForegroundService = this@VyspotForegroundService
    }

    private val localBinder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val snapshotListener: (String) -> Unit = {
        val session = VyspotStateStore.getSession()
        if (isForegroundInstanceRunning && (session.isActive || session.phase == SessionSnapshot.PHASE_STARTING)) {
            updateForegroundNotification(session)
        }
        HotspotQuickTileService.requestTileSync(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()
        isForegroundInstanceRunning = true
        VyspotStateStore.ensureInitialized(applicationContext)
        ensureNotificationChannel()
        SessionStateMachine.onServiceStopRequested = {
            stopForegroundAndSelf()
        }
        VyspotStateStore.addSnapshotListener(snapshotListener)
    }

    override fun onBind(intent: Intent?): IBinder = localBinder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    SessionStateMachine.stopSession(applicationContext)
                    stopForegroundAndSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_TOGGLE -> {
                val cur = VyspotStateStore.getSession()
                if (cur.isActive || cur.phase == SessionSnapshot.PHASE_STARTING) {
                    serviceScope.launch {
                        SessionStateMachine.stopSession(applicationContext)
                        stopForegroundAndSelf()
                    }
                    return START_NOT_STICKY
                }
                promoteToForeground(VyspotStateStore.getSession())
                serviceScope.launch {
                    val outcome = SessionStateMachine.startSession(applicationContext)
                    if (!outcome.ok) {
                        stopForegroundAndSelf()
                    }
                }
                return START_STICKY
            }

            ACTION_HOST_ONLY -> {
                val cur = VyspotStateStore.getSession()
                promoteToForeground(cur)
                if (!cur.isActive && cur.phase != SessionSnapshot.PHASE_STARTING) {
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }

            ACTION_START, null -> {
                promoteToForeground(VyspotStateStore.getSession())
                serviceScope.launch {
                    val outcome = SessionStateMachine.startSession(applicationContext)
                    if (!outcome.ok) {
                        stopForegroundAndSelf()
                    }
                }
                return START_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        isForegroundInstanceRunning = false
        VyspotStateStore.removeSnapshotListener(snapshotListener)
        SessionStateMachine.onServiceStopRequested = null
        SessionStateMachine.emergencyStopBlocking(applicationContext)
        HotspotQuickTileService.requestTileSync(applicationContext)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(session: SessionSnapshot) {
        val notification = buildNotification(session)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateForegroundNotification(session: SessionSnapshot) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(session)) }
    }

    private fun stopForegroundAndSelf() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_session_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_session_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(session: SessionSnapshot): Notification {
        val settings = VyspotStateStore.getSettings(applicationContext)
        val title = when {
            session.phase == SessionSnapshot.PHASE_STARTING ->
                getString(R.string.notif_session_title_starting)
            session.phase == SessionSnapshot.PHASE_RECONNECTING ->
                getString(R.string.notif_session_title_reconnecting)
            settings.upstreamMode == "fallback_only" ->
                getString(R.string.notif_session_title_fallback)
            else ->
                getString(R.string.notif_session_title_running)
        }

        val subtitle = when {
            session.fallbackEndpoint.isNotEmpty() ->
                "SOCKS5/HTTP: ${session.fallbackEndpoint}"
            session.ifaceName.isNotEmpty() ->
                "${session.ifaceName} · MTU ${session.mtu} · ${session.activeChannels.joinToString("+").uppercase()}"
            else ->
                settings.channels.joinToString("+").uppercase()
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                R.drawable.ic_notification,
                getString(R.string.notif_action_stop),
                stopPi,
            )
            .build()
    }
}
