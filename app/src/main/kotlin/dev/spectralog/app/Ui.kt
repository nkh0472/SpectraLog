package dev.spectralog.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import dev.spectralog.R

/**
 * Theme helpers. Colors live in the light and night resource sets; the user's
 * theme choice ([AppTheme]) is applied by wrapping contexts with a forced
 * day/night resource configuration and, for [AppTheme.BLACK], mapping the main
 * background/surface colors to pure black / near-black.
 */
object UiTheme {
    /** Device dark-mode setting, independent of any per-context override. */
    fun systemNight(): Boolean {
        val uiMode = Resources.getSystem().configuration.uiMode
        return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** Resolves the persisted theme choice against the device dark-mode setting. */
    fun resolved(context: Context): ResolvedTheme =
        ThemeResolution.resolve(AppPrefs.storedAppTheme(context), systemNight())

    fun isNight(context: Context): Boolean = ThemeResolution.isNight(resolved(context))

    /**
     * Resolves a color resource for the active theme. [AppTheme.BLACK] replaces
     * the main background/surface resources with pure black / near-black; all
     * other colors keep their night values because the context is forced night.
     */
    fun color(context: Context, colorRes: Int): Int {
        val mapped = if (AppPrefs.storedAppTheme(context) == AppTheme.BLACK) {
            BlackThemeColors.map(colorRes)
        } else {
            null
        }
        return context.getColor(mapped ?: colorRes)
    }

    /**
     * Returns [base] with the chosen theme forced onto its resource
     * configuration. [AppTheme.SYSTEM] leaves [base] untouched so resources
     * keep following the device setting.
     */
    fun wrap(base: Context): Context {
        val forced = ThemeResolution.forcedNight(AppPrefs.storedAppTheme(base)) ?: return base
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (forced) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        return base.createConfigurationContext(config)
    }

    /**
     * Applies the window theme before `super.onCreate`. Only the pure-black
     * theme needs a distinct style; light, night and system are already covered
     * by the day/night resource qualifiers.
     */
    fun applyActivityTheme(activity: Activity) {
        val style = if (resolved(activity) == ResolvedTheme.BLACK) {
            R.style.Theme_SpectraLog_Black
        } else {
            R.style.Theme_SpectraLog
        }
        activity.setTheme(style)
    }

    /**
     * Draws edge-to-edge on Android 11+, pads the root by the system bars and
     * flips status/navigation icon brightness for light or dark themes.
     */
    fun applySystemBars(activity: Activity, root: View) {
        val window = activity.window
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                )
                view.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val appearance = if (isNight(activity)) 0 else mask
            window.insetsController?.setSystemBarsAppearance(appearance, mask)
        } else {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            if (!isNight(activity) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    @Suppress("DEPRECATION")
                    flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            } else if (isNight(activity)) {
                @Suppress("DEPRECATION")
                flags = flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    @Suppress("DEPRECATION")
                    flags = flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                }
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }
}
