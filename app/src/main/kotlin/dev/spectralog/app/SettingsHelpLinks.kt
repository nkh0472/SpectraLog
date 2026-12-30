package dev.spectralog.app

import java.util.Locale

/**
 * Destination in the bundled documentation for a settings row: a document plus
 * the English and Chinese heading anchors. Anchors are the deterministic slugs
 * of the actual bundled headings (validated by unit tests against the real
 * docs). A null anchor means the top of the document.
 */
data class LearningTarget(
    val doc: LearningDoc,
    val englishAnchor: String?,
    val chineseAnchor: String? = englishAnchor,
)

/**
 * Maps every settings key (the `pref_*` resource name without the `pref_`
 * prefix, matching [SettingsTierMap] ids) to the most relevant documentation
 * chapter. Unknown keys fall back to the USAGE table of contents.
 */
object SettingsHelpLinks {
    /** Fallback: top of the practical usage guide (its table of contents). */
    val FALLBACK: LearningTarget = LearningTarget(LearningDoc.USAGE, null, null)

    private val LINKS: Map<String, LearningTarget> = mapOf(
        // General / getting started
        "language" to usage("6-recommended-starting-settings", "6-推荐的起始设置"),
        "theme" to usage("6-recommended-starting-settings", "6-推荐的起始设置"),
        "slots" to usage("6-recommended-starting-settings", "6-推荐的起始设置"),
        "capability_check" to usage("6-recommended-starting-settings", "6-推荐的起始设置"),
        "live_check" to usage("3-interpreting-the-current-benchmark", "3-如何解读现有基准测试"),
        "benchmark" to usage("3-interpreting-the-current-benchmark", "3-如何解读现有基准测试"),
        "test_signal" to overview("3-quick-start--1-khz-signal-check", "3-快速开始--1-khz-信号检查"),
        "keep_screen_on" to overview("44-settings-and-performance", "44-设置与性能"),
        // Input / analysis core
        "source" to algorithms("32-android-audio-sources", "32-android-音频源"),
        "input_device" to usage("61-analysis-and-display", "61-分析与显示"),
        "input_channel" to usage("61-analysis-and-display", "61-分析与显示"),
        "sample_rate" to algorithms("3-sample-rate-nyquist-and-the-microphone-path", "3-采样率奈奎斯特与麦克风链路"),
        "analysis_mode" to algorithms("23-13-octave-and-constant-q-band-analysis", "23-13-倍频程与-constant-q-频带分析"),
        "cqt_bins_per_octave" to algorithms("23-13-octave-and-constant-q-band-analysis", "23-13-倍频程与-constant-q-频带分析"),
        "cqt_a4_reference" to algorithms("23-13-octave-and-constant-q-band-analysis", "23-13-倍频程与-constant-q-频带分析"),
        "fft_size" to algorithms("2-fft-size-sample-rate-and-time-resolution", "2-fft-大小采样率与时间分辨率"),
        "window" to algorithms("1-window-functions", "1-窗函数"),
        "interval" to algorithms("22-transform-interval-and-overlap", "22-变换间隔与重叠"),
        "subtract_dc" to algorithms("02-signal-model-and-normalization-conventions", "02-信号模型与归一化约定"),
        "filter" to algorithms("8-filters", "8-滤波器"),
        // Averaging, display and level readouts
        "spectrum_averaging" to algorithms("45-spectrum-averaging-and-display-smoothing", "45-频谱平均与显示平滑"),
        "average_frames" to algorithms("45-spectrum-averaging-and-display-smoothing", "45-频谱平均与显示平滑"),
        "average_tau" to algorithms("45-spectrum-averaging-and-display-smoothing", "45-频谱平均与显示平滑"),
        "smooth_curve" to algorithms("45-spectrum-averaging-and-display-smoothing", "45-频谱平均与显示平滑"),
        "log_scale" to usage("61-analysis-and-display", "61-分析与显示"),
        "auto_range" to algorithms("411-recommended-db-display-window", "411-推荐的-db-显示窗口"),
        "max_hold" to algorithms("46-max-hold-behaviour-and-caveats", "46-最大值保持的行为与注意事项"),
        "max_hold_decay" to algorithms("46-max-hold-behaviour-and-caveats", "46-最大值保持的行为与注意事项"),
        "max_hold_decay_rate" to algorithms("46-max-hold-behaviour-and-caveats", "46-最大值保持的行为与注意事项"),
        "baseline" to usage("73-c-compare-beforeafter-with-the-baseline", "73-c-用基线比较前后变化"),
        "show_peaks" to algorithms("5-peak-interpolation-and-harmonic-markers", "5-峰值插值与谐波标记"),
        "peak_count" to algorithms("51-peak-readout", "51-峰值读数"),
        "snap_to_peak" to algorithms("47-signal-readouts-and-interaction-helpers", "47-信号读数与交互辅助"),
        "show_harmonics" to algorithms("511-harmonic-markers", "511-谐波标记"),
        "show_loudness" to algorithms("49-loudness-metering-lufs", "49-响度计量lufs"),
        "loudness_method" to algorithms("49-loudness-metering-lufs", "49-响度计量lufs"),
        "show_weighting" to algorithms("410-acz-frequency-weighting", "410-acz-频率计权"),
        "weighting" to algorithms("410-acz-frequency-weighting", "410-acz-频率计权"),
        "show_spl_offset" to usage("77-g-use-the-approximate-db-spl-offset-safely", "77-g-安全地使用近似-db-spl-偏移"),
        "spl_offset_db" to usage("77-g-use-the-approximate-db-spl-offset-safely", "77-g-安全地使用近似-db-spl-偏移"),
        "mic_correction" to usage(
            "76-f-edit-the-microphone-correction-and-export-corrected-statistics",
            "76-f-编辑麦克风校正并导出校正后的统计",
        ),
        "show_scope" to usage("78-h-oscilloscope-trigger-and-tuner", "78-h-示波器触发与调音器"),
        "show_tuner" to usage("78-h-oscilloscope-trigger-and-tuner", "78-h-示波器触发与调音器"),
        "tuner_readout_confidence" to usage("78-h-oscilloscope-trigger-and-tuner", "78-h-示波器触发与调音器"),
        "waterfall_time" to algorithms("6-waterfall-parameters", "6-瀑布图参数"),
        "waterfall_guides" to algorithms("47-signal-readouts-and-interaction-helpers", "47-信号读数与交互辅助"),
        "colormap" to algorithms("7-colormaps", "7-色标"),
        // Recording, export and files
        "save_capture" to usage(
            "72-b-record-and-export-splg-csv-extended-statistics-and-session-zip",
            "72-b-录制并导出-splgcsv扩展统计与会话-zip",
        ),
        "save_stats" to usage(
            "72-b-record-and-export-splg-csv-extended-statistics-and-session-zip",
            "72-b-录制并导出-splgcsv扩展统计与会话-zip",
        ),
        "record_only" to usage(
            "72-b-record-and-export-splg-csv-extended-statistics-and-session-zip",
            "72-b-录制并导出-splgcsv扩展统计与会话-zip",
        ),
        "triggered_recording" to usage(
            "74-d-triggered-recording-with-pre-roll-and-post-roll",
            "74-d-带预录与后录的触发式录音",
        ),
        "trigger_threshold" to usage(
            "74-d-triggered-recording-with-pre-roll-and-post-roll",
            "74-d-带预录与后录的触发式录音",
        ),
        "trigger_pre_roll" to usage(
            "74-d-triggered-recording-with-pre-roll-and-post-roll",
            "74-d-带预录与后录的触发式录音",
        ),
        "trigger_post_roll" to usage(
            "74-d-triggered-recording-with-pre-roll-and-post-roll",
            "74-d-带预录与后录的触发式录音",
        ),
        "segment_duration" to usage("75-e-rolling-segments-and-retention", "75-e-滚动分段与保留"),
        "segment_size" to usage("75-e-rolling-segments-and-retention", "75-e-滚动分段与保留"),
        "segment_retention" to usage("75-e-rolling-segments-and-retention", "75-e-滚动分段与保留"),
        "extended_stats" to format("23-extended-statistics-csv", "23-扩展统计-csv"),
        "codec" to format("1-splg-v1", "1-splg-v1"),
        "cache_files" to usage("79-i-replay-and-import-wavrf64-or-compressed-audio", "79-i-回放并导入-wavrf64-或压缩音频"),
    )

    /** All mapped setting ids (for coverage tests and diagnostics). */
    val settingIds: Set<String> get() = LINKS.keys

    /**
     * Looks up the documentation destination for a settings key. Accepts the
     * `pref_*` resource name or the bare id; unknown keys return [FALLBACK].
     */
    fun targetFor(settingId: String): LearningTarget {
        val key = normalize(settingId)
        return LINKS[key] ?: FALLBACK
    }

    /** True when [settingId] has an explicit mapping (not the fallback). */
    fun hasMapping(settingId: String): Boolean = normalize(settingId) in LINKS

    private fun normalize(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).removePrefix("pref_")

    /**
     * Resolves a target to the document path + anchor for the chosen language:
     * the Chinese copy/anchor when Chinese is selected and the Chinese doc
     * exists, otherwise English. [exists] is a repo-relative path predicate.
     */
    fun resolve(target: LearningTarget, chinese: Boolean, exists: (String) -> Boolean): Pair<String, String?> {
        val useChinese = chinese && exists(target.doc.chinesePath)
        val path = if (useChinese) target.doc.chinesePath else target.doc.englishPath
        val anchor = if (useChinese) target.chineseAnchor ?: target.englishAnchor else target.englishAnchor
        return path to anchor
    }

    private fun usage(anchor: String?, zh: String?) = LearningTarget(LearningDoc.USAGE, anchor, zh)
    private fun algorithms(anchor: String?, zh: String?) = LearningTarget(LearningDoc.ALGORITHMS, anchor, zh)
    private fun overview(anchor: String?, zh: String?) = LearningTarget(LearningDoc.OVERVIEW, anchor, zh)
    private fun format(anchor: String?, zh: String?) = LearningTarget(LearningDoc.FORMAT, anchor, zh)
}
