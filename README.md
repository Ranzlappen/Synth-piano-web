[![CI](https://github.com/Ranzlappen/Synth-piano-web/actions/workflows/ci-android.yml/badge.svg)](https://github.com/Ranzlappen/Synth-piano-web/actions/workflows/ci-android.yml)

# Synth Piano (Android)

A Kotlin/Compose port of [Ranzlappen/synth-piano](https://github.com/Ranzlappen/synth-piano), the Python tkinter synth. Touch keyboard, chord pads, score playback, USB-MIDI in, WAV recording. Real-time audio runs through Oboe on a C++ DSP core for sub-20ms latency.

## Quick Reference

```
./gradlew assembleDebug          # Debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease        # Release APK (needs signing config)
./gradlew bundleRelease          # Release AAB -> app/build/outputs/bundle/release/
./gradlew test                   # JVM unit tests
./gradlew connectedAndroidTest   # Instrumented tests (device/emulator required)
./gradlew lint                   # Android Lint
```

| Thing | Where |
| --- | --- |
| App entry | `app/src/main/java/io/github/ranzlappen/synthpiano/MainActivity.kt` |
| Compose UI | `app/src/main/java/io/github/ranzlappen/synthpiano/ui/` |
| JNI bridge | `app/src/main/java/io/github/ranzlappen/synthpiano/audio/NativeSynth.kt` |
| Native engine | `app/src/main/cpp/` |
| Bundled scores | `app/src/main/assets/scores/` |
| CI | `.github/workflows/ci-android.yml` |

## Features

- **Touch keyboard** — multi-touch, configurable octave span, transposition.
- **Synth voice** — band-limited (PolyBLEP) sine / square / saw / triangle oscillators plus a Karplus-Strong piano, multi-segment envelope editor with ADSR sliders, per-voice low-pass filter and drive, 16-voice polyphony with configurable pitch-bend range (±1…±24 semitones, Setup tab), an engine-wide LFO with independent vibrato / filter-wobble / tremolo depths (Sound tab, saved per preset), velocity-sensitive touch (strike position sets loudness), note-based stereo spread, and a master FX bus with chorus, ping-pong delay, and reverb.
- **Chord pads** — 11 user-assignable pads supporting maj / min / 7 / dim / sus chord qualities across all 12 roots.
- **Piano-roll score editor** — full Standard MIDI File (`.mid`) editor: tap to add notes, drag to move/resize, long-press to delete. Multi-channel content shown colour-coded; per-note velocity preserved. 4 demos bundled in `assets/scores/` (Ode to Joy, Twinkle Twinkle, Frère Jacques, Scarborough Fair).
- **Standard MIDI File I/O** — open and save `.mid` via the Storage Access Framework. Reader supports format 0 and 1 (multi-track flattened); writer always emits format 0. Backed by [ktmidi](https://github.com/atsushieno/ktmidi).
- **USB MIDI input** — plug a controller via OTG, no permission prompt needed. Handles running status and split messages from real hardware; note velocity, pitch bend (range configurable), sustain pedal (CC64), expression (CC11), mod wheel (CC1 → LFO vibrato), channel volume (CC7), filter cutoff / resonance (CC74 / CC71), All Sound Off / All Notes Off (CC120 / CC123), and channel aftertouch all reach the engine.
- **Hardware keyboard** — Bluetooth/USB QWERTY plays notes (defaults match the Python ASDFG layout, fully remappable in settings).
- **Recording** — capture the master output to a WAV file plus a sibling `.mid` of the live performance with microsecond timing. Files land under `Android/data/<package>/files/recordings/` (visible via the system Files app and USB MTP, no permissions). Pitch-bend and mod-wheel moves are captured into the `.mid` alongside sustain / expression / aftertouch. The Recordings list offers **Play on DJ deck** (loads the WAV straight into Deck A or B — in-app playback through the native DJ engine), Rename, in-app Share (WAV + MIDI sidecar), **Export to Downloads** (publishes to `Download/Synth Piano/` via MediaStore on Android 10+ so every file manager and music app sees it), and Delete with confirmation.
- **DJ turntable** — a two-deck mixer (Deck A / Deck B) on its own native Oboe engine (separate from the synth): tracks decode to PCM in memory, so the jog wheel really scratches while paused and nudges tempo while playing, and the pitch fader (±8/16/50%, center detent) is true vinyl — speed and pitch move together. Per deck: tap/drag-seekable waveform overview with cue and loop markers, 3-band EQ with full kill, a one-knob DJ filter (left = low-pass sweep, right = high-pass sweep, double-tap off), three hot-cue pads (tap to set / jump, long-press to clear), automatic BPM detection with a live pitch-scaled readout, manual loop (IN/LOOP/EXIT), CDJ-style cue, volume fader with VU meter, and load-progress/error feedback. Center crossfader (equal-power) plus master volume with VU. Playback survives tab switches and rotation; decks pause when the app is backgrounded. Load tracks via the file picker (no permission) or browse on-device audio (needs `READ_MEDIA_AUDIO` on Android 13+, `READ_EXTERNAL_STORAGE` below). Recently loaded tracks are remembered; tracks cap at 12 minutes per deck.
- **Material 3** dynamic theming, landscape-locked, responsive on tablets and foldables.

## Build & Development

### Prerequisites

- JDK 17 (Temurin recommended)
- Android SDK with `platform-android-36`, `build-tools-36.0.0`, `cmake 3.22.1`, `ndk 27.0.12077973`
- A real device for serious latency testing (emulators add ~80ms)

### First-time setup

```
git clone <this-repo>
cd Synth-piano-web
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug
```

### Run on a device

```
./gradlew installDebug
adb shell am start -n io.github.ranzlappen.synthpiano/.MainActivity
```

## Key Conventions

- **Audio thread is sacred.** No allocations, no JNI calls back to Java, no locks in the Oboe `onAudioReady` callback. State changes from Kotlin reach the engine via `std::atomic` + a lock-free SPSC ring of note events.
- **All DSP lives in `app/src/main/cpp/`.** Kotlin only orchestrates UI, persistence, MIDI, the WAV writer, and the SMF reader/writer. Synthesis math never round-trips through the JVM.
- **Score format is Standard MIDI File (`.mid`).** Read/written via [ktmidi](https://github.com/atsushieno/ktmidi) wrapped by `data/midi/SmfReader` and `SmfWriter`. The in-memory `MidiScore` keeps tempo map + notes + opaquely-preserved non-note events so unedited round-trip preserves CCs, time signature, etc.
- **Landscape-only** in the manifest. Compose code may assume `LocalConfiguration.current.screenWidthDp >= 480`.
- **Package ID is permanent** — `io.github.ranzlappen.synthpiano`. Do not rename without a Play Store migration plan.

## Deployment & CI/CD

| Workflow | Trigger | Scope | Deploys |
| --- | --- | --- | --- |
| `ci-android.yml` | push to `main`, push to `claude/**` / `release/**`, tag `v*`, pull_request | All paths | Build artifacts on every run; **auto-tags + publishes a GitHub Release on every push to `main`** (patch bump from latest tag); explicit `v*` tag pushes use the tag verbatim. Add `[skip release]` to a commit message to skip the auto-release. |

**What fires on a given change:**

| Change | CI | Deploy |
| --- | --- | --- |
| Source in `app/`, `gradle/`, root build files | ✓ | ✓ (artifacts) |
| Docs (`README.md`, `CLAUDE.md`) | — | — |
| Workflows (`.github/workflows/*.yml`) | ✓ | — |

**Concurrency**: CI cancels superseded runs per PR.

**Runtime versions**: JDK 17, Android SDK 36, NDK r27, Gradle 9.5.1.

**Required secrets** (for release-signed AAB on tags):

| Secret | Used for |
| --- | --- |
| `KEYSTORE_BASE64` | Base64-encoded `release.keystore` |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Signing key alias inside the keystore |
| `KEY_PASSWORD` | Password for the signing key |

To rotate: generate a new keystore, base64-encode it (`base64 -w0 release.keystore`), update all four secrets, then push a new tag.

## Tech Stack

| Layer | Technology | Role | Why |
| --- | --- | --- | --- |
| Language | Kotlin 2.3 | App / business logic | Android's primary language |
| UI | Jetpack Compose + Material 3 | Declarative UI | Best fit for a piano keyboard, theming for free |
| Audio | Oboe 1.10 + AAudio | Real-time output | Sub-20ms latency, the Google-recommended path |
| DSP | C++17 | Voices, oscillators, envelopes | Audio thread cannot afford the JVM |
| MIDI | `android.media.midi` | USB MIDI in | First-party, no extra deps |
| Persistence | `androidx.datastore` | Settings, key map, last score | Modern replacement for SharedPreferences |
| Build | Gradle 9.5.1 + AGP 9.2 + CMake | Build system | Standard Android toolchain |
| CI | GitHub Actions | Automated builds | Matches Ranzlappen/repo-standards |

## Project Structure

```
Synth-piano-web/
├── app/
│   ├── build.gradle.kts          # App module Gradle config
│   ├── proguard-rules.pro        # R8 keep rules
│   └── src/main/
│       ├── AndroidManifest.xml   # App manifest
│       ├── assets/scores/        # Bundled demo scores (.mid)
│       ├── cpp/                  # Native Oboe + DSP engine
│       │   ├── CMakeLists.txt
│       │   ├── synth_engine.{h,cpp}
│       │   ├── voice.{h,cpp}
│       │   ├── oscillator.{h,cpp}
│       │   ├── envelope.{h,cpp}
│       │   └── jni_bridge.cpp
│       ├── java/io/github/ranzlappen/synthpiano/
│       │   ├── MainActivity.kt
│       │   ├── SynthApp.kt
│       │   ├── audio/            # NativeSynth.kt JNI wrapper, Recorder
│       │   ├── data/             # Score model, parser, prefs, key map
│       │   ├── midi/             # MidiManager.kt
│       │   ├── input/            # HwKeyboardMap.kt
│       │   └── ui/               # All Composables
│       └── res/                  # Material 3 themes, icons, strings
├── gradle/
│   ├── libs.versions.toml        # Version catalog
│   └── wrapper/
├── .github/
│   ├── dependabot.yml            # Weekly grouped updates
│   └── workflows/ci-android.yml  # APK + AAB build with signing
├── build.gradle.kts              # Root project config
├── settings.gradle.kts
├── gradle.properties
├── CLAUDE.md                     # Architecture / conventions for AI contributors
└── README.md                     # This file
```

## License

MIT — see [LICENSE](LICENSE).

## Acknowledgements

Original Python synth piano by [Ranzlappen](https://github.com/Ranzlappen/synth-piano). Audio engine built on [Google Oboe](https://github.com/google/oboe).
