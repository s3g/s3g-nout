# Developing s3g SLAB

For shared Thor controls, layout measurements and on-device comparison checks, see the [Thor GUI style guide](https://github.com/s3g/s3g-rout/blob/main/THOR_GUI_STYLE.md).

## Build Corpus for the AYN Thor

Use Bash, Zsh, JDK 17, Android SDK Platform 34, Build Tools 34.0.0, NDK
30.0.16248370, and `zip`. Set `ANDROID_SDK_ROOT` if the SDK is outside its
default location. FluCoMa and Eigen headers are included in `corpus/third_party`.

Run `./scripts/build.sh` from the repository root. It builds the same Corpus APK
as `./scripts/build-thor.sh` and prints the path to the signed APK in `build/`.
The package ID is `com.s3g.nout.thor`. Set `NOUT_DEBUG_KEYSTORE` to the existing
Thor development key if it is outside `.debug/debug.keystore`. An in-place Android
update requires the installed package's signing identity.

Install the printed APK with `adb install --no-streaming -r path/to/nout.apk`.

## Checks

Run `./corpus/scripts/test-material.sh` to exercise sample analysis and
corpus playback. On the Thor, check an import, engine audition and load, and a
Control Clip recording with touch and the controller.

Preview the [manual](docs/index.html) with `python3 -m http.server 8000 --directory docs`.
