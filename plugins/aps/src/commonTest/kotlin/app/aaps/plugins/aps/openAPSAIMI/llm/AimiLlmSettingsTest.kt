package app.aaps.plugins.aps.openAPSAIMI.llm

import app.aaps.core.keys.StringKey
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService.Provider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The one mapping from the chosen AI provider to the key AIMI sends.
 *
 * A swap here sends one provider's secret key to another provider's server, so every provider is
 * checked by name, each with a key that is different from all the others.
 */
class AimiLlmSettingsTest {

    /** Preferences where every provider has its own, different key. */
    private fun allKeys(provider: String? = null) = MapPreferences().apply {
        strings[StringKey.AimiAdvisorOpenAIKey] = "key-openai"
        strings[StringKey.AimiAdvisorGeminiKey] = "key-gemini"
        strings[StringKey.AimiAdvisorDeepSeekKey] = "key-deepseek"
        strings[StringKey.AimiAdvisorClaudeKey] = "key-claude"
        if (provider != null) strings[StringKey.AimiAdvisorProvider] = provider
    }

    @Test
    fun eachProviderGetsItsOwnKey() {
        assertEquals(AimiLlmSettings.Selection(Provider.OPENAI, "key-openai"), AimiLlmSettings.resolve(allKeys("OPENAI")))
        assertEquals(AimiLlmSettings.Selection(Provider.GEMINI, "key-gemini"), AimiLlmSettings.resolve(allKeys("GEMINI")))
        assertEquals(AimiLlmSettings.Selection(Provider.DEEPSEEK, "key-deepseek"), AimiLlmSettings.resolve(allKeys("DEEPSEEK")))
        assertEquals(AimiLlmSettings.Selection(Provider.CLAUDE, "key-claude"), AimiLlmSettings.resolve(allKeys("CLAUDE")))
    }

    @Test
    fun eachProviderReadsItsOwnSetting() {
        assertEquals(StringKey.AimiAdvisorOpenAIKey, AimiLlmSettings.apiKeySetting(Provider.OPENAI))
        assertEquals(StringKey.AimiAdvisorGeminiKey, AimiLlmSettings.apiKeySetting(Provider.GEMINI))
        assertEquals(StringKey.AimiAdvisorDeepSeekKey, AimiLlmSettings.apiKeySetting(Provider.DEEPSEEK))
        assertEquals(StringKey.AimiAdvisorClaudeKey, AimiLlmSettings.apiKeySetting(Provider.CLAUDE))
    }

    @Test
    fun theSavedDefaultIsOpenAi() {
        assertEquals(Provider.OPENAI, AimiLlmSettings.resolve(allKeys()).provider)
    }

    @Test
    fun aMissingKeyIsBlankAndTheProviderIsStillTheChosenOne() {
        val prefs = MapPreferences().apply { strings[StringKey.AimiAdvisorProvider] = "CLAUDE" }

        assertEquals(AimiLlmSettings.Selection(Provider.CLAUDE, ""), AimiLlmSettings.resolve(prefs))
    }

    @Test
    fun anUnknownIdUsesTheCallersFallback() {
        assertEquals(AimiLlmSettings.Selection(Provider.OPENAI, "key-openai"), AimiLlmSettings.resolve(allKeys("MISTRAL")))
        assertEquals(
            AimiLlmSettings.Selection(Provider.GEMINI, "key-gemini"),
            AimiLlmSettings.resolve(allKeys("MISTRAL"), fallback = Provider.GEMINI),
        )
        assertNull(AimiLlmSettings.providerOrNull("MISTRAL", ignoreCase = true))
        assertNull(AimiLlmSettings.providerOrNull("", ignoreCase = false))
    }

    @Test
    fun caseIsIgnoredOnlyWhenTheCallerAsks() {
        assertEquals(Provider.GEMINI, AimiLlmSettings.providerOrNull("gemini", ignoreCase = true))
        assertNull(AimiLlmSettings.providerOrNull("gemini", ignoreCase = false))
        assertEquals(Provider.GEMINI, AimiLlmSettings.providerOrNull("GEMINI", ignoreCase = false))

        // A lower-case id: the screens that ignore case send the Gemini key, the exact readers
        // (TPO validator, context parser) fall back to OpenAI, as each of them did before.
        assertEquals(AimiLlmSettings.Selection(Provider.GEMINI, "key-gemini"), AimiLlmSettings.resolve(allKeys("gemini")))
        assertEquals(
            AimiLlmSettings.Selection(Provider.OPENAI, "key-openai"),
            AimiLlmSettings.resolve(allKeys("gemini"), ignoreCase = false),
        )
    }

    @Test
    fun aScreenCanPassItsOwnChoiceInsteadOfTheSavedOne() {
        assertEquals(
            AimiLlmSettings.Selection(Provider.DEEPSEEK, "key-deepseek"),
            AimiLlmSettings.resolve(allKeys("OPENAI"), storedProvider = "DeepSeek"),
        )
    }
}
