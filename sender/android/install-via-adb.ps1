<#
.SYNOPSIS
    Installs the signed FlickPane release APK on an Android phone over ADB.

.DESCRIPTION
    Installs the signed FlickPane release APK over ADB. Use this when a browser,
    messaging app, or file manager install is refused by Play Protect or blocked by the
    phone's package installer. ADB is a developer install path, not an
    internet-sideloading source, so the app installs as built without disabling Play
    Protect or changing any permission.

    Before running:
      1. On the phone, open Settings > About phone and tap Build number seven times.
      2. Open Settings > System > Developer options and enable USB debugging.
      3. Connect the phone by USB, unlock it, and accept the "Allow USB debugging" prompt.
         On Android 11+ you can instead use Wireless debugging: run "adb pair ip:port",
         then "adb connect ip:port", and pass the ip:port to -Serial.

.PARAMETER Apk
    Path to the APK. Defaults to dist\FlickPane-1.3.1-release.apk, then to the release
    APK produced by Gradle.

.PARAMETER Serial
    Device serial from "adb devices". Required only when more than one device is attached.
#>
[CmdletBinding()]
param(
    [string]$Apk = "",
    [string]$Serial = ""
)

$ErrorActionPreference = "Stop"

function Find-Adb {
    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }

    $candidates = @()
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME "platform-tools\adb.exe") }
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe") }
    if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe") }
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) { return $candidate }
    }
    return $null
}

function Find-DefaultApk {
    if (-not $PSScriptRoot) { return $null }
    $options = @(
        (Join-Path $PSScriptRoot "..\..\dist\FlickPane-1.3.1-release.apk"),
        (Join-Path $PSScriptRoot "app\build\outputs\apk\release\app-release.apk")
    )
    foreach ($option in $options) {
        if (Test-Path -LiteralPath $option -PathType Leaf) {
            return (Resolve-Path -LiteralPath $option).Path
        }
    }
    return $null
}

function Write-DeviceHelp {
    Write-Host ""
    Write-Host "No ready Android device was found. On the phone:"
    Write-Host "  1. Settings > About phone > tap Build number seven times."
    Write-Host "  2. Settings > System > Developer options > enable USB debugging."
    Write-Host "  3. Connect by USB, unlock the phone, and accept 'Allow USB debugging'."
    Write-Host "  4. Run this script again."
    Write-Host ""
    Write-Host "Wireless debugging (Android 11+) also works: run 'adb pair ip:port',"
    Write-Host "then 'adb connect ip:port', then rerun this script with -Serial ip:port."
}

$adb = Find-Adb
if (-not $adb) {
    Write-Host "adb was not found. Install Android SDK Platform-Tools and add it to PATH,"
    Write-Host "or set ANDROID_HOME so platform-tools\adb.exe can be located."
    exit 2
}

if (-not $Apk) { $Apk = Find-DefaultApk }
if (-not $Apk -or -not (Test-Path -LiteralPath $Apk -PathType Leaf)) {
    Write-Host "APK not found. Pass -Apk with the path to FlickPane-1.3.1-release.apk."
    exit 2
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path

& $adb start-server | Out-Null

$deviceLines = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
$devices = @()
foreach ($line in $deviceLines) {
    if ($line -match '^(\S+)\s+(\S+)') {
        $devices += [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2] }
    }
}

$chosen = $null
if ($Serial) {
    $chosen = $devices | Where-Object { $_.Serial -eq $Serial } | Select-Object -First 1
    if (-not $chosen) {
        Write-Host "Device '$Serial' is not listed by adb."
        if ($devices.Count -gt 0) {
            Write-Host "Attached devices:"
            $devices | ForEach-Object { Write-Host ("  {0}  ({1})" -f $_.Serial, $_.State) }
        } else {
            Write-DeviceHelp
        }
        exit 3
    }
} else {
    $ready = @($devices | Where-Object { $_.State -eq "device" })
    if ($ready.Count -eq 1) {
        $chosen = $ready[0]
    } elseif ($ready.Count -gt 1) {
        Write-Host "More than one device is attached. Rerun with -Serial and one of these:"
        $ready | ForEach-Object { Write-Host ("  {0}" -f $_.Serial) }
        exit 3
    } elseif ($devices.Count -gt 0) {
        Write-Host "A device is attached but not ready yet:"
        $devices | ForEach-Object { Write-Host ("  {0}  ({1})" -f $_.Serial, $_.State) }
        Write-Host "Unlock the phone and accept the 'Allow USB debugging' prompt, then rerun."
        exit 3
    } else {
        Write-DeviceHelp
        exit 3
    }
}

if ($chosen.State -eq "unauthorized") {
    Write-Host "Device '$($chosen.Serial)' is unauthorized. Unlock the phone, accept the"
    Write-Host "'Allow USB debugging' prompt, then rerun this script."
    exit 3
}
if ($chosen.State -ne "device") {
    Write-Host "Device '$($chosen.Serial)' is in state '$($chosen.State)'. Reconnect it and rerun."
    exit 3
}

$serial = $chosen.Serial
$model = (& $adb -s $serial shell getprop ro.product.model 2>$null | Out-String).Trim()
$release = (& $adb -s $serial shell getprop ro.build.version.release 2>$null | Out-String).Trim()
Write-Host ("Installing {0}" -f (Split-Path -Leaf $Apk))
Write-Host ("Device: {0}, Android {1}, serial {2}" -f $model, $release, $serial)

$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
# Push the APK to the device first; this avoids stalled streamed-install sessions on emulators.
$rawOutput = & $adb -s $serial install --no-streaming -r $Apk 2>&1
$code = $LASTEXITCODE
$ErrorActionPreference = $previousErrorAction
$text = (($rawOutput | ForEach-Object {
    if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.Exception.Message } else { "$_" }
}) -join [Environment]::NewLine).Trim()
Write-Host $text

if ($code -eq 0) {
    Write-Host ""
    Write-Host "Installed. Open FlickPane from the app drawer and complete the permission checklist."
    Write-Host "Then tap 'Start FlickPane' and approve the screen capture prompt."
    Write-Host "Play Protect stays enabled, and every permission remains available."
    exit 0
}

if ($text -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match|INCONSISTENT_CERTIFICATES") {
    Write-Host ""
    Write-Host "An older FlickPane build signed with a different key is already installed."
    Write-Host "This script does not uninstall anything automatically. Remove the old build first:"
    Write-Host ("  `"{0}`" -s {1} uninstall com.flickpane.sender" -f $adb, $serial)
    Write-Host "Then run this script again. Uninstalling clears the saved room code."
    exit $code
}

if ($text -match "INSTALL_FAILED_USER_RESTRICTED") {
    Write-Host ""
    Write-Host "The phone's developer settings rejected a USB install. On Xiaomi/Redmi/POCO,"
    Write-Host "enable Developer options > Install via USB, then rerun."
    exit $code
}

exit $code
