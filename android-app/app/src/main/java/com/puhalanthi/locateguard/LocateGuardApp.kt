package com.puhalanthi.locateguard

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class LocateGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val tracker = NotificationChannel(
                CHANNEL_TRACKER,
                "LocateGuard Protection Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps LocateGuard listening for remote location activation commands"
            }
            val alerts = NotificationChannel(
                CHANNEL_ALERTS,
                "LocateGuard Remote Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when remote location activation is triggered"
            }
            nm.createNotificationChannel(tracker)
            nm.createNotificationChannel(alerts)
        }
    }

    companion object {
        const val CHANNEL_TRACKER = "locateguard_tracker"
        const val CHANNEL_ALERTS = "locateguard_alerts"
    }
}
