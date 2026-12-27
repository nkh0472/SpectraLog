package dev.spectralog.app

import dev.spectralog.core.dsp.LoudnessMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LoudnessSessionTest {

    @Test
    fun emptySessionReportsNaNAndZeroSamples() {
        val session = LoudnessSession()
        val snapshot = session.snapshot()
        assertTrue(snapshot.integratedLufs.isNaN())
        assertTrue(snapshot.momentaryLufs.isNaN())
        assertTrue(snapshot.shortTermLufs.isNaN())
        assertTrue(snapshot.truePeakDb.isNaN())
        assertTrue(snapshot.rmsIntegratedDb.isNaN())
        assertEquals(0L, session.totalSamples)
    }

    @Test
    fun matchesDirectMeterForTheSamePcm() {
        val rate = 48000
        val meter = LoudnessMeter(rate)
        val session = LoudnessSession(rate)
        val block = ShortArray(480)
        val floats = FloatArray(480)
        var phase = 0.0
        val step = 2.0 * PI * 1000.0 / rate
        repeat(400) {
            for (i in block.indices) {
                val value = (sin(phase) * 16384.0).toInt().toShort()
                block[i] = value
                floats[i] = value / 32768f
                phase += step
            }
            session.addPcm16(block)
            meter.add(floats, floats.size)
        }
        val expected = meter.snapshot()
        val actual = session.snapshot()
        assertEquals(400L * 480, session.totalSamples)
        assertEquals(expected.integratedLufs, actual.integratedLufs, 0.001f)
        assertEquals(expected.momentaryLufs, actual.momentaryLufs, 0.001f)
        assertEquals(expected.shortTermLufs, actual.shortTermLufs, 0.001f)
        assertEquals(expected.rmsIntegratedDb, actual.rmsIntegratedDb, 0.001f)
        assertEquals(expected.rmsMomentaryDb, actual.rmsMomentaryDb, 0.001f)
        assertEquals(expected.truePeakDb, actual.truePeakDb, 0.001f)
        assertTrue(actual.integratedLufs.isFinite())
        assertTrue(actual.shortTermLufs.isFinite())
        assertTrue(actual.truePeakDb.isFinite())
    }

    @Test
    fun addPcm16ClampsAndIgnoresInvalidCounts() {
        val session = LoudnessSession()
        assertEquals(0, session.addPcm16(ShortArray(10), 0))
        assertEquals(0, session.addPcm16(ShortArray(10), -5))
        assertEquals(10, session.addPcm16(ShortArray(10), 100))
        assertEquals(10L, session.totalSamples)
    }

    @Test
    fun resetClearsHistory() {
        val session = LoudnessSession()
        session.addPcm16(ShortArray(4800) { 1000 })
        assertTrue(session.totalSamples > 0L)
        session.reset()
        assertEquals(0L, session.totalSamples)
        assertTrue(session.snapshot().truePeakDb.isNaN())
    }

    @Test
    fun concurrentWritersAndReadersKeepCountConsistent() {
        val session = LoudnessSession()
        val writer = Thread {
            repeat(100) { session.addPcm16(ShortArray(96) { 100 }) }
        }
        val reader = Thread {
            repeat(100) { session.snapshot() }
        }
        writer.start()
        reader.start()
        writer.join()
        reader.join()
        assertEquals(9600L, session.totalSamples)
    }
}
