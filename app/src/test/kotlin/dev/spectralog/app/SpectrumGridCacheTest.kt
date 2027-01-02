package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.pow

class SpectrumGridCacheTest {
    private val measure = TextMeasurer { text -> text.length * 6f }

    @Test
    fun axisLabelTextMatchesFormatterOutput() {
        for (hz in floatArrayOf(20f, 999f, 1000f, 3000f, 20000f, 24000f, 30000f, 40000f, 48000f, 64000f, 96000f)) {
            val expected = if (hz >= 1000f) String.format(Locale.US, "%.0fk", hz / 1000f) else "${hz.toInt()} Hz"
            assertEquals(expected, SpectrumAxisFormat.axisHz(hz))
        }
        for (db in floatArrayOf(-120f, -100f, -10f, -3f, 0f, -0.04f, 0.05f)) {
            assertEquals(String.format(Locale.US, "%.0f dB", db), SpectrumAxisFormat.db(db))
        }
        assertEquals("32.7 Hz", SpectrumAxisFormat.cqtHz(32.703f))
        assertEquals("261.6 Hz", SpectrumAxisFormat.cqtHz(261.626f))
        assertEquals("523.3 Hz", SpectrumAxisFormat.cqtHz(523.251f))
        assertEquals("1.05k", SpectrumAxisFormat.cqtHz(1046.502f))
        assertEquals("2.09k", SpectrumAxisFormat.cqtHz(2093.005f))
        assertEquals("16.74k", SpectrumAxisFormat.cqtHz(16744.036f))
    }

    @Test
    fun rebuildsOnlyWhenInputsChange() {
        val cache = SpectrumGridCache()
        var calls = 0
        cache.measureText = TextMeasurer { text ->
            calls++
            text.length * 6f
        }
        val map = DisplayMap()
        cache.update(map, 640, 480, 2f, 10f, 3f)
        val afterFirst = calls
        assertTrue(afterFirst > 0)
        cache.update(map, 640, 480, 2f, 10f, 3f)
        assertEquals(afterFirst, calls)
        cache.update(map, 641, 480, 2f, 10f, 3f)
        assertTrue(calls > afterFirst)
        val afterResize = calls
        cache.update(DisplayMap(minHz = 100f), 641, 480, 2f, 10f, 3f)
        assertTrue(calls > afterResize)
        val afterMap = calls
        cache.update(DisplayMap(minHz = 100f), 641, 480, 2f, 11f, 3f)
        assertTrue(calls > afterMap)
    }

    @Test
    fun verticalGridAndLabelsMatchTheDirectCalculation() {
        val configs = listOf(
            Triple(DisplayMap(), 640, 2f),
            Triple(DisplayMap(), 200, 2f),
            Triple(DisplayMap(minHz = 300f, maxHz = 5000f, topDb = 10f, bottomDb = -80f), 320, 1f),
            Triple(DisplayMap(logScale = false), 480, 3f),
        )
        val allFrequencies = intArrayOf(
            20, 30, 50, 70, 100, 200, 300, 500, 700, 1000, 2000, 3000, 5000, 7000, 10000, 20000, 24000,
            30000, 40000, 48000, 64000, 96000,
        )
        for ((map, w, density) in configs) {
            val cache = SpectrumGridCache()
            cache.measureText = measure
            val h = 300
            cache.update(map, w, h, density, 10f, 3f)

            val expectedXs = ArrayList<Float>()
            val expectedTexts = ArrayList<String>()
            val expectedLabelXs = ArrayList<Float>()
            var lastRight = Float.NEGATIVE_INFINITY
            val minGap = 8f * density
            for (freq in allFrequencies) {
                if (freq < map.minHz || freq > map.maxHz) continue
                val x = map.frequencyToX(freq.toFloat()).coerceIn(0f, 1f) * w
                expectedXs.add(x)
                val label = SpectrumAxisFormat.axisHz(freq.toFloat())
                val tw = measure.measure(label)
                val lx = (x + 2f * density).coerceAtMost((w - tw - 2f * density).coerceAtLeast(2f * density))
                if (lx >= lastRight + minGap) {
                    expectedTexts.add(label)
                    expectedLabelXs.add(lx)
                    lastRight = lx + tw
                } else {
                    expectedTexts.add("")
                    expectedLabelXs.add(0f)
                }
            }
            assertEquals("map=$map w=$w", expectedXs.size, cache.verticalXs.size)
            for (i in expectedXs.indices) assertEquals(expectedXs[i], cache.verticalXs[i], 0f)
            assertEquals(expectedTexts, cache.axisLabelTexts.toList())
            for (i in expectedLabelXs.indices) assertEquals(expectedLabelXs[i], cache.axisLabelXs[i], 0f)

            // dB ticks at 10/20/30 dB steps for the span, labels only below the top strip.
            val spanDb = map.topDb - map.bottomDb
            val step = if (spanDb <= 60f) 10f else if (spanDb <= 100f) 20f else 30f
            val expectedBaseline = maxOf(12f * density, 2f * density + 10f)
            val expectedTopInset = expectedBaseline + 3f + 2f * density
            val expectedYs = ArrayList<Float>()
            val expectedDbTexts = ArrayList<String>()
            val expectedBaselines = ArrayList<Float>()
            var db = kotlin.math.ceil(map.bottomDb / step) * step
            while (db <= map.topDb) {
                val y = map.dbToY(db) * h
                expectedYs.add(y)
                val labelBaseline = y - 2f * density
                if (labelBaseline - 10f >= expectedTopInset) {
                    expectedDbTexts.add(SpectrumAxisFormat.db(db))
                    expectedBaselines.add(labelBaseline)
                } else {
                    expectedDbTexts.add("")
                    expectedBaselines.add(0f)
                }
                db += step
            }
            assertEquals(expectedYs.size, cache.horizontalYs.size)
            for (i in expectedYs.indices) assertEquals(expectedYs[i], cache.horizontalYs[i], 0f)
            assertEquals(expectedDbTexts, cache.dbLabelTexts.toList())
            for (i in expectedBaselines.indices) assertEquals(expectedBaselines[i], cache.dbLabelBaselines[i], 0f)
            assertEquals(4f * density, cache.dbLabelX, 0f)

            assertEquals(expectedBaseline, cache.axisBaseline, 0f)
            assertEquals(expectedTopInset, cache.topInset, 0f)
            assertTrue(cache.axisSubLabelTexts.all { it.isEmpty() })

            val labels = cache.dbLabelTexts.count { it.isNotEmpty() } +
                cache.axisLabelTexts.count { it.isNotEmpty() }
            assertEquals(labels, cache.obstacleCount)
        }
    }

    @Test
    fun narrowPlotSuppressesCrowdedAxisLabelsAndKeepsObstaclesConsistent() {
        val cache = SpectrumGridCache()
        cache.measureText = measure
        cache.update(DisplayMap(), 200, 300, 2f, 10f, 3f)
        assertTrue(cache.axisLabelTexts.any { it.isEmpty() })
        assertTrue(cache.axisLabelTexts.any { it.isNotEmpty() })
        var seen = 0
        for (i in cache.axisLabelTexts.indices) {
            val text = cache.axisLabelTexts[i]
            if (text.isEmpty()) continue
            val left = cache.axisLabelXs[i]
            val right = left + cache.axisLabelWidths[i]
            val top = cache.axisBaseline - 10f
            val bottom = cache.axisBaseline + 3f
            assertTrue(cache.obstacleLefts.take(cache.obstacleCount).any { it == left })
            if (seen == 0) {
                assertTrue(right > left)
                assertTrue(top < bottom)
            }
            seen++
        }
    }

    @Test
    fun twoHundredPercentFontKeepsAxisLabelsInsideAndDbLabelsBelowTopInset() {
        val cache = SpectrumGridCache()
        cache.measureText = TextMeasurer { text -> text.length * 24f }
        val density = 2f
        val ascent = 37.1f  // ~40 px text size at 320 dp / 200% font
        val descent = 9.8f
        cache.update(DisplayMap(), 640, 320, density, ascent, descent)

        val expectedBaseline = maxOf(12f * density, 2f * density + ascent)
        assertEquals(2f * density + ascent, expectedBaseline, 0.001f)
        assertEquals(expectedBaseline, cache.axisBaseline, 0f)
        assertEquals(expectedBaseline + descent + 2f * density, cache.topInset, 0f)

        // Axis labels start 2 dp below the top edge, so nothing is clipped.
        val axisTop = cache.axisBaseline - ascent
        val axisBottom = cache.axisBaseline + descent
        assertTrue(axisTop >= 2f * density - 0.001f)
        assertTrue(axisTop >= 0f)
        val drawnAxisLabels = cache.axisLabelTexts.count { it.isNotEmpty() }
        assertTrue("expected some frequency labels to remain visible", drawnAxisLabels > 0)
        assertEquals(drawnAxisLabels + cache.dbLabelTexts.count { it.isNotEmpty() }, cache.obstacleCount)

        // Every drawn dB label starts at or below topInset, so it never overlaps
        // the frequency-axis strip.
        var drawnDbLabels = 0
        for (i in cache.dbLabelTexts.indices) {
            if (cache.dbLabelTexts[i].isEmpty()) continue
            drawnDbLabels++
            val labelTop = cache.dbLabelBaselines[i] - ascent
            val labelBottom = cache.dbLabelBaselines[i] + descent
            assertTrue("dB label $i top $labelTop < topInset ${cache.topInset}", labelTop >= cache.topInset)
            assertTrue(labelBottom > labelTop)
            // The bottom-most tick sits on the plot's bottom edge; its baseline
            // stays inside the view (the "dB" glyphs have no descenders).
            assertTrue(cache.dbLabelBaselines[i] <= 320f)
            assertTrue(
                "dB label $i must not overlap the axis strip ($axisTop..$axisBottom)",
                labelTop >= axisBottom || labelBottom <= axisTop,
            )
        }
        assertTrue("expected at least one dB label on the 320 px tall plot", drawnDbLabels > 0)

        // The peak-label layout receives the same topInset and places labels under it.
        val layout = PeakLabelLayout()
        layout.addObstacles(
            cache.obstacleLefts, cache.obstacleTops, cache.obstacleRights, cache.obstacleBottoms,
            cache.obstacleCount,
        )
        val xs = floatArrayOf(100f, 300f, 520f)
        val ys = floatArrayOf(axisTop + 4f, 90f, 150f)
        val widths = floatArrayOf(320f, 300f, 340f)
        layout.place(640f, 320f, density, ascent, descent, cache.topInset, xs, ys, widths, 3)
        assertTrue(layout.placedCount >= 1)
        for (i in 0 until 3) {
            if (!layout.labelPlaced[i]) continue
            assertTrue("peak label $i top must be >= topInset", layout.labelBaselines[i] - ascent >= cache.topInset)
        }
    }

    @Test
    fun fftGridExtendsAboveLegacy24kHzToNyquistTicksWithoutOverlap() {
        val map = DisplayMap(minHz = 20f, maxHz = 48000f, logScale = true)
        val cache = SpectrumGridCache()
        cache.measureText = measure
        cache.update(map, 4000, 300, 2f, 10f, 3f)

        // 17 legacy ticks + 30k/40k/48k; 64k and 96k stay hidden above the range.
        assertEquals(20, cache.verticalXs.size)
        val drawn = cache.axisLabelTexts.filter { it.isNotEmpty() }
        assertTrue("24k" in drawn)
        assertTrue("30k" in drawn)
        assertTrue("40k" in drawn)
        assertTrue("48k" in drawn)
        assertTrue("64k" !in drawn)
        assertNoOverlap(cache, 2f)

        val fullMap = DisplayMap(minHz = 20f, maxHz = 96000f, logScale = true)
        cache.update(fullMap, 4000, 300, 2f, 10f, 3f)
        assertEquals(22, cache.verticalXs.size)
        val fullDrawn = cache.axisLabelTexts.filter { it.isNotEmpty() }
        assertTrue("64k" in fullDrawn)
        assertTrue("96k" in fullDrawn)
        assertNoOverlap(cache, 2f)
    }

    @Test
    fun thirdOctaveGridUsesIecNominalCentersWithTheSharedLabelLayout() {
        val map = DisplayMap(minHz = 20f, maxHz = 20000f, logScale = true)
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val w = 720
        val density = 2f
        val h = 300
        cache.update(map, w, h, density, 10f, 3f, AnalysisMode.THIRD_OCTAVE)

        val centers = ThirdOctave.NOMINAL_CENTERS_HZ.filter { it >= map.minHz && it <= map.maxHz }
        assertEquals(31, centers.size)
        assertEquals(centers.size, cache.verticalXs.size)
        for (i in centers.indices) {
            val x = map.frequencyToX(centers[i]).coerceIn(0f, 1f) * w
            assertEquals(x, cache.verticalXs[i], 0f)
        }

        val expectedTexts = ArrayList<String>()
        val expectedLabelXs = ArrayList<Float>()
        var lastRight = Float.NEGATIVE_INFINITY
        val minGap = 8f * density
        for (freq in centers) {
            val x = map.frequencyToX(freq).coerceIn(0f, 1f) * w
            val label = SpectrumAxisFormat.thirdOctaveHz(freq)
            val tw = measure.measure(label)
            val lx = (x + 2f * density).coerceAtMost((w - tw - 2f * density).coerceAtLeast(2f * density))
            if (lx >= lastRight + minGap) {
                expectedTexts.add(label)
                expectedLabelXs.add(lx)
                lastRight = lx + tw
            } else {
                expectedTexts.add("")
                expectedLabelXs.add(0f)
            }
        }
        assertEquals(expectedTexts, cache.axisLabelTexts.toList())
        for (i in expectedLabelXs.indices) assertEquals(expectedLabelXs[i], cache.axisLabelXs[i], 0f)
        assertNoOverlap(cache, density)

        // On a wide plot every label fits and shows the exact IEC nominal value.
        val wide = SpectrumGridCache()
        wide.measureText = measure
        wide.update(map, 4000, h, density, 10f, 3f, AnalysisMode.THIRD_OCTAVE)
        val wideLabels = wide.axisLabelTexts.filter { it.isNotEmpty() }
        assertEquals(centers.size, wideLabels.size)
        assertTrue("31.5 Hz" in wideLabels)
        assertTrue("3.15k" in wideLabels)
        assertTrue("6.3k" in wideLabels)
        assertTrue("12.5k" in wideLabels)
        assertNoOverlap(wide, density)

        // The FFT grid keeps its original tick set and behavior.
        cache.update(map, w, h, density, 10f, 3f, AnalysisMode.FFT)
        assertEquals(16, cache.verticalXs.size)
        assertEquals("20 Hz", cache.axisLabelTexts.first())
    }

    @Test
    fun thirdOctaveAxisLabelsPreserveIecNominalValues() {
        val expected = listOf(
            20f to "20 Hz",
            25f to "25 Hz",
            31.5f to "31.5 Hz",
            40f to "40 Hz",
            50f to "50 Hz",
            63f to "63 Hz",
            80f to "80 Hz",
            100f to "100 Hz",
            125f to "125 Hz",
            160f to "160 Hz",
            200f to "200 Hz",
            250f to "250 Hz",
            315f to "315 Hz",
            400f to "400 Hz",
            500f to "500 Hz",
            630f to "630 Hz",
            800f to "800 Hz",
            1000f to "1k",
            1250f to "1.25k",
            1600f to "1.6k",
            2000f to "2k",
            2500f to "2.5k",
            3150f to "3.15k",
            4000f to "4k",
            5000f to "5k",
            6300f to "6.3k",
            8000f to "8k",
            10000f to "10k",
            12500f to "12.5k",
            16000f to "16k",
            20000f to "20k",
        )
        assertEquals(ThirdOctave.NOMINAL_CENTERS_HZ.size, expected.size)
        for (i in expected.indices) {
            assertEquals(ThirdOctave.NOMINAL_CENTERS_HZ[i], expected[i].first, 0f)
            assertEquals(expected[i].second, SpectrumAxisFormat.thirdOctaveHz(expected[i].first))
        }
        // The generic formatter used by FFT labels keeps its old rounding.
        assertEquals("31 Hz", SpectrumAxisFormat.axisHz(31.5f))
        assertEquals("3k", SpectrumAxisFormat.axisHz(3150f))
        assertEquals("6k", SpectrumAxisFormat.axisHz(6300f))
    }

    @Test
    fun constantQGridUsesCNoteNamesAtTheA4ReferenceAndAvoidsOverlap() {
        val a4 = 440f
        val map = DisplayMap(minHz = 20f, maxHz = 24000f, logScale = true)
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val w = 800
        val density = 2f
        val h = 300
        cache.update(map, w, h, density, 10f, 3f, AnalysisMode.CQT, a4)

        val expectedOctaves = (0..11).filter { octave ->
            val freq = cFrequency(octave, a4)
            freq >= map.minHz && freq <= map.maxHz
        }
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), expectedOctaves)
        assertEquals(expectedOctaves.size, cache.verticalXs.size)
        for (i in expectedOctaves.indices) {
            val x = map.frequencyToX(cFrequency(expectedOctaves[i], a4)).coerceIn(0f, 1f) * w
            assertEquals(x, cache.verticalXs[i], 0f)
        }
        val logDrawn = cache.axisLabelTexts.filter { it.isNotEmpty() }
        assertTrue(logDrawn.isNotEmpty())
        assertTrue(logDrawn.all { Regex("C\\d+").matches(it) })
        assertTrue("C4" in logDrawn)
        // Every drawn C note is paired with its centre frequency on a second row.
        assertEquals(expectedOctaves.size, cache.axisSubLabelTexts.size)
        for (i in expectedOctaves.indices) {
            val note = cache.axisLabelTexts[i]
            if (note.isEmpty()) {
                assertEquals("suppressed note must suppress its frequency", "", cache.axisSubLabelTexts[i])
                continue
            }
            assertEquals("C${expectedOctaves[i]}", note)
            assertEquals(
                SpectrumAxisFormat.cqtHz(cFrequency(expectedOctaves[i], a4)),
                cache.axisSubLabelTexts[i],
            )
            assertTrue(cache.axisSubLabelWidths[i] > 0f)
        }
        val c4 = expectedOctaves.indexOf(4)
        val c5 = expectedOctaves.indexOf(5)
        val c6 = expectedOctaves.indexOf(6)
        assertEquals("261.6 Hz", cache.axisSubLabelTexts[c4])
        assertEquals("523.3 Hz", cache.axisSubLabelTexts[c5])
        assertEquals("1.05k", cache.axisSubLabelTexts[c6])
        assertEquals(cache.axisBaseline + 3f + 10f + density, cache.axisSubBaseline, 0f)
        assertEquals(cache.axisSubBaseline + 3f + 2f * density, cache.topInset, 0f)
        assertNoOverlap(cache, density)

        // On a linear map the low C notes are crowded; collision avoidance must
        // keep the drawn labels from overlapping.
        cache.update(DisplayMap(minHz = 20f, maxHz = 24000f, logScale = false), w, h, density, 10f, 3f, AnalysisMode.CQT, a4)
        val linearDrawn = cache.axisLabelTexts.filter { it.isNotEmpty() }
        assertTrue(linearDrawn.isNotEmpty())
        assertTrue(linearDrawn.size < logDrawn.size)
        assertTrue(linearDrawn.all { Regex("C\\d+").matches(it) })
        assertNoOverlap(cache, density)

        // A narrow plot keeps the two-line labels inside the view and only
        // draws a frequency under a note that survived collision avoidance.
        cache.update(map, 200, h, density, 10f, 3f, AnalysisMode.CQT, a4)
        assertTrue(cache.axisLabelTexts.any { it.isNotEmpty() })
        for (i in cache.axisLabelTexts.indices) {
            if (cache.axisLabelTexts[i].isEmpty()) {
                assertEquals("", cache.axisSubLabelTexts[i])
                continue
            }
            assertTrue(cache.axisSubLabelTexts[i].isNotEmpty())
            val right = cache.axisLabelXs[i] + maxOf(cache.axisLabelWidths[i], cache.axisSubLabelWidths[i])
            assertTrue(
                "two-line CQT label ${cache.axisLabelTexts[i]} overflows the plot",
                right <= 200f - 2f * density + 0.001f,
            )
        }
        assertNoOverlap(cache, density)

        // Switching away from CQT clears the second row again.
        cache.update(map, 200, h, density, 10f, 3f, AnalysisMode.FFT, a4)
        assertTrue(cache.axisSubLabelTexts.all { it.isEmpty() })
    }

    @Test
    fun analysisModeAndA4ReferenceInvalidateTheGridCache() {
        val cache = SpectrumGridCache()
        var calls = 0
        cache.measureText = TextMeasurer { text ->
            calls++
            text.length * 6f
        }
        val map = DisplayMap()
        cache.update(map, 640, 300, 2f, 10f, 3f, AnalysisMode.FFT, 440f)
        val fftCalls = calls
        cache.update(map, 640, 300, 2f, 10f, 3f, AnalysisMode.FFT, 440f)
        assertEquals(fftCalls, calls)

        cache.update(map, 640, 300, 2f, 10f, 3f, AnalysisMode.THIRD_OCTAVE, 440f)
        assertTrue(calls > fftCalls)
        val thirdOctaveCalls = calls
        assertEquals(31, cache.verticalXs.size)

        cache.update(map, 640, 300, 2f, 10f, 3f, AnalysisMode.CQT, 440f)
        assertTrue(calls > thirdOctaveCalls)
        val cqtCalls = calls
        val firstAt440 = cache.verticalXs.first()

        cache.update(map, 640, 300, 2f, 10f, 3f, AnalysisMode.CQT, 442f)
        assertTrue(calls > cqtCalls)
        val firstAt442 = cache.verticalXs.first()
        assertTrue(firstAt442 > firstAt440)
        assertEquals(
            map.frequencyToX(cFrequency(1, 442f)).coerceIn(0f, 1f) * 640f,
            firstAt442,
            1e-3f,
        )
    }

    private fun cFrequency(octave: Int, a4ReferenceHz: Float): Float =
        (a4ReferenceHz * 2.0.pow((12.0 * (octave + 1) - 69.0) / 12.0)).toFloat()

    private fun assertNoOverlap(cache: SpectrumGridCache, density: Float) {
        var lastRight = Float.NEGATIVE_INFINITY
        val minGap = 8f * density
        for (i in cache.axisLabelTexts.indices) {
            if (cache.axisLabelTexts[i].isEmpty()) continue
            val left = cache.axisLabelXs[i]
            // Both rows start at the same left edge; the wider row determines
            // the right edge for collision avoidance.
            val width = maxOf(
                cache.axisLabelWidths[i],
                cache.axisSubLabelWidths.getOrElse(i) { 0f },
            )
            val right = left + width
            assertTrue(
                "label ${cache.axisLabelTexts[i]}/${cache.axisSubLabelTexts.getOrNull(i)} " +
                    "at $left overlaps previous right $lastRight",
                left >= lastRight + minGap,
            )
            lastRight = right
        }
    }
}
