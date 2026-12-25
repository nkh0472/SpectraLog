<div align="center">

# SpectraLog

**Real-time audio spectrum analyzer for Android**

Monitor the spectrum and waterfall, capture events, replay audio and export statistics offline.

[**Download APK**](https://github.com/nkh0472/SpectraLog/releases/latest)　·　[Field guide](docs/USAGE.md)　·　[Reading the spectrum](docs/ALGORITHMS.md)　·　[简体中文](README.zh-CN.md)

Android 8.0+　 / 　Offline　 / 　10 languages　 / 　~941 KiB universal APK in v1.4.4

</div>

---

### Example · Separating speed-dependent noise from fixed-frequency interference

Keep the phone position and display scale fixed. Record a fan at steady speed and through shutdown. Read peak frequencies on the spectrum and inspect their trajectories on the waterfall. A decrease during deceleration suggests a possible relationship to shaft speed. For stationary lines, switch off other sources individually and repeat the measurement.

| Live analysis | Review and export |
| --- | --- |
| **Isolate a sound.** Tap a peak for its frequency, box-zoom into a narrow range or long-press to save a baseline before changing conditions. | **Check again.** Replay an SPLG capture with a different window or filter. The file keeps the mono PCM from before the app’s filters. |
| **Monitor events.** Set the waterfall span to one hour or use triggered recording to keep the sound just before and after a threshold crossing. | **Export.** Export WAV for an audio editor, CSV for trends or a session ZIP with the capture, report and selected attachments. |

### Quick start · 1 kHz signal check

1. Get the signed `SpectraLog-<version>.apk` from [Releases](https://github.com/nkh0472/SpectraLog/releases). One file covers ARM64, 32-bit ARM and x86_64. If an older debug signature blocks the upgrade, export your files before uninstalling.
2. Allow microphone access. Live analysis starts automatically. **Monitoring alone saves no recording.** On Android 13+, allow notifications to see recording status.
3. In Settings, enable **Built-in test signal (1 kHz + harmonics)**. With the default FFT, find the peak near 1 kHz and two faint lines near 2 and 3 kHz. Double-tap the spectrum to reset. Switch the test signal off and check that the display follows room sounds.
4. Leave the default save options on. Press **Start recording**, then **Stop recording** a few seconds later. Open **Files**, select **Play** to reanalyse the SPLG and preview its matching CSV. Replay updates the analyzer without speaker output. To listen, export WAV and open it in an audio player. CSV alone carries no audio.

> **Measurement limits**　The spectrum reads digital levels in dBFS. Phone gain and noise suppression can change the result. An SPL offset cannot establish occupational exposure or regulatory compliance.

### Choose a view

| Question | Starting point |
| --- | --- |
| Can I separate two close tones? | Lengthen the FFT frame and watch for transient smearing. [Windows and resolution](docs/ALGORITHMS.md) |
| Which frequencies got louder after a speed change? | Keep position and scale fixed. Compare broad regions in 1/3 octave or use Constant-Q for finer logarithmic spacing. [Field techniques](docs/USAGE.md) |
| Why do peak, RMS and loudness disagree? | Inspect the waveform on the scope and watch loudness accumulate. [Experiments and standards](docs/VALIDATION.md) |
| Why did the CSV miss a short chirp? | Its spectral columns sample individual frames. Keep SPLG for replay. [Files and timestamps](docs/FORMAT.md) |
| Can I tune a single instrument? | Enable the optional tuner readout, or open tuner mode for a simplified pitch-only screen with note, frequency and cents. [Field guide](docs/USAGE.md) |

### Permissions and storage

The app requests no `INTERNET` permission and has no accounts, ads or telemetry. A foreground service and wake lock support screen-off capture. Android’s file picker handles imports and exports. A cloud provider you choose may transfer data. Uninstalling can remove app-specific files, so export important recordings and verify the exported copies first.

[Build and test](docs/DEVELOPMENT.md)　·　[Architecture](docs/ARCHITECTURE.md)　·　[Roadmap](docs/TODO.md)　·　[Report an issue](https://github.com/nkh0472/SpectraLog/issues)

© 2026 nkh0472 · [MIT + NO CLAUDE (MITNC-1.0)](LICENSE) · [Third-party notices](NOTICE)
