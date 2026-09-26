[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Device,
    [int]$Minutes = 60
)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$iterations = [Math]::Max(1, $Minutes)

Write-Host "Monitoring Nexus Hawk camera pipeline for $Minutes minute(s)..."
& $adb -s $Device logcat -c

for ($minute = 1; $minute -le $iterations; $minute++) {
    Start-Sleep -Seconds 60
    $service = (& $adb -s $Device shell dumpsys activity services com.example.nexushawk) -join "`n"
    if ($service -notmatch "NexusHawkService" -or $service -notmatch "isForeground=true") {
        throw "Foreground service was not running at minute $minute"
    }

    $recent = (& $adb -s $Device logcat -d -v brief NexusHawk:I AndroidRuntime:E '*:S') -join "`n"
    if ($recent -match "Camera error=|pipeline start failed|Capture session configuration failed|Encoder drain failed|FATAL EXCEPTION") {
        throw "Camera/encoder failure detected at minute $minute"
    }

    $stats = ($recent -split "`n" | Where-Object { $_ -match "Pipeline stats:" } | Select-Object -Last 1)
    Write-Host "[$minute/$iterations] $stats"
}

Write-Host "Camera pipeline benchmark passed for $Minutes minute(s)."
