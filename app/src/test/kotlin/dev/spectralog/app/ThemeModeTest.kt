package dev.spectralog.app

import dev.spectralog.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {
    @Test
    fun themeCodesRoundTripThroughThePersistenceCodec() {
        for (theme in AppTheme.entries) {
            val encoded = ThemeResolution.encode(theme)
            assertEquals(theme, ThemeResolution.decode(encoded))
            assertEquals(theme.code, encoded)
        }
        assertEquals(AppTheme.SYSTEM, ThemeResolution.decode(null))
        assertEquals(AppTheme.SYSTEM, ThemeResolution.decode(""))
        assertEquals(AppTheme.SYSTEM, ThemeResolution.decode("   "))
        assertEquals(AppTheme.SYSTEM, ThemeResolution.decode("unknown-theme"))
        assertEquals(AppTheme.BLACK, ThemeResolution.decode("  BLACK "))
        assertEquals(AppTheme.DARK, ThemeResolution.decode("Dark"))
    }

    @Test
    fun selectedThemeOverridesSystemNightExceptWhenFollowingSystem() {
        for (systemNight in listOf(false, true)) {
            assertEquals(
                if (systemNight) ResolvedTheme.DARK else ResolvedTheme.LIGHT,
                ThemeResolution.resolve(AppTheme.SYSTEM, systemNight),
            )
            assertEquals(ResolvedTheme.LIGHT, ThemeResolution.resolve(AppTheme.LIGHT, systemNight))
            assertEquals(ResolvedTheme.DARK, ThemeResolution.resolve(AppTheme.DARK, systemNight))
            assertEquals(ResolvedTheme.BLACK, ThemeResolution.resolve(AppTheme.BLACK, systemNight))
        }
    }

    @Test
    fun forcedNightOnlyAppliesToFixedThemes() {
        assertNull(ThemeResolution.forcedNight(AppTheme.SYSTEM))
        assertEquals(false, ThemeResolution.forcedNight(AppTheme.LIGHT))
        assertEquals(true, ThemeResolution.forcedNight(AppTheme.DARK))
        assertEquals(true, ThemeResolution.forcedNight(AppTheme.BLACK))
    }

    @Test
    fun nightAppearanceCoversDarkAndBlackThemes() {
        assertFalse(ThemeResolution.isNight(ResolvedTheme.LIGHT))
        assertTrue(ThemeResolution.isNight(ResolvedTheme.DARK))
        assertTrue(ThemeResolution.isNight(ResolvedTheme.BLACK))
    }

    @Test
    fun blackThemeMapsMainBackgroundAndSurfacesToPureBlackColors() {
        assertEquals(R.color.black_bg, BlackThemeColors.map(R.color.bg))
        assertEquals(R.color.black_bg, BlackThemeColors.map(R.color.waterfall_bg))
        assertEquals(R.color.black_panel, BlackThemeColors.map(R.color.panel))
        assertEquals(R.color.black_button_bg, BlackThemeColors.map(R.color.button_bg))
        assertEquals(R.color.black_button_stroke, BlackThemeColors.map(R.color.button_stroke))
        assertEquals(R.color.black_divider, BlackThemeColors.map(R.color.divider))
    }

    @Test
    fun blackThemeKeepsNightColorsForTextAccentAndPlots() {
        val kept = listOf(
            R.color.text_primary,
            R.color.text_secondary,
            R.color.accent,
            R.color.grid,
            R.color.label,
            R.color.trace,
            R.color.max_hold,
            R.color.peak,
            R.color.inspect,
            R.color.harmonic,
            R.color.baseline,
            R.color.waterfall_axis,
        )
        for (res in kept) {
            assertNull("${resourcesName(res)} should keep its night color", BlackThemeColors.map(res))
        }
    }

    @Test
    fun blackThemeResourcesAreDistinctFromTheirOriginals() {
        val mappedSources = listOf(
            R.color.bg,
            R.color.panel,
            R.color.waterfall_bg,
            R.color.button_bg,
            R.color.button_stroke,
            R.color.divider,
        )
        val targets = mappedSources.mapNotNull { BlackThemeColors.map(it) }.toSet()
        for (source in mappedSources) {
            val target = BlackThemeColors.map(source)
            assertTrue("mapped target must exist for $source", target != null)
            assertTrue("mapping must not point at itself", target != source)
        }
        assertEquals(5, targets.size)
    }

    private fun resourcesName(res: Int): String = "color/0x${Integer.toHexString(res)}"
}
