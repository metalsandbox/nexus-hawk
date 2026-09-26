[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Device)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
& $adb -s $Device logcat -v time NexusHawk:I AndroidRuntime:E '*:S'
