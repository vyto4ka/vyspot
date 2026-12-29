#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat >&2 <<'EOF'
Usage: tool/shrink_apk.sh <arm64-v8a|armeabi-v7a> [output_apk_path] [extra flutter build args...]

Builds a release Flutter APK for a single ABI, then runs post-processing:
  1. Deflate level 9 recompression (keeping resources.arsc ZIP_STORED for Android 11+ and preserving .xml/.png paths)
  2. zipalign -f -p 4
  3. apksigner sign (android/key.properties or debug keystore) + apksigner verify --verbose
  4. aapt2 dump badging check that launcher icon keeps a valid .xml/.png extension
EOF
  exit 2
}

if [[ $# -lt 1 ]]; then
  usage
fi

ABI="$1"
shift

case "$ABI" in
  arm64-v8a)
    FLUTTER_PLATFORM="android-arm64"
    ;;
  armeabi-v7a)
    FLUTTER_PLATFORM="android-arm"
    ;;
  *)
    echo "ERROR: Unsupported ABI '$ABI' (expected arm64-v8a or armeabi-v7a)" >&2
    usage
    ;;
esac

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

OUTPUT_APK="${REPO_ROOT}/dist/vyspot-${ABI}.apk"
if [[ $# -ge 1 && "$1" != -* ]]; then
  OUTPUT_APK="$1"
  shift
fi

EXTRA_FLUTTER_ARGS=("$@")

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"

resolve_sdk_tool() {
  local tool_name="$1"
  local found=""
  if [[ -d "${SDK_ROOT}/build-tools" ]]; then
    while IFS= read -r candidate; do
      if [[ -x "$candidate" ]]; then
        found="$candidate"
      fi
    done < <(find "${SDK_ROOT}/build-tools" -maxdepth 2 -name "$tool_name" 2>/dev/null | sort -V)
  fi
  if [[ -n "$found" ]]; then
    printf '%s\n' "$found"
    return 0
  fi
  if command -v "$tool_name" >/dev/null 2>&1; then
    command -v "$tool_name"
    return 0
  fi
  return 1
}

AAPT2_BIN="$(resolve_sdk_tool aapt2 || true)"
ZIPALIGN_BIN="$(resolve_sdk_tool zipalign || true)"
APKSIGNER_BIN="$(resolve_sdk_tool apksigner || true)"

if [[ -z "$ZIPALIGN_BIN" ]]; then
  echo "ERROR: zipalign not found under ${SDK_ROOT}/build-tools or PATH" >&2
  exit 1
fi
if [[ -z "$APKSIGNER_BIN" ]]; then
  echo "ERROR: apksigner not found under ${SDK_ROOT}/build-tools or PATH" >&2
  exit 1
fi

PYTHON_BIN="${PYTHON:-python3}"
if ! command -v "$PYTHON_BIN" >/dev/null 2>&1; then
  echo "ERROR: python3 is required for deflate-9 APK recompression" >&2
  exit 1
fi

echo "[shrink-apk] Building release APK for ${ABI} (${FLUTTER_PLATFORM})..."
(
  cd "$REPO_ROOT"
  flutter build apk \
    --release \
    --target-platform "$FLUTTER_PLATFORM" \
    --obfuscate \
    --split-debug-info="${REPO_ROOT}/build/debug-info/${ABI}" \
    ${EXTRA_FLUTTER_ARGS[@]+"${EXTRA_FLUTTER_ARGS[@]}"}
)

BUILT_APK="${REPO_ROOT}/build/app/outputs/flutter-apk/app-release.apk"
if [[ ! -f "$BUILT_APK" ]]; then
  echo "ERROR: Expected Flutter release APK missing at ${BUILT_APK}" >&2
  exit 1
fi

ORIG_SIZE="$(wc -c < "$BUILT_APK" | tr -d ' ')"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/vyspot-shrink-apk.XXXXXX")"
cleanup() {
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

# Do NOT run `aapt2 optimize --shorten-resource-paths`: it strips `.xml` extensions
# (e.g. `res/mipmap-anydpi-v26/ic_launcher.xml` -> `res/Fu`), which causes Android
# ResourcesImpl.loadDrawableForCookie() to decode XML icons as PNG and fall back
# to the default green Android robot icon.
STAGE_APK="$BUILT_APK"

RECOMP_APK="${TMP_DIR}/recompressed.apk"
echo "[shrink-apk] Recompressing APK entries (zlib level 9; resources.arsc kept ZIP_STORED)..."
"$PYTHON_BIN" - "$STAGE_APK" "$RECOMP_APK" <<'PY'
import sys
import zipfile

src_path, dst_path = sys.argv[1], sys.argv[2]

STORED_EXTENSIONS = (
    ".png",
    ".webp",
    ".jpg",
    ".jpeg",
    ".gif",
    ".ogg",
    ".mp3",
    ".mp4",
    ".m4a",
    ".aac",
)

def is_signature_entry(name: str) -> bool:
    if not name.startswith("META-INF/"):
        return False
    upper = name.upper()
    if upper == "META-INF/MANIFEST.MF":
        return True
    if upper.endswith((".SF", ".RSA", ".DSA", ".EC")):
        return True
    return False

with zipfile.ZipFile(src_path, "r") as zin, zipfile.ZipFile(dst_path, "w") as zout:
    for info in zin.infolist():
        name = info.filename
        if is_signature_entry(name):
            continue
        data = zin.read(name)

        lower = name.lower()
        if name == "resources.arsc" or lower.endswith(STORED_EXTENSIONS):
            compress_type = zipfile.ZIP_STORED
        else:
            compress_type = zipfile.ZIP_DEFLATED

        out_info = zipfile.ZipInfo(filename=name, date_time=info.date_time)
        out_info.external_attr = info.external_attr
        out_info.create_system = info.create_system
        out_info.compress_type = compress_type

        if compress_type == zipfile.ZIP_DEFLATED:
            zout.writestr(out_info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
        else:
            zout.writestr(out_info, data, compress_type=zipfile.ZIP_STORED)
PY

ALIGNED_APK="${TMP_DIR}/aligned.apk"
echo "[shrink-apk] Aligning APK (zipalign -f -p 4)..."
"$ZIPALIGN_BIN" -f -p 4 "$RECOMP_APK" "$ALIGNED_APK"

KEY_PROPS="${REPO_ROOT}/android/key.properties"
KS_PATH=""
KS_ALIAS=""
KS_PASS=""
KEY_PASS=""

if [[ -f "$KEY_PROPS" ]]; then
  while IFS='=' read -r raw_key raw_val || [[ -n "${raw_key:-}" ]]; do
    key="$(printf '%s' "$raw_key" | tr -d ' \r\t')"
    [[ -z "$key" || "$key" == \#* ]] && continue
    val="$(printf '%s' "${raw_val:-}" | tr -d '\r')"
    case "$key" in
      storeFile) KS_PATH="$val" ;;
      storePassword) KS_PASS="$val" ;;
      keyAlias) KS_ALIAS="$val" ;;
      keyPassword) KEY_PASS="$val" ;;
    esac
  done < "$KEY_PROPS"

  if [[ -n "$KS_PATH" && "$KS_PATH" != /* ]]; then
    if [[ -f "${REPO_ROOT}/android/app/${KS_PATH}" ]]; then
      KS_PATH="${REPO_ROOT}/android/app/${KS_PATH}"
    elif [[ -f "${REPO_ROOT}/android/${KS_PATH}" ]]; then
      KS_PATH="${REPO_ROOT}/android/${KS_PATH}"
    else
      KS_PATH="${REPO_ROOT}/${KS_PATH}"
    fi
  fi
fi

if [[ -z "$KS_PATH" || ! -f "$KS_PATH" ]]; then
  KS_PATH="${HOME}/.android/debug.keystore"
  KS_ALIAS="androiddebugkey"
  KS_PASS="android"
  KEY_PASS="android"
  if [[ ! -f "$KS_PATH" ]]; then
    echo "[shrink-apk] Generating Android debug keystore at ${KS_PATH}..."
    mkdir -p "$(dirname "$KS_PATH")"
    keytool -genkey -v \
      -keystore "$KS_PATH" \
      -storepass "$KS_PASS" \
      -alias "$KS_ALIAS" \
      -keypass "$KEY_PASS" \
      -keyalg RSA \
      -keysize 2048 \
      -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US"
  fi
fi

SIGNED_APK="${TMP_DIR}/signed.apk"
echo "[shrink-apk] Signing APK with apksigner..."
VYSPOT_KS_PASS="$KS_PASS" VYSPOT_KEY_PASS="$KEY_PASS" "$APKSIGNER_BIN" sign \
  --ks "$KS_PATH" \
  --ks-key-alias "$KS_ALIAS" \
  --ks-pass env:VYSPOT_KS_PASS \
  --key-pass env:VYSPOT_KEY_PASS \
  --out "$SIGNED_APK" \
  "$ALIGNED_APK"

echo "[shrink-apk] Verifying APK signature..."
"$APKSIGNER_BIN" verify --verbose "$SIGNED_APK"

if [[ -n "$AAPT2_BIN" ]]; then
  echo "[shrink-apk] Verifying launcher icon resource path..."
  ICON_LINE="$("$AAPT2_BIN" dump badging "$SIGNED_APK" | grep -E "^application: .*icon='[^']+'" | head -n 1 || true)"
  echo "[shrink-apk] ${ICON_LINE}"
  if ! printf '%s\n' "$ICON_LINE" | grep -qE "icon='[^']+\.(xml|png)'"; then
    echo "ERROR: Invalid launcher icon path in APK badging (missing .xml/.png extension): ${ICON_LINE}" >&2
    exit 1
  fi
fi

mkdir -p "$(dirname "$OUTPUT_APK")"
cp -f "$SIGNED_APK" "$OUTPUT_APK"

FINAL_SIZE="$(wc -c < "$OUTPUT_APK" | tr -d ' ')"
"$PYTHON_BIN" - "$ORIG_SIZE" "$FINAL_SIZE" "$OUTPUT_APK" <<'PY'
import sys

orig = int(sys.argv[1])
final = int(sys.argv[2])
out_path = sys.argv[3]
diff = orig - final
pct = (diff / orig * 100.0) if orig > 0 else 0.0
print(
    f"[shrink-apk] {out_path}: {orig} bytes ({orig / 1048576:.2f} MiB) -> "
    f"{final} bytes ({final / 1048576:.2f} MiB) | saved {diff} bytes ({pct:.2f}%)"
)
PY
