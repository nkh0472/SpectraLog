package dev.spectralog.app

import dev.spectralog.R

/**
 * User-selectable app theme. [SYSTEM] follows the device dark-mode setting;
 * [BLACK] is a dark theme whose main background is pure black (#000000).
 */
enum class AppTheme(val code: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    BLACK("black"),
}

/** Concrete theme after resolving [AppTheme.SYSTEM] against the system night mode. */
enum class ResolvedTheme { LIGHT, DARK, BLACK }

/** Pure theme-resolution rules shared by the UI and the JVM unit tests. */
object ThemeResolution {
    fun resolve(theme: AppTheme, systemNight: Boolean): ResolvedTheme = when (theme) {
        AppTheme.SYSTEM -> if (systemNight) ResolvedTheme.DARK else ResolvedTheme.LIGHT
        AppTheme.LIGHT -> ResolvedTheme.LIGHT
        AppTheme.DARK -> ResolvedTheme.DARK
        AppTheme.BLACK -> ResolvedTheme.BLACK
    }

    fun isNight(resolved: ResolvedTheme): Boolean = resolved != ResolvedTheme.LIGHT

    /**
     * Night-mode value forced on resource configuration: null means the theme
     * follows the system, otherwise resources resolve as day (false) or night
     * (true) regardless of the device setting.
     */
    fun forcedNight(theme: AppTheme): Boolean? = when (theme) {
        AppTheme.SYSTEM -> null
        AppTheme.LIGHT -> false
        AppTheme.DARK, AppTheme.BLACK -> true
    }

    /** Decodes a persisted theme code; blank, unknown or malformed values follow the system. */
    fun decode(code: String?): AppTheme =
        AppTheme.entries.firstOrNull { it.code == code?.trim()?.lowercase() } ?: AppTheme.SYSTEM

    fun encode(theme: AppTheme): String = theme.code
}

/**
 * Color-resource overrides for [AppTheme.BLACK]. Unmapped colors keep their
 * night values, so the whole UI stays dark while the main background and
 * surfaces become pure black / near-black. Pure int-resource mapping so it can
 * be unit tested without Android resources.
 */
object BlackThemeColors {
    /** Replacement resource for [colorRes] under the black theme, or null to keep the night color. */
    fun map(colorRes: Int): Int? = when (colorRes) {
        R.color.bg -> R.color.black_bg
        R.color.panel -> R.color.black_panel
        R.color.waterfall_bg -> R.color.black_bg
        R.color.button_bg -> R.color.black_button_bg
        R.color.button_stroke -> R.color.black_button_stroke
        R.color.divider -> R.color.black_divider
        else -> null
    }
}
