#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
STAGING=$(mktemp -d "${TMPDIR:-/tmp}/nout-dsp-stress.XXXXXXXX")
trap 'rm -r -- "$STAGING"' EXIT

if [[ -z "${JAVA_HOME:-}" ]]; then
    if jdk=$(/usr/libexec/java_home -v 17 2>/dev/null); then
        export JAVA_HOME="$jdk"
    elif command -v brew >/dev/null && jdk=$(brew --prefix openjdk@17 2>/dev/null) \
            && [[ -x "$jdk/libexec/openjdk.jdk/Contents/Home/bin/javac" ]]; then
        export JAVA_HOME="$jdk/libexec/openjdk.jdk/Contents/Home"
    fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

javac --release 17 -encoding UTF-8 -d "$STAGING" \
    "$APP_DIR/src/com/s3g/nout/NoutPerformance.java" \
    "$APP_DIR/src/com/s3g/nout/NoutResampler.java" \
    "$APP_DIR/src/com/s3g/nout/NoutWave.java" \
    "$APP_DIR/src/com/s3g/nout/NoutPlayback.java" \
    "$APP_DIR/src/com/s3g/nout/NoutHeadVisual.java" \
    "$APP_DIR/src/com/s3g/nout/NoutWavesets.java" \
    "$APP_DIR/src/com/s3g/nout/NoutFormant.java" \
    "$APP_DIR/src/com/s3g/nout/NoutPulsar.java" \
    "$APP_DIR/src/com/s3g/nout/NoutStretch.java" \
    "$APP_DIR/src/com/s3g/nout/NoutJoystickGate.java" \
    "$APP_DIR/src/com/s3g/nout/NoutMotionTake.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerMotion.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerField.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerVolume.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerPatch.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerBlur.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerPitch.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerTone.java" \
    "$APP_DIR/src/com/s3g/nout/NoutLayerEffects.java" \
    "$APP_DIR/src/com/s3g/nout/NoutEffects.java" \
    "$APP_DIR/src/com/s3g/nout/NoutRenderProfile.java" \
    "$APP_DIR/src/com/s3g/nout/NoutEngine.java" \
    "$APP_DIR/src/com/s3g/nout/NoutDspStress.java"

java -cp "$STAGING" com.s3g.nout.NoutDspStress
