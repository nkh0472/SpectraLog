package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ConfigSlotTest {
    private val validCsv =
        "# Studio mic — calibrated 2026\nfreq_hz,gain_db\n100,0.5\n1000,3.25\n10000,-2\n"

    private fun fullConfig(): AnalysisConfig = AnalysisConfig(
        sampleRate = 96000,
        fftSize = 8192,
        window = WindowFunction.BLACKMAN_HARRIS,
        analysisMode = AnalysisMode.THIRD_OCTAVE,
        cqtBinsPerOctave = 48,
        cqtA4ReferenceHz = 442,
        intervalMs = 40,
        source = 7,
        inputChannel = InputChannel.RIGHT,
        inputDeviceId = 42,
        inputDeviceName = "USB audio · Studio",
        subtractDc = false,
        filter = FilterPreset.SPEECH_BAND,
        useTestSignal = true,
        logScale = false,
        maxHold = false,
        maxHoldDecay = true,
        maxHoldDecayDbPerSec = 4.5f,
        showPeaks = false,
        showHarmonics = true,
        snapToPeak = true,
        showLoudness = false,
        loudnessMethod = LoudnessMethod.RMS,
        showWeighting = true,
        weighting = AcousticWeighting.C,
        showSplOffset = true,
        splOffsetDb = 94.25f,
        maxPeaks = 3,
        autoRange = false,
        waterfallFraction = 0.6f,
        waterfallTimeSeconds = 60,
        showWaterfallGuides = true,
        colormap = Colormap.PLASMA,
        showScope = true,
        showTuner = true,
        tunerMode = true,
        tunerReadoutConfidence = true,
        scopeTimePerDivMs = 5f,
        scopeRange = ScopeRange.QUARTER,
        scopeTriggerLevel = 0.25f,
        scopeTriggerRising = false,
        scopeCursors = true,
        codec = SplgFormat.Codec.PCM16_RAW,
        keepScreenOn = false,
        cacheFileLimit = 8,
        recordOnly = true,
        saveCapture = false,
        saveStats = false,
        triggeredRecording = true,
        triggerThresholdDbfs = -42.5f,
        triggerPreRollSeconds = 2,
        triggerPostRollSeconds = 3,
        segmentDurationSeconds = 120,
        segmentMaxMegabytes = 64,
        segmentRetentionCount = 5,
        extendedStats = true,
        micCorrectionEnabled = true,
        micCorrectionCsv = validCsv,
        micCorrectionName = "Studio mic",
        smoothCurve = true,
        spectrumAveraging = SpectrumAveraging.EXPONENTIAL,
        spectrumAverageFrames = 16,
        spectrumAverageTauMs = 750,
    )

    private fun b64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    @Test
    fun configRoundTripPreservesEveryField() {
        val config = fullConfig()
        val encoded = ConfigSlotCodec.encodeConfig(config)
        val decoded = ConfigSlotCodec.decodeConfig(encoded)
        assertEquals(config, decoded)
        // The curve is embedded as text, so commas, newlines and non-ASCII
        // content survive exactly and keep the same parsed hash.
        assertEquals(validCsv, decoded.micCorrectionCsv)
        assertEquals(
            MicCorrectionCurve.parseCsv(validCsv).sha256,
            MicCorrectionCurve.parseCsv(decoded.micCorrectionCsv!!).sha256,
        )
    }

    @Test
    fun missingKeysAndControllersDefaultsArePreserved() {
        val defaults = AnalysisConfig()
        assertTrue(defaults.snapToPeak)
        assertTrue(defaults.smoothCurve)
        assertEquals(24, defaults.cqtBinsPerOctave)
        assertEquals(defaults, ConfigSlotCodec.decodeConfig(null))
        assertEquals(defaults, ConfigSlotCodec.decodeConfig(""))
        assertEquals(defaults, ConfigSlotCodec.decodeConfig(ConfigSlotCodec.encodeConfig(defaults)))
    }

    @Test
    fun cqtBinsPerOctaveRoundTripsAndUnsupportedValuesFallBack() {
        for (bpo in listOf(12, 24, 48)) {
            val config = AnalysisConfig(analysisMode = AnalysisMode.CQT, cqtBinsPerOctave = bpo)
            val encoded = ConfigSlotCodec.encodeConfig(config)
            assertTrue(encoded.contains("cqtBinsPerOctave=$bpo"))
            assertEquals(config, ConfigSlotCodec.decodeConfig(encoded))
        }
        // Old slots without the key keep the historical 24-bin default.
        assertEquals(24, ConfigSlotCodec.decodeConfig("analysisMode=CQT\n").cqtBinsPerOctave)
        // Values outside the supported choices fall back to the default.
        for (bad in listOf("0", "-12", "7", "not-a-number")) {
            assertEquals(
                "cqtBinsPerOctave=$bad",
                24,
                ConfigSlotCodec.decodeConfig("cqtBinsPerOctave=$bad\n").cqtBinsPerOctave,
            )
        }
    }

    @Test
    fun cqtA4ReferenceRoundTripsAndOutOfRangeValuesFallBack() {
        val config = AnalysisConfig(analysisMode = AnalysisMode.CQT, cqtA4ReferenceHz = 442)
        val encoded = ConfigSlotCodec.encodeConfig(config)
        assertTrue(encoded.contains("cqtA4ReferenceHz=442"))
        assertEquals(config, ConfigSlotCodec.decodeConfig(encoded))
        assertEquals(440, ConfigSlotCodec.decodeConfig("analysisMode=CQT\n").cqtA4ReferenceHz)
        assertEquals(400, ConfigSlotCodec.decodeConfig("cqtA4ReferenceHz=400\n").cqtA4ReferenceHz)
        assertEquals(480, ConfigSlotCodec.decodeConfig("cqtA4ReferenceHz=480\n").cqtA4ReferenceHz)
        for (bad in listOf("399", "481", "0", "-440", "not-a-number")) {
            assertEquals(
                "cqtA4ReferenceHz=$bad",
                440,
                ConfigSlotCodec.decodeConfig("cqtA4ReferenceHz=$bad\n").cqtA4ReferenceHz,
            )
        }
        // The A4 reference only drives the note-name axis labels, so changing it
        // must not require restarting the audio service.
        assertFalse(
            AnalysisConfig(analysisMode = AnalysisMode.CQT, cqtA4ReferenceHz = 442)
                .requiresRestart(AnalysisConfig(analysisMode = AnalysisMode.CQT, cqtA4ReferenceHz = 440)),
        )
    }

    @Test
    fun missingDisplayBooleansFallBackToNewDefaultsButExplicitFalseWins() {
        val decoded = ConfigSlotCodec.decodeConfig("fftSize=2048\n")
        assertTrue(decoded.snapToPeak)
        assertTrue(decoded.smoothCurve)
        val explicitOff = ConfigSlotCodec.decodeConfig("snapToPeak=false\nsmoothCurve=false\n")
        assertFalse(explicitOff.snapToPeak)
        assertFalse(explicitOff.smoothCurve)
        // Older slots that stored the previous defaults without the keys decode
        // to the new defaults; explicit values (including false) are preserved.
        val legacy = ConfigSlotCodec.encodeConfig(fullConfig()).lineSequence()
            .filterNot { it.startsWith("snapToPeak=") || it.startsWith("smoothCurve=") }
            .joinToString("\n")
        val legacyDecoded = ConfigSlotCodec.decodeConfig(legacy)
        assertTrue(legacyDecoded.snapToPeak)
        assertTrue(legacyDecoded.smoothCurve)
    }

    @Test
    fun unknownAndMalformedValuesFallBackToDefaults() {
        val decoded = ConfigSlotCodec.decodeConfig(
            """
            sampleRate=not-a-number
            fftSize=2048
            window=NO_SUCH_WINDOW
            subtractDc=yes
            filter=SPEECH_BAND
            colormap=3
            splOffsetDb=NaN
            waterfallFraction=Infinity
            micCorrectionName=%%%
            micCorrectionCsv=not-base64!!
            """.trimIndent(),
        )
        assertEquals(48000, decoded.sampleRate)
        assertEquals(2048, decoded.fftSize)
        assertEquals(WindowFunction.VON_HANN, decoded.window)
        assertEquals(true, decoded.subtractDc)
        assertEquals(FilterPreset.SPEECH_BAND, decoded.filter)
        assertEquals(Colormap.PLASMA, decoded.colormap)
        assertEquals(0f, decoded.splOffsetDb, 0f)
        assertEquals(0.45f, decoded.waterfallFraction, 0f)
        assertNull(decoded.micCorrectionName)
        // A present but undecodable curve is empty text, not null, so an enabled
        // correction becomes invalid instead of silently disabling the curve.
        assertEquals("", decoded.micCorrectionCsv)
    }

    @Test
    fun customFilterRoundTripsAndLegacySlotKeepsPreset() {
        val custom = AnalysisConfig(
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.BAND_PASS,
            customFilterFrequencyHz = 2500f,
            customFilterQ = 6f,
        )
        val encoded = ConfigSlotCodec.encodeConfig(custom)
        assertTrue(encoded.contains("filter=CUSTOM"))
        assertEquals(custom, ConfigSlotCodec.decodeConfig(encoded))
        assertEquals("CUSTOM:BAND_PASS:2500.0:6.0", custom.filterMetadataValue())

        // Slots saved before the custom filter existed only carry the preset.
        val legacy = ConfigSlotCodec.decodeConfig("filter=SPEECH_BAND\nsampleRate=48000\n")
        assertEquals(FilterPreset.SPEECH_BAND, legacy.filter)
        assertEquals(BiquadFilter.Type.LOW_PASS, legacy.customFilterType)
        assertEquals(BiquadSpec.DEFAULT_FREQUENCY_HZ, legacy.customFilterFrequencyHz)
        assertEquals(BiquadSpec.DEFAULT_Q, legacy.customFilterQ)

        val legacyCustom = ConfigSlotCodec.decodeConfig("filter=CUSTOM\n")
        assertEquals(FilterPreset.CUSTOM, legacyCustom.filter)
        assertEquals(BiquadFilter.Type.LOW_PASS, legacyCustom.customFilterType)
        assertEquals(BiquadSpec.DEFAULT_Q, legacyCustom.customFilterQ)
    }

    @Test
    fun customFilterDecodeClampsStoredValuesToSampleRate() {
        val decoded = ConfigSlotCodec.decodeConfig(
            "filter=CUSTOM\nsampleRate=16000\ncustomFilterType=NOTCH\n" +
                "customFilterFrequencyHz=60000\ncustomFilterQ=99\n",
        )
        assertEquals(FilterPreset.CUSTOM, decoded.filter)
        assertEquals(BiquadFilter.Type.NOTCH, decoded.customFilterType)
        assertEquals(7200f, decoded.customFilterFrequencyHz, 0f)
        assertEquals(30f, decoded.customFilterQ, 0f)
        assertEquals("CUSTOM:NOTCH:7200.0:30.0", decoded.filterMetadataValue())
    }

    @Test
    fun unknownCustomFilterKeysAreIgnored() {
        val decoded = ConfigSlotCodec.decodeConfig(
            "filter=CUSTOM\ncustomFilterType=NO_SUCH_TYPE\n" +
                "customFilterFrequencyHz=not-a-number\ncustomFilterQ=NaN\n",
        )
        assertEquals(FilterPreset.CUSTOM, decoded.filter)
        assertEquals(BiquadFilter.Type.LOW_PASS, decoded.customFilterType)
        assertEquals(BiquadSpec.DEFAULT_FREQUENCY_HZ, decoded.customFilterFrequencyHz)
        assertEquals(BiquadSpec.DEFAULT_Q, decoded.customFilterQ)
    }

    @Test
    fun runtimeStateKeysAreIgnoredAndNeverWritten() {
        val config = fullConfig()
        val encoded = ConfigSlotCodec.encodeConfig(config)
        val decoded = ConfigSlotCodec.decodeConfig(
            encoded + "baseline=deadbeef\nfileList=a.splg\nreplayPosition=42\ncapturePath=/x/y\n",
        )
        assertEquals(config, decoded)
        for (forbidden in listOf("baseline", "fileList", "replayPosition", "capturePath")) {
            assertFalse(encoded.contains(forbidden))
        }
    }

    @Test
    fun removedWaterfallBackgroundKeyIsIgnoredAndNeverWritten() {
        val defaults = AnalysisConfig()
        // Legacy slots may still contain the removed waterfall background flag;
        // decoding must ignore it instead of failing or changing any live field.
        val decoded = ConfigSlotCodec.decodeConfig(
            "waterfallSubtractBackground=true\n" +
                "waterfallTimeSeconds=60\n" +
                "showWaterfallGuides=true\n",
        )
        assertEquals(
            defaults.copy(waterfallTimeSeconds = 60, showWaterfallGuides = true),
            decoded,
        )
        assertEquals(defaults, ConfigSlotCodec.decodeConfig("waterfallSubtractBackground=true\n"))
        val encoded = ConfigSlotCodec.encodeConfig(fullConfig())
        assertFalse(encoded.contains("waterfallSubtractBackground"))
        // A library slot written before the removal still decodes cleanly.
        val library = ConfigSlotCodec.decodeLibrary(
            "format=spectralog-config-slots\nversion=1\n" +
                "slot=${b64("s1")}|${b64("Legacy")}|" +
                "${b64("waterfallSubtractBackground=true\nwaterfallTimeSeconds=60\n")}\n",
        )
        assertEquals(1, library.slots.size)
        assertEquals(60, library.slots[0].config.waterfallTimeSeconds)
        assertEquals(AnalysisConfig(waterfallTimeSeconds = 60), library.slots[0].config)
    }

    @Test
    fun libraryRoundTripPreservesOrderActiveAndCalibration() {
        val first = ConfigSlot("id-1", "Studio — A", fullConfig())
        val second = ConfigSlot(
            "id-2",
            "Field B",
            AnalysisConfig(micCorrectionEnabled = true, micCorrectionCsv = validCsv, micCorrectionName = "Curve"),
        )
        val library = ConfigSlotLibrary(listOf(first, second), activeSlotId = "id-2")
        val encoded = ConfigSlotCodec.encodeLibrary(library)
        assertTrue(encoded.startsWith("format=spectralog-config-slots\nversion=1\n"))
        assertEquals(library, ConfigSlotCodec.decodeLibrary(encoded))
    }

    @Test
    fun libraryDecodeSkipsMalformedLinesAndKeepsFirstDuplicate() {
        val library = ConfigSlotLibrary(listOf(ConfigSlot("a", "Alpha", AnalysisConfig())), activeSlotId = "a")
        val encoded = ConfigSlotCodec.encodeLibrary(library)
        val corrupted = encoded +
            "garbage line\n" +
            "slot=broken\n" +
            "slot=${b64("a")}|${b64("Duplicate")}|${b64("sampleRate=8000\n")}\n"
        val decoded = ConfigSlotCodec.decodeLibrary(corrupted)
        assertEquals(1, decoded.slots.size)
        assertEquals("a", decoded.slots[0].id)
        assertEquals("Alpha", decoded.slots[0].name)
        assertEquals("a", decoded.activeSlotId)
    }

    @Test
    fun libraryDecodeRequiresFormatLineAndClearsDanglingActive() {
        assertEquals(
            ConfigSlotLibrary(),
            ConfigSlotCodec.decodeLibrary("version=1\nactive=${b64("x")}\nslot=y"),
        )
        val library = ConfigSlotLibrary(listOf(ConfigSlot("a", "Alpha", AnalysisConfig())), activeSlotId = "ghost")
        val decoded = ConfigSlotCodec.decodeLibrary(ConfigSlotCodec.encodeLibrary(library))
        assertEquals(1, decoded.slots.size)
        assertNull(decoded.activeSlotId)
        assertNull(decoded.activeSlot)
    }

    @Test
    fun emptyStorageDecodesToEmptyLibrary() {
        assertEquals(ConfigSlotLibrary(), ConfigSlotCodec.decodeLibrary(null))
        assertEquals(ConfigSlotLibrary(), ConfigSlotCodec.decodeLibrary("   "))
        assertEquals(ConfigSlotLibrary(), ConfigSlotCodec.decodeLibrary("not a library"))
    }

    @Test
    fun savingNewSlotActivatesItAndStartsClean() {
        val config = fullConfig()
        val result = ConfigSlotLibrary().saveAsNew("  Studio  ", config, "s1")
        val success = result as SlotEditResult.Success
        assertEquals("Studio", success.slot.name)
        assertEquals(config, success.slot.config)
        assertEquals("s1", success.library.activeSlotId)
        assertFalse(success.library.isDirty(config))
        assertTrue(success.library.isDirty(config.copy(fftSize = 4096)))
        assertTrue(success.library.isDirty(config.copy(micCorrectionCsv = "100,0\n1000,1\n")))
        assertTrue(success.library.isDirty(config.copy(splOffsetDb = 100f)))
        assertFalse(ConfigSlotLibrary().isDirty(config))
    }

    @Test
    fun saveRejectsDuplicateNameIgnoringCaseAndWhitespace() {
        val first = ConfigSlotLibrary().saveAsNew("Studio", AnalysisConfig(), "a") as SlotEditResult.Success
        val duplicate = first.library.saveAsNew("  studio  ", AnalysisConfig(), "b")
        assertEquals(SlotEditResult.Failure(SlotError.DUPLICATE_NAME), duplicate)
        assertEquals(1, first.library.slots.size)
        assertEquals("a", first.library.activeSlotId)
    }

    @Test
    fun saveRejectsBlankTooLongNameAndDuplicateId() {
        val empty = ConfigSlotLibrary()
        assertEquals(SlotEditResult.Failure(SlotError.BLANK_NAME), empty.saveAsNew("   ", AnalysisConfig(), "a"))
        assertEquals(
            SlotEditResult.Failure(SlotError.NAME_TOO_LONG),
            empty.saveAsNew("x".repeat(ConfigSlotLibrary.MAX_NAME_LENGTH + 1), AnalysisConfig(), "a"),
        )
        assertTrue(
            empty.saveAsNew("x".repeat(ConfigSlotLibrary.MAX_NAME_LENGTH), AnalysisConfig(), "a")
                is SlotEditResult.Success,
        )
        val existing = ConfigSlotLibrary(listOf(ConfigSlot("a", "Alpha", AnalysisConfig())))
        assertEquals(
            SlotEditResult.Failure(SlotError.DUPLICATE_ID),
            existing.saveAsNew("Beta", AnalysisConfig(), "a"),
        )
    }

    @Test
    fun renameRejectsDuplicatesAndAllowsCaseChangeAndSelfRename() {
        val base = ConfigSlotLibrary(
            listOf(
                ConfigSlot("a", "Alpha", AnalysisConfig()),
                ConfigSlot("b", "Beta", AnalysisConfig()),
            ),
            activeSlotId = "a",
        )
        val same = base.rename("a", "  Alpha  ") as SlotEditResult.Success
        assertEquals("Alpha", same.slot.name)
        val caseOnly = base.rename("a", "ALPHA") as SlotEditResult.Success
        assertEquals("ALPHA", caseOnly.slot.name)
        assertEquals("a", caseOnly.library.activeSlotId)
        assertEquals(SlotEditResult.Failure(SlotError.DUPLICATE_NAME), base.rename("b", "alpha"))
        assertEquals(SlotEditResult.Failure(SlotError.NOT_FOUND), base.rename("missing", "Gamma"))
        assertEquals(SlotEditResult.Failure(SlotError.BLANK_NAME), base.rename("a", " "))
        assertEquals(
            SlotEditResult.Failure(SlotError.NAME_TOO_LONG),
            base.rename("a", "y".repeat(ConfigSlotLibrary.MAX_NAME_LENGTH + 1)),
        )
        assertEquals("Alpha", base.slot("a")!!.name)
    }

    @Test
    fun deleteActiveClearsActiveAndKeepsOtherSlots() {
        val base = ConfigSlotLibrary(
            listOf(
                ConfigSlot("a", "Alpha", AnalysisConfig()),
                ConfigSlot("b", "Beta", AnalysisConfig()),
            ),
            activeSlotId = "a",
        )
        val after = base.delete("a") as SlotEditResult.Success
        assertEquals(listOf("b"), after.library.slots.map { it.id })
        assertNull(after.library.activeSlotId)
        assertNull(after.library.activeSlot)
        assertEquals(2, base.slots.size)
    }

    @Test
    fun deleteNonActiveKeepsActiveAndNameIsReusable() {
        val base = ConfigSlotLibrary(
            listOf(
                ConfigSlot("a", "Alpha", AnalysisConfig()),
                ConfigSlot("b", "Beta", AnalysisConfig()),
            ),
            activeSlotId = "a",
        )
        val after = base.delete("b") as SlotEditResult.Success
        assertEquals("a", after.library.activeSlotId)
        assertEquals(listOf("a"), after.library.slots.map { it.id })
        assertEquals(SlotEditResult.Failure(SlotError.NOT_FOUND), base.delete("missing"))
        val reSaved = after.library.saveAsNew("Beta", AnalysisConfig(), "c") as SlotEditResult.Success
        assertNotNull(reSaved.library.slot("c"))
    }

    @Test
    fun applyMakesSlotActiveAndReturnsItsConfig() {
        val slotConfig = fullConfig()
        val saved = ConfigSlotLibrary().saveAsNew("Studio", slotConfig, "a") as SlotEditResult.Success
        val inactive = saved.library.copy(activeSlotId = null)
        val applied = inactive.apply("a") as SlotApplyResult.Applied
        assertEquals("a", applied.library.activeSlotId)
        assertEquals(slotConfig, applied.config)
        assertEquals("Studio", applied.slot.name)
        assertEquals(SlotApplyResult.Rejected(SlotError.NOT_FOUND), inactive.apply("missing"))
        assertNull(inactive.activeSlotId)
    }

    @Test
    fun validCalibrationSurvivesSaveEncodeDecodeAndApply() {
        val config = AnalysisConfig(
            micCorrectionEnabled = true,
            micCorrectionCsv = validCsv,
            micCorrectionName = "Studio mic",
        )
        val saved = ConfigSlotLibrary().saveAsNew("Calibrated", config, "c") as SlotEditResult.Success
        val decoded = ConfigSlotCodec.decodeLibrary(ConfigSlotCodec.encodeLibrary(saved.library))
        val listed = decoded.slot("c")!!
        assertEquals(validCsv, listed.config.micCorrectionCsv)
        assertEquals("Studio mic", listed.config.micCorrectionName)
        val applied = decoded.apply("c") as SlotApplyResult.Applied
        assertEquals(config, applied.config)
        assertEquals(
            MicCorrectionCurve.parseCsv(validCsv).sha256,
            MicCorrectionCurve.parseCsv(applied.config.micCorrectionCsv!!).sha256,
        )
    }

    @Test
    fun enabledInvalidCalibrationIsRejectedOnSaveAndApply() {
        val bad = AnalysisConfig(
            micCorrectionEnabled = true,
            micCorrectionCsv = "100,0\n1000,3\n100,1\n",
        )
        assertEquals(
            SlotEditResult.Failure(SlotError.INVALID_CALIBRATION),
            ConfigSlotLibrary().saveAsNew("Bad", bad, "b"),
        )
        val crafted = ConfigSlotLibrary(listOf(ConfigSlot("b", "Bad", bad)))
        assertEquals(
            SlotApplyResult.Rejected(SlotError.INVALID_CALIBRATION),
            crafted.apply("b"),
        )
        assertNull(crafted.activeSlotId)
        // An enabled flag with no curve text means "no correction" and is valid,
        // matching AppPrefs.micCorrectionCurve.
        val noCurve = AnalysisConfig(micCorrectionEnabled = true, micCorrectionCsv = null)
        assertTrue(ConfigSlotLibrary().saveAsNew("No curve", noCurve, "n") is SlotEditResult.Success)
    }

    @Test
    fun disabledInvalidCalibrationIsAllowed() {
        val disabled = AnalysisConfig(micCorrectionEnabled = false, micCorrectionCsv = "not a curve")
        val saved = ConfigSlotLibrary().saveAsNew("Disabled", disabled, "d") as SlotEditResult.Success
        val applied = saved.library.apply("d") as SlotApplyResult.Applied
        assertEquals("not a curve", applied.config.micCorrectionCsv)
        assertFalse(applied.config.micCorrectionEnabled)
    }

    @Test
    fun switchPolicyBlocksRecordingAndReplay() {
        assertEquals(
            SlotSwitchDecision.BLOCK_RECORDING,
            SlotSwitchPolicy.decide(SlotSession.RECORDING, requiresRestart = false),
        )
        assertEquals(
            SlotSwitchDecision.BLOCK_RECORDING,
            SlotSwitchPolicy.decide(SlotSession.RECORDING, requiresRestart = true),
        )
        assertEquals(
            SlotSwitchDecision.BLOCK_REPLAY,
            SlotSwitchPolicy.decide(SlotSession.REPLAYING, requiresRestart = false),
        )
        assertEquals(
            SlotSwitchDecision.BLOCK_REPLAY,
            SlotSwitchPolicy.decide(SlotSession.REPLAYING, requiresRestart = true),
        )
    }

    @Test
    fun switchPolicyMonitoringRestartsOnlyWhenRequired() {
        assertEquals(
            SlotSwitchDecision.APPLY_NOW,
            SlotSwitchPolicy.decide(SlotSession.MONITORING, requiresRestart = false),
        )
        assertEquals(
            SlotSwitchDecision.APPLY_AND_RESTART_MONITORING,
            SlotSwitchPolicy.decide(SlotSession.MONITORING, requiresRestart = true),
        )
        assertEquals(
            SlotSwitchDecision.APPLY_NOW,
            SlotSwitchPolicy.decide(SlotSession.IDLE, requiresRestart = false),
        )
        assertEquals(
            SlotSwitchDecision.APPLY_NOW,
            SlotSwitchPolicy.decide(SlotSession.IDLE, requiresRestart = true),
        )
    }

    @Test
    fun sessionClassification() {
        assertEquals(SlotSession.IDLE, SlotSwitchPolicy.session(capturing = false, recording = false, replaying = false))
        assertEquals(SlotSession.MONITORING, SlotSwitchPolicy.session(capturing = true, recording = false, replaying = false))
        assertEquals(SlotSession.RECORDING, SlotSwitchPolicy.session(capturing = true, recording = true, replaying = false))
        assertEquals(SlotSession.REPLAYING, SlotSwitchPolicy.session(capturing = false, recording = false, replaying = true))
        // Replay wins even if a capture worker is still winding down.
        assertEquals(SlotSession.REPLAYING, SlotSwitchPolicy.session(capturing = true, recording = true, replaying = true))
        assertEquals(SlotSession.IDLE, SlotSwitchPolicy.session(capturing = false, recording = true, replaying = false))
    }

    @Test
    fun loudnessDefaultsOffAndSaveStatsStaysOnWithExplicitOverrides() {
        assertFalse(AnalysisConfig().showLoudness)
        assertTrue(AnalysisConfig().saveStats)
        for (decoded in listOf(
            ConfigSlotCodec.decodeConfig(null),
            ConfigSlotCodec.decodeConfig(""),
            ConfigSlotCodec.decodeConfig("fftSize=2048\n"),
        )) {
            assertFalse(decoded.showLoudness)
            assertTrue(decoded.saveStats)
        }
        assertFalse(ConfigSlotCodec.decodeConfig("saveStats=false\n").saveStats)
        assertTrue(ConfigSlotCodec.decodeConfig("saveStats=true\n").saveStats)
        assertTrue(ConfigSlotCodec.decodeConfig("showLoudness=true\n").showLoudness)
        assertFalse(ConfigSlotCodec.decodeConfig("showLoudness=false\n").showLoudness)
    }

    @Test
    fun tunerReadoutConfidenceDefaultsOffAndRoundTrips() {
        assertFalse(AnalysisConfig().tunerReadoutConfidence)
        assertFalse(ConfigSlotCodec.decodeConfig(null).tunerReadoutConfidence)
        assertFalse(ConfigSlotCodec.decodeConfig("showTuner=true\ntunerMode=true\n").tunerReadoutConfidence)
        assertFalse(ConfigSlotCodec.decodeConfig("tunerReadoutConfidence=false\n").tunerReadoutConfidence)
        assertTrue(ConfigSlotCodec.decodeConfig("tunerReadoutConfidence=true\n").tunerReadoutConfidence)
        // The setting is independent of tuner mode and readout visibility.
        val enabled = AnalysisConfig(showTuner = true, tunerReadoutConfidence = true)
        assertEquals(enabled, ConfigSlotCodec.decodeConfig(ConfigSlotCodec.encodeConfig(enabled)))
        assertFalse(ConfigSlotCodec.decodeConfig("tunerReadoutConfidence=notabool\n").tunerReadoutConfidence)
    }

    @Test
    fun clearActiveKeepsSavedSlotsAndTheirConfigs() {
        val first = fullConfig()
        val saved = ConfigSlotLibrary()
            .saveAsNew("Studio", first, "s1") as SlotEditResult.Success
        val cleared = saved.library.clearActive()
        assertNull(cleared.activeSlotId)
        assertNull(cleared.activeSlot)
        assertEquals(1, cleared.slots.size)
        assertEquals("s1", cleared.slots[0].id)
        assertEquals("Studio", cleared.slots[0].name)
        assertEquals(first, cleared.slots[0].config)
        assertFalse(cleared.isDirty(first.copy(fftSize = 1024)))
        // A library without an active slot is returned unchanged.
        assertEquals(cleared, cleared.clearActive())
    }

    @Test
    fun clearActivePreservesWorkingConfigSemanticsOfApply() {
        val saved = ConfigSlotLibrary()
            .saveAsNew("Studio", AnalysisConfig(fftSize = 2048), "s1") as SlotEditResult.Success
        val cleared = saved.library.clearActive()
        val applied = cleared.apply("s1") as SlotApplyResult.Applied
        assertEquals(2048, applied.config.fftSize)
        assertEquals("s1", applied.library.activeSlotId)
    }

    @Test
    fun restoreDefaultsUsesAnalysisDefaultsWithRequestedColormap() {
        val restored = ConfigDefaults.restore(Colormap.PLASMA)
        assertEquals(AnalysisConfig().copy(colormap = Colormap.PLASMA), restored)
        assertEquals(Colormap.PLASMA, restored.colormap)
        assertTrue(restored.saveStats)
        assertFalse(restored.showLoudness)
        assertTrue(restored.saveCapture)
        assertTrue(restored.maxHold)
        assertFalse(restored.maxHoldDecay)
        assertEquals(SpectrumAveraging.NONE, restored.spectrumAveraging)
        // Tuner mode state stays in the persisted config model.
        assertFalse(restored.tunerMode)
    }

    @Test
    fun legacySlotsDefaultToMonoAndSystemDefaultInput() {
        val decoded = ConfigSlotCodec.decodeConfig("source=5\nfftSize=4096\n")
        assertEquals(InputChannel.MONO, decoded.inputChannel)
        assertEquals(InputSelection.SYSTEM_DEFAULT_ID, decoded.inputDeviceId)
        assertEquals("", decoded.inputDeviceName)
        // Explicit mono/system default round-trips and is never inferred as stereo.
        val mono = AnalysisConfig()
        assertEquals(mono, ConfigSlotCodec.decodeConfig(ConfigSlotCodec.encodeConfig(mono)))
    }

    @Test
    fun slotInputSelectionNormalizesInvalidValues() {
        val unknownChannel = ConfigSlotCodec.decodeConfig(
            "inputChannel=SURROUND\ninputDeviceId=12\ninputDeviceName=" + b64("USB mic"),
        )
        assertEquals(InputChannel.MONO, unknownChannel.inputChannel)
        assertEquals(12, unknownChannel.inputDeviceId)
        assertEquals("USB mic", unknownChannel.inputDeviceName)

        val negativeId = ConfigSlotCodec.decodeConfig(
            "inputChannel=LEFT\ninputDeviceId=-9\ninputDeviceName=" + b64("Stale"),
        )
        assertEquals(InputSelection.SYSTEM_DEFAULT_ID, negativeId.inputDeviceId)
        assertEquals("", negativeId.inputDeviceName)
        assertEquals(InputChannel.LEFT, negativeId.inputChannel)

        val defaultIdKeepsNoName = ConfigSlotCodec.decodeConfig(
            "inputChannel=RIGHT\ninputDeviceId=0\ninputDeviceName=" + b64("Stale"),
        )
        assertEquals("", defaultIdKeepsNoName.inputDeviceName)
        assertEquals(InputChannel.RIGHT, defaultIdKeepsNoName.inputChannel)

        val blankName = ConfigSlotCodec.decodeConfig("inputDeviceId=77\ninputDeviceName=\n")
        assertEquals(77, blankName.inputDeviceId)
        assertEquals("", blankName.inputDeviceName)
    }
}
