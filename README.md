<div align="center">

# SpectraLog

**Real-time audio spectrum analyzer for Android**

Monitor the spectrum and waterfall, capture events, replay audio and export statistics offline.

[**Download APK**](https://github.com/nkh0472/SpectraLog/releases/latest)　·　[Field guide](docs/USAGE.md)　·　[Reading the spectrum](docs/ALGORITHMS.md)　·　[简体中文](README.zh-CN.md)

Android 8.0+　 / 　Offline　 / 　10 languages

</div>

---

### Screenshots

<p align="center">
  <img src="docs/images/readme/monitor.webp" width="320" alt="Live spectrum and waterfall of the built-in 1 kHz test signal">
</p>

<p align="center"><sub><b>Live analyzer</b> — spectrum, waterfall and level readouts of the built-in 1 kHz test signal</sub></p>

| Oscilloscope strip | Trigger preview | Tuner mode |
| :---: | :---: | :---: |
| <img src="docs/images/readme/oscilloscope.webp" width="190" alt="Spectrum, oscilloscope strip and waterfall together"><br><sub><b>Time domain</b> — waveform with Vpp, RMS and frequency</sub> | <img src="docs/images/readme/trigger-preview.webp" width="190" alt="Trigger threshold preview result dialog"><br><sub><b>Trigger preview</b> — hops, crossings and hypothetical segments; nothing is saved</sub> | <img src="docs/images/readme/tuner.webp" width="190" alt="Tuner mode in the Chromatic preset showing a needle gauge, B5 at 1000.0 Hz and +21 cents, with a Play tone button"><br><sub><b>Tuner mode</b> — needle gauge, note, frequency and cents, with instrument presets and reference-tone Play/Stop</sub> |

**Three analysis modes, one test signal.** The same built-in 1 kHz tone plus harmonics, viewed as a narrow FFT, 31 one-third-octave bands and 240 Constant-Q bands.

| Linear FFT | 1/3-octave | Constant-Q |
| :---: | :---: | :---: |
| <img src="docs/images/readme/analysis-fft.webp" width="190" alt="Linear FFT of the built-in 1 kHz test signal: sharp peaks at 1, 2 and 3 kHz with narrow waterfall lines"><br><sub><b>Linear FFT</b> — uniformly spaced bins resolve close tones and show harmonics as sharp peaks</sub> | <img src="docs/images/readme/analysis-third-octave.webp" width="190" alt="1/3-octave spectrum of the built-in 1 kHz test signal: a smooth curve across 31 bands"><br><sub><b>1/3-octave</b> — 31 standard bands make broadband noise and overall level easy to compare</sub> | <img src="docs/images/readme/analysis-constantq.webp" width="190" alt="Constant-Q spectrum of the built-in 1 kHz test signal: 240 bands showing peaks near 1, 2 and 3 kHz"><br><sub><b>Constant-Q</b> — 240 logarithmically spaced bands keep detail across the whole frequency range</sub> |

<p align="center">
  <img src="docs/images/readme/files.webp" width="220" alt="Files list with a recorded SPLG capture and its CSV">
</p>

<p align="center"><sub><b>Files</b> — replay, compare, export and integrity check</sub></p>

### Example · Separating speed-dependent noise from fixed-frequency interference

Keep the phone position and display scale fixed. Record a fan at steady speed and through shutdown. Read peak frequencies on the spectrum and inspect their trajectories on the waterfall. A decrease during deceleration suggests a possible relationship to shaft speed. For stationary lines, switch off other sources individually and repeat the measurement.

| Live analysis | Review and export |
| --- | --- |
| **Isolate a sound.** Tap a peak for its frequency, box-zoom into a narrow range or save a baseline from Settings before changing conditions. | **Check again.** Replay an SPLG capture with a different window or filter. The file keeps the mono PCM from before the app’s filters. |
| **Monitor events.** Set the waterfall span to one hour or use triggered recording to keep the sound just before and after a threshold crossing. | **Export.** Export WAV for an audio editor, CSV for trends or a session ZIP with the capture, report and selected attachments. |

### Quick start · 1 kHz signal check

1. Get the signed `SpectraLog-<version>.apk` from [Releases](https://github.com/nkh0472/SpectraLog/releases). One file covers ARM64, 32-bit ARM and x86_64. If an older debug signature blocks the upgrade, export your files before uninstalling.
2. Allow microphone access. Live analysis starts automatically. **Monitoring alone saves no recording.** On Android 13+, allow notifications to see recording status.
3. In Settings, enable **Built-in test signal (1 kHz + harmonics)**. With the default FFT, find the peak near 1 kHz and two faint lines near 2 and 3 kHz. Double-tap the spectrum to reset. Switch the test signal off and check that the display follows room sounds.
4. Leave the default save options on. Tap the red record control at the left of the main header's action row to start recording, and tap it again a few seconds later to stop. Open **Files**, select **Play** to reanalyse the SPLG and preview its matching CSV. Replay updates the analyzer without speaker output. To listen, export WAV and open it in an audio player. CSV alone carries no audio.

> **Measurement limits**　The spectrum reads digital levels in dBFS. Phone gain and noise suppression can change the result. An SPL offset cannot establish occupational exposure or regulatory compliance.

### Choose a view

| Question | Starting point |
| --- | --- |
| Can I separate two close tones? | Lengthen the FFT frame and watch for transient smearing. [Windows and resolution](docs/ALGORITHMS.md) |
| Which frequencies got louder after a speed change? | Keep position and scale fixed. Compare broad regions in 1/3 octave or use Constant-Q for finer logarithmic spacing. [Field techniques](docs/USAGE.md) |
| Why do peak, RMS and loudness disagree? | Inspect the waveform on the scope and watch loudness accumulate. [Experiments and standards](https://github.com/nkh0472/SpectraLog/blob/main/docs/VALIDATION.md) |
| Why did the CSV miss a short chirp? | Its spectral columns sample individual frames. Keep SPLG for replay. [Files and timestamps](docs/FORMAT.md) |
| Can I tune a single instrument? | Enable the optional tuner readout, or open tuner mode for a simplified pitch-only screen with a needle gauge, note, frequency, cents, Chromatic mode and guitar, bass, ukulele, violin, viola and cello presets, a reference tone, and confidence controls. [Field guide](docs/USAGE.md) |

<details>
<summary>Full feature list</summary>

#### Spectrum and waterfall

- Three analysis modes: linear **FFT** magnitude spectrum, **1/3-octave** band levels, and **Constant-Q** (24 bands per octave).
- 9 FFT window functions, adjustable FFT size and transform interval, optional DC removal, peak markers, harmonic markers, max-hold trace, and log or linear frequency axis.
- Optional analyzer-level spectrum power averaging (sliding window or time-based exponential) applied before display, peak detection and CSV statistics, plus a display-only moving-average smoothing that never affects recorded audio or measurements.
- Waterfall with an adjustable history from **5 seconds to 1 hour**, 7 color palettes, and light/dark themes.
- Tap a frequency to inspect its level; two-finger gestures lock to the frequency or dB axis while zooming and panning, and double-tap resets the view. Optional automatic dB range (30–120 dB span, bottom never lower than −120 dBFS) follows a short rolling history of the visible noise floor and strongest peak so brief spikes or quiet gaps do not jump the scale, while manual control still takes precedence. Use the translucent box-select button at the top right to drag out a frequency range and zoom it into view; the divider shows the strongest visible peak's frequency above and its level below, and the status table lists additional peaks relative to it. A beta snap moves inspection to a nearby recent peak; display smoothing and beta snap are on by default (existing installs migrate once).
- Max hold can optionally decay at a configurable rate. Tap or drag the waterfall to move the inspected frequency, marked by two thin flanking lines and a small top handle so the middle stays visible; optional dashed peak/harmonic guides appear there (hidden while interacting), and spectrum peak/harmonic markers pause during waterfall interaction.
- **Long-press the spectrum** to copy the current inspection reading or choose among up to four readings from one frame (cursor or nearest interpolated peak, absolute or baseline difference); without a valid current session frame the action is refused, and it includes the frequency, level, unit and analysis mode only. Baseline actions are in Settings → Transform.
- **Band power** appears as a compact floating button over the spectrum only while a valid frequency range is selected. It integrates the FFT range after you confirm the selected range, effective bin-cell edges and included bin count, then shows the RMS-equivalent level in dBFS. Only interior bins are used; empty ranges, band frames, unsupported edges and stale or unprovenanced frames are rejected with an explanation. It is read-only and hidden without a valid selection.
- Save a **baseline** from Settings → Transform → **Baseline** to show current − baseline; a short hint under the button explains its purpose.

#### Levels, loudness and filters

- The collapsible status window floats semi-transparently over the waterfall and shows RMS and peak level (dBFS), loudness measured either as **LUFS** (ITU-R BS.1770-4) or unweighted **RMS**, and **true peak** (dBTP, 4× oversampling); loudness and true peak use the unfiltered input before the analysis filter. While live monitoring it keeps the main signals and hides Slot/Preset and 11.7 Hz; monitoring status and output-format rows appear only while recording, and errors stay visible. A chevron in the window header collapses it to a single header bar and expands it again, with the collapsed state preserved across configuration changes; the header also carries the pause/play icon for live monitoring.
- Optional **A/C/Z frequency weighting** readings (dBFS, not dB SPL) and a **tuner** readout (YIN pitch, note and cents, with explicit low-confidence/not-applicable states; its confidence calculation is off by default and controlled by Settings → Display → Tuner readout confidence).
- Independent **tuner mode**: a simplified screen with a needle gauge (±50 cents, ±5-cent in-tune zone), note/frequency/target/cents/clarity/level readouts, Chromatic and guitar, bass, ukulele, violin, viola and cello presets with Auto or manual open-string targets, a reference-tone Play/Stop tone control, and its own lightweight pitch-only analysis (low-pass filter, decimation to 8–16 kHz, ~8 Hz detection; confidence is always computed in tuner mode), without enabling the normal spectrum/waterfall analysis and without recording SPLG/CSV.
- An optional approximate **dB SPL offset** display (uncalibrated, −200 to +200 dB, clearly labelled); captured audio and dBFS readouts are unchanged.
- Optional **oscilloscope mode**: an 8×4 gridded time-domain view with adjustable time/div and vertical range, edge trigger (level and rising/falling slope), run/hold, draggable A/B time cursors (ΔT and 1/ΔT), and Vpp/RMS/frequency readouts. It is for audio frequencies only (microphone/analysis input, no voltage probes or RF).
- Optional analysis-only filter chain (DC blocker, high-pass, low-pass, speech band, notch and mains-hum presets); your capture and the loudness/true-peak measurements are never filtered.
- Noise-floor estimate and per-second statistics written to a CSV file.

#### Capturing and replaying

- Live microphone analysis starts automatically on launch once the microphone permission is granted; monitoring needs no files.
- The record control at the left of the main header's action row shows a hollow red circle with **Not recorded** while idle; while recording it shows a 1 Hz blinking red dot and elapsed time. Tapping it starts or stops a capture while live analysis continues. Saving the SPLG capture (for replay) and the CSV statistics file are independent options in Settings.
- Captures use **SPLG**, an append-only, prefix-recoverable container with CRC32 checks; choose raw PCM16 or lossless Deflate encoding (default: **Deflate**).
- Capture keeps running with the screen off through a foreground service.
- **Record-only** mode (used while recording) skips the spectrum, waterfall and scope to save battery while still writing the SPLG capture and one CSV statistics row per second; live monitoring still shows the spectrum.
- Optional **triggered recording** opens a separate SPLG file per event using a configurable RMS threshold with pre-roll and post-roll. Raw PCM is unchanged and the per-second CSV is disabled in this mode. A monitoring-only 10-second **preview** counts raw hops at or above the threshold, shows the background range and estimates pre/post-roll segments without creating files or changing settings. While trigger saving is enabled in normal monitoring, a compact **Preview trigger** floating button appears at the lower-left of the spectrum; it is hidden when triggering is off, in tuner mode, during blackout or recording, and in replay.
- Optional **segmented recording** rotates normal captures by duration or size and can keep only the newest N segments (SPLG plus matching CSV), never deleting the active segment.
- Recording settings show a storage reference: mono PCM16 payload in decimal MB per ten minutes and per hour, destination free space for the actual capture volume (or internal fallback), and notes for Deflate, triggered/CSV-only/no-output, retention and MiB size-limit overshoot; the estimate is informational and never triggers deletion.
- **Black screen** button hides the display and system bars while recording continues; a tap wakes it (the first use per device may show the one-time full-screen confirmation).
- **Files** screen: import audio with the system file picker, play a file through the analyzer, preview CSV statistics, export captures (SPLG and WAV), export extended statistics CSV, create a session ZIP (SPLG, sidecar CSVs and optional screenshots, with an on-device Markdown report), and export or delete CSV statistics.
- File imports and exports are staged and verified before they count as complete: cancellation and storage/access/provider/format failures are reported separately with retry guidance, original captures are not overwritten, and only temporary files created by the current attempt are cleaned up.
- SPLG captures carry optional analysis metadata (actual mode, effective hop, applicable FFT/filter/averaging settings and the microphone-correction digest); **Compare analysis** in Files shows recorded versus current settings read-only and marks unknown or not-applicable fields.
- **Integrity check** in Files verifies a closed SPLG on demand (sequential background scan) and reports whether it is complete, has a verified prefix, has no usable audio, or could not be read; it never modifies the file.
- When an **Integrity check** finds a verified prefix, **Save recovered copy** writes a strictly validated copy under a new name, explaining what was retained or discarded; the original and its CSV stay unchanged.
- Large capture folders load off the main thread; the Files list recycles rows and binds every action to the current file identity rather than a list position.
- Replay **SPLG**, **WAV / RF64**, and **MP3 / M4A / AAC / FLAC** decoded by the platform media decoders. Decoded replays are cached and reused.
- File-analysis replay can be paused at the next hop boundary and resumed without a catch-up burst: the last displayed spectrum, cursor and file-relative sample time stay on screen, and stopping, switching source or leaving the screen releases a paused worker.
- The **Pause monitoring** pause/play icon in the floating stats window header stops live capture and freezes the display during live monitoring; tap the play icon again to resume. Its paused state is kept across recording, replay, tuner and black screen and restored when live monitoring returns.

- The compact **≡** button in the main header's actions row — after the record control and before Settings, Files and Tuner — opens **Quick parameters** without leaving the main screen: change analysis mode, FFT size, window and interval from the same choices as Settings, in both Simple and Professional modes. The header keeps the title and actions on one row only when their measured widths fit; otherwise the title stays on one line in its own row and the action row spans the width and scrolls horizontally, so **≡** stays next to the other actions. All header actions and the record control use the same compact text size and visual height, with 48 dp touch targets. The values are disabled during recording or file replay and explain the block; changes apply immediately and restart live capture when needed. When only FFT size, window or interval changes and the analysis mode and frequency range stay unchanged, the current frequency range/zoom/pan, manual or automatic dB range and waterfall history are retained; auto-range keeps its displayed range until five fresh frames arrive and an interval change rebases waterfall history timing.

#### Settings and performance

- Settings opens in **Simple** mode by default with collapsible sections and short hints; **Professional** shows every control. The available options include analysis mode, FFT size and window, spectrum averaging, display range, A/C/Z weighting, tuner readout, tuner readout confidence, tuner preset and target, approximate SPL offset, loudness meter (off by default), oscilloscope, triggered and segmented recording, microphone correction CSV, waterfall height and time span, palettes, keep-screen-on, record-only, capture encoding, replay cache size and display language; the **Tuner mode** button is on the main toolbar, and Save CSV statistics remains on by default. A short "?" popup describes each control; the Language section shows its hint inline. **Learning center** in Settings → About opens an offline library of the bundled project documents (README, USAGE, ALGORITHMS, ARCHITECTURE, FORMAT, VALIDATION, DEVELOPMENT, TODO and the LICENSE/NOTICE files), with a contents list and anchors, internal and external links, and images; each "?" popup keeps its brief hint and adds **Learn more** to jump to the matching chapter. A **Replay first-run tour** action at the top of Settings replays the five-step walkthrough on demand.
- Configuration slots in Settings save and restore named setups of the complete analysis/display/recording/calibration configuration; the status table shows the active slot and unsaved changes outside live monitoring, applying restarts capture when required, and switching is blocked during recording or file replay. The section also shows a **Save as new slot…** action. **Restore defaults** asks for confirmation, is blocked during recording or file replay, and otherwise resets the configuration and clears the active slot.
- Calibration wizards in Settings guide frequency-response CSV import (format example, validation, parsed-point and curve preview, SHA-256), guided frequency-response measurement with an external calibrated microphone (per-band reference readings or a reference CSV, built-in tones, level/headroom/noise/stability checks, measured-response and correction preview, confirmation before applying), and SPL-offset measurement against a calibrator or external meter (steady-signal checks, measured level, computed offset, confirmation); manual fields and CSV import remain available. The guided measurement uses the phone's single mono input and the external microphone as the reference, so it measures relative response across 1/3-octave bands rather than absolute sensitivity; use the SPL offset for absolute level.
- A skippable five-step **first-run tour** (replayable from **Replay first-run tour** at the top of Settings) introduces spectrum gestures, the waterfall/oscilloscope and the recording control in the main header, the **Device check**, guided frequency-response calibration, and Simple/Professional settings. Closing or skipping marks it as seen; existing installs that already saw the earlier gesture or capability prompt do not get a second tour automatically. The calibration step stops plain live monitoring before opening the wizard; recording and file replay remain guarded. The **Device check** opened from the tour or its Settings entry tests microphone permission, each offered audio-source preset and sample rate (8, 16, 44.1, 48 and 96 kHz) with real `AudioRecord` initialization, native PFFFT, storage and free space, notifications, screen wake and display refresh; each row shows status, evidence and next action and never changes settings or records audio.
- **Input device** appears in Professional settings when Android reports multiple input routes, and **Input channel** appears when the selected or reported route supports stereo capture or a non-mono channel is saved: choose an input route and Mono, Left or Right. Android does not expose individual built-in microphones to apps; the selected route is a request the system may override, Left/Right select logical stereo channels, and capture status and SPLG metadata report the requested and initialized route/channel or fallback (with a note when a saved channel is unavailable).
- Previews in Settings for the window shape (with coherent gain and ENBW) and each color palette.
- A real-time overload warning appears if analysis cannot keep up, with an evidence-based recommendation; a built-in benchmark measures analysis cost for representative configurations, and **Check live display** in Settings → Device check returns to the analyzer and measures the running session's hop, delivery and draw timing without starting capture; a compact status over the spectrum can be tapped to cancel a running check; a second check after changing one option compares the two results and can restore the previous value after confirmation.
- Gesture-only actions have focusable keyboard and TalkBack alternatives with 48 dp targets for primary gestures and selection controls, custom actions, state descriptions and spoken units; compact secondary toolbar, spectrum-overlay and Files buttons are intentionally denser; state is shown by text or a mark, not colour alone.
- Native PFFFT FFT with a JVM fallback. Interface in English plus 9 translations: Simplified and Traditional Chinese, Japanese, Korean, Spanish, French, German, Russian and Brazilian Portuguese. Settings also has an in-app language selector (System default plus ten explicit languages) that works on Android 8+ and stays in sync with the system picker on Android 13+.

</details>

### Permissions and storage

The app requests no `INTERNET` permission and has no accounts, ads or telemetry. A foreground service and wake lock support screen-off capture. Android’s file picker handles imports and exports. A cloud provider you choose may transfer data. Uninstalling can remove app-specific files, so export important recordings and verify the exported copies first.

[Build and test](https://github.com/nkh0472/SpectraLog/blob/main/docs/DEVELOPMENT.md)　·　[Architecture](docs/ARCHITECTURE.md)　·　[Roadmap](https://github.com/nkh0472/SpectraLog/blob/main/docs/TODO.md)　·　[Report an issue](https://github.com/nkh0472/SpectraLog/issues)

© 2026 nkh0472 · [MIT + NO CLAUDE (MITNC-1.0)](LICENSE) · [Third-party notices](NOTICE)
