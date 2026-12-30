package dev.spectralog.app

import dev.spectralog.core.acoustics.OrderAnalysisConfig
import dev.spectralog.core.acoustics.OrderFrame
import dev.spectralog.core.acoustics.OrderSpectrumResult
import dev.spectralog.core.acoustics.RoomMode
import dev.spectralog.core.acoustics.RoomModeResult
import dev.spectralog.core.acoustics.Rt60BandResult
import dev.spectralog.core.acoustics.Rt60Result
import dev.spectralog.core.acoustics.ThdSweepPoint
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** JVM coverage for the acoustic CSV builders (metadata, columns, placeholders). */
class AcousticCsvTest {

    private lateinit var originalZone: TimeZone
    private val epoch =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse("2026-12-29 20:30:05")!!.time

    @Before
    fun pinTimeZone() {
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalZone)
    }

    @Test
    fun timestampAndFileNameAreHumanReadable() {
        assertEquals("2026-12-29 20:30:05", AcousticCsv.timestamp(epoch))
        assertEquals("spectralog-rt60-20261229-203005.csv", AcousticCsv.fileName("rt60", epoch))
    }

    @Test
    fun rt60CsvCarriesMetadataAndEmptyCellsForUnavailableBands() {
        val result = Rt60Result(
            bands = listOf(
                Rt60BandResult(
                    centerHz = 1000f,
                    lowerHz = 707.1f,
                    upperHz = 1414.2f,
                    edtSeconds = 0.52f,
                    t20Seconds = 0.48f,
                    t30Seconds = null,
                    edtRSquared = 0.98f,
                    t20RSquared = 0.97f,
                    t30RSquared = null,
                    decayRangeDb = 18.5f,
                    noiseFloorDb = -70.25f,
                ),
                Rt60BandResult(
                    centerHz = 4000f,
                    lowerHz = 2828.4f,
                    upperHz = 5656.9f,
                    edtSeconds = null,
                    t20Seconds = null,
                    t30Seconds = null,
                    edtRSquared = null,
                    t20RSquared = null,
                    t30RSquared = null,
                    decayRangeDb = 2.5f,
                    noiseFloorDb = null,
                ),
            ),
            startSample = 48000,
            sampleRate = 48000,
            startDetected = true,
        )
        val csv = AcousticCsv.rt60(result, epoch)
        assertTrue(csv.startsWith("# SpectraLog RT60\n"))
        assertTrue(csv.contains("# generated_at: 2026-12-29 20:30:05\n"))
        assertTrue(csv.contains("# sample_rate_hz: 48000\n"))
        assertTrue(csv.contains("# decay_start_s: 1.000\n"))
        assertTrue(csv.contains("# decay_start_auto: true\n"))
        assertTrue(
            csv.contains(
                "band,center_hz,lower_hz,upper_hz,edt_s,t20_s,t30_s," +
                    "edt_r2,t20_r2,t30_r2,decay_range_db,noise_floor_db\n",
            ),
        )
        assertTrue(csv.contains("octave,1000.0,707.1,1414.2,0.520,0.480,,0.9800,0.9700,,18.50,-70.25\n"))
        assertTrue(csv.contains("octave,4000.0,2828.4,5656.9,,,,,,,2.50,\n"))
        assertFalse(csv.contains("\r"))
        assertEquals(9, csv.trimEnd('\n').split('\n').size)
    }

    @Test
    fun roomModeCsvCarriesAccumulatorMetadataAndModeColumns() {
        val result = RoomModeResult(
            modes = listOf(
                RoomMode(63.5f, -12.25f, 4.2f, 15.1f, resolutionLimited = false),
                RoomMode(125f, -20f, null, null, resolutionLimited = true),
            ),
            noiseFloorDb = -58.5f,
            segmentCount = 12,
            binWidthHz = 2.93f,
            averagedSpectrumDb = FloatArray(0),
        )
        val csv = AcousticCsv.roomModes(result, 48000, 16384, epoch)
        assertTrue(csv.startsWith("# SpectraLog room modes\n"))
        assertTrue(csv.contains("# generated_at: 2026-12-29 20:30:05\n"))
        assertTrue(csv.contains("# fft_size: 16384\n"))
        assertTrue(csv.contains("# segments: 12\n"))
        assertTrue(csv.contains("# bin_width_hz: 2.930\n"))
        assertTrue(csv.contains("# noise_floor_db: -58.50\n"))
        assertTrue(csv.contains("frequency_hz,level_db,bandwidth_hz,q,resolution_limited\n"))
        assertTrue(csv.contains("63.50,-12.25,4.20,15.10,false\n"))
        assertTrue(csv.contains("125.00,-20.00,,,true\n"))
        assertFalse(csv.contains("\r"))
    }

    @Test
    fun thdSweepCsvHasRequestedColumnsAndEmptyUnmeasurableCells() {
        val points = listOf(
            ThdSweepPoint(1000f, -6.5f, 1.25f, -38.06f, 1.75f, -35.14f),
            ThdSweepPoint(2000f, -9f, null, null, null, null),
        )
        val csv = AcousticCsv.thdSweep(points, 48000, 10, epoch)
        assertTrue(csv.startsWith("# SpectraLog THD sweep\n"))
        assertTrue(csv.contains("# max_harmonic: 10\n"))
        assertTrue(csv.contains("# window: FLAT_TOP\n"))
        assertTrue(
            csv.contains(
                "frequency_hz,fundamental_level_db,thd_percent,thd_db," +
                    "thd_plus_noise_percent,thd_plus_noise_db\n",
            ),
        )
        assertTrue(csv.contains("1000.00,-6.50,1.2500,-38.06,1.7500,-35.14\n"))
        assertTrue(csv.contains("2000.00,-9.00,,,,\n"))
        assertFalse(csv.contains("\r"))
    }

    @Test
    fun orderAnalysisCsvAddsBetaMetadataBeforeCoreFrameGrid() {
        val config = OrderAnalysisConfig(firstOrder = 1f, lastOrder = 2f, orderStep = 1f)
        val result = OrderSpectrumResult(
            orders = listOf(1f, 2f),
            frames = listOf(
                OrderFrame(
                    timestampMs = 1500L,
                    rpm = 1200f,
                    levelsDb = listOf(-10f, Float.NaN),
                    rpmEstimated = true,
                ),
                OrderFrame(
                    timestampMs = 2500L,
                    rpm = 1500f,
                    levelsDb = listOf(-12.5f, -30f),
                    rpmEstimated = false,
                ),
            ),
            config = config,
        )
        val csv = AcousticCsv.orderAnalysis(
            result = result,
            rpmSource = AcousticCsv.RPM_SOURCE_PEAK,
            engineOrder = 1,
            sampleRate = 48000,
            fftSize = 4096,
            generatedAtMs = epoch,
        )
        assertTrue(csv.startsWith("# SpectraLog order analysis (Beta)\n"))
        assertTrue(csv.contains("# rpm_source: peak_estimate\n"))
        assertTrue(csv.contains("# engine_order: 1\n"))
        assertTrue(csv.contains("# fft_size: 4096\n"))
        assertTrue(csv.contains("timestamp_ms,rpm,rpm_estimated,order_1,order_2\n"))
        assertTrue(csv.contains("1500,1200.0,true,-10.00,\n"))
        assertTrue(csv.contains("2500,1500.0,false,-12.50,-30.00\n"))
        assertFalse(csv.contains("\r"))
    }
}
