package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction

object UiLabels {
    fun window(context: Context, window: WindowFunction): String = context.getString(
        when (window) {
            WindowFunction.VON_HANN -> R.string.window_von_hann
            WindowFunction.HAMMING -> R.string.window_hamming
            WindowFunction.BLACKMAN -> R.string.window_blackman
            WindowFunction.BLACKMAN_HARRIS -> R.string.window_blackman_harris
            WindowFunction.FLAT_TOP -> R.string.window_flat_top
            WindowFunction.RECTANGULAR -> R.string.window_rectangular
            WindowFunction.TRIANGULAR -> R.string.window_triangular
            WindowFunction.WELCH -> R.string.window_welch
            WindowFunction.COSINE -> R.string.window_cosine
        },
    )

    fun colormap(context: Context, index: Int): String = context.getString(
        when (index) {
            Colormap.VIRIDIS -> R.string.colormap_viridis
            Colormap.MAGMA -> R.string.colormap_magma
            Colormap.INFERNO -> R.string.colormap_inferno
            Colormap.PLASMA -> R.string.colormap_plasma
            Colormap.ROSEUS_REVERSED -> R.string.colormap_roseus_reversed
            Colormap.GRAY -> R.string.colormap_gray
            else -> R.string.colormap_roseus
        },
    )

    fun analysisMode(context: Context, mode: AnalysisMode): String = context.getString(
        when (mode) {
            AnalysisMode.FFT -> R.string.analysis_mode_fft
            AnalysisMode.THIRD_OCTAVE -> R.string.analysis_mode_third_octave
            AnalysisMode.CQT -> R.string.analysis_mode_cqt
        },
    )

    fun filter(context: Context, preset: FilterPreset): String = context.getString(
        when (preset) {
            FilterPreset.NONE -> R.string.filter_none
            FilterPreset.DC_BLOCK -> R.string.filter_dc_block
            FilterPreset.HIGH_PASS_20 -> R.string.filter_high_pass_20
            FilterPreset.LOW_PASS_12K -> R.string.filter_low_pass_12k
            FilterPreset.SPEECH_BAND -> R.string.filter_speech_band
            FilterPreset.NOTCH_50 -> R.string.filter_notch_50
            FilterPreset.NOTCH_60 -> R.string.filter_notch_60
            FilterPreset.MAINS_50 -> R.string.filter_mains_50
            FilterPreset.MAINS_60 -> R.string.filter_mains_60
            FilterPreset.CUSTOM -> R.string.filter_custom
        },
    )

    fun biquadType(context: Context, type: dev.spectralog.core.dsp.BiquadFilter.Type): String =
        context.getString(
            when (type) {
                dev.spectralog.core.dsp.BiquadFilter.Type.LOW_PASS -> R.string.filter_type_low_pass
                dev.spectralog.core.dsp.BiquadFilter.Type.HIGH_PASS -> R.string.filter_type_high_pass
                dev.spectralog.core.dsp.BiquadFilter.Type.BAND_PASS -> R.string.filter_type_band_pass
                dev.spectralog.core.dsp.BiquadFilter.Type.NOTCH -> R.string.filter_type_notch
            },
        )

    fun codec(context: Context, codec: dev.spectralog.core.format.SplgFormat.Codec): String = context.getString(
        when (codec) {
            dev.spectralog.core.format.SplgFormat.Codec.PCM16_DEFLATE -> R.string.codec_deflate
            else -> R.string.codec_raw
        },
    )

    fun loudnessMethod(context: Context, method: LoudnessMethod): String = context.getString(
        when (method) {
            LoudnessMethod.LUFS -> R.string.loudness_lufs
            LoudnessMethod.RMS -> R.string.loudness_rms
        },
    )

    fun weighting(context: Context, weighting: AcousticWeighting): String = context.getString(
        when (weighting) {
            AcousticWeighting.A -> R.string.weighting_a
            AcousticWeighting.C -> R.string.weighting_c
            AcousticWeighting.Z -> R.string.weighting_z
        },
    )

    fun spectrumAveraging(context: Context, mode: SpectrumAveraging): String = context.getString(
        when (mode) {
            SpectrumAveraging.NONE -> R.string.spectrum_averaging_none
            SpectrumAveraging.POWER_AVERAGE -> R.string.spectrum_averaging_power
            SpectrumAveraging.EXPONENTIAL -> R.string.spectrum_averaging_exponential
        },
    )
}
