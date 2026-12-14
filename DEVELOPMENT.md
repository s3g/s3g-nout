# Developing s3g NOUT

## Build for the AYN Thor

Use Bash, JDK 17, Android SDK Platform 34, Build Tools 34.0.0, `zip`,
CMake, and Android NDK `30.0.16248370`. Oboe is vendored. Set `JAVA_HOME` or
`ANDROID_SDK_ROOT` if the tools live outside their standard locations.

```sh
./scripts/build.sh
adb install --no-streaming -r build/s3g-nout-release.apk
```

Both `build.sh` and `build-thor.sh` build the `com.s3g.nout.thor` package.

A fresh checkout generates a local signing key under `.debug/`. An
Android update must use the certificate of the installed package. Set
`NOUT_KEYSTORE`, `NOUT_KEY_ALIAS`, `NOUT_STORE_PASSWORD`, and
`NOUT_KEY_PASSWORD` to use a different signing configuration.

## Audio checks

```sh
./scripts/test-dsp-stress.sh
bash ./scripts/test-native-host.sh
./scripts/test-dsp-stress-android.sh
```

The Thor APK includes the native C++ engine and Oboe. Build the shared
library separately with `./scripts/build-native.sh`. See the
[native-audio roadmap](docs/native-audio-roadmap.md) for the migration
history, compatibility constraints, and audio acceptance checks.

## Archived tablet build

Use `./scripts/build.sh --legacy-tablet` to recreate the experimental
`com.s3g.nout` APK at `build/s3g-nout.apk`. Its app data and version
sequence are separate from the Thor package.

The [Audiohub overlay script](scripts/audiohub-overlay.py) is specific to
the tested LineageOS 21 system library on the Samsung SM-T700. Its
temporary overlay limits USB audio to 48 kHz. Use `status` to inspect the
overlay or `remove` to restore the stock behavior. A reboot clears the
overlay.

## Manual

The [manual](docs/index.html) is plain HTML and CSS. Preview it with
`python3 -m http.server 8000 --directory docs`. GitHub Pages serves
`main` from `/docs`.
