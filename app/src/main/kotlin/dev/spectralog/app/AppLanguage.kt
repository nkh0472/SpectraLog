package dev.spectralog.app

import java.util.Locale

/**
 * In-app display languages, in dropdown order. [code] is the value persisted in
 * SharedPreferences (a BCP-47 tag), [tag] is what is handed to Android and
 * [endonym] is the language's own name so it can be recognized regardless of
 * the current UI language.
 *
 * Kept free of Android types so the mapping is unit-testable on the JVM.
 */
enum class AppLanguage(val code: String, val tag: String, val endonym: String) {
    ENGLISH("en", "en", "English"),
    GERMAN("de", "de", "Deutsch"),
    SPANISH("es", "es", "Español"),
    FRENCH("fr", "fr", "Français"),
    JAPANESE("ja", "ja", "日本語"),
    KOREAN("ko", "ko", "한국어"),
    PORTUGUESE_BRAZIL("pt-BR", "pt-BR", "Português (Brasil)"),
    RUSSIAN("ru", "ru", "Русский"),
    CHINESE_SIMPLIFIED("zh-CN", "zh-CN", "简体中文"),
    CHINESE_TRADITIONAL("zh-TW", "zh-TW", "繁體中文"),
}

object AppLanguages {
    /** Persisted value meaning "follow the system language" (the default). */
    const val SYSTEM_CODE = ""

    /** Selectable explicit languages, in dropdown order. */
    val options: List<AppLanguage> = AppLanguage.entries

    /** [code] for an option, or [SYSTEM_CODE] for null (system default). */
    fun codeFor(language: AppLanguage?): String = language?.code.orEmpty()

    /**
     * Resolves a persisted code (or a platform locale tag) to a supported
     * language; returns null for empty or unknown values, which means "system
     * default". Accepts underscores and extra script subtags such as
     * `zh_CN` or `zh-Hans-CN`, and region variants of languages we ship
     * without a region qualification (e.g. `fr-CA` -> Français).
     */
    fun fromCode(code: String?): AppLanguage? {
        val raw = code?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val normalized = raw.replace('_', '-').lowercase(Locale.ROOT)
        options.firstOrNull {
            it.tag.lowercase(Locale.ROOT) == normalized || it.code.lowercase(Locale.ROOT) == normalized
        }?.let { return it }
        val locale = runCatching { Locale.forLanguageTag(normalized) }.getOrNull() ?: return null
        if (locale.language.isNullOrEmpty()) return null
        return options.firstOrNull { option ->
            val candidate = Locale.forLanguageTag(option.tag)
            candidate.language.equals(locale.language, ignoreCase = true) &&
                (candidate.country.isEmpty() || candidate.country.equals(locale.country, ignoreCase = true))
        }
    }

    /** BCP-47 tag to apply, or null when following the system language. */
    fun tagFor(code: String?): String? = fromCode(code)?.tag

    /** Locale to apply, or null when following the system language. */
    fun localeFor(code: String?): Locale? = fromCode(code)?.let { Locale.forLanguageTag(it.tag) }

    /** Dropdown row index: 0 is "System default", 1.. map to [options]. */
    fun selectionIndex(code: String?): Int {
        val language = fromCode(code) ?: return 0
        return options.indexOf(language) + 1
    }

    /** Persisted code for a dropdown row index; out-of-range rows mean system default. */
    fun codeAtSelection(index: Int): String =
        options.getOrNull(index - 1)?.code ?: SYSTEM_CODE
}
