package com.puhalanthi.locateguard.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ApiClient(private val prefs: PrefsManager) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun login(serverUrl: String, username: String, password: String): Result<LoginResult> {
        return runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val payload = JSONObject()
                .put("username", username)
                .put("password", password)
                .toString()

            val req = Request.Builder()
                .url("$base/api/auth/login")
                .post(payload.toRequestBody(jsonMedia))
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val obj = JSONObject(raw.ifBlank { "{}" })
                if (!res.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Login failed (${res.code})"))
                }
                val adminObj = obj.optJSONObject("admin")
                LoginResult(
                    token = obj.getString("token"),
                    username = adminObj?.optString("username", "admin") ?: "admin",
                    smsPin = obj.optString("smsPin", "")
                )
            }
        }
    }

    fun registerDevice(payload: JSONObject): Result<Unit> {
        return runCatching {
            val req = Request.Builder()
                .url("${prefs.serverUrl}/api/devices/register")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()

            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IllegalStateException("Register failed (${res.code})")
                }
            }
        }
    }

    fun fetchDevices(): Result<List<DeviceInfo>> {
        return runCatching {
            val req = Request.Builder()
                .url("${prefs.serverUrl}/api/devices")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .get()
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val obj = JSONObject(raw.ifBlank { "{}" })
                if (!res.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Fetch failed (${res.code})"))
                }
                val arr = obj.optJSONArray("devices") ?: return@use emptyList()
                val out = mutableListOf<DeviceInfo>()
                for (i in 0 until arr.length()) {
                    val d = arr.getJSONObject(i)
                    val locObj = d.optJSONObject("lastLocation")
                    val loc = if (locObj != null) {
                        LocationReport(
                            latitude = locObj.getDouble("latitude"),
                            longitude = locObj.getDouble("longitude"),
                            accuracy = if (locObj.isNull("accuracy")) null else locObj.optDouble("accuracy"),
                            provider = locObj.optString("provider", "gps"),
                            source = locObj.optString("source", "internet"),
                            timestamp = locObj.optLong("timestamp", 0L),
                            mapsUrl = locObj.optString("mapsUrl", "")
                        )
                    } else null

                    out.add(
                        DeviceInfo(
                            deviceId = d.getString("deviceId"),
                            name = d.optString("name", "Android Device"),
                            model = d.optString("model", "Unknown"),
                            phoneNumber = d.optString("phoneNumber", ""),
                            androidVersion = d.optString("androidVersion", "Unknown"),
                            sdkInt = if (d.isNull("sdkInt")) null else d.optInt("sdkInt"),
                            carrier = d.optString("carrier", "Unknown"),
                            networkType = d.optString("networkType", "NONE"),
                            online = d.optBoolean("online", false),
                            locationEnabled = d.optBoolean("locationEnabled", false),
                            wifiEnabled = d.optBoolean("wifiEnabled", false),
                            mobileDataEnabled = d.optBoolean("mobileDataEnabled", false),
                            hasDeviceOwner = d.optBoolean("hasDeviceOwner", false),
                            hasWriteSecureSettings = d.optBoolean("hasWriteSecureSettings", false),
                            batteryLevel = if (d.isNull("batteryLevel")) null else d.optInt("batteryLevel"),
                            isCharging = d.optBoolean("isCharging", false),
                            storageFreeGb = if (d.isNull("storageFreeGb")) null else d.optDouble("storageFreeGb"),
                            storageTotalGb = if (d.isNull("storageTotalGb")) null else d.optDouble("storageTotalGb"),
                            ramFreeMb = if (d.isNull("ramFreeMb")) null else d.optLong("ramFreeMb"),
                            ramTotalMb = if (d.isNull("ramTotalMb")) null else d.optLong("ramTotalMb"),
                            lastStatusNote = d.optString("lastStatusNote", ""),
                            lastSeen = d.optLong("lastSeen", 0L),
                            smsLocateCommand = d.optString("smsLocateCommand", "LG LOC ON ${prefs.smsPin}"),
                            lastLocation = loc
                        )
                    )
                }
                out
            }
        }
    }

    fun sendDeviceCommand(deviceId: String, type: String): Result<LocateResult> {
        return runCatching {
            val encodedId = URLEncoder.encode(deviceId, "UTF-8")
            val body = JSONObject().put("type", type).toString()
            val req = Request.Builder()
                .url("${prefs.serverUrl}/api/devices/$encodedId/command")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .post(body.toRequestBody(jsonMedia))
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                val obj = JSONObject(raw.ifBlank { "{}" })
                if (!res.isSuccessful) {
                    throw IllegalStateException(obj.optString("error", "Command failed (${res.code})"))
                }
                val cmd = obj.getJSONObject("command")
                LocateResult(
                    commandId = cmd.getString("commandId"),
                    deliveredViaWs = obj.optBoolean("deliveredViaWs", false),
                    smsFallbackCommand = obj.optString("smsFallbackCommand", "LG LOCATE ${prefs.smsPin}"),
                    targetPhoneNumber = if (obj.isNull("targetPhoneNumber")) null else obj.optString("targetPhoneNumber")
                )
            }
        }
    }

    fun sendLocateCommand(deviceId: String): Result<LocateResult> {
        return sendDeviceCommand(deviceId, "ENABLE_LOCATION_AND_REPORT")
    }

    fun reportLocation(deviceId: String, payload: JSONObject): Result<Unit> {
        return runCatching {
            val encodedId = URLEncoder.encode(deviceId, "UTF-8")
            val req = Request.Builder()
                .url("${prefs.serverUrl}/api/devices/$encodedId/location")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IllegalStateException("Report failed (${res.code})")
                }
            }
        }
    }

    fun openWebSocket(role: String, deviceId: String?, listener: WebSocketListener): WebSocket {
        val baseWs = prefs.serverUrl
            .replaceFirst("^https://".toRegex(), "wss://")
            .replaceFirst("^http://".toRegex(), "ws://")
        val tokenEnc = URLEncoder.encode(prefs.authToken, "UTF-8")
        val devParam = if (!deviceId.isNullOrBlank()) {
            "&deviceId=${URLEncoder.encode(deviceId, "UTF-8")}"
        } else ""
        val req = Request.Builder()
            .url("$baseWs/ws?role=$role&token=$tokenEnc$devParam")
            .build()
        return client.newWebSocket(req, listener)
    }
}
