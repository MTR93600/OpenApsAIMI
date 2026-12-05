package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hand-made answers only: no real person's data. */
class ReportPlanAndLanguageGuardTest {

    private fun answer(summary: String, causes: List<ReportAiCause> = emptyList(), points: List<String> = emptyList(), questions: List<String> = emptyList()) =
        ReportAiInterpretation(summary, causes, points, questions)

    /** An input without a body block, and one with every body block (see [SampleReports.body]). */
    private val noBody = ReportLlmInput.build(SampleReports.full().copy(body = null))
    private val withBody = ReportLlmInput.build(SampleReports.full())

    @Test
    fun `each cause must cite a different section of the input`() {
        val ok = answer(
            "x",
            listOf(ReportAiCause("Lows at night.", 4.0, "highlights[0].count"), ReportAiCause("Time low.", 3.7, "glucose.time_below_70_pct"))
        )
        assertEquals(emptyList(), ReportPlanGuard.check(ok, noBody))
        val same = answer(
            "x",
            listOf(ReportAiCause("Time low.", 3.7, "glucose.time_below_70_pct"), ReportAiCause("Mean high.", 152.0, "glucose.mean_mgdl"))
        )
        val found = ReportPlanGuard.check(same, noBody)
        assertEquals(1, found.size)
        assertEquals(ReportAiIssue.Kind.FORMAT, found.single().kind)
        assertTrue("causes[1]" in found.single().detail && "'glucose'" in found.single().detail, found.toString())
        assertEquals("highlights", ReportPlanGuard.section("highlights[2].count"))
        assertEquals("derived", ReportPlanGuard.section(" derived.hypos_by_part_of_day.night"))
        // In the body block each sub-block is a section of its own.
        assertEquals("body.sleep", ReportPlanGuard.section("body.sleep.short_nights"))
        val twoBody = answer(
            "x",
            listOf(ReportAiCause("Short nights.", 6.0, "body.sleep.short_nights"), ReportAiCause("Many steps.", 2.0, "body.hypos_after_steps.hypos_after_high_steps"))
        )
        assertEquals(emptyList(), ReportPlanGuard.check(twoBody, withBody))
    }

    @Test
    fun `a factor that is not in the data is never a cause`() {
        listOf("Physical activity in the evening.", "Une digestion lente.", "Le stress du soir.", "Poor sleep.", "Le sommeil.", "A fast heart rate.").forEach { text ->
            val found = ReportPlanGuard.check(answer("x", listOf(ReportAiCause(text, 4.0, "highlights[0].count"))), noBody)
            assertEquals(1, found.size, text)
            assertTrue("only appear in a question for the doctor" in found.single().detail, found.toString())
        }
        // In a question for the doctor it is allowed.
        assertEquals(emptyList(), ReportPlanGuard.check(answer("x", questions = listOf("Can the 4 night hypos come from sleep?")), noBody))
    }

    @Test
    fun `a stress cause from heart rate must say possible stress`() {
        val bare = ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Stress in the afternoon.", 7.0, "body.possible_stress.possible_stress_hours"))), withBody)
        assertEquals(1, bare.size, bare.toString())
        assertTrue("possible stress" in bare.single().detail, bare.toString())
        assertEquals(emptyList(), ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Un stress possible l'après-midi.", 7.0, "body.possible_stress.possible_stress_hours"))), withBody))
        // Declared stress is what the person said: no "possible" needed.
        assertEquals(emptyList(), ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Declared stress.", 42.9, "body.declared_stress.stress_hours_above_180_pct"))), withBody))
    }

    @Test
    fun `digestion and illness are never a cause even with a body block`() {
        listOf("Une digestion lente.", "An illness in the second week.", "Alcohol in the evening.", "La fièvre.").forEach { text ->
            val found = ReportPlanGuard.check(answer("x", listOf(ReportAiCause(text, 6.0, "body.sleep.short_nights"))), withBody)
            assertEquals(1, found.size, text)
            assertTrue("only appear in a question for the doctor" in found.single().detail, found.toString())
        }
    }

    @Test
    fun `a body factor is a cause only when its number is in the input and the cause cites it`() {
        // Sleep in the input and cited: allowed.
        val cited = answer("x", listOf(ReportAiCause("Short sleep before the days with more hypos.", 6.0, "body.sleep.short_nights")))
        assertEquals(emptyList(), ReportPlanGuard.check(cited, withBody))
        assertEquals(emptyList(), ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Le sommeil court.", 0.7, "body.sleep_and_next_day.after_short_night_hypos_per_day"))), withBody))
        // Sleep in the input but the cause cites another number: refused, with the block to cite.
        val notCited = ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Poor sleep.", 4.0, "highlights[0].count"))), withBody)
        assertEquals(1, notCited.size)
        assertTrue("'sleep'" in notCited.single().detail && "INPUT.body.sleep" in notCited.single().detail, notCited.toString())
        // Steps cited for a sleep cause: refused too.
        assertEquals(1, ReportPlanGuard.check(answer("x", listOf(ReportAiCause("Poor sleep.", 22.0, "body.steps.days_known"))), withBody).size)
        // Activity, stress and heart rate with their own blocks.
        listOf(
            ReportAiCause("Physical activity before the hypos.", 2.0, "body.hypos_after_steps.hypos_after_high_steps"),
            ReportAiCause("Declared stress in the afternoon.", 42.9, "body.declared_stress.stress_hours_above_180_pct"),
            ReportAiCause("A possible stress with a fast heart rate.", 7.0, "body.possible_stress.possible_stress_hours"),
        ).forEach { cause -> assertEquals(emptyList(), ReportPlanGuard.check(answer("x", listOf(cause)), withBody), cause.text) }
        // Heart rate cannot lean on declared stress: only possible stress holds heart rate numbers.
        assertEquals(1, ReportPlanGuard.check(answer("x", listOf(ReportAiCause("A fast heart rate.", 6.0, "body.declared_stress.stress_hours"))), withBody).size)
        // A block that is not enough is not in the input: the factor is refused again.
        val noSleep = ReportLlmInput.build(SampleReports.full().copy(body = SampleReports.body.copy(sleep = SampleReports.body.sleep.copy(nightsKnown = 4))))
        val noSleepCause = answer("x", listOf(ReportAiCause("Short sleep.", 6.0, "body.sleep_and_next_day.short_nights")))
        assertEquals(emptyList(), ReportPlanGuard.check(noSleepCause, noSleep), "the next-day block is still there")
        val neither = SampleReports.body.copy(sleep = SampleReports.body.sleep.copy(nightsKnown = 4), nextDay = SampleReports.body.nextDay.copy(shortNights = 4))
        val found = ReportPlanGuard.check(noSleepCause, ReportLlmInput.build(SampleReports.full().copy(body = neither)))
        assertTrue(found.single().detail.contains("not in the data"), found.toString())
    }

    @Test
    fun `an English answer is refused when French was asked`() {
        val english = answer(
            "Time in range was 68.4 % over the period, and most of the hypos are in the night.",
            points = listOf("Are the 4 night hypos linked to the evening?")
        )
        val found = ReportLanguageGuard.check(english, ReportAiLanguage.FRENCH)
        assertEquals(1, found.size)
        assertEquals(ReportAiIssue.Kind.FORMAT, found.single().kind)
        assertTrue(found.single().detail.startsWith("wrong language") && "French (fr)" in found.single().detail, found.toString())
        assertEquals(emptyList(), ReportLanguageGuard.check(english, ReportAiLanguage.ENGLISH))
    }

    @Test
    fun `a French answer is refused when English was asked`() {
        val french = answer("Le temps dans la cible est de 68.4 % sur la période, et la plupart des hypos sont la nuit.")
        assertEquals(1, ReportLanguageGuard.check(french, ReportAiLanguage.ENGLISH).size)
        assertEquals(emptyList(), ReportLanguageGuard.check(french, ReportAiLanguage.FRENCH))
    }

    @Test
    fun `a few foreign words or another language are not refused`() {
        // A French answer that names "the loop" and "SMB" stays French.
        val mixed = answer("Le temps dans la cible est de 68.4 % avec la boucle (the loop) et les SMB.")
        assertEquals(emptyList(), ReportLanguageGuard.check(mixed, ReportAiLanguage.FRENCH))
        // Too short to say.
        assertEquals(emptyList(), ReportLanguageGuard.check(answer("Time in range is good."), ReportAiLanguage.FRENCH))
        // Only French and English are checked.
        val english = answer("Time in range was 68.4 % over the period, and most of the hypos are in the night.")
        assertEquals(emptyList(), ReportLanguageGuard.check(english, ReportAiLanguage("es", "Spanish")))
        assertEquals(1, ReportLanguageGuard.check(english, ReportAiLanguage("fr-CA", "French")).size, "a region code is read as its language")
    }
}
