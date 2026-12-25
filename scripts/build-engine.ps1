param(
    [switch]$NoXray
)
$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$EngineDir = Join-Path $ProjectRoot "engine"
$JniLibsDir = Join-Path $ProjectRoot "app\src\main\jniLibs"

$goCmd = Get-Command go -ErrorAction SilentlyContinue
$GoBin = if ($goCmd) { $goCmd.Source } else { throw "Go toolchain not found in PATH" }

$SdkRoot = if ($env:ANDROID_HOME) {
    $env:ANDROID_HOME
} elseif ($env:ANDROID_SDK_ROOT) {
    $env:ANDROID_SDK_ROOT
} elseif (Test-Path "$env:LOCALAPPDATA\Android\Sdk") {
    "$env:LOCALAPPDATA\Android\Sdk"
} else {
    throw "Android SDK not found; set ANDROID_HOME"
}

$NdkDir = Get-ChildItem "$SdkRoot\ndk" -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
if (-not $NdkDir) { throw "No NDK found under $SdkRoot\ndk" }
$ToolchainBin = Join-Path $NdkDir.FullName "toolchains\llvm\prebuilt\windows-x86_64\bin"

$env:PATH = "$(Split-Path -Parent $GoBin);$ToolchainBin;$env:PATH"

$Targets = @(
    @{ Abi = "arm64-v8a"; GoArch = "arm64"; CC = "aarch64-linux-android29-clang.cmd" },
    @{ Abi = "x86_64";    GoArch = "amd64"; CC = "x86_64-linux-android29-clang.cmd" }
)

Push-Location $EngineDir
try {
    foreach ($t in $Targets) {
        $outDir = Join-Path $JniLibsDir $t.Abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $outSo = Join-Path $outDir "libdualroute.so"
        $ccPath = Join-Path $ToolchainBin $t.CC

        Write-Output "=== Building libdualroute.so for $($t.Abi) (GOARCH=$($t.GoArch)) ==="
        $env:GOOS = "android"
        $env:GOARCH = $t.GoArch
        $env:CGO_ENABLED = "1"
        $env:CC = $ccPath
        $env:CGO_LDFLAGS = "-landroid -llog"

        $buildTags = if ($NoXray) { @() } else { @("-tags", "with_xray") }
        & $GoBin build @buildTags -trimpath -buildmode=c-shared -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o $outSo .
        if ($LASTEXITCODE -ne 0) { throw "Go build failed for $($t.Abi)" }

        $genH = Join-Path $outDir "libdualroute.h"
        if (Test-Path $genH) { Remove-Item -Force $genH }

        $objdump = Join-Path $ToolchainBin "llvm-objdump.exe"
        if (Test-Path $objdump) {
            Write-Output "--- ELF LOAD alignment check ($($t.Abi)) ---"
            & $objdump -p $outSo | Select-String "LOAD"
        }
    }
} finally {
    Pop-Location
}
Write-Output "=== Native engine build complete ==="
