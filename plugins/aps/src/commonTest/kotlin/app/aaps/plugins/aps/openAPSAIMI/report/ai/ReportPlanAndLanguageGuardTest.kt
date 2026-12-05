package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hand-made answers only: no real person's data. */
class ReportPlanAndLanguageGuardTest {

    private fun answer(summary: String, causes: List<ReportAiCause> = emptyList(), points: List<String> = emptyList(), questions: List<String> = emptyList()) =
        ReportAiInterpretation(summary, causes, points, questions)

    @Test
    fun `each cause must cite a different section of the input`() {
        val ok = answer(
            "x",
            listOf(ReportAiCause("Lows at night.", 4.0, "highlights[0].count"), ReportAiCause("Time low.", 3.7, "glucose.time_below_70_pct"))
        )
        assertEquals(emptyList(), ReportPlanGuard.check(ok))
        val same = answer(
            "x",
            listOf(ReportAiCause("Time low.", 3.7, "glucose.time_below_70_pct"), ReportAiCause("Mean high.", 152.0, "glucose.mean_mgdl"))
        )
        val found = ReportPlanGuard.check(same)
        assertEquals(1, found.size)
        assertEquals(ReportAiIssue.Kind.FORMAT, found.single().kind)
        assertTrue("causes[1]" in found.single().detail && "'glucose'" in found.single().detail, found.toString())
        assertEquals("highlights", ReportPlanGuard.section("highlights[2].count"))
        assertEquals("derived", ReportPlanGuard.section(" derived.hypos_by_part_of_day.night"))
    }

    @Test
    fun `a factor that is not in the data is never a cause`() {
        listOf("Physical activity in the evening.", "Une digestion lente.", "Le stress du soir.", "Poor sleep.", "Le sommeil.").forEach { text ->
            val found = ReportPlanGuard.check(answer("x", listOf(ReportAiCause(text, 4.0, "highlights[0].count"))))
            assertEquals(1, found.size, text)
            assertTrue("only appear in a question for the doctor" in found.single().detail, found.toString())
        }
        // In a question for the doctor it is allowed.
        assertEquals(emptyList(), ReportPlanGuard.check(answer("x", questions = listOf("Can the 4 night hypos come from sleep?"))))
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
