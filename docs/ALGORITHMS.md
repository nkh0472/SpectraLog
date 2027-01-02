English | [简体中文](zh-CN/ALGORITHMS.md)

# Spectral Analysis Algorithms — A Practical Guide

[Windows](#1-window-functions) · [Resolution](#2-fft-size-sample-rate-and-time-resolution) · [Levels](#4-reading-levels-dbfs-noise-floor-averaging-and-max-hold) · [Waterfall](#6-waterfall-parameters) · [Filters](#8-filters) · [Glossary](#12-glossary) · [References](#13-references)

SpectraLog turns microphone audio into a live spectrum and a scrolling waterfall. This guide explains what each analysis option does, how it changes what you see, and which values are a good starting point when you are hunting noise with a phone. It is written for both users and developers; numerical examples assume the conditions stated in each section.

> **Signal path.** Microphone → `AudioRecord` (mono PCM 16-bit) → unfiltered `LoudnessMeter` (LUFS/RMS/true peak) and SPLG capture; the same stream feeds optional time-domain filtering → either a windowed `N`-sample frame → optional windowed-mean removal → FFT, or a filtered hop → band analyzer → optional `SpectrumAverager` → dBFS → spectrum trace, peaks, CSV and waterfall. Max-hold and the display-only trace smoothing are display overlays only. The capture file (SPLG, and any WAV exported from it) is written **before** the filter and always contains unfiltered audio; the spectrum, CSV statistics, band analysis and scope use the filtered signal, while loudness and true peak use the unfiltered signal. dBFS is relative to digital full scale, **not** a calibrated sound pressure level.

Implementation reference for developers: [WindowFunction.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/WindowFunction.kt), [SpectrumAnalyzer.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzer.kt), [PeakDetector.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/PeakDetector.kt), [SignalFilter.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/SignalFilter.kt), [DisplayMap.kt](../core/src/main/kotlin/dev/spectralog/core/dsp/DisplayMap.kt), [Waterfall.kt](../app/src/main/kotlin/dev/spectralog/app/Waterfall.kt), [AnalysisSession.kt](../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt).

### 0.1 Interpreting differences between estimates

[Measurement checks](https://github.com/nkh0472/SpectraLog/blob/main/docs/VALIDATION.md) gives controlled inputs, predicted readings and reference methods. Use the following distinctions before comparing estimates.

- **DC removal.** Let `y = wx`. Subtracting `mean(y)` changes only DFT bin zero in exact arithmetic, since the DFT of a constant vanishes at the other integer bins. A sensor bias `b` contributes `bW[k]` after windowing. Its nonzero-bin leakage survives this operation. Use the time-domain DC blocker to investigate low-frequency bias and allow filter transients to settle.
- **Resolution.** For a tone at fractional bin offset δ the response follows the shifted window transform `W(k−δ)` together with its negative-frequency image. Null spacing characterizes one response. Resolving a pair also depends on level ratio, phase and noise. A sub-bin peak estimate cannot establish a second component.
- **Power averaging.** Equal-duration observations of −20 and −40 dBFS yield `10 log10((0.01 + 0.0001)/2) ≈ −22.97 dBFS` under power averaging. The arithmetic mean of the dB values is −30 dBFS. Neither operation on a CSV spectral peak reconstructs broadband Leq, since the winning frequency can change from frame to frame.
- **Difference plots.** A +6 dB change corresponds to about twice the amplitude or four times the power at the same reference. Subtracting levels gives a ratio. It does not isolate a source. Independent stationary powers can be subtracted in linear units only under assumptions such as a stable background, uncorrelated signals and a positive residual. For a 1 dB total increase the residual is only `10^0.1 − 1 ≈ 0.259` times background power, so small baseline drift has a large effect.

### 0.2 Signal model and normalization conventions

The analysis starts from real, discrete-time samples `x[n]` at rate `fs`, grouped into frames of `N` samples. With the window `w[n]` applied first, the app computes the DFT

`X[k] = Σ_{n=0}^{N−1} w[n]·x[n]·e^(−j2πkn/N)`, for `k = 0 … N/2`,

and, when `subtractDc` is on, removes the mean of the **windowed** frame before the transform. For real input `X[N−k] = X[k]*`, so only the non-negative frequencies are kept.

**Amplitude calibration.** Let `G = Σ w[n]` be the coherent sum. For `0 < k < N/2` the analyzer reports `A_k = 2·|X[k]| / G`; the DC and Nyquist bins use `A_0 = |X[0]| / G` and `A_{N/2} = |X[N/2]| / G`, because their positive- and negative-frequency halves coincide instead of being distinct. `A_k` is the **peak amplitude** of an equivalent sinusoid, not its RMS value. The displayed level is `L_k = 20·log10(A_k)`, clamped below at −140 dBFS. A full-scale sine exactly on bin `k` therefore reads `A_k = 1` and 0 dBFS; its RMS value is `1/√2`, i.e. −3.01 dBFS, which is what `LevelStats` reports. The clamp means that "silence" in a frame is a floor value, never −∞.

**Power convention.** An amplitude-calibrated level carries mean-square power `P_k = A_k² / 2 = 10^(L_k/10) / 2` when it is treated as noise. The PSD and band-power helpers apply this `/2` to every bin, including DC and Nyquist (whose amplitude normalization above is not doubled); those two bins are therefore half-power conventions, a negligible effect for the default 40 Hz lower bound but part of the definition. `SpectrumAverager` instead averages `10^(L_k/10)` directly, which is the same up to the constant factor `1/2` and does not change a power ratio.

**Windows and ENBW.** With coherent gain in amplitude `CG = G / N`, the equivalent noise bandwidth is

`ENBW_bins = N·Σ w[n]² / (Σ w[n])²`, and `ENBW_Hz = ENBW_bins·fs/N`.

For a bin-centred tone the window only scales the peak bin by `G`, so dividing by `G` recovers `A`. For stationary white noise of per-sample variance `σ²`, `E|X[k]|² = σ²·Σw²`, and the amplitude-normalized bin power is `E[P_k] = 2·σ²·ENBW_bins/N`. Relative to a rectangular window, a window with `ENBW_bins > 1` therefore raises every white-noise bin by `10·log10(ENBW_bins)` dB while leaving a bin-centred tone at 0 dBFS. A single-bin periodogram is not a consistent noise estimate: its variance is of the same order as its mean, which is why averaging in §4 is a statistical necessity, not cosmetic smoothing.

**What this is not.** These definitions describe the digital signal at the `AudioRecord` interface. They do not include microphone sensitivity, gain, or the phone's capture processing, so every dBFS number is relative to ADC full scale and has no calibrated dB SPL meaning (see §11).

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

### 1.1 What the columns mean

- **Main lobe (null-to-null):** width of the central peak in FFT bins. This is a single-tone width, not a universal two-tone separation threshold. In Hz, multiply by `fs / N` (for Hann, 4 bins = 46.9 Hz at 4096 points / 48 kHz).
- **Highest sidelobe:** leakage floor from a single strong tone far from the peak. This is why Blackman–Harris exposes spurs that Hann hides.
- **Scalloping loss:** how far a pure tone reads below its true level when it sits halfway between two bins (up to the listed dB; best case is 0 dB at a bin centre). The app compensates for **coherent gain**, not for scalloping — see below.
- **Coherent gain:** the factor by which the window lowers the summed amplitude of a stationary tone (Hann: −6 dB). The app divides each magnitude by the window's coefficient sum, so a full-scale sine at a bin centre reads 0 dBFS with every window. Without that normalisation a Hann-windowed tone would read about 6 dB too low.
- **ENBW (equivalent noise bandwidth):** how much noise power a single bin collects, in bins. With coherent-gain normalisation, white-noise bins read `10·log10(ENBW)` higher than a rectangular bin (Hann +1.76 dB, Blackman–Harris +3.0 dB, flat-top +5.8 dB). This is normal; it affects noise-floor readings, not tone levels.

**Window preview metrics in Settings.** The window preview shows the coherent gain `CG = Σw[n] / N` (linear; a symmetric Hann window gives 0.5, i.e. −6.02 dB) and the equivalent noise bandwidth `ENBW = N · Σw[n]² / (Σw[n])²` in bins (1.5 bins for Hann), computed from the same coefficients the analyzer uses.

### 1.2 Choosing a window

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

**FFT frequency range.** FFT display and live analysis follow the selected sample rate up to Nyquist (`fs/2`): 48 kHz still stops at 24 kHz, 96 kHz extends to 48 kHz, and 192 kHz is accepted by the policy and grid though device validation is pending. The CQT and 1/3-octave band modes are unchanged: their band centres stop at `min(20 kHz, 0.45·fs)`, so their data ceiling is about 20 kHz even though the axis default remains `min(24 kHz, fs/2)`.

Three numbers describe every frame:

| Quantity | Formula | Meaning |
|---|---|---|
| Bin spacing `Δf` | `fs / N` | Distance between adjacent frequency bins; the raw frequency grid. |
| Frame duration `T` | `N / fs` | How much time each spectrum averages. Sets the time smearing of transients. |
| Update cadence | `hop / fs` | How often a new spectrum is computed. `hop = (fs · interval_ms / 1000)` clamped to `[64, N]`. |
| Overlap | `1 − hop / N` | With the defaults (4096 @ 48 kHz, 25 ms) `hop = 1200`, overlap ≈ 70.7%. |

The three quantities are linked exactly by `Δf·T = 1`: a finer frequency grid always costs a longer frame. A window widens the main lobe beyond the raw 2-bin width, so the practical resolution is closer to `MLW_bins·Δf` than to `Δf`; the ENBW is the width that would pass the same white-noise power (see the signal model above and §1). For stationary Gaussian noise, the DFT bins of one frame are approximately independent, but overlapping frames share samples, so the effective number of independent frames is smaller than the number averaged.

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

### 2.1 Recommended combos

- **General default:** 48 kHz, 4096, von Hann, 25 ms. ~11.7 Hz bins, 85 ms frame, 40 updates/s.
- **Noise hunting with fine detail:** 48 kHz, 8192–16384, Hann; 25–50 ms interval. Use 16384 when you need to separate hum harmonics or a tone from a close neighbour; expect each frame to smear anything shorter than its 341 ms length.
- **Fast intermittent clicks:** 48 kHz, 512–2048, 10–15 ms interval, short waterfall span. Short frames keep a click sharp in time; long frames average it away and can hide its true level.
- **Accuracy of a stable tone's level:** 48 kHz, 8192 or 16384, **Flat-top**; the wide main lobe is acceptable because the tone is steady and isolated enough.

### 2.2 "Transform interval" and overlap

The interval setting is the **hop**, not a hard display refresh limit. The session reads `hop` samples per loop and analyzes every hop once the ring buffer is full. Consequences:

- With 4096 @ 48 kHz and 25 ms, a new spectrum is produced every 25 ms even though each frame covers 85.3 ms (70.7% overlap). This makes the trace and waterfall smooth; overlap alone does **not** average noise (see §4 for analyzer-level averaging).
- If the requested hop exceeds the frame length, it is clamped to `N`, so the update cadence becomes the frame duration `N/fs`. Example: 512 @ 48 kHz (10.7 ms frame) with a 25 ms setting still updates every 10.7 ms. Set the interval to at least the frame duration when you want to slow things down with a small FFT — or simply pick a larger FFT.
- **Interval guidance:** 10–15 ms for clicks, sweeps and fast response (higher CPU, battery, heat); 25 ms default; 50–100 ms for slow, steady noise, hum studies and long sessions on battery. Frame averaging is controlled separately by **Spectrum averaging**; overlap alone mostly affects visual smoothness and waterfall density.
- For waterfall time span, `interval × 512` is the base history capacity per pyramid level. 25 ms gives 12.8 s at the finest level; the waterfall switches to coarser levels automatically (see §6).

### 2.3 1/3-octave and Constant-Q band analysis

The FFT modes above divide the spectrum into equal-width bins. For noise, hum and tonal-balance work, a logarithmic filter-bank view is often easier to read. **Settings → Analysis mode** offers two band modes in addition to FFT:

- **1/3 octave** (`THIRD_OCTAVE`): the 31 nominal IEC-style band centres from 20 Hz to 20 kHz, clamped below `0.45·fs` (at 48 kHz all 31 bands are present; at 8 kHz the highest is 3.15 kHz). Each band is an RBJ band-pass with `Q ≈ 4.32`. The centres and Q are fixed by IEC 61260-1 and are not user-tunable.
- **Constant-Q** (`CQT`): `B` logarithmically spaced bands per octave from 20 Hz up to `min(20 kHz, 0.45·fs)`, where **Settings → Bins per octave** (Professional) offers 12, 24 (default) or 48 — 240 bands at 24 BPO and 48 kHz, 120 at 12 BPO, 480 at 48 BPO — with `Q = 1 / (2^(1/B) − 1)` (≈ 16.8 at 12 BPO, ≈ 34.1 at 24, ≈ 68.8 at 48). Low frequencies are resolved more finely.

Both modes run one band-pass filter per band on every analysis hop, average the squared filter output over the hop, smooth it with a per-band time constant (`max(20 ms, Q/(π f))`), and show the result in dBFS. A full-scale sine exactly at a band centre reads 0 dBFS; a tone halfway between two CQT centres reads lower (for example about −14.6 dB for 1 kHz at 48 kHz), which is a bin-centre effect rather than a level error.

**Band-filter theory.** The 1/3-octave bands use the nominal centres of IEC 61260-1 [23] with edges `f0·2^(±1/6)`, so `Q = 1 / (2^(1/6) − 2^(−1/6)) ≈ 4.32`; the Constant-Q bank uses `B` logarithmically spaced bands per octave (12, 24 or 48) and `Q = 1 / (2^(1/B) − 1)` (≈ 34.1 at `B = 24`) [18]. Each band is an independent RBJ band-pass biquad, so the bank is not an orthogonal transform and the band powers do not sum to the total power: adjacent bands overlap (CQT heavily), and energy near a band edge is counted by more than one band. A sine at a band centre is weighted by the filter's peak gain, not integrated over the band.

The displayed level is amplitude-like: the hop mean square of the filter output is multiplied by 2 before the square root, so a full-scale sine at a band centre reads 0 dBFS. `BandPowerIntegrator`, by contrast, reports an RMS power level for the same sine of about −3.01 dBFS; the 3.01 dB difference follows from the amplitude-style and RMS level conventions. The one-pole envelope smoothing time constant `max(20 ms, Q/(π f))` comes from the filter ring time `Q/(π f0)`: it is short at high frequencies but long at the bottom of the CQT bank (at 20 Hz, about 0.27 s for 48 BPO, 0.54 s for 24 BPO and 1.08 s for 12 BPO), so transients there are smeared over hundreds of milliseconds to a second. Band modes apply no FFT window, ENBW correction, window gain or per-frame DC removal; their time response and edge leakage are those of the IIR filters.

Use FFT for transient timing, precise peak frequencies and Flat-top amplitude work. Use 1/3 octave for general noise comparison and familiar acoustic bands; use Constant-Q when low-frequency harmonic detail matters. FFT size, window function and DC subtraction do not apply in band modes; the transform interval, analysis filter, max-hold, peaks, harmonic markers and waterfall still do. Changing the mode restarts an active capture, and record-only mode keeps using FFT for the per-second CSV statistics.

**Mode-specific settings and frequency-axis ticks.** FFT-size, window and Subtract-DC controls appear only in FFT mode; **Bins per octave** and **A4 reference frequency (Hz)** appear only in Constant-Q mode. The A4 reference (400–480 Hz, default 440 Hz) is display-only: it shifts the note-name tick labels on the Constant-Q frequency axis (C0–C11, twelve-tone equal temperament, `f = A4 · 2^((midi − 69)/12)`, only C notes labelled) and does not move band centres or change any level. The spectrum frequency axis is a display-layer concern chosen per mode: the generic frequency grid in FFT, the 31 IEC nominal centres in 1/3 octave, and C0–C11 note ticks in Constant-Q, each note tick now carrying a smaller frequency sub-label beneath it (`SpectrumAxisFormat.cqtHz`: one decimal below 1 kHz such as `261.6 Hz`, up to two decimals in kHz with trailing zeros trimmed such as `1.05k`). Collision avoidance uses the wider of the note and frequency labels, the top inset grows in Constant-Q, and tick labels never alter the analysis bands or CSV columns.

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

### 3.1 Why 48 kHz is the default — and when higher or lower helps

- **Default 48 kHz.** It covers the full audible band and leaves headroom above 20 kHz for the device's anti-alias roll-off. At the same FFT size it has 24 kHz Nyquist; at 4096 points that is 11.7 Hz bins.
- **44.1 kHz.** Use only if the device refuses 48 kHz, if you want to match a CD-rate recording, or as a fallback. Android's `AudioRecord` documents 44.1 kHz as the only rate guaranteed to work on all devices; other rates are best-effort.
- **96 kHz.** Helpful only when the acoustic source and microphone genuinely extend above 24 kHz (ultrasonic cleaners, some switching electronics, bat/ultrasound work with a suitable mic). Most phone MEMS microphones and voice-oriented capture paths roll off at or below the audible top, and even when 96 kHz is accepted the extra band is often the device's own noise, ADC images or aliasing. It also doubles storage and FFT cost, and at the same `N` doubles bin spacing — you would need `2N` points to keep the same resolution.
- **8/16 kHz.** Great when you only care below 4/8 kHz (mains hum, rumble). Lower `fs` gives finer bins for the same `N` (e.g. 4096 @ 8 kHz = 1.95 Hz) and half the sample data. Check that the device's 8/16 kHz path is not heavily filtered or resampled.
- **Anti-alias filters.** The phone's ADC/capture chain normally low-passes before decimating, and the app adds none because it does not change the sample rate. That filter's passband/roll-off is device-specific; if you see unexplained tones, suspect aliasing from content near or above `fs/2`. Whenever possible, capture at 48 kHz and inspect, rather than relying on a low-rate path for high-frequency questions.

### 3.2 Android audio sources

The `AudioRecord` source changes the gain and processing applied *before* the app sees the samples. Behaviour is device-dependent; Android documents the intent of each constant.

| Source (app option) | Generally means | For noise hunting |
|---|---|---|
| `UNPROCESSED` | Raw microphone path if the device supports it; otherwise falls back to `DEFAULT` behaviour | **Preferred when available** — least chance of AGC, noise suppression or an extra high-pass. Verify the floor doesn't pump when you speak. |
| `DEFAULT` | Device default; may include AGC, noise suppression, DC removal | App default. Convenient, but processing can hide low-level or low-frequency content. |
| `MIC` | Microphone source, possibly with the same device processing as `DEFAULT` | Try if `UNPROCESSED` is unavailable or silent. |
| `VOICE_RECOGNITION` | Tuned for voice recognition; may have less aggressive processing than voice-communication | Not normally for measurement. |
| `VOICE_COMMUNICATION` | Voice-communication tuning; typically applies echo cancellation and AGC | Avoid for measurement; AGC will erase level differences. |
| `CAMCORDER` | Camcorder-style capture path | Avoid unless testing that path. |

The app stores 16-bit PCM. Normalized to full scale, one LSB is `2^(−15)` (−90.3 dBFS), and uniform quantization noise has RMS `q/√12`, about −101 dBFS; the familiar ≈98 dB figure (`6.02·16 + 1.76`) is the signal-to-noise ratio of a full-scale sine relative to that noise, not the noise level relative to 0 dBFS. Keep the loudest peak below 0 dBFS — clipping folds energy into false harmonics.

---

## 4. Reading levels: dBFS, noise floor, averaging and max-hold

### 4.1 dBFS conventions in this app

- **Spectrum bins:** magnitudes are scaled so a sine wave at full scale, exactly on a bin centre, reads **0 dBFS** for every window (the coherent-gain compensation). This is the peak amplitude of the sine, not its RMS.
- **Level statistics (`LevelStats`):** RMS and sample peak of the time-domain block. The same full-scale sine gives **RMS −3.01 dBFS** and **peak 0 dBFS**. CSV rows are produced about once per second.
- **Display floors:** the spectrum's lowest value is clamped at −140 dBFS, the level statistics at −160 dBFS. Hitting these floors means you are at the display limit, not necessarily at a real signal.
- **Not SPL.** 0 dBFS is the ADC's digital ceiling. Microphone sensitivity, phone gain, and audio-source processing are unknown and vary between devices and runs. dBFS lets you compare relative levels reliably (same device, same source, same settings); it does **not** give calibrated dB SPL without an external reference.

### 4.2 Noise floor statistics

The CSV `noiseFloorDb` column is the **20th percentile** of spectrum bins between 40 Hz and Nyquist, recomputed from the filtered signal around once per second. It is a robust "quiet-bin level", not the total noise power and not A-weighted.

- Because it comes from bins, it scales with resolution: for white noise the per-bin level is `PSD × ENBW_bins × fs/N`. Doubling `N` lowers each bin by ~3 dB; doubling `fs` raises each bin by ~3 dB. Hann adds `10·log10(1.5) ≈ +1.76 dB` compared with rectangular.
- Therefore compare noise floors only at the same `fs`, `N`, window, source and filter. Do not compare a 4096-point floor with an 8192-point floor and conclude the noise changed.
- Narrowband interference (hum, whine) does not move the 20th percentile much; broadband hiss does.

### 4.3 PSD noise floor, band power and robust statistics

The core library also exposes three absolute-level helpers for future UI/CSV integration. They are not part of the current statistics CSV columns, and they use the same `SpectrumFrame` output as the display (including the analyzer's −140 dBFS floor, so an all-silence frame returns finite floor-limited values rather than −∞).

- **PSD noise floor (`psdNoiseFloor`)**: only defined for a uniform FFT frame. The caller must pass the same `WindowFunction` used to produce the frame. Convert each bin's amplitude-style dBFS to RMS power `10^(dB/10) / 2`, average over bin centres inside `[minHz, maxHz]`, and divide by `ENBW_bins × fs/N`; the result is `dBFS/Hz`. For ideal white noise with variance σ² the expected value is `10·log10(2σ²/fs)`, independent of `N` and the window. A single tone is rejected with `TONAL_SPECTRUM` and an explicit hint when spectral flatness is below 0.15 **and** fewer than half the bins are within 20 dB of the peak; this is a guard, not a general tone detector. Empty, non-finite, non-uniform or zero-power inputs return an applicable/reason/hint result instead of throwing.
- **Band-integrated level (`BandPowerIntegrator`)**: sums the same RMS bin powers for bin centres inside each band and divides by `ENBW_bins`, returning RMS dBFS. For a full-scale sine whose main lobe fits in the band this reads about **−3.01 dBFS**, whereas the existing RBJ band filters report a bin-centre sine at **0 dBFS** (amplitude-style); the two conventions coexist and must not be compared without that 3 dB offset. `thirdOctaveBands` uses the 20 Hz–20 kHz nominal centre grid clipped to `0.45·fs` and edges `centre × 2^(±1/6)` (upper edge clipped to Nyquist); bands with no eligible bin return `null`. Integration uses hard bin-centre membership with no filter skirts, leakage correction or time smoothing, and requires a uniform FFT frame.
- **Robust noise-floor statistics (`robustNoiseFloorStats`)**: returns the 10th/20th/50th/90th percentiles and raw MAD (`median(|x − median|)`) over finite in-band bins. Percentiles use `sorted[floor(n·p)]` clamped to the array, so p20 matches the existing `noiseFloorDb` for the same bin set. The API supports both uniform FFT and band frames; for uniform frames membership is centre-based, so it can differ at the DC/band edges from the legacy `noiseFloorDb` mapping. The legacy CSV column is unchanged.

### 4.4 Statistical model behind the numbers

The values above are estimates of a stochastic quantity, not exact samples of a fixed spectrum. Under the usual assumptions — stationary, approximately Gaussian broadband noise, one frame analysed with a fixed window — each one-sided periodogram bin power behaves approximately like an exponential random variable with mean `μ`: its standard deviation equals its mean, and a single-frame dB level has standard deviation about 5.6 dB. A raw FFT trace looks ragged even for perfectly steady white noise for this reason.

- **Averaging.** The mean of `K` independent exponential bin powers has mean `μ` and variance `μ²/K`, so the dB standard deviation is about 5.6 dB for a single periodogram and approaches `4.34/√K` dB as K grows, not `10·log10(K)` reduction. The arithmetic power mean is unbiased in power; converting it to dB has a small negative bias for small K. Overlap correlates frames, so the effective K is smaller than the number of frames averaged. Averaging short, overlapped, windowed periodograms is Welch's method [16].
- **Percentile noise floor.** Because logarithm is monotonic, a percentile of the dB bins is the same order statistic as of the powers. For exponential power the p quantile is `−μ·ln(1−p)`, so the 20th percentile is `0.223·μ`, about 6.5 dB below the mean bin power. It is a quiet-bin statistic, not the total noise power; a sloping noise floor biases which bins are "quiet".
- **Lower-index percentiles and MAD.** In `RobustNoiseFloor` and the legacy noise-floor statistic, percentiles are order statistics at index `floor(n·p)` (clamped), not interpolated quantiles. `madDb` is `median(|x − median(x)|)` in dB, unscaled; for Gaussian x the usual consistency factor is `σ ≈ 1.4826·MAD` [19]. The MAD tolerates close to half the bins being outliers, but with the analyzer floor clamp many bins can sit exactly at −140 dBFS, making the median and MAD look artificially small.
- **PSD and band power.** With `P_k = 10^(L_k/10)/2` and `ENBW_bins` as defined earlier, `psdNoiseFloor` computes `mean(P_k)/(ENBW_bins·fs/N)`: a one-sided PSD estimate that assumes the in-band noise is stationary and flat enough for window leakage to average out. For white noise of variance σ² its expectation is `2σ²/fs`, independent of `N` and window. `BandPowerIntegrator` sums the same `P_k` over in-band bins and divides by `ENBW_bins`, estimating RMS power in the band; for flat noise over a band of width `W` the expectation is `2σ²W/fs`. A full-scale sine whose main lobe falls entirely inside the band yields `10·log10(1/2) = −3.01 dBFS` under this RMS convention. Both helpers are only as good as their assumptions: hard bin-centre membership ignores filter skirts, leakage and non-stationarity, and the PSD tonal guard (flatness < 0.15 and fewer than 50% of bins within 20 dB of the peak) rejects obvious line spectra but is not a general tone detector.
- **Max-hold.** For `M` independent exponential bin powers the expected maximum is `μ·(ln M + γ)` (`γ = 0.577…`), so the maximum's power exceeds the mean power by about `10·log10(ln M + γ)` dB: 7.1 dB for M=100 and 8.7 dB for M=1000. This creep is an order statistic, not drift in the instrument. Correlated or partially overlapping frames reduce the effective M; a slow amplitude envelope can dominate the maximum before statistics do.

### 4.5 Spectrum averaging and display smoothing

**Settings → Analysis → Spectrum averaging** controls analyzer-level averaging. It works on the linear power of each spectrum frame and preserves the frame metadata:

- **Off** shows each frame as computed.
- **Power average** keeps a sliding window of the most recent 2–32 frames and averages their linear power. Averaging over K independent frames reduces the power variance by about `1/K`; the dB standard deviation (about 5.6 dB for one frame) shrinks as `1/√K` — toward `4.34/√K` dB — not by `10·log10(K)`. The floor becomes smoother and low-level continuous features emerge. Overlapping frames are correlated, so near-independent noise estimates need a hop near `N/2` or `N`, and the variance reduction is then less than K. The response time is roughly `(frames − 1) × interval`. Averaging also hides intermittent spurs — use max-hold for those.
- **Exponential** is a time-based EMA of linear power with `alpha = 1 − exp(−dt/τ)` (τ = 50–10000 ms). About 63% of a step is shown after one time constant; longer values smooth more and lag more. It adapts to irregular frame timing.

The averager affects the displayed spectrum and peaks, every CSV row (including record-only rows), and the waterfall rows. It does not change SPLG capture or the audio path. Band modes already smooth each band with their own time constant; further spectrum averaging is optional. The exponential time-constant selector is enabled only while exponential averaging is selected. **Display smoothing** (`Settings → Display`) is a separate 5-point moving average of neighbouring display columns in the power domain; it is display-only and does not alter peak markers, inspection readouts, CSV or the waterfall. **Max-hold** is the opposite tool: it keeps the largest value seen in each display column, catching single-frame spurs while the noise floor creeps upward over time. With **max-hold decay** enabled, held values decrease linearly by `maxHoldDecayDbPerSec × Δt`, where `Δt` is the frame-timestamp difference clamped to 0–5 s; this is a display-only heuristic, not an estimate of a physical decay rate.

### 4.6 Max-hold behaviour and caveats

- Max-hold is a per-column maximum of the displayed spectrum, accumulated while enabled. By default it does not decay. Enabling the optional decay subtracts `rate_dB_per_s × Δt` from held values each frame (with a timestamp gap clamp of 5 s); the decayed trace is display-only and is not written to CSV or SPLG.
- For random noise the maximum of many frames is biased upward: for `M` independent frames of exponential-power noise the expected max is about `10·log10(ln M + 0.577)` dB above the mean — roughly +7 dB after 100 frames and +9 dB after 1000. Use max-hold to find intermittent spurs, then turn it off (or wait for a view reset) before judging the true noise floor.
- Without decay the hold buffer is reset when the frequency map changes (horizontal pan/zoom, a double-tap view reset, or a change of log/linear scale), when the view width changes (e.g. rotation or a different waterfall fraction), and when the analyzer settings require a capture restart. Changing only the dB display range (including automatic range tracking) or the FFT size/window/filter alone does **not** clear it, so old peaks can linger — use double-tap reset (or disable max-hold) before judging a fresh floor.
- Because the hold is per display column (log-frequency columns widen at high frequencies), a held peak is shown at the column's maximum bin level.

### 4.7 Signal readouts and interaction helpers

- **Top signals.** The footer runs `PeakDetector.findPeaks` on the latest frame within the visible frequency range and lists up to three strongest peaks as frequency plus dB relative to the strongest peak (0.0 dB for the strongest). Values are display readouts; they do not alter CSV or SPLG.
- **Peak snap (beta).** When enabled, a single-finger inspection near a recently detected peak (within about 10 dp at the current display mapping) snaps to the nearest remembered peak frequency. The history holds up to 24 recent peak frequencies, deduplicated within 1% and refreshed when new frames arrive.
- **Box zoom.** The magnifier selection button in the floating stats window header (hidden when the window is collapsed) starts a frequency box-selection gesture; dragging at least 8 dp and pressing the button again sets the display frequency range to the box (allowing any span down to 1 Hz). Double tap still resets the axes.
- **Waterfall cursor and guides.** A single-finger tap or drag on the waterfall selects the inspected frequency. When guide display is enabled, dashed lines mark detected peaks and harmonics (orders 2–8) of the cursor; guides are hidden while the user is interacting, leaving the single cursor with a broken line and handle.
- **Peak tracking (optional, off by default).** The app-layer `PeakTracker` (`app/src/main/kotlin/dev/spectralog/app/PeakTracker.kt`) is a display-only follower, separate from the core temporal tracker in §5.6. Since 1.7.5 it never seeds or re-acquires a target by itself: with tracking enabled and no target the state stays `SEARCHING` (the readout asks the user to tap a peak), and after a lost target it stays `LOST` until the user picks one again. A tap calls `selectFrequency`, which searches `±max(5%·f, 25 Hz)` around the tapped frequency (clipped to the visible range) for a dominant local peak — a peak counts as dominant when no higher peak lies within its lobe window and no stronger peak within 4 bins of it masks it — preferring the nearest one standing at least 6 dB above its background, falling back to the nearest local peak in the window and finally to the bin nearest the tap. While locked it only considers peaks inside `±max(3.5%·f, 15 Hz)` and takes the nearest, so it stays on the same peak even when a neighbour becomes stronger than it. A missed frame enters `HOLDING`; more than 12 frames or 600 ms in `HOLDING` turns into `LOST`, which breaks the trail and keeps waiting for a new tap instead of searching for another peak. A locked frequency that leaves the visible range on zoom or pan drops the lock and trail to `LOST` likewise; a gap over 1 s clears the trail, and trails are retained for 5 minutes. The readout shows note name (against the Constant-Q A4 reference), frequency, level and rate in Hz/s (two samples at least 100 ms apart within a 500 ms window). The waiting and lost prompts wrap over about two lines on narrow screens; the readout row reserves two lines while visible so state changes do not move the spectrum or waterfall. Dashed harmonic markers cover orders 2×–5× when Tracking harmonics is on, and the waterfall draws the trail as a polyline. Both switches are UI-only `AppPrefs` (`peakTrackingEnabled`, `peakHarmonicsEnabled`): not in configuration slots, recordings, CSV or diagnostics.

### 4.8 Baseline spectrum

Long-press the spectrum to save the current frame as a baseline, clear it, or cancel. Saving copies the produced frame and its provenance into an in-memory baseline: actual sample rate, actual frequency grid (FFT bins or band centres), filter, effective hop, averaging and microphone-correction identity. An FFT baseline requires the same analysis mode, actual sample rate, FFT size, window and DC removal; a band baseline requires the same mode, actual sample rate and centre sequence and ignores inactive FFT parameters; both require the same grid, filter, effective hop, averaging and correction identity. A frame delivered by an older worker run or without provenance is rejected as stale. While compatible, the app overlays `current − baseline` in dB on the same axes; the current trace, max-hold, peaks, inspection readout, CSV and captures are unchanged. Incompatible settings hide the difference trace and show a one-time reason (grid, processing or generic settings) until compatibility returns; palette, zoom and display smoothing keep the baseline valid. Baselines are in-memory only and are not persisted across process death.

The overlay is a decibel difference, i.e. the logarithm of a power ratio: +3 dB means twice the power, +6 dB twice the amplitude. It is only meaningful when the configuration and the source are comparable; the invalid-configuration warning exists precisely because a difference across different frequency grids, analysis modes, filters, hops, averaging or correction identities mixes instrumentation changes with source changes.

### 4.9 Loudness metering (LUFS)

The optional loudness meter reports BS.1770-4-style loudness, unweighted RMS and true peak from the **unfiltered** input:

- **K-weighting** is applied per sample, per channel: a high-shelf (f0 ≈ 1681.97 Hz, +4.0 dB, Q ≈ 0.707) followed by the RLB high-pass (f0 ≈ 38.14 Hz, Q ≈ 0.500), with coefficients computed for the actual sample rate. This implements the K-weighting of ITU-R BS.1770-4 [15]. The core meter accepts 1–8 channels with per-channel weights (default mono `[1.0]`; stereo `[1.0, 1.0]`; 5.1 commonly `[1.0, 1.0, 1.0, 0.0, 1.41, 1.41]`). K-weighting is close to 0 dB at 1 kHz, so a 1 kHz mono sine reads nearly the same LUFS as its unweighted RMS level.
- **Windows**: 100 ms hops (`sampleRate / 10`); momentary = 400 ms, short-term = 3 s.
- **Integrated loudness** uses 400 ms mean-square blocks stepped every 100 ms (75 % overlap): blocks below −70 LUFS are discarded (absolute gate), then blocks more than 10 LU below the mean of the remaining blocks are discarded (relative gate); the result is `−0.691 + 10·log10(meanSquare)` over the gated blocks. Values are accumulated in a 0.05-LU histogram.
- **RMS method**: `LoudnessMeter` also accumulates unweighted input over the same windows and reports integrated / momentary / short-term RMS in dBFS (the RMS denominator includes all channels). The footer shows I/S/M for the selected method; the CSV does not include loudness, true-peak or RMS columns.
- **True peak**: a per-channel 4× oversampling detector uses a fixed 48-tap windowed-sinc filter (12 taps per phase, Kaiser β = 8.6), combines the maximum interpolated magnitude with the raw sample magnitude, and takes the largest magnitude across channels. This follows the true-peak measurement approach of ITU-R BS.1770-4 [15] and EBU R 128 [24]; 4× interpolation is a practical approximation and can still miss an isolated inter-sample peak, so dBTP is not a mathematical guarantee. The footer appends `TP … dBTP` for either LUFS or RMS mode.
- **SPL offset scope**: `LoudnessSplOffset.displayOffset(enabled, splOffsetDb)` returns `null` when the offset is off and clamps a finite offset to ±200 dB (non-finite offsets become 0); `shift(levelDb, offsetDb)` adds it to every dBFS-referenced loudness-meter readout — integrated/momentary/short-term RMS, true peak, weighted Leq, L10/L50/L90 — and to the history chart curves and axis. LUFS/LU loudness, LRA and crest are not shifted. The shift is display-only: raw dBFS, SPLG audio, CSV and files are unchanged, and the chart title reads "approx. dB SPL / LUFS" whenever an offset is shown.
- The app's microphone, imported files and replay inputs are mono, so the app displays mono loudness; the core meter is ready for 1–8 weighted channels when multichannel input is added. It is not a substitute for a calibrated SPL meter.

### 4.10 A/C/Z frequency weighting

The optional `WeightingMeter(sampleRate, weighting)` adds A-, C- or Z-weighted level statistics on the **unfiltered** input. A and C use the IEC 61672 analog prototypes [22] realized as cascaded first-order bilinear sections with prewarped cutoffs: A has four zeros at DC with double poles at 20.6 Hz and 12194 Hz and single poles at 107.7 Hz and 737.9 Hz, plus a +2.0 dB normalization; C has two zeros at DC, double poles at 20.6 Hz and 12194 Hz, plus a +0.06 dB normalization; Z is the unweighted input. The bilinear sections approximate the continuous-time response; the +2.0 dB and +0.06 dB gains reproduce the standard's reference normalisation toward 0 dB at 1 kHz, though the bilinear realization can differ slightly there. This is an implementation of the weighting curve, not a claim of IEC 61672-1 class 1/2 conformance.

Readings are weighted RMS in dBFS, **not dB SPL** (no microphone/ADC calibration). `leqDb` and `crestDb` come from the whole stream; L10/L50/L90 are percentiles of completed non-overlapping 1-second weighted RMS windows held in a fixed 0.1 dB histogram. `lraLikeDb` is `L10 − L90` over those windows, not the EBU R 128 loudness-range algorithm [24], and Lp readings stay null until at least one full window is available. The app footer labels them `dBFS, not SPL`; the option is off by default and can change without restarting capture.

### 4.11 Recommended dB display window

Default is **0 to −120 dBFS** with a log frequency axis starting at 20 Hz. With automatic range enabled, the dB window fits the visible p20 noise floor and strongest peak over a median of the last five frames after a 1 s warm-up (30–120 dB span, 6 dB margins; the bottom is clamped at −120 dBFS and floor-clamped bins are excluded), so quiet noise is not crushed at the bottom of a fixed 120 dB range; changing the frequency range clears the accumulated statistics. During the first 10 s after the clock starts (`dampingWindowMs = 10 000`), each fit moves the displayed top and bottom toward the target by at most `dampingMaxStepDb = 2 dB` per update and ignores target changes of `dampingHysteresisDb = 1 dB` or less; once that window has elapsed the target is applied directly. `AutoDbRange.isAdjusting` stays true while damping is under way or the displayed range differs from the target, and the spectrum shows a small grey "Auto range adjusting…" hint while `AutoRangeHint.shouldShow` holds (auto range on, not in tuner, not suspended or paused). When a main-screen quick change alters FFT size or window while keeping the frequency range, the displayed range is held until five fresh frames are available. Manual vertical pinch/pan adjusts the dB span and suspends automatic tracking, and double-tap resets the view and re-enables it. A horizontal two-finger gesture locks to the frequency axis and a vertical one locks to the dB axis for the duration of the gesture, with damped increments.

| Goal | Suggested window | Reason |
|---|---|---|
| General view / finding loud events | 0 to −120 dBFS (default) | Sees clipping and quiet content together; grid step switches to 20–30 dB. |
| Reading the noise floor and weak spurs | −90 to −10, or −110 to −20 if your floor is very low | ~80–90 dB span keeps the floor visible with useful resolution. |
| Comparing two runs | Same top and bottom for both | Any change in window changes apparent prominence. |
| Checking AGC / pumping | 0 to −80, max-hold off | Watch whether the floor moves when the sound around it changes. |

Keep the floor visible on screen; if the bottom is well below the actual noise, the interesting weaker peaks are squeezed into a small part of the plot.

---

## 5. Peak interpolation and harmonic markers

### 5.1 Peak readout

`PeakDetector` finds local maxima on the displayed spectrum (a bin at least as high as its right neighbour and strictly higher than its left), keeps the strongest `maxPeaks` (the app default is 6, range 0–12; the core `findPeaks` default is 8), and restricts them to the visible range (20 Hz upward on screen; the CSV "top peak" starts at 40 Hz).

The reported frequency is refined by **parabolic interpolation in log magnitude** across the peak bin and its two neighbours: with levels `α`, `β`, `γ` (dB) of bins `k−1`, `k`, `k+1`,

`δ = 0.5 · (α − γ) / (α − 2β + γ)`, clamped to ±0.5 bin, and `f = (k + δ) · fs / N`.

- This is the standard quadratic interpolation of spectral peaks and is exact for a Gaussian-shaped peak (e.g. a Gaussian window) in the log domain. With other windows it is an approximation that works well for an isolated, high-SNR tone.
- Expect sub-bin accuracy: typically a fraction of a bin, often around 0.1 bin or better at high SNR. At 4096 / 48 kHz one bin is 11.7 Hz, so a clean tone can often be read to about 1 Hz. Treat digits beyond that as optimistic.
- **Only frequency is interpolated.** The displayed peak level is the peak bin's dB value, so scalloping loss still applies for non-flat-top windows. Use flat-top if the level matters more than the exact frequency.
- Interpolation becomes unreliable when two tones are closer than the window's main lobe (they form one merged, asymmetric peak), with very low SNR, or at the edges of the displayed range.

### 5.2 Peak confidence and resolvability

`PeakDetector.findPeaks(..., window = ...)` can attach an optional `confidence` (0..1) and one `PeakResolvability` label (`resolved`, `merged`, `edge` or `low-SNR`; when several conditions hold, the label priority is `low-SNR` > `edge` > `merged` > `resolved`). Confidence is computed over the full candidate list before `maxPeaks` truncation, so the peak bins, levels, order and truncation remain unchanged. It is the product of five factors:

- SNR against a robust local noise floor (median of nearby in-band bins with candidate main lobes masked, not the frame-wide minimum); confidence saturates at 20 dB SNR and peaks below 6 dB are labelled `low-SNR`.
- Distance to the nearest other candidate relative to the active window's null-to-null main-lobe width (a neighbour closer than one lobe lowers confidence).
- Position relative to the analysis-band edges (within one main-lobe width, with a minimum two-bin margin, lowers confidence and labels the peak `edge`).
- Measured `-3 dB` peak width relative to the expected width for the window.
- Interpolation offset `|δ|`: confidence falls as the offset approaches ±0.5 bin.

Writing the peak level as `L_p`, the robust local floor as `L_n`, the window's main-lobe width in bins as `m`, the distance to the nearest other candidate as `d`, the distance to the nearest analysis-band edge as `e`, the measured −3 dB width as `w`, and the interpolation offset as `δ`, the factors are

- `c_SNR = clamp((L_p − L_n) / 20, 0, 1)`;
- `c_neighbour = 0.5 + 0.5·min(1, d / m)`;
- `c_edge = 1 − 0.35·(1 − e / E)` for `e < E = max(2, ceil(m))`, otherwise 1;
- `c_width = 1` when `w / max(1, m/2) ≤ 1.5`, otherwise `1.5 / (w / max(1, m/2))`;
- `c_delta = 1 − 0.3·min(1, 2|δ|)`.

`confidence = c_SNR · c_neighbour · c_edge · c_width · c_delta`. The local floor is the median of bins within `max(8, ceil(4m))` bins of the peak after masking the main lobes of all candidates (falling back to a one-bin mask and then the in-band minimum), so a strong nearby tone does not masquerade as noise. The product is a heuristic confidence, not a calibrated probability: it ranks candidates for inspection and drives the `low-SNR` / `edge` / `merged` / `resolved` labels, and comparisons of confidence across different windows or frame sizes are not meaningful.

Peak levels are never compensated. `PeakDetector.scallopingLossHint(window)` reports a conservative per-window scalloping upper bound (or `negligible` for flat-top) as an advisory hint only. The default statistics CSV and current app UI do not show confidence; the core API is available for optional readouts and versioned exports.

### 5.3 Pitch detection (tuner core)

`PitchDetector(sampleRate)` estimates a monophonic fundamental with YIN [17]: for lag `τ` the difference function is

`d(τ) = Σ_{j=0}^{N−maxLag−1} (x[j] − x[j+τ])²`, and the cumulative-mean-normalized version is `d'(τ) = d(τ) / ((1/τ)·Σ_{j=1}^{τ} d(j))`.

It selects the first dip of `d'` below 0.15 (falling back to the global minimum), refines the lag by parabolic interpolation of the difference function `d`, and reports `f0 = fs / (τ + δ)`. The periodicity term used in the confidence is `1 − d'(τ)`. This is the estimator of de Cheveigné and Kawahara [17]; the 0.15 threshold is a practical bias/variance trade-off, not a probability. It returns `PitchResult(frequencyHz, confidence, status)` where `status` is `OK`, `LOW_CONFIDENCE`, `NOT_APPLICABLE` or `ESTIMATE` (pitch available, confidence not computed); note name, MIDI note and cents (12-TET, A4 = 440 Hz, positive = sharp) are derived from the frequency.

Confidence multiplies periodicity (`1 - CMND`), a harmonic-series fit from `PeakDetector`, a missing-fundamental penalty, and a block-RMS stationarity factor. The harmonic fit measures the fraction of spectral peak power that falls within `max(0.25 bin, 0.5 % of n·f0)` of integer multiples of `f0`; the fundamental penalty multiplies by 0.25 when no order-1 peak is matched, and the stationarity factor falls from 1 to 0.2 as the coefficient of variation of block RMS rises from 0.10 to 0.45. A frame is `OK` at confidence 0.6 or above. The frequency range is 40 Hz to `min(2000 Hz, 0.45 fs)`; frames shorter than `2 * (ceil(fs / 40) + 1) + 1` samples and silent/DC frames are `NOT_APPLICABLE`. At low sample rates near the upper range limit, YIN sub-sample interpolation becomes unreliable and confidence is reduced. Exact harmonic-series mixtures (for example 440 + 880 Hz) are indistinguishable from a single tone and can report `OK`; `LOW_CONFIDENCE` results still carry an estimate, so callers must present the status rather than a confident reading. The app tuner is off by default and user-toggleable; `LOW_CONFIDENCE` and `NOT_APPLICABLE` are shown as status text instead of a confident reading. When `computeConfidence` is false, `PitchDetector.detect` skips the confidence FFT and returns `PitchStatus.ESTIMATE` with confidence 0 while keeping the frequency estimate; tuner mode always computes confidence.

`TunerPitchAnalyzer` is the lightweight path used by tuner mode. It low-pass filters the input with a 4th-order Butterworth filter (two biquads, Q = 0.54119610 and 1.30656296, cutoff at 0.4 × the analyzed rate), then decimates by `round(inputRate / 12000)` to an analyzed rate of 8–16 kHz (8000 Hz at the 8 kHz sample rate; 11025 Hz at 44.1 kHz; 12000 Hz at 48 kHz and 96 kHz). Its sliding window is `max(2048, minimumFrameSize(outputRate))` samples and detection runs every `outputRate × 125 / 1000` new decimated samples (about 8 Hz). Detections with confidence below 0.5 are reported as `LOW_CONFIDENCE`; frame filtering marks non-finite input as silence. The profile (`TunerPitchProfile`) validates the rate (8000–16000 Hz), interval (100–200 ms), window and threshold (0–1). No FFT spectrum frame is produced by this path.

### 5.4 Harmonic family candidates (core)

`HarmonicFamilyDetector.detect(frame, peaks, maxCandidates = 3, minF0Hz = 40, maxF0Hz = min(2000, fs / 8))` generates candidates from peak frequencies divided by orders 1–8 and from differences of the strongest peaks (divided by orders 1–4), then assigns each supplied peak to its nearest harmonic order 1–8. The frequency tolerance is `max(1 % × order × f0, 0.75 bin)` for uniform FFT frames and `max(1 % × order × f0, 0.5 local band spacing)` for non-uniform band frames. Families need at least two matched harmonics in orders 2–8 and a score of 0.2. The score is `coverage × powerShare`, where `coverage` is the number of matched in-band orders 2–8 divided by the number of in-band orders 2–8, and `powerShare` is the matched family power divided by the power of all supplied peaks. Powers are used only relative to the strongest peak (`10^(dB − maxDb)`), so the score is scale-free. The fundamental may be missing without a score penalty; `missingHarmonics` lists unmatched in-band orders, `fundamentalPresent` reports order 1, and `oddEvenEnergyRatio` compares matched odd and even powers (null if no even power is matched). The estimate of `f0` is then refined by least squares over the matched harmonics, `f0 = Σ n·f_n / Σ n²`, clamped to the allowed range, and the score is recomputed. Results are sorted by descending score, then descending matched-harmonic count, then ascending `f0`, and near-duplicates within 2 % relative distance are removed. This is a candidate list only, not a diagnosis; optional cepstrum/autocorrelation cross-checking is not implemented, and the core API is not wired to the UI or CSV.

### 5.5 Envelope spectrum (core)

`EnvelopeSpectrum.analyze(samples, sampleRate, EnvelopeOptions)` computes a baseband **modulation** spectrum, not a replacement for the main spectrum. Total mode uses the input directly; selected-band mode first applies a 6th-order Butterworth band-pass (`bandLowHz` and `bandHighHz` must both be set). The signal is full-wave rectified and low-passed at the requested envelope bandwidth (clamped to `0.45 fs`) by a 6th-order Butterworth filter, then decimated by the largest divisor keeping the envelope sample rate at least `4 × bandwidth` (the low-pass is also the anti-alias filter). After discarding 12 decay time constants of startup transient, the earliest `fftSize` decimated samples are transformed with `SpectrumAnalyzer`, so windowing, coherent gain and DC removal match the main spectrum.

Levels are the envelope AC component in dBFS: a full-scale sine envelope component at a bin centre reads 0 dBFS. Full-wave rectification creates the modulation spectrum from the envelope. For a sine carrier of amplitude `A` with sine amplitude modulation of depth `m` (modulation frequency `f_m`), `A·[1 + m·cos(2πf_m t)]·cos(2πf_c t)` rectifies to a low-frequency component `(2A/π)·m·cos(2πf_m t)` after the low-pass removes the carrier and its even-order products; that is the `(2A/π)·m` figure, independent of the carrier frequency. The rectification is nonlinear, so the envelope spectrum also contains modulation harmonics (2`f_m`, 3`f_m`, …) and, in selected-band mode, any rectified carrier residual that survives the band-pass. The result reports modulation frequencies in Hz at `envelopeSampleRate` and the effective `envelopeBandwidthHz`; modulations near or above that bandwidth are not reliable. The decimation factor is the largest divisor of `fs` keeping `fs/D ≥ 4·bandwidth`, and the analytic modulation band is limited to that bandwidth. `topPeaks(result, maxPeaks = 5, minHz = 0, maxHz = envelopeBandwidthHz, minProminenceDb = 6)` and `sidebands(result, centerHz, maxOffsetHz = 20, maxSidebands = 8, minProminenceDb = 6)` return local peaks/sidebands with prominence and a leakage gate that rejects window sidelobes: a candidate is dropped if it is weaker than the predicted window leakage from a stronger peak within 32 bins. This makes the envelope spectrum a tool for finding modulation sidebands (bearing defects, periodic impacts, motor slot harmonics), not for absolute calibration [20]. Invalid options, non-finite input or too few settled samples return null. The app capture path is unchanged and the analysis is not exposed in the UI yet.

### 5.6 Peak tracking (core)

`PeakTracker.update(frame, peaks)` associates peaks across frames without changing the FFT. Each active track predicts `lastFrequency + drift × min(dt, maxPredictionHorizonSec)`; a candidate joins the nearest predicted track inside the frequency gate `max(minToleranceHz, toleranceBins × local bin spacing)` and the amplitude gate `levelToleranceDb`. The drift is the ordinary least-squares slope of frequency against time over all matched samples (`Σ(t−t̄)(f−f̄)/Σ(t−t̄)²`, zero when undefined), so it follows the whole track even when the sample cache is full. Tracks are dropped after `maxMissingFrames + 1` consecutive misses, keep stable IDs, and store a bounded sample cache, while drift and the mean width/frequency behind `Q` cover the whole track. Width is the fractional −3 dB crossing width (or interpolated between non-uniform band centres) and `Q = meanFrequency / meanWidth`. Reported `durationMs` is the time from first to last matched frame. Association is greedy, so crossings inside the gate can swap tracks; drift is one linear slope, width is `NaN` near frame edges or for very broad peaks, and non-monotonic timestamps are not corrected. The core API is not wired to the UI or CSV. The UI's 1.7.3 peak tracking is a separate app-layer `PeakTracker` with explicit `SEARCHING`/`TRACKING`/`HOLDING`/`LOST` states and a bounded lock window (see §4.7), added so a slow crossing cannot silently switch to the other branch.

### 5.7 Event detection (core)

`EventDetector.detect(frames, config)` and the sample-input overload compute four per-frame features: analysis-band RMS level (via `BandPowerIntegrator`), relative half-wave L2 spectral flux on linear bin magnitudes, time-domain crest factor (sample input only), and maximum positive per-band energy rate in dB/s. With bin amplitudes `a_k = 10^(L_k/20)` in the analysis band, the flux for frames `t−1` and `t` is

`flux = ‖max(0, a_t − a_{t−1})‖₂ / ‖a_{t−1}‖₂`,

so only rising energy counts and a note onset with a decaying tail has a small flux; a silent previous frame followed by a non-silent frame is assigned the sentinel `1_000_000`. The crest factor is `max|x| / RMS(x)` of the frame; the band-energy rate is the largest positive `(L_b(t) − L_b(t−1)) / Δt` in dB/s. `enabledTriggers` defaults to spectral flux plus crest factor; level and band-energy rate are opt-in because steady loud signals and narrow stationary-noise bands produce frequent triggers. A frame is active when at least `minTriggersPerFrame` criteria fire. Active frames within `mergeGapFrames` merge into one event, held while the analysis-band level stays `holdMarginDb` above a power-domain pre-onset baseline (the mean power of up to `baselineFrames` frames before the first active frame, or the global minimum) for up to `holdMaxMs`; `minTriggerFrames` rejects isolated outliers. Reported duration spans the first active frame through the end of hold plus one frame period, and the band is the interval of configured bands whose peak rise is within `bandSpreadDb` of the strongest rise. Sample-input timestamps are window ends, so event times lag the onset by up to about one hop and short clicks include FFT window smear. These thresholds and features follow the onset-detection ideas surveyed by Bello et al. [21]; they are heuristic detector settings, not calibrated probability-of-detection values. Defaults are not triggered recording: no bookmarks, files or UI wiring are written by this API.

### 5.8 Triggered recording (app)

The app's triggered capture path is separate from `EventDetector`; it gates raw PCM on a per-hop RMS threshold. For a hop of `M` PCM16 samples `x_i`, `TriggerMath.rmsDbfs` computes `20·log10(√((1/M)·Σ(x_i/32768)²))`, and returns −∞ for digital silence. `TriggeredCaptureGate` keeps `preRollSeconds` (default 5, clamped 0–60) of history in a bounded `PreRollBuffer`. While inactive, each below-threshold hop is only appended to that buffer. On the first hop at or above `triggerThresholdDbfs` (default −30 dBFS), `Begin` returns the previously buffered pre-roll plus a copy of the trigger hop; the worker opens a new `trigger-*.splg` whose start time is backdated by the pre-roll and trigger hop. While active, every hop is written and the post-roll counter is reset on each retrigger or decremented by below-threshold samples; the segment closes after `triggerPostRollSeconds` (default 5) of sub-threshold audio. The next trigger opens a new file. Because the gate has no hysteresis, a signal hovering near the threshold can produce many Begin/close decisions and a longer effective post-roll, and the first detected event is quantised to the hop boundary.

Triggered mode requires `saveCapture`, runs only while recording, disables the per-second CSV, and writes the unfiltered raw PCM unchanged. SPLG blocks, timestamps and CRCs come from the normal `SplgWriter`, with writer start times offset by the written pre-roll so the file is continuous. Detection is per hop (up to one hop of latency); there is no hysteresis, so noisy signals near the threshold can extend the post-roll by retriggering; the pre-roll is shorter than configured at the start of capture if less audio has been buffered. Trigger settings are off by default and restart an active worker when changed.

### 5.9 Segmented recording (app)

Outside triggered mode, a normal SPLG capture can rotate to a new `capture-<timestamp>.splg` based on `segmentDurationSeconds` (converted to frames at the capture rate) or `segmentMaxMegabytes` (converted to bytes), whichever limit is reached first; both default to 0, which disables segmentation. Rotation is checked after each raw PCM hop has been written to the active `SplgWriter`. The byte check uses the writer's flushed block count, so a partial SPLG block is not included until it is flushed, and the check runs once per hop. Each segment gets its own writer and, when per-second statistics are enabled, its own CSV whose rows are timed relative to that segment's start. Segment start timestamps continue from the capture's original start plus the cumulative frame count, so replaying segments in order preserves the timeline. With a non-zero `segmentRetentionCount`, opening a later segment deletes the oldest completed SPLG and its matching CSV so at most that many segments (including the active one) remain; the active segment is never deleted. Triggered mode ignores segmentation and retention. Changing any of these options restarts an active worker.

### 5.10 Microphone response correction (core)

`MicCorrectionCurve.parseCsv(text)` reads an immutable response curve from CSV: it skips a UTF-8 BOM, blank lines and `#` comments, accepts `,` or `;` separators with an optional header, and requires strictly increasing positive frequencies with finite gains (at most 4096 points, decimal dot only). The curve's `sha256` is the lowercase SHA-256 of the exact input text bytes [25]; it authenticates the file content, not the validity of the calibration. `gainDbAt(frequencyHz)` interpolates linearly in log10-frequency,

`g(f) = g_i + (g_{i+1} − g_i)·(log10 f − log10 f_i) / (log10 f_{i+1} − log10 f_i)`

for `f_i ≤ f ≤ f_{i+1}`, and clamps to the endpoint gains outside the curve; non-finite frequencies return 0 dB. `apply(frame, invert)` returns a copy with the correction added bin by bin (or subtracted with `invert`), leaving non-finite bins unchanged. Adding a magnitude gain in dB is multiplication by a real frequency response; it does not correct phase, group delay or directivity. The curve is a display/analysis aid, not a calibration certificate. In the app it is off by default; Settings can import a CSV curve and toggle it, and when enabled it is applied after spectrum averaging to the spectrum and peak/statistics path only — the raw SPLG audio stays uncorrected. The curve hash is recorded in the optional SPLG metadata (`micCorrectionSha256`) and in imported WAV metadata when enabled. The live loudness, weighting and broadband level readings are not corrected.

### 5.11 Harmonic markers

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
- **What you see:** the app picks the finest level whose `bucketMs × 512 ≥ span` and draws `ceil(span / bucketMs)` rows (at most 512), newest at the top. Changing the span never clears data — it re-selects a level and rows from what is already buffered. Changing the transform interval keeps buffered rows and rebases their bucket timing onto the new interval.
- **"No data" gaps:** zero is reserved for "no data" and is drawn as background. Short gaps (fewer than 512 rows at the active level) insert blank rows; longer breaks can reset that level's buffers. `WaterfallHistory` jitter fill treats a gap no longer than 1.5× the base bucket interval (`WATERFALL_JITTER_MAX_GAP_INTERVAL_PERCENT = 150`, `jitterMaxGapMs = baseIntervalMs × 150 / 100`) as frame-timing jitter and copies the previous valid row into the missing buckets, instead of leaving black bars in an otherwise continuous waterfall; gaps beyond that limit keep blank rows, so genuine interruptions (paused, stopped or dropped frames) still show as bands, not silence.
- **Max aggregation:** a short transient inside a bucket still appears at its true peak level, but it is smeared across that whole bucket's time width and across the bucket's columns. The waterfall answers "what is the worst/strongest noise in this interval?", not "what is the average?".
- **Memory:** roughly 3 MiB for all levels, independent of the span.

Because the base row is the transform interval, the finest displayed resolution follows the settings: 25 ms base gives 12.8 s at level 0, so spans up to ~12.8 s get 25 ms rows; the default 30 s span uses 100 ms rows; 3600 s uses 12.8 s rows. The following table assumes a 25 ms interval:

| Span | Effective row bucket | Typical use |
|---|---|---|
| 5–15 s | 25 ms (level 0) | Intermittent ticks, relay clicks, fast whine changes; best time localisation. |
| 30 s (default) | 100 ms | General "what has been happening lately" view. |
| 60–300 s | 0.2–0.8 s | Mains hum stability, fan speed changes, device cycling. |
| 600–3600 s | 1.6–12.8 s | Long-term intermittent problems (e.g. occasional ticks, compressor cycles). A 1 s event occupies a whole row's time, though its level is preserved. |

### 6.1 Recommended spans for noise hunting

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

### 7.1 Why perceptual maps matter

- A good sequential map is **monotonically ordered in perceptual lightness**: brighter always means higher level. Then equal level differences look roughly equally different, and you do not see false ridges where the palette's lightness jumps. Matplotlib's guidance and Kovesi's work both make uniform lightness progression the key property; rainbow/jet-type maps fail this test and can hide or invent features.
- **Match the map to the background.** On a dark UI, a dark-starting map (Roseus, Viridis, Magma, Inferno, Plasma) makes "no signal" recede into the background and peaks glow. On a light UI the reversed Roseus does the same with a light low end. This is why the app's default switches with the theme.
- **The floor is the background.** If `bottomDb` is far below the real noise floor, most cells sit in one colour and detail is lost; raise the bottom (e.g. −90 or −80) for quiet rooms. If the top clips, strong whines saturate; raise `topDb` or keep 0 dBFS.
- **The waterfall shows bucket maxima**, so a bright pixel means "at least this loud at some moment in this time/frequency cell" — not the average. Frequency column aggregation is also max-based, so narrow peaks are not lost, but their position is quantised to the column.
- Colour appearance depends on screen brightness, gamma and ambient light, and phone screens vary. Do not compare absolute levels across screenshots taken on different displays; use the numeric peak readout in the spectrum above for level questions.
- Colormap credits: Viridis, Magma, Inferno and Plasma follow the matplotlib palette definitions (CC0; Viridis also by Eric Firing); Roseus is by Myungchul Keum (MIT, © 2021).

---

## 8. Filters

Filters are **RBJ audio-EQ-cookbook biquads** (digital IIR, bilinear-transform design). They run on the time-domain signal **before** the FFT, band analysis, level statistics, peaks and waterfall, so those parts of the analysis path see the filtered signal. Loudness, true peak and the SPLG/WAV capture use the unfiltered stream, so you can replay a capture later with a different filter. `Q` is the quality factor: roughly `f0 / (−3 dB bandwidth)`; higher Q is narrower and rings longer. The default low/high-pass Q is 0.7071 (maximally flat Butterworth-like).

For a cutoff/centre frequency `f0`, `ω0 = 2π·f0/fs` and `α = sin ω0 / (2Q)`, the RBJ notch uses `b0 = 1`, `b1 = −2cos ω0`, `b2 = 1` with `a0 = 1 + α`, `a1 = −2cos ω0`, `a2 = 1 − α` (all coefficients divided by `a0`), and the constant-0-dB-peak band-pass uses `b0 = α`, `b1 = 0`, `b2 = −α` with the same denominator. The sections are transposed direct-form II [7]. The bilinear design places the chosen cutoff/centre exactly, but warps the rest of the frequency axis; the `f0/Q` width is the high-Q approximation, and the exact −3 dB width follows from the prototype. The notch ring time is `τ = 2Q/ω0 = Q/(π f0)`, the figure quoted in the table. All presets are fixed-frequency: a drifting or modulated line is not tracked, and cascaded notches add phase shift and can ring together.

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

### 8.1 Filter caveats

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

## 10. Acoustic measurement tools (Beta)

The four acoustic tools in **Tools → Acoustic analysis** are offline analyses of microphone audio (mono, 48 kHz, 16-bit PCM captured on a background thread; see USAGE 7.12). All levels are uncalibrated and relative to full scale; each tool exports a CSV with `# key: value` metadata comments.

### 10.1 RT60 reverberation time (`Rt60Analyzer`)

`Rt60Analyzer` (`core/src/main/kotlin/dev/spectralog/core/acoustics/Rt60Analyzer.kt`) analyzes a recorded decay per octave band. `Rt60Options` defaults: band centres 125 Hz–4 kHz (`DEFAULT_BAND_CENTERS_HZ`), 10 ms blocks for decay-start detection (`blockMs = 10`), excitation-end threshold 3 dB below the loudest block (`excitationEndThresholdDb = 3`), tail noise estimated from the last 10 % of the analyzed region but at least 0.1 s (`noiseTailFraction = 0.1`, `minNoiseTailSeconds = 0.1`), noise compensation on (`noiseCompensation = true`), minimum SNR above the noise plateau 10 dB (`minSnrAboveNoiseDb = 10`), and analysis capped at 10 s after the decay start (`maxAnalysisSeconds = 10`).

For each band the samples pass a fourth-order Butterworth band-pass built from RBJ high-pass and low-pass biquads at `centre/√2` and `centre·√2` (Q = 0.7071), a practical IEC 61260 octave approximation. Schroeder reverse integration gives the energy decay curve `EDC(t) = ∫_t^T x² dt`; with noise compensation the stationary noise power is subtracted from every EDC point. The tail is accepted as noise only when it is essentially flat (less than 3 dB below the preceding equal segment), so a still-decaying tail is not subtracted. Straight lines are least-squares fitted to EDC dB against seconds: EDT over 0 to −10 dB (×6), T20 over −5 to −25 dB (×3) and T30 over −5 to −35 dB (×2), with `T = −60/slope` and R² stored per fit. A fit is rejected (`null`) when the EDC never reaches the lower threshold, the slope is not clearly negative (≥ −1e-3 dB/s), or the lower threshold lies less than `minSnrAboveNoiseDb` above the noise plateau; `decayRangeDb` is capped at 120 dB. At least 0.05 s of analysis, a 0.02 s fit span and 8 samples are required. The decay start is detected automatically from 10 ms blocks: the loudest block is found, then the first block boundary after the excitation energy falls 3 dB below that peak (scanning forward); if it never does, the start is the sample count, and silent or empty input returns 0.

Limits: the band filters are practical RBJ approximations, not IEC class-1 filters; the microphone is uncalibrated; T20/T30 need enough decay above the room and microphone noise, and stationary noise yields no usable bands; content before the decay start is excluded; the tail flatness test can misclassify a short recording of a long decay. The app shows **—** for unavailable bands.

Display layer (1.7.4): `Rt60Readout` (`app/src/main/kotlin/dev/spectralog/app/Rt60Readout.kt`) hides a fitted EDT/T20/T30 whose R² is missing, non-finite or below `MIN_R_SQUARED = 0.5` (a fit explaining less than half of the decay variance): the value renders as **—** and `lowConfidenceBands` lists the affected bands under the table. The core analyzer is unchanged and CSV export still carries the raw value and R² column.

### 10.2 Room modes (`RoomModes` / `RoomModeAccumulator`)

`RoomModeAccumulator` performs Welch averaging. `RoomModeOptions` defaults: FFT size 16384 (power of two, at least 8), VON_HANN window, 50 % overlap (`overlapFraction = 0.5`, range 0–0.9), search range 20–300 Hz, `minProminenceDb = 4`, `prominenceNeighborhoodHz = 30`, `minLevelAboveNoiseDb = 10`, `maxModes = 20`. Segment hop is `fftSize × (1 − overlapFraction)`; the bin width is `fs/fftSize` (2.9 Hz at 48 kHz). Each segment is windowed, transformed, DC removed, coherent-gain compensated into an amplitude spectrum, converted to linear power and averaged over segments; the averaged spectrum is converted back to dBFS.

The noise floor is the 10th percentile of the levels inside `searchMinHz..searchMaxHz`, which is robust against strong modes and their skirts. Local maxima satisfy `level[k] > level[k−1]` and `level[k] ≥ level[k+1]`. Their frequency and level are refined by parabolic interpolation, `delta = 0.5·(y[k−1] − y[k+1]) / (y[k−1] − 2y[k] + y[k+1])` clamped to ±0.5 bin, with the level taken at the parabola vertex. A peak is kept when it stands at least `minLevelAboveNoiseDb` above the noise floor and its prominence — peak minus the higher of two windowed key columns within `prominenceNeighborhoodHz` — is at least `minProminenceDb`. Q comes from the −3 dB bandwidth: walk outward on each side until the level drops 3 dB below the peak, linearly interpolate the crossing frequencies, then `bandwidthHz = fHigh − fLow` and `Q = frequency/bandwidth`. A bandwidth narrower than 3 bins (`MIN_Q_BANDWIDTH_BINS = 3`) is flagged `resolutionLimited`. The strongest `maxModes` modes are kept (the result sorts modes ascending; `modesByLevel()` descending). At least about one second of complete FFT frames is needed. Limits: frequency resolution is `fs/fftSize`; real modes need broadband or sweep excitation; high-Q values are lower bounds flagged limited; the 10th-percentile floor is biased by a coloured background; levels are uncalibrated relative dBFS.

Display and excitation layer (1.7.5): `RoomExcitation` (`app/src/main/kotlin/dev/spectralog/app/RoomExcitation.kt`) synthesises the page's built-in excitation at 48 kHz mono within 20–300 Hz. `PinkNoiseRenderer` feeds a deterministic white source (seed `0x5EED1234`) through the Paul Kellet pink filter, band-limited by 20 Hz high-pass and 300 Hz low-pass biquads and looped with continuous phase; `LogSweepRenderer` sweeps logarithmically 20→300 Hz and back 300→20 Hz over `SWEEP_SECONDS = 6.0` s each way (ping-pong) with continuous phase; both apply a 10 ms attack (`ATTACK_MS`) and a 20 ms fade (`WAV_FADE_MS`) at record edges, with `DEFAULT_GAIN = 0.3` and `MAX_GAIN = 0.5`. Playback uses `PcmStreamPlayer` at the current media volume, never auto-starts and never changes the volume; `writeWav` renders 30 s through `WavCodec.writePcm16Mono(out, sampleRate, samples, listInfo)` with `LIST INFO` metadata (software "SpectraLog", comment `room excitation <signal>`), and `wavFileName(epochMs)` builds `spectralog-room-excitation-yyyyMMdd-HHmmss.wav`. `RoomExcitationHint` flags weak excitation: when a result has at least one segment, at most one mode (`MAX_MODES_FOR_HINT = 1`) and the median level of finite 20–120 Hz bins is more than 6 dB below the median of the 120–300 Hz bins (`BAND_DEFICIT_DB = 6`), the result area shows a non-blocking hint that never changes the measured result.

### 10.3 THD / THD+N (`ThdAnalyzer`)

`ThdOptions` defaults to `maxHarmonic = 10` (limit 50) with a FLAT_TOP window (sidelobes near −90 dB). The window applies only to the harmonic estimates. The fundamental is fitted in the time domain by three-parameter least squares, `x[n] ≈ DC + a·sin(ωn) + b·cos(ωn)`, without a window, so H1 = `hypot(a, b)` is the fundamental peak amplitude. The residual `r[n] = x[n] − DC − a·sin(ωn) − b·cos(ωn)` removes the fundamental's leakage before harmonic estimation. Harmonic Hk (k = 2..maxHarmonic) is `2·|Σ w[n]·r[n]·e^(−j2πk·f0·n/fs)| / Σ w[n]`, a sine amplitude with coherent-gain compensation, evaluated at the exact `k·f0` rather than on the FFT bin grid, so there is no scalloping; DC is fitted and excluded.

`THD% = 100·√(Σ Hk²)/H1` over harmonics below Nyquist; `THD dB = 20·log10(THD%/100)`. `THD+N% = 100·residualRms/fundamentalRms` with `fundamentalRms = H1/√2` and residual RMS taken over the whole record `x − DC − fitted fundamental`, so it includes every harmonic even above `maxHarmonic`, plus noise, hum, distortion and drift; `THD+N dB = 20·log10(%/100)`. The ratios are `null` when the fundamental amplitude is at or below `1e-7` (−140 dBFS floor) or no harmonic is measurable (for example 15 kHz at 48 kHz). The fundamental must lie below Nyquist and at least `MIN_CYCLES = 8` cycles must be recorded, otherwise `analyze` throws `IllegalArgumentException`. `ThdSweepResult` appends points by tone frequency (0.1 % tolerance) and writes empty CSV cells for null ratios. Limits: no A-weighting, microphone calibration or ADC compensation; the analyzer is deterministic, stateless and thread-safe.

### 10.4 Order analysis (`OrderAnalysis` / `OrderSpectrumAccumulator`)

Order is `frequency / (rpm/60)` and frequency is `order · rpm/60`. There is no tachometer: the caller supplies one static rpm per frame, or the rpm is derived from the tracked peak by `OrderAnalyzer.rpmFromFundamentalHz(fundamentalHz, engineOrder) = 60·f/engineOrder` or `estimateRpmFromFrame(frame, minHz = 20, maxHz = 500, engineOrder = 1, window = VON_HANN)`, which uses `PeakDetector.findPeaks` with parabolic interpolation on log-magnitude bins and `maxPeaks = 1`.

Only full uniform linear FFT frames are accepted: uniform bin spacing (`frame.isUniformFft`), a computed range covering every bin (`frame.isFullSpectrum`), `sampleRate > 0`, `binWidthHz > 0` and `binCount == fftSize/2 + 1`; log and constant-Q frames are rejected, and frames with a non-finite rpm or one outside `minRpm..maxRpm` (defaults 30–60000) add nothing. `OrderAnalysisConfig` defaults: first order 1, last order 20, order step 1, `bandHalfWidthOrders = 0.1`, mode `PEAK_INTERPOLATED`, `MAX_ORDER_COUNT = 500`. Order `o` is expected at `f1 = o·rpm/60`; its band `[(o − half)·rpm/60, (o + half)·rpm/60]` is clipped to 0..Nyquist and converted to bin indices, with the nearest bin to `o·rpm/60` used when no bin centre falls inside. Orders whose centre is at or above Nyquist yield `NaN`. `PEAK` takes the maximum bin level in the band (a von Hann tone between bins reads up to about 1.4 dB low). `PEAK_INTERPOLATED` refines the band maximum with the three-point parabola `delta = 0.5·(a − c)/(a − 2b + c)` and level `b + 0.25·(c − a)·delta` in dB, only when the maximum is a local maximum, otherwise it uses the bin level. `BAND_POWER` sums band power (`10·log10(Σ 10^(dB/10))`), reads about `10·log10(ENBW_bins)` above `PEAK` (1.76 dB for von Hann) and is meant for band energy rather than comparison with `PEAK`.

`OrderSpectrumAccumulator` keeps one row per accepted frame in arrival order (`OrderFrame`: timestamp, rpm, levels, `rpmEstimated`); `addFrameFromPeak` sets `rpmEstimated = true`, `result()` returns a snapshot and `reset()` drops rows while keeping the config. `OrderSpectrumResult.toCsv()` writes the header `timestamp_ms,rpm,rpm_estimated,order_<n>[,order_<n>...]` with LF line endings and `Locale.US`, rpm to one decimal and levels to two decimals in dBFS, `NaN` as an empty cell, and order labels without trailing zeros (`1`, `2.5`, …). The accumulator is not thread-safe. Limits: order resolution is `binWidthHz/(rpm/60)` orders; a low rpm or a short frame makes the band narrower than one bin, so the nearest-bin reading is used; a peak-tracked rpm locks the strongest peak in 20–500 Hz, which may be a harmonic (pass the engine order); there is no tachometer resampling (this is not computed order tracking). Terminology follows ISO 13373-2 and ISO 10816. The Beta results are indicative only.

---

## 11. Accuracy and limitations

- **Relative, not absolute.** Levels are dBFS relative to the ADC full scale. A phone's microphone sensitivity, gain, and audio-source processing are unknown, so without an external reference and a known microphone sensitivity you cannot convert to dB SPL. Compare relative changes (same device, source, settings, distance) rather than absolute numbers.
- **Phone microphones are not measurement microphones.** Their frequency response is not flat, they often roll off at low and/or high frequencies, and their self-noise limits the quietest detectable signal. A phone "noise floor" is the floor of the phone's microphone and capture path, not the room's true floor. 96 kHz mode may reveal little above 24 kHz because the mic and voice-oriented capture path are band-limited.
- **AGC, noise suppression and processing.** `DEFAULT`, `MIC`, `VOICE_COMMUNICATION` and `CAMCORDER` sources may apply automatic gain control, noise suppression, high-pass filtering or DC removal before the app receives samples. AGC makes the floor and peaks move with loudness; prefer `UNPROCESSED` where available and listen for pumping. Switching source changes the gain, so re-baseline.
- **Settings change the numbers.** Per-bin broadband levels scale with `fs/N` and window ENBW; doubling `N` lowers bin levels ~3 dB and doubling `fs` raises them ~3 dB. Tone levels are coherent-gain compensated but not scalloping compensated. Compare like with like.
- **Max-hold is biased upward.** With decay disabled it rises above the average noise floor statistically (roughly +7 dB after 100 independent frames, +9 dB after 1000). It is a detector for intermittent events, not a floor estimator. It clears on a pan/zoom or double-tap reset and on a view-width change, but not on an FFT-size/window/filter change alone.
- **Waterfall resolution limits.** Times are quantised by the row bucket (e.g. 100 ms at the default 30 s span; 12.8 s at 3600 s); each cell is a maximum, not an average; 512 columns quantise frequency (use the spectrum's peak readout for exact frequencies); missing data is drawn as background.
- **Interpolation and harmonic markers are aids.** Parabolic interpolation assumes an isolated, well-resolved peak; the markers assume the inspected peak is the fundamental. Treat both as hypotheses to verify, not measurements.
- **Filters alter what you measure.** IIR notches/HP/LP have non-linear phase and ring; they precede the FFT and statistics. The capture file is unfiltered, which is the safest data to keep.
- **Other real-world effects.** Clipping creates false harmonics; wind/handling noise and reflections from the phone body affect the spectrum; air absorption and source directivity matter at high frequencies; ambient temperature affects microphone behaviour. For serious measurement, use a calibrated microphone and ADC with a known response, and record the setup.

---

## 12. Glossary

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
| PSD | Power spectral density: power per hertz (here dBFS/Hz); the ENBW scaling removes the FFT size and window from the white-noise level. |
| MAD | Median absolute deviation from the median; a robust spread statistic. Reported unscaled, so for Gaussian noise its expectation is about 0.6745 σ; the conventional scaled MAD is 1.4826 × MAD. |
| Spectral flatness | Geometric mean divided by arithmetic mean of bin power; low values indicate a spiky, tonal spectrum. |
| Crest factor | Peak magnitude divided by RMS of a frame; about 3.01 dB for a full-scale sine, higher for impulsive or noise-like content and lower for a clipped square wave. |
| LUFS / dBTP | K-weighted, gated loudness and oversampled true-peak measures; neither is directly comparable with the unweighted dBFS spectrum levels. |
| YIN | Time-domain pitch estimator based on the cumulative mean normalised difference function. |
| Spectral flux | Frame-to-frame magnitude change; here the half-wave rectified relative L2 norm. |
| Decimation | Reducing the sample rate by an integer factor after low-pass filtering. |

---

## 13. References

1. F. J. Harris, "On the use of windows for harmonic analysis with the discrete Fourier transform," *Proceedings of the IEEE*, vol. 66, no. 1, pp. 51–83, 1978. https://doi.org/10.1109/PROC.1978.10837
2. G. Heinzel, A. Rüdiger, R. Schilling, "Spectrum and spectral density estimation by the DFT, including a comprehensive list of window functions and some new flat-top windows," 2002. https://holometer.fnal.gov/GH_FFT.pdf
3. A. D'Antona, C. Ferrero, *Digital Signal Processing for Measurement Systems*, Springer, 2006, p. 70. https://doi.org/10.1007/0-387-28666-7
4. SciPy, `scipy.signal.windows.flattop` documentation. https://docs.scipy.org/doc/scipy/reference/generated/scipy.signal.windows.flattop.html
5. SciPy, `scipy.signal.iirnotch` documentation. https://docs.scipy.org/doc/scipy/reference/generated/scipy.signal.iirnotch.html
6. J. O. Smith III, *Spectral Audio Signal Processing* (W3K, 2011), "Quadratic Interpolation of Spectral Peaks." https://ccrma.stanford.edu/~jos/sasp/Quadratic_Interpolation_Spectral_Peaks.html
7. R. Bristow-Johnson, "Audio EQ Cookbook." https://www.w3.org/TR/audio-eq-cookbook/
8. National Instruments, "Understanding FFTs and Windowing." https://www.ni.com/en/shop/data-acquisition/measurement-fundamentals/analog-fundamentals/understanding-ffts-and-windowing.html
9. Matplotlib, "Choosing Colormaps in Matplotlib." https://matplotlib.org/stable/users/explain/colors/colormaps.html
10. P. Kovesi, "Good Colour Maps: How to Design Them," arXiv:1509.03700, 2015. https://arxiv.org/abs/1509.03700
11. F. Crameri, G. E. Shephard, P. J. Heron, "The misuse of colour in science communication," *Nature Communications*, vol. 11, 5444, 2020. https://doi.org/10.1038/s41467-020-19160-7
12. Android Developers, `AudioRecord` reference. https://developer.android.com/reference/android/media/AudioRecord
13. Android Developers, `MediaRecorder.AudioSource` reference. https://developer.android.com/reference/android/media/MediaRecorder.AudioSource
14. Audio Engineering Society, AES17-2015, "AES standard method for digital audio engineering — Measurement of digital audio equipment." https://www.aes.org/standards/
15. International Telecommunication Union, Recommendation ITU-R BS.1770-4, "Algorithms to measure audio programme loudness and true-peak audio level," 2015. https://www.itu.int/rec/R-REC-BS.1770/en
16. P. D. Welch, "The use of fast Fourier transform for the estimation of power spectra: A method based on time averaging over short, modified periodograms," *IEEE Transactions on Audio and Electroacoustics*, vol. 15, no. 2, pp. 70–73, 1967. https://doi.org/10.1109/TAU.1967.1161901
17. A. de Cheveigné, H. Kawahara, "YIN, a fundamental frequency estimator for speech and music," *The Journal of the Acoustical Society of America*, vol. 111, no. 4, pp. 1917–1930, 2002. https://doi.org/10.1121/1.1458024
18. J. C. Brown, M. S. Puckette, "An efficient algorithm for the calculation of a constant Q transform," *The Journal of the Acoustical Society of America*, vol. 92, no. 5, pp. 2698–2701, 1992. https://doi.org/10.1121/1.404385
19. P. J. Rousseeuw, C. Croux, "Alternatives to the median absolute deviation," *Journal of the American Statistical Association*, vol. 88, no. 424, pp. 1273–1283, 1993. https://doi.org/10.1080/01621459.1993.10476408
20. R. B. Randall, J. Antoni, "Rolling element bearing diagnostics—A tutorial," *Mechanical Systems and Signal Processing*, vol. 25, no. 2, pp. 485–520, 2011. https://doi.org/10.1016/j.ymssp.2010.07.017
21. J. P. Bello, L. Daudet, S. Abdallah, C. Duxbury, M. Davies, M. B. Sandler, "A tutorial on onset detection in music signals," *IEEE Transactions on Speech and Audio Processing*, vol. 13, no. 5, pp. 1035–1047, 2005. https://doi.org/10.1109/TSA.2005.851998
22. International Electrotechnical Commission, IEC 61672-1:2013, "Electroacoustics — Sound level meters — Part 1: Specifications." https://webstore.iec.ch/en/publication/5708
23. International Electrotechnical Commission, IEC 61260-1:2014, "Electroacoustics — Octave-band and fractional-octave-band filters — Part 1: Specifications." https://webstore.iec.ch/en/publication/5063
24. European Broadcasting Union, EBU R 128, "Loudness Recommendation." https://tech.ebu.ch/docs/r/r128.pdf
25. National Institute of Standards and Technology, FIPS PUB 180-4, "Secure Hash Standard (SHS)," August 2015. https://doi.org/10.6028/NIST.FIPS.180-4

*Window figures were computed from the exact coefficients in `WindowFunction.kt`; window choices follow the classic references above (Harris 1978; Heinzel et al. 2002) and the practical recommendations of NI's application note. The app's noise-hunting, waterfall, loudness and filter behaviour described here is taken from the implementation source files linked at the top of this document.*
