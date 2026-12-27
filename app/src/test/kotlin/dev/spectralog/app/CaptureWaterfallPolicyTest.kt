package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureWaterfallPolicyTest {
    private val base = AnalysisConfig()
    private val baseKey = CaptureWaterfallPolicy.key(base)

    @Test
    fun firstCaptureClearsBecauseThereIsNoPreviousHistory() {
        assertTrue(CaptureWaterfallPolicy.shouldClear(null, baseKey))
    }

    @Test
    fun pauseResumeAndRecordingRestartKeepWaterfall() {
        // Pausing monitoring drops the session but keeps the waterfall rows;
        // resuming with the same config must not clear them.
        assertFalse(CaptureWaterfallPolicy.shouldClear(baseKey, CaptureWaterfallPolicy.key(base)))
        // Starting a recording while monitoring or restarting a recording
        // after stopping it uses the same analysis config/source.
        assertFalse(
            CaptureWaterfallPolicy.shouldClear(
                baseKey,
                CaptureWaterfallPolicy.key(base.copy(saveCapture = true, saveStats = true)),
            ),
        )
    }

    @Test
    fun displayOnlyChangesKeepWaterfall() {
        val variants = listOf(
            base.copy(autoRange = false),
            base.copy(waterfallTimeSeconds = 60),
            base.copy(maxHold = false),
            base.copy(showPeaks = false),
            base.copy(showHarmonics = true),
            base.copy(showLoudness = true),
            base.copy(showTuner = true),
            base.copy(colormap = 1),
            base.copy(showScope = true),
            base.copy(showWaterfallGuides = true),
            base.copy(keepScreenOn = false),
        )
        for (variant in variants) {
            assertFalse(
                "display-only change must keep history: $variant",
                CaptureWaterfallPolicy.shouldClear(baseKey, CaptureWaterfallPolicy.key(variant)),
            )
        }
    }

    @Test
    fun fftSizeWindowAndIntervalChangesKeepWaterfall() {
        val variants = listOf(
            base.copy(fftSize = 8192),
            base.copy(window = WindowFunction.HAMMING),
            base.copy(intervalMs = 50),
            base.copy(fftSize = 1024, window = WindowFunction.BLACKMAN_HARRIS, intervalMs = 10),
        )
        for (variant in variants) {
            assertFalse(
                "quick analysis change must keep history: $variant",
                CaptureWaterfallPolicy.shouldClear(baseKey, CaptureWaterfallPolicy.key(variant)),
            )
        }
    }

    @Test
    fun modeOrSampleRateChangeClearsWaterfall() {
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                baseKey,
                CaptureWaterfallPolicy.key(base.copy(analysisMode = AnalysisMode.THIRD_OCTAVE)),
            ),
        )
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                baseKey,
                CaptureWaterfallPolicy.key(base.copy(sampleRate = 44100)),
            ),
        )
    }

    @Test
    fun filterChangesClearWaterfall() {
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                baseKey,
                CaptureWaterfallPolicy.key(base.copy(filter = FilterPreset.SPEECH_BAND)),
            ),
        )
        val custom = base.copy(filter = FilterPreset.CUSTOM)
        val customKey = CaptureWaterfallPolicy.key(custom)
        assertTrue(CaptureWaterfallPolicy.shouldClear(baseKey, customKey))
        // The custom design itself is part of the history identity.
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                customKey,
                CaptureWaterfallPolicy.key(
                    custom.copy(customFilterFrequencyHz = 2000f),
                ),
            ),
        )
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                customKey,
                CaptureWaterfallPolicy.key(
                    custom.copy(customFilterType = BiquadFilter.Type.HIGH_PASS),
                ),
            ),
        )
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                customKey,
                CaptureWaterfallPolicy.key(custom.copy(customFilterQ = 5f)),
            ),
        )
        // Re-opening with the same custom design keeps the history.
        assertFalse(
            CaptureWaterfallPolicy.shouldClear(
                customKey,
                CaptureWaterfallPolicy.key(
                    custom.copy(customFilterType = custom.customFilterType),
                ),
            ),
        )
    }

    @Test
    fun historyInvalidatingAudioChangesClearWaterfall() {
        val variants = listOf(
            base.copy(source = 1),
            base.copy(inputChannel = InputChannel.LEFT),
            base.copy(inputDeviceId = 7),
            base.copy(subtractDc = false),
            base.copy(useTestSignal = true),
            base.copy(spectrumAveraging = SpectrumAveraging.POWER_AVERAGE),
            base.copy(spectrumAverageFrames = 4),
            base.copy(spectrumAverageTauMs = 250),
            base.copy(micCorrectionEnabled = true, micCorrectionCsv = "100,0"),
            base.copy(tunerMode = true),
        )
        for (variant in variants) {
            assertTrue(
                "history-invalidating change must clear: $variant",
                CaptureWaterfallPolicy.shouldClear(baseKey, CaptureWaterfallPolicy.key(variant)),
            )
        }
    }

    @Test
    fun recordingOnlyAndHiddenSettingsKeepWaterfall() {
        val variants = listOf(
            base.copy(recordOnly = true),
            base.copy(codec = SplgFormat.Codec.PCM16_RAW),
            base.copy(triggeredRecording = true),
            base.copy(triggerThresholdDbfs = -40f),
            base.copy(triggerPreRollSeconds = 2),
            base.copy(triggerPostRollSeconds = 2),
            base.copy(segmentDurationSeconds = 10),
            base.copy(segmentMaxMegabytes = 10),
            base.copy(segmentRetentionCount = 2),
            // A curve that is stored but not enabled cannot change the frames.
            base.copy(micCorrectionCsv = "100,0", micCorrectionName = "Stored"),
        )
        for (variant in variants) {
            assertFalse(
                "recording-only change must keep history: $variant",
                CaptureWaterfallPolicy.shouldClear(baseKey, CaptureWaterfallPolicy.key(variant)),
            )
        }
    }

    @Test
    fun editingTheActiveMicCorrectionCurveClearsWaterfall() {
        val enabled = base.copy(micCorrectionEnabled = true, micCorrectionCsv = "100,0")
        val key = CaptureWaterfallPolicy.key(enabled)
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                key,
                CaptureWaterfallPolicy.key(enabled.copy(micCorrectionCsv = "100,1")),
            ),
        )
        assertTrue(
            CaptureWaterfallPolicy.shouldClear(
                key,
                CaptureWaterfallPolicy.key(enabled.copy(micCorrectionEnabled = false)),
            ),
        )
    }

    @Test
    fun replayToLiveClearsWaterfall() {
        // Starting replay clears and forgets the live history key.
        val previous = null
        assertTrue(CaptureWaterfallPolicy.shouldClear(previous, baseKey))
    }
}
