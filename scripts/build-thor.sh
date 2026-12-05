#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)

NOUT_APK_NAME=s3g-nout-release.apk \
NOUT_MANIFEST="$APP_DIR/AndroidManifest-thor.xml" \
NOUT_RESOURCES="$APP_DIR/res" \
NOUT_VERSION_CODE=51 \
NOUT_VERSION_NAME=0.9.28 \
NOUT_NATIVE_AUDIO=1 \
    "$APP_DIR/scripts/build.sh"
