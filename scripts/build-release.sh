#!/usr/bin/env bash
set -euo pipefail

VERSION="${1:-1.1.2}"
VERSION_CODE="${2:-4}"
SKIP_TESTS="${SKIP_TESTS:-false}"
ALLOW_UNSIGNED="${ALLOW_UNSIGNED:-false}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

echo "============================================================"
echo " MiruEX Public Production Release Builder (v${VERSION})"
echo "============================================================"

# Lightweight pre-build Zero-Leak secret audit
if command -v git >/dev/null 2>&1 && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  AUDIT_FAILED=0
  FORBIDDEN_FILES="$(git ls-files --cached --others --exclude-standard | grep -v '^\.env\.example$' | grep -E '^(local\.properties|local\.secrets\.properties|keystore\.properties|signing/|\.env($|\.))|\.(secrets\.properties|jks|keystore|p12|pfx|pem|key|apk|aab)$' || true)"
  if [[ -n "${FORBIDDEN_FILES}" ]]; then
    echo "[ERROR] Forbidden secret or signing file exposed to Git:" >&2
    echo "${FORBIDDEN_FILES}" >&2
    AUDIT_FAILED=1
  fi

  SECRET_HITS="$(git grep -n -I -E '(ghp_|gho_|github_pat_)[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----|sk-[A-Za-z0-9_-]{20,}' -- ':!scripts/audit-secrets.ps1' ':!scripts/build-release.sh' ':!app/src/test/**' || true)"
  if [[ -n "${SECRET_HITS}" ]]; then
    echo "[ERROR] Potential leaked credential detected in repository:" >&2
    echo "${SECRET_HITS}" >&2
    AUDIT_FAILED=1
  fi

  URL_CRED_HITS="$(git grep -n -I -E 'https?://[^/[:space:]:@]+:[^/[:space:]@]+@' -- ':!scripts/audit-secrets.ps1' ':!scripts/build-release.sh' ':!app/src/test/**' || true)"
  if [[ -n "${URL_CRED_HITS}" ]]; then
    echo "[ERROR] URL embedded credentials detected in repository:" >&2
    echo "${URL_CRED_HITS}" >&2
    AUDIT_FAILED=1
  fi

  if [[ "${AUDIT_FAILED}" -ne 0 ]]; then
    echo "[ERROR] Pre-build secret audit failed. Aborting public release build." >&2
    exit 1
  fi
fi

TASKS=(":app:verifyPublicBuildClean")
if [[ "${SKIP_TESTS}" != "true" ]]; then
  TASKS+=(":app:testDebugUnitTest")
fi
TASKS+=(":app:assembleRelease")

./gradlew "${TASKS[@]}" \
  -PpersonalBuild=false \
  -PappVersionName="${VERSION}" \
  -PappVersionCode="${VERSION_CODE}" \
  --no-daemon

BUILD_CONFIG="app/build/generated/source/buildConfig/release/com/spatialmedia/BuildConfig.java"
if [[ ! -f "${BUILD_CONFIG}" ]]; then
  echo "[ERROR] Missing generated Release BuildConfig.java" >&2
  exit 1
fi

grep -q 'IS_PERSONAL_BUILD = false;' "${BUILD_CONFIG}"
grep -q 'DEFAULT_VOLC_ASR_APP_ID = "";' "${BUILD_CONFIG}"
grep -q 'DEFAULT_VOLC_ASR_ACCESS_TOKEN = "";' "${BUILD_CONFIG}"

SIGNED_APK="app/build/outputs/apk/release/app-release.apk"
UNSIGNED_APK="app/build/outputs/apk/release/app-release-unsigned.apk"

if [[ -f "${SIGNED_APK}" ]]; then
  SOURCE_APK="${SIGNED_APK}"
  SUFFIX="quest-release"
elif [[ -f "${UNSIGNED_APK}" && "${ALLOW_UNSIGNED}" == "true" ]]; then
  SOURCE_APK="${UNSIGNED_APK}"
  SUFFIX="quest-release-unsigned"
else
  echo "[ERROR] Signed release APK not found. Configure keystore.properties or RELEASE_KEYSTORE_* env vars (or set ALLOW_UNSIGNED=true)." >&2
  exit 1
fi

mkdir -p dist
ARTIFACT_NAME="MiruEX-v${VERSION}-${SUFFIX}.apk"
ARTIFACT_PATH="dist/${ARTIFACT_NAME}"
cp -f "${SOURCE_APK}" "${ARTIFACT_PATH}"

if command -v sha256sum >/dev/null 2>&1; then
  SHA256="$(sha256sum "${ARTIFACT_PATH}" | awk '{print $1}')"
else
  SHA256="$(shasum -a 256 "${ARTIFACT_PATH}" | awk '{print $1}')"
fi
printf "%s  %s\n" "${SHA256}" "${ARTIFACT_NAME}" > "dist/MiruEX-v${VERSION}-${SUFFIX}.sha256"

echo ""
echo "[OK] Public Release APK ready: ${ARTIFACT_PATH}"
echo "[OK] SHA-256: ${SHA256}"
