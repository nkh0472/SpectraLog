package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsModeTest {
    private val displayIds = listOf(
        SettingsTierMap.LOG_SCALE,
        SettingsTierMap.AUTO_RANGE,
        SettingsTierMap.MAX_HOLD,
        SettingsTierMap.MAX_HOLD_DECAY,
        SettingsTierMap.MAX_HOLD_DECAY_RATE,
        SettingsTierMap.SMOOTH_CURVE,
        SettingsTierMap.SHOW_PEAKS,
        SettingsTierMap.SHOW_HARMONICS,
        SettingsTierMap.PEAK_COUNT,
        SettingsTierMap.SNAP_TO_PEAK,
        SettingsTierMap.SHOW_LOUDNESS,
        SettingsTierMap.LOUDNESS_METHOD,
        SettingsTierMap.SHOW_WEIGHTING,
        SettingsTierMap.WEIGHTING,
        SettingsTierMap.SHOW_SPL_OFFSET,
        SettingsTierMap.SPL_OFFSET_DB,
        SettingsTierMap.MIC_CORRECTION,
        SettingsTierMap.SHOW_SCOPE,
        SettingsTierMap.SHOW_TUNER,
        SettingsTierMap.TUNER_READOUT_CONFIDENCE,
        SettingsTierMap.WATERFALL_TIME,
        SettingsTierMap.WATERFALL_GUIDES,
        SettingsTierMap.COLORMAP,
        SettingsTierMap.KEEP_SCREEN_ON,
    )

    private val advancedIds = listOf(
        SettingsTierMap.SOURCE,
        SettingsTierMap.INPUT_DEVICE,
        SettingsTierMap.INPUT_CHANNEL,
        SettingsTierMap.SAMPLE_RATE,
        SettingsTierMap.TEST_SIGNAL,
        SettingsTierMap.CQT_BINS_PER_OCTAVE,
        SettingsTierMap.CQT_A4_REFERENCE,
        SettingsTierMap.SUBTRACT_DC,
        SettingsTierMap.FILTER,
        SettingsTierMap.SPECTRUM_AVERAGING,
        SettingsTierMap.AVERAGE_FRAMES,
        SettingsTierMap.AVERAGE_TAU,
        SettingsTierMap.BASELINE,
        SettingsTierMap.TRIGGERED_RECORDING,
        SettingsTierMap.TRIGGER_THRESHOLD,
        SettingsTierMap.TRIGGER_PRE_ROLL,
        SettingsTierMap.TRIGGER_POST_ROLL,
        SettingsTierMap.SEGMENT_DURATION,
        SettingsTierMap.SEGMENT_SIZE,
        SettingsTierMap.SEGMENT_RETENTION,
        SettingsTierMap.RECORD_ONLY,
        SettingsTierMap.CODEC,
        SettingsTierMap.CACHE_FILES,
        SettingsTierMap.BENCHMARK,
        SettingsTierMap.CAPABILITY_CHECK,
        SettingsTierMap.LIVE_CHECK,
    )

    private val basicOnlyIds = listOf(
        SettingsTierMap.LANGUAGE,
        SettingsTierMap.THEME,
        SettingsTierMap.SLOTS,
        SettingsTierMap.ANALYSIS_MODE,
        SettingsTierMap.FFT_SIZE,
        SettingsTierMap.WINDOW,
        SettingsTierMap.INTERVAL,
        SettingsTierMap.SAVE_CAPTURE,
        SettingsTierMap.SAVE_STATS,
        SettingsTierMap.EXTENDED_STATS,
    )

    @Test
    fun everyIdHasATierAndListsAreDisjoint() {
        val ids = SettingsTierMap.ids
        assertEquals(60, ids.size)
        assertEquals(
            ids,
            (displayIds + advancedIds + basicOnlyIds).toSet(),
        )
        assertTrue(displayIds.intersect(advancedIds.toSet()).isEmpty())
        assertTrue(displayIds.intersect(basicOnlyIds.toSet()).isEmpty())
        assertTrue(advancedIds.intersect(basicOnlyIds.toSet()).isEmpty())
        for (id in ids) {
            assertTrue(SettingsTierMap.tierOf(id) == SettingsTier.BASIC || SettingsTierMap.tierOf(id) == SettingsTier.ADVANCED)
        }
    }

    @Test
    fun customFilterEditRequiresCustomPresetAndProfessionalMode() {
        assertTrue(
            SettingsTierMap.canEditCustomFilter(
                FilterPreset.CUSTOM,
                SettingsMode.PROFESSIONAL,
            ),
        )
        assertFalse(
            SettingsTierMap.canEditCustomFilter(
                FilterPreset.NONE,
                SettingsMode.PROFESSIONAL,
            ),
        )
        assertFalse(
            SettingsTierMap.canEditCustomFilter(
                FilterPreset.NOTCH_50,
                SettingsMode.PROFESSIONAL,
            ),
        )
        assertFalse(
            SettingsTierMap.canEditCustomFilter(
                FilterPreset.CUSTOM,
                SettingsMode.SIMPLE,
            ),
        )
    }

    @Test
    fun displaySettingsAreVisibleInSimpleMode() {
        for (id in displayIds) {
            assertEquals(SettingsTier.BASIC, SettingsTierMap.tierOf(id))
            assertTrue("$id should be visible in simple mode", SettingsTierMap.isVisible(id, SettingsMode.SIMPLE))
        }
    }

    @Test
    fun simpleModeKeepsLanguageSlotsAndCommonAnalysisBasics() {
        val basics = listOf(
            SettingsTierMap.LANGUAGE,
            SettingsTierMap.SLOTS,
            SettingsTierMap.ANALYSIS_MODE,
            SettingsTierMap.FFT_SIZE,
            SettingsTierMap.WINDOW,
            SettingsTierMap.INTERVAL,
            SettingsTierMap.SAVE_CAPTURE,
            SettingsTierMap.SAVE_STATS,
            SettingsTierMap.EXTENDED_STATS,
        )
        for (id in basics) {
            assertTrue("$id should be visible in simple mode", SettingsTierMap.isVisible(id, SettingsMode.SIMPLE))
        }
    }

    @Test
    fun advancedSettingsAreHiddenInSimpleModeAndShownInProfessionalMode() {
        for (id in advancedIds) {
            assertFalse("$id should be hidden in simple mode", SettingsTierMap.isVisible(id, SettingsMode.SIMPLE))
            assertTrue("$id should be visible in professional mode", SettingsTierMap.isVisible(id, SettingsMode.PROFESSIONAL))
        }
    }

    @Test
    fun professionalModeShowsEverySetting() {
        assertEquals(SettingsTierMap.ids, SettingsTierMap.visibleIds(SettingsMode.PROFESSIONAL))
        val simple = SettingsTierMap.visibleIds(SettingsMode.SIMPLE)
        assertTrue(SettingsTierMap.ids.containsAll(simple))
        assertTrue(simple.containsAll(displayIds))
        assertTrue(simple.containsAll(basicOnlyIds))
        assertTrue(simple.none { it in advancedIds })
        assertEquals(
            SettingsTierMap.ids.count { SettingsTierMap.isVisible(it, SettingsMode.SIMPLE) },
            simple.size,
        )
    }

    @Test
    fun fftOnlySettingsAreHiddenOutsideFftMode() {
        val fftOnly = listOf(
            SettingsTierMap.FFT_SIZE,
            SettingsTierMap.WINDOW,
            SettingsTierMap.SUBTRACT_DC,
        )
        for (id in fftOnly) {
            assertTrue(SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, AnalysisMode.FFT))
            assertEquals(
                SettingsTierMap.isVisible(id, SettingsMode.SIMPLE),
                SettingsAvailability.isVisible(id, SettingsMode.SIMPLE, AnalysisMode.FFT),
            )
            for (mode in AnalysisMode.values().filter { it != AnalysisMode.FFT }) {
                assertFalse("$id should be hidden in $mode", SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, mode))
            }
        }
    }

    @Test
    fun binsPerOctaveIsExpertOnlyAndVisibleOnlyInConstantQMode() {
        val id = SettingsTierMap.CQT_BINS_PER_OCTAVE
        assertEquals(SettingsTier.ADVANCED, SettingsTierMap.tierOf(id))
        assertFalse(SettingsAvailability.isVisible(id, SettingsMode.SIMPLE, AnalysisMode.CQT))
        assertTrue(SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, AnalysisMode.CQT))
        for (mode in AnalysisMode.values().filter { it != AnalysisMode.CQT }) {
            assertFalse("$id should be hidden in $mode", SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, mode))
        }
    }

    @Test
    fun cqtA4ReferenceIsExpertOnlyAndVisibleOnlyInConstantQMode() {
        val id = SettingsTierMap.CQT_A4_REFERENCE
        assertEquals(SettingsTier.ADVANCED, SettingsTierMap.tierOf(id))
        assertFalse(SettingsAvailability.isVisible(id, SettingsMode.SIMPLE, AnalysisMode.CQT))
        assertTrue(SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, AnalysisMode.CQT))
        for (mode in AnalysisMode.values().filter { it != AnalysisMode.CQT }) {
            assertFalse("$id should be hidden in $mode", SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, mode))
        }
    }

    @Test
    fun modeAwareAvailabilityDoesNotGateModeIndependentSettings() {
        for (id in SettingsTierMap.ids) {
            val tierVisible = SettingsTierMap.isVisible(id, SettingsMode.PROFESSIONAL)
            for (mode in AnalysisMode.values()) {
                val available = SettingsAvailability.appliesToMode(id, mode)
                if (!available) {
                    assertFalse(SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, mode))
                } else {
                    assertEquals(tierVisible, SettingsAvailability.isVisible(id, SettingsMode.PROFESSIONAL, mode))
                }
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownSettingIdIsRejected() {
        SettingsTierMap.tierOf("no_such_setting")
    }

    @Test
    fun removedWaterfallBackgroundSettingIsGone() {
        assertFalse(SettingsTierMap.ids.contains("waterfall_subtract_background"))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            SettingsTierMap.tierOf("waterfall_subtract_background")
        }
    }

    @Test
    fun maxHoldOffDisablesDecayToggleAndRate() {
        val off = AnalysisConfig(maxHold = false, maxHoldDecay = true, maxHoldDecayDbPerSec = 12f)
        assertFalse(SettingsRules.maxHoldDecayEnabled(off))
        assertFalse(SettingsRules.maxHoldDecayRateEnabled(off))

        val offNoDecay = AnalysisConfig(maxHold = false, maxHoldDecay = false)
        assertFalse(SettingsRules.maxHoldDecayEnabled(offNoDecay))
        assertFalse(SettingsRules.maxHoldDecayRateEnabled(offNoDecay))
    }

    @Test
    fun maxHoldOnEnablesDecayToggleAndRateFollowsDecay() {
        val onDecayOff = AnalysisConfig(maxHold = true, maxHoldDecay = false)
        assertTrue(SettingsRules.maxHoldDecayEnabled(onDecayOff))
        assertFalse(SettingsRules.maxHoldDecayRateEnabled(onDecayOff))

        val onDecayOn = AnalysisConfig(maxHold = true, maxHoldDecay = true)
        assertTrue(SettingsRules.maxHoldDecayEnabled(onDecayOn))
        assertTrue(SettingsRules.maxHoldDecayRateEnabled(onDecayOn))
    }

    @Test
    fun averagingGatingIsUnchanged() {
        val none = AnalysisConfig(spectrumAveraging = SpectrumAveraging.NONE)
        assertFalse(SettingsRules.spectraAverageFramesEnabled(none))
        assertFalse(SettingsRules.spectraAverageTauEnabled(none))

        val power = AnalysisConfig(spectrumAveraging = SpectrumAveraging.POWER_AVERAGE)
        assertTrue(SettingsRules.spectraAverageFramesEnabled(power))
        assertFalse(SettingsRules.spectraAverageTauEnabled(power))

        val exponential = AnalysisConfig(spectrumAveraging = SpectrumAveraging.EXPONENTIAL)
        assertFalse(SettingsRules.spectraAverageFramesEnabled(exponential))
        assertTrue(SettingsRules.spectraAverageTauEnabled(exponential))
    }

    @Test
    fun pairedSwitchesStackOnlyWhenColumnsWouldBeTooNarrow() {
        // 411 dp phone at 100 %: two ~183 dp columns remain side by side.
        assertFalse(SettingsLayout.togglePairStacks(screenWidthPx = 1080, density = 2.625f, fontScale = 1f))
        // 320 dp phone at 100 %: each column would be ~138 dp, so stack.
        assertTrue(SettingsLayout.togglePairStacks(screenWidthPx = 1080, density = 3.375f, fontScale = 1f))
        // 320 dp at 200 %: definitely stacked.
        assertTrue(SettingsLayout.togglePairStacks(screenWidthPx = 1080, density = 3.375f, fontScale = 2f))
        // 411 dp at 130 %: ~183 dp column cannot fit 150 sp of label, so stack.
        assertTrue(SettingsLayout.togglePairStacks(screenWidthPx = 1080, density = 2.625f, fontScale = 1.3f))
        // 360 dp at 100 %: ~158 dp columns still fit side by side.
        assertFalse(SettingsLayout.togglePairStacks(screenWidthPx = 1080, density = 3f, fontScale = 1f))
        // Defensive fallback for unknown sizes.
        assertTrue(SettingsLayout.togglePairStacks(screenWidthPx = 0, density = 2f, fontScale = 1f))
    }
}
