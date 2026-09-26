[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Device,
    [string]$OutputRoot = (Join-Path (Split-Path -Parent $PSScriptRoot) "diagnostics")
)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path -LiteralPath $adb)) { throw "ADB was not found at $adb" }

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$target = Join-Path $OutputRoot $stamp
New-Item -ItemType Directory -Path $target -Force | Out-Null

function Save-Adb([string]$Name, [string[]]$Arguments) {
    & $adb -s $Device @Arguments 2>&1 | Out-File -LiteralPath (Join-Path $target $Name) -Encoding utf8
}

Save-Adb "getprop.txt" @("shell", "getprop")
Save-Adb "logcat.txt" @("logcat", "-d", "-v", "threadtime", "-t", "3000")
Save-Adb "camera.txt" @("shell", "dumpsys", "media.camera")
Save-Adb "codec.txt" @("shell", "dumpsys", "media.codec")
Save-Adb "top.txt" @("shell", "top", "-b", "-n", "1")
Save-Adb "meminfo.txt" @("shell", "cat", "/proc/meminfo")
Save-Adb "gpu.txt" @("shell", "su", "-c", "cat /sys/class/kgsl/kgsl-3d0/gpubusy; cat /sys/class/kgsl/kgsl-3d0/gpuclk; cat /sys/class/kgsl/kgsl-3d0/max_gpuclk")
Save-Adb "thermal.txt" @("shell", "sh", "-c", "for z in /sys/class/thermal/thermal_zone*; do echo `$z; cat `$z/type 2>/dev/null; cat `$z/temp 2>/dev/null; done")
Save-Adb "battery.txt" @("shell", "dumpsys", "battery")
Save-Adb "storage.txt" @("shell", "df", "-h")
Save-Adb "service.txt" @("shell", "dumpsys", "activity", "services", "com.example.nexushawk")

$deviceHost = $Device.Split(':')[0]
try {
    Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "http://${deviceHost}:8080/api/status" |
        Select-Object -ExpandProperty Content | Out-File -LiteralPath (Join-Path $target "status.json") -Encoding utf8
    Invoke-WebRequest -UseBasicParsing -TimeoutSec 30 "http://${deviceHost}:8080/api/video-config" |
        Select-Object -ExpandProperty Content | Out-File -LiteralPath (Join-Path $target "video-config.json") -Encoding utf8
    Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "http://${deviceHost}:8080/api/motion-settings" |
        Select-Object -ExpandProperty Content | Out-File -LiteralPath (Join-Path $target "motion-settings.json") -Encoding utf8
} catch {
    $_ | Out-File -LiteralPath (Join-Path $target "web-error.txt") -Encoding utf8
}

Write-Host "Diagnostics saved to $target"
