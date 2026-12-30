package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the max-hold retention rules and the recreation handoff. */
class SpectrumHoldPolicyTest {
    private val map = DisplayMap(logScale = true, minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -120f)

    @Test
    fun columnsFollowThePixelStepAndNeverGoNegative() {
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(0))
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(-10))
        assertEquals(1, SpectrumHoldPolicy.columnsForWidth(1))
        assertEquals(1, SpectrumHoldPolicy.columnsForWidth(2))
        assertEquals(2, SpectrumHoldPolicy.columnsForWidth(3))
        assertEquals(540, SpectrumHoldPolicy.columnsForWidth(1080))
        assertEquals(1201, SpectrumHoldPolicy.columnsForWidth(2401))
        assertEquals(3, SpectrumHoldPolicy.columnsForWidth(3, pixelStep = 1))
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(1080, pixelStep = 0))
    }

    @Test
    fun sameMappingAndWidthKeepTheHistory() {
        assertFalse(SpectrumHoldPolicy.resetsHold(map, map.copy(), holdColumns = 540, viewColumns = 540))
        // Auto range tracking only rewrites the dB axis.
        assertFalse(
            SpectrumHoldPolicy.resetsHold(
                map,
                map.copy(topDb = -10f, bottomDb = -90f),
                holdColumns = 540,
                viewColumns = 540,
            ),
        )
    }

    @Test
    fun frequencyMapOrWidthChangesRestartTheHistory() {
        assertTrue(SpectrumHoldPolicy.resetsHold(null, map, holdColumns = 540, viewColumns = 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(minHz = 100f), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(maxHz = 8000f), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(logScale = false), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, holdColumns = 540, viewColumns = 600))
    }

    @Test
    fun analysisModeChangeRestartsTheHistory() {
        // 1/3-octave bands, CQT and FFT share the same display axis but not
        // the frequency grid or bandwidth their envelopes describe.
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, thirdOctaveKey(), fftKey()))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, fftKey(), cqtKey()))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(), thirdOctaveKey()))
        // A hold whose owner was never recorded cannot be continued either.
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, null, fftKey()))
    }

    @Test
    fun sameModeKeepsTheHistoryIncludingCqtReferenceChanges() {
        for (mode in AnalysisMode.values()) {
            val key = when (mode) {
                AnalysisMode.FFT -> fftKey()
                AnalysisMode.THIRD_OCTAVE -> thirdOctaveKey()
                AnalysisMode.CQT -> cqtKey()
            }
            assertFalse(SpectrumHoldPolicy.resetsHold(map, map.copy(), 540, 540, key, key))
        }
        // The CQT A4 reference only relabels the note-name axis; it does not
        // change the frequency grid, so the hold is kept.
        assertFalse(
            SpectrumHoldPolicy.resetsHold(
                map,
                map.copy(topDb = -12f),
                540,
                540,
                cqtKey(binsPerOctave = 24),
                cqtKey(binsPerOctave = 24),
            ),
        )
    }

    @Test
    fun binsPerOctaveSameKeepsTheHistory() {
        // Two CQT analyses configured identically produce equal band grids
        // (fresh centre arrays holding identical values).
        assertFalse(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(24), cqtKey(24)))
        assertFalse(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(12), cqtKey(12)))
    }

    @Test
    fun binsPerOctaveChangeRestartsTheHistory() {
        // 24 -> 12 bins per octave fills the same axis with different band
        // centres and widths: the old envelope must not be mixed into it.
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(24), cqtKey(12)))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(12), cqtKey(24)))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(24), cqtKey(48)))
    }

    @Test
    fun gridChangesFromSampleRateOrFftSizeRestartTheHistory() {
        // Band analyses derive their centres from the actual sample rate, so a
        // new rate can even change the band count; FFT bins scale with rate and
        // size. Every such change starts a new grid.
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, cqtKey(24, 48000), cqtKey(24, 44100)))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, thirdOctaveKey(48000), thirdOctaveKey(44100)))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, fftKey(48000), fftKey(44100)))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, fftKey(48000, 4096), fftKey(48000, 2048)))
    }

    @Test
    fun a4ReferenceChangeKeepsTheHistory() {
        // The A4 reference only changes the note-name labels: the frame's
        // provenance grid is identical at 440 Hz and 400 Hz, so the hold
        // continues.
        val a440 = AnalysisConfig().copy(
            analysisMode = AnalysisMode.CQT,
            sampleRate = 48000,
            cqtBinsPerOctave = 24,
            cqtA4ReferenceHz = 440,
        )
        val a400 = a440.copy(cqtA4ReferenceHz = 400)
        val key440 = SpectrumHoldKey.of(
            frame(provenance = AnalysisContext.provenance(a440, 48000, sessionToken = 1L, micCorrectionSha256 = null)),
        )
        val key400 = SpectrumHoldKey.of(
            frame(provenance = AnalysisContext.provenance(a400, 48000, sessionToken = 1L, micCorrectionSha256 = null)),
        )
        assertEquals(SpectrumHoldKey(AnalysisMode.CQT, cqtKey(24).grid), key440)
        assertEquals(key440, key400)
        assertFalse(SpectrumHoldPolicy.resetsHold(map, map, 540, 540, key440, key400))
    }

    @Test
    fun holdKeyComesFromFrameProvenanceWhenPresent() {
        // A band frame without provenance derives its grid from its own centres.
        val bare = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -50f, -40f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 125f, 160f),
            analysisMode = AnalysisMode.CQT,
        )
        assertEquals(
            SpectrumHoldKey(AnalysisMode.CQT, FrequencyGrid.BandCentres(floatArrayOf(100f, 125f, 160f))),
            SpectrumHoldKey.of(bare),
        )

        // Session frames carry the configured full grid in their provenance,
        // independent of the partial computed range.
        val cfg24 = AnalysisConfig().copy(
            analysisMode = AnalysisMode.CQT,
            sampleRate = 48000,
            cqtBinsPerOctave = 24,
        )
        val provenance24 = AnalysisContext.provenance(cfg24, 48000, sessionToken = 2L, micCorrectionSha256 = null)
        val stamped = bare.copy(
            provenance = provenance24,
            computedRange = 0..1,
        )
        assertEquals(SpectrumHoldKey(AnalysisMode.CQT, provenance24.grid), SpectrumHoldKey.of(stamped))

        // The frame's own 3 centres must not override the provenance grid: a
        // 12-bin-per-octave frame is a different owner even if its visible
        // bins were sliced.
        assertTrue(
            SpectrumHoldPolicy.resetsHold(
                map,
                map,
                540,
                540,
                SpectrumHoldKey.of(stamped),
                cqtKey(12),
            ),
        )
    }

    @Test
    fun snapshotRestoresOnlyAgainstTheSameGeometry() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 540)
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map.copy(topDb = -5f), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1000))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map.copy(maxHz = 8000f), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map.copy(logScale = false), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 0))
    }

    @Test
    fun snapshotRestoresOnlyForTheSameAnalysisMode() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 540, owner = thirdOctaveKey())
        // Default assumes the snapshot's own analyzer.
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
        assertTrue(
            SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080, frameKey = thirdOctaveKey()),
        )
        assertFalse(
            SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080, frameKey = fftKey()),
        )
    }

    @Test
    fun gridSignatureMismatchRejectsSnapshot() {
        val cqt24 = snapshot(widthPx = 1080, map = map, columns = 540, owner = cqtKey(24))
        assertTrue(SpectrumHoldPolicy.canRestore(cqt24, map, widthPx = 1080, frameKey = cqtKey(24)))
        assertFalse(SpectrumHoldPolicy.canRestore(cqt24, map, widthPx = 1080, frameKey = cqtKey(12)))
        assertFalse(SpectrumHoldPolicy.canRestore(cqt24, map, widthPx = 1080, frameKey = cqtKey(24, 44100)))
        // Only the dB axis changed: the grid signature still matches.
        assertTrue(SpectrumHoldPolicy.canRestore(cqt24, map.copy(bottomDb = -100f), widthPx = 1080))
    }

    @Test
    fun snapshotWithWrongColumnCountIsNotRestored() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 500)
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
    }

    @Test
    fun returningToTheForegroundKeepsTheDisplayRange() {
        // Exporting a CSV opens the system picker, which backgrounds the
        // activity; the restart on return must not reset the range or the hold.
        assertTrue(SpectrumHoldPolicy.keepsDisplayRangeOnResume(settingsChanged = false))
        assertFalse(SpectrumHoldPolicy.keepsDisplayRangeOnResume(settingsChanged = true))
    }

    @Test
    fun handoffIsConsumedAtMostOnce() {
        DisplayStateHandoffStore.clear()
        assertNull(DisplayStateHandoffStore.take())
        val hold = snapshot(widthPx = 1080, map = map, columns = 540)
        val state = DisplayStateHandoff(
            viewMap = map,
            hold = hold,
            waterfall = "rows",
            captureHistoryKey = null,
        )
        DisplayStateHandoffStore.store(state)
        val first = DisplayStateHandoffStore.take()
        assertSame(state, first)
        assertSame(hold, first?.hold)
        assertNull(DisplayStateHandoffStore.take())
        DisplayStateHandoffStore.store(state)
        DisplayStateHandoffStore.clear()
        assertNull(DisplayStateHandoffStore.take())
    }

    private fun frame(provenance: dev.spectralog.core.dsp.FrameProvenance): SpectrumFrame =
        SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -50f, -40f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 125f, 160f),
            analysisMode = provenance.identity.analysisMode,
            provenance = provenance,
        )

    private fun fftKey(sampleRate: Int = 48000, fftSize: Int = 4096): SpectrumHoldKey =
        SpectrumHoldKey(
            AnalysisMode.FFT,
            FrequencyGrid.UniformFft(sampleRate, fftSize, fftSize / 2 + 1),
        )

    private fun thirdOctaveKey(sampleRate: Int = 48000): SpectrumHoldKey =
        SpectrumHoldKey(
            AnalysisMode.THIRD_OCTAVE,
            FrequencyGrid.BandCentres(ThirdOctave.centerFrequencies(sampleRate)),
        )

    private fun cqtKey(binsPerOctave: Int = 24, sampleRate: Int = 48000): SpectrumHoldKey =
        SpectrumHoldKey(
            AnalysisMode.CQT,
            FrequencyGrid.BandCentres(
                ConstantQ.centerFrequencies(sampleRate, binsPerOctave = binsPerOctave),
            ),
        )

    private fun snapshot(
        widthPx: Int,
        map: DisplayMap,
        columns: Int,
        owner: SpectrumHoldKey = fftKey(),
    ): SpectrumHoldSnapshot =
        SpectrumHoldSnapshot(
            widthPx = widthPx,
            map = map,
            owner = owner,
            maxHold = FloatArray(columns) { -60f },
            lastHoldFrameMs = 1234L,
        )
}
