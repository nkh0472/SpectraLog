# SpectraLog

[简体中文](README.zh-CN.md)

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

> **English:** SpectraLog turns an Android phone into a real-time microphone spectrum and waterfall analyzer, with capture, replay and CSV statistics.

SpectraLog is a real-time microphone spectrum and waterfall analyzer for Android. It draws the frequency spectrum and a scrolling waterfall, meters levels and loudness, records crash-safe SPLG captures with per-second CSV statistics, and replays audio files through the same analysis pipeline. Everything runs on the device.

## Features

### Spectrum and waterfall

- Three analysis modes: linear **FFT** magnitude spectrum, **1/3-octave** band levels, and **Constant-Q** (24 bands per octave).
- 9 FFT window functions, adjustable FFT size and transform interval, optional DC removal, peak markers, harmonic markers, max-hold trace, and log or linear frequency axis.
- Optional analyzer-level spectrum power averaging (sliding window or time-based exponential) applied before display, peak detection and CSV statistics, plus a display-only moving-average smoothing that never affects recorded audio or measurements.
- Waterfall with an adjustable history from **5 seconds to 1 hour**, 7 color palettes, and light/dark themes.
- Tap a frequency to inspect its level; two-finger gestures lock to the frequency or dB axis while zooming and panning, and double-tap resets the view. Optional automatic dB range (45–120 dB span) keeps quiet signals visible while preserving manual control. Use the floating **⤢** button to box-select a frequency range and zoom it into view; the footer lists up to three strongest visible peaks, and an optional beta snap moves inspection to a nearby recent peak.
- Max hold can optionally decay at a configurable rate. Tap or drag the waterfall to move the inspected frequency; optional dashed peak/harmonic guides appear there (hidden while interacting), and spectrum peak/harmonic markers pause during waterfall interaction.
- Long-press the spectrum to save a **baseline** and show current − baseline. Optional **waterfall background subtraction** (a per-column recent median) improves event contrast without changing captured audio or statistics.

### Levels, loudness and filters

- Footer readouts for RMS and peak level (dBFS), loudness measured either as **LUFS** (ITU-R BS.1770-4) or unweighted **RMS**, and **true peak** (dBTP, 4× oversampling). Loudness and true peak use the unfiltered input before the analysis filter.
- Optional **A/C/Z frequency weighting** readings (dBFS, not dB SPL) and a **tuner** readout (YIN pitch, note and cents, with explicit low-confidence/not-applicable states).
- Independent **dedicated tuner mode**: a simplified note/frequency/cents/level screen with its own lightweight pitch-only analysis (low-pass filter, decimation to 8–16 kHz, ~8 Hz detection), without enabling the normal spectrum/waterfall analysis and without recording SPLG/CSV.
- An optional approximate **dB SPL offset** display (uncalibrated, −200 to +200 dB, clearly labelled); captured audio and dBFS readouts are unchanged.
- Optional **oscilloscope mode**: an 8×4 gridded time-domain view with adjustable time/div and vertical range, edge trigger (level and rising/falling slope), run/hold, draggable A/B time cursors (ΔT and 1/ΔT), and Vpp/RMS/frequency readouts. It is for audio frequencies only (microphone/analysis input, no voltage probes or RF).
- Optional analysis-only filter chain (DC blocker, high-pass, low-pass, speech band, notch and mains-hum presets); your capture and the loudness/true-peak measurements are never filtered.
- Noise-floor estimate and per-second statistics written to a CSV file.

### Capturing and replaying

- Live microphone analysis starts automatically on launch once the microphone permission is granted; monitoring needs no files.
- **Start recording** / **Stop recording** on the main toolbar save a capture while live analysis continues. Saving the SPLG capture (for replay) and saving the CSV statistics file are independent options in Settings.
- Captures use **SPLG**, a crash-safe container with CRC32 checks; choose raw PCM16 or lossless Deflate encoding (default: **Deflate**).
- Capture keeps running with the screen off through a foreground service.
- **Record-only** mode (used while recording) skips the spectrum, waterfall and scope to save battery while still writing the SPLG capture and one CSV statistics row per second; live monitoring still shows the spectrum.
- Optional **triggered recording** opens a separate SPLG file per event using a configurable RMS threshold with pre-roll and post-roll. Raw PCM is unchanged and the per-second CSV is disabled in this mode.
- Optional **segmented recording** rotates normal captures by duration or size and can keep only the newest N segments (SPLG plus matching CSV), never deleting the active segment.
- **Black screen** button hides the display while recording continues.
- **Files** screen: import audio with the system file picker, play a file through the analyzer, preview CSV statistics, export captures (SPLG and WAV), export extended statistics CSV, create a session ZIP (SPLG, sidecar CSVs and optional screenshots, with an on-device Markdown report), and export or delete CSV statistics.
- Replay **SPLG**, **WAV / RF64**, and **MP3 / M4A / AAC / FLAC** decoded by the platform media decoders. Decoded replays are cached and reused.

### Settings and performance

- Settings for analysis mode, FFT size and window, spectrum averaging, display range, waterfall background subtraction, A/C/Z weighting, tuner readout, dedicated tuner mode, approximate SPL offset, loudness meter, oscilloscope, triggered and segmented recording, microphone correction CSV, waterfall height and time span, palettes, keep-screen-on, record-only, capture encoding and replay cache size. Every option has a "?" help popup.
- Previews in Settings for the window shape (with coherent gain and ENBW) and each color palette.
- A real-time overload warning appears if analysis cannot keep up, with suggestions; a built-in benchmark measures analysis cost for representative configurations.
- Native PFFFT FFT with a JVM fallback. Interface in English plus 9 translations: Simplified and Traditional Chinese, Japanese, Korean, Spanish, French, German, Russian and Brazilian Portuguese. On Android 13 and newer, the system per-app language picker lists all supported locales.

## Installation

- Download the APK from [GitHub Releases](https://github.com/nkh0472/SpectraLog/releases). Only signed release APKs are published.
- Requires **Android 8.0 or newer** (API 26).
- Download the universal APK `SpectraLog-<version>.apk`; it contains native code for **`arm64-v8a`** (modern phones), **`armeabi-v7a`** (older 32-bit ARM devices) and **`x86_64`** (emulators). Earlier releases (v1.1.0 and v1.2.0) were split per ABI; the legacy v1.0.0 APK contained `arm64-v8a` and `x86_64`.
- Release APKs use APK Signature Scheme v2 and v3 (v1.0.0 was signed with v2 only). Starting with v1.3.0, releases also add v3.1 for Android 13+ and v3.2 hybrid classical + post-quantum signatures for Android 17+. If you have an old debug-signed build installed, uninstall it first (export any captures you want to keep before uninstalling), because it cannot be updated in place to the release signature.

## Quick start

1. Open SpectraLog and grant the microphone permission when asked (allow notifications on Android 13+ so the recording notification can be shown). Live analysis of the microphone input starts automatically, and the spectrum, waterfall and optional oscilloscope update right away. A one-time gesture guide explains the main touch gestures.
2. Press **Start recording** to start saving a capture and **Stop recording** to finish it. Live analysis continues while you record and after you stop.
3. Depending on your Settings options, recordings are saved under **Files** as an SPLG capture (for replay) and/or a CSV statistics file. Use **Files** to replay captures or import another audio file.
4. Open **Settings** to choose what is saved (SPLG capture, CSV statistics), the capture encoding, analysis mode (FFT, 1/3 octave, Constant-Q), FFT size and window, colors, loudness meter, oscilloscope and more.

## Using the analyzer

### Spectrum

- **One finger**: inspect a frequency — the readout shows its frequency and level, and harmonic markers follow the inspected frequency when enabled.
- **Two fingers**: drag horizontally to zoom and pan the frequency axis, or vertically to zoom and pan the dB axis.
- **Double-tap**: reset both axes and clear max-hold.

### Waterfall

- **Two-finger vertical pinch** on the waterfall changes the history time span (5 s–1 h).
- **Drag the divider** between the spectrum and waterfall to resize the waterfall.
- The time span can also be set with the Settings slider. History is kept independent of the visible height, so changing the span does not restart the capture.

### Oscilloscope

- Enable **Oscilloscope strip** in Settings; the strip appears below the spectrum and above the waterfall. The **Scope settings** button changes time/div, vertical range, trigger level and rising/falling slope; **Hold/Run** freezes or resumes the trace, and **Cursors** shows draggable A/B time cursors with ΔT and 1/ΔT.
- The gridded view displays Vpp, RMS and frequency measurements and an edge-trigger marker. When no trigger crossing is available, it falls back to the latest captured window.
- The oscilloscope uses the filtered analysis input (microphone or replay), not the raw recording path, and is for audio frequencies only.

### Record-only mode and black screen

- **Record-only** (Settings) applies while recording: it hides the spectrum, waterfall and scope and skips per-frame UI updates; the SPLG capture and one CSV statistics row per second are still written. Live monitoring still draws the spectrum and waterfall.
- The **black screen** button covers the display with a black brightness-0 overlay (no immersive mode). Any tap, Back, or pausing/stopping wakes the display; recording continues behind the overlay.

### Settings

Settings covers what is saved (SPLG capture and CSV statistics are independent options), capture encoding (default: **Deflate**), analysis mode and FFT settings, analysis-only filters, spectrum power averaging, display range and gestures, waterfall background subtraction, the loudness meter (LUFS or RMS) with true peak, A/C/Z weighting, approximate SPL offset, the tuner readout, dedicated tuner mode, the oscilloscope, triggered and segmented recording, microphone correction CSV, waterfall height and history span, color palette, keep-screen-on, record-only mode, replay cache size and the performance benchmark. Tap the "?" next to any option for an explanation.

### Files

- **Files** lists your captures and statistics files. **Import** opens the system file picker for audio files; **Play** replays a file through the analyzer; **Export WAV** writes a capture as WAV; **Export** copies a capture or CSV to a location you choose; **Extended stats** writes the versioned summary CSV when enabled; **Session ZIP** bundles the capture, sidecar CSVs and optionally selected screenshots with a Markdown report. Files can also be deleted.
- Decoded replay files live in the app cache (configurable 1, 2, 4 or 8 files) and are reused when the source file is unchanged. Android may clear the cache at any time.

## Privacy and permissions

- **Microphone** (`RECORD_AUDIO`): audio capture and analysis.
- **Foreground service** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`): keeps capture running while the screen is off or the app is in the background.
- **Notifications** (`POST_NOTIFICATIONS`): shows the ongoing capture notification on Android 13+.
- **Wake lock** (`WAKE_LOCK`): keeps the CPU awake while capturing with the screen off.
- SpectraLog has **no `INTERNET` permission**: the app has no network access. There are no ads, analytics, telemetry or accounts, and your audio, captures, CSV files and caches stay on the device. You choose imported and exported files yourself through the Android file picker.

## Supported formats and data

- **SPLG v1** — the capture container: an append-only file with a header, checksummed data blocks and an end marker, written mono 16-bit PCM, optionally lossless Deflate-compressed. A corrupt or truncated tail loses only the incomplete data. See [docs/FORMAT.md](docs/FORMAT.md).
- **WAV / RF64** — export a capture as mono PCM16 WAV (RF64 when larger than 4 GiB); import WAV/RF64 files with 8/16/24/32-bit PCM or 32-bit float samples, 1–8 channels (downmixed to mono).
- **Replay** — SPLG and WAV/RF64 directly; MP3, M4A, AAC and FLAC through the platform media decoders.
- **CSV statistics** — UTF-8 text, header `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`, one row per second, flushed as it is written so a crash loses at most the current second.
- **Extended statistics CSV** — optional single-row, versioned summary (Leq, L10/L50/L90, crest, PSD noise floor, robust noise-floor statistics, peak confidence and harmonicity); written only on explicit export from **Files**.
- **SPLG metadata** — optional versioned fields (source details, analysis settings, calibration offset, microphone-correction curve hash, bookmarks) that remain fully backward-compatible with v1 captures.

## Limitations

- Levels are referenced to digital full scale (**dBFS**). The optional approximate dB SPL offset is uncalibrated and is not a measurement-grade SPL reading.
- SpectraLog is not a certified measurement instrument. Use it for monitoring, education and reference — not for compliance measurements.
- The app's loudness display is single-channel because microphone capture and imported/replayed inputs are mono; the core loudness meter supports weighted 1–8-channel metering. True peak is measured with 4× oversampling, and both loudness and true peak use the unfiltered input.
- Captures are written as mono 16-bit PCM; imported multi-channel files are averaged to mono.
- Remaining unimplemented or unverified work is listed in [docs/TODO.md](docs/TODO.md).

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — how the app and the DSP core are structured.
- [docs/USAGE.md](docs/USAGE.md) — practical guide: choosing modes, starting settings, workflows and interpretation pitfalls.
- [docs/ALGORITHMS.md](docs/ALGORITHMS.md) — what the spectrum, band, waterfall and loudness numbers mean.
- [docs/FORMAT.md](docs/FORMAT.md) — SPLG v1, WAV/RF64 and CSV formats.
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) — building, testing, signing, CI and releases (for contributors).
- [docs/TODO.md](docs/TODO.md) — remaining work and verification gaps.

## License

Original project code is licensed under the **MIT + NO CLAUDE License (MITNC-1.0)**, SPDX identifier `LicenseRef-MITNC-1.0`, copyright nkh0472 (2026); see [LICENSE](LICENSE). Third-party components and colormap data remain under their own licenses — see [NOTICE](NOTICE).
