package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReportPrescriptionGuardTest {

    private fun issues(text: String) = ReportPrescriptionGuard.checkText("summary", text)

    @Test
    fun `order and dose verbs are refused in French and English`() {
        listOf(
            "Augmentez le basal de nuit.",
            "Réduisez le ratio.",
            "Diminuez les SMB le soir.",
            "Réglez la cible plus haut.",
            "Modifiez votre profil.",
            "Increase the night basal.",
            "Reduce the carb ratio.",
            "You could decrease the target.",
            "Set the target to a higher value.",
            "Change your profile in the evening.",
            "Adjust the sensitivity.",
        ).forEach { text ->
            val found = issues(text)
            assertTrue(found.isNotEmpty() && found.all { it.kind == ReportAiIssue.Kind.PRESCRIPTION }, "$text -> $found")
        }
    }

    @Test
    fun `descriptive words that only contain a verb pass`() {
        listOf(
            "Time in range increased against the period before.",
            "The time low decreased.",
            "Les hypos sont surtout la nuit.",
            "A dataset of 28 days.",
            "The change of time in range is small.",
            // The plain infinitive is the verb of a fair question, not of an order. It used to be refused, and on a
            // real report "prendre" in a question for the doctor was the only thing left hiding the whole AI text.
            "Faut-il prendre en compte le réveil ?",
            "Should we take the dawn rise into account?",
            "Il faudrait réduire le ratio.",
            "Y a-t-il lieu d'ajuster quelque chose avec le médecin ?",
        ).forEach { assertEquals(emptyList(), issues(it), it) }
    }

    /**
     * What dropping the plain infinitive costs, written down rather than left to be met.
     *
     * "Il faut prendre plus" is advice with no imperative and no number, so nothing refuses it any more. It was
     * refused before. The trade was made with eyes open: the infinitive refused far more fair questions than real
     * advice - on a real report it was the only thing hiding the whole text - and an amount of insulin is still
     * caught by the dose-unit rule, which is the form that can actually be acted on.
     */
    @Test
    fun `advice in the infinitive with no number is no longer caught`() {
        listOf("Il faut prendre plus.", "Doubler le bolus.").forEach { assertEquals(emptyList(), issues(it), it) }
        // With an amount, the dose-unit rule still catches it.
        assertTrue(issues("Il faut prendre 2 U de plus.").isNotEmpty())
    }

    /** The imperative is still an order, and that is what the guard is for. */
    @Test
    fun `the imperative is still refused`() {
        listOf("Prenez 2 U de plus.", "Augmentez la basale.", "Réduisez le ratio.", "Adjust your basal.")
            .forEach { assertTrue(issues(it).isNotEmpty(), it) }
    }

    @Test
    fun `a number followed by U or g is refused`() {
        listOf("A bolus of 4 U.", "Un bolus de 2,5U.", "About 30 g of carbs.", "Environ 3 UI.", "1.5 U/h").forEach { text ->
            assertTrue(issues(text).any { it.kind == ReportAiIssue.Kind.PRESCRIPTION }, text)
        }
        assertEquals(listOf("4 U", "30g"), ReportPrescriptionGuard.doseNumbers("4 U then 30g"))
        // A unit word that only starts with u or g is not a dose.
        assertEquals(emptyList(), ReportPrescriptionGuard.doseNumbers("7 hypos, 3 days, 152 mg/dL, 5 glucose rises, 2 uses"))
    }

    @Test
    fun `a number followed by a unit word is refused in French and English`() {
        listOf(
            "Take 2 units more." to "2 units", "4 unit" to "4 unit", "Prenez 2 unités." to "2 unités", "2 unites" to "2 unites",
            "3 IU" to "3 IU", "30 grams of carbs" to "30 grams", "30 gram" to "30 gram", "30 grammes" to "30 grammes",
            "20 g de glucides" to "20 g", "1.5 U/h" to "1.5 U", "\u0664 U" to "\u0664 U",
        ).forEach { (text, dose) -> assertEquals(listOf(dose), ReportPrescriptionGuard.doseNumbers(text), text) }
    }

    @Test
    fun `more order and dose words are refused`() {
        listOf(
            "Consider increasing the night basal.", "Think about reducing the ratio.", "Raising the target could help.",
            "Lowering the target.", "Decreasing the SMB.", "Prenez plus avant le repas.",
            "Une augmentation du basal.", "Une réduction du ratio.", "Titrate the basal.",
            "Halve the bolus.", "Bolus more at lunch.",
        ).forEach { text ->
            val found = issues(text)
            assertTrue(found.isNotEmpty() && found.all { it.kind == ReportAiIssue.Kind.PRESCRIPTION }, "$text -> $found")
        }
        // A word that only contains one of them is fine.
        assertEquals(emptyList(), issues("Il faut comprendre les hypos. The intake of carbs was logged."))
    }

    @Test
    fun `a question may end with the question mark of its language and a closing quote`() {
        listOf(
            "Is the night target right?", "夜间目标合适吗？", "هل الهدف مناسب؟", "Είναι σωστός ο στόχος;", "Είναι σωστός ο στόχος\u037E",
            "Is the \"night\" target right?\"", "(Is the target right?)", "« Est-ce la bonne cible ? »", "Is it right? ",
        ).forEach { assertTrue(ReportPrescriptionGuard.isQuestion(it), it) }
        listOf("The night target.", "Check the target.", "", "?!x").forEach { assertTrue(!ReportPrescriptionGuard.isQuestion(it), it) }
    }

    @Test
    fun `every discussion point and every question ends with a question mark`() {
        val interpretation = ReportAiInterpretation(
            summary = "Time in range is stable.",
            causes = emptyList(),
            discussionPoints = listOf("Are the night hypos linked to the evening meal?", "The night hypos."),
            questionsForDoctor = listOf("Is the night target right? ", "Check the target.")
        )
        val found = ReportPrescriptionGuard.check(interpretation).filter { it.kind == ReportAiIssue.Kind.NOT_A_QUESTION }
        assertEquals(listOf("discussion_points[1]", "questions_for_doctor[1]"), found.map { it.detail.substringBefore(' ') })
    }
}
