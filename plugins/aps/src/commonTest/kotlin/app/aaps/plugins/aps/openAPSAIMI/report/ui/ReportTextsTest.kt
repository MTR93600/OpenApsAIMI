package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.ApsStringsValues
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMlReason
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.isCycleOrCondition
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        Highlight.HypoPeakWindow(20, 22, 3, 9),
        Highlight.HyperWindow(12, 15, 5, 8),
        Highlight.SevereHypos(2, 9),
        Highlight.ReboundsAfterHypo(3, 9),
        Highlight.SlowRecoveries(2, 9),
        Highlight.RisesWithoutAnnouncement(4, 30),
        Highlight.LateAnnouncements(5, 30, 18.0),
        Highlight.HyposAfterHighSteps(4, 7),
        Highlight.AfterShortNights(58.0, 0.7, 71.0, 0.2),
        Highlight.HighDuringDeclaredStress(6, 14, 42.9, 18.0),
        Highlight.PossibleStress(7, 30),
        Highlight.CyclePhaseInRange(CyclePhase.LUTEAL, 55.0, 8, CyclePhase.FOLLICULAR, 72.0, 9),
        Highlight.CyclePhaseHypos(CyclePhase.MENSTRUATION, 0.9, CyclePhase.LUTEAL, 0.3),
        Highlight.CyclePhaseInsulin(CyclePhase.LUTEAL, 42.0, CyclePhase.MENSTRUATION, 36.5),
        Highlight.InflammationInRange(VerneuilStatus.FLARE, 58.0, 5, 71.0, 20)
    ).also { list ->
        list.forEach { highlight ->
            when (highlight) {
                is Highlight.HypoWindow,
                is Highlight.HypoPeakWindow,
                is Highlight.HyperWindow,
                is Highlight.SevereHypos,
                is Highlight.ReboundsAfterHypo,
                is Highlight.SlowRecoveries,
                is Highlight.RisesWithoutAnnouncement,
                is Highlight.LateAnnouncements,
                is Highlight.HyposAfterHighSteps,
                is Highlight.AfterShortNights,
                is Highlight.HighDuringDeclaredStress,
                is Highlight.PossibleStress,
                is Highlight.CyclePhaseInRange,
                is Highlight.CyclePhaseHypos,
                is Highlight.CyclePhaseInsulin,
                is Highlight.InflammationInRange -> Unit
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
        assertEquals(16, allHighlights.map { it::class }.toSet().size)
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
    fun `the peak window highlight says the count and the hours in both languages`() {
        val ref = ReportTexts.highlight(Highlight.HypoPeakWindow(20, 22, 3, 9), format) { SampleReports.resolver(null)(ReportTexts.hour(it)) }
        assertEquals(
            "3 of the 9 hypos started between 20:00 and 22:00, around the hour with the highest hypo risk.",
            SampleReports.resolver(null)(ref)
        )
        assertEquals(
            "3 des 9 hypos ont commencé entre 20:00 et 22:00, autour de l’heure où le risque d’hypo est le plus fort.",
            SampleReports.resolver("fr")(ref)
        )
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
        ReportTexts.legend(format).forEach { ref ->
            if (ref is TextRef.Named && ref.args.isNotEmpty()) assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name) else template(ref)
        }
    }

    @Test
    fun `a count of one has its own sentence with the same arguments`() {
        val ones = listOf(
            Highlight.HypoWindow(2, 5, 1, 6),
            Highlight.HyperWindow(12, 15, 1, 8),
            Highlight.SevereHypos(1, 19),
            Highlight.ReboundsAfterHypo(1, 9),
            Highlight.SlowRecoveries(1, 9),
            Highlight.RisesWithoutAnnouncement(1, 30),
            Highlight.LateAnnouncements(1, 30, 18.0),
            Highlight.HyposAfterHighSteps(1, 5),
            Highlight.HighDuringDeclaredStress(1, 5, 20.0, 3.0),
            Highlight.PossibleStress(1, 5)
        )
        // The peak window is only shown from 2 hypos on, the short nights hold no count, and the cycle and condition lines
        // hold days counts of 3 or more, so they have no sentence for one.
        assertEquals(
            allHighlights.filterNot { it is Highlight.HypoPeakWindow || it is Highlight.AfterShortNights || it.isCycleOrCondition }.map { it::class }.toSet(),
            ones.map { it::class }.toSet()
        )
        ones.forEach { highlight ->
            val ref = named(ReportTexts.highlight(highlight, format) { "h$it" })
            assertTrue(ref.name.endsWith("_one"), ref.name)
            assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name)
        }
        allHighlights.forEach { highlight -> assertFalse(named(ReportTexts.highlight(highlight, format) { "h$it" }).name.endsWith("_one")) }
        // In French a count of one is singular: "1 hypo sur 19", not "1 hypos sur 19".
        val french = SampleReports.resolver("fr")
        assertEquals(
            "1 hypo sur 19 est descendue sous 54.0 mg/dL pendant 15 minutes ou plus.",
            french(ReportTexts.highlight(Highlight.SevereHypos(1, 19), format) { "h$it" })
        )
        assertTrue(french(ReportTexts.highlight(Highlight.SevereHypos(2, 19), format) { "h$it" }).startsWith("2 hypos sur 19 sont"))
    }

    @Test
    fun `time in range is better higher and the other key numbers are better lower`() {
        assertEquals(ReportVerdict.BETTER, ReportRules.verdict(ReportChange.MORE, higherIsBetter = true))
        assertEquals(ReportVerdict.WORSE, ReportRules.verdict(ReportChange.LESS, higherIsBetter = true))
        assertEquals(ReportVerdict.BETTER, ReportRules.verdict(ReportChange.LESS, higherIsBetter = false))
        assertEquals(ReportVerdict.WORSE, ReportRules.verdict(ReportChange.MORE, higherIsBetter = false))
        assertEquals(ReportVerdict.SAME, ReportRules.verdict(ReportChange.SAME, higherIsBetter = true))
        assertEquals(ReportVerdict.SAME, ReportRules.verdict(ReportChange.SAME, higherIsBetter = false))
    }

    @Test
    fun `every zone has a consensus target`() {
        mapOf(
            GlucoseBand.IN_RANGE to listOf<Any?>(70),
            GlucoseBand.HIGH to listOf<Any?>(25),
            GlucoseBand.VERY_HIGH to listOf<Any?>(5),
            GlucoseBand.LOW to listOf<Any?>(4),
            GlucoseBand.VERY_LOW to listOf<Any?>(1)
        ).forEach { (band, args) ->
            val ref = named(ReportTexts.consensusTarget(band))
            assertEquals(args, ref.args, band.name)
            assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name)
        }
    }

    @Test
    fun `a CV up to 36 is stable as shown with one decimal`() {
        assertTrue(ReportRules.isCvStable(28.8))
        assertTrue(ReportRules.isCvStable(36.0))
        // Shown as 36.0 %: it must not be called not stable.
        assertTrue(ReportRules.isCvStable(36.04))
        assertFalse(ReportRules.isCvStable(36.06))
        assertFalse(ReportRules.isCvStable(41.2))
    }

    @Test
    fun `an LBGI under the low limit is low as shown with one decimal`() {
        assertTrue(ReportRules.isLbgiLow(0.9))
        assertTrue(ReportRules.isLbgiLow(1.04))
        assertFalse(ReportRules.isLbgiLow(1.06))
        assertFalse(ReportRules.isLbgiLow(1.1))
        assertFalse(ReportRules.isLbgiLow(2.5))
    }

    @Test
    fun `time in range meets the consensus target from 70 percent`() {
        assertTrue(ReportRules.meetsInRangeTarget(90.7))
        assertTrue(ReportRules.meetsInRangeTarget(69.96))
        assertFalse(ReportRules.meetsInRangeTarget(69.9))
    }

    @Test
    fun `the CV note says stable or gives the limit`() {
        val stable = named(ReportTexts.cvNote(30.0))
        assertEquals("aimi_report_cv_stable", stable.name)
        assertEquals(listOf<Any?>(36), stable.args)
        val notStable = named(ReportTexts.cvNote(40.0))
        assertEquals("aimi_report_cv_not_stable", notStable.name)
        assertEquals(listOf<Any?>(36), notStable.args)
        listOf(stable, notStable).forEach { assertEquals(placeholderCount(template(it)), it.args.size, it.name) }
    }

    @Test
    fun `the LBGI note says low or gives the limit`() {
        val low = named(ReportTexts.lbgiNote(0.9))
        assertEquals("aimi_report_lbgi_low", low.name)
        assertEquals(listOf<Any?>(1.1), low.args)
        val notLow = named(ReportTexts.lbgiNote(2.0))
        assertEquals("aimi_report_lbgi_not_low", notLow.name)
        assertEquals(listOf<Any?>(1.1), notLow.args)
        listOf(low, notLow).forEach { assertEquals(placeholderCount(template(it)), it.args.size, it.name) }
    }

    @Test
    fun `possible stress is always worded possible in both languages`() {
        listOf(null, "fr").forEach { locale ->
            val text = SampleReports.resolver(locale)
            listOf(Highlight.PossibleStress(7, 30), Highlight.PossibleStress(1, 5)).forEach { highlight ->
                val sentence = text(ReportTexts.highlight(highlight, format) { "h$it" }).lowercase()
                assertTrue("possible" in sentence, sentence)
            }
            val label = text(ReportTexts.bodyGroups(SampleReports.body, format).last().lines.filterIsInstance<ReportBodyLine.Row>()[2].label).lowercase()
            assertTrue("possible" in label, label)
        }
    }

    @Test
    fun `the body section shows each fact with its coverage and not enough data under the minimum`() {
        val english = SampleReports.resolver(null)
        val groups = ReportTexts.bodyGroups(SampleReports.body, format)
        assertEquals(3, groups.size)
        val texts = groups.flatMap { group -> listOf(english(group.title)) + group.lines.flatMap { line ->
            when (line) {
                is ReportBodyLine.Row      -> listOf(english(line.label), english(line.value))
                is ReportBodyLine.Coverage -> listOf(english(line.text))
                is ReportBodyLine.Text     -> listOf(english(line.text))
                is ReportBodyLine.Table    -> (line.header + line.rows.flatten()).map { english(it) }
            }
        } }
        assertTrue("6412" in texts, texts.toString())
        assertTrue("6 h 52 min" in texts, texts.toString())
        assertTrue("Days with steps: 22 of 28" in texts, texts.toString())
        assertTrue("Nights with sleep data: 20 of 28" in texts, texts.toString())
        assertTrue(texts.any { it.startsWith("6 of 14 (42") }, texts.toString())
        assertFalse(english(ApsStrings.aimi_report_body_not_enough) in texts, texts.toString())
        // Four days with steps are not enough: the value is replaced, the coverage stays.
        val few = SampleReports.body.copy(steps = SampleReports.body.steps.copy(daysKnown = 4))
        val activity = ReportTexts.bodyGroups(few, format).first().lines
        val rows = activity.filterIsInstance<ReportBodyLine.Row>()
        assertEquals(ApsStrings.aimi_report_body_not_enough, rows[0].value)
        assertEquals(ApsStrings.aimi_report_body_not_enough, rows[1].value)
        assertTrue(activity.filterIsInstance<ReportBodyLine.Coverage>().any { english(it.text) == "Days with steps: 4 of 28" })
        // No body block: no group, the screen and the PDF say that nothing is known.
        assertEquals(emptyList(), ReportTexts.bodyGroups(null, format))
        // Every text of the section has its arguments, in both languages.
        groups.flatMap { g -> listOf(g.title) + g.lines.flatMap { line ->
            when (line) {
                is ReportBodyLine.Row      -> listOf(line.label, line.value)
                is ReportBodyLine.Coverage -> listOf(line.text)
                is ReportBodyLine.Text     -> listOf(line.text)
                is ReportBodyLine.Table    -> line.header + line.rows.flatten()
            }
        } }.filterIsInstance<TextRef.Named>().forEach { ref -> assertEquals(placeholderCount(template(ref)), ref.args.size, ref.name) }
    }

    @Test
    fun `every ML reason has a readable text in both languages`() {
        ReportMlReason.entries.forEach { reason ->
            val ref = named(ReportTexts.mlReason(reason))
            assertTrue(template(ref).isNotBlank(), reason.name)
            assertNotNull(ApsStringsValues.textOf(ref.name, "fr"), reason.name)
            assertFalse("_" in SampleReports.resolver(null)(ref), reason.name)
        }
    }
}
