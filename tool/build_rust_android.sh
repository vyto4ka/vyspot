#!/usr/bin/env bash
set -euo pipefail

ABI_ARG="${1:-all}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
RUST_CRATE_DIR="${REPO_ROOT}/rust/vyspot-dataplane"
JNI_LIBS_DIR="${REPO_ROOT}/android/app/src/main/jniLibs"

if [[ -d "/opt/cargo/bin" ]]; then
    export PATH="/opt/cargo/bin:${PATH}"
fi
if [[ -d "${HOME}/.cargo/bin" ]]; then
    export PATH="${HOME}/.cargo/bin:${PATH}"
fi

resolve_ndk() {
    if [[ -n "${ANDROID_NDK_HOME:-}" && -d "${ANDROID_NDK_HOME}" ]]; then
        printf '%s\n' "${ANDROID_NDK_HOME}"
        return 0
    fi
    if [[ -d "/opt/android-sdk/ndk/28.2.13676358" ]]; then
        printf '%s\n' "/opt/android-sdk/ndk/28.2.13676358"
        return 0
    fi
    local sdk_root="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
    if [[ -d "${sdk_root}/ndk" ]]; then
        local latest
        latest="$(find "${sdk_root}/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
        if [[ -n "${latest}" && -d "${latest}" ]]; then
            printf '%s\n' "${latest}"
            return 0
        fi
    fi
    return 1
}

if ! NDK_PATH="$(resolve_ndk)"; then
    echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME or install NDK under ANDROID_SDK_ROOT/ndk." >&2
    exit 1
fi
export ANDROID_NDK_HOME="${NDK_PATH}"

TARGET_ARGS=()
EXPECTED_ABIS=()
case "${ABI_ARG}" in
    arm64-v8a)
        TARGET_ARGS=(-t arm64-v8a)
        EXPECTED_ABIS=(arm64-v8a)
        ;;
    armeabi-v7a)
        TARGET_ARGS=(-t armeabi-v7a)
        EXPECTED_ABIS=(armeabi-v7a)
        ;;
    all)
        TARGET_ARGS=(-t arm64-v8a -t armeabi-v7a)
        EXPECTED_ABIS=(arm64-v8a armeabi-v7a)
        ;;
    *)
        echo "Usage: $0 [arm64-v8a|armeabi-v7a|all]" >&2
        exit 1
        ;;
esac

mkdir -p "${JNI_LIBS_DIR}"

echo "Building vyspot_dataplane (${ABI_ARG}) using NDK: ${ANDROID_NDK_HOME}"

# cargo-ndk 4.1.2 runs cargo metadata in current working directory
cd "${RUST_CRATE_DIR}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:+${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS} }-C link-arg=-Wl,-z,max-page-size=16384"
cargo ndk "${TARGET_ARGS[@]}" -P 26 -o "${JNI_LIBS_DIR}" build --release

for abi in "${EXPECTED_ABIS[@]}"; do
    so_file="${JNI_LIBS_DIR}/${abi}/libvyspot_dataplane.so"
    if [[ ! -f "${so_file}" ]]; then
        echo "ERROR: Expected output missing: ${so_file}" >&2
        exit 1
    fi
    ls -lh "${so_file}"
done
