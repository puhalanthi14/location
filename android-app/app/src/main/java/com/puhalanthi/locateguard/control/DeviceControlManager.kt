package com.puhalanthi.locateguard.control

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class ControlOutcome(
    val locationEnabledNow: Boolean,
    val wifiEnabledNow: Boolean,
    val mobileDataEnabledNow: Boolean,
    val methodUsed: String,
    val note: String
)

data class BasicDeviceDetails(
    val model: String,
    val androidVersion: String,
    val sdkInt: Int,
    val carrier: String,
    val networkType: String,
    val locationEnabled: Boolean,
    val wifiEnabled: Boolean,
    val mobileDataEnabled: Boolean,
    val hasDeviceOwner: Boolean,
    val hasWriteSecureSettings: Boolean,
    val batteryLevel: Int?,
    val isCharging: Boolean,
    val storageFreeGb: Double,
    val storageTotalGb: Double,
    val ramFreeMb: Long,
    val ramTotalMb: Long
)

object DeviceControlManager {

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasSmsPermissions(context: Context): Boolean {
        val recv = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val send = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        return recv && send
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    fun isWifiEnabled(context: Context): Boolean {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return false
        return wm.isWifiEnabled
    }

    @SuppressLint("MissingPermission")
    fun isMobileDataEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null) {
                val readPhoneOk = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_PHONE_STATE
                ) == PackageManager.PERMISSION_GRANTED
                if (readPhoneOk) {
                    runCatching { return tm.isDataEnabled }
                }
            }
        }
        return runCatching {
            Settings.Global.getInt(context.contentResolver, "mobile_data", 0) == 1
        }.getOrDefault(false)
    }

    fun getNetworkType(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "NONE"
        val net = cm.activeNetwork ?: return "NONE"
        val caps = cm.getNetworkCapabilities(net) ?: return "NONE"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "OTHER"
        }
    }

    fun getCarrierName(context: Context): String {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return "Unknown"
        return tm.networkOperatorName?.takeIf { it.isNotBlank() } ?: "No SIM / Unknown"
    }

    fun getBatteryInfo(context: Context): Pair<Int?, Boolean> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pctProp = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val pct = when {
            pctProp != null && pctProp in 0..100 -> pctProp
            level >= 0 && scale > 0 -> (level * 100) / scale
            else -> null
        }
        return pct to charging
    }

    fun getBatteryLevel(context: Context): Int? = getBatteryInfo(context).first

    fun collectBasicDeviceInfo(context: Context): BasicDeviceDetails {
        val (batPct, charging) = getBatteryInfo(context)

        val stat = StatFs(Environment.getDataDirectory().path)
        val totalBytes = stat.blockCountLong * stat.blockSizeLong
        val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
        val totalGb = ((totalBytes / (1024.0 * 1024.0 * 1024.0)) * 10.0).roundToInt() / 10.0
        val freeGb = ((freeBytes / (1024.0 * 1024.0 * 1024.0)) * 10.0).roundToInt() / 10.0

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val freeRamMb = memInfo.availMem / (1024L * 1024L)

        return BasicDeviceDetails(
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            carrier = getCarrierName(context),
            networkType = getNetworkType(context),
            locationEnabled = isLocationEnabled(context),
            wifiEnabled = isWifiEnabled(context),
            mobileDataEnabled = isMobileDataEnabled(context),
            hasDeviceOwner = isDeviceOwner(context),
            hasWriteSecureSettings = hasWriteSecureSettings(context),
            batteryLevel = batPct,
            isCharging = charging,
            storageFreeGb = freeGb,
            storageTotalGb = totalGb,
            ramFreeMb = freeRamMb,
            ramTotalMb = totalRamMb
        )
    }

    @Suppress("DEPRECATION")
    fun setLocationEnabled(context: Context, enabled: Boolean): ControlOutcome {
        var methodUsed = "NONE"
        var note = ""

        // 1. Official Device Owner API for Android 9+ (API 28 through Android 15+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isDeviceOwner(context)) {
            try {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                val admin = ComponentName(context, GuardDeviceAdminReceiver::class.java)
                dpm.setLocationEnabled(admin, enabled)
                methodUsed = "DEVICE_OWNER"
                note = "Location set to ${if (enabled) "ON" else "OFF"} via DevicePolicyManager"
            } catch (e: Exception) {
                note = "DeviceOwner error: ${e.message}"
            }
        }

        // 2. ADB-granted WRITE_SECURE_SETTINGS fallback
        if (isLocationEnabled(context) != enabled && hasWriteSecureSettings(context)) {
            try {
                val mode = if (enabled) {
                    Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
                } else {
                    Settings.Secure.LOCATION_MODE_OFF
                }
                Settings.Secure.putInt(context.contentResolver, Settings.Secure.LOCATION_MODE, mode)
                methodUsed = "WRITE_SECURE_SETTINGS"
                note = "Location set to ${if (enabled) "ON" else "OFF"} via Settings.Secure"
            } catch (e: Exception) {
                note = "WRITE_SECURE_SETTINGS failed: ${e.message}"
            }
        }

        if (isLocationEnabled(context) != enabled && methodUsed == "NONE") {
            note = "Needs Device Owner or ADB WRITE_SECURE_SETTINGS permission"
        }

        return ControlOutcome(
            locationEnabledNow = isLocationEnabled(context),
            wifiEnabledNow = isWifiEnabled(context),
            mobileDataEnabledNow = isMobileDataEnabled(context),
            methodUsed = methodUsed,
            note = note
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun setInternetEnabled(context: Context, enabled: Boolean): ControlOutcome {
        val notes = mutableListOf<String>()
        var methodUsed = "NONE"

        // 1. Wi-Fi ON / OFF (Works on Android 9, and for Device Owner on Android 10–15+)
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                val ok = wm.setWifiEnabled(enabled)
                if (ok) {
                    methodUsed = if (isDeviceOwner(context)) "DEVICE_OWNER_WIFI" else "WIFI_API"
                    notes.add("Wi-Fi=${if (enabled) "ON" else "OFF"}")
                } else {
                    notes.add("Wi-Fi toggle blocked by Android 10+ (requires Device Owner)")
                }
            }
        } catch (e: SecurityException) {
            notes.add("Wi-Fi restricted: ${e.message}")
        } catch (e: Exception) {
            notes.add("Wi-Fi error: ${e.message}")
        }

        // 2. Mobile Data ON / OFF attempt (Requires system/carrier MODIFY_PHONE_STATE on stock Android)
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                tm.setDataEnabledForReason(TelephonyManager.DATA_ENABLED_REASON_USER, enabled)
                methodUsed = "$methodUsed+MOBILE_DATA"
                notes.add("Data=${if (enabled) "ON" else "OFF"}")
            } else if (tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                tm.setDataEnabled(enabled)
                methodUsed = "$methodUsed+MOBILE_DATA"
                notes.add("Data=${if (enabled) "ON" else "OFF"}")
            }
        } catch (_: SecurityException) {
            notes.add("Mobile Data toggle blocked on non-system app by Android OS (SMS remains active)")
        } catch (e: Exception) {
            notes.add("Data error: ${e.message}")
        }

        return ControlOutcome(
            locationEnabledNow = isLocationEnabled(context),
            wifiEnabledNow = isWifiEnabled(context),
            mobileDataEnabledNow = isMobileDataEnabled(context),
            methodUsed = methodUsed,
            note = notes.joinToString("; ")
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentLocation(context: Context, timeoutMs: Long = 15_000L): Location? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null

        val liveFix = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        lm.removeUpdates(this)
                        if (cont.isActive) cont.resume(location)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }

                try {
                    if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        lm.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            0L,
                            0f,
                            listener,
                            Looper.getMainLooper()
                        )
                    }
                    if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                        lm.requestLocationUpdates(
                            LocationManager.NETWORK_PROVIDER,
                            0L,
                            0f,
                            listener,
                            Looper.getMainLooper()
                        )
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }

                cont.invokeOnCancellation {
                    try {
                        lm.removeUpdates(listener)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        if (liveFix != null) return liveFix

        val candidates = listOfNotNull(
            runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull(),
            runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull(),
            runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        )
        return candidates.maxByOrNull { it.time }
    }

    fun buildDevicePayload(
        context: Context,
        deviceId: String,
        name: String,
        phoneNumber: String,
        statusNote: String = ""
    ): JSONObject {
        val info = collectBasicDeviceInfo(context)
        return JSONObject()
            .put("deviceId", deviceId)
            .put("name", name)
            .put("model", info.model)
            .put("phoneNumber", phoneNumber)
            .put("androidVersion", info.androidVersion)
            .put("sdkInt", info.sdkInt)
            .put("carrier", info.carrier)
            .put("networkType", info.networkType)
            .put("hasDeviceOwner", info.hasDeviceOwner)
            .put("hasWriteSecureSettings", info.hasWriteSecureSettings)
            .put("locationEnabled", info.locationEnabled)
            .put("wifiEnabled", info.wifiEnabled)
            .put("mobileDataEnabled", info.mobileDataEnabled)
            .put("batteryLevel", info.batteryLevel)
            .put("isCharging", info.isCharging)
            .put("storageFreeGb", info.storageFreeGb)
            .put("storageTotalGb", info.storageTotalGb)
            .put("ramFreeMb", info.ramFreeMb)
            .put("ramTotalMb", info.ramTotalMb)
            .put("lastStatusNote", statusNote)
    }

    fun formatSmsSummary(context: Context): String {
        val d = collectBasicDeviceInfo(context)
        val chg = if (d.isCharging) "+" else ""
        return "LocateGuard Info: ${d.model} | Android ${d.androidVersion} (API ${d.sdkInt}) | " +
            "Bat=${d.batteryLevel ?: "?"}%$chg | Carrier=${d.carrier} | Net=${d.networkType} | " +
            "Loc=${if (d.locationEnabled) "ON" else "OFF"} | WiFi=${if (d.wifiEnabled) "ON" else "OFF"} | " +
            "Data=${if (d.mobileDataEnabled) "ON" else "OFF"} | RAM=${d.ramFreeMb}/${d.ramTotalMb}MB | " +
            "Disk=${d.storageFreeGb}/${d.storageTotalGb}GB"
    }
}
