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
- [ ] Add spectrum power averaging and exponential smoothing (multi-frame analyzer averaging; currently only max-hold, a display-only moving-average trace, and the waterfall's per-bucket maximum exist).
- [ ] **USB SDR receiver mode** — a separate mode, not part of the microphone analyzer; requires an external USB RTL-SDR dongle (RTL2832U + R820T2) connected through Android USB host.
  - [ ] USB access: enumerate and claim common RTL-SDR dongles via Android USB host (libusb/JNI), with clear messages when no dongle or USB permission is available.
  - [ ] RF tuning: set centre frequency and offset correction; control RF gain (automatic and manual) and sample rate.
  - [ ] RF spectrum and waterfall: compute an IQ-based RF spectrum and waterfall, with the frequency axis in Hz/kHz/MHz and the same display options as the microphone analyzer where applicable.
  - [ ] Demodulation: AM, FM and SSB (LSB/USB) demodulation to audio output, with selectable bandwidth where useful.
  - [ ] IQ recording and replay: record complex IQ samples to a file and replay them through the RF spectrum, waterfall and demodulation path.
- [ ] **Oscilloscope mode** — extend the existing basic triggered waveform strip (already implemented as the optional time-domain scope strip) into a full time-domain view; audio-frequency only (microphone input, no voltage probes or RF).
  - [ ] Adjustable time per division (time/div) and vertical gain, with a gridded display.
  - [ ] Trigger controls: trigger level, trigger slope (rising/falling), and run/hold (freeze) of the trace.
  - [ ] Time and amplitude cursors, plus Vpp, RMS and frequency measurements.
  - [ ] An audio-frequency-only scope: input comes from the microphone/analysis path, never from voltage probes or RF.
