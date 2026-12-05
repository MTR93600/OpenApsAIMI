package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.format.NumberFormatPlatform
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.takeWholeChars
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.advisor.data.AdvisorHistoryRepository
import app.aaps.plugins.aps.openAPSAIMI.aimiDeviceLanguageName
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiBehaviorFamilyId
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmHttpRetry
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult.ErrorKind
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmWorldConservativePreamble
import app.aaps.plugins.aps.openAPSAIMI.llm.claude.ClaudeModelResolver
import app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiModelResolver
import app.aaps.plugins.aps.openAPSAIMI.model.AimiAction
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttp
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttpFailure
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttpRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * `dd/MM` in the phone's own time zone, the stamp the history lines in the prompt have always shown.
 *
 * This replaces `SimpleDateFormat("dd/MM", Locale.US)`, which does not exist outside the JVM. Both
 * fields are all digits and zero padded, so `Locale.US` only ever pinned the calendar, and this
 * formatter is calendar independent by construction - the same reasoning as `aimiCsvTimestamp`.
 */
private val advisorHistoryDayMonth = LocalDateTime.Format {
    day(); char('/'); monthNumber()
}

/**
 * One decimal, dot separator, ties away from zero - what `String.format(Locale.US, "%.1f", v)` gave.
 *
 * These numbers go into the prompt an assistant reads, so the text has to stay the same. Ties away
 * from zero is what `%.1f` does, and a tie at one decimal is not reachable by a `Double` anyway.
 */
private fun promptFmt1(value: Double): String =
    NumberFormat.withDecimalsHalfUp(1).format(value, NumberFormatPlatform.SEPARATOR_DOT)

/** Three decimals, dot separator, ties away from zero - what `String.format(Locale.US, "%.3f", v)` gave. */
private fun promptFmt3(value: Double): String =
    NumberFormat.withDecimalsHalfUp(3).format(value, NumberFormatPlatform.SEPARATOR_DOT)

/**
 * =============================================================================
 * AI COACHING SERVICE
 * =============================================================================
 *
 * Interacts with OpenAI API to generate natural language coaching advice.
 * Sends its requests through [AimiHttp], the shared HTTP seam.
 * =============================================================================
 */
@SingleIn(AppScope::class)
class AiCoachingService @Inject constructor(
    private val rh: TextResolver,
    private val aapsLogger: AAPSLogger,
    private val geminiModelResolver: GeminiModelResolver,
    private val aimiHttp: AimiHttp,
) {

    /**
     * Joins the lines of [text] with nothing between them.
     *
     * The readers this replaces built their string with a `readLine()` loop and appended each line
     * without its line ending, so every line break in a body was dropped. The error text the user
     * finally reads is built from that string, so the joining has to stay exactly as it was.
     */
    private fun joinLines(text: String?): String =
        text?.split("\r\n", "\n", "\r")?.joinToString("") ?: ""

    enum class Provider { OPENAI, GEMINI, DEEPSEEK, CLAUDE }

    companion object {
        private const val OPENAI_URL = "https://api.openai.com/v1/chat/completions"

        private const val OPENAI_MODEL = "gpt-5.4-mini" // Efficient current GA tier for coaching (gpt-4o-mini is legacy)



        // DeepSeek Chat (OpenAI-compatible)
        private const val DEEPSEEK_URL = "https://api.deepseek.com/v1/chat/completions"
        private const val DEEPSEEK_MODEL = "deepseek-chat"

        /** The Gemini model `callGemini` asks first, as a label. Kept apart so the call itself is not touched. */
        private const val GEMINI_PREFERRED_MODEL_LABEL = "gemini-flash-latest"

        private const val CLAUDE_URL = "https://api.anthropic.com/v1/messages"

        /** HTTP status for "too many requests": the quota or the rate limit is used up. */
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }

    /**
     * The model a request to [provider] asks for, for a label only (the AI badge of the report). Read only: the calls
     * below keep their own constants. For Gemini this is the model asked first; `GeminiModelResolver` can pick
     * another one, so the label may differ from the model that answered.
     */
    fun requestedModelName(provider: Provider): String = when (provider) {
        Provider.OPENAI   -> OPENAI_MODEL
        Provider.GEMINI   -> GEMINI_PREFERRED_MODEL_LABEL
        Provider.DEEPSEEK -> DEEPSEEK_MODEL
        Provider.CLAUDE   -> ClaudeModelResolver.current()
    }

    /**
     * Fetch advice asynchronously.
     */
    internal suspend fun fetchAdvice(
        context: AdvisorContext,
        report: AdvisorReport,
        apiKey: String,
        provider: Provider,
        history: List<AdvisorHistoryRepository.AdvisorActionLog> = emptyList(),
        includeRichOref: Boolean = true,
        causalInsights: List<AimiBehaviorCausalInsight> = emptyList(),
    ): String = withContext(aapsIoDispatcher) {
        if (apiKey.isBlank()) return@withContext rh.gs(ApsStrings.aimi_coach_svc_missing_key, provider.name)

        try {
            val prompt = buildPrompt(context, report, history, includeRichOref, causalInsights)

            return@withContext callProvider(provider, apiKey, prompt).legacyText()

        } catch (e: Exception) {
            e.printStackTrace()
            return@withContext rh.gs(ApsStrings.aimi_coach_svc_connection_error, provider.name, e.message)
        }
    }

    /**
     * Simple text generation for Context Module.
     *
     * @param prompt Complete prompt (system + user message)
     * @param apiKey API key for the provider
     * @param provider Which LLM provider to use
     * @return Generated text or error message
     *
     * The answer and an error are both a plain string here, so a caller cannot tell them apart
     * without reading the words. New code uses [fetchTextResult], which says it as data.
     */
    suspend fun fetchText(
        prompt: String,
        apiKey: String,
        provider: Provider
    ): String = withContext(aapsIoDispatcher) {
        if (apiKey.isBlank()) return@withContext rh.gs(ApsStrings.aimi_coach_svc_missing_key_simple)
        if (prompt.isBlank()) return@withContext rh.gs(ApsStrings.aimi_coach_svc_empty_prompt)

        try {
            return@withContext callProvider(provider, apiKey, prompt).legacyText()
        } catch (e: Exception) {
            e.printStackTrace()
            return@withContext rh.gs(ApsStrings.aimi_coach_svc_generic_error, e.message)
        }
    }

    /**
     * The same request as [fetchText] - same provider, model, body, timeouts and retries - with
     * the answer and the error kept apart.
     *
     * @return [LlmTextResult.Ok] with the trimmed answer, or [LlmTextResult.Error] with the reason.
     *   The reason comes from the HTTP status or from the transport error, never from the words of
     *   a reply.
     */
    suspend fun fetchTextResult(
        prompt: String,
        apiKey: String,
        provider: Provider
    ): LlmTextResult = withContext(aapsIoDispatcher) {
        if (apiKey.isBlank()) return@withContext LlmTextResult.Error(ErrorKind.NO_KEY)
        if (prompt.isBlank()) return@withContext LlmTextResult.Error(ErrorKind.EMPTY)

        try {
            when (val outcome = callProvider(provider, apiKey, prompt)) {
                is CallOutcome.Answer  ->
                    if (outcome.text.isBlank()) LlmTextResult.Error(ErrorKind.EMPTY) else LlmTextResult.Ok(outcome.text)

                is CallOutcome.Refused -> LlmTextResult.Error(outcome.kind)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.warn(LTag.AIMI, "[AIMI_LLM] ${provider.name} request failed: ${e.message?.takeWholeChars(140)}")
            LlmTextResult.Error(errorKindOf(e))
        }
    }

    /**
     * What one provider call gave back, before it is turned into the shape a caller wants.
     *
     * A call that could not reach the server, and a refusal that was still worth retrying, throw
     * instead; see [errorKindOf].
     */
    private sealed interface CallOutcome {

        /** The model's answer, trimmed. It can be blank. */
        data class Answer(val text: String) : CallOutcome

        /**
         * The server answered, but there is no answer to give: a refused status, or a reply that
         * could not be read. [legacyText] is the exact string [fetchText] and [fetchAdvice] have
         * always returned for this case.
         */
        data class Refused(val kind: ErrorKind, val legacyText: String) : CallOutcome
    }

    /** The string [fetchText] and [fetchAdvice] return for this outcome. */
    private fun CallOutcome.legacyText(): String = when (this) {
        is CallOutcome.Answer  -> text
        is CallOutcome.Refused -> legacyText
    }

    /**
     * A refused HTTP status, thrown so that `LlmHttpRetry` can retry it or the Gemini call can switch
     * model. The message is the same text a plain `Exception` carried before, because the retry policy
     * and the error string a user reads are both built from it. [code] lets [errorKindOf] read the
     * status without reading the message.
     */
    private class LlmHttpStatusException(val code: Int, message: String) : Exception(message)

    /** The reason for a call that threw, from its status or from the platform's transport error. */
    private fun errorKindOf(e: Exception): ErrorKind =
        if (e is LlmHttpStatusException) {
            statusKind(e.code)
        } else {
            when (aimiHttp.classify(e)) {
                AimiHttpFailure.NO_NETWORK -> ErrorKind.NO_NETWORK
                AimiHttpFailure.TIMEOUT    -> ErrorKind.TIMEOUT
                AimiHttpFailure.OTHER      -> ErrorKind.HTTP
            }
        }

    /** HTTP 429 is the quota or rate limit; any other refused status is a plain HTTP error. */
    private fun statusKind(code: Int): ErrorKind = if (code == HTTP_TOO_MANY_REQUESTS) ErrorKind.QUOTA else ErrorKind.HTTP

    /** Sends [prompt] to [provider]. One switch, shared by every public entry point. */
    private fun callProvider(provider: Provider, apiKey: String, prompt: String): CallOutcome =
        when (provider) {
            Provider.GEMINI -> callGemini(apiKey, prompt)
            Provider.DEEPSEEK -> callDeepSeek(apiKey, prompt)
            Provider.CLAUDE -> callClaude(apiKey, prompt)
            else -> callOpenAI(apiKey, prompt)
        }

    private fun callOpenAI(apiKey: String, prompt: String): CallOutcome = LlmHttpRetry.withTransientRetry(aapsLogger) {
        // GPT-5.x requires max_completion_tokens (it rejects the legacy max_tokens).
        val jsonBody = buildOpenAiJson(prompt, OPENAI_MODEL, "max_completion_tokens", 4096)
        val httpResponse = aimiHttp.execute(
            AimiHttpRequest(
                url = OPENAI_URL,
                method = "POST",
                connectTimeoutMs = 15000,
                readTimeoutMs = 30000,
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Authorization" to "Bearer $apiKey"
                ),
                body = jsonBody.toString()
            )
        )

        val responseCode = httpResponse.code
        if (responseCode == 200) {
            parseOpenAiResponse(joinLines(httpResponse.body))
        } else {
            // Whatever the server said about the refusal
            val err = joinLines(httpResponse.body)
            if (LlmHttpRetry.isTransientStatus(responseCode)) throw LlmHttpStatusException(responseCode, "OpenAI Error ($responseCode): $err")
            CallOutcome.Refused(statusKind(responseCode), rh.gs(ApsStrings.aimi_coach_svc_error_openai, responseCode, err))
        }
    }

    private fun callGemini(apiKey: String, prompt: String): CallOutcome {
        // 1. Try Preferred Model (efficient flash tier; durable *-latest alias tracks current GA)
        val primaryModel = geminiModelResolver.resolveGenerateContentModel(apiKey, "gemini-flash-latest")

        try {
            // Transient overload (503/UNAVAILABLE) is retried with bounded backoff on the same model.
            return LlmHttpRetry.withTransientRetry(aapsLogger) { executeGeminiRequest(apiKey, prompt, primaryModel) }
        } catch (e: Exception) {
            // 2. Quota (429) OR still-overloaded after retries → fallback to the resilient flash alias (also retried).
            if (LlmHttpRetry.isQuota(e) || LlmHttpRetry.isTransient(e)) {
                val fallbackModel = "gemini-flash-latest" // Durable flash alias (current GA)
                aapsLogger.warn(LTag.AIMI, "[AIMI_GEMINI] ⚠️ $primaryModel failed (${e.message?.takeWholeChars(80)}). Fallback to $fallbackModel")
                return LlmHttpRetry.withTransientRetry(aapsLogger) { executeGeminiRequest(apiKey, prompt, fallbackModel) }
            }
            throw e // Re-throw other errors
        }
    }

    private fun executeGeminiRequest(
        apiKey: String,
        prompt: String,
        modelId: String
    ): CallOutcome {
        val urlStr = geminiModelResolver.getGenerateContentUrl(modelId, apiKey)

        // Same keys, same values and the same order the org.json builder wrote: the content block
        // names its parts before its role, and the generation config comes after the contents.
        val root = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                            put("role", "user")
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.7)
                    put("maxOutputTokens", 4096)
                }
            )
        }

        val httpResponse = aimiHttp.execute(
            AimiHttpRequest(
                url = urlStr,
                method = "POST",
                connectTimeoutMs = 15000,
                readTimeoutMs = 60000,
                headers = mapOf("Content-Type" to "application/json"),
                body = root.toString()
            )
        )

        val responseCode = httpResponse.code
        if (responseCode == 200) {
            return parseGeminiResponse(joinLines(httpResponse.body))
        } else {
             val err = joinLines(httpResponse.body)
             throw LlmHttpStatusException(responseCode, "Gemini Error ($responseCode): $err")
        }
    }

    private fun buildPrompt(
        ctx: AdvisorContext,
        report: AdvisorReport,
        history: List<AdvisorHistoryRepository.AdvisorActionLog>,
        includeRichOref: Boolean,
        causalInsights: List<AimiBehaviorCausalInsight>,
    ): String {
        val sb = StringBuilder()
        val deviceLang = aimiDeviceLanguageName()

        // Persona
        sb.append("You are AIMI, an expert 'Certified Diabetes Educator' specializing in Automated Insulin Delivery (AID).\n")
        sb.append("Your Goal: Analyze the patient's recent glucose & insulin data to identify patterns and suggest specific algorithm tuning.\n")
        sb.append("Tone: Professional, encouraging, precise, and safety-first.\n\n")
        sb.append(LlmWorldConservativePreamble.FOR_NARRATIVE)
        sb.append("\n\n")

        // 0.5 STABILITY CONTEXT (History)
        sb.append("--- HISTORY & STABILITY CONTEXT ---\n")
        if (history.isNotEmpty()) {
            sb.append("Recent changes made by the user:\n")
            history.take(5).forEach {
                val date = advisorHistoryDayMonth.format(
                    Instant.fromEpochMilliseconds(it.timestamp).toLocalDateTime(TimeZone.currentSystemDefault())
                )
                sb.append("- [$date] ${it.description} (${it.oldValue} -> ${it.newValue})\n")
            }
            sb.append("CRITICAL: If a structured parameter was recently changed (last 3-5 days), AVOID suggesting further contradictory changes to it unless safety is at risk. Allow time for the change to work.\n\n")
        } else {
            sb.append("No recent changes recorded. You may suggest bold adjustments if necessary.\n\n")
        }

        // 1. Context: Metrics
        sb.append("--- PATIENT METRICS (Advisor period) ---\n")
        // "unknown" is written out on purpose: the model must never read a missing number as a fact.
        val unknown = "unknown"
        fun percentOrUnknown(value: Double?): String = value?.let { "${(it * 100).roundToInt()}%" } ?: unknown
        sb.append("Score: ${report.overallScore ?: unknown}/10 | GMI-style index: ${ctx.metrics.gmi?.let { promptFmt1(it) } ?: unknown}\n")
        sb.append("TIR (70-180): ${percentOrUnknown(ctx.metrics.tir70_180)}\n")
        sb.append("Hypo (<70): ${percentOrUnknown(ctx.metrics.timeBelow70)} | Severe (<54): ${percentOrUnknown(ctx.metrics.timeBelow54)}\n")
        sb.append("Hyper (>180): ${percentOrUnknown(ctx.metrics.timeAbove180)}\n")
        sb.append("Mean Glucose: ${ctx.metrics.meanBg?.roundToInt() ?: unknown} mg/dL\n")
        sb.append("Total Daily Dose (TDD): ${ctx.metrics.tdd?.roundToInt() ?: unknown} U\n")
        val basalPct = ctx.metrics.basalPercent?.let { (it * 100).roundToInt() }
        sb.append("Basal/Bolus Split: ${basalPct?.let { "$it% Basal | ${100 - it}% Bolus" } ?: unknown}\n\n")

        report.orefAnalysis?.let { oref ->
            sb.append(oref.toPromptSection())
            sb.append("CRITICAL: Treat this block as factual telemetry + heuristics only; do not invent LGBM percentages.\n\n")
            if (includeRichOref) {
                sb.append(oref.toCoachUserInsightsSection())
                sb.append("\n")
            }
        }

        // 1.5 Context: Active Profile & Preferences
        sb.append("--- ACTIVE PROFILE & SETTINGS ---\n")
        sb.append("Max SMB: ${ctx.prefs.maxSmb} U\n")
        sb.append("ISF: ${ctx.profile.isf} mg/dL/U\n")
        sb.append("IC Ratio: ${ctx.profile.icRatio} g/U\n")
        sb.append("Basal (Night): ${ctx.profile.nightBasal} U/h\n")
        sb.append("Total Basal (Profile): ${ctx.profile.totalBasal} U/day\n")
        sb.append("DIA (Profile): ${ctx.profile.dia} h\n")
        sb.append("Target BG: ${ctx.profile.targetBg} mg/dL\n")
        sb.append("Unified reactivity factor: ${promptFmt3(ctx.prefs.unifiedReactivityFactor)}\n")
        if (ctx.prefs.autodriveEnabled) {
            sb.append(
                "AutoDrive: enabled | autodrive max basal pref: ${ctx.prefs.autodriveMaxBasal} U/h | MPC insulin/kg/5min step: ${promptFmt3(ctx.prefs.mpcInsulinUPerKgPerStep)}\n",
            )
        } else {
            sb.append("AutoDrive: off (per preference)\n")
        }
        sb.append("\n")

        if (causalInsights.isNotEmpty()) {
            sb.append("--- FAMILY-LEVEL CAUSAL MAP ---\n")
            sb.append(
                formatAimiBehaviorCausalInsightsForCoach(
                    insights = causalInsights,
                    familyTitle = { familyId ->
                        when (familyId) {
                            AimiBehaviorFamilyId.Protection -> "Protection vs correction"
                            AimiBehaviorFamilyId.MealCapture -> "Meal capture and fast rises"
                            AimiBehaviorFamilyId.Stability -> "Stability and damping"
                            AimiBehaviorFamilyId.Physio -> "Physio influence"
                            AimiBehaviorFamilyId.Autonomy -> "Autonomy"
                        }
                    },
                ),
            )
            sb.append("\n\n")
        }

        // 2. PKPD Context
        if (ctx.pkpdPrefs.pkpdEnabled) {
             sb.append("--- PKPD (adaptive) ---\n")
             // Learned values. The learner starts from the profile insulin and stays close to it.
             sb.append("Learned DIA: ${ctx.pkpdPrefs.learnedDiaH} h\n")
             sb.append("Learned peak time: ${ctx.pkpdPrefs.learnedPeakMin} min\n")
             // smbTailDamping is the effective runtime value (raw ≤ 0.55 is rewritten to 0.85 neutral at runtime).
             sb.append("ISF fusion max: x${ctx.pkpdPrefs.isfFusionMaxFactor} | SMB tail damping (effective runtime): ${ctx.pkpdPrefs.smbTailDamping}\n\n")
        }

        // 3. System Observations (Recommendations + PKPD)
        sb.append("--- SYSTEM OBSERVATIONS ---\n")
        if (report.recommendations.isNotEmpty()) {
            report.recommendations.forEach {
                val title = try { rh.gs(it.title) } catch (e: Exception) { "Issue" }
                val desc = formatRecommendationDescription(it)
                sb.append("- [Priority ${it.priority}] $title: $desc\n")
            }
        } else {
            sb.append("- No specific algorithmic issues detected.\n")
        }
        sb.append("\n")

        // 4. Instructions
        sb.append("--- COACHING TASK ---\n")
        sb.append("Respond in '$deviceLang'. Structure your answer exactly as follows:\n")
        sb.append("1. 🔍 **Diagnostics**: Main glycemic patterns (night vs day, post-meal, basal-heavy split).\n")
        sb.append("2. 📉 **Root Cause**: Link to levers — ISF/IC/basal segments, profile DIA, PKPD DIA/peak/damping, unified reactivity, AutoDrive MPC — using ONLY facts from metrics, OREF block, PKPD snapshot, and SYSTEM OBSERVATIONS. Do not invent model percentages.\n")
        sb.append("3. 🛠️ **Action Plan**: 2–4 prudent, clinician-supervised steps. When OREF priority is HYPO, prioritize reducing aggressiveness (ISF/basal/MPC) before chasing hyper fixes. When HYPER dominates and hypos are rare, mention IC verification and PKPD DIA/peak before large basal moves.\n")
        sb.append("4. **Tuning direction (no doses)**: For each relevant domain (ISF, IC, basal, PKPD DIA, peak, damping, MPC), state at most ONE cautious direction. Directions must match context (e.g. higher vs lower ISF, increase vs decrease damping/MPC headroom)—never assume everything should only go \"up\".\n")
        sb.append("\nConstraints: Under ~220 words; safety-first; emojis optional; end with a short reminder to confirm with a clinician.\n")
        sb.append("Do not output numeric dose targets, unit amounts, or specific profile values to apply — directions and reasoning only.\n")

        return sb.toString()
    }

    private fun formatRecommendationDescription(rec: AimiRecommendation): String {
        if (rec.description == TextRef.Literal("")) {
            val act = rec.action
            return when (act) {
                is AimiAction.PreferenceUpdate -> act.reason
                else -> rec.descriptionArgs.joinToString(" ").ifBlank { "(plugin suggestion — see apply action if shown)" }
            }
        }
        return try {
            if (rec.descriptionArgs.isNotEmpty()) {
                rh.gs(rec.description, *rec.descriptionArgs.toTypedArray())
            } else {
                rh.gs(rec.description)
            }
        } catch (e: Exception) {
            ""
        }
    }

    // Builds the shared OpenAI-compatible body (model + messages + token limit). The token-limit key is
    // named by the caller because it differs by provider: GPT-5.x rejects `max_tokens` and requires
    // `max_completion_tokens`, whereas DeepSeek (older OpenAI-compatible spec) expects `max_tokens`.
    private fun buildOpenAiJson(prompt: String, model: String, tokenLimitKey: String, tokenLimit: Int): JsonObject =
        buildJsonObject {
            put("model", model)
            // Unified: Prompt contains the full persona and instructions.
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", prompt)
                        }
                    )
                }
            )
            put(tokenLimitKey, tokenLimit)
        }

    private fun parseOpenAiResponse(jsonStr: String): CallOutcome {
        return try {
            val root = Json.parseToJsonElement(jsonStr).jsonObject
            CallOutcome.Answer(
                root.getValue("choices").jsonArray[0].jsonObject
                    .getValue("message").jsonObject
                    .getValue("content").jsonPrimitive.content.trim()
            )
        } catch (e: Exception) {
            CallOutcome.Refused(ErrorKind.EMPTY, rh.gs(ApsStrings.aimi_coach_svc_read_error_openai))
        }
    }

    private fun parseGeminiResponse(jsonStr: String): CallOutcome {
        return try {
            val root = Json.parseToJsonElement(jsonStr).jsonObject
            val candidate = root.getValue("candidates").jsonArray[0].jsonObject
            val parts = candidate.getValue("content").jsonObject.getValue("parts").jsonArray
            CallOutcome.Answer(parts[0].jsonObject.getValue("text").jsonPrimitive.content.trim())
        } catch (e: Exception) {
             // Fallback for safety blocked. The kind is EMPTY either way; the words only pick the legacy text.
             val legacy = if (jsonStr.contains("finishReason")) rh.gs(ApsStrings.aimi_coach_svc_gemini_blocked) else rh.gs(ApsStrings.aimi_coach_svc_read_error_gemini)
             CallOutcome.Refused(ErrorKind.EMPTY, legacy)
        }
    }

    private fun callDeepSeek(apiKey: String, prompt: String): CallOutcome = LlmHttpRetry.withTransientRetry(aapsLogger) {
        // DeepSeek uses the OpenAI-compatible format, with the legacy max_tokens parameter.
        val jsonBody = buildOpenAiJson(prompt, DEEPSEEK_MODEL, "max_tokens", 4096)

        val httpResponse = aimiHttp.execute(
            AimiHttpRequest(
                url = DEEPSEEK_URL,
                method = "POST",
                connectTimeoutMs = 15000,
                readTimeoutMs = 30000,
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Authorization" to "Bearer $apiKey"
                ),
                body = jsonBody.toString()
            )
        )

        val responseCode = httpResponse.code
        if (responseCode == 200) {
            parseOpenAiResponse(joinLines(httpResponse.body)) // Same format
        } else {
            val err = joinLines(httpResponse.body)
            if (LlmHttpRetry.isTransientStatus(responseCode)) throw LlmHttpStatusException(responseCode, "DeepSeek Error ($responseCode): $err")
            CallOutcome.Refused(statusKind(responseCode), rh.gs(ApsStrings.aimi_coach_svc_error_deepseek, responseCode, err))
        }
    }

    private fun callClaude(apiKey: String, prompt: String): CallOutcome = LlmHttpRetry.withTransientRetry(aapsLogger) {
        // Claude expects a messages array with role/content.
        val jsonBody = buildJsonObject {
            put("model", ClaudeModelResolver.current())
            put("max_tokens", 8192) // thinking tokens count in this limit on newer Claude models
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", prompt)
                        }
                    )
                }
            )
        }

        val httpResponse = aimiHttp.execute(
            AimiHttpRequest(
                url = CLAUDE_URL,
                method = "POST",
                connectTimeoutMs = 15000,
                readTimeoutMs = 120000, // Sonnet 5 / Fable 5.1 can take more than 60 s on long coaching prompts
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "x-api-key" to apiKey,
                    "anthropic-version" to "2023-06-01"
                ),
                body = jsonBody.toString()
            )
        )

        val responseCode = httpResponse.code
        if (responseCode == 200) {
            parseClaudeResponse(joinLines(httpResponse.body))
        } else {
            val err = joinLines(httpResponse.body)
            // 503/529/500… → throw so it is retried with backoff; other errors surface as-is.
            if (LlmHttpRetry.isTransientStatus(responseCode)) throw LlmHttpStatusException(responseCode, "Claude Error ($responseCode): $err")
            CallOutcome.Refused(statusKind(responseCode), rh.gs(ApsStrings.aimi_coach_svc_error_claude, responseCode, err))
        }
    }

    private fun parseClaudeResponse(jsonStr: String): CallOutcome {
        return try {
            val root = Json.parseToJsonElement(jsonStr).jsonObject
            CallOutcome.Answer(ClaudeModelResolver.extractText(root))
        } catch (e: Exception) {
            CallOutcome.Refused(ErrorKind.EMPTY, rh.gs(ApsStrings.aimi_coach_svc_read_error_claude))
        }
    }
}
