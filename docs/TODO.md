# SpectraLog TODO

English | [简体中文](zh-CN/TODO.md)

This is the explicit checklist of work that is **not yet implemented or not yet verified** for SpectraLog. Checked items are complete; unchecked items are not. Nothing here is a commitment to a specific feature or release.

Current release: v1.0.0 (2026-12-24).

## Verification and testing

- [ ] Add automated tests for the `:app` module (currently only `:core` has JUnit 4 tests).
- [ ] Validate long-run capture stability (multi-hour recordings, screen-off capture, memory and storage growth) and longer continuous capture with rolling storage.
- [ ] Validate replay of every supported format (WAV/RF64, SPLG, MP3, M4A, AAC, FLAC) and the SAF import/export flows on real devices; current manual validation is on an emulator only.
- [ ] Validate the published release APK on a broader range of devices and Android versions (minSdk 26).
- [ ] Validate 1/3-octave and Constant-Q band levels against a reference analyser on real devices (Constant-Q is labelled beta).
- [ ] Validate the performance benchmark and overload-warning thresholds on lower-end real devices.
- [ ] Add debug-only leak detection (for example LeakCanary) or another automated memory-leak check, and profile long-run memory growth.

## Localization

- [ ] Proofread and refine the 9 translated string sets (zh-CN, zh-TW, ja, ko, es, fr, de, ru, pt-BR) and the English strings.

## Formats and features

- [ ] Add Opus / FLAC codecs to SPLG (v1 currently supports `PCM16_RAW` and `PCM16_DEFLATE` only).
- [ ] Add multi-channel SPLG writing and capture (the writer currently writes mono 16-bit only; the reader accepts 1–8 channels, 16-bit samples only).
- [ ] Add true-peak measurement and multi-channel BS.1770 loudness weighting (loudness metering is currently single-channel and uses the filtered analysis path).
- [ ] Add power averaging and exponential smoothing for the displayed spectrum (currently only max-hold and the waterfall's per-bucket maximum exist).
- [ ] Add SDR reception and oscilloscope-like tools.

## Build and release

- [ ] Split release APKs by ABI (currently one APK contains `arm64-v8a` and `x86_64`).
- [ ] Derive `versionName` / `versionCode` from the git tag (currently hard-coded to `1.0.0` / `1`).
