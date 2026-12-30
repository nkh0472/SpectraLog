package dev.spectralog.app

import dev.spectralog.core.dsp.MicCorrectionCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * JVM tests for the guided frequency-response wizard model (TODO UX-10).
 *
 * The measurement is simulated with frames whose production timestamps follow
 * the same timeline as the stimulus; no Android audio APIs are involved.
 */
class FrequencyResponseWizardTest {
    private val rate = 48_000
    private val startMs = 1_000L

    // --- Helpers -------------------------------------------------------------

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun state(
        sampleRate: Int = rate,
        readings: FloatArray? = null,
        source: Int = 1,
    ): FrequencyResponseWizardState {
        val state = FrequencyResponseWizardState(sampleRate, source = source)
        assertTrue(state.confirmSetup(true, true))
        if (readings != null) {
            readings.forEachIndexed { index, value ->
                assertTrue(state.setReferenceReading(index, value))
            }
        }
        return state
    }

    /**
     * Feeds frames from elapsed 0 to [untilElapsedMs] (both inclusive) every
     * [stepMs], timestamped against [startMs]. During the leading silence the
     * frame reports [noiseDb]; inside a band's measure window [levelAt] gives
     * the band level; outside it the frame reports [noiseDb] again (ignored by
     * the model).
     */
    private fun feed(
        state: FrequencyResponseWizardState,
        noiseDb: Float = -90f,
        peakDb: Float = -8f,
        stepMs: Long = 25L,
        untilElapsedMs: Long = (state.timeline.totalSeconds * 1000f).roundToInt().toLong(),
        levelAt: (bandIndex: Int, intoSeconds: Float) -> Float,
    ) {
        val timeline = state.timeline
        val bandCount = state.bands.size
        var elapsed = 0L
        while (elapsed <= untilElapsedMs) {
            val seconds = elapsed / 1000f
            val levels = FloatArray(bandCount) { band ->
                if (seconds <= timeline.noiseWindowEndSeconds) {
                    noiseDb
                } else {
                    val into = seconds - timeline.measureStartSeconds(band)
                    if (into >= 0f && into <= timeline.measureSeconds) {
                        levelAt(band, into)
                    } else {
                        noiseDb
                    }
                }
            }
            state.addFrame(levels, peakDb, startMs + elapsed)
            elapsed += stepMs
        }
    }

    private fun feedFlat(
        state: FrequencyResponseWizardState,
        measuredDbfs: FloatArray,
        noiseDb: Float = -90f,
        peakDb: Float = -8f,
        stepMs: Long = 25L,
        untilElapsedMs: Long = (state.timeline.totalSeconds * 1000f).roundToInt().toLong(),
    ) = feed(state, noiseDb, peakDb, stepMs, untilElapsedMs) { band, _ -> measuredDbfs[band] }

    private fun flat(level: Float, count: Int = 6): FloatArray = FloatArray(count) { level }

    private fun finishValid(
        state: FrequencyResponseWizardState,
        measuredDbfs: FloatArray,
    ): FrMeasurementResult {
        assertTrue(state.startMeasurement(startMs))
        feedFlat(state, measuredDbfs)
        assertTrue(state.measurementComplete())
        val evaluation = state.finishMeasurement()
        assertTrue("expected a valid measurement, got $evaluation", evaluation is FrEvaluation.Valid)
        assertEquals(FrStep.RESULT, state.step)
        return (evaluation as FrEvaluation.Valid).result
    }

    private fun rejectedFailure(
        state: FrequencyResponseWizardState,
        block: () -> Unit,
    ): FrFailure {
        assertTrue(state.startMeasurement(startMs))
        block()
        val evaluation = state.finishMeasurement()
        assertTrue("expected an invalid measurement, got $evaluation", evaluation is FrEvaluation.Invalid)
        assertEquals(FrStep.INVALID, state.step)
        assertNull(state.result)
        return (evaluation as FrEvaluation.Invalid).failure
    }

    // --- Band plan and timeline ---------------------------------------------

    @Test
    fun planKeepsOnlyBandsWhoseUpperEdgeFitsNyquistFraction() {
        val full = FrequencyResponsePlan.bands(48_000)
        assertEquals(listOf(250f, 500f, 1000f, 2000f, 4000f, 8000f), full.map { it.centerHz })
        full.forEach { band ->
            assertEquals(band.centerHz / 1.122462048309373f, band.minHz, 0.0005f)
            assertEquals(band.centerHz * 1.122462048309373f, band.maxHz, 0.0005f)
            assertTrue(band.maxHz <= 0.45f * 48_000)
            assertTrue(band.minHz < band.centerHz && band.centerHz < band.maxHz)
        }
        // 44.1 kHz still keeps the 8 kHz band (upper edge about 8.98 kHz).
        assertEquals(6, FrequencyResponsePlan.bands(44_100).size)
        // 16 kHz keeps up to 4 kHz: 8 kHz edge 8.98 kHz > 7.2 kHz.
        assertEquals(listOf(250f, 500f, 1000f, 2000f, 4000f), FrequencyResponsePlan.bands(16_000).map { it.centerHz })
        assertEquals(4, FrequencyResponsePlan.bands(8_000).size)
        assertEquals(3, FrequencyResponsePlan.bands(4_000).size)
        assertTrue(FrequencyResponsePlan.bands(0).isEmpty())
        assertTrue(FrequencyResponsePlan.bands(4_000).all { it.maxHz <= 0.45f * 4_000 })
    }

    @Test
    fun timelineFitsInsideOneToneForUsableSampleRates() {
        val timeline = FrTimeline.forSampleRate(rate, 6)
        assertEquals(0.9f, timeline.noiseWindowEndSeconds, 0.0001f)
        assertEquals(1.0f, timeline.bandStartSeconds(0), 0.0001f)
        assertEquals(0.55f, timeline.settleSeconds, 0.0001f)
        assertEquals(1.55f, timeline.measureStartSeconds(0), 0.0001f)
        assertEquals(2.35f, timeline.measureEndSeconds(0), 0.0001f)
        assertEquals(10.9f, timeline.totalSeconds, 0.001f)
        assertTrue(timeline.fits())
        // Every band's measure window stays inside its own tone.
        for (index in 0 until 6) {
            assertTrue(timeline.measureStartSeconds(index) >= timeline.bandStartSeconds(index))
            assertTrue(
                timeline.measureEndSeconds(index) <=
                    timeline.bandStartSeconds(index) + timeline.toneSeconds - FrTimeline.MIN_TONE_MARGIN_SECONDS,
            )
        }
        // At 8 kHz the FFT window is longer, so the settle time grows but still fits.
        val low = FrTimeline.forSampleRate(8_000, 4)
        assertEquals(4096f / 8_000f + FrTimeline.SETTLE_MARGIN_SECONDS, low.settleSeconds, 0.0001f)
        assertTrue(low.fits())
        // At 4 kHz the settle time leaves no room for the measurement window.
        assertFalse(FrTimeline.forSampleRate(4_000, 3).fits())
        assertFalse(FrTimeline.forSampleRate(rate, 0).fits())
    }

    @Test
    fun planUsabilityMatchesSampleRate() {
        assertTrue(FrequencyResponsePlan.usable(48_000))
        assertTrue(FrequencyResponsePlan.usable(44_100))
        assertTrue(FrequencyResponsePlan.usable(16_000))
        assertTrue(FrequencyResponsePlan.usable(8_000))
        assertFalse(FrequencyResponsePlan.usable(4_000))
        assertFalse(FrequencyResponsePlan.usable(0))
    }

    // --- Setup ----------------------------------------------------------------

    @Test
    fun setupRequiresBothConfirmationsBeforeAdvancing() {
        val state = FrequencyResponseWizardState(rate)
        assertEquals(FrStep.SETUP, state.step)
        assertTrue(state.planUsable)

        assertFalse(state.confirmSetup(true, false))
        assertEquals(FrStep.SETUP, state.step)
        assertTrue(state.externalReferenceConfirmed)
        assertFalse(state.placementConfirmed)

        assertFalse(state.confirmSetup(false, true))
        assertEquals(FrStep.SETUP, state.step)
        assertFalse(state.externalReferenceConfirmed)
        assertTrue(state.placementConfirmed)

        assertFalse(state.confirmSetup(false, false))
        assertTrue(state.confirmSetup(true, true))
        assertEquals(FrStep.REFERENCE, state.step)
        // Once advanced, the setup step no longer changes the state.
        assertFalse(state.confirmSetup(false, false))
        state.setSetupConfirmations(false, false)
        assertTrue(state.externalReferenceConfirmed)
        assertTrue(state.placementConfirmed)
        assertEquals(FrStep.REFERENCE, state.step)
    }

    @Test
    fun setupCheckboxesCanBeEditedWithoutAdvancing() {
        val state = FrequencyResponseWizardState(rate)
        state.setSetupConfirmations(true, true)
        assertEquals(FrStep.SETUP, state.step)
        assertTrue(state.externalReferenceConfirmed)
        assertTrue(state.placementConfirmed)
        state.setSetupConfirmations(true, false)
        assertFalse(state.placementConfirmed)
        assertEquals(FrStep.SETUP, state.step)
    }

    @Test
    fun backToSetupKeepsEnteredReferenceValues() {
        val state = state(readings = flat(-30f))
        assertTrue(state.referenceReady())
        assertTrue(state.backToSetup())
        assertEquals(FrStep.SETUP, state.step)
        assertFalse(state.backToSetup())
        assertTrue(state.referenceReady())
        assertEquals(-30f, state.referenceReading(0)!!, 0f)
        // Reference edits are rejected outside the reference step.
        assertFalse(state.setReferenceReading(0, -20f))
        assertTrue(state.confirmSetup(true, true))
        assertEquals(FrStep.REFERENCE, state.step)
    }

    @Test
    fun unusableSampleRateCannotAdvanceEvenWithConfirmations() {
        val state = FrequencyResponseWizardState(4_000)
        assertEquals(3, state.bands.size)
        assertFalse(state.planUsable)
        assertFalse(state.confirmSetup(true, true))
        assertEquals(FrStep.SETUP, state.step)
        // The measurement can never start from setup.
        assertFalse(state.startMeasurement(startMs))
    }

    // --- Reference validation -------------------------------------------------

    @Test
    fun referenceReadingsValidateRangeAndFiniteness() {
        val state = state()
        assertFalse(state.referenceReady())
        assertFalse(state.setReferenceReading(-1, -30f))
        assertFalse(state.setReferenceReading(6, -30f))
        assertFalse(state.setReferenceReading(0, Float.NaN))
        assertFalse(state.setReferenceReading(0, Float.POSITIVE_INFINITY))
        assertFalse(state.setReferenceReading(0, 201f))
        assertFalse(state.setReferenceReading(0, -201f))
        assertNull(state.referenceReading(0))

        assertTrue(state.setReferenceReading(0, 200f))
        assertEquals(200f, state.referenceReading(0)!!, 0f)
        assertTrue(state.setReferenceReading(0, -200f))
        assertEquals(-200f, state.referenceReading(0)!!, 0f)
        // An invalid update clears a previously valid slot.
        assertTrue(state.setReferenceReading(0, -30f))
        assertFalse(state.setReferenceReading(0, null))
        assertNull(state.referenceReading(0))
        assertFalse(state.referenceReady())
    }

    @Test
    fun referenceReadingsRequireEveryBandAndBoundedSpread() {
        val state = state()
        state.setReferenceReading(0, -30f)
        state.setReferenceReading(1, -30f)
        state.setReferenceReading(2, -30f)
        assertFalse(state.referenceReady())
        for (index in 3 until state.bands.size) state.setReferenceReading(index, -30f)
        assertTrue(state.referenceReady())

        // Spread exactly at the limit is accepted, above it is rejected.
        state.setReferenceReading(0, 30f) // spread 60
        assertTrue(state.referenceReady())
        state.setReferenceReading(0, 30.5f) // spread 60.5
        assertFalse(state.referenceReady())
        assertFalse(state.startMeasurement(startMs))
        assertEquals(FrStep.REFERENCE, state.step)
    }

    @Test
    fun referenceCsvIsValidatedAndInterpolatedAtBandCentres() {
        val csv = "frequency_hz,level_db\n100,-40\n1000,-30\n20000,-20\n"
        val state = state()
        state.selectReferenceMode(FrReferenceMode.CSV_CURVE)
        assertFalse(state.referenceReady())
        assertTrue(state.useReferenceCsv(csv, "ref.csv"))
        assertNull(state.referenceCsvIssue)
        assertTrue(state.referenceCurve != null)
        assertEquals("ref.csv", state.referenceCurve!!.displayName)
        assertTrue(state.referenceCoverageMissingHz.isEmpty())
        assertTrue(state.referenceReady())

        val result = finishValid(state, flat(-30f))
        val curve = MicCorrectionCurve.parseCsv(csv)
        for (band in result.bands) {
            assertEquals(curve.gainDbAt(band.centerHz), band.referenceDb, 0.0001f)
        }
        assertEquals(FrReferenceMode.CSV_CURVE, result.referenceMode)
        // The second column is a reference level: lower reference at low frequency
        // makes the phone look stronger there, so its correction is negative.
        assertTrue(result.bands[0].correctionDb < 0f)
        assertTrue(result.bands.last().correctionDb > 0f)
        assertEquals(0f, result.bands.sumOf { it.correctionDb.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun referenceCsvMustCoverEveryBandWithoutExtrapolation() {
        val state = state()
        state.selectReferenceMode(FrReferenceMode.CSV_CURVE)
        // Covers 100..1000 Hz only; bands at 2000, 4000 and 8000 are outside.
        assertFalse(state.useReferenceCsv("frequency_hz,level_db\n100,-40\n1000,-30\n"))
        assertNotNull(state.referenceCurve)
        assertNull(state.referenceCsvIssue)
        assertEquals(listOf(2000f, 4000f, 8000f), state.referenceCoverageMissingHz)
        assertFalse(state.referenceReady())
        assertFalse(state.startMeasurement(startMs))

        // Switching back to readings ignores the CSV state.
        state.selectReferenceMode(FrReferenceMode.BAND_READINGS)
        assertFalse(state.referenceReady())
        flat(-30f).forEachIndexed { index, value -> state.setReferenceReading(index, value) }
        assertTrue(state.referenceReady())

        state.selectReferenceMode(FrReferenceMode.CSV_CURVE)
        assertFalse(state.referenceReady())
        assertTrue(state.useReferenceCsv("frequency_hz,level_db\n100,-40\n10000,-20\n"))
        assertTrue(state.referenceReady())
        state.clearReferenceCsv()
        assertNull(state.referenceCurve)
        assertFalse(state.referenceReady())
    }

    @Test
    fun referenceCsvRejectsInvalidInputLikeTheCorrectionImporter() {
        val state = state()
        state.selectReferenceMode(FrReferenceMode.CSV_CURVE)

        assertFalse(state.useReferenceCsv(""))
        assertEquals(MicCorrectionIssueKind.EMPTY_FILE, state.referenceCsvIssue!!.kind)
        assertFalse(state.referenceReady())

        assertFalse(state.useReferenceCsv(ByteArray(0)))
        assertEquals(MicCorrectionIssueKind.EMPTY_FILE, state.referenceCsvIssue!!.kind)

        assertFalse(state.useReferenceCsv(byteArrayOf(0xC3.toByte(), 0x28)))
        assertEquals(MicCorrectionIssueKind.INVALID_UTF8, state.referenceCsvIssue!!.kind)

        val tooLarge = "frequency_hz,level_db\n100,-30\n20000,-30\n" + "#" + "x".repeat(MicCorrectionCsvValidator.MAX_BYTES)
        assertFalse(state.useReferenceCsv(tooLarge.toByteArray()))
        assertEquals(MicCorrectionIssueKind.FILE_TOO_LARGE, state.referenceCsvIssue!!.kind)

        assertFalse(state.useReferenceCsv("frequency_hz,level_db\n100,not-a-number\n1000,-30\n"))
        assertEquals(MicCorrectionIssueKind.CSV_PARSE_ERROR, state.referenceCsvIssue!!.kind)

        // Fewer than two points is rejected by the shared parser.
        assertFalse(state.useReferenceCsv("frequency_hz,level_db\n100,-30\n"))
        assertEquals(MicCorrectionIssueKind.CSV_PARSE_ERROR, state.referenceCsvIssue!!.kind)

        // Frequencies must be strictly increasing and within the importer's span.
        assertFalse(state.useReferenceCsv("frequency_hz,level_db\n1000,-30\n100,-30\n"))
        assertEquals(MicCorrectionIssueKind.CSV_PARSE_ERROR, state.referenceCsvIssue!!.kind)
        assertFalse(state.useReferenceCsv("frequency_hz,level_db\n100,-30\n60000,-30\n"))
        assertEquals(MicCorrectionIssueKind.FREQUENCY_RANGE, state.referenceCsvIssue!!.kind)

        // A previously loaded curve is dropped when a later import is invalid.
        assertTrue(state.useReferenceCsv("frequency_hz,level_db\n100,-30\n10000,-30\n"))
        assertNotNull(state.referenceCurve)
        assertFalse(state.useReferenceCsv("junk"))
        assertNull(state.referenceCurve)
        assertEquals(MicCorrectionIssueKind.CSV_PARSE_ERROR, state.referenceCsvIssue!!.kind)
        assertFalse(state.referenceReady())
    }

    @Test
    fun referenceCallsAreIgnoredOutsideTheReferenceStep() {
        val notYet = FrequencyResponseWizardState(rate)
        assertFalse(notYet.useReferenceCsv("frequency_hz,level_db\n100,-30\n10000,-30\n"))
        assertFalse(notYet.setReferenceReading(0, -30f))
        notYet.selectReferenceMode(FrReferenceMode.CSV_CURVE)
        assertEquals(FrReferenceMode.BAND_READINGS, notYet.referenceMode)
        assertNull(notYet.referenceCurve)
        assertNull(notYet.referenceCsvIssue)
        assertFalse(notYet.startMeasurement(startMs))
        assertEquals(FrStep.SETUP, notYet.step)
    }

    // --- Measurement gating -----------------------------------------------------

    @Test
    fun measurementStartsOnlyFromReferenceWithCompleteReference() {
        val state = state()
        assertFalse(state.startMeasurement(startMs))
        assertEquals(FrStep.REFERENCE, state.step)
        state.setReferenceReading(0, -30f)
        assertFalse(state.startMeasurement(startMs))
        flat(-30f).forEachIndexed { index, value -> state.setReferenceReading(index, value) }
        assertTrue(state.startMeasurement(startMs))
        assertEquals(FrStep.MEASURING, state.step)
        // Starting again is rejected until the measurement is aborted or finished.
        assertFalse(state.startMeasurement(startMs))
        assertEquals(0f, state.elapsedSeconds(), 0f)
        assertFalse(state.measurementComplete())
        assertNull(state.confirmApply())
        assertEquals(FrStep.MEASURING, state.step)
    }

    @Test
    fun negativeAndWrongSizedFramesAreIgnored() {
        val state = state(readings = flat(-30f))
        assertTrue(state.startMeasurement(startMs))
        state.addFrame(flat(-30f), -8f, startMs - 100) // before the anchor
        state.addFrame(flat(-30f, 5), -8f, startMs + 1_000) // wrong band count
        state.addFrame(FloatArray(6) { Float.NaN }, -8f, startMs) // no usable band level yet
        assertFalse(state.measurementComplete())
        // A complete stream from here still produces a valid result; the ignored
        // frames above neither shifted the timeline nor polluted the averages.
        feedFlat(state, flat(-30f))
        assertTrue(state.measurementComplete())
        val evaluation = state.finishMeasurement()
        assertTrue(evaluation is FrEvaluation.Valid)
        val result = (evaluation as FrEvaluation.Valid).result
        assertEquals(0f, result.maxSpreadDb, 0.001f)
        assertEquals(60f, result.minSnrDb, 0.001f)
    }

    @Test
    fun measurementWithoutFramesOrBeforeTimelineEndIsTooShort() {
        val empty = state(readings = flat(-30f))
        assertTrue(empty.startMeasurement(startMs))
        val first = empty.finishMeasurement()
        assertTrue(first is FrEvaluation.Invalid)
        assertEquals(FrFailureKind.TOO_SHORT, (first as FrEvaluation.Invalid).failure.kind)
        assertEquals(0f, first.failure.valueDb, 0.001f)

        val partial = state(readings = flat(-30f))
        val failure = rejectedFailure(partial) {
            feedFlat(partial, flat(-30f), untilElapsedMs = 5_000)
        }
        assertEquals(FrFailureKind.TOO_SHORT, failure.kind)
        assertEquals(5.0f, failure.valueDb, 0.001f)
    }

    @Test
    fun backgroundNoiseMustBeMeasuredForEveryBand() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            // One frame per second: only one noise frame and no usable band halves.
            feedFlat(state, flat(-30f), stepMs = 1_000, untilElapsedMs = 11_000)
        }
        assertEquals(FrFailureKind.NOISE_UNMEASURED, failure.kind)
        assertEquals(0, failure.bandIndex)
    }

    @Test
    fun missingBandLevelIsReportedWithBandIndex() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            feed(state) { band, _ ->
                if (band == 1) Float.NaN else -30f
            }
        }
        assertEquals(FrFailureKind.MISSING_BAND, failure.kind)
        assertEquals(1, failure.bandIndex)
    }

    @Test
    fun clippedInputAndLowHeadroomAreRejected() {
        val clipped = state(readings = flat(-30f))
        val clipFailure = rejectedFailure(clipped) {
            feedFlat(clipped, flat(-30f), peakDb = -0.05f)
        }
        assertEquals(FrFailureKind.CLIPPED, clipFailure.kind)
        assertEquals(-0.05f, clipFailure.valueDb, 0.0001f)
        assertEquals(-1, clipFailure.bandIndex)

        // Peak at the clipping threshold is still a clip.
        val atThreshold = state(readings = flat(-30f))
        val thresholdFailure = rejectedFailure(atThreshold) {
            feedFlat(atThreshold, flat(-30f), peakDb = -0.1f)
        }
        assertEquals(FrFailureKind.CLIPPED, thresholdFailure.kind)

        // 3 dB of headroom fails the 6 dB requirement.
        val tight = state(readings = flat(-30f))
        val headroomFailure = rejectedFailure(tight) {
            feedFlat(tight, flat(-30f), peakDb = -3f)
        }
        assertEquals(FrFailureKind.LOW_HEADROOM, headroomFailure.kind)
        assertEquals(3f, headroomFailure.valueDb, 0.0001f)

        // Exactly 6 dB of headroom is accepted.
        val ok = state(readings = flat(-30f))
        assertTrue(ok.startMeasurement(startMs))
        feedFlat(ok, flat(-30f), peakDb = -6f)
        assertTrue(ok.finishMeasurement() is FrEvaluation.Valid)
    }

    @Test
    fun quietBandIsRejectedBelowTheLevelFloor() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            feedFlat(state, floatArrayOf(-30f, -30f, -55.5f, -30f, -30f, -30f))
        }
        assertEquals(FrFailureKind.QUIET_BAND, failure.kind)
        assertEquals(2, failure.bandIndex)
        assertEquals(-55.5f, failure.valueDb, 0.001f)
    }

    @Test
    fun noisyBandIsRejectedBelowMinimumSnr() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            feedFlat(state, flat(-30f), noiseDb = -40f)
        }
        assertEquals(FrFailureKind.NOISY_BAND, failure.kind)
        assertEquals(0, failure.bandIndex)
        assertEquals(10f, failure.valueDb, 0.001f)
    }

    @Test
    fun unstableBandIsRejectedWhenHalvesDiffer() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            feed(state) { band, into ->
                if (band == 0 && into >= state.timeline.measureSeconds / 2f) -34f else -30f
            }
        }
        assertEquals(FrFailureKind.UNSTABLE_BAND, failure.kind)
        assertEquals(0, failure.bandIndex)
        assertEquals(4f, failure.valueDb, 0.001f)
    }

    @Test
    fun tooFewFramesPerHalfIsRejected() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            // Three noise frames, one first-half frame and two second-half frames for band 0.
            val stamps = listOf(0L, 800L, 900L, 1_550L, 2_100L, 2_300L, 2_350L, 10_900L)
            for (elapsed in stamps) {
                state.addFrame(flat(-30f), -8f, startMs + elapsed)
            }
        }
        assertEquals(FrFailureKind.TOO_SHORT, failure.kind)
        assertEquals(0, failure.bandIndex)
    }

    @Test
    fun correctionBeyondTwelveDbIsRejected() {
        val state = state(readings = floatArrayOf(-30f, -20f, -10f, 0f, 10f, 20f))
        val failure = rejectedFailure(state) {
            feedFlat(state, flat(-20f))
        }
        assertEquals(FrFailureKind.CORRECTION_OUT_OF_RANGE, failure.kind)
        assertEquals(0, failure.bandIndex)
        assertEquals(-25f, failure.valueDb, 0.001f)
    }

    @Test
    fun progressTracksAudioTimelineAndCurrentBand() {
        val state = state(readings = flat(-30f))
        assertTrue(state.startMeasurement(startMs))
        assertEquals(0f, state.elapsedSeconds(), 0f)
        // Wall clock progress is for the UI only; audio timeline comes from frames.
        assertEquals(1.5f, state.wallElapsedSeconds(startMs + 1_500), 0.001f)
        assertEquals(0f, state.wallElapsedSeconds(startMs - 5_000), 0f)
        feedFlat(state, flat(-30f), untilElapsedMs = 0)
        assertEquals(0f, state.elapsedSeconds(), 0.001f)
        assertFalse(state.measurementComplete())

        val timeline = state.timeline
        assertEquals(-1, state.currentBandIndex(0f))
        assertEquals(-1, state.currentBandIndex(timeline.bandStartSeconds(0) - 0.01f))
        assertEquals(0, state.currentBandIndex(timeline.measureStartSeconds(0) - 0.01f))
        assertEquals(0, state.currentBandIndex(timeline.bandStartSeconds(0) + 0.3f))
        assertEquals(0, state.currentBandIndex(timeline.bandStartSeconds(0) + timeline.toneSeconds))
        assertEquals(-1, state.currentBandIndex(timeline.bandStartSeconds(0) + timeline.toneSeconds + 0.01f))
        assertEquals(2, state.currentBandIndex(timeline.bandStartSeconds(2) + 0.5f))
    }

    // --- Math, CSV output and preview -------------------------------------------

    @Test
    fun idealMeasurementComputesRelativeResponseAndCorrection() {
        val measured = floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f)
        val reference = flat(-30f)
        val state = state(readings = reference, source = 5)
        val result = finishValid(state, measured)

        val differences = FloatArray(6) { measured[it] - reference[it] }
        val meanDifference = differences.sum() / 6f
        assertEquals(6, result.bands.size)
        assertEquals(48_000, result.sampleRate)
        assertEquals(5, result.source)
        assertEquals(FrReferenceMode.BAND_READINGS, result.referenceMode)
        assertEquals(-8f, result.peakDbfs, 0.001f)
        assertEquals(8f, result.headroomDb, 0.001f)
        assertEquals(50f, result.minSnrDb, 0.001f)
        assertEquals(0f, result.maxSpreadDb, 0.001f)
        assertEquals(0f, result.maxSpreadDb, 0.001f)
        result.bands.forEachIndexed { index, band ->
            assertEquals(measured[index], band.measuredDbfs, 0.001f)
            assertEquals(reference[index], band.referenceDb, 0.001f)
            assertEquals(-90f, band.noiseDbfs, 0.001f)
            assertEquals(measured[index] + 90f, band.snrDb, 0.001f)
            assertEquals(0f, band.spreadDb, 0.001f)
            // Response is relative to the equal-weight mean of the band differences.
            val expectedResponse = differences[index] - meanDifference
            assertEquals(expectedResponse, band.responseDb, 0.001f)
            assertEquals(-expectedResponse, band.correctionDb, 0.001f)
            assertEquals(-band.correctionDb, band.responseDb, 0.001f)
        }
        assertEquals(0f, result.bands.sumOf { it.responseDb.toDouble() }.toFloat(), 0.001f)
        assertEquals(0f, result.bands.sumOf { it.correctionDb.toDouble() }.toFloat(), 0.001f)
        // The 250 Hz band is the strongest, so it gets the most negative correction.
        assertTrue(result.bands[0].correctionDb < result.bands[2].correctionDb)
        assertTrue(result.bands[2].correctionDb < result.bands.last().correctionDb)
    }

    @Test
    fun referenceOffsetChangesOnlyAbsoluteDifferenceNotRelativeShape() {
        val measured = floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f)
        val lower = finishValid(state(readings = flat(-30f)), measured)
        val higher = finishValid(state(readings = flat(-20f)), measured)
        lower.bands.forEachIndexed { index, band ->
            val other = higher.bands[index]
            assertEquals(band.responseDb, other.responseDb, 0.001f)
            assertEquals(band.correctionDb, other.correctionDb, 0.001f)
            // The reference is 10 dB higher; the measured level stays the same.
            assertEquals(band.referenceDb + 10f, other.referenceDb, 0.001f)
            assertEquals(band.measuredDbfs, other.measuredDbfs, 0.001f)
        }
        assertEquals(lower.csvText.replace("# reference=per-band readings", ""), higher.csvText.replace("# reference=per-band readings", ""))
    }

    @Test
    fun generatedCsvUsesExistingFormatInterpolationAndSha256() {
        val measured = floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f)
        val state = state(readings = flat(-30f))
        val result = finishValid(state, measured)
        val csv = result.csvText

        val lines = csv.trimEnd().lines()
        assertTrue(lines.all { it.isEmpty() || it.startsWith("#") || it == "frequency_hz,gain_db" || it.contains(',') })
        assertTrue(lines.contains("frequency_hz,gain_db"))
        assertEquals(11, lines.size) // 4 comment lines + header + 6 bands
        assertTrue(csv.contains("# sample_rate_hz=48000"))
        // Locale.US decimal dot and no negative zero.
        assertTrue(lines.none { it.endsWith("-0.00") })
        assertTrue(lines[5].startsWith("250,"))
        assertTrue(lines[10].startsWith("8000,"))

        // The generated curve is the same curve object the existing importer builds.
        val parsed = MicCorrectionCurve.parseCsv(csv)
        assertEquals(sha256Hex(csv), parsed.sha256)
        assertEquals(sha256Hex(csv), result.sha256)
        assertEquals(parsed.sha256, result.curve.sha256)
        assertEquals(6, parsed.points.size)
        result.bands.forEachIndexed { index, band ->
            assertEquals(band.correctionDb, parsed.gainDbAt(band.centerHz), 0.006f)
            assertEquals(band.correctionDb, result.curve.gainDbAt(band.centerHz), 0.006f)
        }
        // Between points the existing log-frequency interpolation is used unchanged.
        val midGain = parsed.gainDbAt(500f)
        assertEquals(result.bands[1].correctionDb, midGain, 0.006f)

        val validation = MicCorrectionCsvValidator.validate(csv.toByteArray(), "guided.csv")
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals(6, preview.pointCount)
        assertEquals(250f, preview.minFrequencyHz, 0f)
        assertEquals(8000f, preview.maxFrequencyHz, 0f)
        assertEquals(sha256Hex(csv), preview.sha256)
        assertEquals(csv, preview.csvText)
        assertEquals(result.minCorrectionDb, preview.minGainDb, 0.006f)
        assertEquals(result.maxCorrectionDb, preview.maxGainDb, 0.006f)
        assertEquals(FrequencyResponseWizardState.DISPLAY_NAME, result.displayName)
    }

    @Test
    fun applyingTheResultProducesTheExistingConfigurationUpdate() {
        val measured = floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f)
        val state = state(readings = flat(-30f))
        val result = finishValid(state, measured)
        val before = AnalysisConfig(
            sampleRate = 48_000,
            fftSize = 4096,
            source = 7,
            micCorrectionEnabled = false,
            micCorrectionCsv = "old-curve",
            micCorrectionName = "old.csv",
            splOffsetDb = 12.5f,
            showSplOffset = true,
        )
        assertEquals(FrStep.RESULT, state.step)
        val update = state.confirmApply()
        assertNotNull(update)
        assertEquals(FrStep.APPLIED, state.step)
        assertTrue(update!!.micCorrectionEnabled)
        assertEquals(result.csvText, update.micCorrectionCsv)
        assertEquals(FrequencyResponseWizardState.DISPLAY_NAME, update.micCorrectionName)

        // Single-use: a second confirmation returns nothing and changes nothing.
        assertNull(state.confirmApply())
        val after = update.applyTo(before)
        assertTrue(after.micCorrectionEnabled)
        assertEquals(result.csvText, after.micCorrectionCsv)
        assertEquals(FrequencyResponseWizardState.DISPLAY_NAME, after.micCorrectionName)
        // Everything else is preserved, including the SPL offset.
        assertEquals(before.copy(micCorrectionEnabled = true, micCorrectionCsv = result.csvText, micCorrectionName = result.displayName), after)
        assertEquals(12.5f, after.splOffsetDb, 0f)
        assertTrue(after.showSplOffset)
        // applyTo after the single use leaves a config untouched.
        val untouched = AnalysisConfig()
        assertSame(untouched, state.applyTo(untouched))
    }

    @Test
    fun previewResultDoesNotChangeConfigUntilConfirmed() {
        val state = state(readings = flat(-30f))
        val result = finishValid(state, floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f))
        assertNotNull(result.curve)
        val config = AnalysisConfig()
        // Merely finishing the measurement never touches the configuration.
        assertEquals(AnalysisConfig(), config)
        assertEquals(FrStep.RESULT, state.step)
        assertNotNull(state.result)
        assertEquals(result.csvText, state.result!!.csvText)
        assertEquals(FrequencyResponseWizardState.DISPLAY_NAME, state.result!!.displayName)
    }

    // --- Abort, retry, cancel and fallback ---------------------------------------

    @Test
    fun abortDuringMeasurementKeepsReferenceAndNeverProducesAResult() {
        val state = state(readings = flat(-30f))
        assertTrue(state.startMeasurement(startMs))
        feedFlat(state, flat(-30f), untilElapsedMs = 4_000)
        state.abortMeasurement()
        assertEquals(FrStep.REFERENCE, state.step)
        assertNull(state.result)
        assertNull(state.failure)
        assertNull(state.finishMeasurement())
        assertNull(state.confirmApply())
        assertTrue(state.referenceReady())
        // Aborting outside a measurement is a no-op.
        state.abortMeasurement()
        assertEquals(FrStep.REFERENCE, state.step)
        // A retry after abort works cleanly.
        val result = finishValid(state, flat(-30f))
        assertEquals(0f, result.maxSpreadDb, 0.001f)
    }

    @Test
    fun retryAfterFailureReturnsToReferenceAndClearsFailure() {
        val state = state(readings = flat(-30f))
        val failure = rejectedFailure(state) {
            feedFlat(state, flat(-30f), untilElapsedMs = 5_000)
        }
        assertEquals(FrFailureKind.TOO_SHORT, failure.kind)
        assertNotNull(state.failure)
        assertEquals(FrStep.INVALID, state.step)
        assertNull(state.confirmApply())
        state.retry()
        assertEquals(FrStep.REFERENCE, state.step)
        assertNull(state.failure)
        assertNull(state.result)
        assertTrue(state.referenceReady())
        val result = finishValid(state, flat(-30f))
        assertEquals(6, result.bands.size)
    }

    @Test
    fun retryAfterValidResultDiscardsTheUnappliedResult() {
        val state = state(readings = flat(-30f))
        val result = finishValid(state, flat(-30f))
        assertNotNull(result)
        state.retry()
        assertEquals(FrStep.REFERENCE, state.step)
        assertNull(state.result)
        assertNull(state.confirmApply())
        // Retry is only allowed from RESULT or INVALID.
        state.retry()
        assertEquals(FrStep.REFERENCE, state.step)
    }

    @Test
    fun cancelNeverAppliesAndLeavesConfigUntouched() {
        val config = AnalysisConfig(micCorrectionEnabled = false, micCorrectionCsv = "keep", micCorrectionName = "keep.csv")
        val fromReference = state(readings = flat(-30f))
        fromReference.cancel()
        assertEquals(FrStep.CANCELLED, fromReference.step)
        assertNull(fromReference.result)
        assertNull(fromReference.confirmApply())
        assertSame(config, fromReference.applyTo(config))
        assertFalse(fromReference.startMeasurement(startMs))

        val fromMeasuring = state(readings = flat(-30f))
        assertTrue(fromMeasuring.startMeasurement(startMs))
        feedFlat(fromMeasuring, flat(-30f), untilElapsedMs = 2_000)
        fromMeasuring.cancel()
        assertEquals(FrStep.CANCELLED, fromMeasuring.step)
        assertFalse(fromMeasuring.measurementComplete())
        assertNull(fromMeasuring.finishMeasurement())

        val fromResult = state(readings = flat(-30f))
        finishValid(fromResult, floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f))
        fromResult.cancel()
        assertEquals(FrStep.CANCELLED, fromResult.step)
        assertNull(fromResult.confirmApply())
        assertEquals(config, fromResult.applyTo(config))
        assertEquals("keep", config.micCorrectionCsv)
    }

    @Test
    fun existingManualCsvImportStillWorksAsFallback() {
        val csv = "frequency_hz,gain_db\n20,-4.5\n1000,0.0\n20000,2.0\n"
        val wizard = MicCorrectionWizardState()
        assertTrue(wizard.load(csv.toByteArray(), "manual.csv"))
        assertEquals(MicCorrectionWizardState.Step.PREVIEW, wizard.step)
        val update = wizard.apply()
        assertNotNull(update)
        assertTrue(update!!.micCorrectionEnabled)
        assertEquals(csv, update.micCorrectionCsv)
        assertEquals("manual.csv", update.micCorrectionName)
        assertNull(wizard.apply())

        // The guided result can also be re-imported through the manual CSV wizard.
        val guided = state(readings = flat(-30f))
        val result = finishValid(guided, floatArrayOf(-26f, -28f, -30f, -33f, -36f, -40f))
        val reimport = MicCorrectionWizardState()
        assertTrue(reimport.load(result.csvText.toByteArray(), FrequencyResponseWizardState.DISPLAY_NAME))
        assertEquals(MicCorrectionWizardState.Step.PREVIEW, reimport.step)
        val reimportUpdate = reimport.apply()
        assertNotNull(reimportUpdate)
        assertEquals(result.csvText, reimportUpdate!!.micCorrectionCsv)
        assertEquals(result.sha256, MicCorrectionCurve.parseCsv(reimportUpdate.micCorrectionCsv!!).sha256)
    }

    @Test
    fun existingSplOffsetWizardIsUnaffected() {
        val state = SplOffsetWizardState()
        assertEquals(SplOffsetStep.CONFIGURE, state.step)
        assertTrue(state.setReferenceSplDb(94f))
        assertTrue(state.startMeasurement(48_000))
        assertEquals(SplOffsetStep.MEASURING, state.step)
        // Three seconds of steady signal as 30 blocks of 100 ms (-40 dBFS RMS, -30 dBFS peak).
        repeat(30) { state.addBlock(-40f, -30f, 4_800L) }
        assertTrue(state.measurementComplete())
        val evaluation = state.finishMeasurement()
        assertTrue(evaluation is SplOffsetEvaluation.Valid)
        val result = (evaluation as SplOffsetEvaluation.Valid).result
        assertEquals(-40f, result.measuredDbfs, 0.001f)
        assertEquals(134f, result.offsetDb, 0.001f)
        val update = state.confirmApply()
        assertNotNull(update)
        assertTrue(update!!.showSplOffset)
        assertEquals(134f, update.splOffsetDb, 0f)
        assertEquals(SplOffsetStep.APPLIED, state.step)
        assertNull(state.confirmApply())
    }

    // --- Stimulus ----------------------------------------------------------------

    @Test
    fun stimulusHasLeadingSilenceFadesTonesAndGaps() {
        val bands = FrequencyResponsePlan.bands(rate)
        val stimulus = FrequencyResponseStimulus.create(rate, bands)
        assertNotNull(stimulus)
        val timeline = FrTimeline.forSampleRate(rate, bands.size)
        assertEquals((timeline.totalSeconds * rate).roundToInt(), stimulus!!.samples.size)
        assertEquals(timeline.totalSeconds, stimulus.durationSeconds, 0.001f)
        val amplitude = (FrequencyResponseStimulus.TONE_AMPLITUDE * 32767f).roundToInt()

        // Leading second is silence for the background-noise reading.
        for (index in 0 until rate) assertEquals(0, stimulus.samples[index].toInt())

        val fadeSamples = (FrequencyResponseStimulus.FADE_SECONDS * rate).roundToInt()
        bands.forEachIndexed { bandIndex, band ->
            val start = (timeline.bandStartSeconds(bandIndex) * rate).roundToInt()
            val toneEnd = (timeline.bandStartSeconds(bandIndex) + timeline.toneSeconds) * rate
            val gapEnd = timeline.bandStartSeconds(bandIndex + 1).let { s ->
                if (bandIndex + 1 < bands.size) (s * rate).roundToInt()
                else (timeline.noiseSeconds + timeline.bandPeriodSeconds * bands.size) * rate
            }
            // First and last samples of the tone are faded to zero.
            assertEquals(0, stimulus.samples[start].toInt())
            assertEquals(0, stimulus.samples[(toneEnd - 1f).toInt()].toInt())
            // The fade-in stays well below the steady amplitude.
            val early = (start + 1 until start + fadeSamples / 4)
                .maxOf { abs(stimulus.samples[it].toInt()) }
            assertTrue("fade for ${band.centerHz} Hz too loud: $early", early < amplitude / 2)
            // The measure window reaches the tone amplitude (bounded by sample phase).
            val measureFrom = (timeline.measureStartSeconds(bandIndex) * rate).roundToInt()
            val measureTo = (timeline.measureEndSeconds(bandIndex) * rate).roundToInt()
            val peak = (measureFrom until measureTo).maxOf { abs(stimulus.samples[it].toInt()) }
            assertTrue("peak $peak too small for ${band.centerHz} Hz", peak >= (amplitude * 0.7f).toInt())
            assertTrue("peak $peak too large for ${band.centerHz} Hz", peak <= amplitude + 2)
            // Steady half second: sign changes match the band centre (2 * f * 0.5 s = f).
            val from = measureFrom
            val to = (from + 0.5f * rate).roundToInt()
            var crossings = 0
            // At 48 kHz the 250 Hz tone crosses zero exactly on a sample, so a
            // sample-to-sample sign test would skip every flip; compare the last
            // non-zero sample with the next non-zero sample instead.
            var lastNonZeroSign = 0
            for (index in from until to) {
                val current = stimulus.samples[index]
                if (current == 0.toShort()) continue
                val sign = if (current < 0) -1 else 1
                if (lastNonZeroSign != 0 && sign != lastNonZeroSign) crossings++
                lastNonZeroSign = sign
            }
            assertTrue(
                "unexpected crossing count $crossings for ${band.centerHz} Hz",
                abs(band.centerHz.toInt() - crossings) <= 2,
            )
            // The gap after the tone is silent.
            val gapSample = ((timeline.bandStartSeconds(bandIndex) + timeline.toneSeconds + 0.03f) * rate).roundToInt()
            if (gapSample < stimulus.samples.size && gapSample + 100 < gapEnd.toInt()) {
                for (index in gapSample until gapSample + 100) {
                    assertEquals(0, stimulus.samples[index].toInt())
                }
            }
        }
    }

    @Test
    fun stimulusRejectsUnusableInputAndFollowsLowSampleRateTimeline() {
        val bands = FrequencyResponsePlan.bands(rate)
        assertNull(FrequencyResponseStimulus.create(0, bands))
        assertNull(FrequencyResponseStimulus.create(-1, bands))
        assertNull(FrequencyResponseStimulus.create(rate, emptyList()))

        val lowBands = FrequencyResponsePlan.bands(8_000)
        val low = FrequencyResponseStimulus.create(8_000, lowBands)
        assertNotNull(low)
        val lowTimeline = FrTimeline.forSampleRate(8_000, lowBands.size)
        assertEquals((lowTimeline.totalSeconds * 8_000).roundToInt(), low!!.samples.size)
        assertEquals(4, low.bands.size)
    }

    // --- one reference band at a time ---------------------------------------

    @Test
    fun referenceEntryStartsAtFirstBand() {
        val wizard = FrequencyResponseWizardState(rate)
        assertEquals(0, wizard.referenceBandIndex)
        assertTrue(wizard.confirmSetup(true, true))
        assertEquals(FrStep.REFERENCE, wizard.step)
        assertEquals(0, wizard.referenceBandIndex)
    }

    @Test
    fun nextAndPreviousBandClampAtEnds() {
        val wizard = state()
        val last = wizard.bands.size - 1
        assertFalse(wizard.previousReferenceBand())
        assertEquals(0, wizard.referenceBandIndex)

        for (expected in 1..last) {
            assertTrue(wizard.nextReferenceBand())
            assertEquals(expected, wizard.referenceBandIndex)
        }
        assertFalse(wizard.nextReferenceBand())
        assertEquals(last, wizard.referenceBandIndex)

        assertTrue(wizard.previousReferenceBand())
        assertEquals(last - 1, wizard.referenceBandIndex)
        assertFalse(wizard.selectReferenceBand(last + 1))
        assertFalse(wizard.selectReferenceBand(-1))
        assertEquals(last - 1, wizard.referenceBandIndex)
        assertTrue(wizard.selectReferenceBand(last))
        assertEquals(last, wizard.referenceBandIndex)
    }

    @Test
    fun bandNavigationIsOnlyAcceptedWhileEnteringReferences() {
        val wizard = FrequencyResponseWizardState(rate)
        assertFalse(wizard.selectReferenceBand(1))
        assertFalse(wizard.nextReferenceBand())
        assertEquals(0, wizard.referenceBandIndex)

        assertTrue(wizard.confirmSetup(true, true))
        assertTrue(wizard.selectReferenceBand(2))
        assertTrue(wizard.backToSetup())
        assertEquals(0, wizard.referenceBandIndex)
        assertFalse(wizard.selectReferenceBand(1))
        assertTrue(wizard.confirmSetup(true, true))
        assertEquals(0, wizard.referenceBandIndex)
    }

    @Test
    fun referencesAreStoredByBandIndexRegardlessOfCurrentBand() {
        val wizard = state()
        assertTrue(wizard.nextReferenceBand())
        // The current band is 1, but values are addressed by band index.
        assertTrue(wizard.setReferenceReading(0, 80f))
        assertTrue(wizard.setReferenceReading(1, 82f))
        assertTrue(wizard.hasReferenceReading(0))
        assertNull(wizard.referenceReading(2))
        assertEquals(80f, wizard.referenceReading(0))
        assertEquals(1, wizard.referenceBandIndex)
        assertFalse(wizard.nextReferenceBand().not())
        assertFalse(wizard.setReferenceReading(-1, 80f))
        assertFalse(wizard.setReferenceReading(wizard.bands.size, 80f))
    }

    @Test
    fun filledExceptCurrentTracksOnlyTheCurrentBand() {
        val wizard = state()
        val last = wizard.bands.size - 1
        assertFalse(wizard.referenceBandsFilledExceptCurrent())
        for (index in 0 until last) {
            assertTrue(wizard.setReferenceReading(index, 80f))
        }
        assertTrue(wizard.selectReferenceBand(last))
        assertEquals(last, wizard.referenceBandIndex)
        assertTrue(wizard.referenceBandsFilledExceptCurrent())
        assertFalse(wizard.hasReferenceReading(last))
        assertFalse(wizard.referenceReady())
    }

    @Test
    fun switchingModeResetsTheBandIndex() {
        val wizard = state()
        assertTrue(wizard.nextReferenceBand())
        assertEquals(1, wizard.referenceBandIndex)
        wizard.selectReferenceMode(FrReferenceMode.CSV_CURVE)
        assertEquals(0, wizard.referenceBandIndex)
        wizard.selectReferenceMode(FrReferenceMode.BAND_READINGS)
        assertEquals(0, wizard.referenceBandIndex)
    }

    @Test
    fun enteringReferencesAfterRetryStartsAtFirstBand() {
        val wizard = state()
        assertTrue(wizard.nextReferenceBand())
        assertEquals(1, wizard.referenceBandIndex)
        assertTrue(wizard.backToSetup())
        assertTrue(wizard.confirmSetup(true, true))
        assertEquals(0, wizard.referenceBandIndex)
    }

    @Test
    fun referenceNumberParsingAcceptsDecimalDotAndComma() {
        assertEquals(12.5f, parseFrReferenceNumber(" 12.5 ")!!, 0f)
        assertEquals(-3.5f, parseFrReferenceNumber("-3,5")!!, 0f)
        assertEquals(40f, parseFrReferenceNumber("40")!!, 0f)
        assertEquals(0f, parseFrReferenceNumber(".0")!!, 0f)
        assertNull(parseFrReferenceNumber(""))
        assertNull(parseFrReferenceNumber("   "))
        assertNull(parseFrReferenceNumber("abc"))
        assertNull(parseFrReferenceNumber(null))
    }

    @Test
    fun parsedReferenceNumberIsStoredByWizardState() {
        val wizard = state()
        assertTrue(wizard.setReferenceReading(0, parseFrReferenceNumber(" -30,5 ")))
        assertEquals(-30.5f, wizard.referenceReading(0)!!, 0f)
        assertFalse(wizard.setReferenceReading(1, parseFrReferenceNumber("not a number")))
        assertNull(wizard.referenceReading(1))
    }
}
