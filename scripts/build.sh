#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
BUILD_DIR="$APP_DIR/build"
APK_NAME=s3g-nout.apk
VERSION_CODE=11
VERSION_NAME=0.11
MIN_SDK=26

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_ROOT" ]]; then
    case "$(uname -s)" in
        Darwin) SDK_ROOT="$HOME/Library/Android/sdk" ;;
        *) SDK_ROOT="$HOME/Android/Sdk" ;;
    esac
fi
BUILD_TOOLS="$SDK_ROOT/build-tools/34.0.0"
ANDROID_JAR="$SDK_ROOT/platforms/android-34/android.jar"
if [[ ! -f "$ANDROID_JAR" || ! -x "$BUILD_TOOLS/apksigner" ]]; then
    printf 'Install Android SDK Platform 34 and Build Tools 34.0.0 in %s.\n' "$SDK_ROOT" >&2
    exit 1
fi

if [[ -z "${JAVA_HOME:-}" && "$(uname -s)" == Darwin ]]; then
    if jdk=$(/usr/libexec/java_home -v 17 2>/dev/null); then
        export JAVA_HOME="$jdk"
    elif command -v brew >/dev/null && jdk=$(brew --prefix openjdk@17 2>/dev/null) \
            && [[ -x "$jdk/libexec/openjdk.jdk/Contents/Home/bin/javac" ]]; then
        export JAVA_HOME="$jdk/libexec/openjdk.jdk/Contents/Home"
    fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
if ! javac -version >/dev/null 2>&1; then
    printf 'Set JAVA_HOME to a JDK 17 installation or put its tools on PATH.\n' >&2
    exit 1
fi

mkdir -p "$BUILD_DIR"
STAGING=$(mktemp -d "$BUILD_DIR/staging.XXXXXXXX")
trap 'rm -r -- "$STAGING"' EXIT
mkdir -p "$STAGING/classes" "$STAGING/dex" "$STAGING/assets/capture"
cp "$APP_DIR/licenses/"*.txt "$STAGING/assets/"
cp "$APP_DIR/web/index.html" "$APP_DIR/web/style.css" "$APP_DIR/web/capture.js" "$STAGING/assets/capture/"

javac --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR" \
    -d "$STAGING/classes" "$APP_DIR/src/com/s3g/nout/"*.java
jar cf "$STAGING/classes.jar" -C "$STAGING/classes" .
"$BUILD_TOOLS/d8" --min-api "$MIN_SDK" --lib "$ANDROID_JAR" \
    --output "$STAGING/dex" "$STAGING/classes.jar"
"$BUILD_TOOLS/aapt2" link --manifest "$APP_DIR/AndroidManifest.xml" \
    -A "$STAGING/assets" -I "$ANDROID_JAR" --min-sdk-version "$MIN_SDK" \
    --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -o "$STAGING/with-dex.apk"
zip -q -j "$STAGING/with-dex.apk" "$STAGING/dex/classes.dex"
"$BUILD_TOOLS/zipalign" -f -p 4 "$STAGING/with-dex.apk" "$STAGING/aligned.apk"

KEYSTORE="${NOUT_KEYSTORE:-$APP_DIR/.debug/debug.keystore}"
KEY_ALIAS="${NOUT_KEY_ALIAS:-androiddebugkey}"
export NOUT_STORE_PASSWORD="${NOUT_STORE_PASSWORD:-android}"
export NOUT_KEY_PASSWORD="${NOUT_KEY_PASSWORD:-$NOUT_STORE_PASSWORD}"
if [[ ! -f "$KEYSTORE" ]]; then
    if [[ -n "${NOUT_KEYSTORE:-}" ]]; then
        printf 'Signing key not found at %s.\n' "$KEYSTORE" >&2
        exit 1
    fi
    mkdir -p -- "$(dirname -- "$KEYSTORE")"
    (
        umask 077
        keytool -genkeypair -keystore "$KEYSTORE" -alias "$KEY_ALIAS" \
            -storepass:env NOUT_STORE_PASSWORD -keypass:env NOUT_KEY_PASSWORD \
            -dname "CN=Android Debug,O=s3g,C=US" -keyalg RSA -keysize 2048 -validity 10000
    )
fi

"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:NOUT_STORE_PASSWORD --key-pass env:NOUT_KEY_PASSWORD \
    --out "$STAGING/$APK_NAME" "$STAGING/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --verbose "$STAGING/$APK_NAME"
mv -- "$STAGING/$APK_NAME" "$BUILD_DIR/$APK_NAME"
printf 'Built %s\n' "$BUILD_DIR/$APK_NAME"
