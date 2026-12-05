package app.aaps.plugins.aps.openAPSAIMI.report.ai

/**
 * Checks the causes against the plan of the contract (`ReportAiPrompt`). Pure: no clock, no network.
 *
 * - Each cause cites a number from a different section of the input: the first key of its `evidence_path`
 *   (`glucose`, `derived`, `insulin`, `highlights`...) is never the same twice.
 * - A cause never names a factor that is not in the data ([NOT_IN_DATA_WORDS]: activity, digestion, stress, sleep,
 *   illness, French and English). Such a factor may only be asked about in a question for the doctor.
 *
 * Like the other guards this is a best-effort filter of the text, not a proof.
 */
object ReportPlanGuard {

    /** Words of factors that are not in the data, lower case, whole words. French and English. */
    val NOT_IN_DATA_WORDS: List<String> = listOf(
        // English
        "activity", "exercise", "sport", "digestion", "stress", "stressed", "sleep", "sleeping", "illness", "sick",
        // French ("digestion", "sport" and "stress" are the same words as in English)
        "activité", "exercice", "stressé", "sommeil", "maladie", "malade",
    )

    /** Every problem of the causes of [interpretation]. Empty when they pass. */
    fun check(interpretation: ReportAiInterpretation): List<ReportAiIssue> = buildList {
        val seen = mutableMapOf<String, Int>()
        interpretation.causes.forEachIndexed { i, cause ->
            val section = section(cause.evidencePath)
            val first = seen[section]
            if (first != null) {
                add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i] cites the section '$section' like causes[$first], each cause must cite a different section of INPUT"))
            } else {
                seen[section] = i
            }
            val lower = cause.text.lowercase()
            NOT_IN_DATA_WORDS.filter { ReportPrescriptionGuard.containsWord(lower, it) }.forEach { word ->
                add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i]: '$word' is not in the data, it may only appear in a question for the doctor"))
            }
        }
    }

    /** The first key of [path]: `glucose` for `glucose.time_low_pct`, `highlights` for `highlights[0].count`. */
    fun section(path: String): String = path.trim().substringBefore('.').substringBefore('[')
}
