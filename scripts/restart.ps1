[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Device)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
& $adb -s $Device shell am force-stop com.example.nexushawk
& $adb -s $Device shell am start -W -n com.example.nexushawk/.MainActivity
if ($LASTEXITCODE -ne 0) { throw "App restart failed" }
