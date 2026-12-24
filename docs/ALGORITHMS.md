English | [简体中文](zh-CN/ALGORITHMS.md)

# Spectral Analysis Algorithms — A Practical Guide

SpectraLog turns microphone audio into a live spectrum and a scrolling waterfall. This guide explains what each analysis option does, how it changes what you see, and which values are a good starting point when you are hunting noise with a phone. It is written for both users and developers; every value listed below matches the current implementation.

> **Signal path.** Microphone → `AudioRecord` (mono PCM 16-bit) → unfiltered `LoudnessMeter` (LUFS/RMS/true peak) and SPLG capture; the same stream feeds optional time-domain filtering → frame of `N` samples, advanced by `hop` → optional DC removal → window → FFT or band analyzer → optional `SpectrumAverager` → dBFS → spectrum trace, peaks, CSV and waterfall. Max-hold and the display-only trace smoothing are display overlays only. The capture file (SPLG, and any WAV exported from it) is written **before** the filter and always contains unfiltered audio; the spectrum, CSV statistics, band analysis and scope use the filtered signal, while loudness and true peak use the unfiltered signal. dBFS is relative to digital full scale, **not** a calibrated sound pressure level.

Implementation reference for developers: [WindowFunction.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/WindowFunction.kt), [SpectrumAnalyzer.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzer.kt), [PeakDetector.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/PeakDetector.kt), [SignalFilter.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/SignalFilter.kt), [DisplayMap.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/DisplayMap.kt), [Waterfall.kt](../app/src/main/kotlin/dev/spectralog/app/Waterfall.kt), [AnalysisSession.kt](../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt).

---

## 1. Window functions

The FFT treats the frame as if it repeated forever, so a frame that does not contain an integer number of cycles creates a discontinuity at the edges. That discontinuity spreads energy across the spectrum ("spectral leakage"). A window tapers the frame edges to reduce it. The trade-off: narrower main lobe = better frequency resolution and less smearing, wider main lobe = lower sidelobes and better amplitude accuracy.

All nine windows are symmetric (coefficient denominator `N − 1`). The table rows are computed from the exact coefficients used by the app at `N = 4096`; treat them as approximate for other sizes.

| Window | Main lobe, null-to-null (bins) | Highest sidelobe (dB) | Scalloping loss (dB) | Coherent gain (dB) | ENBW (bins) | Use it for |
|---|---:|---:|---:|---:|---:|---|
| Rectangular | 2.0 | −13.3 | −3.9 | 0.0 | 1.00 | Transients/impulses that fit in the frame; exactly periodic signals; noise-only power measurements. Worst leakage. |
| Triangular | 4.0 | −26.5 | −1.8 | −6.0 | 1.33 | Mild taper with moderate resolution; a compromise, rarely preferred over Hann. |
| Welch | 3.0 | −21.3 | −2.2 | −3.5 | 1.20 | Slightly narrower than Hann; broad, smooth leakage; no strong reason to prefer it here. |
| Cosine | 3.0 | −23.0 | −2.1 | −3.9 | 1.23 | Similar to Welch; moderate general-purpose taper. |
| **von Hann** | 4.0 | −31.5 | −1.4 | −6.0 | 1.50 | **Default general purpose**: unknown content, music, noise hunting, fan/motor spectra. |
| Hamming | 4.0 | −42.7 | −1.8 | −5.4 | 1.36 | A bit more close-in dynamic range than Hann at the same main-lobe width; far-out sidelobes stay high (does not reach zero at the edges). |
| Blackman | 6.0 | −58.1 | −1.1 | −7.5 | 1.73 | Low-level spurs when Blackman–Harris' width is too much. |
| Blackman–Harris | 8.0 | −92.0 | −0.8 | −8.9 | 2.00 | **Low-level spurs near strong tones**, THD-style viewing, quiet whine. Wide main lobe merges close tones. |
| Flat-top | ≈10 | ≈−90 | −0.01 | −13.3 | 3.77 | **Amplitude calibration**: accurate tone level regardless of where the tone falls between bins. Worst frequency resolution. |

### What the columns mean

- **Main lobe (null-to-null):** width of the central peak in FFT bins. Two tones need separation of roughly this width to show two distinct peaks. In Hz, multiply by `fs / N` (for Hann, 4 bins = 46.9 Hz at 4096 points / 48 kHz).
- **Highest sidelobe:** leakage floor from a single strong tone far from the peak. This is why Blackman–Harris exposes spurs that Hann hides.
- **Scalloping loss:** how far a pure tone reads below its true level when it sits halfway between two bins (up to the listed dB; best case is 0 dB at a bin centre). The app compensates for **coherent gain**, not for scalloping — see below.
- **Coherent gain:** the factor by which the window lowers the summed amplitude of a stationary tone (Hann: −6 dB). The app divides each magnitude by the window's coefficient sum, so a full-scale sine at a bin centre reads 0 dBFS with every window. Without that normalisation a Hann-windowed tone would read about 6 dB too low.
- **ENBW (equivalent noise bandwidth):** how much noise power a single bin collects, in bins. With coherent-gain normalisation, white-noise bins read `10·log10(ENBW)` higher than a rectangular bin (Hann +1.76 dB, Blackman–Harris +3.0 dB, flat-top +5.8 dB). This is normal; it affects noise-floor readings, not tone levels.

**Window preview metrics in Settings.** The window preview shows the coherent gain `CG = Σw[n] / N` (linear; a symmetric Hann window gives 0.5, i.e. −6.02 dB) and the equivalent noise bandwidth `ENBW = N · Σw[n]² / (Σw[n])²` in bins (1.5 bins for Hann), computed from the same coefficients the analyzer uses.

### Choosing a window

| Goal | Window | Why |
|---|---|---|
| General listening / unknown noise | von Hann | Best all-round balance; NI recommends Hann as the default starting point. |
| Accurate level of a steady tone | Flat-top | Scalloping loss ≈ 0.01 dB; use the level reading even though the peak is wide. |
| Best frequency resolution / two close equal tones | Hann (or Rectangular only if the content is periodic and the frame fits) | Narrowest practical main lobe with manageable leakage; a strong tone will smear with Rectangular. |
| Low-level spurs next to a strong carrier | Blackman–Harris, else Blackman | −92 dB sidelobes; accept the 8-bin main lobe. |
| Transient/impulse that fits in the frame | Rectangular | No taper weights the event; keep the event away from frame edges. Any leakage appears everywhere, so confirm with Hann. |
| Broadband noise only (no tones) | Rectangular (statistically most efficient) or Hann if hum/tones are present | Rectangular has ENBW 1 bin and the most stable per-bin noise estimate. |

Notes:

- **Default recommendation: von Hann.** It is the app default and the right starting point for almost everything. Flat-top is for when the *number* matters; Blackman–Harris is for when *seeing a quiet peak* matters.
- The app's peak interpolation refines **frequency** only. The displayed peak level is the peak bin's level, so scalloping loss still applies for non-flat-top windows (up to ~1.4 dB with Hann, ~3.9 dB with Rectangular, negligible with Flat-top).
- Speech/voice measurements sometimes use Hamming for slightly lower close-in leakage, but for noise hunting with unknown tones Hann is safer because its far sidelobes decay much more.
- Triangular, Welch and Cosine are useful alternatives but rarely beat Hann for this app's use cases.

---

## 2. FFT size, sample rate and time resolution

Three numbers describe every frame:

| Quantity | Formula | Meaning |
|---|---|---|
| Bin spacing `Δf` | `fs / N` | Distance between adjacent frequency bins; the raw frequency grid. |
| Frame duration `T` | `N / fs` | How much time each spectrum averages. Sets the time smearing of transients. |
| Update cadence | `hop / fs` | How often a new spectrum is computed. `hop = (fs · interval_ms / 1000)` clamped to `[64, N]`. |
| Overlap | `1 − hop / N` | With the defaults (4096 @ 48 kHz, 25 ms) `hop = 1200`, overlap ≈ 70.7%. |

`fs` and `N` also set how much of the spectrum is *useful*: the window's main lobe is `MLW_bins × fs/N` … wide. For Hann at 4096 / 48 kHz that is 46.9 Hz null-to-null (3-dB width 1.44 bins ≈ 16.9 Hz, ENBW 1.5 bins ≈ 17.6 Hz).

| FFT size `N` | Bin @ 48 kHz | Frame @ 48 kHz | Bin @ 96 kHz | Frame @ 96 kHz | Typical use |
|---:|---:|---:|---:|---:|---|
| 512 | 93.8 Hz | 10.7 ms | 187.5 Hz | 5.3 ms | Fast clicks/ticks, rough timing, lightning/impulse hunting |
| 1024 | 46.9 Hz | 21.3 ms | 93.8 Hz | 10.7 ms | Fast transients, relay ticks, short bursts |
| 2048 | 23.4 Hz | 42.7 ms | 46.9 Hz | 21.3 ms | Snappy general view, speech, quick scanning |
| **4096** | **11.7 Hz** | **85.3 ms** | 23.4 Hz | 42.7 ms | **Default**: music, fan/air noise, general noise hunting |
| 8192 | 5.86 Hz | 170.7 ms | 11.7 Hz | 85.3 ms | Fan/coil whine, fine tone separation, harmonic series |
| 16384 | 2.93 Hz | 341.3 ms | 5.86 Hz | 170.7 ms | Close low-frequency tones, hum harmonics, low-level spurs |
| 32768 | 1.46 Hz | 682.7 ms | 2.93 Hz | 341.3 ms | Ultra-fine steady-tone work; very slow for intermittent noise |

Other rates: at 8 kHz, 4096 points gives 1.95 Hz bins and a 512 ms frame; at 16 kHz, 4096 gives 3.91 Hz / 256 ms; at 44.1 kHz, 8192 gives 5.38 Hz / 186 ms.

### Recommended combos

- **General default:** 48 kHz, 4096, von Hann, 25 ms. ~11.7 Hz bins, 85 ms frame, 40 updates/s.
- **Noise hunting with fine detail:** 48 kHz, 8192–16384, Hann; 25–50 ms interval. Use 16384 when you need to separate hum harmonics or a tone from a close neighbour; expect each frame to smear anything shorter than its 341 ms length.
- **Fast intermittent clicks:** 48 kHz, 512–2048, 10–15 ms interval, short waterfall span. Short frames keep a click sharp in time; long frames average it away and can hide its true level.
- **Accuracy of a stable tone's level:** 48 kHz, 8192 or 16384, **Flat-top**; the wide main lobe is acceptable because the tone is steady and isolated enough.

### "Transform interval" and overlap

The interval setting is the **hop**, not a hard display refresh limit. The session reads `hop` samples per loop and analyzes every hop once the ring buffer is full. Consequences:

- With 4096 @ 48 kHz and 25 ms, a new spectrum is produced every 25 ms even though each frame covers 85.3 ms (70.7% overlap). This makes the trace and waterfall smooth; overlap alone does **not** average noise (see §4 for analyzer-level averaging).
- If the requested hop exceeds the frame length, it is clamped to `N`, so the update cadence becomes the frame duration `N/fs`. Example: 512 @ 48 kHz (10.7 ms frame) with a 25 ms setting still updates every 10.7 ms. Set the interval to at least the frame duration when you want to slow things down with a small FFT — or simply pick a larger FFT.
- **Interval guidance:** 10–15 ms for clicks, sweeps and fast response (higher CPU, battery, heat); 25 ms default; 50–100 ms for slow, steady noise, hum studies and long sessions on battery. Frame averaging is controlled separately by **Spectrum averaging**; overlap alone mostly affects visual smoothness and waterfall density.
- For waterfall time span, `interval × 512` is the base history capacity per pyramid level. 25 ms gives 12.8 s at the finest level; the waterfall switches to coarser levels automatically (see §6).

### 1/3-octave and Constant-Q band analysis

The FFT modes above divide the spectrum into equal-width bins. For noise, hum and tonal-balance work, a logarithmic filter-bank view is often easier to read. **Settings → Analysis mode** offers two band modes in addition to FFT:

- **1/3 octave** (`THIRD_OCTAVE`): the 31 nominal IEC-style band centres from 20 Hz to 20 kHz, clamped below `0.45·fs` (at 48 kHz all 31 bands are present; at 8 kHz the highest is 3.15 kHz). Each band is an RBJ band-pass with `Q ≈ 4.32`.
- **Constant-Q (beta)** (`CQT`): 24 logarithmically spaced bands per octave from 20 Hz up to `min(20 kHz, 0.45·fs)` — 240 bands at 48 kHz — with `Q ≈ 34.1`. Low frequencies are resolved more finely, at a higher CPU cost.

Both modes run one band-pass filter per band on every analysis hop, average the squared filter output over the hop, smooth it with a per-band time constant (`max(20 ms, Q/(π f))`), and show the result in dBFS. A full-scale sine exactly at a band centre reads 0 dBFS; a tone halfway between two CQT centres reads lower (for example about −14.6 dB for 1 kHz at 48 kHz), which is a bin-centre effect rather than a level error.

Use FFT for transient timing, precise peak frequencies and Flat-top amplitude work. Use 1/3 octave for general noise comparison and familiar acoustic bands; use Constant-Q when low-frequency harmonic detail matters. FFT size, window function and DC subtraction do not apply in band modes; the transform interval, analysis filter, max-hold, peaks, harmonic markers and waterfall still do. Changing the mode restarts an active capture, and record-only mode keeps using FFT for the per-second CSV statistics.

---

## 3. Sample rate, Nyquist and the microphone path

`fs` must be at least twice the highest frequency you want to observe (**Nyquist frequency** `fs/2`). Content above `fs/2` is either removed by the device's anti-alias filter or folded ("aliased") back into the spectrum as false tones. The app offers 8, 16, 44.1, 48 and 96 kHz (internally clamped 8–192 kHz). Spectra are always computed at the device's capture rate; the app does not resample.

| Rate | Nyquist | Good for | Notes |
|---:|---:|---|---|
| 8 kHz | 4 kHz | Mains hum and low harmonics (50/60, 100/120, 150/180 …), low-frequency rumble, minimal data/CPU | Only 4 kHz of spectrum; phone capture at 8 kHz may be band-limited or resampled. |
| 16 kHz | 8 kHz | Hum/harmonics to 8 kHz, speech band, long recordings | Often a good low-rate choice for hum; far cheaper than 96 kHz. |
| 44.1 kHz | 22.05 kHz | Device that rejects 48 kHz; CD-rate sources | Only rate Android guarantees on all devices; Nyquist is close to 20 kHz, so the anti-alias filter is nearer the audio band edge. |
| **48 kHz** | **24 kHz** | **Default** for general audio work; full audible band with a little headroom | Natively supported by most devices; 4 kHz above 20 kHz for filter roll-off. |
| 96 kHz | 48 kHz | Ultrasonic experiments **only if** the mic and capture path actually respond above 24 kHz | 2× the data and CPU; same N gives 2× coarser bins. Usually shows filter images, noise or aliasing above 24 kHz rather than real sound. |

### Why 48 kHz is the default — and when higher or lower helps

- **Default 48 kHz.** It covers the full audible band and leaves headroom above 20 kHz for the device's anti-alias roll-off. At the same FFT size it has 24 kHz Nyquist; at 4096 points that is 11.7 Hz bins.
- **44.1 kHz.** Use only if the device refuses 48 kHz, if you want to match a CD-rate recording, or as a fallback. Android's `AudioRecord` documents 44.1 kHz as the only rate guaranteed to work on all devices; other rates are best-effort.
- **96 kHz.** Helpful only when the acoustic source and microphone genuinely extend above 24 kHz (ultrasonic cleaners, some switching electronics, bat/ultrasound work with a suitable mic). Most phone MEMS microphones and voice-oriented capture paths roll off at or below the audible top, and even when 96 kHz is accepted the extra band is often the device's own noise, ADC images or aliasing. It also doubles storage and FFT cost, and at the same `N` doubles bin spacing — you would need `2N` points to keep the same resolution.
- **8/16 kHz.** Great when you only care below 4/8 kHz (mains hum, rumble). Lower `fs` gives finer bins for the same `N` (e.g. 4096 @ 8 kHz = 1.95 Hz) and half the sample data. Check that the device's 8/16 kHz path is not heavily filtered or resampled.
- **Anti-alias filters.** The phone's ADC/capture chain normally low-passes before decimating, and the app adds none because it does not change the sample rate. That filter's passband/roll-off is device-specific; if you see unexplained tones, suspect aliasing from content near or above `fs/2`. Whenever possible, capture at 48 kHz and inspect, rather than relying on a low-rate path for high-frequency questions.

### Android audio sources

The `AudioRecord` source changes the gain and processing applied *before* the app sees the samples. Behaviour is device-dependent; Android documents the intent of each constant.

| Source (app option) | Generally means | For noise hunting |
|---|---|---|
| `UNPROCESSED` | Raw microphone path if the device supports it; otherwise falls back to `DEFAULT` behaviour | **Preferred when available** — least chance of AGC, noise suppression or an extra high-pass. Verify the floor doesn't pump when you speak. |
| `DEFAULT` | Device default; may include AGC, noise suppression, DC removal | App default. Convenient, but processing can hide low-level or low-frequency content. |
| `MIC` | Microphone source, possibly with the same device processing as `DEFAULT` | Try if `UNPROCESSED` is unavailable or silent. |
| `VOICE_RECOGNITION` | Tuned for voice recognition; may have less aggressive processing than voice-communication | Not normally for measurement. |
| `VOICE_COMMUNICATION` | Voice-communication tuning; typically applies echo cancellation and AGC | Avoid for measurement; AGC will erase level differences. |
| `CAMCORDER` | Camcorder-style capture path | Avoid unless testing that path. |

The app stores 16-bit PCM; quantization noise is around −96 dBFS before any gain. Keep the loudest peak below 0 dBFS — clipping folds energy into false harmonics.

---

## 4. Reading levels: dBFS, noise floor, averaging and max-hold

### dBFS conventions in this app

- **Spectrum bins:** magnitudes are scaled so a sine wave at full scale, exactly on a bin centre, reads **0 dBFS** for every window (the coherent-gain compensation). This is the peak amplitude of the sine, not its RMS.
- **Level statistics (`LevelStats`):** RMS and sample peak of the time-domain block. The same full-scale sine gives **RMS −3.01 dBFS** and **peak 0 dBFS**. CSV rows are produced about once per second.
- **Display floors:** the spectrum's lowest value is clamped at −140 dBFS, the level statistics at −160 dBFS. Hitting these floors means you are at the display limit, not necessarily at a real signal.
- **Not SPL.** 0 dBFS is the ADC's digital ceiling. Microphone sensitivity, phone gain, and audio-source processing are unknown and vary between devices and runs. dBFS lets you compare relative levels reliably (same device, same source, same settings); it does **not** give calibrated dB SPL without an external reference.

### Noise floor statistics

The CSV `noiseFloorDb` column is the **20th percentile** of spectrum bins between 40 Hz and Nyquist, recomputed from the filtered signal around once per second. It is a robust "quiet-bin level", not the total noise power and not A-weighted.

- Because it comes from bins, it scales with resolution: for white noise the per-bin level is `PSD × ENBW_bins × fs/N`. Doubling `N` lowers each bin by ~3 dB; doubling `fs` raises each bin by ~3 dB. Hann adds `10·log10(1.5) ≈ +1.76 dB` compared with rectangular.
- Therefore compare noise floors only at the same `fs`, `N`, window, source and filter. Do not compare a 4096-point floor with an 8192-point floor and conclude the noise changed.
- Narrowband interference (hum, whine) does not move the 20th percentile much; broadband hiss does.

### Spectrum averaging and display smoothing

**Settings → Analysis → Spectrum averaging** controls analyzer-level averaging. It works on the linear power of each spectrum frame and preserves the frame metadata:

- **Off** shows each frame as computed.
- **Power average** keeps a sliding window of the most recent 2–32 frames and averages their linear power. Averaging over K independent frames reduces the noise-level variance by about `1/K` (in dB, fluctuations shrink by about `10·log10(K)`); the floor becomes smoother and low-level continuous features emerge. Overlapping frames are correlated, so near-independent noise estimates need a hop near `N/2` or `N`. The response time is roughly `(frames − 1) × interval`. Averaging also hides intermittent spurs — use max-hold for those.
- **Exponential** is a time-based EMA of linear power with `alpha = 1 − exp(−dt/τ)` (τ = 50–10000 ms). About 63% of a step is shown after one time constant; longer values smooth more and lag more. It adapts to irregular frame timing.

The averager affects the displayed spectrum and peaks, every CSV row (including record-only rows), and the waterfall rows. It does not change SPLG capture or the audio path. Band modes already smooth each band with their own time constant; further spectrum averaging is optional. **Display smoothing** (`Settings → Display`) is a separate 5-point moving average of neighbouring display columns in the power domain; it is display-only and does not alter peak markers, inspection readouts, CSV or the waterfall. **Max-hold** is the opposite tool: it keeps the largest value seen in each display column, catching single-frame spurs while the noise floor creeps upward over time.

### Max-hold behaviour and caveats

- Max-hold is a per-column maximum of the displayed spectrum, accumulated while enabled. It **never decays**.
- For random noise the maximum of many frames is biased upward: for `M` independent frames of exponential-power noise the expected max is about `10·log10(ln M + 0.577)` dB above the mean — roughly +7 dB after 100 frames and +9 dB after 1000. Use max-hold to find intermittent spurs, then turn it off (or wait for a view reset) before judging the true noise floor.
- There is no time decay. The hold buffer is reset whenever the display map changes (any pan/zoom, or a double-tap view reset) and when the view width changes (e.g. rotation or a different waterfall fraction). Changing only the FFT size, window or filter does **not** clear it, so old peaks can linger — use double-tap reset (or disable max-hold) before judging a fresh floor.
- Because the hold is per display column (log-frequency columns widen at high frequencies), a held peak is shown at the column's maximum bin level.

### Loudness metering (LUFS)

The optional loudness meter reports BS.1770-4-style loudness, unweighted RMS and true peak from the **unfiltered** input:

- **K-weighting** is applied per sample, per channel: a high-shelf (f0 ≈ 1681.97 Hz, +4.0 dB, Q ≈ 0.707) followed by the RLB high-pass (f0 ≈ 38.14 Hz, Q ≈ 0.500), with coefficients computed for the actual sample rate. The core meter accepts 1–8 channels with per-channel weights (default mono `[1.0]`; stereo `[1.0, 1.0]`; 5.1 commonly `[1.0, 1.0, 1.0, 0.0, 1.41, 1.41]`). K-weighting is close to 0 dB at 1 kHz, so a 1 kHz mono sine reads nearly the same LUFS as its unweighted RMS level.
- **Windows**: 100 ms hops (`sampleRate / 10`); momentary = 400 ms, short-term = 3 s.
- **Integrated loudness** uses 100 ms mean-square blocks (75 % overlap with the 400 ms blocks): blocks below −70 LUFS are discarded (absolute gate), then blocks more than 10 LU below the mean of the remaining blocks are discarded (relative gate); the result is `−0.691 + 10·log10(meanSquare)` over the gated blocks. Values are accumulated in a 0.05-LU histogram.
- **RMS method**: `LoudnessMeter` also accumulates unweighted input over the same windows and reports integrated / momentary / short-term RMS in dBFS (the RMS denominator includes all channels). The footer shows I/S/M for the selected method; the CSV does not include loudness, true-peak or RMS columns.
- **True peak**: a per-channel 4× oversampling detector uses a fixed 48-tap windowed-sinc filter (12 taps per phase, Kaiser β = 8.6), combines the maximum interpolated magnitude with the raw sample magnitude, and takes the largest magnitude across channels. The footer appends `TP … dBTP` for either LUFS or RMS mode.
- The app's microphone, imported files and replay inputs are mono, so the app displays mono loudness; the core meter is ready for 1–8 weighted channels when multichannel input is added. It is not a substitute for a calibrated SPL meter.

### Recommended dB display window

Default is **0 to −120 dBFS** with a log frequency axis starting at 20 Hz. You can pinch vertically to zoom the dB span (20–150 dB) and pan it; double-tap resets the view.

| Goal | Suggested window | Reason |
|---|---|---|
| General view / finding loud events | 0 to −120 dBFS (default) | Sees clipping and quiet content together; grid step switches to 20–30 dB. |
| Reading the noise floor and weak spurs | −90 to −10, or −110 to −20 if your floor is very low | ~80–90 dB span keeps the floor visible with useful resolution. |
| Comparing two runs | Same top and bottom for both | Any change in window changes apparent prominence. |
| Checking AGC / pumping | 0 to −80, max-hold off | Watch whether the floor moves when the sound around it changes. |

Keep the floor visible on screen; if the bottom is well below the actual noise, the interesting weaker peaks are squeezed into a small part of the plot.

---

## 5. Peak interpolation and harmonic markers

### Peak readout

`PeakDetector` finds local maxima on the displayed spectrum (a bin at least as high as its right neighbour and strictly higher than its left), keeps the strongest `maxPeaks` (default 6, range 0–12), and restricts them to the visible range (20 Hz upward on screen; the CSV "top peak" starts at 40 Hz).

The reported frequency is refined by **parabolic interpolation in log magnitude** across the peak bin and its two neighbours: with levels `α`, `β`, `γ` (dB) of bins `k−1`, `k`, `k+1`,

`δ = 0.5 · (α − γ) / (α − 2β + γ)`, clamped to ±0.5 bin, and `f = (k + δ) · fs / N`.

- This is the standard quadratic interpolation of spectral peaks and is exact for a Gaussian-shaped peak (e.g. a Gaussian window) in the log domain. With other windows it is an approximation that works well for an isolated, high-SNR tone.
- Expect sub-bin accuracy: typically a fraction of a bin, often around 0.1 bin or better at high SNR. At 4096 / 48 kHz one bin is 11.7 Hz, so a clean tone can often be read to about 1 Hz. Treat digits beyond that as optimistic.
- **Only frequency is interpolated.** The displayed peak level is the peak bin's dB value, so scalloping loss still applies for non-flat-top windows. Use flat-top if the level matters more than the exact frequency.
- Interpolation becomes unreliable when two tones are closer than the window's main lobe (they form one merged, asymmetric peak), with very low SNR, or at the edges of the displayed range.

### Harmonic markers

When enabled, the app draws markers at integer multiples (orders 2–8) of an **inspected** peak frequency, limited to the visible frequency range. The markers are a visual aid, not a fit: they show where the harmonics *would* be if the inspected peak is the fundamental.

| Pattern | What it suggests | What to check |
|---|---|---|
| Equally spaced peaks at `f0, 2f0, 3f0, …`, decaying slowly | Periodic mechanical or switching source: fan (blade-pass), motor, pump, inverter, switching supply | Whether spacing is a blade-pass/mains multiple; which peak is actually the fundamental |
| Mains family at 50, 100, 150, 200, … Hz (or 60, 120, 180, …) | 50 Hz (or 60 Hz) power-related hum: transformer/magnetostriction, rectifier, grounding, wiring | 100 Hz vs 120 Hz identifies the supply; odd vs even family helps separate causes |
| Only odd harmonics (3, 5, 7, …) | Symmetric square-like waveform, some brush/relay/PWM sources | Real level of 3rd/5th versus noise floor |
| Strong even harmonics (2, 4, 6, …) | Asymmetry, half-wave rectification, clipping | Check input level for clipping; check 50/60 Hz vs 100/120 Hz |
| Tones at `f1 ± f2` or `f1 ± 2f2` | Intermodulation in a non-linear stage (speaker, amplifier, mic electronics) | Reduce level or change one source to see whether the products move |
| Harmonics that drift together | Speed- or load-dependent mechanical source | Record over time; compare with a known load change |

**Mains specifics.** Real line frequency varies slightly (often ±0.05 Hz around 50/60 Hz, and more on generators/inverters), so use the measured fundamental peak as the marker source. The app's 50 Hz and 60 Hz mains filters are fixed-frequency comb notches; if a hum harmonic falls outside one of their notches, it is still present (see §8). Note that 100 Hz and 120 Hz are the famous "transformer hum" frequencies (twice the line frequency, from magnetostriction), while the 50/60 Hz component itself may be weaker; both indicate a power-related source, and the 100 vs 120 Hz choice identifies the grid.

**Fan/coil examples.** Fan blade-pass frequency is roughly `RPM / 60 × blade count` (1200 rpm × 7 blades = 140 Hz), with harmonics and broadband air noise. Coil whine from electronics is usually a narrow tone or a harmonic family (often in the audible highs, roughly a few kHz to ~20 kHz on phones) that may shift or appear with load; check for a clean harmonic series before blaming the fan. Bearing defects often show non-integer multiples of shaft speed or sidebands, not a simple harmonic series.

---

## 6. Waterfall parameters

The waterfall keeps a **512-column × 512-row** history per level, with **12 levels**. Each column is a display frequency column (log or linear); its value is the maximum FFT bin inside that column's frequency interval, converted to dB. New rows arrive at the transform cadence.

- **Base time per row:** `interval_ms`. Each pyramid level `k` aggregates `2^k` base rows: `bucketMs = interval_ms × 2^k`. Aggregation is a **per-column maximum**, not an average.
- **What you see:** the app picks the finest level whose `bucketMs × 512 ≥ span` and draws `ceil(span / bucketMs)` rows (at most 512), newest at the top. Changing the span never clears data — it re-selects a level and rows from what is already buffered.
- **"No data" gaps:** zero is reserved for "no data" and is drawn as background. Short gaps (fewer than 512 rows at the active level) insert blank rows; longer breaks can reset that level's buffers. Blank bands therefore mean frames were missing (paused, stopped, or dropped), not silence.
- **Max aggregation:** a short transient inside a bucket still appears at its true peak level, but it is smeared across that whole bucket's time width and across the bucket's columns. The waterfall answers "what is the worst/strongest noise in this interval?", not "what is the average?".
- **Memory:** roughly 3 MiB for all levels, independent of the span.

Because the base row is the transform interval, the finest displayed resolution follows the settings: 25 ms base gives 12.8 s at level 0, so spans up to ~12.8 s get 25 ms rows; the default 30 s span uses 100 ms rows; 3600 s uses 12.8 s rows. The following table assumes a 25 ms interval:

| Span | Effective row bucket | Typical use |
|---|---|---|
| 5–15 s | 25 ms (level 0) | Intermittent ticks, relay clicks, fast whine changes; best time localisation. |
| 30 s (default) | 100 ms | General "what has been happening lately" view. |
| 60–300 s | 0.2–0.8 s | Mains hum stability, fan speed changes, device cycling. |
| 600–3600 s | 1.6–12.8 s | Long-term intermittent problems (e.g. occasional ticks, compressor cycles). A 1 s event occupies a whole row's time, though its level is preserved. |

### Recommended spans for noise hunting

- **Intermittent ticks or something you can trigger on demand:** 5–15 s. Start the waterfall, reproduce the noise, and look for a vertical stripe while the spectrum above shows its shape.
- **Finding a continuous or slowly varying whine:** 30–60 s, with a large FFT (8192–16384) and, if you have one, a short recording to review.
- **Tracking mains hum or a slowly changing speed:** 2–5 minutes, so drift and repetition are visible.
- **Overnight or long-term intermittent hunt:** 600–3600 s, accepting the coarser time axis; turn on the capture so you can replay the event.
- Keep the span matched to how often the event occurs relative to how long it lasts. A span that is far too long turns a brief event into an ambiguous one-or-two-row stripe; far too short and you miss the recurrence.
- Changing the **transform interval** changes the time granularity of newly pushed rows (and the finest base level); changing the **span** only changes what is displayed. Neither changes the FFT size, window or spectrum itself.

---

## 7. Colormaps

The waterfall maps each cell's level through a sequential colormap from the dB window (`bottomDb` … `topDb`, default −120 … 0 dBFS). Available maps: **Viridis, Magma, Inferno, Plasma, Roseus, Roseus (reversed), Gray**.

| Colormap | Character | Best for |
|---|---|---|
| **Roseus** | Sequential, dark-to-bright, designed for dark backgrounds | **Default on the dark theme**; everyday waterfall. |
| **Roseus reversed** | Same map reversed (light-to-dark) | **Default on the light theme**; keeps quiet values near the background. |
| Viridis | Perceptually uniform, dark blue → yellow, monotonic lightness | Cross-checking against other tools that use Viridis; colour-vision-friendly. |
| Magma / Inferno | Perceptually uniform, dark → warm bright | Emphasising strong peaks ("hot spots") while keeping weak detail visible. |
| Plasma | Perceptually uniform with a wider hue range | General alternative with a different visual feel. |
| Gray | Linear lightness, no hue | Printing/screenshots, colour-vision or display limitations; least "pop". |

### Why perceptual maps matter

- A good sequential map is **monotonically ordered in perceptual lightness**: brighter always means higher level. Then equal level differences look roughly equally different, and you do not see false ridges where the palette's lightness jumps. Matplotlib's guidance and Kovesi's work both make uniform lightness progression the key property; rainbow/jet-type maps fail this test and can hide or invent features.
- **Match the map to the background.** On a dark UI, a dark-starting map (Roseus, Viridis, Magma, Inferno, Plasma) makes "no signal" recede into the background and peaks glow. On a light UI the reversed Roseus does the same with a light low end. This is why the app's default switches with the theme.
- **The floor is the background.** If `bottomDb` is far below the real noise floor, most cells sit in one colour and detail is lost; raise the bottom (e.g. −90 or −80) for quiet rooms. If the top clips, strong whines saturate; raise `topDb` or keep 0 dBFS.
- **The waterfall shows bucket maxima**, so a bright pixel means "at least this loud at some moment in this time/frequency cell" — not the average. Frequency column aggregation is also max-based, so narrow peaks are not lost, but their position is quantised to the column.
- Colour appearance depends on screen brightness, gamma and ambient light, and phone screens vary. Do not compare absolute levels across screenshots taken on different displays; use the numeric peak readout in the spectrum above for level questions.
- Colormap credits: Viridis, Magma, Inferno and Plasma follow the matplotlib palette definitions (CC0; Viridis also by Eric Firing); Roseus is by Myungchul Keum (MIT, © 2021).

---

## 8. Filters

Filters are **RBJ audio-EQ-cookbook biquads** (digital IIR, bilinear-transform design). They run on the time-domain signal **before** the FFT, band analysis, level statistics, peaks and waterfall, so those parts of the analysis path see the filtered signal. Loudness, true peak and the SPLG/WAV capture use the unfiltered stream, so you can replay a capture later with a different filter. `Q` is the quality factor: roughly `f0 / (−3 dB bandwidth)`; higher Q is narrower and rings longer. The default low/high-pass Q is 0.7071 (maximally flat Butterworth-like).

| Preset | Implementation | Use it for | Caveats |
|---|---|---|---|
| None | No filter | **Measurement and raw inspection (default)** | — |
| DC blocker (5 Hz) | 2nd-order high-pass at 5 Hz, Q 0.7071 | Removing a DC offset/slow drift before RMS statistics | Slow settling; barely affects anything audible; separate from the per-frame DC subtraction, which only affects the spectrum. |
| High-pass 20 Hz | High-pass at 20 Hz, Q 0.7071 | Removing handling rumble, wind or subsonic humps | Removes genuine infrasonic/20 Hz content; phase shift and ringing around the cutoff; a hum at 50 Hz passes almost unaffected. |
| Low-pass 12 kHz | Low-pass at 12 kHz, Q 0.7071 | Reducing hiss when you care only about lower bands | Hides real high-frequency content (coil whine, SMPS tones, 15–20 kHz whine). **It is a no-op at 8 and 16 kHz** because 12 kHz ≥ 0.49·`fs`; the preset has no biquads there. |
| Speech band 300–3400 Hz | High-pass 300 Hz + low-pass 3400 Hz, Q 0.7071 | Checking a telephone/voice-band device | Hides mains hum and nearly all broadband noise around the voice band; unsuitable for general hunting. |
| Notch 50 Hz | Single notch at 50 Hz, Q 30 (≈1.7 Hz −3 dB width) | Removing one hum fundamental to look for weak neighbours | Narrow, but masks any real 50 Hz component; high-Q notch rings (time constant ≈ `Q/(π f0)` ≈ 0.19 s at 50 Hz) and shifts phase; does nothing to 100/150 Hz harmonics; no-op if 50 Hz ≥ 0.49·`fs`. |
| Notch 60 Hz | Single notch at 60 Hz, Q 30 (≈2.0 Hz width) | Same, for 60 Hz grids | Same caveats; ≈ 0.16 s time constant. |
| Mains hum filter (50 Hz + harmonics) | Notches at 50, 100, …, 400 Hz (up to 8 notches), Q 25 | Removing a whole hum comb to examine what is underneath | Covers only the first 8 harmonics (to 400 Hz); masks real signals on those lines; each notch rings (≈0.16 s at 50 Hz, ≈0.13 s at 60 Hz) and same-Q notches get wider at higher harmonics (2 Hz at 50 Hz, 16 Hz at 400 Hz); fixed frequency — a drifting generator hum escapes; not applied to the capture. |
| Mains hum filter (60 Hz + harmonics) | Notches at 60, 120, …, 480 Hz (up to 8 notches), Q 25 | Same, for 60 Hz grids | Same caveats; no-op for any harmonic at or above 0.49·`fs`. |

### Filter caveats

- **Do not filter data you may want to measure.** For any quantitative question about the source's spectrum (is the hum really there? how big is the 15 kHz whine?), leave the filter at None. Use a filter only when it helps you see something else, and compare against None before drawing conclusions. The unfiltered capture file exists precisely so you can revisit that decision.
- **Notches are not "transparent".** A narrow notch removes real signal at its centre, can ring after a transient, and introduces phase distortion; an impulse through a 50 Hz notch can look like a decaying 50 Hz oscillation. With high-Q notches at the mains harmonics, a sharp click can generate oscillatory "after-effects" across the notched frequencies. Low/high-pass biquads also shift phase near their cutoff and can ring slightly.
- **Not too narrow, not too wide.** A very narrow notch (very high Q) misses hum if the line frequency or a motor's speed drifts and rings longer; a wide notch removes more but distorts more and masks neighbours. The app's fixed values (Q 30 single, Q 25 comb) are a reasonable compromise for stable grids; don't expect them to follow a drifting inverter hum.
- **Comb depth and count are limited.** The mains-comb preset stops after 8 notches (up to 400/480 Hz) and naturally does nothing above Nyquist; hum harmonics at 500 Hz or 1 kHz are untouched. It also can't distinguish "hum" from a genuine 150 Hz mechanical tone.
- **The DC blocker is not the same as `subtractDc`.** `subtractDc` (on by default) removes the mean of each windowed frame just before the FFT and affects only the spectrum; the DC-block filter is an IIR high-pass in the time domain and affects what the level statistics and recorder-analysis path see. The WAV capture is never filtered.
- If the spectrum looks like it has a 50/60 Hz comb, try None first: the comb may be the real noise, not an artifact. Filters are for revealing what is behind strong interference, not for making measurements of that interference disappear.

---

## 9. Noise-hunting quick reference

Start from the defaults — **48 kHz, 4096, von Hann, 25 ms, 30 s span, Roseus (dark) / Roseus reversed (light), no filter** — then change one thing at a time. The table gives a good starting point per scenario; adjust after looking at the spectrum.

| Scenario | FFT size | Window | Interval | Sample rate | Waterfall span | Colormap | Filter | Notes |
|---|---|---|---|---|---|---|---|---|
| General / unknown noise | 4096 | von Hann | 25 ms | 48 kHz | 30 s | Roseus | None | Baseline; max-hold off when judging the floor |
| Fan / airflow / motor broadband | 4096–8192 | von Hann | 25–50 ms | 48 kHz | 30–60 s | Viridis | None (HP 20 Hz optional) | Look for blade-pass tones (`RPM/60 × blades`) plus broadband air noise |
| Coil whine / steady electronic whine | 8192–16384 | von Hann (Flat-top if level matters) | 25–50 ms | 48 kHz (96 kHz only if source and mic really exceed 24 kHz) | 30–60 s | Inferno | None | Enable harmonic markers; inspect above 12 kHz; check whether it changes with load |
| Mains hum and harmonics | 8192–16384 (or 4096 @ 16 kHz) | von Hann | 50–100 ms | 48 kHz or 16 kHz | 60–300 s | Roseus | None first; comb only to reveal other content | Check 50/60 Hz, 100/120 Hz, 150/180 Hz, …; 100 vs 120 Hz identifies the grid |
| Intermittent ticks / relay clicks / arcing | 1024–2048 | von Hann (Rectangular for sharp timing) | 10–15 ms | 48 kHz | 5–15 s | Roseus | None | Max-hold on; clicks look like vertical broadband stripes |
| Low-level spurs near a strong tone | 16384 | Blackman–Harris | 50–100 ms | 48 kHz | 30 s | Roseus | None | Wide main lobe merges close tones; accept the trade-off |
| High-frequency / "ultrasonic" check | 4096–8192 | von Hann | 25 ms | 96 kHz | 30 s | Roseus | None (do not use LP 12 kHz) | Verify the phone microphone actually responds above 24 kHz with a known source; expect little |
| Low-frequency hum / rumble | 4096–8192 | von Hann | 50 ms | 8 or 16 kHz | 60–300 s | Roseus | None; DC blocker or HP 20 Hz only if rumble dominates | Finer bins at low rate; watch phone mic roll-off |
| Telephone / voice-band device check | 4096 | von Hann | 25 ms | 48 kHz | 30 s | Roseus | Speech band | Only for 300–3400 Hz; hides everything else |
| Impulse response timing | 1024 | Rectangular or Hann | 10 ms | 48 kHz | 5–10 s | Roseus | None | Keep the event inside the frame and away from the edges; short frames localise in time |

Two practical habits: (1) turn **max-hold off** and look at the fresh trace when you want to know the true noise floor, then turn it on to catch intermittent spurs; (2) **record the capture** before changing filters or settings so you can replay the same event with different analysis settings and with the unfiltered signal.

---

## 10. Accuracy and limitations

- **Relative, not absolute.** Levels are dBFS relative to the ADC full scale. A phone's microphone sensitivity, gain, and audio-source processing are unknown, so without an external reference and a known microphone sensitivity you cannot convert to dB SPL. Compare relative changes (same device, source, settings, distance) rather than absolute numbers.
- **Phone microphones are not measurement microphones.** Their frequency response is not flat, they often roll off at low and/or high frequencies, and their self-noise limits the quietest detectable signal. A phone "noise floor" is the floor of the phone's microphone and capture path, not the room's true floor. 96 kHz mode may reveal little above 24 kHz because the mic and voice-oriented capture path are band-limited.
- **AGC, noise suppression and processing.** `DEFAULT`, `MIC`, `VOICE_COMMUNICATION` and `CAMCORDER` sources may apply automatic gain control, noise suppression, high-pass filtering or DC removal before the app receives samples. AGC makes the floor and peaks move with loudness; prefer `UNPROCESSED` where available and listen for pumping. Switching source changes the gain, so re-baseline.
- **Settings change the numbers.** Per-bin broadband levels scale with `fs/N` and window ENBW; doubling `N` lowers bin levels ~3 dB and doubling `fs` raises them ~3 dB. Tone levels are coherent-gain compensated but not scalloping compensated. Compare like with like.
- **Max-hold is biased upward.** It never decays and rises above the average noise floor statistically (roughly +7 dB after 100 independent frames, +9 dB after 1000). It is a detector for intermittent events, not a floor estimator. It clears on a pan/zoom or double-tap reset and on a view-width change, but not on an FFT-size/window/filter change alone.
- **Waterfall resolution limits.** Times are quantised by the row bucket (e.g. 100 ms at the default 30 s span; 12.8 s at 3600 s); each cell is a maximum, not an average; 512 columns quantise frequency (use the spectrum's peak readout for exact frequencies); missing data is drawn as background.
- **Interpolation and harmonic markers are aids.** Parabolic interpolation assumes an isolated, well-resolved peak; the markers assume the inspected peak is the fundamental. Treat both as hypotheses to verify, not measurements.
- **Filters alter what you measure.** IIR notches/HP/LP have non-linear phase and ring; they precede the FFT and statistics. The capture file is unfiltered, which is the safest data to keep.
- **Other real-world effects.** Clipping creates false harmonics; wind/handling noise and reflections from the phone body affect the spectrum; air absorption and source directivity matter at high frequencies; ambient temperature affects microphone behaviour. For serious measurement, use a calibrated microphone and ADC with a known response, and record the setup.

---

## 11. Glossary

| Term | Meaning |
|---|---|
| dBFS | Decibels relative to digital full scale. In this app, 0 dBFS in the spectrum is a full-scale sine at a bin centre; the app's levels are not dB SPL. |
| Bin | One FFT output; spans `fs/N` Hz. |
| Bin width (`Δf`) | `fs / N`, in Hz. |
| FFT size (`N`) | Number of samples per FFT frame; trades frequency resolution against frame duration/CPU. |
| Frame duration | `N / fs`; how much time one spectrum covers. |
| Transform interval / hop | Time (or samples) between successive frames; `hop = fs·interval_ms/1000`, clamped to `[64, N]`. |
| Overlap | `1 − hop/N`; shares samples between frames; does not average noise by itself. |
| Window | Taper applied to a frame to reduce spectral leakage. |
| Main lobe / sidelobe | Central peak / surrounding leakage lobes of a windowed tone. |
| Scalloping loss | Level drop when a tone lies between bins (not corrected by the app). |
| Coherent gain | Amplitude loss from windowing; the app divides by the coefficient sum to normalise it. |
| ENBW | Equivalent noise bandwidth: how many bins of white noise a windowed bin collects. |
| Noise floor | The quiet-bin level; here the 20th percentile of bins from 40 Hz to Nyquist (CSV statistic). |
| Max-hold | Per-column maximum over time; catches intermittent spurs but creeps upward. |
| Waterfall level / bucket | History pyramid level; bucket = `interval_ms × 2^level`, aggregated by per-column max. |
| Colormap | Palette mapping dB level to colour; app offers sequential perceptual maps plus Roseus and Gray. |
| Q | Quality factor; notch −3 dB bandwidth ≈ `f0 / Q`; higher Q = narrower and more ring. |
| Biquad | Second-order digital filter section; the app's filters use RBJ cookbook coefficients. |
| Nyquist frequency | `fs / 2`; highest observable frequency. |
| Aliasing | Content above `fs/2` folding back as false tones when not removed by an anti-alias filter. |
| AGC | Automatic gain control: automatic level adjustment in the capture path that can hide real level differences. |
| Harmonic / fundamental | Integer multiple of a fundamental frequency / the base tone. |
| Peak interpolation | Estimating a tone's true frequency between bins, here a parabola through three log-magnitude bins. |

---

## 12. References

1. F. J. Harris, "On the use of windows for harmonic analysis with the discrete Fourier transform," *Proceedings of the IEEE*, vol. 66, no. 1, pp. 51–83, 1978. https://doi.org/10.1109/PROC.1978.10837
2. G. Heinzel, A. Rüdiger, R. Schilling, "Spectrum and spectral density estimation by the DFT, including a comprehensive list of window functions and some new flat-top windows," 2002. https://holometer.fnal.gov/GH_FFT.pdf
3. A. D'Antona, C. Ferrero, *Digital Signal Processing for Measurement Systems*, Springer, 2006, p. 70. https://doi.org/10.1007/0-387-28666-7
4. SciPy, `scipy.signal.windows.flattop` documentation. https://docs.scipy.org/doc/scipy/reference/generated/scipy.signal.windows.flattop.html
5. SciPy, `scipy.signal.iirnotch` documentation. https://docs.scipy.org/doc/scipy/reference/generated/scipy.signal.iirnotch.html
6. J. O. Smith III, *Spectral Audio Signal Processing* (W3K, 2011), "Quadratic Interpolation of Spectral Peaks." https://ccrma.stanford.edu/~jos/sasp/Quadratic_Interpolation_Spectral_Peaks.html
7. R. Bristow-Johnson, "Audio EQ Cookbook." https://webaudio.github.io/Audio-EQ-Cookbook/audio-eq-cookbook.html
8. National Instruments, "Understanding FFTs and Windowing." https://www.ni.com/en/shop/data-acquisition/measurement-fundamentals/analog-fundamentals/understanding-ffts-and-windowing.html
9. Matplotlib, "Choosing Colormaps in Matplotlib." https://matplotlib.org/stable/users/explain/colors/colormaps.html
10. P. Kovesi, "Good Colour Maps: How to Design Them," arXiv:1509.03700, 2015. https://arxiv.org/abs/1509.03700
11. F. Crameri, G. E. Shephard, P. J. Heron, "The misuse of colour in science communication," *Nature Communications*, vol. 11, 5444, 2020. https://doi.org/10.1038/s41467-020-19160-7
12. Android Developers, `AudioRecord` reference. https://developer.android.com/reference/android/media/AudioRecord
13. Android Developers, `MediaRecorder.AudioSource` reference. https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
14. Audio Engineering Society, AES17-2015, "AES standard method for digital audio engineering — Measurement of digital audio equipment." https://www.aes.org/standards/
15. International Telecommunication Union, Recommendation ITU-R BS.1770-4, "Algorithms to measure audio programme loudness and true-peak audio level," 2015. https://www.itu.int/rec/R-REC-BS.1770/en

*Window figures were computed from the exact coefficients in `WindowFunction.kt`; window choices follow the classic references above (Harris 1978; Heinzel et al. 2002) and the practical recommendations of NI's application note. The app's noise-hunting, waterfall, loudness and filter behaviour described here is taken from the implementation source files linked at the top of this document.*
