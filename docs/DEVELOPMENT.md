# SpectraLog Development Guide

English | [简体中文](zh-CN/DEVELOPMENT.md)

For local developers and CI maintainers: toolchain requirements, common commands, environment variables, mirror switches and release signing configuration. The project is currently **in development**; `:core:test`, `:app:assembleDebug`, `:app:lintDebug` (0 errors) and `:app:assembleRelease` (local debug-keystore fallback signing) pass locally. The debug APK has been validated on an emulator; the release APK has been installed and smoke-tested for capture. The GitHub Actions push workflow's build job has passed; signing with a real release keystore and the tag/release job have not yet been exercised. See [README](../README.md) for details.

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
| ABI | `arm64-v8a`, `x86_64` |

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

## 2. Common commands

Run from the repository root (on Windows use `gradlew.bat` instead of `./gradlew`):

```bash
# :core unit tests (JUnit 4)
./gradlew :core:test

# Debug APK (requires complete :app sources)
./gradlew :app:assembleDebug

# Release APK (R8/resource shrinking enabled for release)
./gradlew :app:assembleRelease

# Android lint on the debug variant (passes locally with 0 errors)
./gradlew :app:lintDebug

# Same check sequence as CI
./gradlew :core:test :app:assembleDebug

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

`app/build.gradle.kts` reads release signing information from environment variables:

| Environment variable | Description |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore file path. The `release` signing config is created only when this variable is non-blank and the file exists |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore password |
| `SPECTRALOG_KEY_ALIAS` | key alias |
| `SPECTRALOG_KEY_PASSWORD` | key password |

Behavior details:

- If `SPECTRALOG_KEYSTORE` is unset, blank, or points to a nonexistent file, the release build **falls back to the debug signing config** (`signingConfig = signingConfigs.getByName("debug")`). This is only for local convenience; do not use for distribution.
- If `SPECTRALOG_KEYSTORE` points to an existing file but the password/alias variables are empty, the signing task fails.
- Debug builds use `applicationIdSuffix = ".debug"` and `versionNameSuffix = "-debug"`; `versionCode = 1` and `versionName = "1.0.0"` are currently hard-coded in `app/build.gradle.kts`.

Local release build example (PowerShell):

```powershell
$env:SPECTRALOG_KEYSTORE = 'C:\keys\spectralog-release.jks'
$env:SPECTRALOG_KEYSTORE_PASSWORD = '...'
$env:SPECTRALOG_KEY_ALIAS = 'spectralog'
$env:SPECTRALOG_KEY_PASSWORD = '...'
.\gradlew.bat :app:assembleRelease
```

(For bash use `export SPECTRALOG_KEYSTORE=...`. Do not write real keys/passwords into repository files.)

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

| Job | Condition | Step summary | Artifacts |
| --- | --- | --- | --- |
| `build` | push (non-tag) / PR / manual | checkout → JDK 21 → `gradle/actions/setup-gradle@v4` → install `platforms/android-37.0`, `ndk/30.0.16248370`, `cmake/4.4.5` (with semicolon fallback for older tools) → switch wrapper distribution source to official → `./gradlew :core:test :app:assembleDebug --stacktrace` | Debug APK uploaded as the `SpectralLog-debug-apk` artifact (kept 7 days), not published as a Release |
| `release` | `v*` tags only | same environment setup → validate 4 secrets (fail immediately with an `::error::` message, **no build, no publish**, if missing) → decode keystore to `$RUNNER_TEMP/spectralog-release.keystore` and write `$GITHUB_ENV` → `./gradlew :core:test :app:assembleRelease --stacktrace` → collect APK into `dist/SpectraLog-<tag>.apk` and copy `LICENSE` and `NOTICE` into `dist/` → publish with `softprops/action-gh-release@v2` (`contents: write`, `GITHUB_TOKEN`; marked prerelease when the tag name contains `-`) → clean up the temporary keystore | GitHub Release assets `SpectraLog-<tag>.apk`, `LICENSE`, `NOTICE` |

Notes:

- The workflow only reads repository secrets and does not push to any mirror or registry; it also configures no external publishing credentials. The release job copies `LICENSE` and `NOTICE` into `dist/` and publishes them together with the APK; `:app:lintDebug` is not part of CI.
- The platform explicitly installed by the workflow is `platforms/android-37.0`; if that platform is unavailable in the Android SDK repository in the future or AGP requires different build-tools, update both the workflow and this document.
- `:app:assembleDebug`, `:app:assembleRelease` (local debug-keystore fallback signing) and `:app:lintDebug` (0 errors) have been verified locally. The push workflow's `build` job has passed on GitHub Actions (SDK/NDK/CMake installation, wrapper switch and debug APK artifact); the `release` job has not run yet.
- Optional improvements (not yet added): verify APK signature (`apksigner verify --print-certs`), split release packages by ABI, generate a version override for tags (currently `versionName` is hard-coded).

## 6. Testing

```bash
./gradlew :core:test
```

Test files:

- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ContainerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SignalFilterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/LoudnessMeterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/TestSignalSpectrumTest.kt`

`ContainerTest` covers SPLG write/read, truncation and CRC corruption recovery, WAV/RF64 import/export, statistics CSV and other container behavior. `dsp` tests cover window functions, spectrum calibration, display mapping, peak detection, level statistics, filters and loudness metering; `TestSignalSpectrumTest` checks the test signal's harmonics and low-bin behavior.

The debug APK has been validated on an emulator (microphone / test-signal capture, replay, WAV and compressed-audio import, loudness, record-only mode and the black-screen overlay); the release APK has been installed and smoke-tested for capture. `:app` currently has no automated tests. `:app:lintDebug` passes with 0 errors, and `:core:test`, `:app:assembleDebug` and `:app:assembleRelease` (debug-keystore fallback signing) pass locally.

## 7. Documentation and license conventions

- Documentation: `README.md` (English default; Chinese version `README.zh-CN.md`), `docs/ARCHITECTURE.md`, `docs/ALGORITHMS.md`, `docs/FORMAT.md`, `docs/DEVELOPMENT.md` (this document); Chinese versions live under `docs/zh-CN/`.
- App-layer modules (implemented, still in development): `AnalysisSession` (capture/replay worker, `onFrame` / `onWaveform` / `onLoudness` / `onStatus`, record-only branch), `CaptureService`, `MainActivity`, `SettingsActivity`, `FilesActivity`, `SpectrumView`, `ScopeView`, `Waterfall` (`WaterfallGlView` / `WaterfallCanvasView`, bounded 12-level × 512-row × 512-column time pyramid, adjustable 5 s–1 h span), `WaterfallOverlay`, `PreviewViews`, `AudioDecode`, `ReplayCache`, `Playback`, `AppPrefs`, `ColormapData`, `Palettes`, `Ui`, `UiLabels`, `fft/NativeFft`, `fft/PffftNative`; core additions are `LoudnessMeter` and `SignalFilter`. See [ARCHITECTURE.md](ARCHITECTURE.md).
- License: original project code uses the MIT + NO CLAUDE License (MITNC-1.0, `LICENSE`, copyright "nkh0472", 2026; SPDX custom identifier `LicenseRef-MITNC-1.0`; source-available, not an OSI open source license); third-party components keep their own licenses and are listed in `NOTICE`. When adding third-party code or dependencies, update `NOTICE` and place the license text in the corresponding directory (e.g. `vendor/pffft/LICENSE.txt`).
- Colormaps: available palettes are Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale; the dark theme defaults to Roseus and the light theme to Roseus (reversed). Colormap tables live in `app/src/main/kotlin/dev/spectralog/app/ColormapData.kt`, and the palette entry point is `Palettes`; third-party colormap licenses (mpl-colormaps is CC0; Roseus is MIT, Copyright (c) 2021 Myungchul Keum) are recorded in `NOTICE` — keep them in sync when adding or replacing colormap data.
- When describing features, distinguish "implemented" from "planned / in progress"; do not present roadmap features as existing capabilities.

## 8. FAQ

| Symptom | Things to check |
| --- | --- |
| Gradle Wrapper download slow or times out | Check whether `gradle/wrapper/gradle-wrapper.properties` has been changed; confirm the Tencent mirror is reachable. In CI, use `grep '^distributionUrl='` to confirm it switched to the official source |
| Dependency resolution fails (domestic network) | Add `-PuseChinaMirrors=true`; dependencies need to be resolved again after first enabling |
| `SDK location not found` | Set `ANDROID_HOME` or create `local.properties` |
| Platform 37.0 / NDK / CMake not found | Install with `sdkmanager --install "platforms/android-37.0" "ndk/30.0.16248370" "cmake/4.4.5"` (older tools: use semicolons) and confirm `ANDROID_HOME` points to the same SDK |
| Tag build fails at the "Validate release signing secrets" step | Configure all 4 secrets as described in section 4.2; Base64 must be single-line and be the keystore file content itself |
| Release build comes out debug-signed | Local `SPECTRALOG_KEYSTORE` is unset or the path does not exist; this is the expected fallback behavior of `app/build.gradle.kts`. CI tag builds explicitly prevent this |
| Abnormal behavior related to configuration cache | Temporarily add `--no-configuration-cache` to see if it is related; once fixed, run again without the flag |
