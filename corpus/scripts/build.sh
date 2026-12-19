#!/bin/zsh
set -euo pipefail
app_dir="${0:A:h:h}"
source "$app_dir/scripts/jdk.sh"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
build_tools="$sdk/build-tools/34.0.0"
android_jar="$sdk/platforms/android-34/android.jar"
[[ -f "$android_jar" && -x "$build_tools/apksigner" ]]
ndk="${NOUT_NDK_ROOT:-$sdk/ndk/30.0.16248370}"
compilers=("$ndk"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android26-clang++(N))
if (( ${#compilers} != 1 )); then
    print -u2 "Set NOUT_NDK_ROOT to the Android NDK."
    exit 1
fi
build_dir="${NOUT_BUILD_DIR:-$app_dir/build}"
mkdir -p "$build_dir"
stage="$(mktemp -d "$build_dir/staging.XXXXXXXX")"
trap 'rm -r -- "$stage"' EXIT
mkdir -p "$stage"/{classes,dex,generated,lib/arm64-v8a}
cp -R "$app_dir/assets" "$stage/assets"
cp "$app_dir/LICENSE" "$stage/assets/licenses/NOUT-BSD-3-Clause.txt"
cp "$app_dir/third_party/eigen/COPYING.MPL2" "$stage/assets/licenses/"
if [[ -f "$ndk/NOTICE.toolchain" ]]; then
    cp "$ndk/NOTICE.toolchain" "$stage/assets/licenses/Android-NDK-NOTICE.toolchain.txt"
fi
cxx="${compilers[1]}"
native_flags=(-std=c++17 -O3 -shared -static-libstdc++ -fvisibility=hidden -Wl,-z,max-page-size=16384)
"$cxx" "${native_flags[@]}" -o "$stage/lib/arm64-v8a/librout_drums.so" "$app_dir/native/RoutNativeDrums.cpp"
"$cxx" "${native_flags[@]}" -DEIGEN_MPL2_ONLY \
    -I"$app_dir/third_party/flucoma-core/include" -I"$app_dir/third_party/eigen" \
    -o "$stage/lib/arm64-v8a/libnout_material.so" \
    "$app_dir/native/material/"{NoutMaterial,NoutSpectral,thru_sample_analysis}.cpp
"${cxx:h}/llvm-strip" --strip-unneeded "$stage"/lib/arm64-v8a/*.so
cache="${NOUT_SHIZUKU_CACHE:-$build_dir/shizuku}"
bash "$app_dir/scripts/shizuku-deps.sh" "$cache"
classpath="$android_jar:$cache/annotation-1.3.0.jar"
libraries=()
for artifact in api provider shared aidl; do
    library="$stage/$artifact.jar"
    unzip -p "$cache/$artifact-13.1.5.aar" classes.jar > "$library"
    libraries+=("$library")
    classpath="$classpath:$library"
done
"$build_tools/aidl" -o"$stage/generated" "$app_dir/src/aidl/com/s3g/midixy/IRoutUsbMidi.aidl"
javac --release 8 -encoding UTF-8 -classpath "$classpath" -d "$stage/classes" \
    "$app_dir"/src/com/s3g/finder/*.java "$app_dir"/src/com/s3g/midixy/*.java "$app_dir"/src/thor/com/s3g/midixy/*.java \
    "$stage"/generated/com/s3g/midixy/*.java
jar cf "$stage/classes.jar" -C "$stage/classes" .
"$build_tools/d8" --min-api 26 --lib "$android_jar" --output "$stage/dex" "$stage/classes.jar" "${libraries[@]}"
"$build_tools/aapt2" compile --dir "$app_dir/res" -o "$stage/resources.zip"
"$build_tools/aapt2" link --auto-add-overlay -R "$stage/resources.zip" --manifest "$app_dir/AndroidManifest.xml" \
    -A "$stage/assets" -I "$android_jar" --min-sdk-version 26 --target-sdk-version 34 \
    --version-code 102 --version-name 0.15.0-test.40 -o "$stage/nout.apk"
zip -q -j "$stage/nout.apk" "$stage/dex/classes.dex"
(cd "$stage" && zip -q nout.apk lib/arm64-v8a/*.so)
"$build_tools/zipalign" -f -p 4 "$stage/nout.apk" "$stage/aligned.apk"
key="${NOUT_DEBUG_KEYSTORE:-$app_dir/../.debug/debug.keystore}"
if [[ ! -f "$key" ]]; then
    print -u2 "Set NOUT_DEBUG_KEYSTORE to the NOUT Thor signing key."
    exit 1
fi
apk="$build_dir/s3g-slab-0.15.0-test.40.apk"
"$build_tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android \
    --out "$apk" "$stage/aligned.apk"
"$build_tools/apksigner" verify "$apk"
print "$apk"
