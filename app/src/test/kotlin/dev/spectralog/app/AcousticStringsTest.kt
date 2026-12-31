package dev.spectralog.app

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the acoustic description strings used by
 * [AcousticMeasurementActivity.descriptionView].
 *
 * Regression: `descriptionView` used to call `getString(resId, *args)`
 * unconditionally, so a literal `%` in a translated description reached
 * `String.format` and crashed the screen with
 * `MissingFormatArgumentException` (THD screen, 1.7.5).
 */
class AcousticStringsTest {

    private val repoRoot: File by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "docs/USAGE.md").isFile && File(dir, "README.md").isFile) return@lazy dir
            dir = dir.parentFile
        }
        error("Could not locate the repository root from ${System.getProperty("user.dir")}")
    }

    private fun localeFiles(): List<File> {
        val resRoot = File(repoRoot, "app/src/main/res")
        val dirs = resRoot.listFiles { file -> file.isDirectory && file.name.startsWith("values") }
            ?.filter { File(it, "strings.xml").isFile }
            ?: emptyList()
        assertEquals(10, dirs.size)
        return dirs.sortedBy { it.name }.map { File(it, "strings.xml") }
    }

    private fun readString(xml: String, key: String): String {
        val match = Regex(
            "<string name=\"${Regex.escape(key)}\"[^>]*>(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml)
        assertTrue("$key missing", match != null)
        return match!!.groupValues[1]
    }

    /** Keys rendered by [AcousticMeasurementActivity.descriptionView] without format arguments. */
    private val plainDescriptions = listOf(
        "acoustic_rt60_description",
        "acoustic_rt60_note",
        "acoustic_room_description",
        "acoustic_room_excitation_note",
        "acoustic_room_chart_caption",
        "acoustic_thd_description",
        "acoustic_thd_unmeasurable_note",
        "acoustic_order_description",
        "acoustic_order_beta_note",
    )

    @Test
    fun plainDescriptionsStaySafeOnTheFormatterPathInAllLocales() {
        for (file in localeFiles()) {
            val locale = file.parentFile?.name ?: file.name
            val xml = file.readText(Charsets.UTF_8)
            assertFalse("$locale must use LF", xml.contains("\r\n"))
            for (key in plainDescriptions) {
                val raw = readString(xml, key)
                // What descriptionView shows when no arguments are passed.
                val shown = raw.replace("%%", "%")
                // Formatting the raw value with zero arguments is the crash path:
                // a bare '%' or a stray specifier throws MissingFormatArgumentException.
                val formatted = try {
                    String.format(Locale.US, raw)
                } catch (exception: Exception) {
                    throw AssertionError(
                        "$locale $key crashes when formatted with no arguments: ${exception.message}",
                    )
                }
                assertEquals("$locale $key plain and formatted text differ", formatted, shown)
                assertFalse("$locale $key still renders %%", shown.contains("%%"))
            }
        }
    }

    @Test
    fun formattedDescriptionReplacesItsPlaceholder() {
        for (file in localeFiles()) {
            val locale = file.parentFile?.name ?: file.name
            val raw = readString(file.readText(Charsets.UTF_8), "acoustic_rt60_low_confidence_note")
            val formatted = String.format(Locale.US, raw, "0.50")
            assertTrue("$locale missing the R² threshold", formatted.contains("0.50"))
            assertFalse("$locale kept the placeholder", formatted.contains("%1\$s"))
        }
    }

    @Test
    fun thdDescriptionEscapesItsLiteralPercentInEveryLocale() {
        for (file in localeFiles()) {
            val locale = file.parentFile?.name ?: file.name
            val raw = readString(file.readText(Charsets.UTF_8), "acoustic_thd_description")
            // The only '%' characters allowed are the escaped pair; locales that
            // spell out "percentage" contain none.
            val stripped = raw.replace("%%", "")
            assertFalse("$locale has an unescaped percent sign", stripped.contains('%'))
        }
    }
}
