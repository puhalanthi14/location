package com.puhalanthi.locateguard.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SmsManager
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.puhalanthi.locateguard.R
import com.puhalanthi.locateguard.control.DeviceControlManager
import com.puhalanthi.locateguard.data.ApiClient
import com.puhalanthi.locateguard.data.DeviceInfo
import com.puhalanthi.locateguard.data.PrefsManager
import com.puhalanthi.locateguard.databinding.ActivityMainBinding
import com.puhalanthi.locateguard.service.TrackerForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager
    private lateinit var api: ApiClient
    private lateinit var adapter: DeviceAdapter
    private var controllerWs: WebSocket? = null
    private val uiJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + uiJob)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionSummary()
        requestBackgroundLocationIfNeeded()
    }

    private val bgLocLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionSummary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        if (!prefs.isLoggedIn) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(prefs)

        binding.tvHeaderMode.text = if (prefs.isOfflineMode) {
            "Offline SMS Mode"
        } else {
            prefs.serverUrl
        }

        setupProtectPanel()
        setupFindPanel()
        setupTabs()

        binding.btnLogout.setOnClickListener {
            stopService(Intent(this, TrackerForegroundService::class.java))
            prefs.logout()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionSummary()
    }

    private fun setupTabs() {
        binding.btnTabProtect.setOnClickListener {
            binding.panelProtect.visibility = View.VISIBLE
            binding.panelFind.visibility = View.GONE
            styleTabSelection(protectSelected = true)
            closeControllerWs()
        }

        binding.btnTabFind.setOnClickListener {
            binding.panelProtect.visibility = View.GONE
            binding.panelFind.visibility = View.VISIBLE
            styleTabSelection(protectSelected = false)
            if (!prefs.isOfflineMode) {
                loadDevices()
                openControllerWs()
            } else {
                binding.tvFindStatus.text = "Offline/SMS mode active. Use Emergency SMS Controls above."
            }
        }
    }

    private fun styleTabSelection(protectSelected: Boolean) {
        val activeBg = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary_cyan))
        val transparentBg = ColorStateList.valueOf(Color.TRANSPARENT)
        val white = ContextCompat.getColor(this, R.color.text_primary)
        val muted = ContextCompat.getColor(this, R.color.text_secondary)

        if (protectSelected) {
            binding.btnTabProtect.backgroundTintList = activeBg
            binding.btnTabProtect.setTextColor(white)
            binding.btnTabProtect.iconTint = ColorStateList.valueOf(white)

            binding.btnTabFind.backgroundTintList = transparentBg
            binding.btnTabFind.setTextColor(muted)
            binding.btnTabFind.iconTint = ColorStateList.valueOf(muted)
        } else {
            binding.btnTabFind.backgroundTintList = activeBg
            binding.btnTabFind.setTextColor(white)
            binding.btnTabFind.iconTint = ColorStateList.valueOf(white)

            binding.btnTabProtect.backgroundTintList = transparentBg
            binding.btnTabProtect.setTextColor(muted)
            binding.btnTabProtect.iconTint = ColorStateList.valueOf(muted)
        }
    }

    private fun setupProtectPanel() {
        binding.etDeviceName.setText(prefs.deviceName)
        binding.etDevicePhone.setText(prefs.devicePhone)
        binding.etSmsPin.setText(prefs.smsPin)
        refreshSmsPreview()

        binding.btnGrantPermissions.setOnClickListener {
            requestAllPermissions()
            requestBatteryOptimizationExemption()
        }

        binding.btnStartProtection.setOnClickListener {
            saveDeviceFields()
            if (prefs.smsPin.isNotBlank()) {
                binding.etTargetSmsPin.setText(prefs.smsPin)
            }
            TrackerForegroundService.start(this)
            refreshSmsPreview()
            val pinStatus = if (prefs.smsPin.isNotBlank()) "PIN: ${prefs.smsPin}" else "Set an SMS PIN to enable SMS triggers"
            binding.tvProtectLog.text = "Protection ACTIVE. $pinStatus"
            updatePermissionSummary()
        }

        binding.btnStopProtection.setOnClickListener {
            val stopIntent = Intent(this, TrackerForegroundService::class.java)
                .setAction(TrackerForegroundService.ACTION_STOP)
            startService(stopIntent)
            binding.tvProtectLog.text = "Protection service stopped."
            updatePermissionSummary()
        }

        binding.btnTestForceLocation.setOnClickListener {
            val out = DeviceControlManager.setLocationEnabled(this, true)
            binding.tvProtectLog.text = "Loc=${if (out.locationEnabledNow) "ON" else "OFF"} (${out.methodUsed}) | ${out.note}"
            updatePermissionSummary()
        }

        binding.btnTestLocationOff.setOnClickListener {
            val out = DeviceControlManager.setLocationEnabled(this, false)
            binding.tvProtectLog.text = "Loc=${if (out.locationEnabledNow) "ON" else "OFF"} (${out.methodUsed}) | ${out.note}"
            updatePermissionSummary()
        }

        binding.btnTestNetOn.setOnClickListener {
            val out = DeviceControlManager.setInternetEnabled(this, true)
            binding.tvProtectLog.text = "WiFi=${if (out.wifiEnabledNow) "ON" else "OFF"} | Data=${if (out.mobileDataEnabledNow) "ON" else "OFF"} | ${out.note}"
            updatePermissionSummary()
        }

        binding.btnTestNetOff.setOnClickListener {
            val out = DeviceControlManager.setInternetEnabled(this, false)
            binding.tvProtectLog.text = "WiFi=${if (out.wifiEnabledNow) "ON" else "OFF"} | Data=${if (out.mobileDataEnabledNow) "ON" else "OFF"} | ${out.note}"
            updatePermissionSummary()
        }
    }

    private fun refreshSmsPreview() {
        val pin = prefs.smsPin.ifBlank { "<YOUR_PIN>" }
        binding.tvSmsPreview.text =
            "SMS Triggers:\nLG LOC ON $pin | LG LOC OFF $pin\nLG NET ON $pin | LG NET OFF $pin | LG INFO $pin"
    }

    private fun setupFindPanel() {
        if (prefs.smsPin.isNotBlank()) {
            binding.etTargetSmsPin.setText(prefs.smsPin)
        }
        adapter = DeviceAdapter(
            onCommandNet = { d, type -> sendNetCommand(d, type) },
            onLocateSms = { d ->
                if (d.phoneNumber.isBlank()) {
                    Toast.makeText(this, "No SIM number saved; enter phone above", Toast.LENGTH_SHORT).show()
                } else {
                    val pin = binding.etTargetSmsPin.text.toString().trim().ifBlank { prefs.smsPin }
                    if (pin.isBlank()) {
                        Toast.makeText(this, "Enter the Secret SMS PIN above", Toast.LENGTH_SHORT).show()
                    } else {
                        sendSmsCommand(d.phoneNumber, "LG LOC ON $pin")
                    }
                }
            },
            onOpenMap = { d ->
                val url = d.lastLocation?.mapsUrl ?: return@DeviceAdapter
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        )

        binding.rvDevices.layoutManager = LinearLayoutManager(this)
        binding.rvDevices.adapter = adapter

        binding.btnRefreshDevices.setOnClickListener { loadDevices() }

        binding.btnSendDirectSms.setOnClickListener {
            sendSmsFromInput("LG LOC ON")
        }
        binding.btnSendSmsLocOff.setOnClickListener {
            sendSmsFromInput("LG LOC OFF")
        }
        binding.btnSendSmsNetOn.setOnClickListener {
            sendSmsFromInput("LG NET ON")
        }
        binding.btnSendSmsNetOff.setOnClickListener {
            sendSmsFromInput("LG NET OFF")
        }
        binding.btnSendSmsInfo.setOnClickListener {
            sendSmsFromInput("LG INFO")
        }
    }

    private fun sendSmsFromInput(prefix: String) {
        val phone = binding.etTargetPhoneSms.text.toString().trim()
        val pin = binding.etTargetSmsPin.text.toString().trim().ifBlank { prefs.smsPin }
        if (phone.isBlank()) {
            Toast.makeText(this, "Enter the lost phone's SIM number", Toast.LENGTH_SHORT).show()
            return
        }
        if (pin.isBlank()) {
            Toast.makeText(this, "Enter the Secret SMS PIN", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.smsPin = pin
        sendSmsCommand(phone, "$prefix $pin")
    }

    private fun saveDeviceFields() {
        val name = binding.etDeviceName.text.toString().trim()
        if (name.isNotBlank()) prefs.deviceName = name
        prefs.devicePhone = binding.etDevicePhone.text.toString().trim()
        val pin = binding.etSmsPin.text.toString().trim()
        if (pin.isNotBlank()) prefs.smsPin = pin
    }

    private fun stylePill(pill: TextView, ok: Boolean, okText: String, failText: String) {
        pill.text = if (ok) okText else failText
        pill.setBackgroundResource(if (ok) R.drawable.bg_pill_green else R.drawable.bg_pill_red)
        pill.setTextColor(
            ContextCompat.getColor(this, if (ok) R.color.status_green else R.color.status_red)
        )
    }

    private fun updatePermissionSummary() {
        val locOk = DeviceControlManager.hasLocationPermission(this)
        val smsOk = DeviceControlManager.hasSmsPermissions(this)
        val secureOk = DeviceControlManager.hasWriteSecureSettings(this)
        val ownerOk = DeviceControlManager.isDeviceOwner(this)
        val info = DeviceControlManager.collectBasicDeviceInfo(this)

        stylePill(binding.pillPermLocation, locOk, "GRANTED", "MISSING")
        stylePill(binding.pillPermSms, smsOk, "GRANTED", "MISSING")
        stylePill(
            binding.pillPermSecure,
            secureOk || ownerOk,
            if (ownerOk) "OWNER" else "ADB OK",
            "NEEDS ADB"
        )
        stylePill(binding.pillGpsState, info.locationEnabled, "ON", "OFF")
        stylePill(
            binding.pillNetState,
            info.wifiEnabled || info.mobileDataEnabled,
            "${if (info.wifiEnabled) "WiFi" else ""}${if (info.wifiEnabled && info.mobileDataEnabled) "+" else ""}${if (info.mobileDataEnabled) "Data" else ""}".ifBlank { "ON" },
            "ALL OFF"
        )

        val chg = if (info.isCharging) " (Charging)" else ""
        binding.tvBasicDeviceDetails.text = buildString {
            append("Model    : ${info.model}\n")
            append("OS       : Android ${info.androidVersion} (API ${info.sdkInt})\n")
            append("Battery  : ${info.batteryLevel ?: "?"}%$chg\n")
            append("Carrier  : ${info.carrier} | Net: ${info.networkType}\n")
            append("RAM      : ${info.ramFreeMb} MB free / ${info.ramTotalMb} MB\n")
            append("Storage  : ${info.storageFreeGb} GB free / ${info.storageTotalGb} GB")
        }

        if (prefs.protectionEnabled) {
            binding.tvProtectionBadge.text = "ACTIVE"
            binding.tvProtectionBadge.setBackgroundResource(R.drawable.bg_pill_green)
            binding.tvProtectionBadge.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            binding.tvProtectionBadge.text = "STANDBY"
            binding.tvProtectionBadge.setBackgroundResource(R.drawable.bg_pill_amber)
            binding.tvProtectionBadge.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted && DeviceControlManager.hasLocationPermission(this)) {
                bgLocLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        }
    }

    private fun loadDevices() {
        if (prefs.isOfflineMode) return
        binding.tvFindStatus.text = "Syncing protected devices..."
        scope.launch {
            val res = withContext(Dispatchers.IO) { api.fetchDevices() }
            res.onSuccess { list ->
                adapter.submitList(list)
                binding.tvFindStatus.text = "Showing ${list.size} protected device(s)"
            }.onFailure { err ->
                binding.tvFindStatus.text = "Sync failed: ${err.message}"
            }
        }
    }

    private fun sendNetCommand(device: DeviceInfo, type: String) {
        scope.launch {
            binding.tvFindStatus.text = "Sending $type to ${device.name}..."
            val res = withContext(Dispatchers.IO) { api.sendDeviceCommand(device.deviceId, type) }
            res.onSuccess { out ->
                binding.tvFindStatus.text = if (out.deliveredViaWs) {
                    "$type delivered live to ${device.name}!"
                } else {
                    "Device offline. Queued! Or send SMS: ${out.smsFallbackCommand}"
                }
            }.onFailure { err ->
                binding.tvFindStatus.text = "Error: ${err.message}"
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun sendSmsCommand(phone: String, cmd: String) {
        if (!DeviceControlManager.hasSmsPermissions(this)) {
            requestAllPermissions()
            Toast.makeText(this, "Grant SMS permission and tap again", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            }
            smsManager.sendTextMessage(phone, null, cmd, null, null)
            binding.tvFindStatus.text = "SMS '$cmd' sent to $phone! Check SMS inbox for reply."
            Toast.makeText(this, "SMS sent: $cmd", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(this, "SMS send failed: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openControllerWs() {
        if (controllerWs != null || prefs.isOfflineMode || prefs.authToken.isBlank()) return
        controllerWs = api.openWebSocket("controller", null, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runOnUiThread { loadDevices() }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (controllerWs === webSocket) controllerWs = null
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (controllerWs === webSocket) controllerWs = null
            }
        })
    }

    private fun closeControllerWs() {
        controllerWs?.close(1000, "Tab switched")
        controllerWs = null
    }

    override fun onDestroy() {
        closeControllerWs()
        uiJob.cancel()
        super.onDestroy()
    }
}
