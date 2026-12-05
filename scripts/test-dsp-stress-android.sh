#!/usr/bin/env bash
set -euo pipefail

PACKAGE=${1:-com.s3g.nout.thor}
APK=$(adb shell pm path "$PACKAGE" | tr -d '\r' | sed -n 's/^package://p' | head -1)
if [[ -z "$APK" ]]; then
    printf 'Package %s is not installed.\n' "$PACKAGE" >&2
    exit 1
fi

if [[ "${2:-}" != --profile ]]; then
    adb shell "CLASSPATH=$APK app_process /system/bin com.s3g.nout.NoutDspStress"
fi
if [[ "$PACKAGE" == com.s3g.nout.thor ]]; then
    LIB="${APK%/*}/lib/arm64/libnout_native.so"
    OUTPUT_FLAG=
    case "${2:-}" in --output|--profile) OUTPUT_FLAG=$2 ;; esac
    adb shell "CLASSPATH=$APK app_process /system/bin com.s3g.nout.NoutNative $LIB $OUTPUT_FLAG"
fi
adb shell dumpsys thermalservice | sed -n '/Thermal Status:/p'
