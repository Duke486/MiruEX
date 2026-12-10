[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Push-Location $repoRoot

try {
    Write-Host "[Audit] Running Zero-Leak security scan on $repoRoot ..." -ForegroundColor Cyan

    $violations = New-Object System.Collections.Generic.List[string]

    # 1. Verify no forbidden secret files are tracked or staged in Git
    $trackedFiles = @(git ls-files 2>$null)
    $untrackedFiles = @(git ls-files --others --exclude-standard 2>$null)
    $candidateFiles = @($trackedFiles + $untrackedFiles | Sort-Object -Unique)

    $forbiddenNamePatterns = @(
        '^local\.properties$',
        '^local\.secrets\.properties$',
        '\.secrets\.properties$',
        '^keystore\.properties$',
        '^signing/',
        '\.(jks|keystore|p12|pfx|pem|key)$',
        '\.(apk|aab)$',
        '^\.env($|\.(?!example$))'
    )

    foreach ($relPath in $candidateFiles) {
        $norm = $relPath -replace '\\', '/'
        foreach ($pat in $forbiddenNamePatterns) {
            if ($norm -match $pat) {
                $violations.Add("Forbidden file exposed to Git: $norm")
            }
        }
    }

    # 2. Load any local secret values (if present on developer disk) to ensure zero accidental leakage
    $dynamicSecrets = New-Object System.Collections.Generic.List[string]
    foreach ($secretFile in @("local.secrets.properties", "keystore.properties")) {
        $fullSecretPath = Join-Path $repoRoot $secretFile
        if (Test-Path $fullSecretPath) {
            foreach ($line in Get-Content $fullSecretPath) {
                if ($line -match '^\s*[^#][^=]*=(.+)$') {
                    $val = $Matches[1].Trim()
                    if ($val.Length -ge 8 -and $val -notmatch '^(volc\.|signing/|CHANGE_ME|miruex_release|medialib_vr)') {
                        $dynamicSecrets.Add($val)
                    }
                }
            }
        }
    }

    # 3. Scan text files exposed to Git
    $binaryExts = @('.jar', '.jpg', '.jpeg', '.png', '.webp', '.gif', '.mp4', '.so', '.bin', '.apk', '.jks', '.keystore', '.ico')
    $staticPatterns = @(
        @{ Name = "GitHub Token"; Regex = '(ghp_|gho_|github_pat_)[A-Za-z0-9_]{20,}'; SkipInTests = $false },
        @{ Name = "AWS Access Key"; Regex = 'AKIA[0-9A-Z]{16}'; SkipInTests = $false },
        @{ Name = "Private Key Block"; Regex = '-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----'; SkipInTests = $false },
        @{ Name = "Windows Local User Path"; Regex = '[A-Za-z]:\\Users\\[^\\\s]+'; SkipInTests = $false },
        @{ Name = "OpenAI-style API Key"; Regex = 'sk-[A-Za-z0-9_-]{20,}'; SkipInTests = $true },
        @{ Name = "URL Embedded Credentials"; Regex = 'https?://[^/\s:@]+:[^/\s@]+@'; SkipInTests = $true },
        @{ Name = "Literal API Key"; Regex = '(?i)\bapi_key\s*=\s*["'']?(?!(?:\$\{?|<|\.\.\.|\*+|REDACTED|YOUR_|CHANGE_ME|EXAMPLE|PLACEHOLDER|DUMMY|TEST|MOCK|xxx|null|true|false))[A-Za-z0-9._-]{8,}'; SkipInTests = $true }
    )

    foreach ($relPath in $candidateFiles) {
        $fullPath = Join-Path $repoRoot $relPath
        if (-not (Test-Path $fullPath -PathType Leaf)) { continue }
        $ext = [System.IO.Path]::GetExtension($fullPath).ToLowerInvariant()
        if ($binaryExts -contains $ext) { continue }
        $normRelPath = $relPath -replace '\\', '/'
        if ($normRelPath -eq 'scripts/audit-secrets.ps1') { continue }

        $content = Get-Content -Raw -Encoding UTF8 $fullPath -ErrorAction SilentlyContinue
        if ([string]::IsNullOrEmpty($content)) { continue }

        foreach ($secretVal in $dynamicSecrets) {
            if ($content.Contains($secretVal)) {
                $violations.Add("Local secret value leaked in $relPath")
            }
        }

        $isTestFixture = $normRelPath -match '^app/src/test/'
        foreach ($rule in $staticPatterns) {
            if ($rule.SkipInTests -and $isTestFixture) { continue }
            if ($content -match $rule.Regex) {
                $violations.Add("$($rule.Name) detected in $relPath")
            }
        }
    }

    if ($violations.Count -gt 0) {
        Write-Host "[Audit] FAILED with $($violations.Count) violation(s):" -ForegroundColor Red
        foreach ($v in $violations) {
            Write-Host "  - $v" -ForegroundColor Red
        }
        exit 1
    }

    Write-Host "[Audit] PASSED: $($candidateFiles.Count) repository files verified clean (Zero-Leak)." -ForegroundColor Green
}
finally {
    Pop-Location
}
