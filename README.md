# SpectraLog

[简体中文](README.zh-CN.md)

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

> **English:** SpectraLog is a real-time microphone spectrum and waterfall analyzer for Android, built with native platform Views and a pure-Kotlin DSP core.

SpectraLog is a real-time microphone spectrum + waterfall analyzer for Android: native Kotlin, platform Views (no Compose / AppCompat), `AudioRecord` capture, FFT spectrum and waterfall rendering, and capture data stored in a crash-safe SPLG container. DSP and file-format logic live in the pure-JVM `:core` module and can be tested on a regular JVM.

> **Project status: v1.0.0 released (2026-12-24).**
>
> - The `:core` module (DSP, SPLG / WAV / CSV formats) and its JUnit 4 unit tests are ready.
> - `:core:test`, `:app:assembleDebug`, `:app:lintDebug` (0 errors) and `:app:assembleRelease` pass locally; the debug APK has been validated on an emulator for capture, playback, WAV and compressed-audio import, loudness, record-only mode and the black-screen overlay.
> - **v1.0.0 is published** (2026-12-24) on the [GitHub Release](https://github.com/nkh0472/SpectraLog/releases/tag/v1.0.0) with a signed release APK, `LICENSE` and `NOTICE`. The signed release APK was verified locally (package `dev.spectralog`, version 1.0.0, APK Signature Scheme v2) and installed on an Android 15 / API 37 emulator, where live capture worked and `libspectralog_fft.so` loaded from the release APK. The release workflow on tag `v1.0.0` ([run 51494959375](https://github.com/nkh0472/SpectraLog/actions/runs/51494959375)) and the main "Test core" workflow ([run 51494763460](https://github.com/nkh0472/SpectraLog/actions/runs/51494763460)) both succeeded.
> - Only signed release APKs are published: no debug APK is published, and debug-signed APKs from earlier local/CI builds cannot update in place to the release signature (uninstall them first, exporting any captures you need). Remaining unimplemented and unverified work is tracked as an explicit checklist in [docs/TODO.md](docs/TODO.md).

## Features

### Implemented (`:core`, pure JVM Kotlin)

- **9 FFT window functions**: Von Hann, Hamming, Blackman, Blackman–Harris, Flat Top, Rectangular, Triangular, Welch, Cosine; symmetric coefficients (denominator `N-1`), with coherent gain computation.
- **Spectrum analysis** `SpectrumAnalyzer`: real FFT produces a magnitude spectrum (dBFS); compensated by the window's coherent gain so a full-scale sine reads 0 dBFS under any window; DC and Nyquist bins are not multiplied by 2; DC removal is on by default, noise floor limit -140 dBFS.
- **Analysis modes**: linear **FFT** magnitude spectrum, **1/3-octave** band levels (31 nominal bands from 20 Hz to 20 kHz, clamped below Nyquist), and **Constant-Q (beta)** with 24 logarithmically spaced bands per octave. Band frames carry explicit band-centre frequencies, so display mapping, peak detection, noise-floor statistics and waterfall columns work for both uniform FFT and non-uniform band data.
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

### App layer (`:app`)

The following features are implemented in `app/src`. `:app:assembleDebug` produces a local debug APK for development (never published), and the published release APK is signed. Remaining unimplemented and unverified work is tracked in [docs/TODO.md](docs/TODO.md).

- `AudioRecord`-based real-time microphone capture, plus a foreground service for screen-off capture.
- Spectrum and waterfall views: OpenGL ES 2.0 shader rendering path with a Canvas fallback.
- Analysis-mode selector in Settings: FFT, 1/3 octave, or Constant-Q (beta); changing the mode restarts an active capture.
- Waterfall history adjustable from 5 s to 1 h by vertical pinch on the waterfall, by dragging the divider, or through the Settings slider; the history is kept in a bounded 12-level, 512-row time pyramid independent of the visible height.
- Waterfall palettes: Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale. Default: Roseus on dark theme, Roseus (reversed) on light theme; changeable in settings.
- Light and dark themes, and a per-option "?" help popup in Settings.
- Loudness meter in the footer: LUFS (ITU-R BS.1770-4) or unweighted RMS, computed on the filtered analysis signal; optional triggered time-domain scope strip.
- Record-only mode: skips spectrum, waterfall, scope and per-frame UI updates while still writing the SPLG capture and one CSV statistics row per second.
- Black screen button: covers the UI with a brightness-0 overlay; any tap, Back, or pausing/stopping wakes it, and recording continues. (No immersive mode is used.)
- Real-time overload warning: each analysis hop is timed against its interval budget, and delivered UI frames are counted. When analysis reaches 85 % of the hop budget or delivered frames fall below 70 % of the expected rate (capped at 60 fps), a tappable warning opens Settings and suggests a longer transform interval, a lower FFT size (or FFT instead of Constant-Q), or Record-only followed by offline analysis.
- Performance benchmark in Settings: eight representative 48 kHz FFT and band-analysis configurations are measured on synthetic audio; the result reports average analysis time per hop against its budget, load percentage and the active native or JVM FFT backend. It refuses to run during capture or playback and measures analysis only, not rendering or file I/O.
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

   # Build the debug APK (local development only; never published)
   ./gradlew :app:assembleDebug

   # Build the release APK (signed when signing is configured; otherwise unsigned, see below)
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

`app/build.gradle.kts` reads the release signing configuration from the first non-blank value of each of these environment variables or, for local builds, an ignored `keystore.properties` file in the repository root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`):

| Environment variable | Meaning |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore file path |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore password |
| `SPECTRALOG_KEY_ALIAS` | key alias |
| `SPECTRALOG_KEY_PASSWORD` | key password |

If no signing configuration is present at all, `assembleRelease` produces an **unsigned** APK (there is no debug-key fallback). A partial or invalid configuration (any of the four values set, or the keystore file missing) fails the Gradle build. The GitHub Actions tag build validates the four repository secrets first and fails without building or publishing when any is missing; the release job also verifies the APK signature with `apksigner` before publishing. The maintainer's local release key is kept outside the repository as a PKCS12 keystore (alias `spectralog`, RSA 4096); only the ignored `keystore.properties` refers to it.

The published v1.0.0 release APK: package `dev.spectralog`, versionCode 1, versionName 1.0.0, minSdk 26, targetSdk 36, native ABIs `arm64-v8a` and `x86_64`, signed with APK Signature Scheme v2. Release certificate SHA-256: `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`.

## Testing

- `:core` uses JUnit 4. Tests live in `core/src/test/kotlin/dev/spectralog/core/` and cover:
  - `dsp/SpectrumAnalyzerTest.kt`: window functions, spectrum analyzer, display mapping, peak detection, level statistics, etc.;
  - `dsp/BandSpectrumAnalyzerTest.kt`: 1/3-octave band levels, Constant-Q calibration, and non-uniform frame lookup/peak/noise-floor behavior;
  - `dsp/LoudnessMeterTest.kt`, `dsp/SignalFilterTest.kt`, `signal/TestSignalSpectrumTest.kt`: loudness, filters and the built-in test signal;
  - `format/ContainerTest.kt`: SPLG write/read/corruption recovery, WAV/RF64 import/export, CSV statistics.
- Run with:

  ```bash
  ./gradlew :core:test
  ```

- `:app` currently has no automated tests. `./gradlew :app:assembleDebug` builds a local debug APK for development (with `arm64-v8a` / `x86_64` `libspectralog_fft.so`) and is not published; `./gradlew :app:assembleRelease` builds the release APK. CI runs only `:core:test` and neither builds nor uploads a debug APK; `:app:lintDebug` is not part of CI.
- The Settings benchmark and the real-time overload warning have been validated on an emulator only; they are not covered by automated tests.

## Continuous integration and releases (GitHub Actions)

The workflow lives at [.github/workflows/android.yml](.github/workflows/android.yml):

- **push / pull_request / manual trigger**: job `Test core`. Uses JDK 21, installs Android SDK platform 37, NDK 30.0.16248370, CMake 4.4.5, runs

  ```bash
  ./gradlew :core:test
  ```

  No APK is built or uploaded: the workflow publishes no debug artifacts (GitHub Actions artifacts count is 0; two old debug artifacts were deleted). Concurrent runs of the same workflow/branch cancel older PR runs via the concurrency group.
- **Push `v*` tags**: requires 4 repository secrets to be configured in advance:

  | Secret | Purpose |
  | --- | --- |
  | `ANDROID_KEYSTORE_BASE64` | Base64 of the release keystore file (single line) |
  | `KEYSTORE_PASSWORD` | keystore password |
  | `KEY_ALIAS` | key alias |
  | `KEY_PASSWORD` | key password |

  Job `Sign and publish release APK`. The workflow validates all four secrets first, decodes the keystore to a temporary file, and exports `SPECTRALOG_KEYSTORE`, `SPECTRALOG_KEYSTORE_PASSWORD`, `SPECTRALOG_KEY_ALIAS`, `SPECTRALOG_KEY_PASSWORD` for Gradle. It runs `./gradlew :core:test :app:assembleRelease`, collects `dist/SpectraLog-<tag>.apk`, verifies the APK signature with `apksigner`, then publishes the APK together with `LICENSE` and `NOTICE` to the matching GitHub Release with `softprops/action-gh-release@v2` (marked prerelease when the tag name contains `-`), and removes the temporary keystore. **When any secret is missing the job fails explicitly and terminates without building or publishing**; the workflow never pushes to any mirror.

The current workflow has been exercised end-to-end: on main, "Test core" run [51494763460](https://github.com/nkh0472/SpectraLog/actions/runs/51494763460) succeeded, and tag `v1.0.0` release run [51494959375](https://github.com/nkh0472/SpectraLog/actions/runs/51494959375) succeeded (secret validation, keystore materialization, `:core:test` + `:app:assembleRelease`, APK signature verification, publish). [Release v1.0.0](https://github.com/nkh0472/SpectraLog/releases/tag/v1.0.0) (2026-12-24) carries `SpectraLog-v1.0.0.apk` (459,937 bytes), `LICENSE` and `NOTICE`; it is not a prerelease.

## File format overview

- **SPLG v1**: little-endian append-only capture container. 32-byte file header (`"SPLG"`, version, codec, sample rate, channels, bits per sample, block frames, start time, CRC32) + data blocks (`"BLK1"`, payload length, frames, flags, block timestamp, payload CRC32) + a 12-byte end marker (`"END1"` + total frames) written on normal close. Payload is raw PCM16 bytes; in `PCM16_DEFLATE` mode, if zlib (RFC 1950) compression strictly reduces the size, the block uses a compressed payload (otherwise raw payload is still written). See [docs/FORMAT.md](docs/FORMAT.md) for full field offsets and recovery rules.
- **WAV / RF64**: export as PCM16 mono WAV; write RF64 (with a `ds64` chunk) when data exceeds 4 GiB (`0xffffffff`). Import supports PCM 8/16/24/32-bit and 32-bit float, 1–8 channels, with multi-channel downmixed by averaging to mono PCM16.
- **Statistics CSV**: UTF-8, header `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`, values formatted with `Locale.US`, flushed per line.

## Remaining work

Remaining unimplemented and unverified items are tracked as an explicit checklist in [docs/TODO.md](docs/TODO.md).

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module breakdown, DSP pipeline, app-layer structure and data flow.
- [docs/ALGORITHMS.md](docs/ALGORITHMS.md) — DSP algorithm details.
- [docs/FORMAT.md](docs/FORMAT.md) — SPLG v1 field-level format, CRC32, codecs and crash recovery, plus WAV/RF64 and CSV formats.
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) — development environment, environment variables, mirror options and CI secret setup.
- [docs/TODO.md](docs/TODO.md) — remaining unimplemented and unverified items as an explicit TODO list.

## License

Original project code is licensed under the **MIT + NO CLAUDE License (MITNC-1.0)**, SPDX identifier `LicenseRef-MITNC-1.0`, copyright nkh0472 (2026). It derives from MIT, granting MIT-style permissive rights to everyone except Anthropic, PBC and its affiliates, and expressly reserves text and data mining rights (including Article 4(3) of the EU DSM Directive); it is a source-available license and **not an OSI-approved open source license**. See [LICENSE](LICENSE) for the full terms.

Third-party components and data (PFFFT v1.3.2, sse2neon, JTransforms 3.1 and its dependencies, colormap data, etc.) remain under their respective licenses, unaffected by MITNC-1.0; see [NOTICE](NOTICE) for details. Viridis, Magma, Inferno and Plasma come from mpl-colormaps (CC0, Nathaniel J. Smith, Stefan van der Walt, with Eric Firing for Viridis); Roseus is MIT, Copyright (c) 2021 Myungchul Keum.
