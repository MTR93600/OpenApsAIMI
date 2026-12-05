package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.resources.formatTemplate
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStringsValues
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService.Provider
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult.ErrorKind
import app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiModelResolver
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttp
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttpFailure
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttpRequest
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttpResponse
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiKeyValueCache
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `AiCoachingService.fetchTextResult` and the older `fetchText` side by side.
 *
 * Both entry points share one request path. These tests check three things with a fake HTTP seam,
 * so nothing here reaches a network:
 * - every error kind comes from the status or the transport error, never from reply words;
 * - the Ok path hands back the trimmed answer;
 * - `fetchText` still returns the exact string it always returned, for the same replies.
 *
 * No reply below is a 5xx, and no thrown message holds a word the retry policy treats as
 * temporary, so no test waits for a retry backoff.
 */
class AiCoachingServiceTextResultTest {

    /** Answers the Gemini model list, then the scripted replies in order, and keeps every request. */
    private class FakeHttp(
        private val replies: List<AimiHttpResponse> = emptyList(),
        private val failure: Throwable? = null,
        private val failureKind: AimiHttpFailure = AimiHttpFailure.OTHER,
    ) : AimiHttp {

        val requests = mutableListOf<AimiHttpRequest>()
        private var next = 0

        override fun execute(request: AimiHttpRequest): AimiHttpResponse {
            if (request.method == "GET") {
                return AimiHttpResponse(200, "OK", """{"models":[{"name":"models/gemini-flash-latest","supportedGenerationMethods":["generateContent"]}]}""")
            }
            requests += request
            failure?.let { throw it }
            return replies[minOf(next++, replies.lastIndex)]
        }

        override fun classify(error: Throwable): AimiHttpFailure = failureKind
    }

    /** A cache that never holds anything, so the Gemini resolver always asks the fake for its list. */
    private object EmptyCache : AimiKeyValueCache {
        override fun getString(store: String, key: String): String? = null
        override fun putString(store: String, key: String, value: String): Boolean = true
        override fun getLong(store: String, key: String, default: Long): Long = default
        override fun putLong(store: String, key: String, value: Long): Boolean = true
        override fun isFresh(store: String, key: String, ttlMs: Long): Boolean = false
    }

    /** Reads the generated English table, so the strings below are the real ones a user reads. */
    private object EnglishApsText : TextResolver {

        override fun gs(ref: TextRef): String = when (ref) {
            is TextRef.Literal    -> ref.text
            is TextRef.Named      -> {
                val template = ApsStringsValues.textOf(ref.name, null) ?: ref.name
                if (ref.args.isEmpty()) template else formatTemplate(template, ref.args)
            }

            is TextRef.AndroidRes -> "res:${ref.id}"
        }

        override fun gs(ref: TextRef, vararg args: Any?): String = gs(ref.withArgs(*args))

        override fun gsNotLocalised(ref: TextRef): String = gs(ref)
    }

    private fun service(http: FakeHttp) = AiCoachingService(
        rh = EnglishApsText,
        aapsLogger = NoOpAapsLogger,
        geminiModelResolver = GeminiModelResolver(EmptyCache, NoOpAapsLogger, http),
        aimiHttp = http,
    )

    private fun reply(code: Int, body: String?) = AimiHttpResponse(code, null, body)

    private fun openAiAnswer(text: String) = reply(200, """{"choices":[{"message":{"role":"assistant","content":"$text"}}]}""")
    private fun geminiAnswer(text: String) = reply(200, """{"candidates":[{"content":{"parts":[{"text":"$text"}],"role":"model"}}]}""")
    private fun claudeAnswer(text: String) = reply(200, """{"content":[{"type":"text","text":"$text"}],"stop_reason":"end_turn"}""")

    /** Runs both entry points on fresh fakes with the same replies. */
    private fun both(
        provider: Provider,
        replies: List<AimiHttpResponse> = emptyList(),
        failure: Throwable? = null,
        failureKind: AimiHttpFailure = AimiHttpFailure.OTHER,
        prompt: String = "prompt",
        key: String = "key",
        block: (result: LlmTextResult, text: String, resultHttp: FakeHttp, textHttp: FakeHttp) -> Unit,
    ) = runTest {
        val resultHttp = FakeHttp(replies, failure, failureKind)
        val textHttp = FakeHttp(replies, failure, failureKind)
        val result = service(resultHttp).fetchTextResult(prompt, key, provider)
        val text = service(textHttp).fetchText(prompt, key, provider)
        block(result, text, resultHttp, textHttp)
    }

    // ── Ok ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun openAiAnswerIsTrimmedAndTheSameInBothEntryPoints() =
        both(Provider.OPENAI, listOf(openAiAnswer("  hello  "))) { result, text, resultHttp, textHttp ->
            assertEquals(LlmTextResult.Ok("hello"), result)
            assertEquals("hello", text)
            assertEquals(textHttp.requests, resultHttp.requests)
        }

    @Test
    fun geminiAnswer() =
        both(Provider.GEMINI, listOf(geminiAnswer("hi gemini"))) { result, text, resultHttp, textHttp ->
            assertEquals(LlmTextResult.Ok("hi gemini"), result)
            assertEquals("hi gemini", text)
            assertEquals(textHttp.requests, resultHttp.requests)
        }

    @Test
    fun claudeAnswer() =
        both(Provider.CLAUDE, listOf(claudeAnswer("hi claude"))) { result, text, resultHttp, textHttp ->
            assertEquals(LlmTextResult.Ok("hi claude"), result)
            assertEquals("hi claude", text)
            assertEquals(textHttp.requests, resultHttp.requests)
        }

    @Test
    fun deepSeekAnswer() =
        both(Provider.DEEPSEEK, listOf(openAiAnswer("hi deepseek"))) { result, text, resultHttp, textHttp ->
            assertEquals(LlmTextResult.Ok("hi deepseek"), result)
            assertEquals("hi deepseek", text)
            assertEquals(textHttp.requests, resultHttp.requests)
        }

    @Test
    fun eachProviderIsSentToItsOwnServerWithItsOwnTimeouts() {
        val expected = mapOf(
            Provider.OPENAI to Triple("https://api.openai.com/v1/chat/completions", 15000, 30000),
            Provider.DEEPSEEK to Triple("https://api.deepseek.com/v1/chat/completions", 15000, 30000),
            Provider.CLAUDE to Triple("https://api.anthropic.com/v1/messages", 15000, 120000),
            Provider.GEMINI to Triple(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent?key=key", 15000, 60000
            ),
        )
        for ((provider, want) in expected) {
            val answer = when (provider) {
                Provider.GEMINI -> geminiAnswer("x")
                Provider.CLAUDE -> claudeAnswer("x")
                else            -> openAiAnswer("x")
            }
            both(provider, listOf(answer)) { _, _, resultHttp, _ ->
                val sent = resultHttp.requests.single()
                assertEquals(want, Triple(sent.url, sent.connectTimeoutMs, sent.readTimeoutMs), provider.name)
            }
        }
    }

    // ── Errors ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aBlankKeyIsNoKeyAndSendsNothing() =
        both(Provider.CLAUDE, key = " ") { result, text, resultHttp, textHttp ->
            assertEquals(LlmTextResult.Error(ErrorKind.NO_KEY), result)
            assertEquals("API key missing.", text)
            assertTrue(resultHttp.requests.isEmpty())
            assertTrue(textHttp.requests.isEmpty())
        }

    @Test
    fun aBlankPromptIsEmptyAndSendsNothing() =
        both(Provider.OPENAI, prompt = "  ") { result, text, resultHttp, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.EMPTY), result)
            assertEquals("Prompt is empty.", text)
            assertTrue(resultHttp.requests.isEmpty())
        }

    @Test
    fun aRefusedStatusIsHttp() =
        both(Provider.OPENAI, listOf(reply(401, """{"error":"bad key"}"""))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.HTTP), result)
            assertEquals("""OpenAI error (401): {"error":"bad key"}""", text)
        }

    @Test
    fun aDeepSeekRefusalIsHttp() =
        both(Provider.DEEPSEEK, listOf(reply(400, "bad request"))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.HTTP), result)
            assertEquals("DeepSeek error (400): bad request", text)
        }

    @Test
    fun aGeminiRefusalIsHttp() =
        both(Provider.GEMINI, listOf(reply(400, "bad request"))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.HTTP), result)
            assertEquals("Error: Gemini Error (400): bad request", text)
        }

    @Test
    fun status429IsQuota() =
        both(Provider.CLAUDE, listOf(reply(429, "slow down"))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.QUOTA), result)
            assertEquals("Claude error (429): slow down", text)
        }

    @Test
    fun geminiQuotaAfterItsFallbackModelIsQuota() =
        both(Provider.GEMINI, listOf(reply(429, "quota used"))) { result, text, resultHttp, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.QUOTA), result)
            assertEquals("Error: Gemini Error (429): quota used", text)
            // The first model and the fallback model were both asked, exactly as before.
            assertEquals(2, resultHttp.requests.size)
        }

    @Test
    fun aTransportFailureTheSeamCallsNoNetworkIsNoNetwork() =
        both(Provider.OPENAI, failure = IllegalStateException("no route to host"), failureKind = AimiHttpFailure.NO_NETWORK) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.NO_NETWORK), result)
            assertEquals("Error: no route to host", text)
        }

    @Test
    fun aTransportFailureTheSeamCallsTimeoutIsTimeout() =
        both(Provider.CLAUDE, failure = IllegalStateException("socket stuck"), failureKind = AimiHttpFailure.TIMEOUT) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.TIMEOUT), result)
            assertEquals("Error: socket stuck", text)
        }

    @Test
    fun anUnknownFailureIsHttp() =
        both(Provider.DEEPSEEK, failure = IllegalStateException("something odd"), failureKind = AimiHttpFailure.OTHER) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.HTTP), result)
            assertEquals("Error: something odd", text)
        }

    @Test
    fun aReplyThatCannotBeReadIsEmpty() =
        both(Provider.OPENAI, listOf(reply(200, "not json"))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.EMPTY), result)
            assertEquals("Could not read the OpenAI response.", text)
        }

    @Test
    fun aBlankAnswerIsEmpty() =
        both(Provider.OPENAI, listOf(openAiAnswer("   "))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.EMPTY), result)
            assertEquals("", text)
        }

    @Test
    fun aGeminiReplyBlockedBySafetyIsEmpty() =
        both(Provider.GEMINI, listOf(reply(200, """{"candidates":[{"finishReason":"SAFETY"}]}"""))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.EMPTY), result)
            assertEquals("Content blocked by Gemini safety filters.", text)
        }

    @Test
    fun aClaudeReplyWithoutTextIsEmpty() =
        both(Provider.CLAUDE, listOf(reply(200, """{"content":[],"stop_reason":"max_tokens"}"""))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Error(ErrorKind.EMPTY), result)
            assertEquals("Could not read the Claude response.", text)
        }

    @Test
    fun anAnswerThatReadsLikeAnErrorIsStillAnAnswer() =
        both(Provider.OPENAI, listOf(openAiAnswer("Error: the model says so"))) { result, text, _, _ ->
            assertEquals(LlmTextResult.Ok("Error: the model says so"), result)
            assertEquals("Error: the model says so", text)
        }
}
