[CmdletBinding()]
param(
    [ValidateSet("debug", "release")]
    [string]$BuildType = "debug",
    [string]$Version = "1.1.2-personal",
    [int]$VersionCode = 4,
    [switch]$Install,
    [switch]$Launch
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Push-Location $repoRoot

try {
    # Sync default version from app/build.gradle.kts when not explicitly overridden
    $appGradleFile = Join-Path $repoRoot "app\build.gradle.kts"
    if (Test-Path $appGradleFile) {
        $gradleText = Get-Content -Raw -Encoding UTF8 $appGradleFile
        if (-not $PSBoundParameters.ContainsKey("Version") -and $gradleText -match 'resolvedVersionName[^\r\n]*\?:\s*"([^"]+)"') {
            $Version = "$($Matches[1])-personal"
        }
        if (-not $PSBoundParameters.ContainsKey("VersionCode") -and $gradleText -match 'resolvedVersionCode[^\r\n]*\?:\s*(\d+)') {
            $VersionCode = [int]$Matches[1]
        }
    }

    $secretsPath = Join-Path $repoRoot "local.secrets.properties"
    if (-not (Test-Path $secretsPath)) {
        throw "未找到 local.secrets.properties！请先复制 local.secrets.properties.example 为 local.secrets.properties 并填入您的个人密钥。"
    }

    if ($BuildType -eq "release" -and -not (Test-Path (Join-Path $repoRoot "keystore.properties"))) {
        throw "BuildType=release 需要 keystore.properties，请先运行 .\scripts\generate-keystore.ps1 或改用 -BuildType debug。"
    }

    Write-Host "============================================================" -ForegroundColor Yellow
    Write-Host " MiruEX PERSONAL Device Build ($BuildType)" -ForegroundColor Yellow
    Write-Host " WARNING: 本构建会注入 local.secrets.properties，仅限自用设备！" -ForegroundColor Yellow
    Write-Host "============================================================" -ForegroundColor Yellow

    $localGradleHome = Join-Path $repoRoot ".gradle-home"
    if ((Test-Path $localGradleHome) -and [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
        $env:GRADLE_USER_HOME = $localGradleHome
    }
    $localGradleBin = Join-Path $repoRoot ".gradle-dist\gradle-8.13\bin\gradle.bat"
    $gradleExe = if (Test-Path $localGradleBin) { $localGradleBin } else { ".\gradlew.bat" }

    $task = if ($BuildType -eq "release") { ":app:assembleRelease" } else { ":app:assembleDebug" }
    & $gradleExe $task `
        "-PpersonalBuild=true" `
        "-PappVersionName=$Version" `
        "-PappVersionCode=$VersionCode" `
        --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "个人自用编译失败（退出码：$LASTEXITCODE）"
    }

    $sourceApk = if ($BuildType -eq "release") {
        Join-Path $repoRoot "app\build\outputs\apk\release\app-release.apk"
    } else {
        Join-Path $repoRoot "app\build\outputs\apk\debug\app-debug.apk"
    }
    if (-not (Test-Path $sourceApk)) {
        throw "未找到编译产物：$sourceApk"
    }

    $outDir = Join-Path $repoRoot "dist\personal"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $outApk = Join-Path $outDir "MiruEX-personal-$BuildType.apk"
    Copy-Item -Force $sourceApk $outApk

    Write-Host "[Personal] APK ready: dist/personal/MiruEX-personal-$BuildType.apk (DO NOT SHARE)" -ForegroundColor Green

    if ($Install -or $Launch) {
        $adb = Get-Command adb -ErrorAction SilentlyContinue
        if (-not $adb) {
            throw "未找到 adb，请确保 Android Platform Tools 已加入 PATH。"
        }
        Write-Host "[Personal] Installing to connected Quest device via ADB ..." -ForegroundColor Cyan
        & adb install -r $outApk
        if ($LASTEXITCODE -ne 0) {
            throw "adb install 失败（退出码：$LASTEXITCODE）。若从不同签名切换，请先卸载旧包或使用同签名构建。"
        }
        if ($Launch) {
            Write-Host "[Personal] Launching MiruEX on Quest ..." -ForegroundColor Cyan
            & adb shell am start -n com.local.spatialcinema/com.spatialmedia.spatial.MainActivity
        }
    }
}
finally {
    Pop-Location
}
