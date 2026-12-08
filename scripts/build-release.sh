#!/usr/bin/env bash
set -euo pipefail

VERSION="${1:-1.0.0}"
VERSION_CODE="${2:-1}"
SKIP_TESTS="${SKIP_TESTS:-false}"
ALLOW_UNSIGNED="${ALLOW_UNSIGNED:-false}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

echo "============================================================"
echo " MiruEX Public Production Release Builder (v${VERSION})"
echo "============================================================"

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
