#!/bin/zsh
set -euo pipefail
app_dir="${0:A:h:h}"
source "$app_dir/scripts/jdk.sh"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
android_jar="$sdk/platforms/android-34/android.jar"
scratch="$(mktemp -d)"
trap 'rm -r -- "$scratch"' EXIT
jni_platform=darwin
suffix=dylib
if [[ "$OSTYPE" != darwin* ]]; then jni_platform=linux; suffix=so; fi
c++ -std=c++17 -O2 -shared -fPIC -DEIGEN_MPL2_ONLY \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/$jni_platform" \
    -I"$app_dir/third_party/flucoma-core/include" -I"$app_dir/third_party/eigen" \
    -o "$scratch/libnout_material.$suffix" "$app_dir/native/material/"{NoutMaterial,NoutSpectral,thru_sample_analysis}.cpp
mkdir -p "$scratch/classes"
javac --release 8 -encoding UTF-8 -classpath "$android_jar" -d "$scratch/classes" \
    "$app_dir"/src/com/s3g/finder/*.java "$app_dir"/src/gesture/com/s3g/midixy/*.java "$app_dir"/src/com/s3g/midixy/*.java "$app_dir/tests/NoutMaterialSmoke.java" "$app_dir/tests/SlabEngineTravelTest.java" "$app_dir/tests/SlabStereoFxTest.java" "$app_dir/tests/SlabFieldSpectrumTest.java"
java -Djava.library.path="$scratch" -cp "$scratch/classes:$android_jar" com.s3g.midixy.NoutMaterialSmoke "$scratch" "$app_dir/tests/fixtures"
java -Djava.library.path="$scratch" -cp "$scratch/classes:$android_jar" com.s3g.midixy.SlabEngineTravelTest
java -Djava.library.path="$scratch" -cp "$scratch/classes:$android_jar" com.s3g.midixy.SlabStereoFxTest "$app_dir/tests/fixtures/v38.scene"
java -Djava.library.path="$scratch" -cp "$scratch/classes:$android_jar" com.s3g.midixy.SlabFieldSpectrumTest
