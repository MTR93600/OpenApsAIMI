package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.ApsStringsValues
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportTextsTest {

    private val format = ReportFormat(
        glucose = { it.toString() },
        glucoseWithUnit = { "$it mg/dL" },
        glucoseUnit = "mg/dL",
        date = { it.toString() },
        dateTime = { it.toString() },
        dayStartMs = { 0L }
    )

    /** One of each kind. The `when` makes a new kind a compile error here until it is added to the list. */
    private val allHighlights: List<Highlight> = listOf(
        Highlight.HypoWindow(2, 5, 4, 6),
        Highlight.HyperWindow(12, 15, 5, 8),
        Highlight.SevereHypos(2, 9),
        Highlight.ReboundsAfterHypo(3, 9),
        Highlight.SlowRecoveries(2, 9),
        Highlight.RisesWithoutAnnouncement(4, 30),
        Highlight.LateAnnouncements(5, 30, 18.0)
    ).also { list ->
        list.forEach { highlight ->
            when (highlight) {
                is Highlight.HypoWindow,
                is Highlight.HyperWindow,
                is Highlight.SevereHypos,
                is Highlight.ReboundsAfterHypo,
                is Highlight.SlowRecoveries,
                is Highlight.RisesWithoutAnnouncement,
                is Highlight.LateAnnouncements -> Unit
            }
        }
    }

    private fun named(ref: TextRef): TextRef.Named = ref as TextRef.Named

    private fun template(ref: TextRef): String =
        assertNotNull(ApsStringsValues.textOf(named(ref).name, null), named(ref).name)

    private fun placeholderCount(template: String): Int =
        Regex("""%(\d+)\$""").findAll(template).map { it.groupValues[1] }.toSet().size

    @Test
    fun `every highlight kind has a sentence with one argument per placeholder`() {
        assertEquals(7, allHighlights.map { it::class }.toSet().size)
        allHighlights.forEach { highlight ->
            val ref = named(ReportTexts.highlight(highlight, format) { "h$it" })
            assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name)
        }
    }

    @Test
    fun `window highlights show their hours`() {
        val ref = named(ReportTexts.highlight(Highlight.HypoWindow(2, 5, 4, 6), format) { "h$it" })
        assertEquals(listOf<Any?>(4, 6, "h2", "h5"), ref.args)
    }

    @Test
    fun `every health problem kind has a text and the tick base has none`() {
        assertNull(ReportTexts.healthKind(ReportHealthKind.TICK))
        ReportHealthKind.entries.filter { it != ReportHealthKind.TICK }
            .forEach { kind -> assertTrue(template(assertNotNull(ReportTexts.healthKind(kind), kind.name)).isNotBlank(), kind.name) }
    }

    @Test
    fun `aborted ticks and missing body data are counts only`() {
        assertEquals(
            setOf(ReportHealthKind.TICK_ABORTED, ReportHealthKind.PHYSIO_NO_DATA),
            ReportHealthKind.entries.filter { ReportTexts.isCountOnly(it) }.toSet()
        )
    }

    @Test
    fun `every period has a label and the labels differ`() {
        val labels = ReportPeriod.entries.map { template(ReportTexts.period(it)) }
        assertEquals(ReportPeriod.entries.size, labels.toSet().size)
    }

    @Test
    fun `an hour is shown as two digits`() {
        val ref = named(ReportTexts.hour(6))
        assertEquals(listOf<Any?>(6), ref.args)
        assertEquals("%1\$02d:00", template(ref))
    }

    @Test
    fun `a change smaller than the step is the same and a bigger one is more or less`() {
        assertEquals(ReportChange.SAME, ReportRules.change(70.0, 70.04, ReportRules.SAME_POINTS))
        assertEquals(ReportChange.MORE, ReportRules.change(72.0, 70.0, ReportRules.SAME_POINTS))
        assertEquals(ReportChange.LESS, ReportRules.change(150.0, 160.0, ReportRules.SAME_MGDL))
    }

    @Test
    fun `every band has a label with one argument per placeholder and every legend entry has a text`() {
        assertEquals(5, ReportRules.BANDS_HIGH_TO_LOW.toSet().size)
        ReportRules.BANDS_HIGH_TO_LOW.forEach { band ->
            val ref = named(ReportTexts.band(band, format))
            assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name)
        }
        ReportTexts.LEGEND.forEach { template(it) }
    }
}
