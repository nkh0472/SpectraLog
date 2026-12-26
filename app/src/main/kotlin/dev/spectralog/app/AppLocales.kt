package dev.spectralog.app

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Applies the in-app display-language choice (or the system default) to every
 * context without AppCompat, on API 26+.
 *
 * Source of truth:
 *  - Android 13+ (API 33): the platform per-app locale ([LocaleManager]). The
 *    system per-app language picker (enabled by `generateLocaleConfig`) and
 *    this app's Settings dropdown edit the same value, so they never fight.
 *  - API 26-32: our own preference, applied with [wrap].
 */
object AppLocales {
    /**
     * Effective persisted language code for [context]; [AppLanguages.SYSTEM_CODE]
     * (empty) means "follow the system language".
     */
    fun effectiveCode(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val platform = runCatching {
                val manager = context.getSystemService(LocaleManager::class.java)
                    ?: return@runCatching null
                val locales = manager.applicationLocales
                if (locales.isEmpty) {
                    AppLanguages.SYSTEM_CODE
                } else {
                    AppLanguages.fromCode(locales[0]?.toLanguageTag())?.code
                        ?: AppLanguages.SYSTEM_CODE
                }
            }.getOrNull()
            if (platform != null) return platform
        }
        return AppLanguages.fromCode(AppPrefs.storedLanguageCode(context))?.code
            ?: AppLanguages.SYSTEM_CODE
    }

    /**
     * Persists the selection and, on Android 13+, updates the platform per-app
     * locale (which also recreates running activities). Callers on older APIs
     * must recreate their activity themselves to pick up the new resources.
     */
    fun setLanguage(context: Context, language: AppLanguage?) {
        AppPrefs.storeLanguageCode(context, AppLanguages.codeFor(language))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val manager = context.getSystemService(LocaleManager::class.java)
                    ?: return@runCatching
                manager.applicationLocales = if (language == null) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.tag)
                }
            }
        }
    }

    /**
     * Returns [base] with [code] (by default the effective choice for it)
     * applied to its resources, and updates the process default locale so
     * locale-sensitive formatting follows the selected language too.
     */
    fun wrap(base: Context, code: String = effectiveCode(base)): Context {
        val locale = AppLanguages.localeFor(code)
        if (locale == null) {
            Locale.setDefault(systemLocale())
            return base
        }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    /** Device display language, used when following the system default. */
    fun systemLocale(): Locale {
        val locales = Resources.getSystem().configuration.locales
        return if (locales.isEmpty) Locale.getDefault() else locales[0]
    }
}
