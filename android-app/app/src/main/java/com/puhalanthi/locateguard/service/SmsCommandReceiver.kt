package com.puhalanthi.locateguard.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import com.puhalanthi.locateguard.data.PrefsManager

class SmsCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        val prefs = PrefsManager(context)
        val pin = prefs.smsPin.trim().uppercase()
        if (pin.isBlank()) return

        val sender = messages.firstOrNull()?.originatingAddress ?: return
        val body = messages.joinToString(separator = "") { it.messageBody.orEmpty() }
            .trim()
            .uppercase()

        val commandType = when {
            body.startsWith("LG LOCATE $pin") || body.startsWith("LG LOC ON $pin") ->
                TrackerForegroundService.CMD_ENABLE_LOCATION
            body.startsWith("LG LOC OFF $pin") ->
                TrackerForegroundService.CMD_DISABLE_LOCATION
            body.startsWith("LG NET ON $pin") ->
                TrackerForegroundService.CMD_ENABLE_INTERNET
            body.startsWith("LG NET OFF $pin") ->
                TrackerForegroundService.CMD_DISABLE_INTERNET
            body.startsWith("LG INFO $pin") ->
                TrackerForegroundService.CMD_COLLECT_INFO
            else -> null
        } ?: return

        val svcIntent = Intent(context, TrackerForegroundService::class.java).apply {
            action = TrackerForegroundService.ACTION_REMOTE_COMMAND
            putExtra(TrackerForegroundService.EXTRA_COMMAND_TYPE, commandType)
            putExtra(TrackerForegroundService.EXTRA_REPLY_PHONE, sender)
            putExtra(TrackerForegroundService.EXTRA_SOURCE, "sms")
        }

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svcIntent)
            } else {
                context.startService(svcIntent)
            }
        }
    }
}
