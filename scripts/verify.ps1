$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'D:\tools\jdk-17' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = 'D:\tools\android-sdk' }
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
& "$root\gradlew.bat" testDebugUnitTest lintDebug assembleDebug --console=plain
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Write-Host "APK: $root\app\build\outputs\apk\debug\app-debug.apk"
