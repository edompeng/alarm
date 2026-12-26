#!/usr/bin/env bash
# ==============================================================================
# Package a signed universal Android APK and its historical download aliases.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
DIST_DIR="${REPO_ROOT}/dist"

VERSION="${APP_VERSION_NAME:-}"
VERSION_CODE="${APP_VERSION_CODE:-}"
GENERATE_CHECKSUMS=true

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-checksums)
      GENERATE_CHECKSUMS=false
      shift
      ;;
    --version-name)
      [ "$#" -ge 2 ] || { echo "error: --version-name requires an argument" >&2; exit 2; }
      VERSION="${2#v}"
      shift 2
      ;;
    --version-code)
      [ "$#" -ge 2 ] || { echo "error: --version-code requires an argument" >&2; exit 2; }
      VERSION_CODE="$2"
      shift 2
      ;;
    v*|[0-9]*)
      VERSION="${1#v}"
      shift
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 1
      ;;
  esac
done

if [ -z "${VERSION}" ]; then
  if [ -f "${SCRIPT_DIR}/generate_version.sh" ]; then
    VERSION="$(bash "${SCRIPT_DIR}/generate_version.sh")"
  else
    VERSION="1.0.0"
  fi
fi

if [ -z "${VERSION_CODE}" ]; then
  if [ -f "${SCRIPT_DIR}/generate_version.sh" ]; then
    VERSION_CODE="$(bash "${SCRIPT_DIR}/generate_version.sh" --code)"
  else
    VERSION_CODE="1"
  fi
fi

# Only the version becomes part of a filename. Reject ambiguous paths before building.
VERSION="${VERSION#v}"
if [[ ! "${VERSION}" =~ ^[0-9A-Za-z][0-9A-Za-z._+-]{0,99}$ ]] || \
   [[ ! "${VERSION_CODE}" =~ ^[1-9][0-9]{0,9}$ ]] || (( VERSION_CODE > 2147483647 )); then
  echo "error: invalid Android version name or code" >&2
  exit 2
fi

mkdir -p "${DIST_DIR}"
STAGING_DIR="$(mktemp -d "${DIST_DIR}/.release.XXXXXX")"
trap 'rm -rf -- "${STAGING_DIR}"' EXIT
PREFIX="SmartAlarm-v${VERSION}-android"
BASE="${PREFIX}-universal.apk"

echo "==> Building signed Smart Alarm v${VERSION}"
bash "${SCRIPT_DIR}/build_apk.sh" --repo-root "${REPO_ROOT}" --mode release \
  --version-name "${VERSION}" --version-code "${VERSION_CODE}" --output "${STAGING_DIR}/${BASE}"

# The Android build is DEX-only. If JNI is introduced in the future, require
# real ABI packaging instead of silently publishing incompatible aliases.
python3 - "${STAGING_DIR}/${BASE}" "${VERSION}" "${VERSION_CODE}" <<'PY'
import hashlib
import json
from pathlib import Path
import sys
from zipfile import ZipFile

path = Path(sys.argv[1])
with ZipFile(path) as apk:
    entries = apk.namelist()
    if not {"AndroidManifest.xml", "classes.dex"}.issubset(entries):
        sys.exit("error: incomplete universal APK")
    if any(name.startswith("lib/") and not name.endswith("/") for name in entries):
        sys.exit("error: APK contains native libraries; review ABI packaging")

# Clients compare the Android build number, even when multiple builds share a base version.
size = path.stat().st_size
if size > 64 * 1024 * 1024:
    sys.exit("error: APK exceeds the in-app download limit")
metadata = {
    "packageName": "com.edom.alarm",
    "versionName": sys.argv[2],
    "versionCode": int(sys.argv[3]),
    "sizeBytes": size,
    "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
}
path.with_name("update.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
PY

# Preserve historical download names without modifying or re-signing the APK.
ASSETS=("${BASE}" "update.json")
for suffix in arm64-v8a armeabi-v7a x86_64; do
  alias_name="${PREFIX}-${suffix}.apk"
  cp "${STAGING_DIR}/${BASE}" "${STAGING_DIR}/${alias_name}"
  ASSETS+=("${alias_name}")
done

if [ "${GENERATE_CHECKSUMS}" = true ]; then
  (
    cd "${STAGING_DIR}"
    if command -v sha256sum >/dev/null 2>&1; then
      sha256sum "${ASSETS[@]}" > SHA256SUMS.txt
    else
      shasum -a 256 "${ASSETS[@]}" > SHA256SUMS.txt
    fi
  )
  ASSETS+=("SHA256SUMS.txt")
fi

for asset in "${ASSETS[@]}"; do
  mv -f "${STAGING_DIR}/${asset}" "${DIST_DIR}/${asset}"
  echo "    ${DIST_DIR}/${asset}"
done
