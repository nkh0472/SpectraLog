# SpectraLog Architecture

English | [简体中文](zh-CN/ARCHITECTURE.md)

[Data flow](#runtime-boundaries) · [Modules](#1-modules) · [Verification](#5-testing-and-validation-strategy) · [Limitations](#6-known-limitations-and-open-items)

> This document describes SpectraLog's module breakdown, core DSP pipeline and app-layer structure.  
> **Status:** `:core` is implemented and its 285 JUnit 4 unit tests (`:core:test`) pass; `:app:testDebugUnitTest` (201 app tests), `:app:assembleDebug`, `:app:lintDebug` (0 errors), `:app:assembleRelease` and `:app:signReleaseV31V32` pass locally. The debug APK has been validated on an emulator for capture, playback, import, loudness/true peak, spectrum averaging, the oscilloscope, the first-launch gesture guide, LeakCanary and Android 13+ per-app language selection; the API 37.2 release build registers its foreground memory budget. The signed v1.4.4 release APK was verified locally and on GitHub (package `dev.spectralog`, version 1.4.4, versionCode 104040, APK Signature Scheme v2, v3, v3.1 and v3.2; SHA-256 `FC382C0AD303478389FECB8EAB4522EAC0FBFE967282DABADAF9924C6C1E4002`). v1.4.4 is published (2026-12-25) as a signed universal APK (963,440 bytes); `LICENSE` and `NOTICE` are bundled in the app. The GitHub Actions "Test core" job (run 51777340321) and the release job on tag `v1.4.4` (run 51777367603) succeeded; CI publishes no debug APK. Features added after the last emulator validation pass have not been manually validated on a device. Remaining unimplemented and unverified work is tracked in [TODO.md](TODO.md).

## Runtime boundaries

Follow [AnalysisSession](../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt) from `runCapture` or `runReplay`. The branches below specify data dependencies. Actual calls on a worker execute sequentially.

| Boundary | Input → consumer | Constraint when modifying |
| --- | --- | --- |
| Capture | Mono PCM16 → trigger gate and SPLG writer | Keep raw samples independent of the mutable analysis buffer. Segment ownership follows the writer receiving the hop. |
| Metering | Unfiltered floats → loudness, true peak, optional weighting and current pitch feed | Consume before in-place filtering. |
| Analysis | Filtered floats → scope, level accumulators and FFT ring or band bank | Window and DC removal belong to FFT only. Apply power averaging before frequency correction. Separate accumulated level fields from frame-derived CSV fields. |
| Presentation | Latest pending frame → main thread → spectrum and waterfall history → Canvas or GL | Publication may replace an undelivered frame. Do not reuse published arrays while observers may read them. A missed redraw alone cannot diagnose lost PCM. |
| Offline | Stored PCM → replay with current settings or independent extended export | The header records context. Replaying under new settings can change estimates. See [format contract](FORMAT.md). |

### Time, memory and lifecycle

- At 48 kHz, 4096 samples and a requested 100 ms interval, the hop is capped at 4096 samples (85.33 ms). Budget worker time against the **effective** hop. Track the UI deadline separately. Replay pace, CSV wall time and PCM duration are distinct clocks.
- [Waterfall](../app/src/main/kotlin/dev/spectralog/app/Waterfall.kt) stores `12 × 512 × 512` bytes (3 MiB) of row payload before object overhead, staging and textures. With scope enabled, copying 8192 floats at 40 publications/s accounts for 1.25 MiB/s of array payload alone. This is an allocation estimate, not retained memory.
- During stop, restart or source change, check cancellation and worker retirement, then check listener attachment and pending deliveries. The pitch callback checks generation. Audit frame and status paths independently. Keep storage operations outside rendering callbacks and preserve capture if the UI detaches.
- Android imposes [microphone foreground service restrictions](https://developer.android.com/develop/background-work/services/fgs/service-types). Check permission and visible start conditions separately from the ability to continue an already established capture with the screen off.

## 1. Modules

The repository is a Gradle multi-module project (`include(":app", ":core")` in `settings.gradle.kts`) with only two modules:

| Module | Type | Responsibility |
| --- | --- | --- |
| `:core` | Pure JVM Kotlin library (`kotlin.jvm` plugin) | DSP (window functions, FFT engine abstraction, spectrum analysis, display mapping, peaks/noise floor, level statistics, loudness metering, analysis filters, test signal) and file formats (SPLG, WAV/RF64, statistics CSV). No Android API dependency; JVM target 17. |
| `:app` | Android application (`com.android.application`, AGP 9.5.3 built-in Kotlin) | Native platform View UI, `AudioRecord` microphone capture, screen-off capture foreground service, spectrum/waterfall/scope rendering (OpenGL ES 2.0 + Canvas fallback), SAF import/export, WAV/SPLG replay and MP3/M4A/AAC/FLAC decoding with a decode cache, loudness display, record-only mode, black-screen overlay, PFFFT JNI bridge. Package / applicationId `dev.spectralog`. |

`:app` depends one-way on `:core`; `:core` provides identical behavior on both platforms (JVM tests and Android runtime) through the `FftEngine` interface and pure functions such as `DisplayMap`.

### 1.1 `:core` source layout

```
core/src/main/kotlin/dev/spectralog/core/
├── dsp/
│   ├── WindowFunction.kt      # 9 window functions + coherent gain
│   ├── FftEngine.kt           # FftEngine interface + JTransformsFft
│   ├── SpectrumAnalyzer.kt    # SpectrumFrame + SpectrumAnalyzer
│   ├── SpectrumAverager.kt    # sliding power / exponential spectrum averaging
│   ├── BandSpectrumAnalyzer.kt# 1/3-octave + Constant-Q band analysers, band centres
│   ├── DisplayMap.kt          # frequency/dB ↔ screen coordinates, column decimation
│   ├── PeakDetector.kt        # PeakDetector + SpectrumStatistics
│   ├── SpectralNoiseFloor.kt  # PSD noise floor normalized by ENBW
│   ├── BandPowerIntegrator.kt # ENBW-normalized band-integrated levels
│   ├── RobustNoiseFloor.kt    # robust noise-floor percentiles and MAD
│   ├── SpectralBackground.kt  # bounded per-column median background for the waterfall
│   ├── PitchDetector.kt       # YIN monophonic pitch, note and cents
│   ├── AcousticWeighting.kt   # A/C/Z weighting, Leq and percentile statistics
│   ├── EnvelopeSpectrum.kt    # baseband modulation spectrum, peaks and sidebands
│   ├── HarmonicFamilyDetector.kt # f0 candidates and harmonic-family matching
│   ├── PeakTracker.kt         # temporal peak association, drift, width/Q
│   ├── EventDetector.kt       # threshold/flux/crest/band-energy event detection
│   ├── MicCorrection.kt       # CSV microphone correction curves, interpolation and SHA-256
│   ├── LevelStats.kt          # LevelSnapshot + LevelStats
│   ├── LoudnessMeter.kt       # LoudnessSnapshot + LoudnessMeter (BS.1770-4 + true peak)
│   ├── TruePeakDetector.kt    # 4x oversampled true-peak detector
│   ├── ScopeMath.kt           # trigger selection, waveform measurements, timebase
│   └── SignalFilter.kt        # SignalFilter, BiquadFilter, FilterChain, FilterPreset
├── signal/
│   └── TestSignal.kt          # TestSignalGenerator
└── format/
    ├── SplgFormat.kt          # SplgFormat + SplgWriter + SplgReader
    ├── SplgMetadata.kt        # optional versioned header metadata + bookmarks
    ├── SessionArchive.kt      # deterministic local session ZIP + Markdown report
    ├── WavCodec.kt            # WAV/RF64 parse, import, export
    ├── StatsCsvWriter.kt      # per-second statistics CSV
    └── ExtendedStatsCsv.kt    # versioned single-row extended statistics CSV
```

Tests live in `core/src/test/kotlin/dev/spectralog/core/` (`dsp/SpectrumAnalyzerTest.kt`, `dsp/SpectrumAveragerTest.kt`, `dsp/BandSpectrumAnalyzerTest.kt`, `dsp/PeakConfidenceTest.kt`, `dsp/SpectralNoiseFloorTest.kt`, `dsp/BandPowerIntegratorTest.kt`, `dsp/RobustNoiseFloorTest.kt`, `dsp/SpectralBackgroundTest.kt`, `dsp/PitchDetectorTest.kt`, `dsp/TunerPitchAnalyzerTest.kt`, `dsp/AcousticWeightingTest.kt`, `dsp/EnvelopeSpectrumTest.kt`, `dsp/HarmonicFamilyDetectorTest.kt`, `dsp/PeakTrackerTest.kt`, `dsp/EventDetectorTest.kt`, `dsp/MicCorrectionTest.kt`, `dsp/LoudnessMeterTest.kt`, `dsp/TruePeakTest.kt`, `dsp/ScopeMathTest.kt`, `dsp/SignalFilterTest.kt`, `signal/TestSignalSpectrumTest.kt`, `format/ContainerTest.kt`, `format/SplgStrictTest.kt`, `format/WavRobustTest.kt`, `format/SplgMetadataTest.kt`, `format/SessionArchiveTest.kt`, `format/ExtendedStatsCsvTest.kt`) and use JUnit 4. App JVM tests live in `app/src/test/kotlin/dev/spectralog/app/` (`ScopeFormatTest.kt`, `SpectrumViewTransformTest.kt`, `SessionUiStateStoreTest.kt`, `WorkerStopWaiterTest.kt`, `AutoDbRangeTest.kt`, `GestureAxisLockTest.kt`, `TunerReadoutFormatterTest.kt`, `ArchiveScreenshotNamesTest.kt`, `TriggeredCaptureGateTest.kt`, `SegmentRotationTest.kt`, `WaterfallDifferenceTest.kt`, `TunerModeStateTest.kt`, `PcmHopReaderTest.kt`, `BenchmarkTest.kt`, `ReplayPacingTest.kt`, `LiveDisplayCheckTest.kt`, `SessionReportingTest.kt`, `WaterfallAlignmentTest.kt`, `PerformanceActionTest.kt`, `ActiveFilePolicyTest.kt`).

## 2. DSP pipeline (`:core`, implemented)

Algorithm details are documented in [ALGORITHMS.md](ALGORITHMS.md).

### 2.1 Analysis flow

```
Normalized PCM (FloatArray, [-1, 1])
        │
        ├─ FFT mode: frame of fftSize samples ─► SpectrumAnalyzer.analyze(input, timestampMs)
        │     1. multiply point-wise by the window function
        │     2. subtract the windowed frame mean when subtractDc = true
        │     3. FftEngine.forwardInto(work, packed) → packed real FFT output
        │     4. magnitude → dBFS (noise floor floorDb = -140 dB)
        │
        └─ 1/3-octave / Constant-Q: one analysis hop ─► BandSpectrumAnalyzer.analyze(hop)
              RBJ band-pass bank → mean-square per band → per-band level in dBFS
        │
        ▼
SpectrumFrame(sampleRate, fftSize, binsDb, timestampMs, binFrequenciesHz, analysisMode)
        │
        ├──► DisplayMap.dbForColumn / normalizedLevel → spectrum column, waterfall column
        ├──► PeakDetector.findPeaks / refineFrequency / harmonicFrequencies
        └──► SpectrumStatistics.noiseFloorDb
```

### 2.2 `WindowFunction`

The enum in `core/src/main/kotlin/dev/spectralog/core/dsp/WindowFunction.kt` contains 9 windows with symmetric coefficients using `N-1` as the denominator (`x = 2π·index/(N-1)`):

`VON_HANN`, `HAMMING`, `BLACKMAN`, `BLACKMAN_HARRIS` (4-term coefficients), `FLAT_TOP` (5-term coefficients), `RECTANGULAR`, `TRIANGULAR`, `WELCH`, `COSINE`.

- `create(size)`: generates the window coefficient array.
- `coherentSum(size)`: sum of window coefficients, used for coherent gain compensation in amplitude calibration.
- Returns 1 when `size <= 1`; out-of-range indices return 0.

### 2.3 `FftEngine` and packed output

`FftEngine` defines `val size: Int` and `fun forward(windowed: FloatArray): FloatArray`.

The output layout matches JTransforms `realForward` / PFFFT ordered real forward:

| Array position | Meaning |
| --- | --- |
| `out[0]` | DC (real) |
| `out[1]` | Nyquist (real) |
| `out[2k]`, `out[2k+1]` | real / imaginary part of bin `k`, `1 <= k < size/2` |

This lets the JVM engine (`JTransformsFft`) and the native engine (PFFFT; the native bridge is implemented in `:app`) be swapped without extra reordering. `JTransformsFft` requires `size` to be a power of two not less than 8, uses `org.jtransforms.fft.FloatFFT_1D` internally, and applies `realForward` to a copy of the input.

### 2.4 `SpectrumAnalyzer` and `SpectrumFrame`

- Constructor parameters: `sampleRate`, `fftSize`, `window = VON_HANN`, `subtractDc = true`, `floorDb = -140f`, optional `fftEngine` (uses `JTransformsFft(fftSize)` when null).
- Input must be normalized samples (`[-1, 1]`) whose length equals `fftSize`.
- Amplitude calibration: each bin's amplitude is `|X[k]| / Σw[n]`, interior bins multiplied by 2; DC and Nyquist are not multiplied by 2. **An isolated bin-centred full-scale sine away from DC and Nyquist reads approximately 0 dBFS**.
- The output `SpectrumFrame.binsDb` has length `fftSize/2 + 1`, indexed by bin; `binWidthHz = sampleRate / fftSize`; `binForFrequency` / `dbAtFrequency` provide frequency lookups.
- **Non-uniform band frames** (`analysisMode = THIRD_OCTAVE` or `CQT`) set `fftSize = 0` and carry an ascending `binFrequenciesHz` array of the same length as `binsDb`; `binWidthHz` returns 0, `binForFrequency` finds the nearest band centre, `frequencyOfBin` returns the centre, and `binsForRange` selects centres inside the requested range. Uniform FFT frames keep the previous bin mapping. `DisplayMap.dbForColumn`, `PeakDetector` and `SpectrumStatistics` use these helpers, so one rendering/peak path works for both frame kinds; parabolic peak refinement is skipped for band frames and the band centre is returned.
- Because amplitudes below the floor are clamped, values in `binsDb` never fall below `floorDb`.

### 2.5 `DisplayMap`

Screen coordinate convention: `x` from 0 (left) to 1 (right), `y` from 0 (top) to 1 (bottom).

- Defaults: `logScale = true`, `minHz = 20`, `maxHz = 24000`, `topDb = 0`, `bottomDb = -120`.
- Log axis: `f = minHz * (maxHz/minHz)^x`; linear axis: `f = minHz + (maxHz-minHz)*x`.
- dB axis: `y = (topDb - db)/(topDb - bottomDb)`, inverse is `yToDb`.
- `dbForColumn(frame, column, columns)`: maps the screen interval of column `column` to a frequency interval and takes the **maximum** dB value over the covered bins (decimation, avoiding lost narrow peaks); `normalizedLevel` then normalizes that value to 0..1 for waterfall coloring.

### 2.6 Peaks and noise floor

- `PeakDetector.findPeaks`: finds local peaks within `[minHz, maxHz]` that satisfy both `v > db[b-1]` and `v >= db[b+1]`, and are not below `minDb` (default: minimum of the whole frame), sorted by dB descending, at most `maxPeaks = 8`.
- `refineFrequency`: parabolic interpolation over the log magnitude (dB) of the peak bin and its two neighbors, with the offset clamped to ±0.5 bin.
- `harmonicFrequencies`: generates 2×…N× harmonic frequencies from the fundamental, at most `maxCount = 8` and not exceeding `maxHz`.
- `SpectrumStatistics.noiseFloorDb`: the 20th percentile of bins in `[minHz (default 40 Hz), maxHz (default Nyquist)]`.

These objects have no Android dependencies; display-only smoothing and peak hold belong in the app layer, while analyzer-level frame averaging lives in `SpectrumAverager` (§2.12).

### 2.7 `LevelStats`

- Accumulates sum of squares, absolute peak and sample count; `addNormalized` accepts floats in `[-1, 1]`, `addPcm16` accepts 16-bit PCM (divided by 32768).
- `takeSnapshot(reset = true)` returns `LevelSnapshot(rmsDb, peakDb, sampleCount)`; RMS is `20·log10(sqrt(mean(v²)))`, the peak is likewise converted to dBFS, and zero/very low values are clamped to -160 dB.
- Designed to call `takeSnapshot()` once per second and write the result to the statistics CSV.

### 2.8 `TestSignalGenerator`

Deterministic test signal: a sine at the fundamental (default 1000 Hz) with amplitude 0.25, plus very small 2nd/3rd harmonics and xorshift noise (about -84 dB/sample, per source constants). Used for tests and demos without a real microphone.

### 2.9 `LoudnessMeter`

- 1–8 channel ITU-R BS.1770-4 loudness over normalized samples: `LoudnessMeter(sampleRate, channelWeights)` takes one non-negative finite weight per channel (default mono `[1.0]`; stereo `[1.0, 1.0]`; 5.1 commonly `[1.0, 1.0, 1.0, 0.0, 1.41, 1.41]`). K-weighting = a per-channel high-shelf (f0 ≈ 1681.97 Hz, +4.0 dB, Q ≈ 0.707) followed by the RLB high-pass (f0 ≈ 38.14 Hz, Q ≈ 0.500), with atan-based coefficients computed for the actual sample rate.
- `add(samples, count)` accepts mono input only; `addInterleaved(samples, frames)` accepts interleaved multi-channel frames (channel order matches `channelWeights`).
- 100 ms hops (`hopSamples = sampleRate / 10`, at least 1); momentary = 4 hops (400 ms), short-term = 30 hops (3 s), kept in a 30-hop ring.
- Integrated loudness is computed from 100 ms K-weighted mean-square blocks (75 % overlap with the 400 ms blocks) using a 0.05-LU histogram with an absolute −70 LUFS gate followed by a relative −10 LU gate; `LUFS = −0.691 + 10·log10(meanSquare)`.
- The same windows are also accumulated on the unweighted input for the RMS method (`rmsIntegratedDb`, `rmsMomentaryDb`, `rmsShortTermDb`); the raw RMS denominator accounts for all channels. `LoudnessSnapshot` carries the weighted loudness, unweighted RMS values and `truePeakDb`.
- True peak is tracked per channel by `TruePeakDetector` (internal): 4× oversampling through a fixed 48-tap windowed-sinc filter (12 taps per phase, Kaiser β = 8.6), including the raw sample magnitude. The snapshot keeps the maximum across channels since reset and returns NaN when no samples or a zero peak were seen.
- By design the K-weighting is close to 0 dB at 1 kHz, so a full-scale 1 kHz mono sine reads about 0 LUFS and about 0 dBFS RMS. The meter measures whatever input it is given; the app feeds it the unfiltered mono input before the analysis filter.

### 2.10 `SignalFilter` / `FilterPreset`

- `SignalFilter` interface: `process(x: Float): Float`, `process(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size)`, `reset()`.
- `BiquadFilter` implements low-pass, high-pass, band-pass and notch (transposed direct form II) with configurable frequency and Q (default 0.70710678).
- `FilterChain` runs a list of filters in order; `FilterPreset.create(sampleRate)` builds the configured chain, clamping cutoff frequencies to just below Nyquist (`sampleRate * 0.49f`).
- The filter is applied only on the analysis path (FFT, level statistics, scope); loudness, true peak and the PCM written to the SPLG capture use the unfiltered input.

### 2.11 Band analysis modes (1/3 octave and Constant-Q)

- `BandSpectrumAnalyzer` (`core/src/main/kotlin/dev/spectralog/core/dsp/BandSpectrumAnalyzer.kt`) is a streaming band analyser: for each band it runs an RBJ band-pass `BiquadFilter` (band-pass, centre frequency `f`, quality `Q`), sums the squared output over one hop, smooths the mean power with `alpha = 1 − exp(−hopSeconds / max(0.02, Q/(π f)))` (the first hop seeds the power), and converts it to dBFS as `20·log10(sqrt(2·power))`, clamped to `floorDb`. A full-scale sine exactly at a band centre reads 0 dBFS.
- **1/3 octave** (`ThirdOctave`): 31 nominal IEC-style centres from 20 Hz to 20 kHz (`NOMINAL_CENTERS_HZ`), clamped to `min(20000 Hz, 0.45·sampleRate)` by `centerFrequencies(sampleRate)`; `Q = 1/(2^(1/6) − 2^(−1/6))` ≈ 4.32. At 48 kHz the default 31 bands span 20 Hz–20 kHz.
- **Constant-Q** (`ConstantQ`): 24 geometric bands per octave (`BINS_PER_OCTAVE = 24`) starting at 20 Hz, with `Q = 1/(2^(1/24) − 1)` ≈ 34.1; at 48 kHz this gives 240 bands below `0.45·sampleRate`. Low frequencies are resolved more finely.
- Band frames use `fftSize = 0` and `binFrequenciesHz = centres`; FFT size, window function and DC subtraction do not apply to them, but the transform interval (hop), optional input filter, peak detector, display mapping and waterfall all do. In record-only mode the worker keeps the FFT path for the per-second CSV row. Changing `AnalysisConfig.analysisMode` restarts an active capture.

### 2.12 `SpectrumAverager`

- `SpectrumAveraging` is `NONE`, `POWER_AVERAGE` or `EXPONENTIAL`; `SpectrumAverager(mode, frames = 8, timeConstantMs = 500f)` transforms `SpectrumFrame`s in linear power and converts back to dBFS. Metadata (sample rate, FFT size, timestamps, non-uniform frequencies, analysis mode) is preserved.
- `POWER_AVERAGE` keeps a sliding arithmetic mean over the last `frames` frames (2–32 selectable in the app). `EXPONENTIAL` uses a time-based EMA with `alpha = 1 − exp(−dt / timeConstantMs)` and resets from the first frame. `NONE` (and `POWER_AVERAGE` with one frame) returns the original frame; state resets when the bin count changes. Power is clamped to 1e-30 before conversion to dB.

## 3. Format layer (`:core`, implemented)

Field-level definitions are in [FORMAT.md](FORMAT.md); only APIs and responsibilities are listed here:

| Type | Responsibility |
| --- | --- |
| `SplgFormat` | Constants (`VERSION=1`, `HEADER_SIZE=32`, `BLOCK_HEADER_SIZE=24`, `MAX_PAYLOAD_BYTES=16 MiB`, `FLAG_PAYLOAD_RAW=1`), the `Codec` enum, `Header`, header encode/decode and CRC verification. |
| `SplgWriter` | Writes the 32-byte header first; accumulates PCM until `blockFrames` (default 4096) and writes a block; `close()` writes the 12-byte `END1` trailer and does `fsync`. Mono 16-bit by default, any positive sample rate. |
| `SplgReader` | Verifies the header, reads blocks one by one and validates CRC / decompression / frame count; stops at a truncated or corrupt tail and records the reason in the `error` property. |
| `WavCodec` | `info/parse` parses WAV/RF64; `export(splgFile, out, onProgress)` streams out PCM16 WAV, using RF64 on data or RIFF size overflow; `import(wavFile, outSplg, codec, onProgress)` converts WAV to mono PCM16 SPLG. |
| `StatsCsvWriter` | Writes the header and per-second statistics lines, flushing each line. |
| `ExtendedStatsCsv` | `analyze(file, options)` validates the SPLG file and derives Leq/Lp/crest, PSD/robust noise and peak/harmonicity statistics; `write(file, out, options)` emits the versioned single-row CSV used by explicit Files export. |
| `SessionArchive` | `write(request, out)` verifies the SPLG, then writes a deterministic local ZIP with the SPLG, optional live/extended CSV, a Markdown report and bounded optional screenshots; no network access. |

## 4. App-layer structure (`:app`)

> The following describes the app layer as implemented in `app/src` in the current development tree. The app layer has a manifest, resources (English and 9 translated `values-*` string sets), per-app language metadata and UI implementations; `:app:assembleDebug` and `:app:testDebugUnitTest` pass, the debug APK has been validated on an emulator, and a signed universal release APK has been published as v1.4.4.

### 4.1 Audio capture and foreground service

- Capture source: `AudioRecord` (microphone, PCM 16-bit, `READ_BLOCKING`), read on a dedicated thread into the analysis pipeline; `AnalysisSession` tries available audio sources in the order `UNPROCESSED` → `VOICE_RECOGNITION` → `MIC` → `CAMCORDER` → `VOICE_COMMUNICATION` and reports status/error messages.
- Screen-off/background capture is carried by the **foreground service** `CaptureService` (with a persistent notification), so the app is not suspended after moving to the background; notification channels and permissions (`RECORD_AUDIO`, Android 13+ `POST_NOTIFICATIONS`, etc.) are handled by the app layer.
- If the device does not support the target sample rate or capture fails, `AnalysisSession` switches the state to `ERROR` and reports an error message.

### 4.2 Analysis pipeline and replay

- Real-time path: unfiltered input → `LoudnessMeter` (loudness, RMS, true peak) → capture write; a separate branch applies the optional filter before updating `LevelStats` and the ring buffer → `SpectrumAnalyzer.analyze` / `BandSpectrumAnalyzer.analyze` → optional `SpectrumAverager` → optional microphone correction → `SpectrumFrame` → UI spectrum/waterfall, peak detection and eligible `StatsCsvWriter` rows. When `analysisMode` is `THIRD_OCTAVE` or `CQT`, the filtered hop goes to `BandSpectrumAnalyzer`; record-only keeps the FFT path for CSV statistics and passes that frame through the averager.
- The optional `FilterPreset` chain (`SignalFilter`) is applied only to the analysis path (FFT, level statistics, scope); loudness, true peak and the SPLG capture use the unfiltered input.
- The worker publishes frames to the UI through a latest-frame slot (`AtomicReference`); `AnalysisSession.Listener` has `onFrame(frame, level, sequence)`, `onWaveform(samples)`, `onLoudness(loudness)`, `onPitch(pitch)`, `onLevel(level)`, `onPerformance(performance)` and `onStatus(state, message)`; the scope waveform is only delivered when waveform delivery is enabled (`setWaveformEnabled`).
- **Tuner mode** (`AnalysisConfig.tunerMode`, persisted separately from `showTuner`): `startCapture` dispatches to `runTunerCapture` instead of `runCapture`. This path uses `TunerPitchAnalyzer` only: a 4th-order Butterworth low-pass filter at 0.4 × the analyzed rate, decimation to 8–16 kHz (factor `round(inputRate / 12000)`), a sliding window of at least 2048 samples (`max(2048, PitchDetector.minimumFrameSize(outputRate))`), a 125 ms detection cadence (`stride = outputRate * 125 / 1000`), and a 0.5 confidence threshold. Pending results are published through the same `onPitch` slot and `onLevel` (every 100 ms); no FFT frames, waterfall, `SpectrumAverager`, filter chain, loudness, SPLG capture or CSV are produced, and recording is forced off. The activity shows only a large note/frequency/cents/level panel plus Start/Stop and Exit controls while `tunerMode` is true; `TunerModeState.visibility` derives the panel/spectrum/waterfall/scope/readout/footer/control visibility.
- **Record-only mode**: when `AnalysisConfig.recordOnly` holds while recording, the worker skips per-hop FFT, loudness, waveform and UI publication; it analyzes only when CSV is enabled and a row is due (`ringSamples >= fftSize && now − lastCsvMs >= 1000`), passes that frame through `SpectrumAverager`, and writes the CSV row independently of SPLG saving. The UI hides the spectrum, divider, waterfall and scope and shows the record-only note in the status area.
- **Triggered recording**: when `triggeredRecording` is enabled while recording, `runCapture` feeds each raw PCM hop to `TriggeredCaptureGate` (RMS dBFS threshold, default −30 dBFS). A bounded pre-roll ring keeps the previous samples. The first hop at or above the threshold opens a new `trigger-<timestamp>.splg`, writes the pre-roll followed by the trigger hop, then keeps writing until the configured post-roll of sub-threshold audio has elapsed; any new trigger resets the post-roll countdown. Each writer's start time is backdated by the written pre-roll and trigger hop so timestamps remain continuous and CRCs stay valid. Triggered mode requires SPLG capture and disables the per-second CSV; raw PCM is written unmodified and the SPLG format is unchanged. Settings exposes the toggle, threshold, pre-roll and post-roll; these options restart an active worker. Triggered recording is off by default.
- **Segmented storage**: when normal SPLG capture is active and either `segmentDurationSeconds` or `segmentMaxMegabytes` is non-zero, `runCapture` rotates to a new `capture-<timestamp>.splg` after a hop when the current writer reaches the configured frame or byte threshold (whichever comes first; the byte check counts flushed blocks). Each segment gets its own writer and, when per-second statistics are enabled, its own CSV; CSV row timestamps are relative to that segment's start. Segment start times continue from the original capture start plus cumulative written frames. When `segmentRetentionCount` is non-zero, opening a later segment deletes the oldest completed SPLG and its matching CSV so at most that many segments (including the active one) remain; the active segment is never deleted. Triggered mode ignores segmentation and retention. These options restart an active worker and are disabled by default.
- **Replay**: `AnalysisSession.playFile` reads an SPLG file (`SplgReader`) directly. WAV/RF64 input is converted with `WavCodec.import`; other audio (MP3 / M4A / AAC / FLAC) is decoded with `AudioDecode` (platform `MediaExtractor` + `MediaCodec`, downmixed to mono PCM16) into a temporary SPLG. The resulting PCM is fed into the **same** analysis pipeline (same unfiltered `LoudnessMeter`, `SpectrumAnalyzer`, `SpectrumAverager`, `DisplayMap`, `LevelStats` and filter) as real-time capture, paced at the configured analysis interval. Replay does not write a capture file; `FilesActivity` passes the selected path via `FilesActivity.EXTRA_PLAY_PATH`. The replay path is part of the app (it ships in the release build); format coverage has been validated manually on an emulator only and is not covered by automated tests; see [TODO.md](TODO.md).
- **Replay decode cache** (`ReplayCache`): the cache key is `SourceKey(identity, size, modifiedMs)`, whose digest is the SHA-1 of `"v1|<identity>|<size>|<modifiedMs>"`; it is stored under the app's external cache directory when available (`externalCacheDir ?: cacheDir`). Entries are written to a temporary file and renamed into place, marked active while being replayed, and reused by path, size and modification time. The cache keeps at most 1 / 2 / 4 / 8 files (`cacheFileLimit`, `cacheFileOptions`) and is trimmed on launch and resume; the active entry is never evicted.
- Threading model: capture/write and replay run on dedicated worker threads; FFT computation runs on the worker, and the latest frame is handed to the UI thread through the frame slot; audio reads never wait for rendering. Stopping detaches the worker and reports `IDLE` immediately, then waits for it asynchronously on a coroutine (bounded by a 2500 ms timeout), so the calling thread—including the main thread—never joins the worker. A newly started worker joins still-retiring workers on its own thread before opening `AudioRecord`; workers that outlive the timeout stay in the retirement list so later starts check them again. `SplgWriter` syncs on its own schedule (see [FORMAT.md](FORMAT.md)), not on the UI thread.
- Performance monitoring: for each non-record-only hop, the worker times the work after audio acquisition (filtering, capture writing, FFT/band analysis, level and loudness measurement, and publishing) and keeps an EWMA (`0.8 × old + 0.2 × new`). Once per second it reports `PerformanceSnapshot(analysisLoadPercent, fps, overloaded)`; FPS counts main-thread frame deliveries, independent of drawing or presentation. The comparison uses `min(1000 / effectiveHopMs, 60)` with a fixed cap. The UI warning is raised when `analysisLoadPercent >= 85` or delivered FPS is positive and below 70 % of the expected rate. The warning row has a small close button; dismissing it hides the warning until the user returns to the main screen with changed settings, while tapping the warning opens Settings.
- Performance benchmark: `Settings → Performance` runs `Benchmark.run(settings, ...)` off the UI thread. `Benchmark.Settings.fromConfig` snapshots the selected analysis mode, actual sample rate, FFT size, window, DC option and relevant optional-stage flags on the UI thread. The selected case runs first, followed by the representative synthetic cases; duplicate cases are removed. Each case reports effective hop/interval, updates/s, applicable FFT bin spacing and frame duration, mean ms, budget, load and the backend of the engine actually created (`NATIVE`, `JVM`, or none for band modes). The result also lists stages the synthetic check did not exercise (audio input, enabled optional stages, file I/O and rendering) and explains when the requested interval is capped by the FFT size. It refuses to run while capture or playback is active, is interrupted and dismissed in `onDestroy`, and measures analysis only; a 1.5 ms mean per 25 ms hop is a 6% budget fraction, not CPU utilization, screen FPS or recording stability.
- Live display check: the analyzer screen's **Check live display** button measures the running session; it is hidden in tuner mode. After the first valid frame it waits 2 s to settle and collects for 15 s, with a 5 s first-frame timeout. One monotonic clock and a session-local sequence number link worker hops, produced spectra, UI deliveries and distinct spectrum draws (repeated draws of one sequence count once). It records the longest delivery and draw gaps including both window edges, worker processing p95 and overruns against the effective interval, blocking-read or test-signal pacing p95, and write p95/max only when the user had already started recording; fixed 16,384-hop primitive buffers bound memory and report truncation. It never starts capture or recording, writes files or preferences, or changes settings; session/settings/background/hidden/refresh-rate changes invalidate the check, and a non-live or record-only session is refused. Results list what was not measured (actual panel presentation, waterfall/GPU rendering, audio continuity and CPU) and do not grade thresholds.
- Performance action: `PerformanceAction` shares one evidence-based recommendation between the live display check and the ongoing overload warning. The visible target is `min(1 / effective hop, display refresh rate, explicit app draw cap)`; when the refresh rate is unknown it reports observed rates without grading against a guessed rate. Decision order: incomplete evidence → repeat; worker overruns with slow writes → compare monitoring with a user-started recording at the same settings; worker overruns without write evidence → for FFT try the next supported interval that increases the actual hop while preserving bin spacing, and for a band bank test another mode; low production → inspect sample rate, read counts, generator pacing and observation window; deliveries below the visible target → inspect pending-frame replacement/main-thread work or disable one active visual layer; irregular draws → repeat with one active visual layer disabled; stable → keep settings. Trial thresholds: worker pressure at least 5% over-budget hops or 3 consecutive overruns; visible update irregularity below 80% of target or a gap above `max(150 ms, 3 / visible target)`; production near target at 80%; slow writes at p95 ≥ 25% of the hop or max > 1 hop; two affected windows to show an ongoing warning and two clear windows to recover, while preserving dismissal. The check and warning never change capture, sampling, stored files or preferences automatically; optional visual layers are suggested only when enabled, and unmeasured stages stay explicit.

### 4.3 Views and rendering

- Implemented only on platform Views (no Compose / AppCompat).
- Session UI state: `MainViewModel` (an `AndroidViewModel` scoped to `MainActivity`) is the single source of truth for the session-derived UI state. It registers an `AnalysisSession` observer in `init` (removed in `onCleared`) and publishes `MainUiState(sessionState, isRecording, statusMessage)` through a `StateFlow`; `isRecording` is the effective recording flag (`sessionState == CAPTURING && AnalysisSession.recording`), so it stays false during replay, while idle, or on error even when the raw recording flag outlives the worker. Every observer callback and every explicit `syncSession()` reads the current `AnalysisSession.state` / `recording` / `statusMessage` values rather than trusting the callback arguments, so an older queued callback cannot roll the UI back. `MainActivity` is a `ComponentActivity` and collects the flow in `lifecycleScope` within `repeatOnLifecycle(STARTED)`, rendering the start button, black-screen button, record-only layout, footer and performance warning from the collected state; `onStatus` only performs one-shot effects (clearing transient level/inspect data when the session is inactive, resuming live monitoring after replay). Configuration stays Activity-owned in `AnalysisConfig` / `AppPrefs`, so configuration gestures neither publish UI state nor trigger extra `applyConfig()` calls. The pure state derivation and StateFlow storage live in `SessionUiStateStore`, covered by JVM tests. Status and output reporting live in `SessionReporting` and `SessionStatusUi`: `SessionStatusModel` derives the session phase, notification kind, audio-permission rule, replay-as-analysis label and validation result; `CaptureOutputPlan.of(config, recording)` mirrors the capture worker output plan (tuner mode never records, triggered mode suppresses CSV and requires SPLG, record-only with CSV uses sparse FFT sampling, and retention includes the active segment). `SessionStatusUi` maps these to resource-backed labels and an `Outputs:` summary shared by the main screen, Settings and the foreground notification; the capture worker publishes only discrete trigger-gate transitions (ARMED, WRITING_EVENT, OFF) rather than polling every hop.
- Spectrum view: `SpectrumView` (platform View) draws grid, spectrum curve, cursor and peak labels on Canvas, with numbers formatted using `Locale.US`. Two-finger gestures are resolved by `GestureAxisLock` to a single axis: horizontal scales/pans frequency and vertical scales/pans dB, with damped pinch increments; the other axis is held fixed for the gesture. When `AnalysisConfig.autoRange` is enabled, `AutoDbRange` fits the dB scale to the running maximum and minimum of the current visible frequency range after a 1 s warm-up (clamped to 45–120 dB span, no per-frame smoothing); changing the frequency range clears the accumulated statistics, and the waterfall palette follows the same range. Double tap resets the frequency axis, max hold and auto range; a manual dB gesture suspends auto-fitting until the next double tap. Max hold can optionally decay at a configurable dB/s rate based on frame timestamps. The beta snap option moves the inspected frequency to the nearest recently detected peak within about 10 dp. A floating selection button (⤢ / ✕) lets the user drag a frequency box on the spectrum and zoom that box into the display range; markers can be suppressed while the user interacts with the waterfall. The footer lists up to three strongest peaks in the visible range with frequency and level relative to the strongest peak.
- Baseline: long-pressing the spectrum opens a save/clear/cancel dialog. A saved in-memory baseline records the current frame and analysis configuration; while it matches the active sample rate, FFT size, window, analysis mode and DC removal, the view overlays `current − baseline` in dB without changing the main trace, max hold, peaks, inspection, CSV or capture. A configuration mismatch marks the baseline invalid in the footer, hides the difference trace and warns once until the settings match again; baselines are not persisted across process death.
- Waterfall: `WaterfallGlView` (**OpenGL ES 2.0 shaders**, 512×512 luminance ring texture + 256×1 palette texture) and `WaterfallCanvasView` (**Canvas fallback** with a ring `Bitmap`); `MainActivity` tries the GL view first and falls back to the Canvas view on failure.
- Waterfall history: the displayed time span is adjustable from 5 s to 1 h by a two-finger vertical pinch on the waterfall (`WaterfallGestureOverlay`, with the same single-axis lock and damped increments), or through the Settings slider; it is independent of the visible height. Dragging the divider follows the finger: moving it down grows the spectrum and shrinks the waterfall; the divider bar is 10 dp high with a 3 dp handle. `Waterfall` keeps a bounded pyramid of 12 levels × 512 rows × 512 columns (`WF_WIDTH = 512`, `WF_ROWS = 512`, `LEVELS = 12`); each level stores one bucket per `baseIntervalMs << level` in a byte ring, with 0 as the no-data/background sentinel and 1..255 as data derived from the bucket maximum. History is stored against a fixed 0 to −160 dB reference; changing the display dB range remaps the palette without rewriting history. The level shown for a span is the finest one whose `bucketMs * 512 >= spanMs`; gaps insert blank rows, long breaks reset that level, and changing the time span never clears history. Changing the horizontal frequency mapping (log/linear scale, minimum or maximum frequency) discards obsolete rows and shows a notice coalesced to at most one per 2 s; changing only the display dB range, palette or time span keeps history. Optional background subtraction estimates a per-column lower median from the last 64 raw dB frames (recomputed every 16 frames) and displays `current − background` through a dedicated ±30 dB difference colormap centred on 0 dB (0 dB maps to mid-palette, not to the dBFS scale top), while leaving stored history and max aggregation unchanged; columns without a finite estimate and the warm-up fall back to the raw level. The overlay accepts a single-finger tap or drag to select the inspected frequency and draws a solid cursor with a gap/handle; when `showWaterfallGuides` is enabled it also draws optional dashed harmonic/peak guide lines. Guides are hidden while the user interacts, and the spectrum suppresses peak/harmonic markers during waterfall interaction. The `WaterfallSink` interface exposes `colormap`, `timeSpanSeconds`, `intervalMs`, `setDisplayMap`, `setBackgroundSubtraction`, `pushFrame`, `clear`, `onHostPause` and `onHostResume`; `setDisplayMap` returns true when obsolete history rows were discarded.
- Scope: `ScopeView` is a Canvas time-domain view with an 8 × 4 division grid and can be enabled in Settings (default off; hidden in record-only mode). `ScopeMath` selects a rising or falling crossing at the configured trigger level with 0.005 hysteresis (falling back to the latest window when no crossing is found), then measures Vpp, centred RMS and frequency from rising zero crossings. The view supports Auto/±1/±0.5/±0.25/±0.1 vertical ranges, selectable time-per-division (0.2–10 ms, limited by the sample rate and the 8192-sample window), draggable cursors with ΔT and 1/ΔT, Hold/Run, and a Scope settings dialog. `AnalysisSession` maintains a dedicated 8192-sample waveform ring appended after the analysis filter and delivers a copy when waveform delivery is enabled.
- Settings previews (`PreviewViews`): `WindowPreviewView` draws the selected window's 1024-sample curve, and the Settings screen shows coherent gain (`Σw/N`) and ENBW (`N·Σw²/(Σw)²` bins) next to it; `ColormapPreviewView` draws the palette gradient and a 2D demo grid.
- Themes and help: `UiTheme` handles light/dark detection and system-bar styling. `SettingsActivity` shows a "?" help button next to each of 52 options (`helpMap`) and a help note; sections are collapsible, the averaging time-constant selector is enabled only when exponential averaging is selected, and for display, scope, waterfall, averaging and filter options the dialog also embeds a before/after sketch from `HelpDiagramView`. Enum selectors are text buttons that open a single-choice dialog rather than native drop-down spinners, so vertical scrolling over them does not open a menu. The About dialog shows the version, build date and short git hash, a GitHub repository button, and the bundled `LICENSE` / `NOTICE` texts (these files are also packaged under `app/src/main/assets`, not attached to GitHub releases). `UiLabels` maps enum values to localized names; window-function names remain canonical English in every locale. `AppPrefs` persists all options (source, sample rate, test signal, analysis mode, FFT size, window, interval, DC removal, filter preset, spectrum averaging mode/frames/time constant, log/linear axis, auto dB range, max hold and decay rate, peaks, snap-to-peak beta, harmonics, loudness method, show loudness, tuner readout, tuner mode, scope and its timebase, vertical range, trigger level/slope and cursor flag, peak count, waterfall size/time span, waterfall background subtraction and guides, colormap, keep screen on, triggered recording (threshold, pre-roll, post-roll), segmented capture (duration, size, retention), record-only, SPLG codec, replay cache size); `cacheFileLimit` accepts 1 / 2 / 4 / 8. It also records whether the first-launch gesture guide has been shown. The Performance section adds a synthetic benchmark that is not persisted.
- Black screen button: `MainActivity.enterBlackout()` raises a full-screen overlay and sets `screenBrightness = 0` (keeping `FLAG_KEEP_SCREEN_ON`); a tap on the overlay, Back, or pausing/stopping ends it, and capture continues. On API 30+ it changes only the system-bar icon appearance via `insetsController` (bars are not hidden, so no immersive-mode confirmation appears); on older versions the bars are coloured black. The saved brightness and bar state are restored on exit.
- Palette definitions live in `ColormapData` (256-entry RGB tables) and `Palettes` (palette indices and shared entry point), shared by both rendering paths. Available palettes: Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Grayscale; **default: Roseus on dark theme, Roseus (reversed) on light theme**. Viridis, Magma, Inferno and Plasma come from mpl-colormaps (CC0, Nathaniel J. Smith, Stefan van der Walt, with Eric Firing for Viridis); Roseus is MIT, Copyright (c) 2021 Myungchul Keum; see `NOTICE` for license details.

### 4.4 Native FFT

- Bundled **PFFFT v1.3.2** (`vendor/pffft`, see `NOTICE` and its `LICENSE.txt`), exposed through JNI with an interface equivalent to `FftEngine` (packed output layout in 2.3).
- Build: CMake 4.4.5 / NDK 30.0.16248370, ABIs `arm64-v8a`, `armeabi-v7a` and `x86_64` (`ndk.abiFilters` in `app/build.gradle.kts`, packaged into one universal APK), C++ static STL (`-DANDROID_STL=c++_static`), optimization flags: `-O3 -ffast-math` via `cppFlags` in `app/build.gradle.kts`, and the target also sets `-O3` in `app/src/main/cpp/CMakeLists.txt`.
- Native sources are in `app/src/main/cpp/`: `CMakeLists.txt` builds the `spectralog_fft` shared library (`pffft_jni.c` + `vendor/pffft/src/pffft.c`, `pffft_common.c`), referenced by `externalNativeBuild.cmake` in `app/build.gradle.kts`; the Kotlin side is `fft/NativeFft` (implements `FftEngine`, `AutoCloseable`) and `fft/PffftNative`.
- At runtime, if loading the native library fails or the engine size is unsupported, it falls back to `JTransformsFft`, keeping JVM tests and device behavior consistent.

### 4.5 SAF import/export

- Import / replay: select a file through `FilesActivity`'s SAF picker; `Imports.importDocument` copies the document into the captures directory with a sanitized, unique name and hands it to replay. Replay inputs: SPLG, WAV / RF64 (`WavCodec.import`), and MP3 / M4A / AAC / FLAC (`AudioDecode` via `MediaExtractor` + `MediaCodec`); WAV and decoded inputs are converted to mono PCM16 SPLG first, and converted inputs go through `ReplayCache`.
- Export: CSV entries in `FilesActivity` can be previewed in a scrollable read-only dialog (first 200 lines or about 120,000 characters, with a truncation note). Export SPLG captures as WAV via `WavCodec.export`, copy the SPLG file directly to a user-chosen location, export a session ZIP via `SessionArchive` (with optional CSV sidecars, Markdown report, and optional screenshots selected from the Files export dialog), or (when enabled in Settings) export an Extended statistics CSV via `ExtendedStatsCsv`; the live per-second CSV is unchanged and extended analysis runs only on explicit export.
- Active capture outputs: `AnalysisSession` publishes canonical paths of open SPLG/current segment and CSV sidecars, merging per-worker sets and notifying `FilesActivity`. File rows mark active outputs as writing and disable export/delete actions; each action rechecks the current active set and the file identity prepared when the row, dialog or SAF picker opened (canonical path, size, modification/creation time and file key), including again on the export executor. This is a check-then-act guard, not a filesystem lock; device-only SAF and metadata behavior remains unvalidated.
- Settings (audio source, sample rate, test signal, analysis mode, FFT size, window, interval, DC removal, filter preset, spectrum averaging mode/frames/time constant, log/linear axis, max hold, peaks, harmonics, loudness method, show loudness, tuner readout, tuner mode, scope, peak count, waterfall size/time span, colormap, keep screen on, triggered recording (threshold, pre-roll, post-roll), segmented capture (duration, size, retention), record-only, SPLG codec, replay cache size) are persisted by `AppPrefs` with UI in `SettingsActivity`; the Settings screen also shows the window and colormap previews and the window metrics (coherent gain, ENBW).

### 4.6 Build configuration

- `app/build.gradle.kts`: `compileSdk 37.2` (`compileSdk = 37` plus `compileSdkMinor = 2`), Build-Tools `37.0.0`, `targetSdk 36`, `minSdk 26`, JVM target 17; debug builds have `applicationIdSuffix = ".debug"` and `versionNameSuffix = "-debug"` and include LeakCanary 2.14; release enables R8 shrinking and resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`). Per-app language support is generated from `resourceConfigurations` plus `app/src/main/res/resources.properties` via `generateLocaleConfig`. Release builds carry a `<memory-budget>` manifest (256/192/128 MiB for foreground/perceptible/background) and `SpectraLogApplication` registers an over-budget listener through `MemoryBudgetCompat`; debug builds carry no budget and register nothing. Release signing reads the four `SPECTRALOG_KEYSTORE*` environment variables or an ignored root `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); with no signing configuration the release APK is unsigned (no debug-key fallback), and a partial/invalid configuration fails the build. `:app:signReleaseV31V32` post-signs the K0 output with APK Signature Scheme v3.1 (C1 lineage) and v3.2 (C2 + ML-DSA PQC1 hybrid lineages) using Build-Tools 37.0.0 `apksigner`, writing `app-release-v31-v32.apk`; it requires the hybrid bundle via `SPECTRALOG_HYBRID_BUNDLE_DIR` or `keystore.properties` `hybridBundleDir`. Details are in [DEVELOPMENT.md](DEVELOPMENT.md).
- AGP 9.5.3, Gradle 9.9.4, Kotlin 2.4.21; `:app` uses AGP built-in Kotlin, `:core` uses the `kotlin.jvm` plugin.
- Global Gradle settings: `org.gradle.caching=true`, `org.gradle.configuration-cache=true`, `android.useAndroidX=true`, `android.nonTransitiveRClass=true`, `kotlin.code.style=official`.

## 5. Testing and validation strategy

- JVM side: `:core:test` (285 tests) covers window functions/analyzer calibration, spectrum power/exponential averaging, 1/3-octave and Constant-Q band calibration (including non-uniform frame mapping, peaks and noise floor), display mapping, peaks and peak confidence, level statistics, filters, loudness metering and true peak (including inter-sample peaks and multi-channel weights), A/C/Z weighting statistics, envelope modulation spectra, harmonic-family candidates, peak tracking, event detection, spectral background estimation, microphone correction curves, oscilloscope trigger selection/measurements/timebase, SPLG round-trip and corruption recovery plus flags/strict verification/repair and optional metadata including source-file details, WAV/RF64 import/export plus GUID validation, strict truncation and LIST/INFO, deterministic session archive ZIP/report, CSV output including the versioned extended statistics CSV, YIN pitch detection, the lightweight tuner pitch analyzer (profile ranges, decimation, 5–10 Hz cadence, threshold classification) and the test-signal spectrum. `:app:testDebugUnitTest` (201 tests) covers scope value formatting, the spectrum transform math including extreme-pinch and invalid-scale bounds, session UI state/StateFlow updates, session phase/notification/output-plan reporting, non-blocking worker waits, partial AudioRecord hop accumulation, adaptive dB range, single-axis gesture locking, tuner readout formatting, tuner-mode state/visibility and preference independence, archive screenshot file naming, triggered-recording pre/post-roll gate timing, segmented-capture rotation/retention and the ±30 dB waterfall difference colormap, and `WaterfallAlignmentTest` checks horizontal-axis history invalidation, dB/palette/span preservation, background warm-up, empty history, log/linear switching, double-tap reset, gesture cancellation/coalescing and new-row/cursor column agreement. `PcmHopReaderTest` covers ordered partial, zero and negative AudioRecord reads and full-hop accumulation; `BenchmarkTest` covers benchmark settings snapshots, duplicate-case planning, effective timing, labels and cancellation. `SegmentRotationTest` covers segment-boundary writer ordering, retention of one segment and next-segment open failures. `ReplayPacingTest` covers absolute sample-clock replay deadlines, fake-clock processing delays and cancellation, 44.1 kHz rounding, partial tails and separate jitter/pacing metrics. `LiveDisplayCheckTest` covers start gates, phase timing and first-frame timeout, warm-up and late exclusion, repeated-draw deduplication, both-edge gaps, processing p95/overruns, write timing, fixed-buffer truncation, invalidation and restart. `SessionReportingTest` covers derived session phases, notifications, output plans, validation, permission handling, trigger transitions and screen-wake preservation; `SessionUiStateStoreTest` covers the StateFlow and trigger-phase default. `PerformanceActionTest` covers capped and unknown visible targets, threshold boundaries, decision order, FFT interval selection, draw-gap tracking, warning hysteresis and shared live-check evidence mapping. `ActiveFilePolicyTest` covers canonical file identities, active-output membership, missing/stale/replaced files and action guard order; `SegmentRotationTest` also checks active SPLG/CSV publication across rotation.
- Device side: the debug APK has been validated on an emulator with microphone/test-signal capture, replay, WAV and compressed-audio import, loudness, true peak, spectrum averaging, the oscilloscope, the first-launch gesture guide, LeakCanary, per-app language selection, record-only mode, the black-screen overlay, the performance benchmark and the overload warning (including an induced high-load case); later features (adaptive range, baseline, background subtraction, weighting, tuner readout, tuner mode, SPL offset, mic correction, triggered/segmented recording, archive exports, the live display check, the shared performance action, session status/output reporting, waterfall frequency-axis history invalidation and active-file protection for open outputs) have not been manually validated on a device, while the v1.4.1 adaptive-range, waterfall-background, dismissible-warning and selector-scroll fixes were sanity-checked on an emulator. The signed release APKs were independently verified locally (v2/v3 signatures for earlier releases; v2, v3, v3.1 and v3.2 for v1.3.0, v1.4.0, v1.4.1 and v1.4.4, with K0 signing-key certificate SHA-256 `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`), and the v1.1.0 x86_64 split was installed on an Android 15 / API 37 emulator, where launch and live monitoring worked. The v1.2.1, v1.3.0, v1.4.0, v1.4.1, v1.4.3 and v1.4.4 universal release APKs were verified locally and installed on the API 37 emulator for UI and performance checks, and the v3.1/v3.2 hybrid development APK was installed over a K0 release install and launched on the API 37 emulator; `armeabi-v7a` runtime behavior remains unverified. Verified build checks are `:core:test`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:lintDebug` (0 errors), `:app:assembleRelease` and `:app:signReleaseV31V32`; CI runs `:core:test`, `:app:testDebugUnitTest` and `:app:lintDebug` for push/PR/manual and publishes no debug APK (GitHub Actions artifacts count is 0).

## 6. Known limitations and open items

Remaining unimplemented and unverified work is tracked as an explicit checklist in [TODO.md](TODO.md).

- Microphone levels are dBFS relative to digital full scale, not calibrated sound pressure level; dB SPL would require an external calibration factor.
- The SPLG writer currently writes mono 16-bit only (the reader accepts 1–8 channels declared in the header but only supports 16-bit samples).
- Each `PCM16_DEFLATE` SPLG block uses an independent zlib (RFC 1950) stream produced by Java `Deflater`'s default format; when compression does not pay off, the writer automatically falls back to a raw block (RAW bit set in `flags`).
- Debug-signed APKs from earlier local/CI builds cannot update in place to the release signature (uninstall first, exporting captures first if needed).
- The app's loudness display is single-channel because microphone capture and imported/replayed inputs are mono; the core `LoudnessMeter` supports weighted 1–8-channel metering for future multi-channel inputs. True peak uses 4× oversampling. The noise-floor metric appears only in the statistics CSV (`noise_floor_dbfs`), not in the footer or Settings; the statistics CSV has no tag/source column.
- The optional approximate dB SPL line is display-only: when enabled, the user-entered offset (clamped to ±200 dB) is added to the footer's RMS, peak and inspected-bin dBFS values, and the line is labeled uncalibrated. Raw dBFS, SPLG audio and statistics CSV files are unchanged. On capture, the offset is written as `calibration_offset_db` in the optional SPLG header metadata together with the source, rate, mono/16-bit layout, codec, block size, start time and app version; no offset is written when the feature is off.
- The black-screen overlay does not hide the system bars (to avoid immersive-mode confirmation), and it is not a screen lock: any tap wakes it.
- Live worker timing includes synchronous capture writes after acquisition. The synthetic benchmark excludes file I/O. Neither measures end-to-end rendering or retained memory. The warning thresholds have been validated on an emulator only.
