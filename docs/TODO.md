# SpectraLog TODO

English | [简体中文](zh-CN/TODO.md)

This is the explicit checklist of work that is **not yet implemented or not yet verified** for SpectraLog. Nothing here is a commitment to a specific feature or release.

Current release: v1.4.4 (2026-12-25).

## Verification and testing

- [ ] Validate long-run capture stability (multi-hour recordings, screen-off capture, memory and storage growth) and longer continuous capture with rolling storage.
- [ ] Validate replay of every supported format (WAV/RF64, SPLG, MP3, M4A, AAC, FLAC) and the SAF import/export flows on real devices; current manual validation is on an emulator only.
- [ ] Validate the published release APK on a broader range of devices and Android versions (minSdk 26).
- [ ] Validate the `armeabi-v7a` native build on a 32-bit ARM device or emulator; the universal APK packages the library, but runtime testing is still pending.
- [ ] Validate 1/3-octave and Constant-Q band levels against a reference analyser on real devices.
- [ ] Validate the performance benchmark and overload-warning thresholds on lower-end real devices.
- [ ] Profile long-run memory growth and validate Android 17 QPR2 memory-budget behavior (foreground, perceptible and background states) on real devices.
- [ ] Validate dedicated tuner mode on a real device: microphone and test-signal input, Start/Stop, the lightweight pitch-only path (no spectrum/waterfall), and exiting back to the unchanged normal UI without SPLG/CSV output.

## Localization

- [ ] Proofread and refine the 9 translated string sets (zh-CN, zh-TW, ja, ko, es, fr, de, ru, pt-BR) and the English strings.
- [ ] Validate the Android 13+ per-app language picker on real devices.

## Formats and features

- [ ] Add Opus / FLAC codecs to SPLG (v1 currently supports `PCM16_RAW` and `PCM16_DEFLATE` only).
