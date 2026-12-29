package dev.spectralog.app

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** JVM coverage for the spectrum curve CSV export. */
class CurveExportTest {
    private lateinit var originalZone: TimeZone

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
        val epoch = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse("2026-12-29 20:30:05")!!.time
        assertEquals("2026-12-29 20:30:05", CurveExport.timestamp(epoch))
        assertEquals("spectralog-curves-20261229-203005.csv", CurveExport.fileName(epoch))
    }

    @Test
    fun csvCarriesMetadataTimestampsAndBothCurves() {
        val curves = DisplayedCurves(
            frequenciesHz = floatArrayOf(1000f, 2000f),
            currentDb = floatArrayOf(-42.5f, -60f),
            maxHoldDb = floatArrayOf(-40f, Float.NEGATIVE_INFINITY),
            maxHoldEnabled = true,
            smoothCurve = false,
            frameTimestampMs = 1_000_000L,
        )
        val csv = CurveExport.csv(curves, exportedAtMs = 2_000_000L)
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals("# SpectraLog spectrum curves", lines[0])
        assertTrue(lines[1].startsWith("# exported_at: "))
        assertTrue(lines[2].startsWith("# frame_time: "))
        assertEquals("# current_curve: trace", lines[3])
        assertEquals("# max_hold_curve: enabled", lines[4])
        assertEquals("frequency_hz,current_db,max_hold_db", lines[5])
        assertEquals("1000.00,-42.50,-40.00", lines[6])
        // Non-finite hold values are left empty instead of printing "-Infinity".
        assertEquals("2000.00,-60.00,", lines[7])
        assertEquals(8, lines.size)
        assertTrue(csv.contains(CurveExport.timestamp(1_000_000L)))
        assertTrue(csv.contains(CurveExport.timestamp(2_000_000L)))
    }

    @Test
    fun csvHandlesMismatchedLengthsAndSmoothLabels() {
        val curves = DisplayedCurves(
            frequenciesHz = floatArrayOf(10f, 20f, 30f),
            currentDb = floatArrayOf(-1f, -2f, -3f),
            maxHoldDb = floatArrayOf(-1f, -2f),
            maxHoldEnabled = false,
            smoothCurve = true,
            frameTimestampMs = 0L,
        )
        val csv = CurveExport.csv(curves, exportedAtMs = 0L)
        val lines = csv.trimEnd('\n').split('\n')
        assertTrue(lines[1].startsWith("# exported_at: "))
        assertTrue(lines.none { it.startsWith("# frame_time: ") })
        assertTrue(lines.contains("# current_curve: smoothed trace"))
        assertTrue(lines.contains("# max_hold_curve: disabled"))
        assertEquals(2, lines.count { it.matches(Regex("^[0-9].*")) })
    }
}
