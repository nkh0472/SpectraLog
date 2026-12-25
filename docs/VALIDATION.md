# Measurement checks and reference methods

English | [简体中文](zh-CN/VALIDATION.md) · [Field guide](USAGE.md) · [Definitions](ALGORITHMS.md) · [Output schema](FORMAT.md)

Use these checks to isolate a discrepancy in the signal source, level convention, analysis or export. Numerical predictions below are calculated for the stated inputs. They are neither device test results nor certification tolerances.

## 1. Establish a reproducible reference

Keep the original file. Record app version, device/OS, source and route, actual sample rate, channel conversion, analysis mode, N, hop, window, averaging, filtering, correction curve and output mode. Record microphone position, orientation, source state and duration for acoustic comparisons. Change one variable at a time. For a physical test, collect A → B → A again. If the two A readings differ by as much as the effect, report the range and repeat under more stable conditions.

| Input | What a match establishes | What remains untested |
| --- | --- | --- |
| Built-in generator | Digital analysis and readout at the configured rate | Microphone, analog gain and acoustic response |
| Known mono WAV imported twice | Decode, repeatability and sensitivity to changed settings | Live capture timing and Android input processing |
| Microphone at a fixed position | Relative change for that device and route | Absolute SPL, other devices and other positions |

### Check A · Peak, RMS and leakage

Use the built-in signal at 48 kHz, FFT 4096, von Hann, 25 ms. Disable averaging, smoothing, correction, filtering and max hold. Read the current peak after the first full frame. Compare a normal recording with replay of the same SPLG.

- [TestSignalGenerator](../core/src/main/kotlin/dev/spectralog/core/signal/TestSignal.kt) supplies amplitudes 0.25, 0.0025 and 0.0015 at 1, 2 and 3 kHz plus low-level noise. Ideal isolated peak levels are −12.04, −52.04 and −56.48 dBFS. Long-term RMS is about −15.05 dBFS from `10 log10(Σ Aᵢ² / 2)`, neglecting noise.
- Bin spacing is 11.71875 Hz. The fundamental lies at bin 85⅓, between 996.09375 and 1007.8125 Hz. Peak interpolation can improve frequency estimation while the tallest bin still reads low. Compare Flat-top with Hann for amplitude, holding N fixed. The third harmonic is centred at bin 256.
- A 25 ms hop advances 1200 samples. Each frame spans 85.33 ms, with 70.70% overlap. Consecutive readings share data. A 40 Hz analysis cadence does not imply 25 ms event resolution.
- For a bin-centred control, import a mono 48 kHz sine at 1500 Hz, peak 0.25, lasting at least 3 s. Inspect the steady middle at bin 128. Expect approximately −12.04 dBFS peak and −15.05 dBFS RMS. Check for clipping, stereo cancellation and automatic gain before attributing a larger discrepancy to FFT normalization.

[Generator regression test](../core/src/test/kotlin/dev/spectralog/core/signal/TestSignalSpectrumTest.kt) documents the automated case. Its tolerances apply to that fixture only. The live generator uses floats, while a saved capture passes through PCM16 quantization.

### Check B · Noise density and averaging

Replay the same stationary broadband mono noise. Use a common interior band well away from DC and Nyquist, no correction or filters and the same window. Compare 4096 and 8192 samples over equal durations. Use several intervals and report dispersion. Avoid repeating a short noise loop, which introduces a line spectrum.

| Quantity | Expected when N doubles at fixed sample rate | Explanation |
| --- | --- | --- |
| Mean interior bin power, white noise | About −3.01 dB | Each bin collects half the bandwidth |
| Mean power per Hz | Approximately unchanged | The effective noise bandwidth also halves |
| Centred stationary tone amplitude | Approximately unchanged | Coherent gain normalization |
| CSV quiet-bin percentile | May move independently of mean PSD | Percentile, occupancy and averaging affect it |

For an independent check, [SciPy periodogram](https://docs.scipy.org/doc/scipy/reference/generated/scipy.signal.periodogram.html) distinguishes spectrum from density. Use identical normalized samples, the exact symmetric window coefficients, one-sided output, no extra detrending and an interior band. Disable app DC subtraction for this comparison. Compare **linear mean** density before taking logs. SciPy’s one-sided power spectrum for an interior sine is RMS². SpectraLog’s peak-amplitude dB must be converted by `10^(L/10)/2` first. Divide by `fs Σw²/(Σw)²` for density. Exclude floor-clipped bins from the experiment by choosing sufficient signal level. A rejected tonal PSD estimate is not a zero.

[Harris (1978)](https://doi.org/10.1109/PROC.1978.10837) covers leakage and window trade-offs. [Welch (1967)](https://doi.org/10.1109/TAU.1967.1161901) averages modified periodograms. An exponential display history and a finite equal-weight average have different weighting and effective sample counts. Overlap alone does not supply independent trials.

## 2. Compare methods within their scope

| Reference | Implementation and practical check |
| --- | --- |
| [IEC 61260-1:2014](https://webstore.iec.ch/en/publication/5063) · fractional-octave filters | Compare the response of a **fixed** band to equal-level stepped sines at its centre and around both edges. Let the filter settle at every step. Record the relative drop, sample rate and neighbouring responses. The app uses nominal centres and biquads. One centre check cannot establish a filter class. |
| [Brown & Puckette (1992)](https://doi.org/10.1121/1.404385) · constant Q and [W3C Audio EQ Cookbook](https://www.w3.org/TR/audio-eq-cookbook/) · biquads | The app uses 24 geometrically spaced band-pass sections per octave. Compare centre frequencies and steady gain. Kernel length, transient response and phase from a reference CQT need not match this filter bank. |
| [IEC 61672-1:2013](https://webstore.iec.ch/en/publication/5708) · sound level meters | With fixed gain, compare A, C and Z near 1 kHz, then at a low frequency. Use a digital input to isolate weighting. A scalar offset only aligns one reference reading. It cannot correct nonlinear gain, directionality or frequency response. |
| [ITU-R BS.1770](https://www.itu.int/rec/R-REC-BS.1770/en) · programme loudness and true peak | The series lists revision 5 (11/2023). The implementation describes a revision 4 style meter with binned gating and 4× true-peak estimation. Compare the **same mono downmix** after reset. Separate momentary (400 ms), short-term (3 s) and integrated results. Keep leading/trailing silence identical. A stereo programme measurement is a different input. |

For a band check near 1 kHz, the base-2 third-octave design gives illustrative edges `1000 × 2^(±1/6)` ≈ 891 and 1122 Hz. These are design probes, not IEC tolerance limits. Vary the sample rate to expose digital frequency warping. For loudness, record the exact reference meter revision, channel weights, gating and oversampling. Report deviations by test case. Do not infer conformity from agreement on a single signal.

## 3. Preserve evidence

Save the SPLG, sidecar, settings and exact interval examined. State whether a result came from a live frame, a CSV row or an offline summary. For time alignment use decoded sample counts. Document gaps and discarded intervals. A screenshot with automatic scaling or background subtraction alone cannot reconstruct a measurement. Share recordings only with permission.
