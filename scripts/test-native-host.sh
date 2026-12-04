#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
STAGING=$(mktemp -d "${TMPDIR:-/tmp}/nout-native-host.XXXXXXXX")
trap 'rm -r -- "$STAGING"' EXIT

case "$(uname -s)" in
    Darwin)
        SDK_DEFAULT="$HOME/Library/Android/sdk"
        JNI_PLATFORM=darwin
        LINK_FLAGS=(-dynamiclib)
        LIBRARY=libnout_native.dylib
        if [[ -z "${JAVA_HOME:-}" ]]; then
            if jdk=$(/usr/libexec/java_home -v 17 2>/dev/null); then
                JAVA_HOME="$jdk"
            elif command -v brew >/dev/null && jdk=$(brew --prefix openjdk@17 2>/dev/null); then
                JAVA_HOME="$jdk/libexec/openjdk.jdk/Contents/Home"
            fi
        fi
        ;;
    Linux)
        SDK_DEFAULT="$HOME/Android/Sdk"
        JNI_PLATFORM=linux
        LINK_FLAGS=(-shared -fPIC)
        LIBRARY=libnout_native.so
        if [[ -z "${JAVA_HOME:-}" ]]; then
            JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
        fi
        ;;
    *) printf 'Run this test on macOS or Linux.\n' >&2; exit 1 ;;
esac

ANDROID_JAR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$SDK_DEFAULT}}/platforms/android-34/android.jar"
if [[ ! -x "${JAVA_HOME:-}/bin/javac" || ! -f "$ANDROID_JAR" ]]; then
    printf 'This test requires JDK 17 and Android SDK Platform 34.\n' >&2
    exit 1
fi

"${CXX:-c++}" -std=c++17 -O2 -ffp-contract=off -Wall -Wextra -Wpedantic -Werror "${LINK_FLAGS[@]}" \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/$JNI_PLATFORM" \
    "$APP_DIR/native/nout_native.cpp" "$APP_DIR/native/nout_engine.cpp" \
    "$APP_DIR/native/nout_dsp.cpp" "$APP_DIR/native/nout_reference.cpp" \
    "$APP_DIR/native/nout_output_bus.cpp" \
    "$APP_DIR/native/nout_layers.cpp" \
    "$APP_DIR/native/nout_sample_analysis.cpp" \
    -o "$STAGING/$LIBRARY"
"$JAVA_HOME/bin/javac" --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR" \
    -d "$STAGING/classes" "$APP_DIR/src/com/s3g/nout/"*.java
"$JAVA_HOME/bin/java" -Djava.library.path="$STAGING" -classpath "$STAGING/classes:$ANDROID_JAR" \
    com.s3g.nout.NoutNative
