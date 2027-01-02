# SpectraLog Development Guide

English | [简体中文](zh-CN/DEVELOPMENT.md)

[Performance protocol](#1-reproducing-ux-and-performance-reports) · [Toolchain](#2-toolchain) · [Commands](#3-common-commands) · [Testing](#7-testing) · [FAQ](#11-faq)

For local developers and CI maintainers: toolchain requirements, common commands, environment variables, mirror switches and release signing configuration. The historical release verification record corresponds to **v1.4.4** (2026-12-25); `:core:test`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:lintDebug` (0 errors), `:app:assembleRelease` and `:app:signReleaseV31V32` pass locally (273 core tests and 61 app tests). The debug APK has been validated on an emulator for capture, playback, import, loudness/true peak, spectrum averaging, the oscilloscope, the first-launch gesture guide, LeakCanary and Android 13+ per-app language selection; the API 37.2 release build registers its foreground memory budget. The signed v1.4.4 release APK was verified locally and on GitHub (package `dev.spectralog`, version 1.4.4, versionCode 104040, APK Signature Scheme v2, v3, v3.1 and v3.2); features added since the last emulator validation pass have not been manually validated on a device. The earlier v1.3.0 v3.1/v3.2 hybrid APK was verified locally, updated in place over a K0 release install on an API 37 emulator, and launched. GitHub Actions: the main "Test core" job (run 51777340321) and the release job on tag `v1.4.4` (run 51777367603) succeeded. See [README](../README.md) for details and [TODO.md](TODO.md) for remaining unimplemented and unverified work.

## 1. Reproducing UX and performance reports

The release record above is historical. Attach new measurements to a commit and a device. [Work items](TODO.md) use the following protocol. Use synthetic or consented inputs and remove file names, paths and audio from public traces where necessary.

1. **Pair builds.** Use the same toolchain, release optimization, signing arrangement, ABI set, device, refresh rate, power mode and input. Record Android version, native/JVM backend, free space and thermal state. Keep debug builds for diagnosis. LeakCanary and debugger overhead can affect comparisons.
2. **Control the workload.** Start with the [reference signal](VALIDATION.md), 48 kHz, 4096 Hann, 25 ms, default waterfall, no optional overlays. Warm up 30 s and measure 120 s three times per build, alternating builds and allowing cooling. Repeat the affected interaction at the same pace. Repeat once with real input to check routing and I/O. Retain individual results.
3. **Separate costs.** `Benchmark.run` measures representative analysis loops. It excludes actual device reads, storage and screen rendering. Use [system tracing](https://developer.android.com/topic/performance/tracing) for scheduling and stalls, [frame timing](https://developer.android.com/topic/performance/vitals/render) for the UI, and a separate allocation profile for memory. Inspect GL work separately from View timing. Report unavailable counters explicitly.
4. **Report tails.** For each run give p50/p95/p99 worker time after input, effective hop, missed frame deadlines, delivered frames/s, allocation rate, post-warm-up memory trend, verified PCM duration and errors. At 60 Hz the frame period is 16.67 ms, at 120 Hz 8.33 ms. Neither equals the analysis hop. Compare the median of the three run summaries and retain outliers. Investigate changes within run-to-run variability before drawing conclusions.
5. **Check package impact.** Use [APK Analyzer](https://developer.android.com/tools/apkanalyzer) with `apkanalyzer apk file-size <apk>` and `apkanalyzer apk compare <before.apk> <after.apk>`. Report signed universal APK bytes and differences by DEX, native library per ABI, resources and assets. Historical v1.4.4 size was 963,440 bytes. Compare against a freshly built parent under identical conditions.

| Change | Minimum evidence alongside the applicable tests in section 7 |
| --- | --- |
| Display or gestures | Screen dimensions, font scale, theme, locale, before/after steps, TalkBack focus order, reset and cancellation. Check [Android View accessibility](https://developer.android.com/guide/topics/ui/accessibility/views/apps-views), including 48 dp targets. |
| Recording or exports | Input length, output frame count, strict verification, sidecar boundaries, stop/restart and failure paths. Exercise [system document providers](https://developer.android.com/training/data-storage/shared/documents-files) with cancellation and revoked access. |
| DSP | Fixture, reference formula, units, tolerance rationale, both FFT backends where available, effects on existing CSV consumers. |

For a documentation-only change check relative links and anchors, paired language pages, tables and the diff. Keep prior test results attributed to their original release.

## 2. Toolchain

| Item | Version / notes |
| --- | --- |
| JDK | 17 or newer; local development currently uses JDK 25, GitHub Actions uses Temurin JDK 21 |
| Gradle | 9.9.4, used through the Wrapper (no local install needed) |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.4.21 (`:core` uses the `kotlin.jvm` plugin; `:app` uses AGP built-in Kotlin) |
| compileSdk / targetSdk / minSdk | 37.2 (`compileSdk = 37` + `compileSdkMinor = 2`) / 36 / 26 |
| Build-Tools | 37.0.0 (`buildToolsVersion`; also used by `:app:signReleaseV31V32`) |
| JVM target | 17 (same for `:core` and `:app`) |
| NDK | 30.0.16248370 (`ndkVersion` in `app/build.gradle.kts`) |
| CMake | 4.4.5 (`externalNativeBuild.cmake.version` in `app/build.gradle.kts`) |
| ABI | `arm64-v8a`, `armeabi-v7a`, `x86_64` |

AGP 9.x requires JDK 17 or newer; if local `JAVA_HOME` points to an older JDK, the build fails at configuration time. CI and local JDK versions may differ, but both must be ≥ 17.

### 2.1 Android SDK components

Install with `sdkmanager` (newer `cmdline-tools` use slash paths; older releases expect semicolons):

```bash
sdkmanager --install "platforms/android-37.2" "build-tools/37.0.0" "ndk/30.0.16248370" "cmake/4.4.5"
```

`platforms/android-37.2`, `build-tools/37.0.0`, NDK and CMake are explicitly installed in CI; AGP also uses platform-tools as needed. Newer `cmdline-tools` use slash-separated package paths; the workflow detects the older semicolon form from the SDK package list and converts the IDs automatically.

### 2.2 `local.properties`

`local.properties` is ignored by `.gitignore`; do not commit it. Example content (Windows paths need escaped backslashes and colon):

```properties
sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
```

Without `ANDROID_HOME` / `ANDROID_SDK_ROOT` and with no `local.properties`, Gradle reports that the Android SDK cannot be found.

### 2.3 Android CLI (optional)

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

### 2.4 Local build, step by step

1. Install JDK 17 or newer and set `JAVA_HOME`.
2. Install the Android SDK components listed above with Android Studio or `sdkmanager`.
3. Create `local.properties` in the repository root (ignored by Git, see above) with `sdk.dir` pointing at your SDK.
4. Run `./gradlew :core:test :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` from the repository root (other commands are listed in section 3).

## 3. Common commands

Run from the repository root (on Windows use `gradlew.bat` instead of `./gradlew`):

```bash
# :core unit tests (JUnit 4)
./gradlew :core:test

# :app unit tests (JUnit 4, JVM)
./gradlew :app:testDebugUnitTest

# Debug APK (local development only; debug-signed and not published)
./gradlew :app:assembleDebug

# Release APK (R8/resource shrinking enabled for release)
./gradlew :app:assembleRelease

# Android lint on the debug variant (passes locally with 0 errors)
./gradlew :app:lintDebug

# Same check sequence as the CI "Test core" job
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug

# Clean
./gradlew clean
```

`gradle.properties` enables `org.gradle.caching=true` and `org.gradle.configuration-cache=true`; if you hit configuration-cache problems after changing build scripts, first try `./gradlew --stop` or temporarily add `--no-configuration-cache` to diagnose (do not commit `--no-configuration-cache` into scripts).

`:core` test output is configured to print only `failed` / `skipped` events, with full stack traces on failure.

## 4. Gradle Wrapper and mirrors

- The `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` points to Gradle 9.9.4 on the Tencent mirror, with `distributionSha256Sum` (`b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`) and `networkTimeout=60000`. The checksum is pinned, so the same distribution is verified even when the download source is replaced.
- GitHub Actions replaces `mirrors.cloud.tencent.com/gradle` in `distributionUrl` with `services.gradle.org/distributions` inside the runner (see `.github/workflows/android.yml`) to reduce uncertainty when overseas runners access the domestic mirror; local development does not rewrite it and uses the mirror directly. To use the official source locally, edit `distributionUrl` manually and keep `distributionSha256Sum` consistent.

### 4.1 Dependency repository mirrors (`-PuseChinaMirrors=true`)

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

## 5. Dependencies and environment variables

Dependency versions are centralized in `gradle/libs.versions.toml`: `agp 9.5.3`, `kotlin 2.4.21`, `jtransforms 3.1`, `leakcanary 2.14`, `junit 4.13.2`, `coroutines 1.11.0`, `activity 1.13.1`, `lifecycle 2.11.1` and `insights-lint 0.1.5`. `:core` depends on `com.github.wendykierp:JTransforms:3.1` (which transitively brings in Apache Commons Math 3.5 and JLargeArrays 1.5) and JUnit 4 for tests. `:app` uses JUnit 4 for JVM tests, `debugImplementation(libs.leakcanary.android)` for leak detection in debug builds, coroutines plus `activity-ktx`/`lifecycle-viewmodel-ktx`/`lifecycle-runtime-ktx`, and `lintChecks(libs.play.policy.insights.lint)`. The insights-lint `LoginCredentials` detector is disabled in `app/build.gradle.kts`: insights-lint 0.1.5 calls `Context.getMainProject()` during module analysis and crashes under AGP 9.5.3, and the app has no login feature; the remaining policy checks stay enabled.

### 5.1 Release signing environment variables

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
- The AGP release signing config enables APK Signature Scheme v2 and v3 with the existing K0 key. `:app:signReleaseV31V32` (section 5.1.1) produces `app-release-v31-v32.apk` with K0 for v2/v3, C1 for v3.1 and C2 + PQC1 for v3.2.
- `ndk.abiFilters` in `defaultConfig` builds the native library for `arm64-v8a`, `armeabi-v7a` and `x86_64`, and each debug/release build produces one universal APK: `app-debug.apk` / `app-release.apk` (or `app-release-unsigned.apk` without release signing); the optional hybrid task additionally writes `app-release-v31-v32.apk`. No ABI splits are configured, so there are no per-ABI APK outputs. The `armeabi-v7a` build uses the NDK's default NEON target without VFPv4 runtime dispatch. Do not also configure `splits.abi`; it conflicts with `ndk.abiFilters`.
- `compileSdk = 37` with `compileSdkMinor = 2` targets Android 17 QPR2, and `buildToolsVersion = "37.0.0"` pins the Build-Tools used by the build. `defaultConfig.resourceConfigurations` lists all ten app locales and `androidResources.generateLocaleConfig = true` (with `app/src/main/res/resources.properties` containing `unqualifiedResLocale=en`) generates the Android 13+ `locales_config.xml`. Debug builds `debugImplementation` LeakCanary 2.14; app JVM tests use JUnit 4.
- Release-only `app/src/release/AndroidManifest.xml` declares `<memory-budget>` limits of 256 / 192 / 128 MiB for foreground / perceptible / background. `SpectraLogApplication` installs `MemoryBudgetCompat` only in non-debug builds; it guards API 37.2 (`Build.VERSION.SDK_INT_FULL >= CINNAMON_BUN_2`), registers a package over-budget listener on the main looper, and trims the replay cache on a background thread when notified. Debug builds declare and register no memory budgets.

Local release build with environment variables (PowerShell):

```powershell
$env:SPECTRALOG_KEYSTORE = 'C:\keys\spectralog-release.jks'
$env:SPECTRALOG_KEYSTORE_PASSWORD = '...'
$env:SPECTRALOG_KEY_ALIAS = 'spectralog'
$env:SPECTRALOG_KEY_PASSWORD = '...'
.\gradlew.bat :app:assembleRelease
```

(For bash use `export SPECTRALOG_KEYSTORE=...`. Alternatively create a root `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`; it is gitignored, as are `*.jks`, `*.keystore`, `*.p12` and `*.b64`. Do not write real keys/passwords into tracked repository files.)

#### 5.1.1 v3.1 and v3.2 hybrid release signing (Android 17+)

APK Signature Scheme v3.1 (API 33+) rotates to a new classic signer through a lineage. v3.2 (Android 17 / API 37+) adds a hybrid classical + ML-DSA (PQC) signer pair. AGP 9.5.3 cannot emit either, so `:app:signReleaseV31V32` runs the Build-Tools 37.0.0 `apksigner` on the already K0-signed AGP output. The original K0 key remains the v2/v3 signer for API 32 and below and the upgrade path from every existing release. Do not reuse the new keys for other roles.

The hybrid bundle is kept outside the repository, in a directory that is not tracked by git (for example `C:\keys\spectralog-hybrid-bundle`):

| File | Role |
| --- | --- |
| `c1.p12` | EC P-256, alias `c1`; v3.1 signer for API 33–36, lineage K0 → C1 |
| `c2.p12` | EC P-256, alias `c2`; v3.2 hybrid classical signer, lineage K0 → C1 → C2 |
| `pqc1.p12` | ML-DSA-65, alias `pqc1`; v3.2 hybrid PQC signer, lineage K0 → C1 → PQC1 |
| `lineage-k0-c1.bin` | K0 → C1 |
| `lineage-k0-c1-c2.bin` | K0 → C1 → C2 |
| `lineage-k0-c1-pqc1.bin` | K0 → C1 → PQC1 |
| `hybrid-signing.properties` | Bundle password and file/alias names; **contains secrets**, never commit it |

The K0 and C1 entries in the extended lineages carry the ROLLBACK capability. Certificate SHA-256 fingerprints:

| Key | SHA-256 |
| --- | --- |
| K0 (existing, RSA 4096, alias `spectralog`) | `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0` |
| C1 (v3.1) | `12b83668cb87ccb11320a02f849b9140e1583c99188e9cffdc6c74ba22c96bef` |
| C2 (v3.2 hybrid classical) | `c12c31b3144a10c07584034af2ade9319b0884c343b880795c527ba0c0d6909e` |
| PQC1 (v3.2 hybrid PQC) | `c1faa651fec44b13eac2ad3b7d5313f2b6cb0f1e39466a94ea0d3591d1e24d20` |

Local build (PowerShell): the four K0 values are still required. Also point the task at the bundle with either the environment variable or the ignored `keystore.properties` property:

```powershell
$env:SPECTRALOG_HYBRID_BUNDLE_DIR = 'C:\keys\spectralog-hybrid-bundle'
.\gradlew.bat :app:assembleRelease :app:signReleaseV31V32
```

```
# Ignored root keystore.properties; environment variables take precedence
hybridBundleDir=C:/keys/spectralog-hybrid-bundle
```

The task is enabled only when the K0 release signing configuration is complete; plain `:app:assembleRelease` is unchanged and still produces `app-release.apk`. The task needs Build-Tools 37.0.0 (resolved from `ANDROID_HOME`, `ANDROID_SDK_ROOT` or `local.properties` `sdk.dir`) and writes `app-release-v31-v32.apk`. Verify with:

```powershell
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify --verbose --print-certs app-release-v31-v32.apk
```

Expected: `Verified using v2 scheme: true`, v3 true, v3.1 true, v3.2 true, v1/v4 false, and `Number of signers: 1`. V3.0 K0 has maxSdkVersion 32; V3.1 C1 has minSdkVersion 33; both V3.2 hybrid signers have minSdkVersion 36 (dev release=true) and maxSdkVersion 2147483647. `36 (dev release=true)` is apksigner's rendering of Android 17 / API 37. The task deliberately omits `--max-sdk-version` so future platforms stay covered. Android 17+ uses v3.2, Android 13–16 uses v3.1, and older platforms use v2/v3 with the original K0 certificate. The hybrid APK was verified locally, installed on the API 37 emulator after the K0 baseline, updated in place, and launched.

The published v1.4.4 release APK: package `dev.spectralog`, versionCode 104040, versionName 1.4.4, minSdk 26, targetSdk 36, one universal APK (`SpectraLog-v1.4.4.apk`, 963,440 bytes), verified with APK Signature Scheme v2, v3, v3.1 and v3.2. The v1.1.0 and v1.2.0 releases were split per ABI; the legacy v1.0.0 single APK used v2 only, and v1.2.1 was the first universal release. Release signing key K0 certificate SHA-256: `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`. The maintainer's local release key is kept outside the repository as a PKCS12 keystore (alias `spectralog`, RSA 4096); only the ignored `keystore.properties` refers to it.

### 5.2 GitHub Actions secrets

Configure in the repository under Settings → Secrets and variables → Actions:

| Secret | Use in the workflow |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 of the release keystore (**single line**, no line breaks) |
| `ANDROID_HYBRID_BUNDLE_BASE64` | Base64 of a zip of the hybrid bundle directory (**single line**, no line breaks); contains the C1/C2/PQC1 keystores, lineages and password properties. Required for tag builds |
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

Hybrid bundle (the zip must contain `hybrid-signing.properties` at its root):

```powershell
Compress-Archive -Path 'C:\keys\spectralog-hybrid-bundle\*' -DestinationPath 'spectralog-hybrid-bundle.zip' -Force
[Convert]::ToBase64String([IO.File]::ReadAllBytes('spectralog-hybrid-bundle.zip')) | Set-Content spectralog-hybrid-bundle.zip.b64 -NoNewline
```

```bash
(cd spectralog-hybrid-bundle && zip -qr ../spectralog-hybrid-bundle.zip .)
base64 -w0 spectralog-hybrid-bundle.zip > spectralog-hybrid-bundle.zip.b64
```

Treat the bundle zip and its base64 as signing secrets. Do not commit them; the ignored file globs already cover `*.b64`.

## 6. CI workflow (`.github/workflows/android.yml`)

Triggers: push to any branch, push of `v*` tags, pull_request, workflow_dispatch. The concurrency group is `${{ github.workflow }}-${{ github.ref }}`, and pull_request runs cancel older runs in the same group.

| Job | Condition | Step summary | Output |
| --- | --- | --- | --- |
| `build` (display name **Test core**) | push (non-tag) / PR / manual | checkout → JDK 21 → `gradle/actions/setup-gradle@v4` → install `platforms/android-37.2`, `build-tools/37.0.0`, `ndk/30.0.16248370`, `cmake/4.4.5` (with semicolon/slash separator fallback) → switch wrapper distribution source to official → `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug --stacktrace` | No APK and no artifacts are built or uploaded (GitHub Actions artifacts count is 0) |
| `release` (display name **Sign and publish release APK**) | `v*` tags only | same environment setup → validate 5 secrets (fail immediately with an `::error::` message, **no build, no publish**, if missing) → decode K0 keystore to `$RUNNER_TEMP/spectralog-release.keystore` and write `SPECTRALOG_*` variables to `$GITHUB_ENV` → decode the hybrid bundle zip to `$RUNNER_TEMP/spectralog-hybrid-bundle` and export `SPECTRALOG_HYBRID_BUNDLE_DIR` → `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:signReleaseV31V32 --stacktrace` → copy `app/build/outputs/apk/release/app-release-v31-v32.apk` to `dist/SpectraLog-<tag>.apk`, verify that it contains `lib/<abi>/libspectralog_fft.so` for `arm64-v8a`, `armeabi-v7a` and `x86_64` → verify with `apksigner 37.0.0 verify --verbose --print-certs` and require v2, v3, v3.1 and v3.2 true, both hybrid signers and the V3.1 signer present, and the K0 certificate SHA-256 digest → publish with `softprops/action-gh-release@v2` (`contents: write`, `GITHUB_TOKEN`; marked prerelease when the tag name contains `-`) → remove the temporary keystore and hybrid bundle | GitHub Release asset `SpectraLog-<tag>.apk` only (`LICENSE`/`NOTICE` are bundled in the APK and shown in About) |

Notes:

- The workflow only reads repository secrets and does not push to any mirror or registry; it also configures no external publishing credentials. `LICENSE` and `NOTICE` are bundled inside the APK as assets and shown in the About dialog; the release job does not attach them as separate GitHub Release assets. The push/PR job runs `:core:test`, `:app:testDebugUnitTest` and `:app:lintDebug` but builds no debug APK.
- Both jobs check out full history and tags (`fetch-depth: 0`) so the app version is derived from the tag being built.
- On push, pull_request and manual runs the workflow builds and uploads no APK or artifacts (GitHub Actions artifact count is 0; two old debug artifacts were deleted).
- The platforms and tools explicitly installed by the workflow are `platforms/android-37.2`, `build-tools/37.0.0`, `ndk/30.0.16248370` and `cmake/4.4.5`; if those packages are unavailable in the Android SDK repository in the future, update both the workflow and this document.
- `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease` (signed via `SPECTRALOG_*` environment variables or `keystore.properties`; unsigned when no signing config is provided), `:app:signReleaseV31V32` and `:app:lintDebug` (0 errors) have been verified locally. The "Test core" job has passed on GitHub Actions (run 51777340321); the release job has passed end-to-end on tag `v1.4.4` (run 51777367603), publishing one signed universal APK verified with `apksigner` (v2, v3, v3.1 and v3.2). The v1.4.4 release (2026-12-25) contains only `SpectraLog-v1.4.4.apk` (963,440 bytes); `LICENSE` and `NOTICE` are bundled in the app. The earlier v1.4.0 release also published them as assets. It is not a prerelease.
- Local CI: `scripts/local-ci.ps1` (PowerShell 7) exports the selected Git tree with `git archive` and runs `:core:test`, `:app:testDebugUnitTest`, `:app:assembleDebug` and `:app:lintDebug` in a separate work directory, so nothing is built inside the checkout (`-Release` adds the release build and, when the signing variables and hybrid bundle are set, `:app:signReleaseV31V32`). It reads `javaHome`, `androidHome`, `gradleUserHome` and `workRoot` from `local-ci.properties` (gitignored) or from the file named by `SPECTRALOG_CI_CONFIG`; `-Index` runs the same checks on the staged tree (used by the pre-commit hook), and `-Ref` selects a commit, tag or branch.
- Remaining unimplemented and unverified work is tracked in [TODO.md](TODO.md).

## 7. Testing

```bash
./gradlew :core:test :app:testDebugUnitTest
```

At the time of writing, the local JVM suite has 414 core tests (36 core suites) and 1231 app tests (112 app suites), all passing; `:app:lintDebug` reports 0 errors. The counts in the paragraphs below were updated for that tree.

Test files:

- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BandSpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ContainerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SignalFilterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/LoudnessMeterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/TestSignalSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/SignalToneGeneratorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/ScopeMathTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAveragerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/TruePeakTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgStrictTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/WavRobustTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgMetadataTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgAnalysisComparisonTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ExtendedStatsCsvTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakConfidenceTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectralNoiseFloorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BandPowerIntegratorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/RobustNoiseFloorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PitchDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/TunerPitchAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/AcousticWeightingTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/EnvelopeSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/HarmonicFamilyDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakTrackerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakDriftTrialTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/EventDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/MicCorrectionTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BaselineCompatibilityTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PartialSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SessionArchiveTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgWriterSyncTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/Rt60AnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/RoomModesTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/ThdAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/OrderAnalysisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SegmentCsvAsyncTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/NumericInputRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ScopeFormatTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SpectrumViewTransformTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SessionUiStateStoreTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SessionReportingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WorkerStopWaiterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AutoDbRangeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/GestureAxisLockTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerReadoutFormatterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerModeStateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ArchiveScreenshotNamesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TriggeredCaptureGateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SegmentRotationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayPacingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayPauseTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LiveDisplayCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallAlignmentTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallPaletteTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/QuickParamsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MainHeaderLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/HeaderActionLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordControlLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CalibrationEntryTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallHistoryIntervalTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PerformanceActionTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ActiveFilePolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AudioSourceIdentityTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/StorageEstimateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FileOperationsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayCacheTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PairedTrialTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CaptureMetadataTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/IntegrityCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecoveryOperationsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AccessibilityStepsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FileListLoaderTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordOnlyAnalysisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordOnlyDataEquivalenceTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BaselineContextTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReadingCopyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BandPowerReadingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ConfigSlotTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SafUrisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TriggerPreviewTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CapabilityCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/OnboardingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CalibrationWizardTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FrequencyResponseWizardTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DisplayFrameCoalescerTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallCursorGeometryTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DisplayDefaultsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MonitorHudTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MonitorOverlayTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SettingsModeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerNeedleMathTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerTargetsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerToneTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AppLanguageTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LearningCenterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/InputSelectionTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CaptureInputResolverTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/StereoChannelReaderTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CurveExportTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FrameRateCapTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallTimeAxisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SignalWindowSizingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SpectrumHoldPolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BackNavigationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/HarmonicSelectionRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DialogButtonRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ThemeModeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackerTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackTextTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackOverlayTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RoomExcitationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RoomExcitationHintTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticStringsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallJitterFillTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LoudnessSplOffsetTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticCsvTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticInputTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticReadoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/Rt60ReadoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AutoRangeRestartPolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallHistoryCacheTest.kt`

`SpectrumAnalyzerTest` covers window functions, spectrum calibration, display mapping, peak detection and level statistics. `BandSpectrumAnalyzerTest` covers 1/3-octave band levels, Constant-Q calibration, and non-uniform frame lookup, peak and noise-floor behavior. `LoudnessMeterTest` covers mono and weighted multi-channel loudness and true peak; `SpectrumAveragerTest` covers power-average and exponential modes; `ScopeMathTest` covers trigger selection, measurements and timebase availability; `TruePeakTest` covers 4× oversampled peak detection. `SignalFilterTest` and `TestSignalSpectrumTest` cover filters and the built-in test signal; `SignalToneGeneratorTest` covers sine harmonics, harmonic distribution and even-harmonic support. `ContainerTest` covers SPLG write/read, truncation and CRC corruption recovery, WAV/RF64 import/export, statistics CSV and other container behavior. `SplgStrictTest` covers flags, strict verification, repair and strict frame counting; `WavRobustTest` covers EXTENSIBLE GUID validation, RF64 ds64 handling, strict truncation and LIST/INFO export; `SplgMetadataTest` covers optional metadata, bookmarks, validation and compatibility. `PeakConfidenceTest` covers peak confidence and resolvability labels; `SpectralNoiseFloorTest`, `BandPowerIntegratorTest` and `RobustNoiseFloorTest` cover PSD/ENBW noise floor, band power integration and robust statistics; `PitchDetectorTest` covers YIN pitch detection, note/cents output and low-confidence handling; `TunerPitchAnalyzerTest` covers the lightweight tuner profile ranges, decimation into 8–16 kHz, 5–10 Hz detection cadence, silence handling, filter-state safety and threshold classification; `TunerModeStateTest` (app) covers the tuner-mode preference independence, worker-restart requirement and panel/UI visibility derivation; `AcousticWeightingTest` covers A/C/Z frequency responses, weighted percentiles and crest statistics; `EnvelopeSpectrumTest` covers AM/beat modulation peaks, selected-band isolation, sideband selection and anti-aliasing; `HarmonicFamilyDetectorTest` covers missing fundamentals, odd/even families, drift tolerance and candidate ranking; `PeakTrackerTest` covers chirp and drifting-tone association, drift, width/Q and track retirement; `EventDetectorTest` covers click/relay detection, default suppression, trigger selection, merging, hold extension and validation; `ExtendedStatsCsvTest` covers the versioned single-row summary, Lp windows, robust/PSD columns, validation and blank fields. `ScopeFormatTest` and `SpectrumViewTransformTest` cover the app's scope formatting and spectrum transform math, including extreme-pinch and invalid-scale bounds. `SessionUiStateStoreTest` covers the session UI state derivation and `StateFlow` updates; `WorkerStopWaiterTest` covers non-blocking worker waits and the timeout callback; `AutoDbRangeTest` covers floor-clamped-bin exclusion, the visible-window p20 floor and strongest peak, five-frame median aggregation, warm-up/reset and span limits; `GestureAxisLockTest` covers single-axis gesture locking; `TunerReadoutFormatterTest` covers tuner readout formatting for OK, low-confidence and not-applicable results; `ArchiveScreenshotNamesTest` covers safe archive screenshot naming and extension fallbacks; `TriggeredCaptureGateTest` covers level-triggered pre-roll buffering, post-roll timing, retrigger extension and PCM RMS handling; `SegmentRotationTest` covers segmented-capture duration/byte rotation, retention trimming and CSV sidecar removal, plus segment-boundary writer ordering, retention of one segment and next-segment open failures. `ReplayPacingTest` covers absolute sample-clock replay deadlines, fake-clock processing delays and cancellation, 44.1 kHz rounding, partial tails and separate jitter/pacing metrics.

The Settings performance benchmark now has JVM coverage for settings snapshots, duplicate-case planning, effective timing and backend labels (`BenchmarkTest`); the real-time overload warning has been validated on an emulator only. Replay pacing has JVM coverage for absolute deadlines, fake-clock delays, cancellation, rounding and partial tails (`ReplayPacingTest`); real device replay timing has not been measured. The live display check has JVM coverage for start gates, phase timing, first-frame timeout, warm-up and late exclusion, draw deduplication, both-edge gaps, p95/overruns, write timing, fixed-buffer truncation, invalidation and restart (`LiveDisplayCheckTest`); its UI, refresh-rate tracking and result dialog have not been validated on a device. Session status and output reporting has JVM coverage for derived phases and notifications, output plans, validation, permission handling, trigger transitions and screen-wake preservation (`SessionReportingTest`, `SessionUiStateStoreTest`); device notification text, permission prompts and UI after replay/stop remain unvalidated. Waterfall history alignment has JVM coverage for horizontal-axis changes, dB/palette/span preservation, empty history, log/linear switching, reset, gesture cancellation/coalescing and new-row/cursor column agreement (`WaterfallAlignmentTest`); Canvas/GL rendering, toast timing and device gestures remain unvalidated. Curve CSV export, frame-rate cap mapping and waterfall time-axis ticks have JVM coverage (`CurveExportTest`, `FrameRateCapTest`, `WaterfallTimeAxisTest`). The performance action has JVM coverage for visible-target caps, unknown refresh rates, threshold boundaries, decision ordering, FFT interval selection, hysteresis, draw-gap tracking and live-check evidence mapping (`PerformanceActionTest`); its device UI and thresholds remain unvalidated. Audio source resolution has JVM coverage for preferred/fallback selection, start-failure finality, handle release, synthetic/unknown sources and status/metadata agreement (`AudioSourceIdentityTest`); real-device AudioRecord preset acceptance and fallback remain unvalidated. Active capture-output protection has JVM coverage for canonical identities, active-output membership, stale/missing/replaced files, worker snapshot merging and delete/export guard order (`ActiveFilePolicyTest`, `SegmentRotationTest`); device UI, SAF and filesystem metadata paths remain unvalidated. The recording storage estimate has JVM coverage for decimal/MiB arithmetic, size-limit overshoot, Deflate/triggered/CSV-only/no-output lines, retention including the active segment, failed free-space queries and internal fallback (`StorageEstimateTest`); its Settings layout, locale decimal separators and device `StatFs` paths remain unvalidated.

File-analysis replay pause/resume has JVM coverage for hop-boundary waits, retained frame and timestamp, pacer origin shifting and cancel/release paths (`ReplayPauseTest`, 14 tests), plus replay-paused UI state derivation (`SessionUiStateStoreTest`, 10 tests); device UI, real replay timing and paused-worker behavior remain unvalidated.

The waterfall palette path has JVM coverage for palette-table equivalence, reusable GL palette buffer and RGB cache, dirty tracking on actual colormap or dB-range changes, context recreation upload and history row scratch reuse (`WaterfallPaletteTest`, 6 tests); GL/Canvas rendering, EGL context loss and device frame timing remain unvalidated.

`MicCorrectionTest` covers correction CSV parsing, SHA-256 identity, log-frequency interpolation, clamping and copy-on-write frame correction; `SessionArchiveTest` covers fixed-order local ZIP layout, verbatim entries, deterministic timestamps, invalid-input rejection and report generation.

Asynchronous SPLG sync has JVM coverage for the daemon sync thread (name and termination on close), periodic fsync only for new blocks, non-overlapping syncs, no thread leaks across writers, a blocking fsync not blocking block writes, failed syncs being swallowed and retried, `close()` waiting for an in-flight sync then syncing after the end marker, `flush(sync = true)` syncing only on request, and a long sync interval still syncing once at close (`SplgWriterSyncTest`, 9 tests); device storage stalls, power loss and the UI capture path remain unvalidated.

Baseline compatibility has JVM coverage for producing-session provenance and actual frequency grids, stale/unprovenanced frames, FFT versus band comparison rules, replay rate differing from the microphone setting, filter/effective hop/averaging/mic-correction identity, display-only preservation, restoring compatibility and exact self-subtraction (`BaselineContextTest`, 13 tests; `BaselineCompatibilityTest`, 6 tests); device UI, real replay/microphone wiring and live microphone-correction changes during replay remain unvalidated.

File operations have JVM coverage for identity and failure classification, staged import/export validation, no-clobber publication, orphan size-0 destination cleanup, and replay-cache verification and rebuild (`FileOperationsTest`, 9 tests; `ReplayCacheTest`, 6 tests); device SAF providers, grant expiry and process-death behavior remain unvalidated.
Paired live trials have JVM coverage for single-option interval/FFT/visual-layer comparisons, before/after rates, gaps, overruns and resolution/cadence summaries, refresh-rate tolerance, the FFT interval cap, restore of the one previous value, zero draws, a single stall, a 6% occupancy layer suggestion, reuse of the shared decision function, and independent results for first-check, no-option, multiple-change, condition-mismatch and interruption cases (`PairedTrialTest`, 20 tests); device dialog, restore/confirmation/restart flows and translated strings remain unvalidated.

Capture analysis metadata has JVM coverage for mode/hop/FFT/filter/averaging generation, omitted inapplicable fields, legacy metadata handling and read-only recorded-versus-current comparison (`CaptureMetadataTest`, 10 tests; `SplgAnalysisComparisonTest`, 8 tests); the Files dialog and SAF behavior remain unvalidated.

On-demand SPLG integrity checks have JVM coverage for complete/verified-prefix/no-usable-audio/read-failure classification, validated frames/duration, footer matching/mismatch/missing/unknown, failure offsets, read-failure versus content damage, valid empty files, active/missing/stale row eligibility and 256-block streaming with unchanged source bytes (`IntegrityCheckTest`, 7 tests; `SplgStrictTest`, 18 tests); the Files dialog, SAF and permission-loss paths remain unvalidated.

Recovered copies have JVM coverage for verified-prefix eligibility, retained/discarded explanations, strict copy verification and decoded frame count, collision-free publication, source-change/active-output/failure cleanup and an unchanged original (`RecoveryOperationsTest`, 17 tests); the Files dialog and SAF paths remain unvalidated.

Accessibility helpers have JVM coverage for range-selection actions, logarithmic/linear frequency stepping and clamping, zoom bounds and monotonicity, selection clamping, cursor fraction, time-span doubling/halving in 5–3600 s, waterfall share 20–70%, nearest 2 ms scope time base and frequency/level formatting (`AccessibilityStepsTest`, 10 tests); actual view focus order, TalkBack announcements, 320 dp/200% font, orientations, themes and translated strings remain unvalidated.

File list loading has JVM coverage for empty and missing directories, extension filtering, newest-first sorting with metadata and file identity, matching stems, cancelled or stale/superseded scan rejection, request generations, and action ordering/enabled policy while a file is being written (`FileListLoaderTest`, 8 tests); device ListView recycling, scrolling, TalkBack focus restore and deletion after scrolling remain unvalidated.

Record-only capture has JVM coverage for SPLG-only no-op behavior, CSV-mode filter/analyzer advancement and CSV/PCM equivalence, and raw/Deflate, triggered and segmented PCM/timestamp/metadata equivalence (`RecordOnlyAnalysisTest`, 3 tests; `RecordOnlyDataEquivalenceTest`, 3 tests); end-to-end AudioRecord capture, all filter/averaging combinations and device performance remain unvalidated.

Reading copy has JVM coverage for cursor and nearest-interpolated-peak readings, absolute and baseline-difference variants, incompatible baselines, invalid/unprovenanced/stale/out-of-range frames, band modes, snapshot and token checks, and footer/marker number formatting (`ReadingCopyTest`, 11 tests); device button and chooser layout, clipboard, TalkBack and locale switching remain unvalidated.

Band power has JVM coverage for interior-bin selection, the reference integration result, inclusive bin centres and effective edges, non-finite levels, window/ENBW handling, DC/Nyquist/bad-range/band-frame/stale/unprovenanced rejection, NO_LEVEL handling and RMS formatting (`BandPowerReadingTest`, 23 tests); device selection, confirmation/result dialogs and TalkBack behavior remain unvalidated.

Configuration slots have JVM coverage for versioned/tolerant serialization, duplicate names and ids, save/apply/rename/delete outcomes, dirty state, defaults and missing keys (missing display booleans use the new true defaults while an explicit false is preserved), calibration references, the recording/replay switch policy, loudness-off/Save-CSV-on defaults with missing-key and explicit overrides, input route/channel slot persistence with legacy-slot defaults, legacy waterfall background slots being ignored without rewriting the key, and the Restore defaults recording/replay guard (`ConfigSlotTest`, 35 tests); Settings/footer UI, device slot dialogs and restart flows remain unvalidated. The settings modes and defaults have JVM coverage: `SettingsModeTest` (16 tests) covers the Basic/Advanced tier catalogue (60 settings ids including the new Theme row), display controls staying Basic, Simple as the default, max-hold/averaging rules and the removed waterfall background setting absent; the slot tests above cover loudness-off/Save-CSV-on defaults, missing-key/explicit overrides, input route/channel persistence with legacy slot defaults and the Restore defaults guard. Settings layout, collapsed sections, dialogs and translations remain unvalidated on a device.

Monitoring HUD, record control and pause monitoring have JVM coverage for row visibility (live monitoring hides Slot/Preset and output parameters; recording/errors keep status and detail; replay keeps outputs; errors stay visible in every state), elapsed recording formatting, strongest/other peak grouping, separator peak-label formatting without indices, and pause state/control/auto-start/frame gating (`MonitorHudTest`, 25 tests). Device rendering, 1 Hz blink timing, pause transitions across recording/replay/tuner/blackout and compact/landscape/200% font layouts remain unvalidated. The floating stats window and compact header have JVM coverage for collapse state (fresh installs start collapsed; instance state takes precedence over the remembered last-exit state), row and pause-icon visibility, overlay height caps, narrow-host row padding and scroll fraction, the 160 dp/host−16 dp width clamps and the remembered dragged width (`MonitorOverlayTest`, 24 tests); device rendering, TouchDelegate hit areas, overlay transparency/height and TalkBack remain unvalidated.

Input route and channel selection has JVM coverage for route id and duplicate-label normalization, stereo capability, channel options and mono fallback (`InputSelectionTest`, 10 tests); attempt order across logical channel, input route and source preset, initialization-only retry, final start failure, handle release and requested/observed route confirmation and fallback (`CaptureInputResolverTest`, 15 tests); left/right extraction, pending samples across reads, partial/zero/negative reads and mono conversion (`StereoChannelReaderTest`, 11 tests); and identity/status/metadata plus legacy compatibility (`AudioSourceIdentityTest`, 18 tests). Platform route reporting, OEM stereo behavior, actual microphone-to-channel mapping and device capture with left/right selection remain unvalidated.

The trigger threshold preview has JVM coverage for quiet, isolated-pulse, sustained-tone and threshold-straddling input, agreement with the triggered gate on identical PCM, inclusive threshold equality, hypothetical pre/post-roll audio and merged segments, hop-duration dependence, automatic stop, overlap notes, defensive empty/invalid input and the settings hop formula (`TriggerPreviewTest`, 14 tests); device UI and preview flows were validated on the API 37.2 emulator (quiet and crossing results, auto-stop and no files or settings changed); physical-device audio, accessibility and locale strings remain unvalidated. SAF URI validation has JVM coverage for valid content authorities and rejected non-content, null and malformed schemes/authorities (`SafUrisTest`, 3 tests); the resolver-open helpers additionally reject a null path and normalized document paths starting with `/data` before opening a provider stream, and the GitHub CodeQL content-URI resolution alerts are fixed. Document picker import/export flows were validated on the API 37.2 emulator; unusual custom providers remain unvalidated. Hardware capability checks have JVM coverage for first-run prompt and skip completion, permission-denied classification, per-preset success/fallback/failure, per-rate rejection, native FFT availability/setup failure, storage destination/free-space results, notification/screen-wake/display rows, emulator-only classification, report ordering and next actions without mutating settings (`CapabilityCheckTest`, 36 tests); device probes and real UI were validated on the API 37.2 emulator (emulator-only classification, denied/granted states, skip and re-run); physical-device audio probes, translated strings and a real-device matrix remain unvalidated. First-run onboarding has JVM coverage for step order and action mapping, flow navigation, prompt gating (seen, tuner mode, full-screen blackout, dialogs and permission requests), replay gating, legacy gesture/capability prompt migration and preference behavior (`OnboardingTest`, 25 tests); `CalibrationEntryTest` (1 test) covers stopping plain live monitoring for the calibration deep link while recording and replay remain guarded. A short API 37 emulator pass checked the calibration deep link and the single-line title at 320 dp with 200% font; landscape, TalkBack, illustrations, first-run presentation, replay links and translated strings remain unvalidated. Calibration wizards have JVM coverage for strict CSV validation (empty, oversized, invalid UTF-8, header columns, unknown or unsupported units, parse failure and range), preview points, coverage, SHA-256 and curve construction, single-use apply and cancel; reference-level bounds, weighting rules, measurement gates (short, no weighted level, clipped, low headroom, quiet, unstable and offset range) and offset math; and wizard state flows without mutating settings (`CalibrationWizardTest`, 43 tests); device picker/UI, live microphone measurement, permission, rotation and translated strings remain unvalidated. Display-frame coalescing has JVM coverage for first-submit scheduling, latest-value takeover, clear/reschedule and a shared-clock simulation at 60/120 Hz refresh with 10/25 ms deliveries (`DisplayFrameCoalescerTest`, 4 tests); `MainActivity` keeps per-delivery analysis provenance, trigger/CSV/raw PCM, waterfall history and live-check delivery timing while display-only work drains the latest frame and the scope coalesces separately; real 60/120 Hz panel latency, longest gaps, allocations, one-hop waterfall bucket maxima/max hold and scope Hold/background/config-change paths remain unvalidated.

Guided frequency-response calibration has JVM coverage for the 250–8000 Hz 1/3-octave plan and sample-rate limits (8, 16, 44.1 and 48 kHz accepted; 4 kHz rejected), setup confirmation, per-band reference readings and reference CSV coverage, reference bounds and spread, stimulus timeline and band-frame collection, clipping/headroom/level/SNR/stability/frame-count failure gates, relative-response and correction math, generated CSV/SHA-256 and apply/cancel state flows (`FrequencyResponseWizardTest`, 47 tests, including dot/comma decimal parsing in `parseFrReferenceNumber`). SettingsActivity wizard UI, AudioTrack playback timing and anchoring, microphone permission, rotation, real acoustic measurement and translated strings remain unvalidated on a device.

The waterfall cursor geometry has JVM coverage for the symmetric flanking pair around the selected frequency, clamping at display edges, zero/width and narrow-view boundaries, and fallback for invalid width, center or gap (`WaterfallCursorGeometryTest`, 8 tests); `WaterfallGestureOverlay` draws two thin lines with a small top handle, leaving the middle clear; device rendering, contrast and translated strings remain unvalidated.

The settings defaults and automatic range now have JVM coverage: `DisplayDefaultsTest` (4 tests) covers fresh defaults, one-time migration for old installs, fresh installs without prior keys and preservation of later manual overrides; `AutoDbRangeTest` (40 tests) covers floor-clamped-bin exclusion, p20 floor and all-floor fallback, single-frame and single-bin outliers, five-frame median aggregation, sustained changes, the 30–120 dB span and margin ordering, 0 dB top and −120 dBFS bottom limits, warm-up/reset timing, invalid/empty windows and custom span limits, the 10-second damping window (at most 2 dB movement per update, 1 dB hysteresis, direct target after the window), `AutoRangeHint.shouldShow`, and resetStatsKeepingRange holding the displayed range until five fresh frames. Settings control greying, the visible slot-save action and the baseline hint remain unvalidated on a device.
The main-screen quick-parameter panel has JVM coverage for mode-dependent field visibility (rows mirror the settings tier map; bins per octave only in Constant-Q), recording and replay blocking (UI-only peak-tracking switches stay usable), retention decisions and settings application (`QuickParamsTest`, 23 tests), and `WaterfallHistoryIntervalTest` (7 tests) covers keeping history rows while rebasing time buckets when the interval changes. `WaterfallJitterFillTest` (6 tests) covers copying the previous row for gaps up to 1.5× the base bucket interval and leaving longer gaps blank. `MainHeaderLayoutTest` (5 tests) covers narrow/wide header selection, the single-line title row fallback and long German labels at 200% font scale. `HeaderActionLayoutTest` (10 tests) covers greedy packing into at most two rows at 411 dp (English and short Chinese stay on one row, long Russian and French wrap Tools onto a second row), extremely narrow windows keeping every action on the last row, an action wider than the row staying alone, extreme font scale overflowing the second row for horizontal scroll, order preservation and the single-row limit fallback. `RecordControlLayoutTest` (5 tests) covers the fixed-width budget using the widest state label regardless of order, short elapsed frames not shrinking the control, the 48 dp minimum fallback, empty labels, and padding/indicator/gap/slack arithmetic. Device TalkBack labels and focus order, 48 dp targets, nested-dialog animation, live capture restart glitches and scrollable action-row behavior remain unvalidated. Peak-label avoidance is covered by JVM tests and was verified on the API 37.2 emulator at 320 dp with 200% font scaling.

The tuner needle gauge and targets have JVM coverage for ±50-cent clamping, the ±5-cent in-tune zone, flat/sharp/neutral directions, low-confidence handling, smoothing, tick marks and value-to-angle/position geometry (`TunerNeedleMathTest`, 10 tests), plus chromatic and guitar/bass/ukulele/violin/viola/cello preset selection, open-string targets (G3 196.00 Hz, D4 293.66 Hz, A4 440.00 Hz, E5 659.26 Hz), automatic nearest-target and manual targets, true cents versus clamped needle deflection, persistence of `tunerPreset`/`tunerTarget` and legacy preference migration (`TunerTargetsTest`, 16 tests). `TunerToneTest` (9 tests) covers phase-continuous PCM16 generation, reference-target resolution and player lifecycle; the opt-in `tunerReadoutConfidence` persists in slots, and `PitchDetector` covers the `ESTIMATE` path when confidence is disabled (`SettingsModeTest` 16 tests, `ConfigSlotTest` 35 tests, core `PitchDetectorTest` +1). On the API 37.2 emulator a 50.6 Hz tone showed G#1 at −43 cents flat with the needle left and low confidence, the 1 kHz test signal showed B5 at +21 cents sharp with 100% clarity and the needle right, violin Auto selected E5 (659.26 Hz), manual G selected G3 (196.00 Hz) and the selections persisted. API 30+ full-screen blackout was also verified on that emulator (hidden system bars, the one-time system confirmation on first entry, and a single waking tap that kept capture running). In-tune needle centering (no 987.77 Hz source), TalkBack needle announcements, API 26–29 legacy immersive paths and non-English tuner strings remain unvalidated. The in-app language selector has JVM coverage for the ten explicit languages and endonyms, code/tag/Locale mapping, underscore/script/region variants, fallback to System default and selection-index round trips (`AppLanguageTest`, 5 tests); `AppLocales` persistence, `LocaleManager` on Android 13+ and locale wrapping across `LocalizedActivity`/`LocalizedComponentActivity` are untested on a device, as are runtime recreation, dialogs/toasts and translated selector strings.

The A3 peak-tracker drift trial has JVM coverage for steady tones at 40/20/10 dB SNR, known 5–200 Hz/s sweeps, fast and slow crossing peaks, short peak-list gaps and digital mutes, sample-time-driven drift and association cost (`PeakDriftTrialTest`, 7 tests); its findings retain the trial only; the core `PeakTracker` can silently follow the opposite branch after a slow crossing, which is why the 1.7.3 app-layer `PeakTracker` adds explicit `HOLDING`/`LOST` states and a bounded search window. All evidence is synthetic JVM testing (no device/ART timings). The app-layer tracker has JVM coverage for manual target selection and the absence of automatic seeding or re-acquisition (a flat or noisy spectrum with visible peaks stays `SEARCHING` until a tap), the ±max(5%·f, 25 Hz) tap snap window with fallback to the nearest bin, the ±max(3.5%·f, 15 Hz) lock window, staying on the same peak when a neighbour is stronger, `HOLDING` for at most 12 frames or 600 ms before `LOST`, losing the lock when zoom/pan moves the peak out of the visible range, Hz/s rate and trail retention/gaps (`PeakTrackerTest`, 20 tests); `PeakTrackTextTest` (6 tests) covers note naming against the A4 reference and Hz/s formatting, and `PeakTrackOverlayTest` (5 tests) covers 2×–5× harmonic orders and overlay geometry.

The offline learning centre has JVM coverage for deterministic heading slugs (CJK, duplicate suffixing, punctuation/symbol removal that preserves `-` and `_`, and `#` lines inside code fences), Markdown block and inline parsing (headings, paragraphs, nested and numbered lists, blockquotes, horizontal rules, fenced code, tables with code-span pipes, line-break and inline-image HTML safety and stripped raw HTML), catalog coverage for both languages, locale selection and English fallback, relative/internal/external/unsafe link resolution, `LICENSE`/`NOTICE` text assets, all real-document headings and links resolving, every settings id mapping to valid English and Chinese anchors, and identical `learning_*` string keys across all ten locale files (`LearningCenterTest`, 23 tests). Device rendering, 320 dp/200% font layouts, light/dark colours, TalkBack focus and inline-link targets, image decoding and alt text, external-browser and API 33+ back behavior, locale recreation and long-document scrolling remain unvalidated.

vNext FFT range and frame-rate work has JVM coverage: `SpectrumRangePolicyTest` covers FFT Nyquist versus band-mode limits, `SpectrumGridCacheTest` covers 48 kHz and 96 kHz tick grids, `SpectrumAnalyzerTest`/`PartialSpectrumTest` cover 96 kHz FFT frames up to 47 kHz and band centres capped at 20 kHz, and `FrameRateGateTest`/`PerformanceActionTest` cover vsync pacing, delivery/draw fps separation and overload reasons. Runtime behaviour above 24 kHz, frame pacing on real displays and the benchmark matrix still need device validation.

The render hot path, peak-label placement and partial-spectrum policy have JVM coverage: `PeakLabelLayoutTest` (15 tests), `PeakLabelFormatTest` (4), `SpectrumGridCacheTest` (9), `SpectrumColumnSamplerTest` (5), `FixedNumberTextTest` (2), `PartialSpectrumTest` (8, core), `LiveSpectrumComputePolicyTest` (11), `AutoDbRangeTest` (40) and `CaptureWaterfallPolicyTest` (10). Retained history stays continuous across pause/resume and same-configuration restarts, covered by `WaterfallResumeContinuityTest` (4 tests). Custom filtering is covered by `SignalFilterTest` (11, core), `CustomFilterConfigTest` (8) and `ConfigSlotTest` (35); replay transport by `ReplayTransportTest` (9), `ReplayCursorTest` (10), `ReplayPacerSpeedTest` (10) and `ReplayPauseSeekTest` (8); HUD and settings additions by `RealtimeAdvancedStatsTest` (8), `MonitorOverlayTest` (24), `TimeSpanControlTest` (5) and `SettingsModeTest` (16); tools by `SignalToneGeneratorTest` (13, core), `TunerTargetCenteringTest` (6), `LoudnessSessionTest` (5), `LoudnessReadoutTest` (6, including offset shifting of dBFS-referenced readouts) and `TunerToneTest` (9); and onboarding/calibration by `AudioSourceAvailabilityTest` (16), `CalibrationGuideTest` (3), `MicCorrectionEditorTest` (25), `OnboardingTest` (25) and `FrequencyResponseWizardTest` (47). 1.7.3 additions are covered by `ThemeModeTest` (7 tests: four-theme resolution against system night mode, `forcedNight`, encode/decode and pure-black colour mapping), `LoudnessSplOffsetTest` (5 tests: disabled/clamped/non-finite offsets and shifting), `DialogButtonRulesTest` (3 tests: positive/negative/neutral role mapping), `WaterfallJitterFillTest` (6), `PeakTrackerTest` (18), `PeakTrackTextTest` (6) and `PeakTrackOverlayTest` (5); the updated `PeakTrackerTest` for the core trial remains at 15 tests. Signal-generator panel sizing, view/max-hold retention, system Back ordering and harmonic selection rules have JVM coverage in `SignalWindowSizingTest`, `SpectrumHoldPolicyTest`, `BackNavigationTest` and `HarmonicSelectionRulesTest`; the SAF-return handoff and wall-clock `# frame_time:` export metadata are covered by `SpectrumHoldPolicyTest` and `CurveExportTest`.

Background recording work has JVM coverage: `SegmentCsvAsyncTest` (7 tests) covers `SegmentWriter.afterHop` keeping the capture thread free while the CSV writer is stalled, queued rows keeping format order and capture timestamps, a full 64-row queue dropping new rows instead of blocking capture, `close()` waiting for in-flight and queued rows before flushing, worker write and close failures not reaching the capture thread, and `close()` releasing the CSV handle and ending the `segment-csv-writer` thread; `NumericInputRulesTest` (2 tests) covers decimal-comma normalization shared by the numeric fields. Real device storage stalls and capture-loop timing remain unvalidated.

Core acoustic analyzers have JVM coverage: `Rt60AnalyzerTest` (13 tests) covers octave-band filtering, the Schroeder decay integral, tail noise compensation, automatic decay-start detection, EDT/T20/T30 least-squares fits with R², SNR/threshold and slope rejection and the 10-second analysis cap; `RoomModesTest` (13 tests) covers Welch averaging at 16384-point von Hann with 50 % overlap, bin width and segment counting, the 10th-percentile noise floor, prominence and level filtering, parabolic frequency interpolation, −3 dB bandwidth/Q and the resolution-limited flag, ordering and the 20-mode cap; `ThdAnalyzerTest` (15 tests) covers least-squares fundamental fitting, flat-top H2–H10 amplitudes at exact harmonic frequencies, THD and THD+N as percentages and dB, the 8-cycle floor, unmeasurable fallbacks, DC offset and sweep-table ordering; `OrderAnalysisTest` (12 tests) covers order/frequency and RPM conversion, RPM estimation from the strongest peak, frame gating on uniform FFT/full spectrum/bin count, PEAK, PEAK_INTERPOLATED and BAND_POWER levels, the 30–60000 RPM range, accumulator ordering/reset and CSV output. Device microphone capture, real rooms and physical machines remain unvalidated.

App acoustic tools and 1.7.4 observation fixes have JVM coverage: `AcousticCsvTest` (5 tests) covers the metadata, headers and numeric formats of all four exports; `AcousticInputTest` (8 tests) covers fundamental/RPM/engine-order parsing, decimal commas and range checks; `AcousticReadoutTest` (5 tests) covers placeholder and precision formatting; `AutoRangeRestartPolicyTest` (4 tests) covers the KEEP/HOLD_RANGE_RESET_STATS/RESET decisions across recording start/stop, pause/resume, permission grant, activity recreation and grid changes; `WaterfallHistoryCacheTest` (7 tests) covers parking, replacement, oldest-eviction and clearing with a two-entry cap; `SpectrumHoldPolicyTest` (16 tests) covers the analysis-mode/frequency-grid hold key and snapshot ownership; `PeakLabelLayoutTest` (15 tests) covers the 110 dp label budget, the two-label minimum and leader-line decisions/clamping; `MonitorOverlayTest` (24 tests) covers narrow-host row padding, the 90 % narrow-host scroll fraction, the 160 dp/host−16 dp width clamps and the remembered dragged width; `LoudnessReadoutTest` (6 tests) covers the shared dBFS/dB SPL unit of L10/L50/L90; `Rt60ReadoutTest` (6 tests) covers the R² display threshold (missing, non-finite, boundary and below-threshold fits), the low-confidence band list and unchanged raw values. Room excitation is covered by `RoomExcitationTest` (7 tests: deterministic band-limited pink noise, the continuous ping-pong logarithmic sweep, the 30-second default duration, the 48 kHz/16-bit mono WAV writer and the timestamped file name) and `RoomExcitationHintTest` (4 tests: the weak low-band hint thresholds, non-finite bins and empty measurements); the 1.7.5 app-layer `PeakTrackerTest` grew to 20 tests for manual target selection; `AcousticStringsTest` (3 tests) guards the plain acoustic descriptions in all ten locales (LF-only XML, no unescaped literal `%`, zero-argument formatting equal to the plain text), the formatted R² placeholder and the escaped THD percent, and `AcousticMeasurementActivity.descriptionView` now reads a parameterless string with `getString(resId).replace("%%", "%")` and only formats when arguments are supplied. The four acoustic activities and their live microphone/SAF flows remain unvalidated.

The debug APK has been validated on an emulator (microphone permission and automatic monitoring, test-signal capture, record control, separate SPLG and CSV outputs, replay, WAV and compressed-audio import, loudness, true-peak readout, spectrum averaging, display smoothing, record-only mode, the black-screen overlay, the oscilloscope, the first-launch gesture guide, LeakCanary and per-app language switching). Features added after that validation pass (adaptive range, baseline, weighting, SPL offset, mic correction, triggered/segmented recording and archive exports, the live display check, the shared performance action, session status/output reporting, waterfall frequency-axis history invalidation, active-file protection for open outputs, initialized audio-source identity/fallback, recording storage estimation, recoverable file imports/exports, baseline provenance compatibility, paired live trials, capture analysis metadata and read-only comparison, on-demand integrity checks, saving recovered copies, keyboard/TalkBack accessibility alternatives, asynchronous file-list loading and recycled rows, record-only analysis optimization, waterfall palette buffer reuse, EGL context recreation and the raw-level waterfall palette, copy-reading chooser/clipboard, file-analysis replay pause/resume, monitor HUD/record control/pause monitoring, compact header actions/floating stats window/icon pause control, confirmed band power, configuration slots, calibration wizards, guided frequency-response calibration, input route/channel selection, generic tuner presets/reference-tone playback/readout-confidence option, display-frame coalescing, main-screen quick parameters and view retention, the combined first-run onboarding tour, the relocated quick-parameter action-row button, adaptive header layout and peak-label avoidance, the four-theme selector with pure black, the shared UI style/component kit and dialog button roles, peak tracking with harmonics and waterfall trail, damped auto dB range with its adjusting hint, the default-collapsed remembered stats window, waterfall jitter fill, the loudness SPL offset scope, CQT frequency sub-labels, mode-dependent quick parameters and the frequency-response wizard numeric keyboard, the 1.7.4 acoustic analysis tools, per-grid waterfall history parking, max-hold grid ownership, auto-range retention across record controls, the narrow-host stats window and the peak-label leaders) have not been manually validated on a device. An API 37.2 emulator pass subsequently validated tuner mode, trigger threshold preview, hardware capability check (emulator-only classification), SAF document-picker import/export flows, the contextual secondary monitor controls (long-press copy reading, selection-only band power, trigger-gated preview overlay, Settings entries for live display and baseline) and compact Files actions; the stale calibration switch after CSV/wizard apply, narrow Files action row and overlapping toasts found in that pass were fixed. A further API 37.2 emulator pass validated the tuner needle gauge (flat G#1 and sharp B5 readings with clarity), violin targets (Auto E5 and manual G3) with persisted selection, and API 30+ full-screen blackout (hidden system bars, one-time system confirmation on first entry, a single tap waking and continuing capture); the tuner remains unvalidated for in-tune needle centering (no 987.77 Hz source), API 26–29 legacy immersive paths, TalkBack needle announcements and non-English tuner strings. The in-app language selector and the Simple/Professional settings layout have not been device-validated, and waterfall flanking-line rendering remains unvalidated. The signed release APKs were independently verified locally (v2/v3 signatures for earlier releases; v2, v3, v3.1 and v3.2 for v1.3.0, v1.4.0, v1.4.1 and v1.4.4, with signing-key certificate SHA-256 `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0` for K0); the v1.1.0 x86_64 split was installed on an Android 15 / API 37 emulator, where launch and live monitoring worked. The v1.2.1, v1.3.0, v1.4.0, v1.4.1, v1.4.3 and v1.4.4 universal release APKs were verified locally and installed on an API 37 emulator for UI and performance checks; live microphone input and `armeabi-v7a` runtime behavior remain unverified. The v3.1/v3.2 hybrid development APK (K0 baseline updated in place to the hybrid APK) was installed and launched on the API 37 emulator, and registers the 256 MiB foreground memory budget. `:app` has 973 JVM unit tests; `:core` has 328 tests, all passing. `:app:lintDebug` passes with 0 errors, and `:core:test`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease` and `:app:signReleaseV31V32` pass locally. CI runs `:core:test`, `:app:testDebugUnitTest` and `:app:lintDebug` for push/PR/manual and publishes no debug APK. A short API 37 emulator UX pass covered light/dark main and settings, the 320 dp/200% font title row, recording, pause monitoring, tuner presets/reference tone, the learning centre, first-run tour replay, English/Chinese language switching and file replay; the onboarding calibration link, Chinese Simple-mode hint and adaptive title row were verified after `767cdc2`. TalkBack traversal, all ten locales, real-device input/channel and acoustic-calibration paths remain unvalidated.

## 8. Architecture overview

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
- `:core` components: 9 FFT window functions (`WindowFunction`), `FftEngine` / `JTransformsFft`, `SpectrumAnalyzer` (FFT, 1/3-octave and Constant-Q analysis modes), `SpectrumAverager`, `TruePeakDetector`, `ScopeMath`, `DisplayMap`, `PeakDetector`, `SpectralNoiseFloor`, `BandPowerIntegrator`, `RobustNoiseFloor`, `PitchDetector`, `LevelStats`, `LoudnessMeter`, `SignalFilter` / `FilterPreset`, `TestSignalGenerator`, `SplgFormat` / `SplgWriter` (periodic `fsync` on a dedicated daemon thread) / `SplgReader` / `SplgMetadata`, `SplgAnalysisComparison`, `WavCodec`, `StatsCsvWriter`, `FrameProvenance`, `BaselineCompatibility`, and the `core.acoustics` analyzers (`Rt60Analyzer`, `RoomModes` / `RoomModeAccumulator`, `ThdAnalyzer` / `ThdSweepResult`, `OrderAnalysis` / `OrderSpectrumAccumulator` / `OrderAnalyzer`).
- `:app` components: `AnalysisSession` (monitor/record and replay worker, `onFrame` / `onWaveform` / `onLoudness` / `onStatus`, 8192-sample scope waveform ring, record-only branch), `PcmHopReader` (full-hop PCM accumulation), `SegmentWriter` (segment lifecycle, level snapshots and background CSV row jobs), `RecordOnlyAnalysis` (record-only filter/ring/FFT path and SPLG-only no-op behavior), `ActiveFilePolicy` (file identity and active-output action checks), `FileFailures` / `ImportNames` / `AtomicFiles` / `SplgFiles` / `FileTaskRunner` (file failure classification, naming, atomic publication, complete-SPLG checks and background tasks), `Exports` (staged imports/exports and cleanup), `AudioSourceIdentity` / `AudioSourceResolver` (requested/initialized audio-source identity and fallback resolution), `StorageEstimate` / `StorageEstimateUi` (recording storage reference, free-space snapshot and settings cache), `ReplayPacer` (absolute sample-clock replay pacing and jitter/pacing metrics), `ReplayPauseControl` / `ReplayPauseOwner` (hop-boundary pause gate, lock/condition waiting and replay ownership), `MainViewModel` (session `StateFlow`, single source of truth for the main screen's session UI state), `SessionUiStateStore` (Android-free state derivation/storage used by `MainViewModel`), `Benchmark`, `LiveDisplayCheck` (live display check state machine), `PairedTrialTracker` (paired live-trial comparison and restore), `CaptureMetadata` (recorded analysis metadata and read-only comparison), `ReadingCopy` / `ReadingSnapshot` / `ReadingCopyFormat` (single-frame reading snapshot, copy eligibility and formatting), `AccessibilitySteps` / `AccessibilityUi` (gesture alternatives, state labels and announcements), `IntegrityCheck` (on-demand SPLG integrity reports and result lines), `RecoveryPlan` / `RecoveredCopies` (recovered-copy eligibility, explanation, validation and publication), `PerformanceAction` (shared performance-action decision, warning hysteresis and draw-window tracking), `SessionReporting` (session phase, notification, output-plan and permission derivations), `SessionStatusUi` (resource-backed session/notification/output labels), `CaptureService`, `SpectraLogApplication`, `MemoryBudgetCompat`, `MainActivity`, `SettingsActivity`, `FilesActivity`, `FileListScanner` / `FileListRequestGate` / `FileListEntry` / `FileRowPolicy` (background list scanning, request tokens, row metadata and action policy), `SpectrumView`, `ScopeFormat`, `ScopeView`, `Waterfall` (`WaterfallGlView` / `WaterfallCanvasView`, bounded 12-level × 512-row × 512-column time pyramid, adjustable 5 s–1 h span, raw-level rendering only), `WaterfallGlPaletteState` (reusable GL palette state, direct palette buffer and dirty tracking), `WaterfallOverlay`, `PreviewViews`, `AudioDecode`, `ReplayCache`, `Playback`, `AppPrefs`, `ColormapData`, `Palettes`, `Ui`, `UiLabels`, `fft/NativeFft`, `fft/PffftNative`, `AnalysisContext` (session provenance and effective hop), `BaselineSnapshot` (in-memory baseline frame, identity and grid), `BandPowerQuery` / `BandPowerPlan` / `BandPowerResult` / `BandPowerFormat` (selected-band validation, confirmation plan, integration result and formatting), `ConfigSlot` / `ConfigSlotLibrary` / `ConfigSlotCodec` / `ConfigSlotStore` / `SlotSwitchPolicy` (named local configuration slots, versioned coding/storage, switch policy and dirty state), `CalibrationWizard` / `MicCorrectionCsvValidator` / `MicCorrectionWizardState` / `ReferenceLevelRecorder` / `SplOffsetWizardState` (calibration CSV validation and preview, SPL reference measurement gating, offset math and wizard state flow), `DisplayFrameCoalescer` (latest-value single-flight scheduling, pending-value query and clear for display-only frame work), `TunerNeedleMath` / `TunerTargets` / `TunerToneGenerator` / `TunerTonePlayer` / `TunerNeedleView` (needle gauge geometry and smoothing, chromatic and instrument presets, reference-tone synthesis and playback, and the custom gauge view), `AppLanguage` / `AppLanguages` / `AppLocales` / `LocalizedActivity` / `LocalizedComponentActivity` (display-language catalog, persistence, locale binding and locale-aware activity base classes).
- 1.7.3 components: `ThemeMode.kt` (`AppTheme`, `ResolvedTheme`, `ThemeResolution`, `BlackThemeColors`), `UiTheme` (resolved theme, `color`, `wrap`, `applyActivityTheme`), `AppearanceBinding`/`ThemeBinding` in `LocalizedActivity`, `UiStyle` (design tokens and helpers), `UiComponents` (`numericField`/`textField`/`makeImeFriendly`, styled buttons and dialogs), `DialogButtonRules` (button slot → role), `AutoRangeHint`, `LoudnessSplOffset`, `WaterfallHistory` jitter fill, and the app-layer `PeakTracker` / `PeakTrackText` / `PeakTrackHarmonics` / `TrackOverlayGeometry`.
- 1.7.4 components: core `dev.spectralog.core.acoustics` (`Rt60Analyzer` / `Rt60Options` / `Rt60Result`, `RoomModes` / `RoomModeAccumulator` / `RoomModeResult`, `ThdAnalyzer` / `ThdOptions` / `ThdResult` / `ThdSweepResult`, `OrderAnalysisConfig` / `OrderSpectrumAccumulator` / `OrderAnalyzer`); app `AcousticMeasurementActivity`, `AcousticInput`, `AcousticCsv`, `AcousticReadout`, `Rt60Readout` (`MIN_R_SQUARED = 0.5`), `Rt60Activity`, `RoomModesActivity`, `ThdActivity`, `OrderActivity`, `OrderSpectrumChart`, `AutoRangeRestartPolicy` (`KEEP` / `HOLD_RANGE_RESET_STATS` / `RESET`), `SpectrumHoldKey` / `FrequencyGrid` ownership in `SpectrumHoldPolicy`, `WaterfallHistoryCache` (`DEFAULT_MAX_ENTRIES = 2`), `PeakLabelLayout.labelLimit` / `needsLeader`, the `MonitorOverlay` narrow-host helpers and `statsWindowWidthPx`, and the shared `LoudnessReadout.weightedPercentiles` unit.
- 1.7.5 components: `RoomExcitation` (`RoomExcitationSignal`, `PinkNoiseRenderer`, `LogSweepRenderer`, `writeWav`, `wavFileName`), `RoomExcitationHint` (`shouldHint`), the room-modes excitation controls in `RoomModesActivity` (play/stop, signal toggle, export, guide panel), and `WavCodec.writePcm16Mono`; the app-layer `PeakTracker` now accepts a target only from `selectFrequency` (a spectrum tap) instead of automatic seeding. The shared `AcousticMeasurementActivity.descriptionView` resolves a parameterless description string with `getString` and `%%`→`%` restoration instead of `String.format` (the 1.7.5 THD crash fix), and the `MainActivity` peak-tracking readout wraps long waiting/lost prompts (two lines reserved while visible, up to three shown). `HeaderActionLayout.rows` (`MAX_ROWS = 2`) packs the visible main-screen actions greedily into at most two rows while preserving the record, quick parameters, settings, files and tools order, and `MainActivity.updateActionRows` moves views between the primary and secondary rows on width changes and after `applyConfig` visibility changes (wide screens keep a single right-aligned row; the enclosing horizontal scroll still reveals extreme overflow). `RecordControlLayout.requiredWidthPx` computes the header recording control's width from the widest state label (idle, replay and `00:00:00` plus padding/indicator/slack, 48 dp minimum), and `MainActivity` pins both the control and its touch-target wrapper to that width so state changes never shift the other right-aligned actions.
- Learning centre (offline docs): `LearningCenterActivity` (platform Views, `LocalizedActivity`) lists the five bundled documents (README, USAGE, ALGORITHMS, ARCHITECTURE, FORMAT) plus an **Online repository** card for the repository-only VALIDATION, DEVELOPMENT and TODO documents, and renders them through `MarkdownParser`/`MarkdownInline` and `LearningDocs`; `SettingsHelpLinks` maps settings ids to document anchors for the **Learn more** action. `SyncLearningDocsTask` (`syncLearningDocs` in `app/build.gradle.kts`) copies `README.md`, `README.zh-CN.md`, `LICENSE`, `NOTICE`, `docs/**/*.md` (excluding the English and Chinese VALIDATION, DEVELOPMENT and TODO files) and `docs/images/**` from the repository into generated assets under `learning/` on every build, registered through `androidComponents.onVariants`; generated copies stay in the build directory.
- See [ARCHITECTURE.md](ARCHITECTURE.md) for capture, service lifecycle, threading and rendering pipeline details; see [ALGORITHMS.md](ALGORITHMS.md) for algorithm details.

## 9. File formats and data

- **SPLG v1**: little-endian append-only capture container. 32-byte file header (`"SPLG"`, version, codec, sample rate, channels, bits per sample, block frames, start time, CRC32) + data blocks (`"BLK1"`, payload length, frames, flags, block timestamp, payload CRC32) + a 12-byte end marker (`"END1"` + total frames) written on normal close. Payload is raw PCM16 bytes; in `PCM16_DEFLATE` mode, if zlib (RFC 1950) compression strictly reduces the size, the block uses a compressed payload (otherwise raw payload is still written). See [FORMAT.md](FORMAT.md) for full field offsets and recovery rules.
- **WAV / RF64**: export as PCM16 mono WAV; write RF64 (with a `ds64` chunk) when the data or RIFF size exceeds `0xffffffff`. Import supports PCM 8/16/24/32-bit and 32-bit float, 1–8 channels, with multi-channel downmixed by averaging to mono PCM16.
- **Statistics CSV**: UTF-8, header `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`, values formatted with `Locale.US`, flushed per line.
- Detailed field-level format, CRC32, codecs and crash recovery are documented in [FORMAT.md](FORMAT.md).

## 10. Documentation and license conventions

- Documentation: `README.md` (English default; Chinese version `README.zh-CN.md`), `docs/USAGE.md`, `docs/VALIDATION.md`, `docs/ARCHITECTURE.md`, `docs/ALGORITHMS.md`, `docs/FORMAT.md`, `docs/DEVELOPMENT.md` (this document), `docs/TODO.md`; Chinese versions live under `docs/zh-CN/`.
- Architecture and module overview: see section 8 and [ARCHITECTURE.md](ARCHITECTURE.md).
- License: original project code uses the MIT + NO CLAUDE License (MITNC-1.0, `LICENSE`, copyright "nkh0472", 2026; SPDX custom identifier `LicenseRef-MITNC-1.0`); third-party components keep their own licenses and are listed in `NOTICE`. When adding third-party code or dependencies, update `NOTICE` and place the license text in the corresponding directory (e.g. `vendor/pffft/LICENSE.txt`).
- Colormaps: available palettes are Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale; the dark theme (including the pure-black theme) defaults to Roseus and the light theme to Roseus (reversed). Colormap tables live in `app/src/main/kotlin/dev/spectralog/app/ColormapData.kt`, and the palette entry point is `Palettes`; third-party colormap licenses (mpl-colormaps is CC0; Roseus is MIT, Copyright (c) 2021 Myungchul Keum) are recorded in `NOTICE` — keep them in sync when adding or replacing colormap data.
- When describing features, distinguish implemented features from items listed in [TODO.md](TODO.md); do not present TODO items as existing capabilities.

## 11. FAQ

| Symptom | Things to check |
| --- | --- |
| Gradle Wrapper download slow or times out | Check whether `gradle/wrapper/gradle-wrapper.properties` has been changed; confirm the Tencent mirror is reachable. In CI, use `grep '^distributionUrl='` to confirm it switched to the official source |
| Dependency resolution fails (domestic network) | Add `-PuseChinaMirrors=true`; dependencies need to be resolved again after first enabling |
| `SDK location not found` | Set `ANDROID_HOME` or create `local.properties` |
| Platform 37.2 / Build-Tools 37.0.0 / NDK / CMake not found | Install with `sdkmanager --install "platforms/android-37.2" "build-tools/37.0.0" "ndk/30.0.16248370" "cmake/4.4.5"` (older tools: use semicolons) and confirm `ANDROID_HOME` points to the same SDK |
| Tag build fails at the "Validate release signing secrets" step | Configure all 5 secrets as described in section 5.2; Base64 must be single-line. The hybrid bundle must be a zip with `hybrid-signing.properties` at its root |
| `:app:signReleaseV31V32` says the hybrid bundle directory does not exist | Set `SPECTRALOG_HYBRID_BUNDLE_DIR` or add `hybridBundleDir=...` to the ignored root `keystore.properties` (section 5.1.1) |
| `:app:signReleaseV31V32` says apksigner was not found | Install Android SDK Build-Tools 37.0.0 and set `ANDROID_HOME`, `ANDROID_SDK_ROOT` or `local.properties` `sdk.dir` |
| `Incomplete release signing configuration` when running `:app:assembleRelease` | All four signing values must be present and the keystore file must exist; provide the four `SPECTRALOG_*` environment variables or a complete `keystore.properties` |
| Release APK is unsigned | This is expected when no signing configuration is present at all; the release build has no debug-key fallback. Provide all four signing values (or `keystore.properties`) to sign it |
| Old debug-signed APK cannot install over the release APK | The signatures differ; uninstall the debug build first (export captures first if needed) and install the release APK |
| Abnormal behavior related to configuration cache | Temporarily add `--no-configuration-cache` to see if it is related; once fixed, run again without the flag |
