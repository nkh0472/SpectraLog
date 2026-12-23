# SpectraLog

[简体中文](README.zh-CN.md)

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

> **English:** SpectraLog is a real-time microphone spectrum and waterfall analyzer for Android, built with native platform Views and a pure-Kotlin DSP core.

SpectraLog is a real-time microphone spectrum + waterfall analyzer for Android: native Kotlin, platform Views (no Compose / AppCompat), `AudioRecord` capture, FFT spectrum and waterfall rendering, and capture data stored in a crash-safe SPLG container. DSP and file-format logic live in the pure-JVM `:core` module and can be tested on a regular JVM.

> **Project status: in development.**
>
> - The `:core` module (DSP, SPLG / WAV / CSV formats) and its JUnit 4 unit tests are ready.
> - `:core:test`, `:app:assembleDebug`, `:app:lintDebug` (0 errors) and `:app:assembleRelease` (local debug-keystore fallback signing) currently pass locally; both the debug and release APKs have been installed on an emulator, and the debug APK has been validated there for capture, playback, WAV and compressed-audio import, loudness, record-only mode and the black-screen overlay. The app is still under active development. The GitHub Actions push workflow's build job has passed; signing with a real release keystore and the tag/release job have not yet been exercised.
> - The repository does not currently ship a verified official APK or release. The sections below distinguish "implemented" from "planned"; do not treat design goals as existing features.

## Features

### Implemented (`:core`, pure JVM Kotlin)

- **9 FFT window functions**: Von Hann, Hamming, Blackman, Blackman–Harris, Flat Top, Rectangular, Triangular, Welch, Cosine; symmetric coefficients (denominator `N-1`), with coherent gain computation.
- **Spectrum analysis** `SpectrumAnalyzer`: real FFT produces a magnitude spectrum (dBFS); compensated by the window's coherent gain so a full-scale sine reads 0 dBFS under any window; DC and Nyquist bins are not multiplied by 2; DC removal is on by default, noise floor limit -140 dBFS.
- **FFT engine abstraction** `FftEngine`: JVM-side implementation is `JTransformsFft` (JTransforms 3.1).
- **Display mapping** `DisplayMap`: log/linear frequency axis and dB axis screen-coordinate conversion (default log 20 Hz–24 kHz, 0 to -120 dB), plus per-screen-column maximum decimation of a spectrum frame for the spectrum curve and waterfall columns.
- **Peaks and statistics**: `PeakDetector.findPeaks` (dB threshold, up to a maximum number of peaks), `refineFrequency` (log-magnitude parabolic interpolation), `harmonicFrequencies` (harmonic frequencies); `SpectrumStatistics.noiseFloorDb` uses the 20th percentile of in-band bins as the noise floor estimate.
- **Level statistics** `LevelStats`: accumulates RMS and peak (dBFS) per sample block, can take per-second snapshots without per-block object allocation.
- **Loudness metering** `LoudnessMeter`: single-channel ITU-R BS.1770-4 loudness (K-weighting, 400 ms momentary / 3 s short-term windows, 100 ms hops, absolute −70 LUFS and relative −10 LU gating for the integrated value), plus unweighted RMS over the same windows for the RMS method.
- **Analysis filter** `SignalFilter` / `FilterPreset`: optional biquad filter chain (e.g. notch, high-pass, low-pass) applied only to the analysis path; captured PCM stays unfiltered.
- **Test signal** `TestSignalGenerator`: signal generator for unit tests.
- **SPLG v1 capture container**: 32-byte header + data blocks + 12-byte end marker, CRC32 checks, block-level `fsync`, optional zlib deflate; when the file tail is corrupt, the reader stops at the last complete valid block. See [docs/FORMAT.md](docs/FORMAT.md) for format details.
- **WAV / RF64**: parse RIFF / RF64 (PCM 8/16/24/32-bit and 32-bit IEEE float, 1–8 channels, `WAVE_FORMAT_EXTENSIBLE` supported); stream-export SPLG as PCM16 WAV (RF64 when data exceeds 4 GiB); import WAV as mono PCM16 SPLG (multi-channel downmixed by averaging).
- **Statistics CSV**: one line per second of level/peak/noise floor, flushed per line, so a crash loses at most the current second.

### App layer (`:app`, debug build validated on an emulator, in development)

The following are implemented in `app/src`; `:app:assembleDebug` produces a debug APK. The app is still under active development and no official release has been made:

- `AudioRecord`-based real-time microphone capture, plus a foreground service for screen-off capture.
- Spectrum and waterfall views: OpenGL ES 2.0 shader rendering path with a Canvas fallback.
- Waterfall history adjustable from 5 s to 1 h by vertical pinch on the waterfall, by dragging the divider, or through the Settings slider; the history is kept in a bounded 12-level, 512-row time pyramid independent of the visible height.
- Waterfall palettes: Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale. Default: Roseus on dark theme, Roseus (reversed) on light theme; changeable in settings.
- Light and dark themes, and a per-option "?" help popup in Settings.
- Loudness meter in the footer: LUFS (ITU-R BS.1770-4) or unweighted RMS, computed on the filtered analysis signal; optional triggered time-domain scope strip.
- Record-only mode: skips spectrum, waterfall, scope and per-frame UI updates while still writing the SPLG capture and one CSV statistics row per second.
- Black screen button: covers the UI with a brightness-0 overlay; any tap, Back, or pausing/stopping wakes it, and recording continues. (No immersive mode is used.)
- Settings previews: window shape with coherent-gain and ENBW metrics, and a colormap preview; level statistics are shown in the footer and level / noise-floor statistics in the CSV.
- Import WAV via Storage Access Framework (SAF), export WAV and SPLG captures.
- Replay of WAV / SPLG, and of MP3 / M4A / AAC / FLAC files decoded through the platform `MediaExtractor` / `MediaCodec`, through the same analyzer pipeline.
- Replay decode cache: decoded audio is converted to SPLG in the app cache and reused by source path, size and modification time; the number of cached files is configurable (1 / 2 / 4 / 8), stored on the external cache when available, trimmed on launch and resume.
- Native JNI FFT: bundled PFFFT v1.3.2 for `arm64-v8a` and `x86_64` (NDK 30.0.16248370 / CMake 4.4.5); falls back to JTransforms when the native library is unavailable.
- UI strings in English plus 9 translations: Simplified Chinese, Traditional Chinese, Japanese, Korean, Spanish, French, German, Russian, Brazilian Portuguese.

> Note: levels are referenced to digital full scale (dBFS), not calibrated sound pressure level (dB SPL).

## Architecture overview

```
┌──────────────────────────── :app (Android) ────────────────────────────┐
│  AudioRecord ──► ring buffer ──► analysis pipeline ──► SpectrumFrame   │
│  (or WAV/SPLG/MP3/M4A/AAC/FLAC)    │                      │            │
│                                    ├──► SPLG writer (capture)          │
│                                    └──► per-second stats CSV           │
│  foreground service (screen-off capture) · SAF · GLES 2.0 / Canvas     │
│  JNI ──► libpffft (arm64-v8a, x86_64)                                   │
└─────────────────────────────────────────────────────────────────────────┘
                                  │ depends on
┌──────────────────────────── :core (pure JVM) ──────────────────────────┐
│  dsp: FftEngine / JTransformsFft · WindowFunction · SpectrumAnalyzer    │
│       DisplayMap · PeakDetector · LevelStats · TestSignal               │
│  format: SplgFormat / SplgWriter / SplgReader · WavCodec · StatsCsvWriter│
└─────────────────────────────────────────────────────────────────────────┘
```

- `:core` is a pure JVM Kotlin library with no Android API dependency; `:app` depends on `:core`.
- Native FFT on Android calls the bundled PFFFT through JNI; JVM tests and the fallback use JTransforms.
- See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for capture, service lifecycle, threading and rendering pipeline details; see [docs/ALGORITHMS.md](docs/ALGORITHMS.md) for algorithm details.

## Build

### Requirements

| Item | Version |
| --- | --- |
| JDK | 17 or newer (local development currently uses JDK 25; CI uses JDK 21) |
| Gradle | 9.9.4 (via Wrapper) |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.4.21 (`:core` uses the `kotlin.jvm` plugin; `:app` uses AGP built-in Kotlin) |
| compileSdk / targetSdk / minSdk | 37 / 36 / 26 |
| JVM target | 17 |
| NDK / CMake | 30.0.16248370 / 4.4.5 (needed only for the `:app` native library) |
| ABI | `arm64-v8a`, `x86_64` |

Android SDK components to install: `platforms/android-37.0`, `ndk/30.0.16248370`, `cmake/4.4.5` (plus build-tools / platform-tools required by AGP). Newer `cmdline-tools` use slash-separated package paths; older releases use semicolon-separated IDs.

### Local build steps

1. Install JDK 17+ and set `JAVA_HOME`.
2. Install the SDK components above using Android Studio or `sdkmanager`.
3. Create `local.properties` in the repository root (already ignored by `.gitignore`) with the SDK path, for example:

   ```properties
   sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
   ```

4. Run:

   ```bash
   # Run :core unit tests (JUnit 4)
   ./gradlew :core:test

   # Build the debug APK (requires the :app module sources)
   ./gradlew :app:assembleDebug

   # Build the release APK (requires signing env vars or falls back to debug signing, see below)
   ./gradlew :app:assembleRelease
   ```

On Windows use `gradlew.bat`, or replace `./gradlew` in the examples with `gradlew.bat`.

> The Gradle Wrapper pins Gradle 9.9.4 from the Tencent mirror in `gradle/wrapper/gradle-wrapper.properties` with a SHA-256 checksum; CI rewrites the download URL to the official one inside the runner (same distribution, same checksum), while local builds use the mirror directly. Gradle repositories default to Google / Maven Central; passing `-PuseChinaMirrors=true` makes Aliyun mirrors **preferred** (`settings.gradle.kts`).

### China network / mirrors

```bash
./gradlew :core:test -PuseChinaMirrors=true
./gradlew :app:assembleDebug -PuseChinaMirrors=true
```

With this enabled, `pluginManagement` queries Aliyun's gradle-plugin / google / public repositories first, and `dependencyResolutionManagement` queries Aliyun's google / public repositories first; the official repositories remain as fallbacks. See [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) for more environment variables and release signing details.

### Release signing

`app/build.gradle.kts` enables the release signing config when the keystore file pointed to by these environment variables exists:

| Environment variable | Meaning |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore file path |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore password |
| `SPECTRALOG_KEY_ALIAS` | key alias |
| `SPECTRALOG_KEY_PASSWORD` | key password |

If `SPECTRALOG_KEYSTORE` is unset (or the file does not exist), the release build **falls back to debug signing**, suitable only for local experiments and not for distribution. The GitHub Actions tag build fails outright when any signing secret is missing, to avoid publishing debug-signed or unsigned artifacts.

## Testing

- `:core` uses JUnit 4. Tests live in `core/src/test/kotlin/dev/spectralog/core/` and cover:
  - `dsp/SpectrumAnalyzerTest.kt`: window functions, spectrum analyzer, display mapping, peak detection, level statistics, etc.;
  - `format/ContainerTest.kt`: SPLG write/read/corruption recovery, WAV/RF64 import/export, CSV statistics.
- Run with:

  ```bash
  ./gradlew :core:test
  ```

- `:app` currently has no automated tests; local `./gradlew :app:assembleDebug` currently passes and produces a debug APK (with `arm64-v8a` / `x86_64` `libspectralog_fft.so`). The CI debug build job does not include `:app:lint` for now, to avoid unstable checks while the app layer is being implemented.

## Continuous integration and releases (GitHub Actions)

The workflow lives at [.github/workflows/android.yml](.github/workflows/android.yml):

- **push / pull_request / manual trigger**: uses JDK 21, installs Android SDK platform 37, NDK 30.0.16248370, CMake 4.4.5, runs

  ```bash
  ./gradlew :core:test :app:assembleDebug
  ```

  and uploads the debug APK as a workflow artifact (not a Release). Concurrent runs of the same workflow/branch cancel older PR runs via the concurrency group.
- **Push `v*` tags**: requires 4 repository secrets to be configured in advance:

  | Secret | Purpose |
  | --- | --- |
  | `ANDROID_KEYSTORE_BASE64` | Base64 of the release keystore file (single line) |
  | `KEYSTORE_PASSWORD` | keystore password |
  | `KEY_ALIAS` | key alias |
  | `KEY_PASSWORD` | key password |

  The workflow decodes the keystore to a temporary file and exports `SPECTRALOG_KEYSTORE`, `SPECTRALOG_KEYSTORE_PASSWORD`, `SPECTRALOG_KEY_ALIAS`, `SPECTRALOG_KEY_PASSWORD` for Gradle, runs `./gradlew :core:test :app:assembleRelease`, then publishes the APK together with `LICENSE` and `NOTICE` to the matching GitHub Release with `softprops/action-gh-release@v2` (marked prerelease when the tag name contains `-`). **When any secret is missing the job fails explicitly and terminates without building or publishing**; the workflow never pushes to any mirror.

The debug build job has been run successfully on GitHub Actions ([run 51466722577](https://github.com/nkh0472/SpectraLog/actions/runs/51466722577)), including SDK/NDK/CMake installation, the wrapper switch and the debug APK artifact. The release job is exercised only by `v*` tags and has not run yet.

## File format overview

- **SPLG v1**: little-endian append-only capture container. 32-byte file header (`"SPLG"`, version, codec, sample rate, channels, bits per sample, block frames, start time, CRC32) + data blocks (`"BLK1"`, payload length, frames, flags, block timestamp, payload CRC32) + a 12-byte end marker (`"END1"` + total frames) written on normal close. Payload is raw PCM16 bytes; in `PCM16_DEFLATE` mode, if zlib (RFC 1950) compression strictly reduces the size, the block uses a compressed payload (otherwise raw payload is still written). See [docs/FORMAT.md](docs/FORMAT.md) for full field offsets and recovery rules.
- **WAV / RF64**: export as PCM16 mono WAV; write RF64 (with a `ds64` chunk) when data exceeds 4 GiB (`0xffffffff`). Import supports PCM 8/16/24/32-bit and 32-bit float, 1–8 channels, with multi-channel downmixed by averaging to mono PCM16.
- **Statistics CSV**: UTF-8, header `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`, values formatted with `Locale.US`, flushed per line.

## Roadmap

The following directions are not yet implemented and do not constitute a commitment to specific features or versions:

- Evaluate wavelet analysis if needed — only when there is a real need;
- Compression codecs such as Opus / FLAC;
- SDR reception and oscilloscope-like tools;
- Longer continuous capture and rolling storage;
- App-layer regression tests and stability validation, localization proofreading and improvement, full validation of replay / SAF flows and long captures;
- Validation of signing with a real release keystore and of the GitHub Actions tag/release workflow (the push CI build job has passed; the release job has not run yet).

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module breakdown, DSP pipeline, app-layer structure and data flow.
- [docs/ALGORITHMS.md](docs/ALGORITHMS.md) — DSP algorithm details.
- [docs/FORMAT.md](docs/FORMAT.md) — SPLG v1 field-level format, CRC32, codecs and crash recovery, plus WAV/RF64 and CSV formats.
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) — development environment, environment variables, mirror options and CI secret setup.

## License

Original project code is licensed under the **MIT + NO CLAUDE License (MITNC-1.0)**, SPDX identifier `LicenseRef-MITNC-1.0`, copyright nkh0472 (2026). It derives from MIT, granting MIT-style permissive rights to everyone except Anthropic, PBC and its affiliates, and expressly reserves text and data mining rights (including Article 4(3) of the EU DSM Directive); it is a source-available license and **not an OSI-approved open source license**. See [LICENSE](LICENSE) for the full terms.

Third-party components and data (PFFFT v1.3.2, sse2neon, JTransforms 3.1 and its dependencies, colormap data, etc.) remain under their respective licenses, unaffected by MITNC-1.0; see [NOTICE](NOTICE) for details. Viridis, Magma, Inferno and Plasma come from mpl-colormaps (CC0, Nathaniel J. Smith, Stefan van der Walt, with Eric Firing for Viridis); Roseus is MIT, Copyright (c) 2021 Myungchul Keum.
