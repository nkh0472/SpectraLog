# SpectraLog Development Guide

English | [简体中文](zh-CN/DEVELOPMENT.md)

For local developers and CI maintainers: toolchain requirements, common commands, environment variables, mirror switches and release signing configuration. The latest published release is **v1.2.1** (2026-12-24); `:core:test`, `:app:assembleDebug`, `:app:lintDebug` (0 errors) and `:app:assembleRelease` pass locally. The debug APK has been validated on an emulator for capture, playback, import, true-peak readout and spectrum averaging; the signed release APK was verified locally (package `dev.spectralog`, version 1.2.1, versionCode 102010, APK Signature Scheme v2 and v3). GitHub Actions: the "Test core" job (run 51592518288) and the release job on tag `v1.2.1` (run 51592526295) both succeeded. See [README](../README.md) for details and [TODO.md](TODO.md) for remaining unimplemented and unverified work.

## 1. Toolchain

| Item | Version / notes |
| --- | --- |
| JDK | 17 or newer; local development currently uses JDK 25, GitHub Actions uses Temurin JDK 21 |
| Gradle | 9.9.4, used through the Wrapper (no local install needed) |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.4.21 (`:core` uses the `kotlin.jvm` plugin; `:app` uses AGP built-in Kotlin) |
| compileSdk / targetSdk / minSdk | 37 / 36 / 26 |
| JVM target | 17 (same for `:core` and `:app`) |
| NDK | 30.0.16248370 (`ndkVersion` in `app/build.gradle.kts`) |
| CMake | 4.4.5 (`externalNativeBuild.cmake.version` in `app/build.gradle.kts`) |
| ABI | `arm64-v8a`, `armeabi-v7a`, `x86_64` |

AGP 9.x requires JDK 17 or newer; if local `JAVA_HOME` points to an older JDK, the build fails at configuration time. CI and local JDK versions may differ, but both must be ≥ 17.

### Android SDK components

Install with `sdkmanager` (newer `cmdline-tools` use slash paths; older releases expect semicolons):

```bash
sdkmanager --install "platforms/android-37.0" "ndk/30.0.16248370" "cmake/4.4.5"
```

`platforms/android-37.0`, NDK and CMake are the three components explicitly installed in CI; AGP also uses build-tools and platform-tools as needed. Newer `cmdline-tools` use slash-separated package paths; the workflow detects the older semicolon form from the SDK package list and converts the IDs automatically.

### `local.properties`

`local.properties` is ignored by `.gitignore`; do not commit it. Example content (Windows paths need escaped backslashes and colon):

```properties
sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
```

Without `ANDROID_HOME` / `ANDROID_SDK_ROOT` and with no `local.properties`, Gradle reports that the Android SDK cannot be found.

### Android CLI (optional)

Google's `android` CLI is an optional companion to `adb`; nothing in the Gradle build or CI depends on it. Useful commands:

```bash
android layout --pretty                                  # JSON UI tree of the current screen
android screen capture -o screen.png                     # device screenshot
android analyze --analysis=optimization app/build/outputs/apk/debug/app-debug.apk
android profiler leakcanary                              # leak detection on a debuggable build
android profiler heapdump                                # JVM heap snapshot
android docs search "AudioRecord"
```

`android analyze` needs a downloaded optimization pack on first use; profiler commands require a connected device and may only support particular API levels. The matching agent skill is `android-cli`.

### Local build, step by step

1. Install JDK 17 or newer and set `JAVA_HOME`.
2. Install the Android SDK components listed above with Android Studio or `sdkmanager`.
3. Create `local.properties` in the repository root (ignored by Git, see above) with `sdk.dir` pointing at your SDK.
4. Run `./gradlew :core:test` and `./gradlew :app:assembleDebug` from the repository root (other commands are listed in section 2).

## 2. Common commands

Run from the repository root (on Windows use `gradlew.bat` instead of `./gradlew`):

```bash
# :core unit tests (JUnit 4)
./gradlew :core:test

# Debug APK (local development only; debug-signed and not published)
./gradlew :app:assembleDebug

# Release APK (R8/resource shrinking enabled for release)
./gradlew :app:assembleRelease

# Android lint on the debug variant (passes locally with 0 errors)
./gradlew :app:lintDebug

# Same check sequence as the CI "Test core" job
./gradlew :core:test

# Clean
./gradlew clean
```

`gradle.properties` enables `org.gradle.caching=true` and `org.gradle.configuration-cache=true`; if you hit configuration-cache problems after changing build scripts, first try `./gradlew --stop` or temporarily add `--no-configuration-cache` to diagnose (do not commit `--no-configuration-cache` into scripts).

`:core` test output is configured to print only `failed` / `skipped` events, with full stack traces on failure.

## 3. Gradle Wrapper and mirrors

- The `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` points to Gradle 9.9.4 on the Tencent mirror, with `distributionSha256Sum` (`b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`) and `networkTimeout=60000`. The checksum is pinned, so the same distribution is verified even when the download source is replaced.
- GitHub Actions replaces `mirrors.cloud.tencent.com/gradle` in `distributionUrl` with `services.gradle.org/distributions` inside the runner (see `.github/workflows/android.yml`) to reduce uncertainty when overseas runners access the domestic mirror; local development does not rewrite it and uses the mirror directly. To use the official source locally, edit `distributionUrl` manually and keep `distributionSha256Sum` consistent.

### Dependency repository mirrors (`-PuseChinaMirrors=true`)

`settings.gradle.kts` reads the Gradle property `useChinaMirrors` (default `false`):

| Location | Default (false) | **Preferred** when enabled (true) |
| --- | --- | --- |
| `pluginManagement.repositories` | `google()`, `mavenCentral()`, `gradlePluginPortal()` | Aliyun `gradle-plugin`, `google`, `public` (official repos still kept afterwards) |
| `dependencyResolutionManagement.repositories` | `google()`, `mavenCentral()` | Aliyun `google`, `public` (official repos still kept afterwards) |

Usage:

```bash
./gradlew :core:test -PuseChinaMirrors=true
./gradlew :app:assembleDebug -PuseChinaMirrors=true
```

You can also write `useChinaMirrors=true` in `~/.gradle/gradle.properties` as a machine-wide default (personal environment config; do not change the repository's `gradle.properties`).

- `RepositoriesMode.FAIL_ON_PROJECT_REPOS`: no subproject may declare its own repositories; add new dependencies to `gradle/libs.versions.toml` and use `libs.*` in modules.
- CI does not enable China mirrors (does not pass the property) and uses the official repositories.

## 4. Dependencies and environment variables

Dependency versions are centralized in `gradle/libs.versions.toml`: `agp 9.5.3`, `kotlin 2.4.21`, `jtransforms 3.1`, `junit 4.13.2`. `:core` depends on `com.github.wendykierp:JTransforms:3.1` (which transitively brings in Apache Commons Math 3.5 and JLargeArrays 1.5) and JUnit 4 for tests.

### 4.1 Release signing environment variables

`app/build.gradle.kts` reads release signing information from environment variables, or from an ignored `keystore.properties` file in the repository root (local builds). For each of the four values, an environment variable takes precedence over the matching property:

| Environment variable | Description |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore file path (`keystore.properties` property `storeFile`) |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore password (`storePassword`) |
| `SPECTRALOG_KEY_ALIAS` | key alias (`keyAlias`) |
| `SPECTRALOG_KEY_PASSWORD` | key password (`keyPassword`) |

Behavior details:

- If **none** of the four values is configured (no `SPECTRALOG_*` environment variables and no `keystore.properties`), the release APK is built **unsigned**: there is no debug-key fallback, and `signingConfig` is left unset.
- If **any** of the four values is configured but the configuration is incomplete or invalid (missing password, alias or key password; missing keystore file), the Gradle build **fails** with `Incomplete release signing configuration: provide all four SPECTRALOG_* environment variables or a keystore.properties file with storeFile, storePassword, keyAlias and keyPassword, and make sure storeFile exists.`
- The four values may be mixed between environment variables and `keystore.properties`; an environment variable overrides the corresponding property.
- Debug builds use `applicationIdSuffix = ".debug"` and `versionNameSuffix = "-debug"`. The debug-signed APK is for local development only, no debug APK is published, and a debug-signed APK cannot update in place to the release signature (uninstall it first, exporting capture files first if needed).
- `versionName` and `versionCode` are derived from git tags at configuration time (`providers.exec` `git describe`, compatible with the configuration cache): an exact `vX.Y.Z` tag gives `versionName = X.Y.Z` and `versionCode = major*100000 + minor*1000 + patch*10`; commits after a tag get `<tag>-dev.<distance>+g<sha7>` and code `base + min(distance, 9)` (1–9 are reserved for untagged builds; the next patch tag adds 10); with no reachable tag the version is `0.0.0-dev` / `1`. CI checks out full history and tags (`fetch-depth: 0`). Use `-PspectralogVersionName=...` and `-PspectralogVersionCode=...` together to override both locally (for example in an exported tree without `.git`).
- Release signing enables APK Signature Scheme v2 and v3.
- `ndk.abiFilters` in `defaultConfig` builds the native library for `arm64-v8a`, `armeabi-v7a` and `x86_64`, and each debug/release build produces one universal APK: `app-debug.apk` / `app-release.apk` (or `app-release-unsigned.apk` without release signing). No ABI splits are configured, so there are no per-ABI APK outputs. The `armeabi-v7a` build uses the NDK's default NEON target without VFPv4 runtime dispatch. Do not also configure `splits.abi`; it conflicts with `ndk.abiFilters`.

Local release build with environment variables (PowerShell):

```powershell
$env:SPECTRALOG_KEYSTORE = 'C:\keys\spectralog-release.jks'
$env:SPECTRALOG_KEYSTORE_PASSWORD = '...'
$env:SPECTRALOG_KEY_ALIAS = 'spectralog'
$env:SPECTRALOG_KEY_PASSWORD = '...'
.\gradlew.bat :app:assembleRelease
```

(For bash use `export SPECTRALOG_KEYSTORE=...`. Alternatively create a root `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`; it is gitignored, as are `*.jks`, `*.keystore`, `*.p12` and `*.b64`. Do not write real keys/passwords into tracked repository files.)

The published v1.2.1 release APK: package `dev.spectralog`, versionCode 102010, versionName 1.2.1, minSdk 26, targetSdk 36, one universal APK containing `arm64-v8a`, `armeabi-v7a` and `x86_64` (`SpectraLog-v1.2.1.apk`, 589,243 bytes), verified locally with APK Signature Scheme v2 and v3. The v1.1.0 and v1.2.0 releases were split per ABI; the legacy v1.0.0 single APK used v2 only. Release certificate SHA-256: `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`. The maintainer's local release key is kept outside the repository as a PKCS12 keystore (alias `spectralog`, RSA 4096); only the ignored `keystore.properties` refers to it.

### 4.2 GitHub Actions secrets

Configure in the repository under Settings → Secrets and variables → Actions:

| Secret | Use in the workflow |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 of the release keystore (**single line**, no line breaks) |
| `KEYSTORE_PASSWORD` | → `SPECTRALOG_KEYSTORE_PASSWORD` |
| `KEY_ALIAS` | → `SPECTRALOG_KEY_ALIAS` |
| `KEY_PASSWORD` | → `SPECTRALOG_KEY_PASSWORD` |

Generate Base64 (cross-platform):

```bash
# Linux / macOS
base64 -w0 release.keystore > release.keystore.b64
# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('C:\keys\release.keystore')) | Set-Content release.keystore.b64 -NoNewline
```

## 5. CI workflow (`.github/workflows/android.yml`)

Triggers: push to any branch, push of `v*` tags, pull_request, workflow_dispatch. The concurrency group is `${{ github.workflow }}-${{ github.ref }}`, and pull_request runs cancel older runs in the same group.

| Job | Condition | Step summary | Output |
| --- | --- | --- | --- |
| `build` (display name **Test core**) | push (non-tag) / PR / manual | checkout → JDK 21 → `gradle/actions/setup-gradle@v4` → install `platforms/android-37.0`, `ndk/30.0.16248370`, `cmake/4.4.5` (with semicolon/slash separator fallback) → switch wrapper distribution source to official → `./gradlew :core:test --stacktrace` | No APK and no artifacts are built or uploaded (GitHub Actions artifacts count is 0) |
| `release` (display name **Sign and publish release APK**) | `v*` tags only | same environment setup → validate 4 secrets (fail immediately with an `::error::` message, **no build, no publish**, if missing) → decode keystore to `$RUNNER_TEMP/spectralog-release.keystore` and write `SPECTRALOG_*` variables to `$GITHUB_ENV` → `./gradlew :core:test :app:assembleRelease --stacktrace` → copy `app/build/outputs/apk/release/app-release.apk` to `dist/SpectraLog-<tag>.apk`, verify that it contains `lib/<abi>/libspectralog_fft.so` for `arm64-v8a`, `armeabi-v7a` and `x86_64`, and copy `LICENSE` and `NOTICE` into `dist/` → verify the APK with `apksigner verify --verbose --print-certs` and require the v2 and v3 scheme checks to be true → publish with `softprops/action-gh-release@v2` (`contents: write`, `GITHUB_TOKEN`; marked prerelease when the tag name contains `-`) → remove the temporary keystore | GitHub Release assets `SpectraLog-<tag>.apk`, `LICENSE`, `NOTICE` |

Notes:

- The workflow only reads repository secrets and does not push to any mirror or registry; it also configures no external publishing credentials. The release job copies `LICENSE` and `NOTICE` into `dist/` and publishes them together with the APK; `:app:lintDebug` is not part of CI, and the push/PR job builds no debug APK (it only runs `:core:test`).
- Both jobs check out full history and tags (`fetch-depth: 0`) so the app version is derived from the tag being built.
- On push, pull_request and manual runs the workflow builds and uploads no APK or artifacts (GitHub Actions artifact count is 0; two old debug artifacts were deleted).
- The platform explicitly installed by the workflow is `platforms/android-37.0`; if that platform is unavailable in the Android SDK repository in the future or AGP requires different build-tools, update both the workflow and this document.
- `:app:assembleDebug`, `:app:assembleRelease` (signed via `SPECTRALOG_*` environment variables or `keystore.properties`; unsigned when no signing config is provided) and `:app:lintDebug` (0 errors) have been verified locally. The "Test core" job has passed on GitHub Actions (run 51592518288); the release job has passed end-to-end on tag `v1.2.1` (run 51592526295), publishing one signed universal APK verified with `apksigner` (v2 and v3). The v1.2.1 release (2026-12-24) contains `SpectraLog-v1.2.1.apk` (589,243 bytes), `LICENSE` and `NOTICE`; it is not a prerelease.
- Remaining unimplemented and unverified work is tracked in [TODO.md](TODO.md).

## 6. Testing

```bash
./gradlew :core:test
```

Test files:

- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BandSpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ContainerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SignalFilterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/LoudnessMeterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/TestSignalSpectrumTest.kt`

`SpectrumAnalyzerTest` covers window functions, spectrum calibration, display mapping, peak detection and level statistics. `BandSpectrumAnalyzerTest` covers 1/3-octave band levels, Constant-Q calibration, and non-uniform frame lookup, peak and noise-floor behavior. `LoudnessMeterTest`, `SignalFilterTest` and `TestSignalSpectrumTest` cover loudness, filters and the built-in test signal. `ContainerTest` covers SPLG write/read, truncation and CRC corruption recovery, WAV/RF64 import/export, statistics CSV and other container behavior.

The Settings performance benchmark and the real-time overload warning have been validated on an emulator only; they are not covered by automated tests.

The debug APK has been validated on an emulator (microphone permission and automatic monitoring, test-signal capture, Start/Stop recording, separate SPLG and CSV outputs, replay, WAV and compressed-audio import, loudness, true-peak readout, spectrum averaging, display smoothing, record-only mode and the black-screen overlay). The signed release APKs were independently verified locally (v2 and v3 signatures, certificate SHA-256 `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`); the v1.1.0 x86_64 split was installed on an Android 15 / API 37 emulator, where launch and live monitoring worked. The v1.2.1 universal release APK was verified locally but not installed on an emulator because no device was attached, and `armeabi-v7a` runtime behavior remains unverified. `:app` currently has no automated tests. `:app:lintDebug` passes with 0 errors, and `:core:test`, `:app:assembleDebug` and `:app:assembleRelease` pass locally. CI runs only `:core:test` for push/PR/manual and publishes no debug APK.

## 7. Architecture overview

```
┌──────────────────────────── :app (Android) ────────────────────────────┐
│  AudioRecord ──► ring buffer ──► analysis pipeline ──► SpectrumFrame   │
│  (or WAV/SPLG/MP3/M4A/AAC/FLAC)    │                      │            │
│                                    ├──► SPLG writer (capture)          │
│                                    └──► per-second stats CSV           │
│  foreground service (screen-off capture) · SAF · GLES 2.0 / Canvas     │
│  JNI ──► libpffft (arm64-v8a, armeabi-v7a, x86_64)                      │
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
- `:core` components: 9 FFT window functions (`WindowFunction`), `FftEngine` / `JTransformsFft`, `SpectrumAnalyzer` (FFT, 1/3-octave and Constant-Q analysis modes), `DisplayMap`, `PeakDetector`, `LevelStats`, `LoudnessMeter`, `SignalFilter` / `FilterPreset`, `TestSignalGenerator`, `SplgFormat` / `SplgWriter` / `SplgReader`, `WavCodec` and `StatsCsvWriter`.
- `:app` components: `AnalysisSession` (monitor/record and replay worker, `onFrame` / `onWaveform` / `onLoudness` / `onStatus`, record-only branch), `Benchmark`, `CaptureService`, `MainActivity`, `SettingsActivity`, `FilesActivity`, `SpectrumView`, `ScopeView`, `Waterfall` (`WaterfallGlView` / `WaterfallCanvasView`, bounded 12-level × 512-row × 512-column time pyramid, adjustable 5 s–1 h span), `WaterfallOverlay`, `PreviewViews`, `AudioDecode`, `ReplayCache`, `Playback`, `AppPrefs`, `ColormapData`, `Palettes`, `Ui`, `UiLabels`, `fft/NativeFft`, `fft/PffftNative`.
- See [ARCHITECTURE.md](ARCHITECTURE.md) for capture, service lifecycle, threading and rendering pipeline details; see [ALGORITHMS.md](ALGORITHMS.md) for algorithm details.

## 8. File formats and data

- **SPLG v1**: little-endian append-only capture container. 32-byte file header (`"SPLG"`, version, codec, sample rate, channels, bits per sample, block frames, start time, CRC32) + data blocks (`"BLK1"`, payload length, frames, flags, block timestamp, payload CRC32) + a 12-byte end marker (`"END1"` + total frames) written on normal close. Payload is raw PCM16 bytes; in `PCM16_DEFLATE` mode, if zlib (RFC 1950) compression strictly reduces the size, the block uses a compressed payload (otherwise raw payload is still written). See [FORMAT.md](FORMAT.md) for full field offsets and recovery rules.
- **WAV / RF64**: export as PCM16 mono WAV; write RF64 (with a `ds64` chunk) when data exceeds 4 GiB (`0xffffffff`). Import supports PCM 8/16/24/32-bit and 32-bit float, 1–8 channels, with multi-channel downmixed by averaging to mono PCM16.
- **Statistics CSV**: UTF-8, header `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`, values formatted with `Locale.US`, flushed per line.
- Detailed field-level format, CRC32, codecs and crash recovery are documented in [FORMAT.md](FORMAT.md).

## 9. Documentation and license conventions

- Documentation: `README.md` (English default; Chinese version `README.zh-CN.md`), `docs/ARCHITECTURE.md`, `docs/ALGORITHMS.md`, `docs/FORMAT.md`, `docs/DEVELOPMENT.md` (this document), `docs/TODO.md`; Chinese versions live under `docs/zh-CN/`.
- Architecture and module overview: see section 7 and [ARCHITECTURE.md](ARCHITECTURE.md).
- License: original project code uses the MIT + NO CLAUDE License (MITNC-1.0, `LICENSE`, copyright "nkh0472", 2026; SPDX custom identifier `LicenseRef-MITNC-1.0`); third-party components keep their own licenses and are listed in `NOTICE`. When adding third-party code or dependencies, update `NOTICE` and place the license text in the corresponding directory (e.g. `vendor/pffft/LICENSE.txt`).
- Colormaps: available palettes are Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale; the dark theme defaults to Roseus and the light theme to Roseus (reversed). Colormap tables live in `app/src/main/kotlin/dev/spectralog/app/ColormapData.kt`, and the palette entry point is `Palettes`; third-party colormap licenses (mpl-colormaps is CC0; Roseus is MIT, Copyright (c) 2021 Myungchul Keum) are recorded in `NOTICE` — keep them in sync when adding or replacing colormap data.
- When describing features, distinguish implemented features from items listed in [TODO.md](TODO.md); do not present TODO items as existing capabilities.

## 10. FAQ

| Symptom | Things to check |
| --- | --- |
| Gradle Wrapper download slow or times out | Check whether `gradle/wrapper/gradle-wrapper.properties` has been changed; confirm the Tencent mirror is reachable. In CI, use `grep '^distributionUrl='` to confirm it switched to the official source |
| Dependency resolution fails (domestic network) | Add `-PuseChinaMirrors=true`; dependencies need to be resolved again after first enabling |
| `SDK location not found` | Set `ANDROID_HOME` or create `local.properties` |
| Platform 37.0 / NDK / CMake not found | Install with `sdkmanager --install "platforms/android-37.0" "ndk/30.0.16248370" "cmake/4.4.5"` (older tools: use semicolons) and confirm `ANDROID_HOME` points to the same SDK |
| Tag build fails at the "Validate release signing secrets" step | Configure all 4 secrets as described in section 4.2; Base64 must be single-line and be the keystore file content itself |
| `Incomplete release signing configuration` when running `:app:assembleRelease` | All four signing values must be present and the keystore file must exist; provide the four `SPECTRALOG_*` environment variables or a complete `keystore.properties` |
| Release APK is unsigned | This is expected when no signing configuration is present at all; the release build has no debug-key fallback. Provide all four signing values (or `keystore.properties`) to sign it |
| Old debug-signed APK cannot install over the release APK | The signatures differ; uninstall the debug build first (export captures first if needed) and install the release APK |
| Abnormal behavior related to configuration cache | Temporarily add `--no-configuration-cache` to see if it is related; once fixed, run again without the flag |
