package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult

/** The four blocks the AI must answer with. See `ReportAiPrompt`. */
data class ReportAiInterpretation(
    val summary: String,
    val causes: List<ReportAiCause>,
    val discussionPoints: List<String>,
    val questionsForDoctor: List<String>
) {

    /** Every text of the answer, each with the name of its place, for the guards. */
    val texts: List<Pair<String, String>>
        get() = buildList {
            add("summary" to summary)
            causes.forEachIndexed { i, cause -> add("causes[$i].text" to cause.text) }
            discussionPoints.forEachIndexed { i, point -> add("discussion_points[$i]" to point) }
            questionsForDoctor.forEachIndexed { i, question -> add("questions_for_doctor[$i]" to question) }
        }
}

/**
 * One possible cause, with the number of the input it rests on.
 *
 * @param evidenceValue the number the cause quotes
 * @param evidencePath where that number is in the input, as a dot path like `glucose.time_low_pct` or
 * `highlights[0].count`. The guard checks that the number really is there.
 */
data class ReportAiCause(val text: String, val evidenceValue: Double, val evidencePath: String)

/** A validated interpretation with what the badge shows. */
data class ReportAiResult(
    val interpretation: ReportAiInterpretation,
    /** The provider, as a name people read (OpenAI, Gemini, DeepSeek, Claude). */
    val provider: String,
    val model: String,
    val generatedAtMs: Long
)

/** Why an answer was not accepted. The [detail] is English: it goes back to the AI and to the log, never to the screen. */
data class ReportAiIssue(val kind: Kind, val detail: String) {

    enum class Kind {

        /** The answer is not the JSON of the contract. */
        FORMAT,

        /** A number that is not in the input, and is not a rounding or a conversion of one. */
        NUMBER,

        /** A number written as a word ("two thirds", "half"), which the number check can not read. */
        NUMBER_WORD,

        /** The number of a cause is not the number at its `evidence_path`. */
        EVIDENCE,

        /** Advice to change a treatment: an order or dose verb, or a number with U or g. */
        PRESCRIPTION,

        /** A discussion point or a question that does not end with a question mark. */
        NOT_A_QUESTION,
    }
}

/** How one press of the button ended. */
sealed interface ReportAiOutcome {

    /** The answer passed every check. */
    data class Validated(val result: ReportAiResult) : ReportAiOutcome

    /** Two answers in a row failed the checks: the AI text is hidden. [issues] are those of the second answer. */
    data class Rejected(val issues: List<ReportAiIssue>) : ReportAiOutcome

    /** No answer: no key, no network, quota, or an error of the service. */
    data class Failed(val kind: LlmTextResult.ErrorKind) : ReportAiOutcome
}
