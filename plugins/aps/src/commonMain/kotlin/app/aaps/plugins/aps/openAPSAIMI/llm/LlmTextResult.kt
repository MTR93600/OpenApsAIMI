package app.aaps.plugins.aps.openAPSAIMI.llm

/**
 * The answer to one plain text request to a language model, or the reason there is none.
 *
 * The older `AiCoachingService.fetchText` hands back one string for both cases, so a caller could
 * only tell an error from an answer by reading the words. That broke quietly: the checks looked for
 * French words while the messages are English. This type says it as data instead.
 */
sealed interface LlmTextResult {

    /** The model answered. [text] is trimmed and never blank. */
    data class Ok(val text: String) : LlmTextResult

    /** There is no answer, and [kind] says why. */
    data class Error(val kind: ErrorKind) : LlmTextResult

    /** Why there is no answer. */
    enum class ErrorKind {

        /** No API key is set for the provider. Nothing was sent. */
        NO_KEY,

        /** The server could not be reached: no connection, a name that did not resolve, a broken socket. */
        NO_NETWORK,

        /** The server was too slow to answer. */
        TIMEOUT,

        /** The server refused because the quota or the rate limit is used up (HTTP 429). */
        QUOTA,

        /** The server refused with another status, or the call failed in a way that is none of the above. */
        HTTP,

        /**
         * Nothing usable to send or to read: the prompt was blank, or the server answered without
         * text (an empty reply, a reply that could not be read, or a reply a safety filter blocked).
         */
        EMPTY,
    }
}
