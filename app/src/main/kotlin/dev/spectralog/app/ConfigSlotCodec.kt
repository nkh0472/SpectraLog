package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import java.util.Base64

/**
 * Line-based, versioned text codec for configuration slots.
 *
 * The project has no JSON library on the app's runtime classpath, so slots are
 * encoded as `key=value` lines. Decoding is deliberately tolerant:
 *
 * - Configuration fields are matched by [AnalysisConfig] property name. A
 *   missing key falls back to the property default, so slots saved by an older
 *   build keep working when new preferences are added.
 * - Unknown keys (including runtime state such as baselines or replay
 *   positions, should any ever be present) are ignored.
 * - Unknown enum names, unparsable numbers and non-finite floats fall back to
 *   the property default, and booleans must be exactly `true` or `false`.
 * - Strings are Base64 encoded so curves may contain commas, newlines and
 *   non-ASCII text; a missing key means `null`.
 * - A library without the expected format line decodes as empty, malformed
 *   slot lines are skipped, duplicate ids keep the first slot and a dangling
 *   active id is cleared. The stored text is never overwritten by decoding.
 */
object ConfigSlotCodec {
    private const val FORMAT_LINE = "format=spectralog-config-slots"
    private const val VERSION_LINE = "version=1"
    private const val SLOT_SEPARATOR = '|'

    // ---- encoding ----

    fun encodeConfig(config: AnalysisConfig): String = buildString {
        fun put(key: String, value: Any?) {
            if (value == null) return
            append(key).append('=').append(value).append('\n')
        }
        put("sampleRate", config.sampleRate)
        put("fftSize", config.fftSize)
        put("window", config.window.name)
        put("analysisMode", config.analysisMode.name)
        put("cqtBinsPerOctave", config.cqtBinsPerOctave)
        put("cqtA4ReferenceHz", config.cqtA4ReferenceHz)
        put("intervalMs", config.intervalMs)
        put("source", config.source)
        put("inputChannel", config.inputChannel.name)
        put("inputDeviceId", config.inputDeviceId)
        if (config.inputDeviceName.isNotEmpty()) {
            put("inputDeviceName", encodeString(config.inputDeviceName))
        }
        put("subtractDc", config.subtractDc)
        put("filter", config.filter.name)
        val customFilter = config.customFilterSpec()
        put("customFilterType", customFilter.type.name)
        put("customFilterFrequencyHz", customFilter.frequencyHz)
        put("customFilterQ", customFilter.q)
        put("useTestSignal", config.useTestSignal)
        put("logScale", config.logScale)
        put("maxHold", config.maxHold)
        put("maxHoldDecay", config.maxHoldDecay)
        put("maxHoldDecayDbPerSec", config.maxHoldDecayDbPerSec)
        put("showPeaks", config.showPeaks)
        put("showHarmonics", config.showHarmonics)
        put("snapToPeak", config.snapToPeak)
        put("showLoudness", config.showLoudness)
        put("loudnessMethod", config.loudnessMethod.name)
        put("showWeighting", config.showWeighting)
        put("weighting", config.weighting.name)
        put("showSplOffset", config.showSplOffset)
        put("splOffsetDb", config.splOffsetDb)
        put("maxPeaks", config.maxPeaks)
        put("autoRange", config.autoRange)
        put("waterfallFraction", config.waterfallFraction)
        put("waterfallTimeSeconds", config.waterfallTimeSeconds)
        put("showWaterfallGuides", config.showWaterfallGuides)
        put("colormap", config.colormap)
        put("showScope", config.showScope)
        put("showTuner", config.showTuner)
        put("tunerMode", config.tunerMode)
        put("tunerReadoutConfidence", config.tunerReadoutConfidence)
        put("scopeTimePerDivMs", config.scopeTimePerDivMs)
        put("scopeRange", config.scopeRange.name)
        put("scopeTriggerLevel", config.scopeTriggerLevel)
        put("scopeTriggerRising", config.scopeTriggerRising)
        put("scopeCursors", config.scopeCursors)
        put("codec", config.codec.name)
        put("keepScreenOn", config.keepScreenOn)
        put("cacheFileLimit", config.cacheFileLimit)
        put("recordOnly", config.recordOnly)
        put("saveCapture", config.saveCapture)
        put("saveStats", config.saveStats)
        put("triggeredRecording", config.triggeredRecording)
        put("triggerThresholdDbfs", config.triggerThresholdDbfs)
        put("triggerPreRollSeconds", config.triggerPreRollSeconds)
        put("triggerPostRollSeconds", config.triggerPostRollSeconds)
        put("segmentDurationSeconds", config.segmentDurationSeconds)
        put("segmentMaxMegabytes", config.segmentMaxMegabytes)
        put("segmentRetentionCount", config.segmentRetentionCount)
        put("extendedStats", config.extendedStats)
        put("micCorrectionEnabled", config.micCorrectionEnabled)
        config.micCorrectionCsv?.let { put("micCorrectionCsv", encodeString(it)) }
        config.micCorrectionName?.let { put("micCorrectionName", encodeString(it)) }
        put("smoothCurve", config.smoothCurve)
        put("spectrumAveraging", config.spectrumAveraging.name)
        put("spectrumAverageFrames", config.spectrumAverageFrames)
        put("spectrumAverageTauMs", config.spectrumAverageTauMs)
    }

    fun encodeLibrary(library: ConfigSlotLibrary): String = buildString {
        append(FORMAT_LINE).append('\n')
        append(VERSION_LINE).append('\n')
        library.activeSlotId?.let { append("active=").append(encodeString(it)).append('\n') }
        for (slot in library.slots) {
            append("slot=")
                .append(encodeString(slot.id)).append(SLOT_SEPARATOR)
                .append(encodeString(slot.name)).append(SLOT_SEPARATOR)
                .append(encodeString(encodeConfig(slot.config)))
                .append('\n')
        }
    }

    private fun encodeString(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decodeStringOrNull(value: String): String? =
        try {
            String(Base64.getDecoder().decode(value.trim()), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            null
        }

    // ---- decoding ----

    fun decodeLibrary(text: String?): ConfigSlotLibrary {
        if (text.isNullOrBlank()) return ConfigSlotLibrary()
        var formatOk = false
        var activeId: String? = null
        val slots = ArrayList<ConfigSlot>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            if (separator <= 0) continue
            val key = line.substring(0, separator)
            val value = line.substring(separator + 1)
            when (key) {
                "format" -> formatOk = value == FORMAT_LINE.substringAfter('=')
                "active" -> activeId = decodeStringOrNull(value)?.takeIf { it.isNotEmpty() }
                "slot" -> parseSlot(value)?.let { slot ->
                    if (slots.none { it.id == slot.id }) slots.add(slot)
                }
            }
        }
        if (!formatOk) return ConfigSlotLibrary()
        val validActive = activeId?.takeIf { id -> slots.any { it.id == id } }
        return ConfigSlotLibrary(slots = slots, activeSlotId = validActive)
    }

    private fun parseSlot(value: String): ConfigSlot? {
        val parts = value.split(SLOT_SEPARATOR)
        if (parts.size < 3) return null
        val id = decodeStringOrNull(parts[0])?.takeIf { it.isNotEmpty() } ?: return null
        val name = decodeStringOrNull(parts[1])?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (name.length > ConfigSlotLibrary.MAX_NAME_LENGTH) return null
        val configText = decodeStringOrNull(parts[2]) ?: return null
        return ConfigSlot(id = id, name = name, config = decodeConfig(configText))
    }

    fun decodeConfig(text: String?): AnalysisConfig {
        val values = parseFields(text)
        if (values.isEmpty()) return AnalysisConfig()
        val defaults = AnalysisConfig()
        val inputDeviceId = values.intOr("inputDeviceId", defaults.inputDeviceId)
            .coerceAtLeast(InputSelection.SYSTEM_DEFAULT_ID)
        val inputDeviceName = if (inputDeviceId == InputSelection.SYSTEM_DEFAULT_ID) {
            ""
        } else {
            values["inputDeviceName"]?.let { decodeStringOrNull(it) } ?: ""
        }
        val sampleRate = values.intOr("sampleRate", defaults.sampleRate)
        val customFilter = BiquadSpec(
            values.enumOr("customFilterType", defaults.customFilterType),
            values.floatOr("customFilterFrequencyHz", defaults.customFilterFrequencyHz),
            values.floatOr("customFilterQ", defaults.customFilterQ),
        ).sanitized(sampleRate)
        return AnalysisConfig(
            sampleRate = sampleRate,
            fftSize = values.intOr("fftSize", defaults.fftSize),
            window = values.enumOr("window", defaults.window),
            analysisMode = values.enumOr("analysisMode", defaults.analysisMode),
            cqtBinsPerOctave = values.intOr("cqtBinsPerOctave", defaults.cqtBinsPerOctave)
                .takeIf { it in ConstantQ.SUPPORTED_BINS_PER_OCTAVE }
                ?: defaults.cqtBinsPerOctave,
            cqtA4ReferenceHz = values.intOr("cqtA4ReferenceHz", defaults.cqtA4ReferenceHz)
                .takeIf { it in AnalysisConfig.CQT_A4_REFERENCE_MIN_HZ..AnalysisConfig.CQT_A4_REFERENCE_MAX_HZ }
                ?: defaults.cqtA4ReferenceHz,
            intervalMs = values.intOr("intervalMs", defaults.intervalMs),
            source = values.intOr("source", defaults.source),
            inputChannel = values.enumOr("inputChannel", defaults.inputChannel),
            inputDeviceId = inputDeviceId,
            inputDeviceName = inputDeviceName,
            subtractDc = values.boolOr("subtractDc", defaults.subtractDc),
            filter = values.enumOr("filter", defaults.filter),
            customFilterType = customFilter.type,
            customFilterFrequencyHz = customFilter.frequencyHz,
            customFilterQ = customFilter.q,
            useTestSignal = values.boolOr("useTestSignal", defaults.useTestSignal),
            logScale = values.boolOr("logScale", defaults.logScale),
            maxHold = values.boolOr("maxHold", defaults.maxHold),
            maxHoldDecay = values.boolOr("maxHoldDecay", defaults.maxHoldDecay),
            maxHoldDecayDbPerSec = values.floatOr("maxHoldDecayDbPerSec", defaults.maxHoldDecayDbPerSec),
            showPeaks = values.boolOr("showPeaks", defaults.showPeaks),
            showHarmonics = values.boolOr("showHarmonics", defaults.showHarmonics),
            snapToPeak = values.boolOr("snapToPeak", defaults.snapToPeak),
            showLoudness = values.boolOr("showLoudness", defaults.showLoudness),
            loudnessMethod = values.enumOr("loudnessMethod", defaults.loudnessMethod),
            showWeighting = values.boolOr("showWeighting", defaults.showWeighting),
            weighting = values.enumOr("weighting", defaults.weighting),
            showSplOffset = values.boolOr("showSplOffset", defaults.showSplOffset),
            splOffsetDb = values.floatOr("splOffsetDb", defaults.splOffsetDb),
            maxPeaks = values.intOr("maxPeaks", defaults.maxPeaks),
            autoRange = values.boolOr("autoRange", defaults.autoRange),
            waterfallFraction = values.floatOr("waterfallFraction", defaults.waterfallFraction),
            waterfallTimeSeconds = values.intOr("waterfallTimeSeconds", defaults.waterfallTimeSeconds),
            showWaterfallGuides = values.boolOr("showWaterfallGuides", defaults.showWaterfallGuides),
            colormap = values.intOr("colormap", defaults.colormap),
            showScope = values.boolOr("showScope", defaults.showScope),
            showTuner = values.boolOr("showTuner", defaults.showTuner),
            tunerMode = values.boolOr("tunerMode", defaults.tunerMode),
            tunerReadoutConfidence = values.boolOr(
                "tunerReadoutConfidence",
                defaults.tunerReadoutConfidence,
            ),
            scopeTimePerDivMs = values.floatOr("scopeTimePerDivMs", defaults.scopeTimePerDivMs),
            scopeRange = values.enumOr("scopeRange", defaults.scopeRange),
            scopeTriggerLevel = values.floatOr("scopeTriggerLevel", defaults.scopeTriggerLevel),
            scopeTriggerRising = values.boolOr("scopeTriggerRising", defaults.scopeTriggerRising),
            scopeCursors = values.boolOr("scopeCursors", defaults.scopeCursors),
            codec = values.enumOr("codec", defaults.codec),
            keepScreenOn = values.boolOr("keepScreenOn", defaults.keepScreenOn),
            cacheFileLimit = values.intOr("cacheFileLimit", defaults.cacheFileLimit),
            recordOnly = values.boolOr("recordOnly", defaults.recordOnly),
            saveCapture = values.boolOr("saveCapture", defaults.saveCapture),
            saveStats = values.boolOr("saveStats", defaults.saveStats),
            triggeredRecording = values.boolOr("triggeredRecording", defaults.triggeredRecording),
            triggerThresholdDbfs = values.floatOr("triggerThresholdDbfs", defaults.triggerThresholdDbfs),
            triggerPreRollSeconds = values.intOr("triggerPreRollSeconds", defaults.triggerPreRollSeconds),
            triggerPostRollSeconds = values.intOr("triggerPostRollSeconds", defaults.triggerPostRollSeconds),
            segmentDurationSeconds = values.intOr("segmentDurationSeconds", defaults.segmentDurationSeconds),
            segmentMaxMegabytes = values.intOr("segmentMaxMegabytes", defaults.segmentMaxMegabytes),
            segmentRetentionCount = values.intOr("segmentRetentionCount", defaults.segmentRetentionCount),
            extendedStats = values.boolOr("extendedStats", defaults.extendedStats),
            micCorrectionEnabled = values.boolOr("micCorrectionEnabled", defaults.micCorrectionEnabled),
            // A present but undecodable curve becomes empty text rather than null so
            // that an enabled correction is rejected as invalid instead of silently
            // falling back to "no curve". A missing key still means null.
            micCorrectionCsv = values["micCorrectionCsv"]?.let { decodeStringOrNull(it) ?: "" },
            micCorrectionName = values["micCorrectionName"]?.let { decodeStringOrNull(it) },
            smoothCurve = values.boolOr("smoothCurve", defaults.smoothCurve),
            spectrumAveraging = values.enumOr("spectrumAveraging", defaults.spectrumAveraging),
            spectrumAverageFrames = values.intOr("spectrumAverageFrames", defaults.spectrumAverageFrames),
            spectrumAverageTauMs = values.intOr("spectrumAverageTauMs", defaults.spectrumAverageTauMs),
        )
    }

    private fun parseFields(text: String?): Map<String, String> {
        if (text.isNullOrEmpty()) return emptyMap()
        val fields = LinkedHashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            if (separator <= 0) continue
            fields[line.substring(0, separator).trim()] = line.substring(separator + 1).trim()
        }
        return fields
    }

    private fun Map<String, String>.intOr(key: String, default: Int): Int =
        this[key]?.toIntOrNull() ?: default

    private fun Map<String, String>.floatOr(key: String, default: Float): Float =
        this[key]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default

    private fun Map<String, String>.boolOr(key: String, default: Boolean): Boolean =
        when (this[key]) {
            "true" -> true
            "false" -> false
            else -> default
        }

    private inline fun <reified T : Enum<T>> Map<String, String>.enumOr(key: String, default: T): T {
        val raw = this[key] ?: return default
        return enumValues<T>().firstOrNull { it.name == raw } ?: default
    }
}
