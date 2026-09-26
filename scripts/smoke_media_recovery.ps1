[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$BaseUrl)

$ErrorActionPreference = "Stop"
function Get-Json([string]$Path) { (Invoke-WebRequest -UseBasicParsing "$BaseUrl$Path").Content | ConvertFrom-Json }
function Post-Json([string]$Path, $Value) { (Invoke-WebRequest -UseBasicParsing -Method Post -ContentType application/json -Body (ConvertTo-Json -InputObject $Value -Compress) "$BaseUrl$Path").Content | ConvertFrom-Json }

$today = (Get-Date).Date
$tomorrow = $today.AddDays(1)
$from = [DateTimeOffset]$today
$to = [DateTimeOffset]$tomorrow
$dated = @(Get-Json "/api/recordings?from=$($from.ToUnixTimeMilliseconds())&to=$($to.ToUnixTimeMilliseconds())&limit=100")
if (@($dated | Where-Object { $_.startedAt -lt $from.ToUnixTimeMilliseconds() -or $_.startedAt -ge $to.ToUnixTimeMilliseconds() }).Count) { throw "Date filter returned an out-of-range row" }

$page1 = @(Get-Json "/api/recordings?limit=48&offset=0")
$page2 = @(Get-Json "/api/recordings?limit=48&offset=48")
if ($page1.Count -gt 48 -or $page2.Count -gt 48 -or @($page1.id | Where-Object { $page2.id -contains $_ }).Count) { throw "Recording pagination failed" }

$playable = $page1 | Where-Object playable | Select-Object -First 1
if (-not $playable) { throw "No playable recording available for HTTP Range test" }
$range = Invoke-WebRequest -UseBasicParsing -Headers @{ Range = "bytes=0-0" } "$BaseUrl$($playable.mediaUrl)"
if ($range.StatusCode -ne 206 -or $range.RawContentLength -ne 1) { throw "HTTP Range response was not one byte / 206" }

$config = Get-Json "/api/video-config"
$activeBefore = $config.active
try {
    Post-Json "/api/video-config" @{ camera=$activeBefore.camera; width=999; height=999; fps=$activeBefore.fps; encoder=$activeBefore.encoder } | Out-Null
    throw "Invalid video configuration was accepted"
} catch {
    if ($_.Exception.Message -eq "Invalid video configuration was accepted") { throw }
}
$activeAfter = (Get-Json "/api/video-config").active
if (($activeAfter | ConvertTo-Json -Compress) -ne ($activeBefore | ConvertTo-Json -Compress)) { throw "Invalid configuration changed the active pipeline" }

$otherCamera = if ($activeBefore.camera -eq "front") { "back" } else { "front" }
$other = $config.options | Where-Object { $_.camera -eq $otherCamera -and $_.width -eq $activeBefore.width -and $_.height -eq $activeBefore.height -and $_.fps -eq $activeBefore.fps -and $_.encoder -eq $activeBefore.encoder } | Select-Object -First 1
if (-not $other) { throw "No matching opposite-camera configuration" }
$originalActiveMasks = @(Get-Json "/api/masks")
$originalOtherMasks = $null
$maskA = @(@{left=.01;top=.01;right=.11;bottom=.11})
$maskB = @(@{left=.81;top=.81;right=.91;bottom=.91})
try {
    Post-Json "/api/masks" $maskA | Out-Null
    Post-Json "/api/video-config" $other | Out-Null
    $originalOtherMasks = @(Get-Json "/api/masks")
    Post-Json "/api/masks" $maskB | Out-Null
    Post-Json "/api/video-config" $activeBefore | Out-Null
    $restoredA = @(Get-Json "/api/masks")
    if ($restoredA.Count -ne 1 -or [math]::Abs([double]$restoredA[0].left - .01) -gt .0001 -or [math]::Abs([double]$restoredA[0].right - .11) -gt .0001) { throw "Per-camera mask isolation failed" }
} finally {
    Post-Json "/api/masks" $originalActiveMasks | Out-Null
    Post-Json "/api/video-config" $other | Out-Null
    if ($null -ne $originalOtherMasks) { Post-Json "/api/masks" $originalOtherMasks | Out-Null }
    Post-Json "/api/video-config" $activeBefore | Out-Null
}

Write-Host "PASS: date filter, pagination, HTTP Range, config rollback, and per-camera masks"
