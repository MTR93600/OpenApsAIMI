package app.aaps.plugins.aps.openAPSAIMI.report

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The report strings are not on Crowdin: the French file is written by hand next to the English one. So nothing else
 * checks that the two files keep the same names and the same placeholders. A French string with a placeholder
 * missing would show a wrong number; one with a placeholder too many would show `%3$s` on the screen.
 */
class AimiReportStringsTest {

    private fun strings(dir: String): Map<String, String> {
        val file = File("src/androidMain/res/$dir/aimi_report_strings.xml")
        assertTrue(file.isFile, file.absolutePath)
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val element = nodes.item(i) as Element
            element.getAttribute("name") to element.textContent
        }
    }

    /** The placeholders of a string, as `%1$d`, `%2$.1f`, ... A literal `%%` is not one. */
    private fun placeholders(text: String): Set<String> =
        Regex("""%(\d+\$[-+ 0#,]*\d*(?:\.\d+)?[a-zA-Z])""").findAll(text.replace("%%", "")).map { it.value }.toSet()

    private val english = strings("values")
    private val french = strings("values-fr-rFR")

    @Test
    fun `every name starts with the report prefix`() {
        assertTrue(english.isNotEmpty())
        assertEquals(emptyList(), english.keys.filterNot { it.startsWith("aimi_report_") })
    }

    @Test
    fun `the French file has exactly the names of the English file`() {
        assertEquals(english.keys.sorted(), french.keys.sorted())
    }

    @Test
    fun `each French string has the same placeholders as the English one`() {
        val different = english.filter { (name, text) -> placeholders(text) != placeholders(french[name].orEmpty()) }.keys
        assertEquals(emptySet(), different)
    }

    @Test
    fun `a string with placeholders writes a per cent sign as two`() {
        val bad = (english + french.mapKeys { "fr:${it.key}" }).filter { (_, text) ->
            placeholders(text).isNotEmpty() && Regex("""%(?![%\d])""").containsMatchIn(text.replace("%%", ""))
        }.keys
        assertEquals(emptySet(), bad)
    }
}
