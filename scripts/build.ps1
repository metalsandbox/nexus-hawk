[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
$jdkRoot = $env:JAVA_HOME
$sdkRoot = $env:ANDROID_HOME
if ([string]::IsNullOrWhiteSpace($sdkRoot)) { $sdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk" }

if (-not (Test-Path -LiteralPath (Join-Path $jdkRoot "bin\java.exe"))) {
    throw "Set JAVA_HOME to a JDK 17 installation"
}

if (-not (Test-Path -LiteralPath $sdkRoot)) {
    throw "Android SDK was not found at $sdkRoot"
}
$env:JAVA_HOME = $jdkRoot
$env:ANDROID_HOME = $sdkRoot

Push-Location $projectRoot
try {
    # Clean so a prior sandbox-signed debug artifact can never be reused for device deployment.
    & .\gradlew.bat clean assembleDebug --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

Write-Host "APK: $projectRoot\app\build\outputs\apk\debug\app-debug.apk"
