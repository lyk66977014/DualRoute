param(
    [switch]$Release,
    [switch]$Arm64Only
)
$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot

if (-not $env:JAVA_HOME -and (Test-Path "C:\DevTools\jdk-17")) {
    $env:JAVA_HOME = "C:\DevTools\jdk-17"
}
if (-not $env:ANDROID_HOME) {
    if ($env:ANDROID_SDK_ROOT) {
        $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
    } elseif (Test-Path "C:\Android\Sdk") {
        $env:ANDROID_HOME = "C:\Android\Sdk"
    } elseif (Test-Path "$env:LOCALAPPDATA\Android\Sdk") {
        $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
    }
}
if ($env:ANDROID_HOME) {
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
}
if (-not $env:GRADLE_USER_HOME -and (Test-Path "C:\DevTools\.gradle")) {
    $env:GRADLE_USER_HOME = "C:\DevTools\.gradle"
}
if ($env:JAVA_HOME) {
    $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
}
if ($env:ANDROID_HOME) {
    $env:PATH = "$env:ANDROID_HOME\platform-tools;$env:PATH"
}

$extraArgs = @("--no-daemon")
if ($Arm64Only) {
    $extraArgs += "-Parm64Only=true"
}

Push-Location $ProjectRoot
try {
    if ($Release) {
        & "$ProjectRoot\gradlew.bat" :app:assembleRelease @extraArgs
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleRelease failed" }
        Write-Output "APK ready: $ProjectRoot\app\build\outputs\apk\release\app-release.apk"
    } else {
        & "$ProjectRoot\gradlew.bat" :app:assembleDebug @extraArgs
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed" }
        Write-Output "APK ready: $ProjectRoot\app\build\outputs\apk\debug\app-debug.apk"
    }
} finally {
    Pop-Location
}
