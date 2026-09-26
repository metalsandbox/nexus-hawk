[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Device)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
& $adb devices -l
$appPid = (& $adb -s $Device shell pidof com.example.nexushawk).Trim()
Write-Host "App PID: $(if ($appPid) { $appPid } else { 'not running' })"

$serviceDump = (& $adb -s $Device shell dumpsys activity services com.example.nexushawk) -join "`n"
if ($serviceDump -match "NexusHawkService" -and $serviceDump -match "isForeground=true") {
    Write-Host "Foreground service: running"
    $pipeline = (& $adb -s $Device logcat -d -v brief NexusHawk:I '*:S' | Select-String "Pipeline stats:" | Select-Object -Last 1)
    if ($pipeline) { Write-Host $pipeline.Line }
} else {
    Write-Host "Foreground service: stopped"
}
