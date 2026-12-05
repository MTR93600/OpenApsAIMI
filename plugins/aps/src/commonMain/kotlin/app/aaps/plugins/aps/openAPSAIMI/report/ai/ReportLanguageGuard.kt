package app.aaps.plugins.aps.openAPSAIMI.report.ai

/**
 * A light check that the AI wrote in the language it was asked for. Pure: no clock, no network.
 *
 * Only French and English are checked. The check counts short common words ("the", "and", "le", "et") of both
 * languages in all the texts of the answer. The answer is refused only when it is clearly in the other language: at
 * least [MIN_FOREIGN_WORDS] words of the other language, and more than [FOREIGN_FACTOR] times the words of the
 * expected one. A few English words in a French answer (a name, "SMB") pass. For any other language nothing is
 * checked: the AI is still asked for it in the prompt.
 */
object ReportLanguageGuard {

    /** Below this many words of the other language, nothing is refused. */
    const val MIN_FOREIGN_WORDS = 5

    /** The other language must have more than this many times the words of the expected one. */
    const val FOREIGN_FACTOR = 2

    /** Common English words that are not French words. */
    val ENGLISH_WORDS: Set<String> = setOf(
        "the", "and", "of", "is", "are", "was", "were", "with", "to", "in", "during", "this", "that", "these", "your", "for",
        "at", "from", "by", "which", "it", "there", "than", "after", "before", "what", "how", "when", "does", "do", "why", "most",
    )

    /** Common French words that are not English words. */
    val FRENCH_WORDS: Set<String> = setOf(
        "le", "la", "les", "des", "du", "de", "est", "sont", "et", "avec", "pendant", "dans", "une", "pour", "sur", "qui", "au",
        "aux", "ce", "cette", "ces", "vos", "votre", "après", "avant", "que", "quand", "comment", "pourquoi", "il", "elle",
    )

    /** The problem when the texts of [interpretation] are clearly not in [language], else an empty list. */
    fun check(interpretation: ReportAiInterpretation, language: ReportAiLanguage): List<ReportAiIssue> {
        val (own, foreign, foreignName) = when (language.code.lowercase().substringBefore('-')) {
            ReportAiLanguage.FRENCH.code  -> Triple(FRENCH_WORDS, ENGLISH_WORDS, ReportAiLanguage.ENGLISH.englishName)
            ReportAiLanguage.ENGLISH.code -> Triple(ENGLISH_WORDS, FRENCH_WORDS, ReportAiLanguage.FRENCH.englishName)
            else                          -> return emptyList()
        }
        val words = interpretation.texts.flatMap { (_, text) -> words(text) }
        val ownCount = words.count { it in own }
        val foreignCount = words.count { it in foreign }
        return if (foreignCount >= MIN_FOREIGN_WORDS && foreignCount > ownCount * FOREIGN_FACTOR) {
            listOf(
                ReportAiIssue(
                    ReportAiIssue.Kind.FORMAT,
                    "wrong language: the text values are in $foreignName, write every text value in ${language.englishName} (${language.code})"
                )
            )
        } else {
            emptyList()
        }
    }

    /** The words of [text] in lower case. Any other sign splits a word, so "l'heure" is "l" and "heure". */
    private fun words(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        (text.lowercase() + " ").forEach { c ->
            if (c.isLetter()) {
                current.append(c)
            } else if (current.isNotEmpty()) {
                result += current.toString()
                current.clear()
            }
        }
        return result
    }
}
