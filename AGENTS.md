# Diapason — notes for Claude

Android app for music practice, in Kotlin with Jetpack Compose: tuner, live graph of the sung
notes, piano (recorded grand piano), metronome, song library with a slow-down/transpose player (Rubber Band), high-quality
recorder, takes sung over a song's base, AI voice/base separation (Kim_Vocal_2 through ONNX
Runtime, downloaded at first use) and singing scores. UI in English, Italian and French. The
owner uses it with his band's rehearsal recordings, on his own phone, with his real library.

Talk to the owner in simple English (short sentences, terms explained, the why of each change)
and describe the plan before changing anything beyond a trivial fix.

## Layout

- `app/src/main/java/it/michele/diapason/`
  - `audio/pitch` — pitch detector (McLeod method) and note names (`NoteMath`).
  - `audio/mic` — live pitch; `PitchTrack`, the notes of a file, saved next to it as `.pitch`.
  - `audio/player` — `PlayerEngine` (song player: speed, pitch, stems, loops, soft cuts).
  - `audio/recorder` — recorder, FLAC encoder, `TakeController` (takes over the base).
  - `audio/analysis` — `KeyTrack` (key of the base), `Tuning` (the band's A), `SungNotes` (held
    notes), `SingingScorer`, and `SingingCoach`, which works all this out in the background.
  - `audio/separation`, `audio/metronome`, `audio/edit` (cutting files without re-encoding).
  - `audio/piano` — the Piano tab's sound: `PianoSynth` (many notes from recordings, damper,
    pedal, limiter), `PianoSamples` (the 30 notes in `assets/piano`, decoded once into the cache
    folder), `PianoPlayer` (low-latency output).
  - `library` — `LibraryRepository`: one `library.json` plus files under `filesDir/library`
    (audio, takes, recordings, waveforms, analysis caches, documents); sharing packages.
  - `ui` — screens (tuner, voice, piano, library, metronome, settings) and shared components
    (`NoteLanesGraph` draws the notes; `RecordedNotesGraph` adds swipe, pinch and tap;
    `ActionSheet` is the menu that comes up from the bottom, `SendSheet` the one with the ways to
    send something).
  - `ui/library` — the library. `LibraryHome` shows its lists one at a time, all with the same
    rows (`LibraryRow`): one row for each song, however many versions it has. What the list of
    songs shows is worked out in `SongList`, tested on the PC. A song has one page, `SongScreen`:
    title, version and player always in view, and four parts that take turns in the middle
    (`ListenTab`, `VoicesTab`, `RecordTab`, `TextTab`). Its ⋮ menu is the same on its page, in
    the list and in a folder: it is in `SongDialogs`. The recordings of the Voice tab are listed
    here too, with the takes of the songs (`RecordingList`): their page and their menu are those
    of `ui/voice` (`RecordingPlayerPage`, `RecordingDialogs`).
- `separation/` — pure Kotlin signal processing for the separation, testable on the PC.
- `third_party/rubberband/` — Rubber Band Library (GPL). The app is GPL-3.0 (`NOTICE.md`).
- Texts: `app/src/main/res/values{,-it,-fr}/strings_*.xml`. Every new text goes in all three.

## Build and test

```bash
export JAVA_HOME=~/Android/jdk ANDROID_HOME=~/Android/sdk
./gradlew :app:testDebugUnitTest :separation:test      # PC tests
./gradlew :app:assembleDebug -Pabi=arm64-v8a           # quick build for the phone
```

- Run one heavy Gradle job at a time (the PC is shared with other work).
- PC checks on real audio (skipped without the property; see `README.md`): `-PsepTestDir`
  (separation model) and `-PtuningTestDir` (tuning of recordings). Gradle does not rerun a test
  task when only the property changes: add `--rerun`.

## The phone holds the real library

- Never run `connectedAndroidTest`: it uninstalls the app and wipes the library.
- Debug and release builds are signed with the same key (`diapason.keystore`, kept outside git),
  so `adb install -r` of either keeps the data. With a debug build installed, the library can be
  read (only read) with `adb exec-out run-as it.michele.diapason cat files/library/<path>`.
- When checking the UI: navigate and look (`adb exec-out screencap -p`, `adb shell input`); do
  not save, delete or send anything in the library without asking.
- Leave a release build installed at the end.
- The phone's Download folder always holds the APK of the latest version, and nothing older
  (see "Releasing a version" below, steps 3 and 4 — never skip them).

## Releasing a version (when a change is finished)

Every new version must end up on the owner's phone: installed over the old one, and as the only
Diapason APK in the Download folder (steps 3 and 4). Never skip them.

1. Raise `versionCode` (+1) and `versionName` (+0.1) in `app/build.gradle.kts`: friends' copies
   only update over a higher code.
2. Build for every phone (arm64 and armv7, no `-Pabi`): `./gradlew :app:assembleRelease`.
3. Install it on the phone: `adb install -r app/build/outputs/apk/release/app-release.apk`.
4. Put it in the phone's Download folder as `Diapason-<version>.apk` (e.g. `Diapason-2.5.apk`),
   replacing the old one:
   ```bash
   adb push app/build/outputs/apk/release/app-release.apk /sdcard/Download/Diapason-2.5.apk
   adb shell rm /sdcard/Download/Diapason-2.4.apk
   ```
   Then check the Download folder holds exactly one Diapason APK, and that it is the new one:
   `adb shell ls /sdcard/Download | grep -i diapason`. Never leave an older one behind.
5. Commit on `master` (title: what changed, then `; version 2.x`; body: one bullet per change,
   in plain words) and push to `origin`.

## Conventions

- Match the surrounding code: simple-English KDoc saying what a thing is for, comments saying
  why, names and idioms as in the file.
- Results saved in the library carry a version (`KeyTrack.VERSION`, `SingingScore.VERSION`,
  `Tuning.VERSION`): raise it when the method changes, so old results are worked out again.
- Reuse the app's existing controls (e.g. the Songs tab's rows of versions) instead of new ones.
- The sung notes are compared with the base's own A when its tuning is clear, else with the A
  of the Settings (`TuningReference`). Measured on the owner's files (Oct 2026): bands at A =
  435–441 Hz; the notes of a band agree within 2–13 cents, those of a voice alone 17–29. The
  voice tolerance starts at 10 cents: finer would show the band's own unevenness.
