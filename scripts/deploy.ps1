[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Device
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$apk = Join-Path $projectRoot "app\build\outputs\apk\debug\app-debug.apk"

if (-not (Test-Path -LiteralPath $adb)) { throw "ADB was not found at $adb" }

& $adb connect $Device | Write-Host
if ($LASTEXITCODE -ne 0) { throw "Could not connect to $Device" }

& (Join-Path $PSScriptRoot "build.ps1")
& $adb -s $Device install -r $apk
if ($LASTEXITCODE -ne 0) { throw "APK installation failed" }

& $adb -s $Device shell am force-stop com.example.nexushawk
& $adb -s $Device shell am start -W -n com.example.nexushawk/.MainActivity
if ($LASTEXITCODE -ne 0) { throw "App launch failed" }

& $adb -s $Device shell run-as com.example.nexushawk am startservice --user 0 -n com.example.nexushawk/.NexusHawkService | Write-Host
if ($LASTEXITCODE -ne 0) { throw "Monitoring service start failed" }

$deviceHost = $Device.Split(':')[0]
$healthUrl = "http://${deviceHost}:8080/api/status"
$healthy = $false
for ($attempt = 0; $attempt -lt 15; $attempt++) {
    try {
        $status = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 $healthUrl
        if ($status.StatusCode -eq 200 -and $status.Content -match '"pipeline"') { $healthy = $true; break }
    } catch { Start-Sleep -Seconds 2 }
}
if (-not $healthy) { throw "Health check failed: $healthUrl" }

Write-Host "Nexus Hawk deployed and healthy: http://${deviceHost}:8080/"
