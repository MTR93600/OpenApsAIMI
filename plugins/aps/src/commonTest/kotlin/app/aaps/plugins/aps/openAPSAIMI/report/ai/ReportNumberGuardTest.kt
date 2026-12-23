package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hand-made inputs only: no real person's data. */
class ReportNumberGuardTest {

    private val input: JsonObject = buildJsonObject {
        putJsonObject("thresholds") {
            put("low_mgdl", 70)
            put("high_mgdl", 180)
        }
        putJsonObject("glucose") {
            put("mean_mgdl", 152)
            put("time_in_range_pct", 68.4)
            put("time_low_pct", 12.5)
            put("time_below_70_pct", 50.0)
            put("cv_pct", 36.44)
            put("lbgi", 1.3)
            put("hypo_risk_peak_hour", 3)
        }
        putJsonArray("highlights") {
            addJsonObject {
                put("type", "hypo_window")
                put("start_hour", 2)
                put("end_hour", 5)
                put("count", 7)
                put("total", 9)
            }
        }
    }

    private val allowed = ReportNumberGuard.allowed(input)

    private fun issues(text: String) = ReportNumberGuard.checkText("summary", text, allowed)

    private fun passes(text: String) = assertEquals(emptyList(), issues(text), text)

    private fun fails(text: String, kind: ReportAiIssue.Kind = ReportAiIssue.Kind.NUMBER) {
        val found = issues(text)
        assertTrue(found.isNotEmpty() && found.all { it.kind == kind }, "$text -> $found")
    }

    @Test
    fun `numbers of the input pass in every written form`() {
        listOf(
            "Time in range was 68.4 %.",
            "Time in range was 68,4 %.",
            "About 68 % in range.",
            "Time low 12,5 % and 12.5%.",
            "Mean 152 mg/dL.",
            "CV 36.4 % (36 %).",
            "LBGI 1.3.",
            "7 of 9 hypos.",
        ).forEach { passes(it) }
    }

    @Test
    fun `a per cent may be quoted as 100 minus it`() {
        passes("31.6 % of the time was out of range.")
        passes("About 32 % out of range.")
    }

    @Test
    fun `glucose in mmol per litre passes`() {
        passes("Below 3.9 mmol/L, above 10.0 mmol/L, mean 8.4 mmol/L.")
        passes("A range 3,9-10 mmol/L.")
    }

    @Test
    fun `hours of the input pass and other hours do not`() {
        passes("Most hypos start between 02h-05h.")
        passes("The risk is highest at 03:00.")
        passes("From 02h00 to 05h00.")
        fails("Most hypos are at 14h.")
        fails("Hypos at 23:00.")
    }

    @Test
    fun `minutes other than 00 are refused`() {
        fails("At 02h30 most hypos start.")
    }

    @Test
    fun `numbers not in the input are refused`() {
        fails("Time in range was 72 %.")
        fails("Mean 160 mg/dL.")
        fails("Of the 11 hypos.")
        fails("A loss of -7 points.")
        fails("A loss of −7 points.")
    }

    @Test
    fun `the tolerance accepts a small rounding difference and no more`() {
        assertTrue(ReportNumberGuard.matches(68.45, 68.4))
        assertTrue(ReportNumberGuard.matches(1000.0, 1004.0))
        assertTrue(!ReportNumberGuard.matches(69.0, 68.4))
        assertTrue(!ReportNumberGuard.matches(2.0, 1.9))
    }

    @Test
    fun `a range is two positive numbers`() {
        passes("Between 70-180 mg/dL.")
        val tokens = ReportNumberGuard.tokens("70-180")
        assertEquals(listOf(70.0, 180.0), tokens.map { it.value })
    }

    @Test
    fun `item numbers at the start of a line are not checked but the same digit in a sentence is`() {
        passes("1. Mean 152 mg/dL.\n2) LBGI 1.3.")
        fails("There were 6 nights with hypos.")
    }

    @Test
    fun `digits inside a name are not values`() {
        passes("The GMI is close to the HbA1c; p10 and p90 are the outer lines.")
    }

    @Test
    fun `number words are refused unless they say a number of the input`() {
        fails("Two thirds of the time was in range.", ReportAiIssue.Kind.NUMBER_WORD)
        fails("Les deux tiers du temps.", ReportAiIssue.Kind.NUMBER_WORD)
        fails("The time low doubled.", ReportAiIssue.Kind.NUMBER_WORD)
        fails("Quatre hypos la nuit.", ReportAiIssue.Kind.NUMBER_WORD)
        // 50 % is a per cent of the input and 7 a count of the input.
        passes("Half of the time was below 70 mg/dL.")
        passes("La moitié du temps, et sept hypos.")
    }

    @Test
    fun `a number word inside a longer phrase is counted once`() {
        val words = ReportNumberGuard.numberWords("les deux tiers")
        assertEquals(listOf("deux tiers"), words.map { it.text })
    }

    @Test
    fun `evidence must be the number at its path`() {
        assertNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 68.4, "glucose.time_in_range_pct"), input))
        assertNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 68.0, "glucose.time_in_range_pct"), input))
        assertNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 7.0, "highlights[0].count"), input))
        assertNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 9.0, "highlights.0.total"), input))
        assertNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 8.4, "glucose.mean_mgdl"), input), "mmol/L of a mg/dL value")
        // A number of the input, but not the one at this path.
        val wrong = ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 12.5, "glucose.time_in_range_pct"), input)
        assertEquals(ReportAiIssue.Kind.EVIDENCE, assertNotNull(wrong).kind)
        assertNotNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 12.5, "glucose.no_such_key"), input))
        assertNotNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 2.0, "highlights[3].count"), input))
        assertNotNull(ReportNumberGuard.checkEvidence("causes[0]", ReportAiCause("x", 0.0, "highlights[0].type"), input), "a text is not a number")
    }

    @Test
    fun `check covers every text and every cause`() {
        val interpretation = ReportAiInterpretation(
            summary = "Time in range 68.4 %.",
            causes = listOf(ReportAiCause("Hypos at night, 7 of 9.", 7.0, "highlights[0].count"), ReportAiCause("Low 99 %.", 12.5, "glucose.time_low_pct")),
            discussionPoints = listOf("Is 6 too many?"),
            questionsForDoctor = listOf("What about 152 mg/dL?")
        )
        val found = ReportNumberGuard.check(interpretation, input)
        // The point quotes only 6, which is not in the input: a wrong number, and so no number of the input at all.
        assertEquals(listOf("causes[1].text", "discussion_points[0]", "discussion_points[0]"), found.map { it.detail.substringBefore(':') })
        assertEquals(ReportAiIssue.Kind.NO_NUMBER, found.last().kind)
    }

    @Test
    fun `a discussion point must quote a number of the input, a question for the doctor need not`() {
        fun issuesOf(points: List<String>, questions: List<String>) =
            ReportNumberGuard.check(ReportAiInterpretation("Time in range 68.4 %.", emptyList(), points, questions), input)
        // A value, a mmol/L conversion and an hour of the input are all accepted.
        assertEquals(
            emptyList(),
            issuesOf(listOf("Is a time in range of 68.4 % enough?", "Is a mean of 8.4 mmol/L right?"), listOf("Why are hypos frequent at 3 am?"))
        )
        // A discussion point states something, so it has to rest on a number. A question asks, and asking the doctor
        // whether the night target should be looked at is a fair question with no figure in it.
        val found = issuesOf(listOf("Is my treatment right?"), listOf("Should we talk about the night?", "1. Is 152 mg/dL high?"))
        assertEquals(listOf("discussion_points[0]"), found.map { it.detail.substringBefore(':') })
        assertTrue(found.all { it.kind == ReportAiIssue.Kind.NO_NUMBER }, found.toString())
        // An item number at the start of a line is not a value: alone it does not count, for a discussion point.
        assertTrue(issuesOf(listOf("1. Is the night target right?"), emptyList()).any { it.kind == ReportAiIssue.Kind.NO_NUMBER })
        // A question with no number at all is accepted now.
        assertEquals(emptyList(), issuesOf(emptyList(), listOf("Should the night target be reviewed?")))
        // But a question is still checked for everything else: an invented number is still refused.
        // 44.7 is in the input neither as a value, nor as 100 minus a per cent, nor as a mmol/L conversion.
        assertTrue(issuesOf(emptyList(), listOf("Is a time in range of 44.7 % the reason?")).any { it.kind == ReportAiIssue.Kind.NUMBER })
        assertTrue(ReportNumberGuard.quotesInputNumber("Is 70 mg/dL the right line?", ReportNumberGuard.allowed(input)))
        assertFalse(ReportNumberGuard.quotesInputNumber("At 14:00?", ReportNumberGuard.allowed(input)))
    }
    @Test
    fun `digits other than 0-9 are refused and never crash the reading`() {
        // Arabic-Indic 6 and 8, then Devanagari 5 and a full width 7.
        listOf("Time in range \u0666\u0668.4 %.", "Hypos \u096B.", "Hypos \uFF17.").forEach { text ->
            val found = issues(text)
            assertTrue(found.isNotEmpty() && found.all { it.kind == ReportAiIssue.Kind.NUMBER }, "$text -> $found")
            assertTrue(found.any { "0-9" in it.detail }, "$text -> $found")
        }
        assertEquals(emptyList(), ReportNumberGuard.tokens("\u0666\u0668"))
    }

    @Test
    fun `fraction characters are refused`() {
        fails("About \u00BD of the time in range.")
        fails("\u2154 of the hypos are at night.")
    }

    @Test
    fun `more number words are refused in French and English`() {
        listOf(
            "Fifteen hypos.", "Sixty days.", "A hundred readings.", "Ninety nights.", "Thirteen nights.",
            "Quinze hypos.", "Dix-sept nuits.", "Soixante jours.", "Quatre-vingt-dix nuits.", "Cent mesures.",
        ).forEach { fails(it, ReportAiIssue.Kind.NUMBER_WORD) }
        // "per cent" and "pour cent" are a per cent, not 100. "un", "une" and "one" are articles.
        passes("68.4 per cent in range, une hypo, one of the causes.")
        passes("68,4 pour cent du temps.")
    }

    @Test
    fun `a number with an hour unit is an hour of the day`() {
        passes("Most hypos are at 3 am.")
        passes("Vers 2 heures du matin.")
        passes("From 2 h to 5 h.")
        passes("Over 24 hours.")
        fails("Most hypos are at 7 am.")
        fails("Hypos at 4 pm.")
        fails("Vers 7 heures.")
        fails("For 9 hours.")
        // 3 pm is 15, not an hour of the input.
        fails("At 3 pm.")
        assertEquals(ReportNumberGuard.NumberToken.Kind.HOUR, ReportNumberGuard.tokens("at 3 am").single().kind)
    }

    @Test
    fun `digits glued to a letter are checked except in a known name`() {
        passes("HbA1c, A1C, T1D, DT1 and p50.")
        fails("TIR72 is low.")
        fails("A bolus U23.")
        fails("A factor x17.")
        passes("TIR68.4 is stable.")
    }

    @Test
    fun `a thousands mark is read as one large number`() {
        val big = ReportNumberGuard.allowed(buildJsonObject { put("readings", 1234) })
        assertEquals(emptyList(), ReportNumberGuard.checkText("summary", "1,234 readings, 1.234 readings, 1\u202F234 readings.", big))
        assertEquals(listOf(1234.0), ReportNumberGuard.tokens("1\u00A0234").map { it.value })
        // An invented 4,500 can not pass as the 4.5 of an input.
        val small = ReportNumberGuard.allowed(buildJsonObject { put("x_u_per_day", 4.5) })
        assertTrue(ReportNumberGuard.checkText("summary", "4,500", small).isNotEmpty())
        assertEquals(emptyList(), ReportNumberGuard.checkText("summary", "4,5 and 4.50", small))
        // A plain space is two numbers: both must be in the input.
        assertEquals(listOf(1.0, 234.0), ReportNumberGuard.tokens("1 234").map { it.value })
    }
}
