package dev.spectralog.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Remembers the language an activity was created with and whether it has gone
 * stale, so a screen never keeps showing the previous language after the
 * selection changed while it was in the background.
 */
class LocaleBinding {
    private var boundCode: String = AppLanguages.SYSTEM_CODE

    /** Resolves and applies the effective language for an activity's base context. */
    fun attach(base: Context): Context {
        boundCode = AppLocales.effectiveCode(base)
        return AppLocales.wrap(base, boundCode)
    }

    /** True when the effective language no longer matches the bound one. */
    fun isStale(context: Context): Boolean = boundCode != AppLocales.effectiveCode(context)
}

/**
 * Remembers the theme choice and device night mode an activity was created
 * with, so the screen can recreate when its effective appearance changed:
 * either the stored theme selection changed, or the theme follows the system
 * and the system dark-mode setting flipped. Forced themes ignore system
 * changes because their resources are pinned to day or night.
 */
class ThemeBinding {
    private var boundMode: AppTheme = AppTheme.SYSTEM
    private var boundSystemNight: Boolean = false

    /** Resolves and applies the chosen theme onto the activity's base context. */
    fun attach(base: Context): Context {
        boundMode = AppPrefs.storedAppTheme(base)
        boundSystemNight = UiTheme.systemNight()
        return UiTheme.wrap(base)
    }

    /** True when the stored theme or the followed system night mode changed. */
    fun isStale(context: Context): Boolean {
        val mode = AppPrefs.storedAppTheme(context)
        if (mode != boundMode) return true
        return mode == AppTheme.SYSTEM && boundSystemNight != UiTheme.systemNight()
    }
}

/**
 * Locale + theme binding shared by [LocalizedActivity] and
 * [LocalizedComponentActivity].
 */
class AppearanceBinding {
    private val localeBinding = LocaleBinding()
    private val themeBinding = ThemeBinding()

    /** Applies the effective language and theme to an activity base context. */
    fun attach(base: Context): Context = themeBinding.attach(localeBinding.attach(base))

    /** True when the language, theme choice or followed system theme changed. */
    fun isStale(context: Context): Boolean =
        localeBinding.isStale(context) || themeBinding.isStale(context)

    /** True when the theme appearance changed (used on configuration changes). */
    fun isThemeStale(context: Context): Boolean = themeBinding.isStale(context)
}

/**
 * Base [Activity] that applies the in-app language and theme in
 * [attachBaseContext]. Subclasses call [recreateIfAppearanceStale] right after
 * `super.onResume()` and return when it reports true.
 */
abstract class LocalizedActivity : Activity() {
    private val appearance = AppearanceBinding()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(appearance.attach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        UiTheme.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
    }

    /**
     * Activities that declare `uiMode` in `configChanges` (MainActivity) are
     * not relaunched by the system on dark-mode changes, so recreate here when
     * the followed system theme flipped.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (appearance.isThemeStale(this)) recreate()
    }

    /** Recreates once if the language or theme appearance changed; returns true when it did. */
    protected fun recreateIfAppearanceStale(): Boolean {
        if (!appearance.isStale(this)) return false
        recreate()
        return true
    }
}

/**
 * [ComponentActivity] counterpart of [LocalizedActivity] for MainActivity,
 * which needs `androidx.activity` (viewModels) without AppCompat.
 */
abstract class LocalizedComponentActivity : ComponentActivity() {
    private val appearance = AppearanceBinding()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(appearance.attach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        UiTheme.applyActivityTheme(this)
        super.onCreate(savedInstanceState)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (appearance.isThemeStale(this)) recreate()
    }

    /** Recreates once if the language or theme appearance changed; returns true when it did. */
    protected fun recreateIfAppearanceStale(): Boolean {
        if (!appearance.isStale(this)) return false
        recreate()
        return true
    }
}
