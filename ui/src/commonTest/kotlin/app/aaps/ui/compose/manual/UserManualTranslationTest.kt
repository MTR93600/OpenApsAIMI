package app.aaps.ui.compose.manual

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.ui.UiStrings
import app.aaps.ui.UiStringsValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The manual is translated by hand into French and Spanish (`values-fr-rFR/manual_strings.xml` and
 * `values-es-rES/manual_strings.xml`), because AIMI texts do not reach Crowdin. When the English manual
 * gets a new section or a changed text, these files must follow. This test fails when one of them
 * misses a manual string, so a French or Spanish reader never gets a section in English by surprise.
 */
class UserManualTranslationTest {

    private val manualNames: List<String> =
        (listOf(UiStrings.user_manual, UiStrings.manual_title, UiStrings.manual_intro) +
            MANUAL_SECTIONS.flatMap { listOf(it.title, it.content) })
            .map { (it as TextRef.Named).name }

    @Test
    fun `every manual string is translated into French`() = assertTranslated("fr-FR")

    @Test
    fun `every manual string is translated into Spanish`() = assertTranslated("es-ES")

    @Test
    fun `every bold mark in a translation is closed`() {
        for (locale in listOf("fr-FR", "es-ES")) {
            for (name in manualNames) {
                val marks = UiStringsValues.textOf(name, locale).orEmpty().split("**").size - 1
                assertEquals(0, marks % 2, "$locale $name: a bold mark is not closed")
            }
        }
    }

    private fun assertTranslated(locale: String) {
        assertEquals(37, manualNames.size)
        for (name in manualNames) {
            val english = UiStringsValues.textOf(name, null)
            val translated = UiStringsValues.textOf(name, locale)
            assertTrue(!english.isNullOrBlank(), "$name has no English text")
            assertNotEquals(english, translated, "$locale has no translation for $name")
        }
    }
}
