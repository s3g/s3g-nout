#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_ROOT" ]]; then
    case "$(uname -s)" in
        Darwin) SDK_ROOT="$HOME/Library/Android/sdk" ;;
        *) SDK_ROOT="$HOME/Android/Sdk" ;;
    esac
fi
NDK_VERSION="${NOUT_NDK_VERSION:-30.0.16248370}"
NDK_ROOT="$SDK_ROOT/ndk/$NDK_VERSION"
BUILD_DIR="$APP_DIR/build/native/arm64-v8a"

if [[ ! -f "$NDK_ROOT/build/cmake/android.toolchain.cmake" ]]; then
    printf 'Install Android NDK %s in %s.\n' "$NDK_VERSION" "$NDK_ROOT" >&2
    exit 1
fi
if [[ ! -f "$APP_DIR/third_party/oboe/include/oboe/Oboe.h" ]]; then
    printf 'Vendored Oboe 1.11.0 is missing from third_party/oboe.\n' >&2
    exit 1
fi

cmake -S "$APP_DIR" -B "$BUILD_DIR" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release
cmake --build "$BUILD_DIR" --target nout_native --parallel

printf 'Built %s/libnout_native.so\n' "$BUILD_DIR"

