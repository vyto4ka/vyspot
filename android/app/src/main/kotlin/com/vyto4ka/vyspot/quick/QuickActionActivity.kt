package com.vyto4ka.vyspot.quick

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.vyto4ka.vyspot.service.VyspotForegroundService

/**
 * Invisible zero-animation trampoline activity (`taskAffinity=""`, `excludeFromRecents="true"`)
 * allowing Quick Settings Tile starts on OEM firmwares that restrict background FGS launches.
 */
class QuickActionActivity : Activity() {

    companion object {
        const val ACTION_START = "com.vyto4ka.vyspot.quick.START"
        const val ACTION_STOP = "com.vyto4ka.vyspot.quick.STOP"

        fun createIntent(context: Context, action: String): Intent =
            Intent(context, QuickActionActivity::class.java).apply {
                this.action = action
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        disableTransitionAnimation()
        super.onCreate(savedInstanceState)

        when (intent?.action) {
            ACTION_STOP -> VyspotForegroundService.launchStop(applicationContext)
            ACTION_START, null -> VyspotForegroundService.launchStart(applicationContext)
        }

        finish()
        disableTransitionAnimation()
    }

    private fun disableTransitionAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
