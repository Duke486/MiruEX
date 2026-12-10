[CmdletBinding()]
param(
    [string]$KeystorePath = "signing/miruex-release.jks",
    [string]$KeyAlias = "miruex_release",
    [string]$DName = "CN=MiruEX, OU=OpenSource, O=MiruEX, L=Internet, ST=Internet, C=CN",
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Push-Location $repoRoot

function New-RandomPassword([int]$Length = 32) {
    $chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789-_@#"
    $bytes = New-Object byte[] $Length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
    } finally {
        $rng.Dispose()
    }
    $sb = New-Object System.Text.StringBuilder $Length
    foreach ($b in $bytes) {
        [void]$sb.Append($chars[$b % $chars.Length])
    }
    return $sb.ToString()
}

try {
    $fullKeystorePath = Join-Path $repoRoot $KeystorePath
    $keystorePropsPath = Join-Path $repoRoot "keystore.properties"

    if ((Test-Path $fullKeystorePath) -and -not $Force) {
        Write-Host "[Keystore] Existing keystore found at $KeystorePath. Use -Force to overwrite." -ForegroundColor Yellow
        exit 0
    }

    $keytool = Get-Command keytool -ErrorAction SilentlyContinue
    if (-not $keytool) {
        throw "未找到 keytool，请确保 JDK 17 已安装并配置到 PATH。"
    }

    $parentDir = Split-Path -Parent $fullKeystorePath
    if (-not (Test-Path $parentDir)) {
        New-Item -ItemType Directory -Force -Path $parentDir | Out-Null
    }

    if (Test-Path $fullKeystorePath) {
        Remove-Item -Force $fullKeystorePath
    }

    $storePassword = New-RandomPassword 32
    $keyPassword = $storePassword

    Write-Host "[Keystore] Generating RSA-4096 PKCS12 Release Keystore at $KeystorePath ..." -ForegroundColor Cyan
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $null = & keytool -genkeypair `
        -storetype PKCS12 `
        -keystore $fullKeystorePath `
        -alias $KeyAlias `
        -keyalg RSA `
        -keysize 4096 `
        -validity 10000 `
        -storepass $storePassword `
        -keypass $keyPassword `
        -dname $DName 2>&1
    $genExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPref

    if ($genExit -ne 0 -or -not (Test-Path $fullKeystorePath)) {
        throw "keytool 生成 Keystore 失败（退出码：$genExit）"
    }

    $normalizedRelPath = $KeystorePath -replace '\\', '/'
    $propsContent = (@(
        "# 本机 Release 签名配置（已加入 .gitignore，严禁提交到 Git！）"
        "# 请务必离线妥善备份 signing/ 与本文件，否则后续发版无法覆盖升级。"
        "storeFile=$normalizedRelPath"
        "storePassword=$storePassword"
        "keyAlias=$KeyAlias"
        "keyPassword=$keyPassword"
    ) -join "`n") + "`n"
    [System.IO.File]::WriteAllText($keystorePropsPath, $propsContent, [System.Text.UTF8Encoding]::new($false))

    Write-Host "[Keystore] Generated successfully!" -ForegroundColor Green
    Write-Host "  - Keystore : $normalizedRelPath (git-ignored)"
    Write-Host "  - Config   : keystore.properties (git-ignored)"
    Write-Host ""
    Write-Host "[Keystore] Certificate SHA-256 fingerprint:" -ForegroundColor Cyan
    $ErrorActionPreference = "Continue"
    & keytool -list -v -keystore $fullKeystorePath -storepass $storePassword -alias $KeyAlias 2>&1 |
        Select-String -Pattern "SHA256:|Owner:|Valid from:"
    $ErrorActionPreference = $prevPref
    Write-Host ""
    Write-Host "[IMPORTANT] 请将 $normalizedRelPath 与 keystore.properties 离线备份到密码管理器或安全位置！" -ForegroundColor Yellow
}
finally {
    Pop-Location
}
