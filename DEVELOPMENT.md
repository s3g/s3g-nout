# Developing s3g NOUT

## Build Android packages

Use Bash, JDK 17, Android SDK Platform 34, Build Tools 34.0.0, and
`zip`. The Thor build also uses CMake and Android NDK `30.0.16248370`.
Oboe is vendored. Set `JAVA_HOME` or `ANDROID_SDK_ROOT` if the tools
live outside their standard locations.

```sh
./scripts/build-thor.sh
adb install --no-streaming -r build/s3g-nout-release.apk
```

The primary package is `com.s3g.nout.thor`. To build the experimental
older-hardware package `com.s3g.nout`, run `./scripts/build.sh`. Its
output is `build/s3g-nout.apk`. The two packages keep separate app data
and version sequences.

A fresh checkout generates a local signing key under `.debug/`. An
Android update must use the certificate of the installed package. Set
`NOUT_KEYSTORE`, `NOUT_KEY_ALIAS`, `NOUT_STORE_PASSWORD`, and
`NOUT_KEY_PASSWORD` to use a different signing configuration.

## Audio checks

```sh
./scripts/test-dsp-stress.sh
./scripts/test-native-host.sh
./scripts/test-dsp-stress-android.sh
```

The Thor APK includes the native C++ engine and Oboe. Build the shared
library separately with `./scripts/build-native.sh`. See the
[native-audio roadmap](docs/native-audio-roadmap.md) for the migration
history, compatibility constraints, and audio acceptance checks.

The [Audiohub overlay script](scripts/audiohub-overlay.py) is specific to
the tested LineageOS 21 system library on the Samsung SM-T700. Its
temporary overlay limits USB audio to 48 kHz. Use `status` to inspect the
overlay or `remove` to restore the stock behavior. A reboot clears the
overlay.

## Manual

The [manual](docs/index.html) is plain HTML and CSS. Preview it with
`python3 -m http.server 8000 --directory docs`. GitHub Pages serves
`main` from `/docs`.
