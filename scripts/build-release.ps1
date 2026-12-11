[CmdletBinding()]
param(
    [string]$Version = "1.1.2",
    [int]$VersionCode = 4,
    [switch]$SkipTests,
    [switch]$AllowUnsigned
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
            $Version = $Matches[1]
        }
        if (-not $PSBoundParameters.ContainsKey("VersionCode") -and $gradleText -match 'resolvedVersionCode[^\r\n]*\?:\s*(\d+)') {
            $VersionCode = [int]$Matches[1]
        }
    }

    Write-Host "============================================================" -ForegroundColor Cyan
    Write-Host " MiruEX Public Production Release Builder (v$Version)" -ForegroundColor Cyan
    Write-Host "============================================================" -ForegroundColor Cyan

    # 1. Pre-build Zero-Leak repository audit
    & (Join-Path $PSScriptRoot "audit-secrets.ps1")
    if ($LASTEXITCODE -ne 0) {
        throw "安全脱敏审计未通过，已中止公开发版构建。"
    }

    # 2. Check Release signing readiness
    $hasKeystoreProps = Test-Path (Join-Path $repoRoot "keystore.properties")
    $hasEnvSigning = -not [string]::IsNullOrWhiteSpace($env:RELEASE_KEYSTORE_PATH)
    if (-not $hasKeystoreProps -and -not $hasEnvSigning -and -not $AllowUnsigned) {
        throw "未检测到 Release 签名配置（keystore.properties 或 RELEASE_KEYSTORE_* 环境变量）。请先运行 .\scripts\generate-keystore.ps1，或加 -AllowUnsigned 仅打未签名测试包。"
    }

    # 3. Clean stale BuildConfig & verify zero personal secrets
    $localGradleHome = Join-Path $repoRoot ".gradle-home"
    if ((Test-Path $localGradleHome) -and [string]::IsNullOrWhiteSpace($env:GRADLE_USER_HOME)) {
        $env:GRADLE_USER_HOME = $localGradleHome
    }
    $localGradleBin = Join-Path $repoRoot ".gradle-dist\gradle-8.13\bin\gradle.bat"
    $gradleExe = if (Test-Path $localGradleBin) { $localGradleBin } else { ".\gradlew.bat" }

    $gradleTasks = New-Object System.Collections.Generic.List[string]
    $gradleTasks.Add(":app:verifyPublicBuildClean")
    if (-not $SkipTests) {
        $gradleTasks.Add(":app:testDebugUnitTest")
    }
    $gradleTasks.Add(":app:assembleRelease")

    Write-Host "[Release] Running Gradle tasks ($gradleExe): $($gradleTasks -join ' ')" -ForegroundColor Cyan
    & $gradleExe @gradleTasks `
        "-PpersonalBuild=false" `
        "-PappVersionName=$Version" `
        "-PappVersionCode=$VersionCode" `
        --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle 公开发版构建失败（退出码：$LASTEXITCODE）"
    }

    # 4. Post-build hard verification: generated BuildConfig MUST have zero secrets
    $buildConfigFile = Join-Path $repoRoot "app\build\generated\source\buildConfig\release\com\spatialmedia\BuildConfig.java"
    if (-not (Test-Path $buildConfigFile)) {
        throw "未找到生成的 Release BuildConfig.java，无法完成安全校验。"
    }
    $bcText = Get-Content -Raw -Encoding UTF8 $buildConfigFile
    if ($bcText -notmatch 'IS_PERSONAL_BUILD\s*=\s*false;' -or
        $bcText -notmatch 'DEFAULT_VOLC_ASR_APP_ID\s*=\s*"";' -or
        $bcText -notmatch 'DEFAULT_VOLC_ASR_ACCESS_TOKEN\s*=\s*"";') {
        throw "安全检查失败：Release BuildConfig.java 检测到非空个人密钥，严禁发布！"
    }

    # 5. Locate built APK
    $signedApk = Join-Path $repoRoot "app\build\outputs\apk\release\app-release.apk"
    $unsignedApk = Join-Path $repoRoot "app\build\outputs\apk\release\app-release-unsigned.apk"
    $sourceApk = if (Test-Path $signedApk) { $signedApk } elseif (Test-Path $unsignedApk) { $unsignedApk } else { $null }
    if (-not $sourceApk) {
        throw "未找到 Release APK 输出产物。"
    }
    if ($sourceApk -eq $unsignedApk -and -not $AllowUnsigned) {
        throw "生成的 APK 为未签名包（app-release-unsigned.apk），请检查 keystore.properties 配置！"
    }

    # 6. Scan compiled APK raw bytes AND uncompressed ZIP entries against local.secrets.properties values (if present)
    $secretsFile = Join-Path $repoRoot "local.secrets.properties"
    if (Test-Path $secretsFile) {
        $secretValues = New-Object System.Collections.Generic.List[string]
        foreach ($line in Get-Content $secretsFile) {
            if ($line -match '^\s*[^#][^=]*=(.+)$') {
                $val = $Matches[1].Trim()
                if ($val.Length -ge 8 -and $val -notmatch '^volc\.') {
                    $secretValues.Add($val)
                }
            }
        }

        if ($secretValues.Count -gt 0) {
            $apkBytes = [System.IO.File]::ReadAllBytes($sourceApk)
            $apkAscii = [System.Text.Encoding]::ASCII.GetString($apkBytes)
            foreach ($val in $secretValues) {
                if ($apkAscii.Contains($val)) {
                    throw "严重安全告警：在编译后的 Release APK 原始二进制中发现了本地个人密钥！已阻断发布。"
                }
            }

            Add-Type -AssemblyName System.IO.Compression.FileSystem
            $zip = [System.IO.Compression.ZipFile]::OpenRead($sourceApk)
            try {
                foreach ($entry in $zip.Entries) {
                    $entryName = $entry.FullName -replace '\\', '/'
                    if ($entryName.EndsWith("/") -or $entry.Length -le 0) { continue }
                    if ($entryName -notmatch '^(classes\d*\.dex|resources\.arsc|AndroidManifest\.xml|assets/.+)$') { continue }

                    $stream = $entry.Open()
                    $ms = New-Object System.IO.MemoryStream
                    try {
                        $stream.CopyTo($ms)
                        $entryBytes = $ms.ToArray()
                    }
                    finally {
                        $ms.Dispose()
                        $stream.Dispose()
                    }

                    $entryUtf8 = [System.Text.Encoding]::UTF8.GetString($entryBytes)
                    $entryUtf16 = [System.Text.Encoding]::Unicode.GetString($entryBytes)
                    foreach ($val in $secretValues) {
                        if ($entryUtf8.Contains($val) -or $entryUtf16.Contains($val)) {
                            throw "严重安全告警：在编译后的 Release APK 解压条目 ($entryName) 中发现了本地个人密钥！已阻断发布。"
                        }
                    }
                }
            }
            finally {
                $zip.Dispose()
            }
        }
    }

    # 7. Export versioned APK & SHA-256 checksum to dist/
    $distDir = Join-Path $repoRoot "dist"
    New-Item -ItemType Directory -Force -Path $distDir | Out-Null

    $suffix = if ($sourceApk -eq $unsignedApk) { "quest-release-unsigned" } else { "quest-release" }
    $artifactName = "MiruEX-v$Version-$suffix.apk"
    $artifactPath = Join-Path $distDir $artifactName
    Copy-Item -Force $sourceApk $artifactPath

    $hashObj = Get-FileHash -Algorithm SHA256 $artifactPath
    $shaLower = $hashObj.Hash.ToLowerInvariant()
    $shaFile = Join-Path $distDir "MiruEX-v$Version-$suffix.sha256"
    "$shaLower  $artifactName" | Set-Content -Encoding ASCII -NoNewline $shaFile
    Add-Content -Encoding ASCII -Path $shaFile -Value ""

    $sizeMb = [Math]::Round((Get-Item $artifactPath).Length / 1MB, 2)
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Green
    Write-Host " Public Release Build SUCCEEDED (Zero Personal Secrets)" -ForegroundColor Green
    Write-Host "============================================================" -ForegroundColor Green
    Write-Host "  APK     : dist/$artifactName ($sizeMb MB)"
    Write-Host "  SHA-256 : $shaLower"
    Write-Host "  Checksum: dist/MiruEX-v$Version-$suffix.sha256"
}
finally {
    Pop-Location
}
