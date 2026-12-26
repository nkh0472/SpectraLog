package dev.spectralog.app

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageTest {
    @Test
    fun optionsListTenExplicitLanguagesInDropdownOrder() {
        assertEquals(
            listOf("en", "de", "es", "fr", "ja", "ko", "pt-BR", "ru", "zh-CN", "zh-TW"),
            AppLanguages.options.map { it.code },
        )
        assertEquals(AppLanguage.entries.size, AppLanguages.options.toSet().size)
        for (language in AppLanguages.options) {
            assertTrue("empty endonym for ${language.code}", language.endonym.isNotBlank())
            val locale = Locale.forLanguageTag(language.tag)
            assertTrue("invalid tag ${language.tag}", locale.language.isNotEmpty())
        }
        assertEquals("简体中文", AppLanguage.CHINESE_SIMPLIFIED.endonym)
        assertEquals("繁體中文", AppLanguage.CHINESE_TRADITIONAL.endonym)
        assertEquals("Português (Brasil)", AppLanguage.PORTUGUESE_BRAZIL.endonym)
    }

    @Test
    fun persistedCodeMapsToTagAndLocale() {
        for (language in AppLanguages.options) {
            assertEquals(language, AppLanguages.fromCode(language.code))
            assertEquals(language.tag, AppLanguages.tagFor(language.code))
            val locale = AppLanguages.localeFor(language.code)
            assertNotNull("no locale for ${language.code}", locale)
            assertEquals(Locale.forLanguageTag(language.tag), locale)
        }
        assertEquals("zh", AppLanguages.localeFor("zh-CN")!!.language)
        assertEquals("CN", AppLanguages.localeFor("zh-CN")!!.country)
        assertEquals("zh", AppLanguages.localeFor("zh-TW")!!.language)
        assertEquals("TW", AppLanguages.localeFor("zh-TW")!!.country)
        assertEquals("pt", AppLanguages.localeFor("pt-BR")!!.language)
        assertEquals("BR", AppLanguages.localeFor("pt-BR")!!.country)
        assertEquals("ja", AppLanguages.localeFor("ja")!!.language)
    }

    @Test
    fun emptyOrUnknownCodeFallsBackToSystemDefault() {
        for (code in listOf(null, "", "   ", "xx", "xx-YY", "tlh", "pt-PT", "zh-HK", "zz-ZZ")) {
            assertNull("expected system default for '$code'", AppLanguages.fromCode(code))
            assertNull("expected no tag for '$code'", AppLanguages.tagFor(code))
            assertNull("expected no locale for '$code'", AppLanguages.localeFor(code))
        }
        assertEquals(AppLanguages.SYSTEM_CODE, AppLanguages.codeFor(null))
    }

    @Test
    fun acceptsUnderscoresCaseAndScriptOrRegionVariants() {
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguages.fromCode("zh_CN"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguages.fromCode("ZH-cn"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguages.fromCode("zh-Hans-CN"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguages.fromCode("zh_TW"))
        assertEquals(AppLanguage.PORTUGUESE_BRAZIL, AppLanguages.fromCode("pt_br"))
        assertEquals(AppLanguage.ENGLISH, AppLanguages.fromCode("en-US"))
        assertEquals(AppLanguage.FRENCH, AppLanguages.fromCode("fr-CA"))
    }

    @Test
    fun selectionIndexStartsAtSystemDefaultAndRoundTrips() {
        assertEquals(0, AppLanguages.selectionIndex(null))
        assertEquals(0, AppLanguages.selectionIndex(""))
        assertEquals(0, AppLanguages.selectionIndex("unknown"))
        assertEquals(AppLanguages.SYSTEM_CODE, AppLanguages.codeAtSelection(0))
        assertEquals(AppLanguages.SYSTEM_CODE, AppLanguages.codeAtSelection(-1))
        assertEquals(
            AppLanguages.SYSTEM_CODE,
            AppLanguages.codeAtSelection(AppLanguages.options.size + 1),
        )
        for (language in AppLanguages.options) {
            val index = AppLanguages.selectionIndex(language.code)
            assertTrue(index in 1..AppLanguages.options.size)
            assertEquals(language.code, AppLanguages.codeAtSelection(index))
            assertEquals(language, AppLanguages.fromCode(AppLanguages.codeAtSelection(index)))
        }
        assertEquals(AppLanguages.options.size - 1, AppLanguages.selectionIndex("zh-CN"))
        assertEquals(AppLanguages.options.size, AppLanguages.selectionIndex("zh-TW"))
    }
}
