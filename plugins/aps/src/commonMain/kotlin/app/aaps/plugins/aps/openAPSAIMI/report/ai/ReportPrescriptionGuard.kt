package app.aaps.plugins.aps.openAPSAIMI.report.ai

/**
 * Checks that the AI does not tell the user to change the treatment. Pure: no clock, no network.
 *
 * An answer is refused when:
 * - a text holds an order or a dose verb of [VERBS] (French and English), as a whole word,
 * - a number is followed by a unit of [DOSE_UNITS] (`U`, `UI`, `IU`, `units`, `unités`, `g`, `grams`, `grammes`),
 *   with or without a space,
 * - a discussion point or a question does not end with a question mark of [QUESTION_MARKS].
 *
 * The list is strict on purpose: the noun "increase" is refused like the verb. A refused answer is asked once more
 * with the reasons, and a second refusal hides the AI text. A missed advice would be shown, a false alarm only costs
 * one more request. Past forms ("increased", "augmenté") stay allowed: they describe the data, and the report
 * compares two periods.
 *
 * This is a best-effort filter, not a proof: a word list can not see every way to give advice. It is one layer next
 * to the prompt rules and the "not medical advice" line. Only French and English are covered. In another phone
 * language this guard sees no verb, and the dose units, the number guard and the question rule still apply.
 */
object ReportPrescriptionGuard {

    /**
     * Order and dose verbs, lower case. "change your" is two words, so "change" alone stays a normal word.
     *
     * **An order is an imperative, so the plain infinitive is not here.** "prendre", "augmenter", "réduire",
     * "ajuster", "take" and the rest are ordinary verbs of a fair question - "faut-il prendre en compte le réveil ?",
     * "should we take the dawn rise into account?" - and refusing them refused the question, not the advice. Measured
     * on a real report, "prendre" in a question for the doctor was the only thing left standing between the person
     * and their report. The imperative forms ("prenez", "augmentez") stay: those are orders.
     *
     * The nouns stay too ("augmentation", "réduction"): "une augmentation de 2 U" is advice with no verb in it.
     */
    val VERBS: List<String> = listOf(
        // French
        "augmentez", "réduisez", "diminuez", "réglez", "modifiez",
        "changez", "ajustez", "baissez", "montez", "injectez", "remplacez",
        "prenez", "titrez", "doublez", "augmentation", "réduction", "diminution",
        // English
        "increase", "decrease", "reduce", "set", "change your", "adjust", "raise", "modify", "inject", "lower your",
        "increasing", "decreasing", "reducing", "raising", "lowering", "adjusting", "modifying", "injecting", "changing your",
        "titrate", "halve", "bolus more",
    )

    /** Units that make a number an amount of insulin or carbs. Lower case, the whole word after the number. */
    val DOSE_UNITS: Set<String> = setOf(
        "u", "ui", "iu", "unit", "units", "unité", "unités", "unite", "unites",
        "g", "gr", "gram", "grams", "gramme", "grammes",
    )

    /**
     * Marks that end a question: `?`, the full width `？` (Chinese, Japanese), the Arabic `؟`, and the Greek question
     * mark (`;` and its own sign U+037E).
     */
    val QUESTION_MARKS: Set<Char> = setOf('?', '？', '؟', ';', '\u037E', '⸮')

    /** Closing quotes and brackets that may follow the question mark. */
    private val CLOSERS: Set<Char> = setOf('"', '\'', '»', '”', '’', ')', ']', '}', '」', '』', '）', '】')

    /** True when [text] ends with a question mark, after trailing spaces, quotes and brackets. */
    fun isQuestion(text: String): Boolean {
        val end = text.trimEnd { it.isWhitespace() || it in CLOSERS }
        return end.isNotEmpty() && end.last() in QUESTION_MARKS
    }

    /** Every problem of [interpretation]. Empty when it passes. */
    fun check(interpretation: ReportAiInterpretation): List<ReportAiIssue> = buildList {
        interpretation.texts.forEach { (place, text) -> addAll(checkText(place, text)) }
        interpretation.discussionPoints.forEachIndexed { i, point ->
            if (!isQuestion(point)) add(ReportAiIssue(ReportAiIssue.Kind.NOT_A_QUESTION, "discussion_points[$i] must be a question ending with '?'"))
        }
        interpretation.questionsForDoctor.forEachIndexed { i, question ->
            if (!isQuestion(question)) add(ReportAiIssue(ReportAiIssue.Kind.NOT_A_QUESTION, "questions_for_doctor[$i] must be a question ending with '?'"))
        }
    }

    /** The problems of one [text]: order verbs and numbers with U or g. */
    fun checkText(place: String, text: String): List<ReportAiIssue> = buildList {
        val lower = text.lowercase()
        VERBS.forEach { verb ->
            if (containsWord(lower, verb)) add(ReportAiIssue(ReportAiIssue.Kind.PRESCRIPTION, "$place: the word '$verb' gives treatment advice, which is not allowed"))
        }
        doseNumbers(text).forEach { dose ->
            add(ReportAiIssue(ReportAiIssue.Kind.PRESCRIPTION, "$place: '$dose' is an amount of insulin or carbs, which is not allowed"))
        }
    }

    /** True when [word] is in [text] with no letter just before or just after it. */
    fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(word, from)
            if (at < 0) return false
            val end = at + word.length
            val boundedBefore = at == 0 || !text[at - 1].isLetter()
            val boundedAfter = end >= text.length || !text[end].isLetter()
            if (boundedBefore && boundedAfter) return true
            from = at + 1
        }
    }

    /**
     * The parts of [text] where a number is followed by a unit of [DOSE_UNITS], like `4 U`, `2,5U`, `30 g`, `2 unités`
     * or `30 grams`. Any digit counts here, also the digits of other scripts.
     */
    fun doseNumbers(text: String): List<String> {
        val found = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            if (!text[i].isDigit()) {
                i++
                continue
            }
            val start = i
            while (i < text.length && (text[i].isDigit() || ((text[i] == '.' || text[i] == ',') && text.getOrNull(i + 1)?.isDigit() == true))) i++
            var k = i
            if (k < text.length && (text[k] == ' ' || text[k] == ' ' || text[k] == ' ')) k++
            var end = k
            while (end < text.length && text[end].isLetter()) end++
            if (end > k && text.substring(k, end).lowercase() in DOSE_UNITS) found += text.substring(start, end)
        }
        return found
    }
}
