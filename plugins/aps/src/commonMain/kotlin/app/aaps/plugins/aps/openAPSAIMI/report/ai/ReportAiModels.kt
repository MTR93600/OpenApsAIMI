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
 * @param evidenceValue the number the cause quotes. Once the answer has passed the checks, it is the value of the input
 * at [evidencePath], so the reference shown under the cause is the number of the report, not a rounding of it.
 * @param evidencePath where that number is in the input, as a dot path like `glucose.time_low_pct` or
 * `highlights[0].count`. The guard checks that the number really is there. Never shown: the screen and the PDF show a
 * readable label instead (`ReportAiTexts.referenceLabel`).
 */
data class ReportAiCause(val text: String, val evidenceValue: Double, val evidencePath: String)

/**
 * The language the AI must write in: the language of the report texts, which is the app language the screen uses.
 *
 * It is read from the report strings themselves (`aimi_report_ai_language_code` and `aimi_report_ai_language_name`),
 * so it is always the language the screen and the PDF are shown in, on Android and on iOS, also when the app language
 * is not the language of the phone.
 *
 * @param code the ISO 639-1 code, like `fr`
 * @param englishName the name of the language in English, like `French`, for the prompt
 */
data class ReportAiLanguage(val code: String, val englishName: String) {

    companion object {

        val ENGLISH = ReportAiLanguage("en", "English")
        val FRENCH = ReportAiLanguage("fr", "French")
    }
}

/** A validated interpretation with what the badge shows. */
data class ReportAiResult(
    val interpretation: ReportAiInterpretation,
    /** The provider, as a name people read (OpenAI, Gemini, DeepSeek, Claude). */
    val provider: String,
    val model: String,
    val generatedAtMs: Long,
    /** The language the answer was asked and checked in. */
    val language: ReportAiLanguage = ReportAiLanguage.ENGLISH,
    /** True when the input held the cycle or the condition numbers (the separate option was ticked and there were some). */
    val conditionsIncluded: Boolean = false
)

/** Why an answer was not accepted. The [detail] is English: it goes back to the AI and to the log, never to the screen. */
data class ReportAiIssue(val kind: Kind, val detail: String) {

    enum class Kind {

        /** The answer is not the JSON of the contract, breaks the plan of the contract, or is in the wrong language. */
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

        /** A discussion point or a question that quotes no number of the input: a generic text. */
        NO_NUMBER,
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
