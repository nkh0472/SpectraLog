package dev.spectralog.app

import android.app.Application
import android.content.Context
import dev.spectralog.BuildConfig

/**
 * Process-wide initialization. Debug builds keep a higher memory profile and
 * intentionally do not register the release memory-budget constraint.
 */
class SpectraLogApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(UiTheme.wrap(AppLocales.wrap(base)))
    }

    override fun onCreate() {
        super.onCreate()
        if (!BuildConfig.DEBUG) {
            MemoryBudgetCompat.installIfSupported(this)
        }
    }
}
