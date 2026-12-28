#!/usr/bin/env bash
set -euo pipefail

RUN_TESTS=1
for arg in "$@"; do
  case "$arg" in
    --skip-tests)
      RUN_TESTS=0
      ;;
    *)
      echo "Unknown argument: $arg" >&2
      echo "Usage: $0 [--skip-tests]" >&2
      exit 2
      ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

MAIN_SRC_DIR="${REPO_ROOT}/android/helper/src/main/java"
TEST_SRC_DIR="${REPO_ROOT}/android/helper/src/test/java"
PROGUARD_CONF="${REPO_ROOT}/android/helper/proguard.pro"
OUT_DEX="${REPO_ROOT}/assets/helper/helper.dex"

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
if [[ ! -d "$SDK_ROOT" ]]; then
  echo "ERROR: Android SDK directory not found at: $SDK_ROOT" >&2
  exit 1
fi

# Resolve android.jar (prefer android-36, otherwise pick highest available API level)
ANDROID_JAR=""
if [[ -f "${SDK_ROOT}/platforms/android-36/android.jar" ]]; then
  ANDROID_JAR="${SDK_ROOT}/platforms/android-36/android.jar"
else
  while IFS= read -r candidate; do
    ANDROID_JAR="$candidate"
  done < <(find "${SDK_ROOT}/platforms" -maxdepth 2 -name "android.jar" 2>/dev/null | sort -V)
fi

if [[ -z "$ANDROID_JAR" || ! -f "$ANDROID_JAR" ]]; then
  echo "ERROR: No platforms/android-*/android.jar found under $SDK_ROOT" >&2
  exit 1
fi

# Resolve d8 (prefer highest version >= 35.0.0) and its bundled d8.jar (contains R8)
D8_BIN=""
while IFS= read -r candidate; do
  if [[ -x "$candidate" ]]; then
    D8_BIN="$candidate"
  fi
done < <(find "${SDK_ROOT}/build-tools" -maxdepth 2 -name "d8" 2>/dev/null | sort -V)

if [[ -z "$D8_BIN" || ! -x "$D8_BIN" ]]; then
  echo "ERROR: No executable build-tools/*/d8 found under $SDK_ROOT" >&2
  exit 1
fi

D8_JAR="$(dirname "$D8_BIN")/lib/d8.jar"
JAVAC_BIN="${JAVAC:-javac}"
JAVA_BIN="${JAVA:-java}"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/vyspot-helper-build.XXXXXX")"
cleanup() {
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

MAIN_CLASSES_DIR="${TMP_DIR}/classes-main"
TEST_CLASSES_DIR="${TMP_DIR}/classes-test"
DEX_OUT_DIR="${TMP_DIR}/dex"
mkdir -p "$MAIN_CLASSES_DIR" "$TEST_CLASSES_DIR" "$DEX_OUT_DIR"

mapfile -t MAIN_SOURCES < <(find "$MAIN_SRC_DIR" -type f -name "*.java" | sort)
if [[ "${#MAIN_SOURCES[@]}" -eq 0 ]]; then
  echo "ERROR: No Java sources found under $MAIN_SRC_DIR" >&2
  exit 1
fi

echo "[vyspot-helper] SDK:         $SDK_ROOT"
echo "[vyspot-helper] android.jar: $ANDROID_JAR"
echo "[vyspot-helper] d8:          $D8_BIN"
echo "[vyspot-helper] Compiling ${#MAIN_SOURCES[@]} helper Java sources (--release 17)..."

"$JAVAC_BIN" \
  --release 17 \
  -encoding UTF-8 \
  -Xlint:all,-serial \
  -cp "$ANDROID_JAR" \
  -d "$MAIN_CLASSES_DIR" \
  "${MAIN_SOURCES[@]}"

if [[ "$RUN_TESTS" -eq 1 ]]; then
  mapfile -t TEST_SOURCES < <(find "$TEST_SRC_DIR" -type f -name "*.java" | sort)
  if [[ "${#TEST_SOURCES[@]}" -eq 0 ]]; then
    echo "ERROR: No test Java sources found under $TEST_SRC_DIR" >&2
    exit 1
  fi
  echo "[vyspot-helper] Compiling and running host JVM unit tests..."
  "$JAVAC_BIN" \
    --release 17 \
    -encoding UTF-8 \
    -cp "${MAIN_CLASSES_DIR}:${ANDROID_JAR}" \
    -d "$TEST_CLASSES_DIR" \
    "${TEST_SOURCES[@]}"

  "$JAVA_BIN" -ea \
    -cp "${TEST_CLASSES_DIR}:${MAIN_CLASSES_DIR}:${ANDROID_JAR}" \
    com.vyto4ka.vyspot.helper.HelperUnitTest
fi

mapfile -t CLASS_FILES < <(find "$MAIN_CLASSES_DIR" -type f -name "*.class" | sort)

if [[ -f "$D8_JAR" && -f "$PROGUARD_CONF" ]]; then
  echo "[vyspot-helper] Shrinking and packaging ${#CLASS_FILES[@]} class files into DEX via R8 (--min-api 26)..."
  "$JAVA_BIN" -cp "$D8_JAR" com.android.tools.r8.R8 \
    --release \
    --min-api 26 \
    --lib "$ANDROID_JAR" \
    --pg-conf "$PROGUARD_CONF" \
    --output "$DEX_OUT_DIR" \
    "${CLASS_FILES[@]}"
else
  echo "[vyspot-helper] d8.jar or proguard.pro unavailable; falling back to d8 (--min-api 26)..."
  "$D8_BIN" \
    --release \
    --min-api 26 \
    --lib "$ANDROID_JAR" \
    --output "$DEX_OUT_DIR" \
    "${CLASS_FILES[@]}"
fi

if [[ ! -s "${DEX_OUT_DIR}/classes.dex" ]]; then
  echo "ERROR: DEX compiler did not produce classes.dex" >&2
  exit 1
fi

mkdir -p "$(dirname "$OUT_DEX")"
cp -f "${DEX_OUT_DIR}/classes.dex" "$OUT_DEX"

DEX_MAGIC="$(head -c 4 "$OUT_DEX" | od -An -tx1 | tr -d ' \n')"
if [[ "$DEX_MAGIC" != "6465780a" ]]; then
  echo "ERROR: Invalid DEX magic header in $OUT_DEX ($DEX_MAGIC)" >&2
  exit 1
fi

DEX_SIZE="$(wc -c < "$OUT_DEX" | tr -d ' ')"
printf '[vyspot-helper] Built %s (%s bytes, magic=dex\\n)\n' "${OUT_DEX}" "${DEX_SIZE}"
