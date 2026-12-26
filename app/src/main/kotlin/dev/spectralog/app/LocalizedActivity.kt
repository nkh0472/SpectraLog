package dev.spectralog.app

import android.app.Activity
import android.content.Context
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
 * Base [Activity] that applies the in-app language in [attachBaseContext].
 * Subclasses call [recreateIfLocaleStale] right after `super.onResume()` and
 * return when it reports true.
 */
abstract class LocalizedActivity : Activity() {
    private val localeBinding = LocaleBinding()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(localeBinding.attach(newBase))
    }

    /** Recreates once if the display language changed; returns true when it did. */
    protected fun recreateIfLocaleStale(): Boolean {
        if (!localeBinding.isStale(this)) return false
        recreate()
        return true
    }
}

/**
 * [ComponentActivity] counterpart of [LocalizedActivity] for MainActivity,
 * which needs `androidx.activity` (viewModels) without AppCompat.
 */
abstract class LocalizedComponentActivity : ComponentActivity() {
    private val localeBinding = LocaleBinding()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(localeBinding.attach(newBase))
    }

    /** Recreates once if the display language changed; returns true when it did. */
    protected fun recreateIfLocaleStale(): Boolean {
        if (!localeBinding.isStale(this)) return false
        recreate()
        return true
    }
}
