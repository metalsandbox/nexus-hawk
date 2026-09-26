[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Device)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$package = "com.example.nexushawk"

& $adb -s $Device shell am force-stop $package
& $adb -s $Device shell am start -W -n "$package/.MainActivity" | Write-Host
Start-Sleep -Seconds 3

$report = & $adb -s $Device shell run-as $package cat files/device_capabilities.txt
if ($LASTEXITCODE -ne 0 -or -not $report) {
    throw "The on-device capability report could not be read"
}

$report
