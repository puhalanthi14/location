package com.puhalanthi.locateguard.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.puhalanthi.locateguard.LocateGuardApp
import com.puhalanthi.locateguard.control.DeviceControlManager
import com.puhalanthi.locateguard.data.ApiClient
import com.puhalanthi.locateguard.data.PrefsManager
import com.puhalanthi.locateguard.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

class TrackerForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: PrefsManager
    private lateinit var api: ApiClient
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        api = ApiClient(prefs)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startCompatForeground("Protection active — Net & SMS ready")

        when (intent?.action) {
            ACTION_STOP -> {
                prefs.protectionEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REMOTE_COMMAND -> {
                val cmdType = intent.getStringExtra(EXTRA_COMMAND_TYPE) ?: CMD_ENABLE_LOCATION
                val replyPhone = intent.getStringExtra(EXTRA_REPLY_PHONE)
                val source = intent.getStringExtra(EXTRA_SOURCE) ?: "sms"
                scope.launch {
                    handleRemoteCommand(
                        commandId = null,
                        commandType = cmdType,
                        source = source,
                        replyPhone = replyPhone
                    )
                }
            }
            else -> {
                prefs.protectionEnabled = true
                if (!prefs.isOfflineMode && prefs.authToken.isNotBlank()) {
                    startNetworkLoop()
                }
            }
        }

        return START_STICKY
    }

    private fun startCompatForeground(text: String) {
        val notification = buildNotification(text)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (DeviceControlManager.hasLocationPermission(this)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun startNetworkLoop() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive && prefs.protectionEnabled && !prefs.isOfflineMode && prefs.authToken.isNotBlank()) {
                val payload = DeviceControlManager.buildDevicePayload(
                    this@TrackerForegroundService,
                    prefs.getDeviceId(),
                    prefs.deviceName,
                    prefs.devicePhone
                )
                api.registerDevice(payload)
                ensureWebSocket()
                delay(30_000L)
            }
        }
    }

    private fun ensureWebSocket() {
        if (webSocket != null) return
        webSocket = api.openWebSocket("tracker", prefs.getDeviceId(), object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                pushHeartbeat("")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                runCatching {
                    val obj = JSONObject(text)
                    if (obj.optString("event") == "command") {
                        val data = obj.getJSONObject("data")
                        val commandId = data.optString("commandId")
                        val type = data.optString("type")
                        scope.launch {
                            handleRemoteCommand(
                                commandId = commandId,
                                commandType = type,
                                source = "internet",
                                replyPhone = null
                            )
                        }
                    }
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) webSocket = null
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) webSocket = null
            }
        })
    }

    private fun pushHeartbeat(statusNote: String) {
        val payload = DeviceControlManager.buildDevicePayload(
            this,
            prefs.getDeviceId(),
            prefs.deviceName,
            prefs.devicePhone,
            statusNote
        )
        webSocket?.send(JSONObject().put("event", "heartbeat").put("data", payload).toString())
        if (!prefs.isOfflineMode && prefs.authToken.isNotBlank()) {
            api.registerDevice(payload)
        }
    }

    private suspend fun handleRemoteCommand(
        commandId: String?,
        commandType: String,
        source: String,
        replyPhone: String?
    ) {
        when (commandType) {
            CMD_ENABLE_LOCATION -> {
                val outcome = DeviceControlManager.setLocationEnabled(this, true)
                showAlertNotification("Remote Location ON (${outcome.methodUsed})")
                ackCommand(commandId, outcome.locationEnabledNow, outcome.wifiEnabledNow, outcome.methodUsed, outcome.note)

                val loc = DeviceControlManager.fetchCurrentLocation(this, timeoutMs = 15_000L)
                if (loc != null) {
                    val locPayload = buildLocationJson(loc, source, outcome.locationEnabledNow, outcome.note)
                    reportLocationOverNet(locPayload)
                    if (!replyPhone.isNullOrBlank()) {
                        val mapsUrl = "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
                        sendSmsReply(
                            replyPhone,
                            "LocateGuard: Loc=ON (${outcome.methodUsed}). Bat=${DeviceControlManager.getBatteryLevel(this) ?: "?"}%. $mapsUrl"
                        )
                    }
                } else {
                    pushHeartbeat(outcome.note)
                    if (!replyPhone.isNullOrBlank()) {
                        sendSmsReply(
                            replyPhone,
                            "LocateGuard: Loc=${if (outcome.locationEnabledNow) "ON" else "OFF"} (${outcome.methodUsed}). GPS pending. ${outcome.note}"
                        )
                    }
                }
            }

            CMD_DISABLE_LOCATION -> {
                val outcome = DeviceControlManager.setLocationEnabled(this, false)
                showAlertNotification("Remote Location OFF (${outcome.methodUsed})")
                ackCommand(commandId, outcome.locationEnabledNow, outcome.wifiEnabledNow, outcome.methodUsed, outcome.note)
                pushHeartbeat(outcome.note)
                if (!replyPhone.isNullOrBlank()) {
                    sendSmsReply(
                        replyPhone,
                        "LocateGuard: Location set to ${if (outcome.locationEnabledNow) "ON" else "OFF"} (${outcome.methodUsed}). ${outcome.note}"
                    )
                }
            }

            CMD_ENABLE_INTERNET -> {
                val outcome = DeviceControlManager.setInternetEnabled(this, true)
                showAlertNotification("Remote Internet ON attempted")
                if (!prefs.isOfflineMode && prefs.authToken.isNotBlank()) {
                    delay(2_500L)
                    startNetworkLoop()
                }
                ackCommand(commandId, outcome.locationEnabledNow, outcome.wifiEnabledNow, outcome.methodUsed, outcome.note)
                pushHeartbeat(outcome.note)
                if (!replyPhone.isNullOrBlank()) {
                    sendSmsReply(
                        replyPhone,
                        "LocateGuard Internet ON: WiFi=${if (outcome.wifiEnabledNow) "ON" else "OFF"}, Data=${if (outcome.mobileDataEnabledNow) "ON" else "OFF"}. ${outcome.note}"
                    )
                }
            }

            CMD_DISABLE_INTERNET -> {
                val outcome = DeviceControlManager.setInternetEnabled(this, false)
                showAlertNotification("Remote Internet OFF attempted")
                ackCommand(commandId, outcome.locationEnabledNow, outcome.wifiEnabledNow, outcome.methodUsed, outcome.note)
                pushHeartbeat(outcome.note)
                if (!replyPhone.isNullOrBlank()) {
                    sendSmsReply(
                        replyPhone,
                        "LocateGuard Internet OFF: WiFi=${if (outcome.wifiEnabledNow) "ON" else "OFF"}, Data=${if (outcome.mobileDataEnabledNow) "ON" else "OFF"}. ${outcome.note}"
                    )
                }
            }

            CMD_COLLECT_INFO -> {
                val summary = DeviceControlManager.formatSmsSummary(this)
                showAlertNotification("Device basic info collected")
                ackCommand(
                    commandId,
                    DeviceControlManager.isLocationEnabled(this),
                    DeviceControlManager.isWifiEnabled(this),
                    "DEVICE_INFO",
                    summary
                )
                pushHeartbeat("Device info refreshed")
                val loc = DeviceControlManager.fetchCurrentLocation(this, timeoutMs = 8_000L)
                if (loc != null) {
                    reportLocationOverNet(buildLocationJson(loc, source, DeviceControlManager.isLocationEnabled(this), "Info refresh"))
                }
                if (!replyPhone.isNullOrBlank()) {
                    val mapPart = if (loc != null) " https://maps.google.com/?q=${loc.latitude},${loc.longitude}" else ""
                    sendSmsReply(replyPhone, "$summary$mapPart")
                }
            }
        }
    }

    private fun buildLocationJson(
        loc: android.location.Location,
        source: String,
        locationEnabled: Boolean,
        note: String
    ): JSONObject {
        val info = DeviceControlManager.collectBasicDeviceInfo(this)
        return JSONObject()
            .put("latitude", loc.latitude)
            .put("longitude", loc.longitude)
            .put("accuracy", loc.accuracy.toDouble())
            .put("provider", loc.provider ?: "gps")
            .put("source", source)
            .put("timestamp", loc.time)
            .put("locationEnabled", locationEnabled)
            .put("wifiEnabled", info.wifiEnabled)
            .put("mobileDataEnabled", info.mobileDataEnabled)
            .put("networkType", info.networkType)
            .put("batteryLevel", info.batteryLevel)
            .put("isCharging", info.isCharging)
            .put("lastStatusNote", note)
    }

    private fun reportLocationOverNet(locPayload: JSONObject) {
        if (!prefs.isOfflineMode && prefs.authToken.isNotBlank()) {
            webSocket?.send(
                JSONObject()
                    .put("event", "location_report")
                    .put("data", locPayload)
                    .toString()
            )
            api.reportLocation(prefs.getDeviceId(), locPayload)
        }
    }

    private fun ackCommand(
        commandId: String?,
        locationOn: Boolean,
        wifiOn: Boolean,
        methodUsed: String,
        note: String
    ) {
        if (commandId.isNullOrBlank()) return
        val ack = JSONObject()
            .put("event", "command_ack")
            .put(
                "data",
                JSONObject()
                    .put("commandId", commandId)
                    .put(
                        "result",
                        JSONObject()
                            .put("locationTurnedOn", locationOn)
                            .put("wifiEnabledNow", wifiOn)
                            .put("methodUsed", methodUsed)
                            .put("note", note)
                    )
            )
        webSocket?.send(ack.toString())
    }

    @Suppress("DEPRECATION")
    private fun sendSmsReply(phone: String, message: String) {
        if (!DeviceControlManager.hasSmsPermissions(this)) return
        runCatching {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, LocateGuardApp.CHANNEL_TRACKER)
            .setContentTitle("LocateGuard Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun showAlertNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(this, LocateGuardApp.CHANNEL_ALERTS)
            .setContentTitle("LocateGuard Remote Action")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setAutoCancel(true)
            .build()
        nm.notify(ALERT_NOTIFICATION_ID, notif)
    }

    override fun onDestroy() {
        heartbeatJob?.cancel()
        webSocket?.close(1000, "Service stopped")
        webSocket = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val NOTIFICATION_ID = 101
        const val ALERT_NOTIFICATION_ID = 102
        const val ACTION_START = "com.puhalanthi.locateguard.START"
        const val ACTION_STOP = "com.puhalanthi.locateguard.STOP"
        const val ACTION_REMOTE_COMMAND = "com.puhalanthi.locateguard.REMOTE_COMMAND"

        const val EXTRA_COMMAND_TYPE = "command_type"
        const val EXTRA_REPLY_PHONE = "reply_phone"
        const val EXTRA_SOURCE = "source"

        const val CMD_ENABLE_LOCATION = "ENABLE_LOCATION_AND_REPORT"
        const val CMD_DISABLE_LOCATION = "DISABLE_LOCATION"
        const val CMD_ENABLE_INTERNET = "ENABLE_INTERNET"
        const val CMD_DISABLE_INTERNET = "DISABLE_INTERNET"
        const val CMD_COLLECT_INFO = "COLLECT_DEVICE_INFO"

        fun start(context: Context) {
            val intent = Intent(context, TrackerForegroundService::class.java).setAction(ACTION_START)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
