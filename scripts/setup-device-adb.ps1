param(
    [ValidateSet("secure-settings", "device-owner", "both")]
    [string]$Mode = "both",
    [string]$AdbPath = ""
)

if (-not $AdbPath) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) {
        $AdbPath = $cmd.Source
    } elseif (Test-Path "E:\platform-tools\adb.exe") {
        $AdbPath = "E:\platform-tools\adb.exe"
    } else {
        Write-Error "adb.exe not found in PATH or E:\platform-tools\adb.exe"
        exit 1
    }
}

$Package = "com.puhalanthi.locateguard"
$AdminReceiver = "$Package/.control.GuardDeviceAdminReceiver"

Write-Host "Using ADB: $AdbPath" -ForegroundColor Cyan
& $AdbPath devices

Write-Host "`nGranting runtime Location, SMS, and Phone State permissions..." -ForegroundColor Cyan
& $AdbPath shell pm grant $Package android.permission.ACCESS_FINE_LOCATION
& $AdbPath shell pm grant $Package android.permission.ACCESS_COARSE_LOCATION
& $AdbPath shell pm grant $Package android.permission.ACCESS_BACKGROUND_LOCATION
& $AdbPath shell pm grant $Package android.permission.RECEIVE_SMS
& $AdbPath shell pm grant $Package android.permission.SEND_SMS
& $AdbPath shell pm grant $Package android.permission.READ_SMS
& $AdbPath shell pm grant $Package android.permission.READ_PHONE_STATE

if ($Mode -eq "secure-settings" -or $Mode -eq "both") {
    Write-Host "`nGranting WRITE_SECURE_SETTINGS..." -ForegroundColor Cyan
    & $AdbPath shell pm grant $Package android.permission.WRITE_SECURE_SETTINGS
}

if ($Mode -eq "device-owner" -or $Mode -eq "both") {
    Write-Host "`nSetting LocateGuard as Device Owner (Android 9-15+ Location ON/OFF & Wi-Fi ON/OFF)..." -ForegroundColor Yellow
    & $AdbPath shell dpm set-device-owner $AdminReceiver
}

Write-Host "`nDone! Open LocateGuard on your phone to verify permissions show GRANTED." -ForegroundColor Green
