package dev.spectralog.app

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import android.os.Looper
import android.util.Log

/**
 * Optional Android 17 QPR2 memory-budget integration.
 *
 * The release manifest declares foreground/perceptible/background budgets.
 * Android only supplies the manager when the platform feature flag is on, so
 * every access is best-effort. The API 37.2 classes are isolated in [Api37]
 * so older releases never resolve them.
 */
object MemoryBudgetCompat {
    private const val TAG = "SpectraLogBudget"

    fun installIfSupported(application: Application) {
        if (Build.VERSION.SDK_INT < 36) return
        // Lint tracks SDK_INT but not SDK_INT_FULL here; the inner object is
        // only entered after this API 37.2 check.
        if (Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.CINNAMON_BUN_2) return
        Api37.install(application)
    }

    @SuppressLint("NewApi")
    private object Api37 {
        @Suppress("DEPRECATION")
        private val listener = android.app.MemoryBudgetManager.OnOverBudgetListener {
            // Do not touch the cache on the main thread; the listener can be
            // delivered while the UI is already doing memory-sensitive work.
            Thread(
                { ReplayCache.trim(applicationContext, limit = 1, cleanupTemps = true) },
                "memory-budget-trim",
            ).start()
        }

        private lateinit var applicationContext: Application

        fun install(application: Application) {
            applicationContext = application
            try {
                val manager = application.getSystemService(
                    android.app.MemoryBudgetManager::class.java,
                )
                if (manager == null) {
                    Log.i(TAG, "Memory budget manager unavailable")
                    return
                }
                manager.registerPackageOverBudgetListener(Looper.getMainLooper(), listener)
                val budget = runCatching { manager.packageBudgetBytes }.getOrDefault(-1L)
                val usage = runCatching { manager.packageCurrentUsageBytes }.getOrDefault(-1L)
                Log.i(TAG, "Memory budget registered: budget=$budget usage=$usage")
            } catch (e: RuntimeException) {
                Log.w(TAG, "Memory budget listener unavailable", e)
            } catch (e: LinkageError) {
                Log.w(TAG, "Memory budget API unavailable", e)
            }
        }
    }
}
