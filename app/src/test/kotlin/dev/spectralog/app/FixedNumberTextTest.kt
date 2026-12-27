package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class FixedNumberTextTest {
    private fun fast(value: Float, decimals: Int): String {
        val sb = StringBuilder()
        FixedNumberText.append(sb, value, decimals)
        return sb.toString()
    }

    private fun reference(value: Float, decimals: Int): String =
        String.format(Locale.US, "%.${decimals}f", value)

    @Test
    fun matchesJavaFormatterForBoundaryAndHalfwayValues() {
        val values = floatArrayOf(
            0f, -0f, 0.125f, -0.125f, 0.135f, 0.25f, 0.5f, 0.05f, -0.04f, -0.05f,
            2.675f, 1.005f, 999.5f, 999.99f, 1000f, -12.3f, -100f, 440f, 1234.5678f,
            -1.5f, 1.5f, 1e-8f, -1e-8f, Float.MAX_VALUE, -Float.MAX_VALUE,
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
        )
        for (value in values) {
            for (decimals in 0..3) {
                assertEquals(
                    "value=$value decimals=$decimals",
                    reference(value, decimals),
                    fast(value, decimals),
                )
            }
        }
    }

    @Test
    fun matchesJavaFormatterForRandomFiniteValues() {
        val random = Random(20261228)
        repeat(5000) { index ->
            val value = when (index % 3) {
                0 -> random.nextFloat() * 2000f - 1000f
                1 -> (random.nextFloat() * 2f - 1f) * 0.2f
                else -> random.nextDouble(-200.0, 200.0).toFloat()
            }
            for (decimals in 1..2) {
                assertEquals(
                    "value=$value decimals=$decimals",
                    reference(value, decimals),
                    fast(value, decimals),
                )
            }
        }
    }
}
