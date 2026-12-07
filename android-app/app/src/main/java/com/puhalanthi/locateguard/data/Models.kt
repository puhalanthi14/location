package com.puhalanthi.locateguard.data

data class LocationReport(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Double?,
    val provider: String,
    val source: String,
    val timestamp: Long,
    val mapsUrl: String
)

data class DeviceInfo(
    val deviceId: String,
    val name: String,
    val model: String,
    val phoneNumber: String,
    val androidVersion: String,
    val sdkInt: Int?,
    val carrier: String,
    val networkType: String,
    val online: Boolean,
    val locationEnabled: Boolean,
    val wifiEnabled: Boolean,
    val mobileDataEnabled: Boolean,
    val hasDeviceOwner: Boolean,
    val hasWriteSecureSettings: Boolean,
    val batteryLevel: Int?,
    val isCharging: Boolean,
    val storageFreeGb: Double?,
    val storageTotalGb: Double?,
    val ramFreeMb: Long?,
    val ramTotalMb: Long?,
    val lastStatusNote: String,
    val lastSeen: Long,
    val smsLocateCommand: String,
    val lastLocation: LocationReport?
)

data class LoginResult(
    val token: String,
    val username: String,
    val smsPin: String
)

data class LocateResult(
    val commandId: String,
    val deliveredViaWs: Boolean,
    val smsFallbackCommand: String,
    val targetPhoneNumber: String?
)
