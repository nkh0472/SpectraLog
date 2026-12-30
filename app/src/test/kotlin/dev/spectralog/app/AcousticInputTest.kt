package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JVM coverage for the acoustic input validation rules. */
class AcousticInputTest {

    @Test
    fun fundamentalAcceptsIntegerAndDecimalText() {
        assertEquals(FundamentalCheck.Ok(1000f), AcousticInput.parseFundamental("1000"))
        assertEquals(FundamentalCheck.Ok(1000f), AcousticInput.parseFundamental(" 1000 "))
        assertEquals(FundamentalCheck.Ok(125.5f), AcousticInput.parseFundamental("125,5"))
        assertEquals(FundamentalCheck.Ok(20f), AcousticInput.parseFundamental("20"))
        assertEquals(FundamentalCheck.Ok(20000f), AcousticInput.parseFundamental("20000"))
    }

    @Test
    fun fundamentalRejectsEmptyAndNonNumericText() {
        assertEquals(FundamentalCheck.Empty, AcousticInput.parseFundamental(""))
        assertEquals(FundamentalCheck.Empty, AcousticInput.parseFundamental("   "))
        assertEquals(FundamentalCheck.NotANumber, AcousticInput.parseFundamental("abc"))
        assertEquals(FundamentalCheck.NotANumber, AcousticInput.parseFundamental("NaN"))
        assertEquals(FundamentalCheck.NotANumber, AcousticInput.parseFundamental("Infinity"))
    }

    @Test
    fun fundamentalRangeIsTwentyToTwentyThousand() {
        assertEquals(
            FundamentalCheck.OutOfRange(20f, 20000f),
            AcousticInput.parseFundamental("19.9"),
        )
        assertEquals(
            FundamentalCheck.OutOfRange(20f, 20000f),
            AcousticInput.parseFundamental("20001"),
        )
        assertEquals(
            FundamentalCheck.OutOfRange(20f, 20000f),
            AcousticInput.parseFundamental("-100"),
        )
    }

    @Test
    fun fundamentalBoundsAreInclusiveAndTheLimitIsRejected() {
        assertEquals(FundamentalCheck.Ok(19999f), AcousticInput.parseFundamental("19999"))
        assertEquals(FundamentalCheck.Ok(20000f), AcousticInput.parseFundamental("20000"))
        assertEquals(
            FundamentalCheck.OutOfRange(20f, 20000f),
            AcousticInput.parseFundamental("20000.1"),
        )
        assertEquals(
            FundamentalCheck.OutOfRange(20f, 20000f),
            AcousticInput.parseFundamental("10"),
        )
    }

    @Test
    fun rpmAcceptsThirtyToSixtyThousand() {
        assertEquals(30f, AcousticInput.parseRpm("30"))
        assertEquals(1200.5f, AcousticInput.parseRpm("1200,5"))
        assertEquals(60000f, AcousticInput.parseRpm("60000"))
    }

    @Test
    fun rpmRejectsOutOfRangeAndInvalidText() {
        assertNull(AcousticInput.parseRpm("29.9"))
        assertNull(AcousticInput.parseRpm("60001"))
        assertNull(AcousticInput.parseRpm(""))
        assertNull(AcousticInput.parseRpm("abc"))
        assertNull(AcousticInput.parseRpm("NaN"))
        assertNull(AcousticInput.parseRpm("-120"))
    }

    @Test
    fun engineOrderAcceptsWholeNumbersOneToThirtyTwo() {
        assertEquals(1, AcousticInput.parseEngineOrder("1"))
        assertEquals(2, AcousticInput.parseEngineOrder(" 2 "))
        assertEquals(4, AcousticInput.parseEngineOrder("4"))
        assertEquals(32, AcousticInput.parseEngineOrder("32"))
    }

    @Test
    fun engineOrderRejectsZeroFractionsAndText() {
        assertNull(AcousticInput.parseEngineOrder("0"))
        assertNull(AcousticInput.parseEngineOrder("33"))
        assertNull(AcousticInput.parseEngineOrder("-1"))
        assertNull(AcousticInput.parseEngineOrder("1.5"))
        assertNull(AcousticInput.parseEngineOrder(""))
        assertNull(AcousticInput.parseEngineOrder("two"))
    }
}
