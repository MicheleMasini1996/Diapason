# Diapason

Android app for music practice (UI in English, Italian and French): tuner, sung-note graph, piano,
metronome, song library with a slow-down/transpose player, high-quality recorder, and AI voice/base
separation.

## Build and install

Tools live outside the repo (no sudo): JDK 21 in `~/Android/jdk`, Android SDK in `~/Android/sdk`.

```bash
export JAVA_HOME=~/Android/jdk ANDROID_HOME=~/Android/sdk
./gradlew :app:assembleRelease -Pabi=arm64-v8a      # optimised APK for the phone
~/Android/sdk/platform-tools/adb install -r app/build/outputs/apk/release/app-release.apk
```

`-Pabi=arm64-v8a` builds the native code for one phone type only (faster, lighter). Builds are
kept small on purpose (`gradle.properties`): run one heavy job at a time on this PC.

## Tests

- `./gradlew :app:testDebugUnitTest :separation:test` — PC tests (pitch, metronome timing,
  FLAC encoder checked bit-exact against `ffmpeg`, separation maths).
- `./gradlew :separation:test -PsepTestDir=<dir>` — runs the real separation model on the PC and
  compares with the Python reference (needs `model.onnx` and reference clips in `<dir>`).
- `./gradlew :app:testDebugUnitTest --tests '*TuningFilesTest' --rerun -PtuningTestDir=<dir> -i` —
  prints the measured tuning of real recordings (mono float32 files named `name@44100.f32`).
- `./gradlew :app:testDebugUnitTest --tests '*MicFilesTest' --rerun -PmicTestDir=<dir> -i` —
  plays raw microphone recordings (`name@48000.f32`) through the tuner and prints the notes the
  needle would show, with their times.
- Device tests: install `app-debug.apk` and `app-debug-androidTest.apk`, then
  `adb shell am instrument -w -e class it.michele.diapason.<Test> it.michele.diapason.test/androidx.test.runner.AndroidJUnitRunner`.
  Do not use `connectedAndroidTest`: it uninstalls the app and wipes the library.

## Layout

- `app/` — the Android app (`audio/` engines, `library/` storage, `ui/` screens).
- `separation/` — pure Kotlin signal processing for vocal separation (MDX-Net, STFT, resampler).
- `third_party/rubberband/` — Rubber Band Library v4 (GPL), time-stretching and pitch-shifting.

## Licences

The app is GPL-3.0 (`LICENSE`); credits and third-party licences are in `NOTICE.md`.

## Signing and sharing the app

Release builds are signed with `~/Documents/App/Diapason-chiave-firma/diapason.keystore` (a copy of
the original debug key). Keep a second copy of that file somewhere safe (cloud, USB stick):
without it, new versions cannot be installed over a friend's copy without uninstalling it, which
deletes their library. The build falls back to the PC's own debug key if the file is missing.

```bash
./gradlew :app:assembleRelease          # every phone (arm64 and armv7); add -Pabi=x86_64 for emulators
git archive --format=zip -o ../Diapason-sorgenti.zip HEAD   # the source, to give with the app
```
