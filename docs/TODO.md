# SpectraLog work plan and acceptance criteria

English | [简体中文](zh-CN/TODO.md) · [Test protocol](DEVELOPMENT.md) · [Measurement checks](VALIDATION.md) · [File contracts](FORMAT.md)

Only pending work is listed. Completed items and their evidence were removed; consult git history for prior implementations. Confirm the current revision and existing tests before starting: source observations alone do not establish device failures. Tuner mode is merged but not yet verified on a device.

## 1. Order and scope

1. Record B0 first and verify tuner mode in T1.
2. Address one ID per change. Start with the smallest test distinguishing current and intended behaviour. Modify existing classes using platform Views, existing coroutines, media and file APIs. Avoid new runtime dependencies, rendering frameworks, persistent services and plugin infrastructure.
3. Record parent commit, device, input, before/after measurements, test results, universal APK byte delta and residual risks. A suggested review threshold is **+10 KiB or +1%, whichever comes first**. This signals a need to explain cost, with no automatic release veto. For new dependencies list transitive cost, ABI impact, licence and why platform APIs fall short.
4. Preserve SPLG v1, the six CSV columns, original PCM and defaults. Separate any change of meaning into a migration proposal with bilingual documentation. Remove complexity if gains fall inside run-to-run variation. Block merging on audio loss, corrupt exports or stale session data reaching a new session.
5. State uncertainty explicitly; software alone cannot establish absolute microphone response or SPL accuracy.

## 2. Release checks and deferred work

- [ ] **B0 · Baseline.** Follow the [development guide](DEVELOPMENT.md) on a low-end device and a representative daily-use phone. Flag unavailable cases. Measure default monitoring, SPLG + CSV, record-only, scope, band modes and replay. Use the built-in benchmark as a compute reference only. Attach effective hop, worker percentiles, missed frames, memory, file frame count and APK size per run. Prefer existing tools, adding removable debug counters only for missing critical observations.
- [ ] **V1 · Endurance and hardware.** Extend 30-minute runs to 2 h and 8 h. Cover screen off, backgrounding, calls or competing capture, low space, continuous recording and rolling retention. Strictly verify segments and record retention, memory trend, battery, temperature and interruptions. Cover API 26, Android 13+, current target, Android 17 QPR2 foreground/perceptible/background memory budgets, 32-bit ARM hardware or emulator and signed universal APK upgrade. Check missed and false overload alerts against measured overruns on low-end hardware.
- [ ] **V2 · Formats and measurements.** On physical devices test system-picker import, replay and applicable exports for SPLG, WAV/RF64, MP3, M4A, AAC and FLAC. Record decoder, channels, duration, cache behaviour and unsupported combinations. Follow [measurement checks](VALIDATION.md) for 1/3 octave and Constant-Q centres and edges. Retain deviations, reference instrument and settings.
- [ ] **T1 · Verify tuner mode.** Verify the merged tuner mode (`30e63de`) on a device: the toolbar entry and Exit, preset picker (Chromatic, guitar, bass, ukulele, violin, viola and cello), Auto/manual open-string targets, Play/Stop reference tone, tuner-readout confidence setting (off by default; tuner mode always computes confidence), microphone and test-signal input, silence, noise and chords, pure-pitch capture producing no spectrum or waterfall, independence from `showTuner`, and no SPLG/CSV output. Reconcile `PitchDetector`, `TunerFeed`, `TunerReadout`, tests and labels. Check live/replay switching, late callbacks after disabling and record-only overhead. Confirm units, confidence and unavailable states; update both languages if behaviour changes.

Deferred: additional SPLG codecs (Opus / FLAC) remain a desktop study only; without demonstrated benefit retain PCM16 and Deflate and reserve no new format identifiers.

The 1.7.4 acoustic analysis tools (RT60, room modes, THD / THD+N, order analysis Beta) await device verification of microphone capture, permissions and CSV export. The 1.7.5 room-modes additions (built-in 20–300 Hz excitation playback, 30 s excitation WAV export and the phone-speaker/weak-excitation hints) and manual peak-tracking target selection await device verification.

## 3. Long-term roadmap

Plan by user outcome. Each phase can span several releases or end with maintenance. Prioritize reproducible data errors, then repeated manual work, then additional analysis features. Independent work can proceed without waiting for an entire phase to finish.

| Phase | User outcome | Suggested order | Evidence for moving on |
| --- | --- | --- | --- |
| 1 · Reliable capture | Identify active outputs and check files after stopping | B0 cases → short V1 runs | Sample and rotation tests pass, failures are visible and active files are protected |
| 2 · Repeatable comparisons | Compare two inputs under equivalent conditions and interpret differences | V2 | Baseline differences are reproducible, source and configuration differences are visible and legacy files remain usable |
| 3 · Long sessions | Identify usable data and verify exports | Longer V1 runs | Users can complete a trial capture and export, retain damaged originals and identify uncertain intervals |
| 4 · Selective extensions | Reduce manual transcription or external analysis steps | Trial one extension with a concrete documented use case | Record completion rate, time, interpretation errors and resource use. Stop if the benefit is unclear |

Schedule T1 around tuner verification. Keep additional SPLG codecs deferred. Address newly discovered integrity issues immediately regardless of phase.

## 4. Maintenance and stopping criteria

- At release, retest affected and adjacent workflows. Expand device coverage for capture, native libraries, target SDK or storage changes. Reuse existing tests, build outputs and issue records.
- Keep a one-line decision per trial with ID, problem, input and device, before/after result, package delta and disposition. Record reproduction conditions and pause if a problem cannot be confirmed.
- Preserve offline operation, exportable original audio and usable defaults. Avoid accounts, network sync, plugin systems, project databases and a full audio editor without a concrete need.
