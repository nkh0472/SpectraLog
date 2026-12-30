package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM coverage for the acoustic result formatting helpers. */
class AcousticReadoutTest {

    @Test
    fun unavailableAndNonFiniteValuesRenderAsPlaceholder() {
        assertEquals("—", AcousticReadout.PLACEHOLDER)
        assertEquals("—", AcousticReadout.seconds(null))
        assertEquals("—", AcousticReadout.db(Float.NaN))
        assertEquals("—", AcousticReadout.percent(Float.POSITIVE_INFINITY))
        assertEquals("—", AcousticReadout.rpm(null))
        assertEquals("—", AcousticReadout.rSquared(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun numbersUseUsDecimalPointAndRequestedPrecision() {
        assertEquals("1.50", AcousticReadout.seconds(1.5f))
        assertEquals("0.0", AcousticReadout.seconds(0.004f, 1))
        assertEquals("125.0", AcousticReadout.hz(125f))
        assertEquals("-38.2", AcousticReadout.db(-38.24f))
        assertEquals("1.23", AcousticReadout.percent(1.234f))
        assertEquals("0.5000", AcousticReadout.amplitude(0.5f))
        assertEquals("0.99", AcousticReadout.rSquared(0.987f))
        assertEquals("1200", AcousticReadout.rpm(1200.4f))
    }

    @Test
    fun bandLabelDropsDecimalOnlyForWholeCenters() {
        assertEquals("125 Hz", AcousticReadout.bandLabel(125f))
        assertEquals("4000 Hz", AcousticReadout.bandLabel(4000f))
        assertEquals("125.5 Hz", AcousticReadout.bandLabel(125.5f))
    }

    @Test
    fun orderLabelUsesIntegersForWholeOrdersAndPlaceholderOtherwise() {
        assertEquals("—", AcousticReadout.order(null))
        assertEquals("—", AcousticReadout.order(Float.NaN))
        assertEquals("1", AcousticReadout.order(1f))
        assertEquals("20", AcousticReadout.order(20f))
        assertEquals("2.50", AcousticReadout.order(2.5f))
    }

    @Test
    fun thdPairShowsPercentAndOptionalDb() {
        assertEquals("—", AcousticReadout.thdPercentWithDb(null, -30f))
        assertEquals("—", AcousticReadout.thdPercentWithDb(Float.NaN, Float.NaN))
        assertEquals("1.23 %", AcousticReadout.thdPercentWithDb(1.234f, null))
        assertEquals("1.23 %", AcousticReadout.thdPercentWithDb(1.234f, Float.NaN))
        assertEquals("1.23 % (-38.2 dB)", AcousticReadout.thdPercentWithDb(1.234f, -38.24f))
    }
}
