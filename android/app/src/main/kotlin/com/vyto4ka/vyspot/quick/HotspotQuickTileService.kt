package com.vyto4ka.vyspot.quick

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.vyto4ka.vyspot.R
import com.vyto4ka.vyspot.service.SessionSnapshot
import com.vyto4ka.vyspot.service.VyspotForegroundService
import com.vyto4ka.vyspot.service.VyspotStateStore

/**
 * Quick Settings Tile toggling the `vyspot` tethering session.
 * Uses direct `startForegroundService` when allowed by OS, falling back to `QuickActionActivity`
 * (`taskAffinity=""`) on Android 12..16 OEM ROMs that block background FGS launches from the shade.
 */
class HotspotQuickTileService : TileService() {

    companion object {
        fun requestTileSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, HotspotQuickTileService::class.java),
                )
            }
        }
    }

    private val snapshotListener: (String) -> Unit = {
        syncTileVisualState()
    }

    override fun onStartListening() {
        super.onStartListening()
        VyspotStateStore.ensureInitialized(applicationContext)
        VyspotStateStore.addSnapshotListener(snapshotListener)
        syncTileVisualState()
    }

    override fun onStopListening() {
        VyspotStateStore.removeSnapshotListener(snapshotListener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable {
            val phase = currentEffectivePhase()
            val shouldStop = phase == SessionSnapshot.PHASE_RUNNING ||
                phase == SessionSnapshot.PHASE_RECONNECTING ||
                phase == SessionSnapshot.PHASE_STARTING

            if (shouldStop) {
                if (!VyspotForegroundService.launchStop(applicationContext)) {
                    launchTrampoline(QuickActionActivity.ACTION_STOP)
                }
            } else {
                val startedDirectly = VyspotForegroundService.launchStart(applicationContext)
                if (!startedDirectly) {
                    launchTrampoline(QuickActionActivity.ACTION_START)
                }
            }
            syncTileVisualState()
        }

        if (isLocked) {
            unlockAndRun(action)
        } else {
            action.run()
        }
    }

    private fun launchTrampoline(action: String) {
        val intent = QuickActionActivity.createIntent(this, action)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }.onFailure {
            runCatching { startActivity(intent) }
        }
    }

    private fun currentEffectivePhase(): String {
        val inMemory = VyspotStateStore.getSession().phase
        if (inMemory != SessionSnapshot.PHASE_IDLE) return inMemory
        return if (VyspotForegroundService.isForegroundInstanceRunning) {
            VyspotStateStore.persistedPhase(applicationContext)
        } else {
            SessionSnapshot.PHASE_IDLE
        }
    }

    private fun syncTileVisualState() {
        val tile = qsTile ?: return
        val phase = currentEffectivePhase()
        val active = phase == SessionSnapshot.PHASE_RUNNING ||
            phase == SessionSnapshot.PHASE_RECONNECTING ||
            phase == SessionSnapshot.PHASE_STARTING

        tile.label = getString(R.string.qs_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_tile)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (phase) {
                SessionSnapshot.PHASE_STARTING -> getString(R.string.qs_tile_starting)
                SessionSnapshot.PHASE_RECONNECTING -> getString(R.string.qs_tile_reconnecting)
                SessionSnapshot.PHASE_RUNNING -> getString(R.string.qs_tile_running)
                else -> getString(R.string.qs_tile_idle)
            }
        }
        runCatching { tile.updateTile() }
    }
}
