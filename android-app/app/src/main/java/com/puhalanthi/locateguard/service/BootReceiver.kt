package com.puhalanthi.locateguard.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.puhalanthi.locateguard.data.PrefsManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            val prefs = PrefsManager(context)
            if (prefs.protectionEnabled) {
                TrackerForegroundService.start(context)
            }
        }
    }
}
