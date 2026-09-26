[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Device,
    [string]$OutputRoot = (Join-Path (Split-Path -Parent $PSScriptRoot) "artifacts\soak_24h")
)

$ErrorActionPreference = "Stop"
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path -LiteralPath $adb)) { throw "ADB was not found at $adb" }
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$target = Join-Path $OutputRoot $stamp
New-Item -ItemType Directory -Path $target -Force | Out-Null
$runFile = Join-Path $OutputRoot "run.json"
if (-not (Test-Path -LiteralPath $runFile)) {
    $start = (Get-Date).ToUniversalTime()
    ([ordered]@{ run="Nexus Hawk 24h endurance"; device=$Device; startUtc=$start.ToString("o"); deadlineUtc=$start.AddHours(24).ToString("o") } | ConvertTo-Json) | Out-File -LiteralPath $runFile -Encoding utf8
}

function Save-Text([string]$Name, [string]$Value) {
    $Value | Out-File -LiteralPath (Join-Path $target $Name) -Encoding utf8
}
function Adb-Read([string[]]$Arguments) {
    (& $adb -s $Device @Arguments 2>&1) -join "`n"
}
function Su-Read([string]$Command) { Adb-Read @("shell", "su", "-c", "'$Command'") }
function Save-Adb([string]$Name, [string[]]$Arguments) { Save-Text $Name (Adb-Read $Arguments) }

Save-Text "checkpoint.json" (([ordered]@{ timestamp=(Get-Date).ToUniversalTime().ToString("o"); device=$Device }) | ConvertTo-Json)
Save-Adb "adb-state.txt" @("get-state")
Save-Adb "getprop.txt" @("shell", "getprop")
Save-Adb "logcat.txt" @("logcat", "-d", "-v", "threadtime", "-t", "5000")
Save-Adb "camera.txt" @("shell", "dumpsys", "media.camera")
Save-Adb "codec.txt" @("shell", "dumpsys", "media.codec")
Save-Adb "top.txt" @("shell", "top", "-n", "1", "-m", "20", "-s", "cpu")
Save-Adb "meminfo.txt" @("shell", "cat", "/proc/meminfo")
Save-Adb "gpu.txt" @("shell", "su", "-c", "cat /sys/class/kgsl/kgsl-3d0/gpubusy; cat /sys/class/kgsl/kgsl-3d0/gpuclk; cat /sys/class/kgsl/kgsl-3d0/max_gpuclk")
$appPid = (Adb-Read @("shell", "pidof", "com.example.nexushawk")).Trim()
if ($appPid -match '^\d+$') {
    Save-Text "proc-status.txt" (Su-Read "cat /proc/$appPid/status")
    Save-Text "proc-io.txt" (Su-Read "cat /proc/$appPid/io")
    Save-Adb "app-meminfo.txt" @("shell", "dumpsys", "meminfo", "com.example.nexushawk")
}
Save-Adb "proc-net-dev.txt" @("shell", "cat", "/proc/net/dev")
Save-Adb "cpu-stat.txt" @("shell", "cat", "/proc/stat")
$freqPathsRaw = Su-Read "ls -1 /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq 2>/dev/null"
Save-Text "cpu-freq-paths.txt" $freqPathsRaw
$freqPaths = @($freqPathsRaw -split "`n") | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^/sys/' }
$freqText = foreach ($path in $freqPaths) { "$path`n$(Su-Read "cat $path")" }
Save-Text "cpu-freq.txt" ($freqText -join "`n")
$thermalPathsRaw = Su-Read "ls -1d /sys/class/thermal/thermal_zone* 2>/dev/null"
Save-Text "thermal-paths.txt" $thermalPathsRaw
$thermalPaths = @($thermalPathsRaw -split "`n") | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^/sys/' }
$thermalText = foreach ($zone in $thermalPaths) {
    $type = Su-Read "cat $($zone)/type"
    $temp = Su-Read "cat $($zone)/temp"
    "$zone`ntype=$type`ntemp=$temp"
}
Save-Text "thermal.txt" ($thermalText -join "`n")
Save-Adb "battery.txt" @("shell", "dumpsys", "battery")
$powerPaths = @(Su-Read "ls -1 /sys/class/power_supply/*/current_now /sys/class/power_supply/*/voltage_now /sys/class/power_supply/*/charge_counter /sys/class/power_supply/*/energy_now /sys/class/power_supply/*/capacity /sys/class/power_supply/*/temp 2>/dev/null" -split "`n") |
    ForEach-Object { $_.Trim() } |
    Where-Object { $_ -match '/(current_now|voltage_now|charge_counter|energy_now|capacity|temp)$' }
$powerText = foreach ($path in $powerPaths) {
    "$path`n$(Su-Read "cat $path")"
}
Save-Text "battery-current.txt" ($powerText -join "`n")
Save-Adb "storage.txt" @("shell", "df", "-k")
Save-Adb "service.txt" @("shell", "dumpsys", "activity", "services", "com.example.nexushawk")
Save-Adb "process.txt" @("shell", "dumpsys", "activity", "processes", "com.example.nexushawk")

$hostName = $Device.Split(':')[0]
$base = "http://${hostName}:8080"
$web = [ordered]@{}
foreach ($path in @("/api/status", "/api/recordings?limit=200&offset=0", "/api/media-range", "/api/events?limit=200&offset=0", "/api/video-config", "/api/motion-settings")) {
    try {
        $resp = Invoke-WebRequest -UseBasicParsing -TimeoutSec 10 "$base$path"
        $safe = ($path -replace '[^a-zA-Z0-9]+','_').Trim('_')
        Save-Text "web-$safe.json" $resp.Content
        $web[$path] = [ordered]@{ ok=$true; status=[int]$resp.StatusCode; bytes=$resp.RawContentLength }
    } catch { $web[$path] = [ordered]@{ ok=$false; error=$_.Exception.Message } }
}

# Bounded, non-mutating GET concurrency and one Range request against the newest completed media.
$jobs = 1..4 | ForEach-Object { Start-Job -ScriptBlock { param($u) try { (Invoke-WebRequest -UseBasicParsing -TimeoutSec 10 $u).StatusCode } catch { 0 } } -ArgumentList "$base/api/status" }
$web.concurrentStatus = @(Wait-Job $jobs | Receive-Job); Remove-Job $jobs -Force
try {
    $rows = Get-Content -LiteralPath (Join-Path $target 'web-api_recordings_limit_200_offset_0.json') -Raw | ConvertFrom-Json
    $candidate = @($rows | Where-Object { $_.endedAt -and $_.playable -and $_.mediaUrl } | Select-Object -First 1)
    if ($candidate) {
        $uri = "$base$($candidate.mediaUrl)"
        $client = [System.Net.Http.HttpClient]::new(); $req = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Get,$uri)
        $req.Headers.Range = [System.Net.Http.Headers.RangeHeaderValue]::new(0,65535)
        $res = $client.SendAsync($req).GetAwaiter().GetResult(); $bytes = $res.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
        [IO.File]::WriteAllBytes((Join-Path $target 'range-sample.bin'), $bytes)
        $web.range = [ordered]@{ uri=$uri; status=[int]$res.StatusCode; bytes=$bytes.Length; contentRange=([string]$res.Content.Headers.ContentRange) }
        $res.Dispose(); $req.Dispose(); $client.Dispose()
    }
} catch { $web.rangeError = $_.Exception.Message }
Save-Text "web-summary.json" ($web | ConvertTo-Json -Depth 5)

$summary = [ordered]@{ timestamp=(Get-Date).ToUniversalTime().ToString("o"); directory=$target; adbState=(Get-Content (Join-Path $target 'adb-state.txt') -Raw).Trim(); web=$web; criticalErrors=@(); notes=@() }
$log = Get-Content (Join-Path $target 'logcat.txt') -Raw
if ($log -match 'FATAL EXCEPTION|ANR in|Camera error=|pipeline start failed|Encoder drain failed|Capture session configuration failed') { $summary.criticalErrors += 'Recent logcat contains crash/ANR/camera/encoder failure text.' }
$svc = Get-Content (Join-Path $target 'service.txt') -Raw
if ($svc -notmatch 'NexusHawkService' -or $svc -notmatch 'isForeground=true') { $summary.criticalErrors += 'Foreground service not verified.' }
if (-not $web['/api/status'].ok) { $summary.criticalErrors += 'WebUI status API unavailable.' }
Save-Text "summary.json" ($summary | ConvertTo-Json -Depth 8)
Write-Output $target
