# SpectraLog Practical Usage Guide

English | [简体中文](zh-CN/USAGE.md)

[Recording](#1-before-recording) · [Troubleshooting](#2-troubleshooting-by-observation) · [Settings](#6-recommended-starting-settings) · [Workflows](#7-step-by-step-workflows) · [Interpretation](#8-interpretation-pitfalls)

SpectraLog analyses audio from the phone's microphone, a built-in test signal or an imported
recording. This guide shows which mode to use for a measurement goal, sensible starting
settings, step-by-step workflows for the main tasks, and the pitfalls that change how the
numbers should be read. Definitions and implementation details are in
[ALGORITHMS.md](ALGORITHMS.md) and [FORMAT.md](FORMAT.md).

## 1. Before recording

| Output required | Settings and consequences |
| --- | --- |
| Replay and trends | Enable SPLG and CSV, disable triggered recording. Use ordinary display mode for band statistics. A short event may fall between CSV spectrum samples. |
| Audio around a threshold crossing | Enable SPLG and triggered recording. Measure the quiet and active **unfiltered hop RMS** first with filters off. Place the threshold between them and test one event. No crossing can mean no file. CSV and ordinary segment rotation are inactive. |
| Long continuous monitoring with saved audio | Use SPLG and record-only. With CSV enabled, spectral columns use a sparse FFT even if a band mode was selected. For comparable band trends leave record-only off. |

At 48 kHz, mono PCM16 requires 96,000 bytes/s or 345.6 MB/h before headers. Eight hours is 2.765 GB of payload. Deflate size depends on the signal and can increase slightly. Allow space for the active file, temporary copies, exports and system needs. With 10-minute segments and a retention count of 6, opening segment 7 removes segment 1 and its matching CSV. Only five **complete** segments plus the active one may remain. Use zero retention count to disable this deletion.

## 2. Troubleshooting by observation

| Observation | Check in order |
| --- | --- |
| Mic trace becomes flat | Check permission, system microphone switch, selected input and competing capture apps. [Android may deliver silence](https://developer.android.com/guide/topics/media/sharing-audio-input). Try the built-in signal, then switch back. A successful digital test isolates only the downstream path. |
| Spectrum changes after zoom | Double-tap to reset and resume automatic range after manual dB adjustment. For comparisons fix the scale and wait for fresh waterfall rows after a frequency-axis change. Read values from the current spectrum. |
| Display lags | Save a short baseline clip. Disable scope and difference overlays one at a time. Increase the transform interval within the frame duration. Export WAV and check audio continuity in a player. Record-only changes CSV sampling. |
| Export cannot be opened | Keep the original. Try a local destination, check available space and reopen the copy. Confirm RF64 support for large exports. Compare duration and check both ends in a WAV player before deleting the source. |

For expected levels and controlled comparisons see [Measurement checks](https://github.com/nkh0472/SpectraLog/blob/main/docs/VALIDATION.md).

## 3. Interpreting the current benchmark

The settings test runs eight fixed synthetic workloads at the selected sample rate. Match mode, FFT size and interval before comparing rows. Your complete configuration may have no matching row. A 6% result at a 25 ms effective interval means the measured work averaged about 1.5 ms per hop. It does not establish total CPU usage or predict the number of frames drawn.

| Observation | Interpretation and next step |
| --- | --- |
| 25 ms interval, about 40 updates/s | With no hop cap this is the full analysis rate, even on a 120 Hz display. Keep the interval unless you need closer time sampling. |
| Low synthetic cost but irregular animation | Compare the same test signal with the scope off and on. Keep the FFT unchanged. The current FPS value counts main-thread callbacks. Several can lead to a single redraw. |
| High live load only during recording | Compare a short saved trial with monitoring under identical conditions. Live timing includes synchronous block writes (periodic fsync runs on the writer's own thread). Check storage and rotation before reducing resolution. |
| High FFT cost even without recording | Try 25 → 30 ms if this increases the effective hop. At 48 kHz and 4096 samples, bin spacing stays 11.72 Hz while nominal update rate drops from 40 to 33.3/s. A shorter FFT changes resolution. |

The status table normally refreshes at most about five times per second during continuous analysis. Readout cadence alone cannot establish animation or capture performance. **Check live display** in Settings → Device check returns to the analyzer and measures the running session without starting capture; a compact tappable status over the spectrum cancels a running check; after changing one option, a later check compares the two results and can restore the previous value after confirmation. See the [current performance check](https://github.com/nkh0472/SpectraLog/blob/main/docs/TODO.md#5-current-settings-performance-check).

## 4. Scope, safety and accuracy

- SpectraLog uses the **Android microphone input only** (or a local file during replay). It has
  no connection for voltage probes, RF antennas or a direct calibrated measurement-microphone
  input; a calibrated external microphone can be placed beside the phone as the acoustic
  reference in the guided frequency-response wizard, and the app is not a sound level meter.
- **dBFS, not dB SPL.** Levels are referenced to digital full scale. Microphone sensitivity,
  phone gain and audio-source processing are unknown and vary by device and run, so a reading in
  dBFS is not an absolute sound pressure level.
- **The approximate dB SPL readout is not a calibration.** It adds a user-entered offset to the
  dBFS display. It is useful once an external reference has been used at one setup, but it does
  not make the phone a measurement-grade meter.
- **Devices and microphones vary.** Phone microphones are not flat, roll off at low and/or high
  frequencies, and their own noise sets the quietest detectable signal. Audio sources such as
  `DEFAULT`, `VOICE_COMMUNICATION` and `CAMCORDER` may apply AGC, noise suppression or
  filtering before the app sees the audio. Prefer the `Source` setting that gives the most
  consistent results on your device (often `UNPROCESSED`), and keep it fixed between runs.
- **No compliance claims.** SpectraLog is for monitoring, education, comparison and
  troubleshooting. Do not use it for legal, occupational-health or product-compliance
  measurements. Use a calibrated sound level meter and a calibrated measurement microphone
  with a known response for those decisions.

| What the app can do | What it cannot do |
|---|---|
| Compare relative levels, spectral shape and changes over time on the same device, source and settings | Report absolute dB SPL without an external reference and microphone calibration |
| Show approximate tone frequencies and dBFS levels, harmonics, hum and broadband noise | Serve as a certified or measurement-grade sound level meter |
| Meter LUFS-style loudness, true peak and A/C/Z-weighted levels of the digital signal | Certify compliance, NR/NC ratings or microphone sensitivity |
| Record unfiltered mono PCM16 audio (optionally losslessly compressed) and replay it through the same analysis | Measure voltage, RF or multichannel audio (imports and replay are downmixed to mono) |
| Show a time-domain waveform and an approximate monophonic pitch | Produce a calibrated microphone frequency-response curve without a known reference source |

All analysis and files stay on the device. The app has no network permission. Recording starts
only when you tap the red record control; monitoring does not write files.

## 5. Quick selection: goal → analysis, display, recording

Start from the defaults (48 kHz, FFT, 4096, von Hann, 25 ms, automatic dB range) and change one
thing at a time. Items marked **†** are **not exposed in the app UI** or CSV; the matching code
exists only in the DSP core.

| Measurement goal | Recommended analysis mode / display | Recording |
|---|---|---|
| Identify tonal components and harmonics | FFT, 4096–16384, von Hann (Flat top when levels matter); log frequency axis; Peak markers 6–8; Harmonic markers on; Max hold off, or on briefly while hunting spurs | Save SPLG capture for replay with other settings; CSV optional |
| Compare broadband noise | 1/3-octave (or FFT 4096–8192 for a detailed shape); log axis; Max hold off; the same fixed dB range for every run; Power average 8–16 or Exponential 500–1000 ms | Save SPLG capture and CSV for every run with identical settings |
| Low-frequency tonal analysis (hum, rumble) | FFT, 8 or 16 kHz, 8192–16384, von Hann; log axis; Peak and Harmonic markers; filter None first | Save SPLG capture; CSV optional |
| Transient / impact / event finding | FFT 1024–2048, von Hann (Rectangular for sharp timing), 10–15 ms, averaging Off, Max hold on, waterfall 5–15 s | Triggered recording (RMS threshold) or a normal capture followed by replay |
| Long-term recordings | FFT 4096, von Hann, 100 ms, 48 kHz (16 kHz for hum/rumble); Max hold off; fixed range | Record-only mode, SPLG + CSV, Deflate, segmentation by duration or size with retention |
| Before/after changes (baseline) | FFT 4096–8192, von Hann; Power average 8 or Exponential 500 ms; fixed dB range; Max hold off | Save SPLG captures of both states; the baseline itself is an in-memory overlay |
| Modulation / periodic envelope analysis | **† Not available in the app UI.** The core has an envelope-spectrum analyser, but the app draws no envelope trace and writes none to CSV. The oscilloscope shows the envelope in the time domain; the waterfall shows periodic bands | Record SPLG capture; export WAV and use other software for a quantitative modulation spectrum |
| Check device/microphone response with a test signal | FFT 4096 (8192 for detail), von Hann for frequency or Flat top for accurate level. The **Built-in test signal** (fixed 1 kHz + harmonics + low noise) verifies the analysis chain, not the microphone. For the microphone, use an external known source; **Frequency response wizard** measures relative response per 1/3-octave band against per-band reference readings or a reference CSV with a calibrated external microphone beside the phone. It is not a sweep or transfer-function mode | Save SPLG captures of each test; apply a known curve with Microphone correction for display and statistics |
| Speech/music loudness and true peak | Enable **Loudness meter**, choose LUFS or RMS. True peak is shown with the loudness meter. Both use the unfiltered input, so FFT display settings do not change them | Save SPLG capture (unfiltered audio); CSV does not contain loudness or true peak |
| Waveform / oscilloscope inspection | Enable **Oscilloscope strip**; Scope settings set time/div, vertical range, trigger level and rising/falling slope; Run/Hold and Cursors | Recording is unaffected; the scope uses the filtered analysis input |

## 6. Recommended starting settings

App defaults: 48 kHz, FFT mode, 4096, von Hann, 25 ms, Subtract DC on, `Source` = system default,
Signal filter None, Spectrum averaging Off, Logarithmic frequency axis on, Auto dB range on,
Max hold trace on, Peak markers on, 6 peaks, Harmonic markers off, Loudness meter off (LUFS when enabled),
Weighting off, SPL offset off, Microphone correction off, Display smoothing on,
Theme Follow system, Peak tracking off, Tracking harmonics off, Beta snap-to-peak on, waterfall 45 % high over 30 s, codec
Deflate, Save SPLG + Save CSV on, Triggered recording off, segmentation off, Extended statistics
export off, Record-only off.

Settings that affect the audio worker (audio input, FFT/transform, filter, spectrum averaging,
record-only, trigger, segmentation settings and microphone correction) apply when the worker
restarts, which also restarts an active capture. Set them **before** you start recording.
Display-only settings (dB range, axis, palettes, theme, markers, max hold, scope, weighting, SPL offset)
apply immediately. "Save SPLG capture" and "Save CSV statistics" apply to the next recording.

**Configuration slots.** Settings can save the current setup as a named local slot and later apply, rename or delete slots (with confirmation). A slot stores the full analysis, display, recording, triggering and calibration configuration (including the microphone-correction curve), but not baselines, the active session, file list, replay position, capture files, the theme or the two UI-only peak-tracking switches. The active slot name and an unsaved-changes marker appear in Settings and, outside live monitoring, in the status table. Applying while monitoring restarts capture if any worker setting changed; applying is blocked while recording or file replay is active. The section always shows the **Save as new slot…** action, and applying a calibration wizard immediately refreshes its visible controls. **Restore defaults** asks for confirmation, is blocked while recording or file replay is active, and otherwise resets the configuration to the app defaults and clears the active slot.

**First-run tour.** On first launch the app runs the Device check automatically before the tour and shows a compact summary dialog with counts of supported, unsupported and other results instead of a full-screen page; **Continue** starts the tour and **Details** opens the full Device check. The tour opens on a mode page whose single row of **Simple** and **Professional** cards only records the choice; **Next** advances the tour and, in Professional mode, opens the detailed Device check. Simple mode (the default) shows four steps — mode, spectrum gestures, waterfall/oscilloscope and the recording control, and tools overview — and omits microphone calibration; Professional mode shows five steps and adds the guided frequency-response calibration wizard. The tour ends there, so the mode page is not repeated. The last page shows only **Finish** (no Skip), earlier pages can still be skipped, and closing, finishing or skipping marks the tour as seen; **Replay first-run tour** directly under About at the top of Settings replays it on demand. The tour waits while the tuner, full-screen blackout, another dialog or a permission request is active. The calibration step stops plain live monitoring before opening the wizard; recording and file replay remain guarded.

**Device check.** The check runs automatically before the first-run tour and on demand from Settings (Professional mode). It tests microphone permission, each offered audio-source preset and sample rate (8, 16, 44.1, 48 and 96 kHz) with real `AudioRecord` initialization, every reported input device route (1.5 s timeout per route), native PFFFT availability, the storage destination and free space, notification permission, screen wake and display refresh information. The page also hosts the performance benchmark and a **Max frame rate** slider: the first 75 % of the slider maps linearly from 15 fps to the device maximum, the last 25 % is unlimited (the default), and the cap limits how often the main screen redraws. Unsupported and denied rows are listed first; supported rows are shown in green and unsupported rows in red, and every row shows status, evidence and a next action. Audio-source presets and input devices that fail or time out are disabled automatically: a saved input falls back to System default, and the Settings pickers hide disabled entries with a note, while the results remain visible for review. It links to validation guidance, can be re-run or retried, and never starts recording or creates capture files.

**App language.** Settings → Language selects **System default** or one of ten explicit languages (English, Deutsch, Español, Français, 日本語, 한국어, Português (Brasil), Русский, 简体中文, 繁體中文). The change applies immediately to the whole UI and dialogs; on Android 13+ it stays in sync with the system per-app language picker, and on Android 8–12 the choice is stored in the app. **System default** follows the device language.

**Theme.** Settings → Theme selects **Follow system**, **Light**, **Dark** or **Black (pure black)**. Follow system (the default) switches with the system night mode; the other choices force the palette regardless of the system setting. Black uses pure-black backgrounds with the same accent colours. The change applies to the whole app at once (the current screen is recreated), and is stored in the app independently of configuration slots.

**Settings modes.** **Professional** mode is off by default, so Settings opens with the **Simple** interface and its display and common analysis controls; turning Professional on adds input source, input device and channel, sample rate, test signal, DC removal, filters, spectrum averaging, baselines, triggered/segmented recording, record-only, capture encoding, replay cache, and the Device check with its benchmark and max frame rate. The **About SpectraLog v…** button with the current version sits at the very top of Settings, with **Replay first-run tour** directly under it; the tuner's show-readout and confidence switches live in the tuner panel, the oscilloscope is toggled from Tools, and the baseline action lives in Quick parameters. Analysis-mode-specific controls are hidden when they do not apply: FFT size, window and Subtract DC appear only in FFT mode, and **Bins per octave** and **A4 reference frequency (Hz)** only in Constant-Q mode. Switch Professional on or off at the top of Settings; the choice is remembered. Sections fold to keep the page short, and each short **?** hint describes its control; the Language section shows its hint inline.

**Learning centre.** Tools → Learning centre opens an offline library of five bundled project documents: README, USAGE, ALGORITHMS, ARCHITECTURE and FORMAT (plus the `LICENSE`/`NOTICE` files). The library also has an **Online repository** card that opens the repository in the browser, where VALIDATION, DEVELOPMENT and TODO remain available. The library lists each bundled document with a localized title and description; the reader renders headings, paragraphs, bullet and numbered lists, tables, fenced code blocks, blockquotes, horizontal rules, images and links. The **Contents** button lists the current document's headings and jumps to the chosen anchor; Back returns to the previous document, and each document keeps its scroll position. Document links, anchors, images and the `LICENSE`/`NOTICE` files open inside the app; the About dialog's **License** and **Third-party notices** buttons open these files in the same in-app reader without the Contents list, and Back closes the reader. `http`/`https` links open in the system browser; unresolved links show a short notice. The library shows the Chinese documents when the app language is 简体中文 or 繁體中文 and the English documents otherwise, falling back to English when a localized file is missing; a link to a named file opens that file's language copy. Tables of up to three columns display as equal-width cells in a rounded card that keeps every cell in a row the same height; wider tables become label/value lines. The **?** short help dialogs keep their brief hint and add **Learn more**, which opens the matching chapter for that control, falling back to the top of this Usage guide when no specific chapter is mapped. Reading the bundled documents works offline and uses no network permission; the online repository card opens the browser.

### 6.1 Analysis and display

| Scenario | Analysis mode, FFT size, window | Sample rate, interval, averaging | dB range and display | Why |
|---|---|---|---|---|
| General / unknown noise | FFT, 4096, von Hann | 48 kHz, 25 ms, Off | Log, Auto dB range; Max hold off; Peak markers on | Default: ~11.7 Hz bins, 85 ms frames, about 40 updates/s; good balance for music, fans and general noise |
| Tones and harmonics | FFT, 8192–16384, von Hann (Flat top for levels) | 48 kHz, 25–50 ms, Off or Exponential 500 ms | Log; Peak markers 6–8; Harmonic markers on; Auto or fixed range | More bins and a narrower main lobe separate close tones; Flat top trades frequency resolution for amplitude accuracy |
| Broadband noise comparison | 1/3-octave (or FFT 4096–8192) | 48 kHz, 25–50 ms, Power average 8–16 | Log; same fixed range for every run; Max hold off | Familiar bands; averaging reduces random variance; identical settings make the dBFS numbers comparable |
| Low-frequency tonal / hum | FFT, 8192–16384, von Hann | 8 or 16 kHz, 50–100 ms, Off or Exponential 500 ms | Log; Peak and Harmonic markers; waterfall 60–300 s; filter None first | A lower sample rate gives finer Hz bins at the same FFT size; phone microphones roll off at low frequencies |
| Transients / impacts | FFT, 1024–2048, von Hann (Rectangular for sharp timing) | 48 kHz, 10–15 ms, Off | Max hold on; waterfall 5–15 s; Auto range | Short frames localise events in time; keep the event inside a frame, away from frame edges |
| Long-term unattended | FFT, 4096, von Hann | 48 kHz (16 kHz for hum), 100 ms, Off | Fixed range; Max hold off; Record-only mode on | Slower updates save battery and CPU; record-only still writes SPLG and one CSV row per second |
| Before/after (baseline) | FFT, 4096–8192, von Hann | 48 kHz, 25–50 ms, Power average 8 or Exponential 500 ms | Same fixed dB range; Max hold off | The baseline requires the same analysis settings; a fixed range keeps both traces visually comparable |
| Microphone response check | FFT, 4096–8192, von Hann (Flat top for tone level) | 48 kHz (96 kHz only if the microphone really responds above 24 kHz), 25–50 ms, Off | Log; fixed range; filter None | Known test tones need fine bins and a clean path; test-signal mode checks the chain, not the microphone |
| Speech/music loudness and true peak | Any FFT setting (metering is independent of it) | 48 kHz, 25 ms | Loudness meter on, LUFS or RMS; weighting and SPL offset separate | Integrated loudness needs a program; filter, mic correction, weighting and SPL offset do not change computed loudness or true peak, though SPL offset shifts the loudness meter's dBFS-referenced readouts |
| Oscilloscope | Any FFT setting | 48 kHz; scope defaults 2 ms/div, Auto range, trigger 0, rising slope | Signal filter None for the raw shape | 8×4 grid with edge trigger; with no trigger crossing the latest captured window is shown |
| Modulation / envelope | **† Not available in the UI (core only)** | — | Use the oscilloscope for a qualitative envelope and the waterfall for periodic bands | There is no envelope-spectrum trace or envelope CSV in the app |

FFT size sets the bin width (`sample rate / FFT size`) and the time covered by one frame
(`FFT size / sample rate`). At 48 kHz:

| FFT size | Bin width | Frame duration | Typical use |
|---|---|---|---|
| 512 | 93.8 Hz | 10.7 ms | Very short events, rough overview |
| 1024 | 46.9 Hz | 21.3 ms | Transients, timing |
| 2048 | 23.4 Hz | 42.7 ms | Short events, wider bands |
| **4096** | **11.7 Hz** | **85.3 ms** | Default; general noise and music |
| 8192 | 5.86 Hz | 170.7 ms | Tones, hum harmonics, low-level detail |
| 16384 | 2.93 Hz | 341.3 ms | Close tones, weak spurs (more time smear) |
| 32768 | 1.46 Hz | 682.7 ms | Highest frequency detail; slow response and more CPU |

Window choice: **von Hann** is the general-purpose default; **Flat top** gives the most accurate
level for an isolated tone but has the widest main lobe; **Blackman–Harris** has low sidelobes
and a wider main lobe, useful for weak spurs near strong tones; **Rectangular** has the narrowest
main lobe for a given size but high leakage, so use it for timing only when the frame truly
contains the event. The Settings window preview shows each window's shape, coherent gain and
ENBW.

Averaging: **Off** shows every frame; **Power average** (2–32 frames) reduces noise fluctuation
and response time is roughly (frames − 1) × interval; **Exponential** (50–10000 ms) smooths
over time with about 63 % of a level step shown after one time constant. The analyzer-level
averaging affects the displayed spectrum, peaks, CSV and waterfall rows, not the SPLG audio.
**Smooth display curve (visual only)** is a 5-point display smoothing that does not change
peaks, inspection, CSV or waterfall. 1/3-octave and Constant-Q bands already smooth each band;
band modes ignore FFT size, window and Subtract DC, but keep interval, filter, max hold, peaks,
harmonics and waterfall. In Constant-Q mode, Professional settings add **Bins per octave**
(12, 24 or 48; default 24; Q follows from `1 / (2^(1/BPO) − 1)`) and **A4 reference frequency
(Hz)** (400–480, default 440), which only shifts the note-name ticks on the spectrum frequency
axis and never changes band centres or levels. The 1/3-octave centres and Q are fixed by
IEC 61260-1 and have no user adjustment. The spectrum frequency axis labels the current mode:
the generic frequency grid in FFT, the 31 IEC nominal centres in 1/3 octave, and C0–C11 C-note
ticks (twelve-tone equal temperament at the A4 reference) in Constant-Q. In Constant-Q a small frequency sub-label sits under each note name (for example `261.6 Hz` below 1 kHz and `1.05k` above), and labels near each other are spaced apart.
In FFT the analysis and frequency axis extend to Nyquist (`fs/2`): 24 kHz at 48 kHz, 48 kHz at 96 kHz. The CQT and 1/3-octave band centres stop at 20 kHz, so those modes show no band data above 20 kHz even though the axis defaults to `min(24 kHz, fs/2)`.

In Settings, only the control matching the averaging mode is enabled (frame count for Power average, time constant for Exponential), and the max-hold decay rate is disabled while decay is off. Display smoothing and beta snap-to-peak are on by default; existing installs migrate once.

**Input device and channel.** Android does not expose individual built-in microphones as separately selectable devices. Where the platform reports more than one input route, Professional settings offer an **Input device** list (System default plus reported routes); a route is requested for `AudioRecord`, but Android may choose another, so capture status and SPLG metadata report the requested route, the observed route and whether it was confirmed or fell back to the system default. The **Input channel** list offers Mono/Left/Right when the selected route or any reported route supports stereo capture, or when a saved non-mono channel needs a fallback note; Left and Right select logical stereo channels that are de-interleaved into the existing mono analysis and recording path, and are not selectors for physical microphones. If a preference is unavailable, capture falls back to mono and/or the system default and reports that fallback. Defaults remain System default route and Mono.

**Quick parameters on the main screen.** The compact **Quick** (快捷) button in the main actions row, after the record control and before Settings, Files and Tools, opens **Quick parameters** when the normal spectrum controls are shown. The main title bar is gone; the app title is drawn as a faint watermark at the bottom-left of the spectrum, next to the dB axis (same size as the old title), so the actions row sits at the top of the screen. The row stays a single right-aligned line when every visible action fits at the current width, font scale and locale; otherwise the actions—in the record, Quick, Settings, Files, Tools order—wrap onto a second row (at most two rows) so long localized labels stay on screen, and when even two rows are too narrow the second row keeps the remaining actions and scrolls horizontally. The record control at the start of the row is pinned to the width of its widest state label (idle, replay and elapsed time), so changing between those labels never moves the other right-aligned buttons. It is hidden in tuner mode and the record-only layout. The dialog uses compact rows (36 dp controls with 12 sp labels, smaller than the old dialog) and offers Analysis mode, FFT size, Window, Interval and **Filter** as labelled dropdown rows (the same choices as Settings, in both Simple and Professional modes), **Bins per octave** (Constant-Q only), a **Waterfall history time span** slider (5–3600 s), a **Keep screen on** switch, a **Clear max hold** button, **Peak tracking** and **Tracking harmonics** switches and a **Baseline** button that opens the save/clear menu; the dialog scrolls when needed. Rows follow the analysis mode like Settings: FFT-only rows are hidden in band modes and the bins-per-octave row appears only in Constant-Q. **Clear max hold** clears only the max-hold trace and keeps the frequency and dB view. During recording or file replay the measurement values are disabled and a message explains why, while the two UI-only tracking switches stay usable; applying a value saves it immediately, restarts live capture when required, and confirms the change. When the analysis mode and frequency range stay unchanged and only FFT size, window or interval changes, the current frequency range/zoom/pan, manual or automatic dB range and waterfall history are retained: Auto dB range keeps its current displayed range while collecting five fresh frames after an FFT-size or window change, and an interval change keeps the history rows and rebases their time buckets to the new interval. Changing only the waterfall time span keeps the history and updates the HUD History row. Changing the filter clears the waterfall history and restarts the auto dB statistics. Changing analysis mode or frequency range keeps the existing reset and clear rules. The same retention applies when those fields are changed from Settings and nothing else changes; other changes keep the existing invalidation behavior. Every value control has a label/value description and a selected state, and status changes are announced.

**Floating stats window and monitoring controls.** The status table lives in a collapsible, semi-transparent window docked over the bottom-right of the waterfall, leaving the waterfall its full height. Tapping the header or its chevron collapses the window to a compact translucent 48 dp button that hides the data rows and the pause/play control; tapping it again expands the window. A fresh install starts collapsed, and the collapsed or expanded state of the last exit is remembered across launches; the current screen state takes precedence when both exist. At the normal font size the window is 260 dp wide, expands with larger font scales and stays within the screen edges. On hosts narrower than 480 dp (for example a 420 dp freeform window) the expanded window uses compact row padding and may take up to 90 % of the remaining host height, so the default rows fit without scrolling. A width you drag is kept between 160 dp and the host width minus 16 dp; collapsing and expanding again never rewrites it. The expanded window starts with a **History** row for the waterfall time span. The header also carries the **Pause monitoring** pause/play icon during live monitoring (hidden while recording) and the magnifier selection button (hidden while the window is collapsed). The **Show advanced statistics** switch adds live Leq, crest factor (highest observed peak minus realtime Leq) and L10/L50/L90 levels over completed 1-second RMS windows; these are approximate realtime equivalents, and **—** is shown until data is available. The switch is stored independently of configuration slots and does not clear the waterfall; its **?** button explains the live metrics and the columns of the offline extended-statistics export. Drag the **◢** handle at the start of the header to resize the window (dragging left or up makes it larger); the width and expanded height are remembered across launches. Resuming after Pause monitoring, or stopping and restarting a recording with unchanged capture settings, keeps the waterfall history; a change that alters what the rows mean (analysis mode, sample rate, input, filter, averaging, DC removal, mic correction, test signal, tuner mode or replay) parks the outgoing rows and starts a fresh waterfall, and switching back to the earlier configuration restores the parked rows (up to two parked configurations are kept).

### 6.2 Recording

| Use | Recording settings | Why / notes |
|---|---|---|
| Routine capture for replay | Save SPLG capture on; Save CSV statistics on; Capture encoding Deflate (or PCM 16-bit raw) | Deflate is lossless and smaller; raw is simplest to read. SPLG is mono PCM16 and replay uses the file's sample rate |
| Event capture | Triggered recording on; Save SPLG capture on; Trigger threshold −30 dBFS as a start (set it a few dB above background RMS with filters disabled); Pre-roll 5 s; Post-roll 5 s | A new `trigger-*.splg` opens only at the threshold and includes pre/post-roll; per-second CSV is disabled in triggered mode |
| Long unattended | Record-only mode on (applies while recording); Save SPLG + CSV on; Deflate; Segment duration 600–3600 s and/or Segment size 512–2048 MB; Segments to keep 8–24 | Rotation bounds each file; retention deletes the oldest completed segment and its CSV; 0 disables a limit |
| Storage-limited | Deflate; Set a Segment duration/size and retention > 0; Extended statistics export off; CSV off if not needed | Deflate shrinks PCM; one CSV row per second is small but is extra data |
| Extended statistics | Extended statistics export on (adds a Files action) | Nothing runs in the background; analysis runs only when you export and uses the current FFT size/window/DC removal and mic correction |
| Baseline comparison | Save SPLG + CSV on for both states | The baseline overlay is not written to files; captures let you revisit the comparison with other settings |

dB range: Auto dB range follows the visible noise floor and strongest peak (30–120 dB span, bottom never below −120 dBFS). Each frame's floor is the p20 of finite in-window bins, ignores bins resting on the analyzer's −135 dB clamp, and is smoothed by the lower median of the last five frames, so a single noisy frame does not jump the scale. The bottom is the 90th percentile of those floor samples over the first 10 seconds and then locks, so the colour scale stays steady while the strongest bin keeps 6 dB of headroom. While the frequency range stays unchanged, the fitted top never falls below the highest top already fitted; resetting the statistics or changing the frequency range restarts the 10-second floor estimate and clears this high-water mark. During the first 10 seconds after the statistics start or reset, each automatic fit moves the displayed top and bottom toward the fitted target by at most 2 dB per update and ignores changes of 1 dB or less, so the scale settles smoothly; after that window the target is applied directly. While this damping is still moving the range, a grey **Auto range adjusting…** hint appears under the spectrum (hidden in tuner mode, during black screen, while paused or with auto range off). Starting or stopping a recording, or resuming after Pause monitoring, with unchanged capture settings keeps the displayed range and its damping progress untouched; a settings change that starts a new waterfall history restarts the range estimate and damping.
Changing the frequency range clears the statistics. A vertical two-finger pinch suspends automatic tracking, and a
double-tap resets the view and re-enables it. For comparisons, turn Auto off (defaults to
0 to −120 dBFS) and use the same top and bottom for every run.

Filters: leave **Signal filter** at None for measurements. Besides the read-only presets, **Custom**
offers one editable biquad section: choose low-pass, high-pass, band-pass or notch, set frequency
(20 Hz to 0.45× the sample rate) and Q (0.1–30), and preview the magnitude response in Settings.
A filter runs before the FFT, bands, level statistics, peaks, waterfall and scope, but not on the
SPLG capture, loudness or true peak. Notches and band filters ring, shift phase and hide real
content at their centre frequency. Use them only to see something else, and compare against None
before drawing conclusions.

## 7. Step-by-step workflows

### 7.1 (a) Basic live spectrum, peaks and harmonics

1. Open SpectraLog and grant the microphone permission; on Android 13+ allow notifications so the
   recording notification can be shown. Live analysis starts automatically. The red record control at the left of the main header's action row
   is only needed to save files.
2. Settings → Audio input: choose `Source`. Prefer the source that behaves consistently on your
   device (often `UNPROCESSED`); avoid `VOICE_COMMUNICATION` or `CAMCORDER` for measurement
   unless you have checked them. Turn **Built-in test signal** off when measuring real audio.
   If Professional settings show **Input device** or **Input channel**, select those as well; see 6.1 for what Android can and cannot expose.
3. Settings → Transform: Analysis mode FFT, FFT size 4096, Window function von Hann, Transform
   interval 25 ms, Subtract DC on, Signal filter None, Spectrum averaging Off (or Exponential
   500 ms).
4. Settings → Display: Logarithmic frequency axis on, Auto dB range on, Max hold trace off
   (turn it on only while hunting intermittent spurs), Peak markers on, Number of peak markers
   6–8, Harmonic markers at inspected frequency on.
5. Return to the analyzer (Back). Touch the spectrum with one finger: the status table shows the
   inspected frequency and level (`RMS … dBFS · Peak … dBFS · … Hz: … dB`) plus any loudness and
   weighting lines that are enabled. The divider shows the strongest visible peak's frequency and level on the left and the current cursor's frequency and level on the right; additional peaks are listed in the status table relative to the strongest peak. The
   magnifier button in the floating stats window header (hidden while the window is collapsed) starts box selection: drag a rectangle over frequency and dB (amplitude), or drag in the waterfall to use its history as a reference; both views share the selection. Press it again to zoom that region into the display range, and once more to cancel. After a selection, or after the first zoom after startup, a short toast reminds you that double-tap resets the range. The waterfall's left edge carries a translucent time axis labelled **Now** and **−X s**, and the spectrum's dB axis labels use the waterfall palette colors. The beta **Snap to recent peaks** option moves the one-finger
   inspection to a nearby detected peak within about 10 dp when enabled. When a current reading is shown, **long-press the spectrum** to open the **Current curves** dialog: it lists the cursor and nearest interpolated peak readings (absolute, or baseline difference when compatible) as single-choice rows from one frame, **Copy reading** copies the selected frequency, level, unit and analysis mode, and **Export** saves the displayed current and max-hold curves as a CSV file with metadata comments (including the export time and a human-readable wall-clock `# frame_time:`) and the columns `frequency_hz,current_db,max_hold_db`; it is refused without a valid current frame and copies no path or history. After selecting a spectrum range, a compact **Band power** floating button appears at the lower-right of the spectrum; pressing it immediately reports the chosen range, effective bin-cell edges, included bin count and the RMS-equivalent level in dBFS (no confirmation dialog); only interior bins are used, and no file, setting or recording is changed. The button is hidden when no valid selection exists.
6. Read peak markers: they mark the strongest spectrum peaks in the visible range, and their
   frequency is interpolated between bins. The level is the peak bin's dB, not corrected for
   scalloping. Switch to Flat top when the level matters more than the frequency. On a narrow
   plot fewer peaks get a text label — about one label per 110 dp of plot width, never fewer
   than the strongest two — and a thin leader line ties a label to its dot when the label
   could not sit right next to it.
7. Harmonic markers are drawn at 2×–8× the inspected frequency and are a visual aid only. To
   test a harmonic series, inspect the lowest candidate and check each marker with your own
   eyes; move the inspected frequency if the spacing does not fit. On the waterfall, a single-finger
   tap or drag moves the same inspected frequency; optional dashed peak/harmonic guides can be
   enabled in Settings → Display → Waterfall guide lines. Guides are hidden while you touch the
   waterfall, leaving two thin flanking lines around the selected frequency with a small top handle
   and the middle clear; the spectrum's peak/harmonic markers are suppressed during that interaction.
8. Two fingers on the spectrum zoom or pan the frequency axis (horizontal) or the dB axis
   (vertical). Double-tap resets both axes and clears max hold. Long-press copies the current
   reading; save or clear a baseline from **Quick parameters → Baseline** (see 7.3).
9. Turn Max hold off and wait for a fresh trace before judging the noise floor; the trace has
   been rising statistically while it was on. If you want hold peaks to fade, enable **Decay max
   hold** in Settings → Display and set a rate in dB/s; decay is display-only.
10. Check the "?" help beside any setting, and the window preview (coherent gain and ENBW), when
    you change the window or FFT size.
11. Optional **peak tracking** (Quick parameters → **Peak tracking**, off by default) follows one
    spectral peak that you select. With tracking enabled and no target, the readout shows
    "Peak tracking: tap a peak on the spectrum to select a target" — it never locks onto the
    strongest peak by itself. Tap a peak on the spectrum to select it: the tap snaps to the
    nearest significant local peak within
    ±max(5 %, 25 Hz) of the tapped frequency, otherwise the nearest bin is used. The locked peak
    is marked on the spectrum by a vertical line, dot and label; the readout shows the note,
    frequency, level and rate of change in Hz/s. With **Tracking harmonics** on, dashed markers
    show the 2×–5× harmonics. A locked peak is held for at most 12 frames or 600 ms before it is
    reported lost, and a target that leaves the visible frequency range (zoom or pan) is lost
    immediately; the readout then asks you to tap a peak again, and tracking never jumps to a
    different peak. On narrow screens the waiting and lost prompts wrap over about two lines so the whole sentence stays visible. The waterfall draws the tracked peak's history as a trail. Both switches are
    UI-only and are not stored in configuration slots or files.

### 7.2 (b) Record and export SPLG, CSV, extended statistics and session ZIP

1. Settings → Recording: enable **Save SPLG capture for replay** and/or **Save CSV statistics**
   (independent options). If both are off, starting a recording is refused with "Enable at least one
   save option in Settings before recording." Choose **Capture encoding** (Deflate default, or
   raw). Leave **Triggered recording** off for a normal capture.
2. Back in the analyzer, tap the hollow red record circle at the left of the main header's action row; it becomes a blinking
   red dot with elapsed time. Tap it again to stop. Analysis
   continues while recording; the foreground service keeps capture running with the screen off.
   **Record-only mode** hides the spectrum, waterfall and scope while recording but still writes
   the SPLG and CSV.
3. Tap the record control again to close the files. Open **Files**; its toolbar starts with a **←** back button that closes the screen. The list shows only SPLG, WAV and
   CSV files from the app's captures folder, newest first. A normal recording is
   `capture-YYYYMMDD-HHMMSS.splg` with a matching `.csv` when CSV saving is enabled. Large folders load in the background and rows are reused while scrolling; each action rechecks the current file before running.
4. On an SPLG row, **Play** sends the file to the analyzer, **Export WAV** writes a WAV, **Export SPLG**
   exports the raw container, **Export archive** creates a session ZIP, **Compare analysis**
   shows recorded versus current analysis settings with unknown or not-applicable fields in a
   read-only dialog, **Integrity check** verifies the closed SPLG sequentially in the background and reports complete, verified prefix, no usable audio or read failure, and **Delete** removes the file after confirmation. After an Integrity check finds a verified prefix, **Save recovered copy** writes a validated copy under a new name and explains what was retained or discarded; the original and its CSV are untouched. CSV rows have **Export** and **Delete**; WAV rows have **Play**,
   **Export** and **Delete**. CSV rows also have **Preview**, which opens a read-only scrollable
   dialog with the first 200 lines or about 120,000 characters (a note says when the preview is
   truncated). Exports open the system save dialog and leave the original in place. Imports and exports are staged and verified before they count as complete: cancellation or storage, access, damaged-source and provider failures are reported separately with retry guidance, and only files created by the current attempt are cleaned up.
5. **Export WAV** writes mono PCM16 from the unfiltered capture, switching to RF64 when the data
   or RIFF size exceeds the unsigned 32-bit limit. WAV has no SPLG metadata; it is not a rendering of the display.
6. The per-second CSV has the fixed header
   `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`: approximately one row per second,
   written as the recording runs. `rms_dbfs` and `peak_dbfs` are time-domain levels;
   `noise_floor_dbfs` is the 20th percentile of spectrum bins from 40 Hz to Nyquist; `peak_hz`
   and `peak_db` are the top spectrum peak. Spectrum averaging, the signal filter and Subtract
   DC (FFT only) affect these spectrum-derived columns; microphone correction shifts them when enabled. Row statistics are computed on a background thread so recording does not stall the capture loop; if that thread falls behind, new rows are dropped rather than blocking capture, while segment rotation and Stop still write and flush queued rows.
7. **Extended statistics**: first enable **Extended statistics export** in Settings → Recording.
   Then on an SPLG row press **Extended stats**, choose a destination, and the app writes
   `<stem>-extended.csv`. It has one header and one data row (`schema_version` 1): Leq,
   L10/L50/L90, crest, PSD noise floor, robust noise percentiles and MAD, `peak_confidence` and
   `harmonicity_score`. It uses the current FFT size, window, Subtract DC and mic correction;
   an invalid or truncated SPLG fails before a summary is written. Empty fields mean "not
   applicable" (for example no complete FFT frame or no confident pitch frame).
8. **Session ZIP**: on an SPLG row press **Export archive**, then **Export without screenshots**
   or **Choose screenshots…** (pick images with the system picker; at most 64 images, 64 MiB
   each and 256 MiB total), and choose the destination `<stem>-session.zip`. The archive contains
   `<stem>.splg`, a same-stem `.csv` if present, a same-stem `-extended.csv` if present,
   `<stem>-report.md` and `screenshots/`. The SPLG is verified first; a failed verification
   writes nothing. The ZIP has fixed timestamps and entry order.
9. Exported files are copies outside the app's list. Deleting a Files entry does not delete an
   export you already saved.

### 7.3 (c) Compare before/after with the baseline

1. Set up the analysis as in 6.1: for example FFT 4096–8192, von Hann, Power average 8 or
   Exponential 500 ms, Max hold off, Signal filter None, and a fixed dB range.
2. Open **Quick parameters → Baseline** and choose **Save current spectrum as baseline**
   (the same menu has **Clear baseline** and **Cancel**).
   The baseline entry left Settings → Transform and now lives in Quick parameters (see 6.1).
3. Change the condition you are testing (for example, load, location, covers or a changed
   component). Keep the analysis mode and actual sample rate unchanged, and keep the filter, effective hop, averaging and microphone correction the same. For FFT, also keep FFT size, window and Subtract DC; for band modes, keep the mode, rate and centre sequence (inactive FFT settings do not matter). Replay uses the file's actual rate.
4. The status table shows "Baseline: current − baseline shown" and the app overlays the difference
   (current minus baseline in dB) on the same axes. The current trace, max hold, peaks,
   inspection readout, CSV and captures are not modified.
5. If the analysis mode, sample rate or frequency grid changes (FFT size/window/DC removal for
   FFT; centre sequence for bands), or the filter, effective hop, averaging or microphone correction
   changes, the baseline is hidden: the status table and a one-time toast show a grid or processing reason
   until the settings match again. A frame without provenance or from an old session run is rejected.
   Restore the original settings to bring the overlay back; use **Clear baseline** to remove it.
6. The baseline lives in memory only and is lost if the process is killed. It is not saved in
   SPLG or CSV. For comparisons across sessions, record both states as SPLG and compare the CSV
   or extended statistics.

### 7.4 (d) Triggered recording with pre-roll and post-roll

**Preview the threshold before recording.** While monitoring (not recording or replaying) and with trigger saving enabled, press the compact **Preview trigger** floating button at the lower-left of the spectrum. The app collects 10 seconds of raw hops and compares each hop's unfiltered RMS dBFS with the current threshold using the same comparison as the recorder. Results report the hops observed, how many reached the threshold and their percentage, the background (below-threshold) dBFS range, whether any hop crossed, the effective hop duration and the hypothetical pre-roll/post-roll segments and audio the current settings would have included. These are hop and preview statistics, never saved events or files. Preview creates no files, changes no settings, stops automatically and is cancelled by leaving monitoring, starting recording, replaying, tuning, changing settings or activating the black screen. If background and intended event levels overlap, the result notes that a single level threshold cannot reliably separate them.

1. Settings → Recording: enable **Save SPLG capture for replay** (triggered mode refuses to run
   without it), turn **Triggered recording** on, and set **Trigger threshold (dBFS)** (default
   −30), **Pre-roll (seconds)** (default 5) and **Post-roll (seconds)** (default 5), each 0–60.
   Triggered mode ignores segmentation and retention, and disables the per-second CSV.
2. Choose the threshold from normal monitoring with Signal filter None: watch the status-table RMS and
   set the threshold a few dB above the background. Too close to the background causes frequent
   retriggering; too high misses events. The gate uses the per-hop RMS of the unfiltered PCM.
3. Tap the red record control and wait. No file is created until a hop reaches the threshold. The recording timer starts with the first triggered event.
   Detection can take up to one transform interval (hop). At the start of capture, the pre-roll
   may be shorter than configured if less audio has been buffered.
4. On a trigger the app opens `trigger-YYYYMMDD-HHMMSS.splg`, backdated by the pre-roll. It keeps
   writing while the level is at or above the threshold and closes after Post-roll seconds below
   it. A retrigger resets the post-roll countdown. There is no hysteresis.
5. Tap the record control again to finish. The trigger files appear in Files. Triggered mode runs
   only while you are recording and writes the unfiltered raw PCM.
6. The app does not use spectral-flux or crest-based event detection for this; that detector is
   core-only and not exposed in the UI.

### 7.5 (e) Rolling segments and retention

1. Settings → Recording: set **Segment duration (seconds)** (0 = off; up to 86400) and/or
   **Segment size (MB)** (0 = off; up to 65535), plus **Segments to keep** (0 = keep all; up to
   10000).
2. Start a normal recording (Triggered recording off). Rotation happens at whichever limit is
   reached first. The size check uses flushed blocks, so a segment may be slightly larger than
   the nominal size.
3. Every new segment is a separate `capture-YYYYMMDD-HHMMSS.splg` with its own CSV (if CSV saving
   is on); CSV rows are timed from that segment's start. Segment start timestamps continue the
   original capture timeline, so replaying them in order keeps the timeline.
4. When a new segment opens and Segments to keep is N > 0, the oldest completed segment's SPLG
   and its matching CSV are deleted so at most N segments (including the active one) remain. The
   active segment is never deleted. Deletion is permanent.
5. Use duration only (size 0) to split by time, or size only (duration 0) to split by size.
   Changing these settings restarts the active worker, so set them before recording.
6. Retention applies only to segments in the app's captures folder; files you exported elsewhere
   are not touched.

### 7.6 (f) Edit the microphone correction and export corrected statistics

1. Prepare a UTF-8 CSV with `frequency_hz, gain_db` (header optional), comma or semicolon
   separated. Blank lines and lines beginning with `#` are skipped; a UTF-8 BOM is allowed.
   Frequencies must be positive and strictly increasing; gains must be finite; at most 4096
   points; use a decimal dot. `gain_db` is added to the displayed level (enter +dB where the
   microphone is weak if you want a flatter result). The curve is a display/analysis aid, not a
   calibration certificate.
2. Settings → Levels & calibration → **Edit frequency response curve** opens the unified editor.
   View the curve and point list, add, edit or delete points, and import a CSV (validated as in
   step 1, 2–4096 points, frequencies from 1 to 48000 Hz and strictly increasing, finite gains,
   SHA-256 shown). The import replaces the working curve only when valid; failure shows the
   validation reason and keeps the previous curve. **Export CSV** saves the working curve;
   **Apply** enables correction and stores the curve, while **Cancel** keeps the previous curve
   and toggle state. The Microphone correction toggle enables or disables the curve; the status
   line shows "No correction curve loaded" or `<name> · <n> points · SHA-256 <prefix>`.
3. When enabled, the curve is applied after spectrum averaging to the displayed spectrum, peak
   markers/readouts and spectrum-derived statistics: the per-second CSV `noise_floor_dbfs`,
   `peak_hz` and `peak_db`, and the extended statistics PSD noise floor, robust noise floor and
   peak confidence. Raw SPLG audio, time-domain RMS/peak, loudness, true peak and A/C/Z weighting
   are not corrected.
4. For provenance, enable the curve and start the capture: when the curve is active at capture
   start, the SPLG optional metadata records `micCorrectionSha256` (lowercase SHA-256 of the
   exact CSV text). Imported WAV metadata also records the active curve. To record a different
   hash, load the new curve and start a new capture; export to WAV does not carry the metadata.
5. Export corrected statistics: enable **Extended statistics export** in Settings → Recording,
   open Files, press **Extended stats** on the SPLG and choose a destination. The export uses
   the current FFT size, window, Subtract DC and the active mic correction. FFT-derived columns
   change with the curve; Leq, L10/L50/L90, crest and harmonicity do not.
6. Keep the CSV file and note its hash if the provenance matters: the hash identifies the CSV
   text, not who produced it or whether it is correct.
7. **Frequency response wizard** in Settings → Levels & calibration measures relative response with an external calibrated microphone placed next to the phone. Confirm the equipment and placement, then enter reference dB readings one displayed band at a time with **Previous**/**Next**, or load a reference CSV that covers every band centre (values are not extrapolated). The wizard plays built-in per-band tones and records a short noise window; it checks level, clipping, headroom, SNR, stability and frame count, then shows the measured response, generated correction and CSV SHA-256. Applying enables correction with that curve after one confirmation; cancelling or leaving keeps the previous curve. The phone records one mono input, so the external microphone is the reference rather than a second app channel; the result describes relative response across the supported 1/3-octave centres (250–8000 Hz for 8, 16, 44.1 or 48 kHz; 4 kHz is rejected), not absolute sensitivity or a calibration certificate. Use the SPL offset for absolute level. The wizard asks for microphone permission and is refused while recording, playback, a test signal or tuner mode is active.

### 7.7 (g) Use the approximate dB SPL offset safely

1. Settings → Levels & calibration: turn **Approx. dB SPL (uncalibrated)** on and set **Calibration offset
   (dB)** (−200 to 200, default 0). The status table then shows an approximate SPL line with the
   offset applied to RMS, peak and inspected level. The dBFS readouts stay visible.
2. You need an external calibrated SPL reference at the same position, using the same source,
   sample rate, source selection and acoustic setup. With a steady reference signal, note the
   app's RMS in dBFS and the reference meter's dB SPL, then set offset = reference dB SPL −
   measured dBFS. Use a weighting/response that matches your reference; the app's weighting
   meter on the main screen is a separate dBFS readout and is not shifted by this offset (the
   loudness meter's weighting readout is shifted).
3. The offset changes only displayed approximate readouts. The status table's SPL line and the
   loudness meter's dBFS-referenced values (RMS, true peak, weighted Leq, L10/L50/L90, the history
   chart curves and its axis) shift by the offset. Raw dBFS, SPLG audio, CSV, computed LUFS/LU
   loudness, LRA, crest factor and all files are unchanged. When the readout is on at capture
   start, `calibration_offset_db` is saved in the optional SPLG metadata. The loudness meter's
   weighted L10/L50/L90 row is labelled **dB SPL** when an offset is shown and **dBFS** when it
   is not.
4. Re-check the offset whenever you change device, microphone, audio source, sample rate, gain
   or acoustic setup. The single offset does not correct frequency-dependent response (use
   Microphone correction for that) and is not valid across those changes.
5. Do not use the approximate readout for compliance, occupational-health or hearing-safety
   decisions. Use a calibrated sound level meter for those.
6. Alternatively, **SPL offset wizard** in the same section measures a calibrator (94 or 114 dB SPL) or external-meter reference for about 3 s, checks weighting, duration, headroom, clipping, noise and stability, shows the measured level and computed offset, and saves only after confirmation; cancel keeps the previous offset. Both wizards are refused while recording, playback, test signal or tuner mode is active.

### 7.8 (h) Oscilloscope, trigger and tuner

1. **Tools → Oscilloscope** turns the strip on or off (the switch left Settings). The strip appears between
   the spectrum and waterfall with **Scope settings**, **Hold**/**Run** and **Cursors** buttons.
   It adds drawing cost; turn it off if an overload warning appears.
2. **Scope settings**: Time per division (0.2, 0.5, 1, 2, 5 or 10 ms, limited by the sample
   rate; default 2 ms), Vertical range (Auto, ±1.0, ±0.5, ±0.25, ±0.1 full scale), Trigger level
   (normalized to full scale from −1 to 1, default 0) and Trigger slope (Rising/Falling).
   **Reset** restores the defaults; **Close** applies changes immediately.
3. **Hold** freezes the trace and changes the button to **Run**; **Cursors** shows two draggable
   A/B time cursors with ΔT and 1/ΔT readouts.
4. Read the 8×4 grid and its Vpp, RMS and frequency readouts. The edge trigger has a small
   hysteresis; if no crossing is found, the latest captured window is shown without a trigger
   marker. Adjust time/div, vertical range or trigger level/slope to stabilise the display.
   Check for clipping (flat tops at full scale), DC offset and the signal envelope.
5. The scope and tuner use the analysis input: the audio path after the Signal filter (the SPLG
   capture and loudness/true peak stay unfiltered). Set the filter to None for the raw shape. The
   scope is for audio frequencies only, not voltage or RF.
6. Optional **Tuner readout (monophonic pitch)**: at the bottom of the tuner panel, off by
   default; it shows note, frequency and cents on the unfiltered input at about 10 updates per
   second. Silence, noise and chords show low confidence or "not applicable"; use it on a single
   steady tone. **Tuner readout confidence** is off by default and controls the extra
   confidence/clarity calculation and low-confidence labels for this readout; tuner mode always
   computes confidence. Both switches sit under the **Shown on the spectrum plot** heading,
   because they control overlays on the spectrum rather than the tuner tool itself.
7. **Tuner mode** (independent of the tuner readout and of the normal analysis UI):
   open **Tools** in the main header and choose **Tuner**; the **Tuner readout** and confidence switches remain at the bottom of the tuner panel under **Shown on the spectrum plot**. The
   normal spectrum, waterfall, scope, readout, status table and recording controls are hidden;
   the scrollable tuner panel shows a needle gauge (−50 to +50 cents, with a ±5-cent in-tune
   zone and flat/sharp labels), note, target, frequency, true cents, clarity, input level and
   preset, target, Play tone/Stop tone and Exit controls; the selected target scrolls to the centre of its row. Choose **Chromatic** or a guitar, bass, ukulele, violin, viola or cello preset.
   Non-chromatic presets offer **Auto** or manual open-string targets (for violin: **G**, **D**, **A** or **E** — G3 196.00 Hz, D4 293.66 Hz,
   A4 440.00 Hz, E5 659.26 Hz). Low-confidence and not-applicable results stay neutral and are
   never marked in tune. The preset and target selection persist separately from the
   tuner readout and do not enable normal spectrum analysis. **Play tone** plays the chosen target at about −8 dBFS (a feedback warning is shown), or the nearest target to the current pitch in Auto/chromatic mode; it stops when the target or preset changes, when you leave tuner mode, or when the app goes to the background. Tuner mode always computes confidence, while the spectrum readout's **Tuner readout confidence** setting affects only that readout. **Start recording** is hidden while tuner mode is active; leave with **Exit tuner**, the system back action, or by backgrounding the app. It runs a lightweight pitch-only
   path (4th-order low-pass filter, decimation to 8–16 kHz, 125 ms detection cadence, 0.5
   confidence threshold) without FFT frames, waterfall, SPLG or CSV recording. Both the device
   microphone and the built-in test signal work; recording is disabled while tuner mode is
   active. Turning it off restores the normal UI and analysis unchanged.
8. **Black screen** while recording hides the display and system bars; the first use per device
   may show a one-time full-screen confirmation, and a tap wakes the display while capture
   continues. While recording, a **Stop rendering** button also sits next to **Black screen**: it pauses spectrum, waterfall and scope drawing while capture keeps recording, and turns into **Resume rendering**. When a performance warning appears during recording it adds **Stop rendering** and recommends pausing the display.

### 7.9 (i) Replay and import WAV/RF64 or compressed audio

1. Open **Files** and press **Import**. Choose SPLG, WAV/RF64, or a compressed file in a format
   offered by the system picker (for example MP3, M4A, AAC, FLAC, Ogg, Opus, WebM). WAV/RF64
   accepts 8/16/24/32-bit PCM and 32-bit float with 1–8 channels; channels are averaged to mono,
   with no resampling or normalization.
2. The import creates a new `.splg` in the app's captures folder under a unique name: SPLG files
   are copied as is; WAV/RF64 is converted to mono PCM16 raw SPLG with metadata describing the
   original source (channels, bit depth, sample rate, RF64, downmix); compressed files are
   decoded by the platform media stack. The new file appears in Files; import does not start
   playback.
3. Press **Play** on the SPLG row. The analyzer opens with the file's sample rate and the
   current Settings analysis options, and shows an analyzing status and then a finished status.
   Replay updates the analyzer without speaker output. Export WAV to listen in a player.
   The worker waits the requested interval after processing each complete hop. If the hop
   is capped by FFT size, elapsed time may substantially exceed the recording duration.
   The Start button becomes **Stop playback** while replaying. While file replay is running, a **Pause analysis** button appears above the spectrum; pausing waits for the next hop boundary without advancing sample time, and **Resume analysis** shifts the pacing origin by the pause duration so playback continues without a catch-up burst. **Stop playback**, Back (which closes the signal-generator overlay first if it is open, then returns from replay to live monitoring instead of exiting the app) or leaving the screen releases a paused worker. The **Pause monitoring** icon appears in the header of the floating stats window during live monitoring: tapping the pause icon stops capture and freezes the display, and tapping the play icon resumes. Its paused state is retained across recording, replay, tuner and black screen and restored when live monitoring returns. Pause analysis and Pause monitoring are independent, and the scope Hold control remains separate. Resuming after Pause monitoring, or stopping and restarting a recording with unchanged capture settings, keeps the waterfall history; settings that change what the rows mean—analysis mode, sample rate, input source, filter, averaging, DC removal, mic correction, test signal or tuner mode—park the outgoing rows and start a fresh waterfall, which is restored when you switch back, and replay or tuner mode also park the live rows. Changing only the waterfall time span or the display range keeps the history.
   During replay, a control panel provides Pause/Resume, −5 s, +5 s, a speed cycle (0.5×, 1×, 1.5×, 2×) and a draggable progress bar with elapsed and total time. Dragging pauses automatic updates; releasing seeks to that position. A seek is applied at the next hop boundary. Seeking backward reopens and rescans the file, and seeking forward decodes and skips intermediate blocks, so long jumps may take noticeable time. If the total frame count is unknown, the progress bar is hidden and its total shows **—**. Speed changes only the playback cadence; every hop is still analysed in full and pitch does not change.
4. To try different analysis settings, press **Stop playback**, change Settings, and press
   **Play** again. Replay does not start recording or triggered capture; SPLG/CSV save options do
   not apply during replay.
5. Use a short Transform interval and a small FFT for transient detail; use Flat top for tone
   level; set the dB range before or during replay. The current filter, averaging, mic
   correction, loudness and weighting settings apply to the replay analysis.
6. Import creates a local SPLG copy. Opening a non-SPLG file directly for analysis can create
   a separate decoded cache entry (1, 2, 4 or 8 files). Android may evict cache entries.
   Clearing this cache does not remove the imported SPLG.

### 7.10 (j) Keyboard and accessibility alternatives

The spectrum view accepts focus and hardware keys (arrow and PageUp/PageDown keys) and exposes custom accessibility actions to step the inspected frequency, zoom frequency, reset the view, copy the current reading, save or clear the baseline, and select, zoom or cancel a range selection. The waterfall overlay exposes inspected-frequency steps, longer or shorter history and a center-click cursor action; the scope exposes cursor A and B steps and reset; the waterfall divider exposes height steps. Primary gesture and selection targets are 48 dp; compact secondary toolbar, spectrum-overlay and Files buttons are intentionally denser, and Quick parameters uses compact 36 dp controls with smaller labels; state is conveyed by text or a check mark as well as colour. Accessibility announcements occur only for user actions and state transitions.

System Back dismisses the front-most transient view in this order: black screen → signal-generator floating panel → file replay → tuner mode → leaves the app; each step restores the view beneath it without stopping a running capture.

### 7.11 (k) Tools: signal generator and loudness meter

1. **Tools** opens **Tuner** (described in 7.8), **Oscilloscope** (toggles the strip; the switch left Settings), **Signal generator**, **Loudness meter** and **Learning centre** (the offline document library moved here from Settings → About), then an **Acoustic analysis** group with **RT60 reverberation time**, **Room modes**, **THD / THD+N** and **Order analysis (Beta)** (see 7.12). The list scrolls once it would use more than 60 % of the screen height.
2. **Signal generator** opens a floating panel over the main screen with the same controls as the standalone screen: frequency (20 Hz–20 kHz, capped at 0.45× the 48 kHz sample rate), waveform (sine, triangle, sawtooth, half-sine, square or half-square) under the frequency, harmonic count (1–64, default 1; drag the slider), harmonic decay (flat, 1/k, 1/k² or 0.5^(k−1)) and odd/even harmonic checkboxes. Both checkboxes checked selects all harmonics, one selects odd or even only, and both unchecked makes the tone silent; decay and the checkboxes are disabled while the count is 1. Even harmonics are disabled and unchecked for waveforms without even harmonics (triangle, square and half-square); half-sine has only even harmonics above the fundamental, but its odd checkbox stays enabled and selects the fundamental. Even-only output has no fundamental, so it is silent when the harmonic count is 1. Your odd/even choices are remembered across waveform switches, so unselecting an unsupported harmonic does not lose that preference for a waveform that supports it again. Sine synthesis includes all harmonics per decay and distribution. Harmonics above 20 kHz or 0.45× the sample rate are omitted. Output is normalised below full scale; half-sine and half-square are unipolar and contain a DC offset. A speaker hint warns that some frequencies may sound quiet due to speaker limitations. Changing a field while playing restarts the tone; an invalid frequency stops playback and shows an error. The panel also has a **Pause listening** button that pauses live monitoring while the tone plays and resumes it when turned off or when the panel closes. **Play**/**Stop** control the tone, and leaving the screen stops it. Drag the bottom-right corner handle to change width and height together (the panel can be made short; its controls then scroll), or collapse it to a single button; the size is persisted. The tone is an output and is not recorded by the app.
3. **Loudness meter** uses the phone microphone and the same ITU-R BS.1770 meter as the monitor; grant microphone permission when asked. It has switches for **LUFS**, **RMS**, **True peak**, **Weighted levels** (with an A/C/Z selector) and **SPL offset**, and shows only the metrics whose switch is on, in two columns on one page: integrated, momentary (400 ms) and short-term (3 s) loudness, RMS integrated/momentary/short-term, true peak (4× oversampling), weighted Leq, L10/L50/L90, crest factor, LRA-like range and the SPL offset row. A 30-second history chart below the metrics overlays the enabled metric curves with a legend, and shows an empty message until samples arrive. With the SPL offset switch on and a non-zero offset, the meter's dBFS-referenced values (RMS, true peak, weighted Leq, L10/L50/L90) and the chart curves and axis shift by the offset, and the chart title reads approx. dB SPL / LUFS; LUFS/LU loudness, LRA and crest factor are unchanged, and the weighted L10/L50/L90 row is labelled **dB SPL** when the offset is shown and **dBFS** when it is not. Values are relative to full scale and the screen labels the meter as not a certified sound level meter. Opening the meter stops live capture (if recording is active, it is stopped with a message) so the microphone is released; leaving the screen stops measurement and returning to the main screen resumes live monitoring. **Start**/**Stop** control measurement; rows show **—** until enough audio has accumulated.
4. The reference tone, signal generator and loudness meter use the phone's single audio path; loudness readings depend on the microphone, input gain and acoustic setup, so do not treat them as calibrated SPL without an SPL offset and a calibrated reference.

### 7.12 (l) Acoustic analysis tools (Beta)

The four acoustic pages open from **Tools → Acoustic analysis**. All capture from the phone
microphone (16-bit mono, 48 kHz) on a background thread, ask for microphone permission when
first used; only the Room modes page plays a built-in excitation, the others play no sound of
their own. Each page has **Start**/**Stop** (capture and
analysis stop, then the result appears), **Clear**, and **Export CSV** (system save dialog,
suggested name `spectralog-<kind>-<timestamp>.csv`, LF line endings, decimal points, `# key:
value` metadata comment lines and empty cells for unavailable values). Pausing the app stops
capture and finalizes what was recorded; Back discards an unfinished capture. All levels are
uncalibrated and relative to full scale; the microphone, its placement and the room dominate
the result. Nothing is recorded to the normal capture library, and the app does not run these
measurements in the background.

1. **RT60 reverberation time.** The app generates no excitation. Tap **Start**, make a short
   loud sound (clap, balloon burst or the end of a sweep) in the first seconds, then stay
   quiet; capture stops automatically at 10 s (**Stop** ends it earlier). The decay start is
   detected automatically (falling back to the loudest point), and EDT, T20 and T30 are fitted
   from the Schroeder decay curve for the 125 Hz–4 kHz octave bands. A band whose decay does
   not extend at least 10 dB above the noise floor shows **—**. A fitted EDT/T20/T30 whose R² is missing, non-finite or below 0.5 is also shown as **—**: the page states this threshold and names the low-confidence bands under the table, while CSV export keeps the raw value and its R² column. The table lists the band,
   EDT/T20/T30, R² and decay range. CSV columns:
   `band,center_hz,lower_hz,upper_hz,edt_s,t20_s,t30_s,edt_r2,t20_r2,t30_r2,decay_range_db,noise_floor_db`.
2. **Room modes.** Play steady low-frequency noise (pink noise or a slow sweep) through a
   speaker, or leave the room quiet to see only the noise floor, and keep the microphone
   still. Tap **Start** to begin averaging: overlapping 16384-point FFT frames (von Hann,
   50 % overlap) are averaged while capturing, and **Stop** ends capture and lists the result.
   Peaks between 20
   and 300 Hz standing at least 10 dB above the noise floor and 4 dB above their surroundings
   are listed with frequency, level, Q and −3 dB bandwidth; a bandwidth narrower than three
   bins is marked **Limited**. The chart shows the averaged spectrum from 20 to 300 Hz. CSV
   columns: `frequency_hz,level_db,bandwidth_hz,q,resolution_limited`. At least about one
   second of complete FFT frames is needed.
   The page has a built-in low-frequency excitation: **Play excitation**/**Stop excitation**
   plays pink noise (20–300 Hz) or a logarithmic ping-pong sweep (20→300 Hz, 6 s each way) through
   the system media output at the current volume. Playback never starts automatically, never
   changes the device volume, and stops when measurement stops, the app pauses or the page closes.
   You can start measuring while the excitation plays.
   **Export excitation WAV** saves a 30 s 48 kHz/16-bit mono WAV (with LIST INFO metadata) that
   can be played on another device. The guide notes that phone speakers usually cannot reproduce
   sound below 200 Hz and suggests headphones, an external speaker or playing the exported WAV on
   another device, keeping the sound source away from the microphone. If a shown result has at
   most one mode and the 20–120 Hz median level more than 6 dB below the 120–300 Hz median, a
   non-blocking weak-excitation hint appears in the result area; it never changes the result.
3. **THD / THD+N.** Play a steady sine (the built-in signal generator works) or another
   periodic source, set the tone frequency (20–20000 Hz, default 1000 Hz), tap **Start** and
   keep the source steady for about a second (**Stop** ends capture earlier; capture also
   stops at 1 s). Harmonics H2–H10 are measured with a flat-top window, and THD and THD+N are
   shown in % and dB with a harmonic table. THD+N includes ambient noise and hum, so measure in a quiet environment and make sure the entered frequency matches the actual tone; a mismatched fundamental inflates THD+N. At least 8 cycles of the fundamental must be
   recorded; a weak fundamental or a too-short capture shows **—**. **Add to sweep** appends
   the current result to a sweep table (up to 200 points), and **Export CSV** exports that
   table with
   `frequency_hz,fundamental_level_db,thd_percent,thd_db,thd_plus_noise_percent,thd_plus_noise_db`.
4. **Order analysis (Beta).** Shows levels at integer multiples (orders) of rotation speed
   without a tachometer. Choose **Manual RPM** and enter the speed, or **Track main peak** and
   let the app estimate the speed from the strongest peak between 20 and 500 Hz using the
   engine order you enter for that peak (default 1). RPM 30–60000 and orders 1–20 are the
   defaults; each 4096-point FFT frame is evaluated at one static RPM, one row per accepted
   frame. Capture stops automatically at 600 frames (**Stop** ends it earlier), and frames
   skipped because the RPM is out of range or the peak too weak are counted. Low RPM gives
   coarse order resolution, a changing speed and closely spaced orders smear, and the values
   are indicative only. The latest frame's order spectrum and an order/frequency/level table
   are shown; CSV columns are `timestamp_ms,rpm,rpm_estimated,order_<n>` (one column per
   order).

## 8. Interpretation pitfalls

- **Leakage and scalloping.** A tone that is not on a bin centre leaks into neighbouring bins
  and its peak level drops (scalloping). Von Hann's main lobe is about 4 bins null-to-null
  (46.9 Hz at 4096/48 kHz), so two tones closer than that merge into one peak. Peak levels are
  not scalloping-compensated; use Flat top when amplitude accuracy matters, and accept its
  wider main lobe. Rectangular leaks most; a clipped signal creates false harmonics.
- **Bin width is not frequency accuracy.** Bin width is `sample rate / FFT size`; the reported
  peak frequency is interpolated and can be accurate to a fraction of a bin for a clean,
  isolated tone, but digits beyond that are optimistic. FFT size also sets time smear: 16384 at
  48 kHz spans 341 ms, so a short click spreads across many frames. Compare noise floors and
  bin levels only at the same sample rate, FFT size and window: doubling FFT size lowers
  per-bin white-noise levels by about 3 dB, doubling sample rate raises them by about 3 dB.
- **Averaging vs peak hold.** Power/exponential averaging lowers variance and lags; it hides
   short spurs. Max hold catches spurs but is biased upward (roughly +7 dB after 100 independent
   frames and +9 dB after 1000). By default it does not decay; the optional decay rate subtracts
   a configurable dB/s from held values based on frame timestamps. It resets on frequency-map/view
   changes and double-tap, and also when the analysis mode or the frame frequency grid changes
   (CQT bins per octave, sample rate or FFT size), because the trace then summarises different
   bands; changing only the dB range, window or the CQT A4 reference keeps it. Returning
   from the system file picker (for example after exporting curves) keeps the current view,
   max-hold trace and waterfall history instead of rebuilding them. Turn it off
   before judging a floor.
- **Smoothing vs data.** "Smooth display curve (visual only)" averages neighbouring display
  columns and does not change peaks, inspection, CSV or waterfall. Analyzer-level spectrum
  averaging is different: it changes the displayed spectrum, peaks, CSV and waterfall rows,
  but not the SPLG audio. Band modes have their own smoothing.
- **Auto range vs manual range.** Auto dB range follows the visible p20 noise floor and strongest peak
  (30–120 dB span, floor-clamped bins excluded) and clamps the bottom to −120 dBFS or higher. The floor is smoothed by the lower median of the last five frames, and the bottom is the 90th percentile of those samples over the first 10 seconds before locking, so steady noise no longer makes the colour scale jump; resetting the statistics or changing the frequency range restarts that estimate. Within an unchanged frequency range the top never falls below its highest previously fitted value; resetting the statistics or changing the frequency range clears this high-water mark. During the first 10 seconds after the statistics start or reset, each fit moves the displayed top and bottom toward the target by at most 2 dB and ignores changes of 1 dB or less; a grey **Auto range adjusting…** hint appears under the spectrum while the range is still moving. Starting or stopping a recording, or resuming after Pause monitoring, with unchanged capture settings keeps the displayed range and its damping progress. It changes the view, not the data. Any manual vertical gesture
  suspends it; double-tap re-enables it and resets the frequency view. Auto range on different
  frames can make two screenshots look different even when the data is similar; use a fixed
  range for comparisons.
- **Waterfall display range vs data.** The waterfall shows per-column maxima, aggregates
  frequency into 512 columns and quantizes time into the history-row bucket; a bright cell is
  "at least this high at some moment". Colours are relative and depend on the palette, screen
  brightness and the display range. Read numeric levels from the spectrum or CSV. When capture
  frames arrive with a short gap (up to 1.5× the base bucket interval) the previous waterfall row
  is copied forward, so short pauses leave no black bar; longer gaps stay blank. Rows belong to
  the capture configuration that produced them: a change of analysis mode, sample rate, input,
  filter, averaging, DC removal, mic correction or test signal parks the old rows and starts a
  fresh waterfall, and switching back restores them (up to two parked histories are kept);
  switching to replay or tuner parks the live rows the same way.
- **A/C/Z weighting and dBFS.** The weighting meter shows weighted RMS in **dBFS**, not SPL.
  Leq and crest use the whole stream; L10/L50/L90 are percentiles of non-overlapping 1-second
  windows; `lraLike` is L10 − L90, not an EBU R128 loudness range. Weighting is calculated on
  the unfiltered input, not on the signal filter output and not on the mic-corrected spectrum.
- **Loudness is not SPL.** LUFS is a K-weighted, gated programme-loudness measure; the RMS
  method is unweighted dBFS. Both use the unfiltered signal and are mono in this app. The
  sample rate changes the K-weighting coefficients. Loudness and true peak are not in the CSV
  and are not affected by the signal filter or microphone correction.
- **Integrated loudness gating and time.** Momentary uses a 400 ms window and short-term 3 s,
  with 100 ms hops. Integrated loudness applies a −70 LUFS absolute gate and a −10 LU relative
  gate; it needs enough programme material and keeps changing while the programme continues.
  A brief recording may not contain enough gated blocks to give a meaningful integrated value.
- **True peak uses interpolation.** The meter oversamples 4× with a windowed-sinc filter and
  reports dBTP, which can exceed the sample peak (even above 0 dBTP on inter-sample peaks). It
  is a better loudness-metering estimate than the raw sample peak, but it is still not a
  substitute for a certified meter or for a different oversampling standard.
- **Spectral-flux sensitivity.** The core `EventDetector` uses relative spectral flux, crest
  factor and optional level/band-energy triggers, with merge gaps and hold rules, but it is not
  wired to the UI, CSV or triggered recording. App triggered recording is only a per-hop RMS
  threshold; it is not a tuned transient detector.
- **Triggered recording latency, hysteresis and CSV.** The gate checks each hop, so detection
  can lag by up to one hop; there is no hysteresis, so signal near the threshold can retrigger
  and extend a file. Pre-roll is shorter at the start if less audio is buffered. Triggered mode
  requires Save SPLG capture, ignores segmentation/retention, and does not write per-second CSV.
- **Retention deletion.** When a new segment opens, the oldest completed segment and its CSV
  are deleted if the retention count is exceeded. The active segment is never deleted. This is
  permanent and applies only inside the app's captures folder.
- **Microphone correction is not applied everywhere.** It changes the displayed spectrum,
  peaks and spectrum-based statistics, not the raw SPLG audio, time-domain RMS/peak, loudness,
  true peak or A/C/Z weighting. It is interpolated in log-frequency and clamped at the curve
  ends. The SHA-256 in metadata identifies the exact CSV text used at capture start, not its
  source or correctness.
- **Metadata and hash assumptions.** SPLG metadata is optional (v1 `META` chunk) and older files
  without it are valid. The app writes it only when it has something to record (SPL offset,
  mic correction, app version, imported source context); it writes no analysis block or
  bookmarks. Readers skip unknown fields; WAV export drops the metadata; a rewritten file may
  drop fields it does not understand. Missing metadata is not evidence of tampering, and a
  matching hash only proves the CSV text, not the measurement chain.
- **Extended statistics are a summary, not a log.** The extended CSV is one row built from the
  current Settings (FFT size, window, DC removal, mic correction), using 40 Hz as the minimum
  frequency and 50 % FFT overlap. Fields can be empty when no complete FFT frame or confident
  pitch frame qualifies; it is not the same as the per-second CSV and is not updated over time.

## 9. Related documents

- [README](../README.md) — features, installation and quick start.
- [ALGORITHMS.md](ALGORITHMS.md) — signal path, windows, loudness, weighting, peaks, trigger and
  correction details.
- [FORMAT.md](FORMAT.md) — SPLG v1, CSV, WAV/RF64 and session ZIP formats.
- [ARCHITECTURE.md](ARCHITECTURE.md) — module layout, capture pipeline and rendering.
- [VALIDATION.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/VALIDATION.md) — reproducible measurement checks and reference methods.
- [DEVELOPMENT.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/DEVELOPMENT.md) — toolchain, build, tests and documentation conventions.
- [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/TODO.md) — work plan, acceptance criteria and forward-looking roadmap.

Simplified Chinese docs: [README.zh-CN.md](../README.zh-CN.md), [docs/zh-CN/ALGORITHMS.md](zh-CN/ALGORITHMS.md), [docs/zh-CN/FORMAT.md](zh-CN/FORMAT.md), [docs/zh-CN/ARCHITECTURE.md](zh-CN/ARCHITECTURE.md), [docs/zh-CN/VALIDATION.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/VALIDATION.md), [docs/zh-CN/DEVELOPMENT.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/DEVELOPMENT.md), [docs/zh-CN/TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md).

The loudness meter follows the ITU-R BS.1770-4 style of K-weighting and gating; the A/C
weighting uses the IEC 61672 prototype curves. These standards are referenced only for the
meaning of the readouts — SpectraLog is not a compliance instrument.
