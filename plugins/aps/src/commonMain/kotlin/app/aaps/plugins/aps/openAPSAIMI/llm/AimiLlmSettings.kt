package app.aaps.plugins.aps.openAPSAIMI.llm

import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService.Provider

/**
 * The one place that turns the AI provider the user picked into the API key AIMI sends.
 *
 * The user picks a provider on the AI keys screen (`StringKey.AimiAdvisorProvider`, stored as
 * `OPENAI`, `GEMINI`, `DEEPSEEK` or `CLAUDE`) and types one key per provider. Before this object,
 * the coach screen, the TPO validator, the context parser, the context manager, the auditor, food
 * recognition and the physio narrative each had their own copy of this mapping. A copy that sends
 * one provider's key to another provider's server is easy to write and hard to see, so the mapping
 * now lives here once.
 *
 * ### Why the callers still choose two things
 *
 * The copies did not all agree, and this refactor must not change what any of them does:
 * - **Case.** Some compared the stored value after `uppercase()`, others compared it exactly.
 *   A stored `gemini` therefore meant Gemini to the first group and "unknown" to the second.
 *   The `ignoreCase` parameter keeps each caller's own rule.
 * - **The fallback for an unknown value.** Most callers fall back to OpenAI, the auditor falls back
 *   to Gemini, and the context manager treats an unknown value as "no key". [providerOrNull] answers
 *   `null` for an unknown value so each caller keeps its own fallback.
 *
 * ### Why there is no model here
 *
 * Each caller sends its own fixed model on purpose (the coach and the auditor do not use the same
 * OpenAI model, for example), and those choices must stay as they are. The one model the user picks,
 * the Claude model, is already read in one place: `ClaudeModelResolver.current()`. Gemini models are
 * picked by `GeminiModelResolver`. Neither needs a second home.
 */
object AimiLlmSettings {

    /** A provider and the key the user typed for it. [apiKey] is blank when there is none. */
    data class Selection(val provider: Provider, val apiKey: String)

    /**
     * The provider [stored] names, or `null` when it names none of the four.
     *
     * With [ignoreCase] the value is compared after `uppercase()`, exactly like the callers that did
     * so before. Without it the value must match the upper-case id exactly.
     */
    fun providerOrNull(stored: String, ignoreCase: Boolean): Provider? {
        val id = if (ignoreCase) stored.uppercase() else stored
        return Provider.entries.firstOrNull { it.name == id }
    }

    /** The setting that holds the key for [provider]. */
    fun apiKeySetting(provider: Provider): StringKey = when (provider) {
        Provider.OPENAI   -> StringKey.AimiAdvisorOpenAIKey
        Provider.GEMINI   -> StringKey.AimiAdvisorGeminiKey
        Provider.DEEPSEEK -> StringKey.AimiAdvisorDeepSeekKey
        Provider.CLAUDE   -> StringKey.AimiAdvisorClaudeKey
    }

    /** The key the user typed for [provider], blank when there is none. */
    fun apiKey(preferences: Preferences, provider: Provider): String =
        preferences.get(apiKeySetting(provider))

    /**
     * The provider to use and its key.
     *
     * @param storedProvider the stored provider id. It defaults to the saved setting; a screen that
     *   keeps the user's choice in its own state passes that state instead.
     * @param fallback the provider used when [storedProvider] names none of the four.
     * @param ignoreCase see [providerOrNull].
     */
    fun resolve(
        preferences: Preferences,
        storedProvider: String = preferences.get(StringKey.AimiAdvisorProvider),
        fallback: Provider = Provider.OPENAI,
        ignoreCase: Boolean = true,
    ): Selection {
        val provider = providerOrNull(storedProvider, ignoreCase) ?: fallback
        return Selection(provider, apiKey(preferences, provider))
    }
}
