package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/**
 * The AI service the interpretation is asked from, as the user set it in the AI settings.
 *
 * @param provider the provider as a name people read, for the badge
 * @param model the model asked, for the badge and the cache
 * @param ask sends one prompt. In the app this is `AiCoachingService.fetchTextResult` with the key of the provider;
 * in tests a fake. It must never be called while the setting is off: [ReportAiInterpreter] is only reached from the
 * button, and the button is only there when the setting is on.
 */
class ReportAiBackend(val provider: String, val model: String, val ask: suspend (prompt: String) -> LlmTextResult)

/**
 * Asks the AI to interpret one report, checks the answer and keeps validated answers in memory.
 *
 * Flow: the first answer is read and checked by [ReportNumberGuard], [ReportPrescriptionGuard], [ReportPlanGuard] and
 * [ReportLanguageGuard]. If it fails, the
 * AI is asked ONE more time with the list of problems. If that second answer fails too, the outcome is
 * [ReportAiOutcome.Rejected] and the screen hides the AI text. A service error (no key, no network, quota) is
 * [ReportAiOutcome.Failed] at once, with no second request. The factual report never depends on any of this.
 *
 * Cache: a validated result is kept for the life of this object, by the exact input text, provider, model and
 * language. The same report asked again gives the same text and costs no request. Refused answers and errors are not
 * kept, so the button can be pressed again.
 *
 * @param backend read on every press, so a change of provider in the settings is used at once
 * @param now the clock, for the date of the badge
 * @param log gets one English line per refused answer, for the log. Never shown.
 */
class ReportAiInterpreter(
    private val backend: () -> ReportAiBackend,
    private val now: () -> Long,
    private val log: (String) -> Unit = {}
) {

    private data class CacheKey(val input: String, val provider: String, val model: String, val language: ReportAiLanguage)

    private val mutex = Mutex()
    private val cache = mutableMapOf<CacheKey, ReportAiResult>()

    /**
     * The refusals of the last press of "ask again", by report.
     *
     * Cleared as soon as an answer passes. Without this the first attempt of every press sent the
     * very same prompt as the first press ever, so two API calls were paid for an answer that
     * could not improve.
     */
    private val lastIssues = mutableMapOf<CacheKey, List<ReportAiIssue>>()

    /**
     * Interprets [report], answering in [language]: the language of the report texts.
     *
     * @param includeConditions true only when the person ticked the option to send the cycle and condition numbers
     */
    suspend fun interpret(report: AimiReport, language: ReportAiLanguage, includeConditions: Boolean = false): ReportAiOutcome {
        val input = ReportLlmInput.build(report, includeConditions)
        val inputText = ReportLlmInput.text(input)
        val service = backend()
        val key = CacheKey(inputText, service.provider, service.model, language)
        mutex.withLock { cache[key] }?.let { return ReportAiOutcome.Validated(it) }

        // Kept across presses of "ask again": the first attempt of the second press used to send a
        // prompt identical byte for byte to the very first one, so the same answer came back and
        // the card never recovered. The refusals of the previous press now go into the prompt.
        var issues = mutex.withLock { lastIssues[key] }.orEmpty()
        repeat(MAX_REQUESTS) { attempt ->
            val answer = when (val reply = service.ask(ReportAiPrompt.build(inputText, language, issues))) {
                is LlmTextResult.Error -> return ReportAiOutcome.Failed(reply.kind)
                is LlmTextResult.Ok    -> reply.text
            }
            val checked = check(answer, input, language)
            if (checked is Checked.Passed) {
                val result = ReportAiResult(checked.interpretation, service.provider, service.model, now(), language, ReportLlmInput.hasConditions(input))
                mutex.withLock {
                    cache[key] = result
                    lastIssues.remove(key)
                }
                return ReportAiOutcome.Validated(result)
            }
            issues = (checked as Checked.Refused).issues
            mutex.withLock { lastIssues[key] = issues }
            log("AIMI report AI answer ${attempt + 1} refused: ${issues.joinToString("; ") { it.detail }}")
        }
        return ReportAiOutcome.Rejected(issues)
    }

    /** What the checks say about one answer. */
    sealed interface Checked {

        data class Passed(val interpretation: ReportAiInterpretation) : Checked

        data class Refused(val issues: List<ReportAiIssue>) : Checked
    }

    companion object {

        /** The first request and the one second request after a refused answer. */
        const val MAX_REQUESTS = 2

        /**
         * Reads [answer] and runs every guard on it against [input] and [language]. A guard that fails with an
         * exception refuses the answer: a text the guards could not read is never shown, and the user sees "could not
         * be read" rather than a service error.
         *
         * In a passed answer, the number of each cause is the value of the input at its path (see
         * [ReportAiCause.evidenceValue]).
         */
        fun check(answer: String, input: JsonObject, language: ReportAiLanguage): Checked =
            try {
                when (val parsed = ReportAiPrompt.parse(answer)) {
                    is ReportAiPrompt.Parsed.Bad -> Checked.Refused(parsed.issues)
                    is ReportAiPrompt.Parsed.Ok  -> {
                        val ai = parsed.interpretation
                        val issues = ReportNumberGuard.check(ai, input) + ReportPrescriptionGuard.check(ai) +
                            ReportPlanGuard.check(ai, input) + ReportLanguageGuard.check(ai, language)
                        if (issues.isEmpty()) Checked.Passed(withInputValues(ai, input)) else Checked.Refused(issues)
                    }
                }
            } catch (e: Exception) {
                Checked.Refused(listOf(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "the answer could not be checked (${e::class.simpleName}), write it again with plain text and digits 0-9")))
            }

        private fun withInputValues(ai: ReportAiInterpretation, input: JsonObject): ReportAiInterpretation =
            ai.copy(causes = ai.causes.map { cause -> cause.copy(evidenceValue = ReportNumberGuard.valueAt(input, cause.evidencePath.trim()) ?: cause.evidenceValue) })
    }
}
