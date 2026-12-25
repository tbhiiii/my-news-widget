param(
    [string]$ApkPath = ""
)

$ErrorActionPreference = "Stop"

$adbCandidates = @(
    "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    "adb.exe"
)

$adb = $null
foreach ($candidate in $adbCandidates) {
    if (Get-Command $candidate -ErrorAction SilentlyContinue) {
        $adb = $candidate
        break
    }
}

if (-not $adb) {
    Write-Error "adb.exe not found. Please install Android SDK Platform-Tools."
}

if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $localApk = Join-Path $PSScriptRoot "..\android\app\build\outputs\apk\debug\app-debug.apk"
    if (Test-Path $localApk) {
        $ApkPath = (Resolve-Path $localApk).Path
    } else {
        $downloadsApk = Get-ChildItem "$env:USERPROFILE\Downloads" -Filter "app-debug*.apk" -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($downloadsApk) {
            $ApkPath = $downloadsApk.FullName
        }
    }
}

if ([string]::IsNullOrWhiteSpace($ApkPath) -or -not (Test-Path $ApkPath)) {
    Write-Error "APK not found. Pass -ApkPath <path-to-app-debug.apk> or place app-debug.apk in Downloads."
}

Write-Host "Using ADB: $adb"
Write-Host "Checking connected USB devices..."
$devicesOutput = & $adb devices
$devicesOutput | Write-Host

$onlineDevices = $devicesOutput | Where-Object { $_ -match "\tdevice$" }
if (-not $onlineDevices) {
    Write-Error "No authorized USB debugging device found. Please connect your phone and tap 'Allow USB debugging'."
}

Write-Host "Installing APK: $ApkPath"
& $adb install -r -d "$ApkPath"
if ($LASTEXITCODE -ne 0) {
    Write-Error "adb install failed with exit code $LASTEXITCODE"
}

Write-Host "Triggering widget refresh and launching app..."
& $adb shell am broadcast -a com.mynews.widget.ACTION_REFRESH -n com.mynews.widget/.NewsWidgetProvider | Out-Null
& $adb shell am start -n com.mynews.widget/.MainActivity | Out-Null

Write-Host "Done! Your phone now has the latest version installed and refreshed."
