package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Checks that the AI quotes only numbers of the report. Pure: no clock, no network.
 *
 * A number of the answer passes when it is, within [ABS_TOLERANCE] or [REL_TOLERANCE] of the value, one of:
 * - a number of the input, or its rounding to 0 or 1 decimal,
 * - for a per cent (`_pct`): 100 minus it ("72 % in range" is also "28 % out of range"),
 * - for a glucose (`_mgdl`): its value in mmol/L.
 *
 * Some numbers are read in a stricter way:
 * - an hour of the day (`02h`, `14:00`, `02h-05h`, `3 am`, `3 heures`, `3 hours`) passes only when it is an hour
 *   of the input (keys ending in `_hour`), or 24 (a whole day), and minutes only when they are `00`,
 * - an item number at the start of a line (`1.`, `2)`) up to [MAX_LIST_NUMBER] is not a value and is not checked,
 * - digits glued after a letter are checked like any number, except in the few names of [GLUED_NAMES]
 *   (`HbA1c`, `p10`).
 *
 * Numbers written as words ("two thirds", "la moitié", "deux") are not readable as numbers, so they are refused
 * unless they say a per cent or a count of the input. Fraction characters (`½`, `⅔`) and digits other than 0-9 are
 * always refused.
 *
 * This is a best-effort filter of the text, not a proof: it reads the forms listed in [tokens] and the words of
 * `NUMBER_WORDS`. "one", "un" and "une" are not in that list, because they are also articles ("one of the causes",
 * "une hypo") and would refuse most good answers.
 */
object ReportNumberGuard {

    /** Smallest distance accepted between a number of the answer and a number of the input. */
    const val ABS_TOLERANCE = 0.051

    /** Distance accepted as a share of the value, for large numbers. */
    const val REL_TOLERANCE = 0.005

    /** Item numbers at the start of a line up to this one are not checked. */
    const val MAX_LIST_NUMBER = 5

    /** A per cent written as a word ("half") passes when the input has a per cent this close to it. */
    const val WORD_PERCENT_TOLERANCE = 1.0

    /** "24 h" is a whole day, not an hour of the day, so it always passes as an hour. */
    private const val WHOLE_DAY_HOURS = 24.0

    /** mg/dL in one mmol/L: the round factor and the exact one, since both are used. */
    private val MGDL_PER_MMOL = listOf(18.0, 18.0182)

    /** The numbers an answer may quote, built from one input. */
    class AllowedNumbers internal constructor(
        internal val values: List<Double>,
        internal val hours: Set<Int>,
        internal val percents: List<Double>,
        internal val integers: Set<Long>,
        /**
         * Counts of hours that the input really holds, such as `stress_hours_above_180`.
         *
         * They are not hours of the day, so they are kept apart from [hours]. Without them a true
         * sentence like "7 hours out of 12 above 180" was refused with "the number '7' is not in
         * the input", while 7 was in the input. See [HOUR_WORDS].
         */
        internal val hourCounts: List<Double> = emptyList()
    ) {

        fun allows(value: Double): Boolean = values.any { matches(value, it) }
    }

    /** A number read in a text. */
    data class NumberToken(val text: String, val value: Double, val kind: Kind) {

        enum class Kind { VALUE, HOUR, MINUTES }
    }

    fun matches(token: Double, value: Double): Boolean = abs(token - value) <= max(ABS_TOLERANCE, REL_TOLERANCE * abs(value))

    /** The numbers that [input] allows. */
    fun allowed(input: JsonObject): AllowedNumbers {
        val values = mutableListOf<Double>()
        val hours = mutableSetOf<Int>()
        val percents = mutableListOf<Double>()
        val integers = mutableSetOf<Long>()
        val hourCounts = mutableListOf<Double>()
        numbersOf(input).forEach { (key, v) ->
            values += roundings(v)
            if (key.endsWith("_pct")) {
                percents += v
                values += roundings(100.0 - v)
            }
            if (key.endsWith("_mgdl")) MGDL_PER_MMOL.forEach { values += roundings(v / it) }
            if (key.endsWith("_hour") && v == round(v) && v in 0.0..23.0) hours += v.toInt()
            if (isHourCountKey(key)) hourCounts += v
            if (v == round(v)) integers += v.toLong()
        }
        return AllowedNumbers(values.distinct(), hours, percents, integers, hourCounts.distinct())
    }

    /**
     * Every problem with the numbers of [interpretation]. Empty when they all pass.
     *
     * Besides the numbers themselves, every **discussion point** must quote at least one number this guard accepts
     * ([quotesInputNumber]), so a generic claim is refused.
     *
     * A **question for the doctor** does not have to. A discussion point asserts something and has to be grounded; a
     * question asserts nothing, and demanding a figure in it turns an invitation to look ("should the night target be
     * reviewed?") into a disguised claim. Measured on a refused report, this one rule produced 11 of 27 issues, which
     * is how the whole AI text ended up hidden. Everything else still applies to a question: invented numbers, number
     * words and treatment advice are all still refused.
     */
    fun check(interpretation: ReportAiInterpretation, input: JsonObject): List<ReportAiIssue> {
        val allowed = allowed(input)
        return buildList {
            interpretation.texts.forEach { (place, text) -> addAll(checkText(place, text, allowed)) }
            interpretation.causes.forEachIndexed { i, cause -> checkEvidence("causes[$i]", cause, input)?.let { add(it) } }
            interpretation.discussionPoints.forEachIndexed { i, point -> needsNumber("discussion_points[$i]", point, allowed)?.let { add(it) } }
            // No needsNumber() for questions_for_doctor, on purpose - see the KDoc of this function.
            // They are already checked for invented numbers and number words through `texts` above.
        }
    }

    /** True when [text] holds at least one number (a value or an hour of the day) that [allowed] accepts. */
    fun quotesInputNumber(text: String, allowed: AllowedNumbers): Boolean = tokens(text).any { token ->
        when (token.kind) {
            NumberToken.Kind.VALUE   -> allowed.allows(token.value)
            NumberToken.Kind.HOUR    -> token.value == round(token.value) && token.value.toInt() in allowed.hours
            NumberToken.Kind.MINUTES -> false
        }
    }

    private fun needsNumber(place: String, text: String, allowed: AllowedNumbers): ReportAiIssue? =
        if (quotesInputNumber(text, allowed)) null
        else ReportAiIssue(ReportAiIssue.Kind.NO_NUMBER, "$place: quote at least one number of the input, a generic text is not allowed")

    /** The problems of the numbers and number words of one [text]. */
    fun checkText(place: String, text: String, allowed: AllowedNumbers): List<ReportAiIssue> = buildList {
        text.filter { it.isDigit() && !isAsciiDigit(it) }.toSet().forEach { digit ->
            add(ReportAiIssue(ReportAiIssue.Kind.NUMBER, "$place: the digit '$digit' is not allowed, write numbers with the digits 0-9 only"))
        }
        text.filter { it in FRACTION_CHARS }.toSet().forEach { fraction ->
            add(ReportAiIssue(ReportAiIssue.Kind.NUMBER, "$place: the fraction '$fraction' is not allowed, write a number of the input with digits"))
        }
        tokens(text).forEach { token ->
            val ok = when (token.kind) {
                NumberToken.Kind.VALUE   -> allowed.allows(token.value)
                NumberToken.Kind.HOUR    ->
                    (token.value == round(token.value) && (token.value.toInt() in allowed.hours || token.value == WHOLE_DAY_HOURS)) ||
                        allowed.hourCounts.any { matches(token.value, it) }
                NumberToken.Kind.MINUTES -> token.value == 0.0
            }
            if (!ok) add(ReportAiIssue(ReportAiIssue.Kind.NUMBER, "$place: the number '${token.text}' is not in the input"))
        }
        numberWords(text).forEach { word ->
            val ok = word.percent?.let { p -> allowed.percents.any { abs(it - p) <= WORD_PERCENT_TOLERANCE } }
                ?: word.count?.let { it.toLong() in allowed.integers }
                ?: false
            if (!ok) add(ReportAiIssue(ReportAiIssue.Kind.NUMBER_WORD, "$place: the number word '${word.text}' is not allowed, write a number of the input"))
        }
    }

    /** A problem when the number of [cause] is not the number at its path, else null. */
    fun checkEvidence(place: String, cause: ReportAiCause, input: JsonObject): ReportAiIssue? {
        val path = cause.evidencePath.trim()
        val value = valueAt(input, path)
            ?: return ReportAiIssue(ReportAiIssue.Kind.EVIDENCE, "$place: evidence_path '$path' is not a number of the input")
        val candidates = roundings(value) + if (lastKey(path).endsWith("_mgdl")) MGDL_PER_MMOL.flatMap { roundings(value / it) } else emptyList()
        return if (candidates.any { matches(cause.evidenceValue, it) }) null
        else ReportAiIssue(ReportAiIssue.Kind.EVIDENCE, "$place: evidence_value ${cause.evidenceValue} is not the value $value at '$path'")
    }

    /**
     * The number at [path] in [input], or null when there is none. A path is keys joined with dots, where a list item
     * is `name[2]` or `name.2`.
     */
    fun valueAt(input: JsonObject, path: String): Double? {
        if (path.isBlank()) return null
        var current: JsonElement = input
        for (segment in path.split('.')) {
            val name = segment.substringBefore('[')
            if (name.isNotEmpty()) {
                current = when (val node = current) {
                    is JsonObject -> node[name] ?: return null
                    is JsonArray  -> node.getOrNull(name.toIntOrNull() ?: return null) ?: return null
                    else          -> return null
                }
            }
            var rest = if (segment.contains('[')) segment.substring(segment.indexOf('[')) else ""
            while (rest.isNotEmpty()) {
                if (!rest.startsWith("[") || !rest.contains(']')) return null
                val index = rest.substring(1, rest.indexOf(']')).toIntOrNull() ?: return null
                current = (current as? JsonArray)?.getOrNull(index) ?: return null
                rest = rest.substring(rest.indexOf(']') + 1)
            }
        }
        val primitive = current as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        return primitive.doubleOrNull
    }

    /**
     * The numbers of [text], in order. See the class comment for item numbers, hours and digits glued to a letter.
     *
     * Read forms: `12.5` and `12,5` (a comma between digits is a decimal mark), `45 %`, `-3` and `−3` (a minus after a
     * space or at the start), ranges `10-20` (two numbers, the second one positive), `02h`, `02h-05h`, `14h30`,
     * `14:30`, `3 am`, `3 pm`, `3 h`, `3 heures`, `3 hours`.
     *
     * Large numbers: a group of three digits after a no-break or thin space (`1 234`) belongs to the number. A dot or
     * a comma followed by exactly three digits (`1,234`, `4.500`) can be a decimal mark or a thousands mark; it is read
     * as a thousands mark, so it passes only when the large number is in the input. The input has at most one decimal,
     * so this costs nothing to a good answer, and an invented `4,500` can not pass as `4.5`.
     *
     * Only the digits 0-9 are read. Other digits (Arabic-Indic, Devanagari, full width) are refused by [checkText].
     */
    fun tokens(text: String): List<NumberToken> {
        val result = mutableListOf<NumberToken>()
        var i = 0
        while (i < text.length) {
            if (!isAsciiDigit(text[i])) {
                i++
                continue
            }
            val start = i
            while (i < text.length && isAsciiDigit(text[i])) i++
            var grouped = false
            while (i - start <= 3 || grouped) {
                if (text.getOrNull(i) !in GROUP_SPACES || !isGroupOfThree(text, i + 1)) break
                grouped = true
                i += 4
            }
            var thousandsMark = false
            if (i + 1 < text.length && (text[i] == '.' || text[i] == ',') && isAsciiDigit(text[i + 1])) {
                val integerLength = i - start
                val ambiguous = !grouped && integerLength in 1..3 && text[start] != '0' && isGroupOfThree(text, i + 1)
                i++
                while (i < text.length && isAsciiDigit(text[i])) i++
                thousandsMark = ambiguous
            }
            val raw = text.substring(start, i)
            val value = parse(raw, thousandsMark)
            val before = text.getOrNull(start - 1)
            val after = text.getOrNull(i)
            val afterNext = text.getOrNull(i + 1)
            val unit = unitWord(text, i)
            val minutesOfTime = (before == 'h' || before == ':') && text.getOrNull(start - 2)?.let { isAsciiDigit(it) } == true
            when {
                minutesOfTime                                          ->
                    result += NumberToken(raw, value, NumberToken.Kind.MINUTES)

                before != null && before.isLetter() && isGluedName(text, start, i) -> Unit // HbA1c, p10: part of a name
                isListNumber(text, start, raw, after, afterNext)       -> Unit
                unit in HOUR_WORDS                                     ->
                    result += NumberToken(raw, hourOfDay(value, unit), NumberToken.Kind.HOUR)

                after == ':' && isAsciiDigit(afterNext)                ->
                    result += NumberToken(raw, value, NumberToken.Kind.HOUR)

                else                                                   -> {
                    val negative = (before == '-' || before == '−') && text.getOrNull(start - 2).let { it == null || it.isWhitespace() || it == '(' }
                    result += NumberToken(if (negative) "-$raw" else raw, if (negative) -value else value, NumberToken.Kind.VALUE)
                }
            }
        }
        return result
    }

    /** A number word found in a text, with the per cent or the count it says, if any. */
    data class NumberWord(val text: String, val percent: Double? = null, val count: Int? = null)

    /** The number words of [text], French and English. Longer phrases first, so "deux tiers" is not also "deux". */
    fun numberWords(text: String): List<NumberWord> {
        val work = text.lowercase().map { if (it == '-' || it == ' ' || it == '’' || it == '\'') ' ' else it }.toCharArray()
        val found = mutableListOf<NumberWord>()
        // "per cent" and "pour cent" say a per cent, not the number 100.
        PERCENT_PHRASES.forEach { phrase ->
            var from = 0
            while (true) {
                val at = work.concatToString().indexOf(phrase, from)
                if (at < 0) break
                for (k in at until at + phrase.length) work[k] = ' '
                from = at + phrase.length
            }
        }
        NUMBER_WORDS.forEach { word ->
            var from = 0
            while (true) {
                val at = work.concatToString().indexOf(word.text, from)
                if (at < 0) break
                val end = at + word.text.length
                val boundedBefore = at == 0 || !work[at - 1].isLetter()
                val boundedAfter = end >= work.size || !work[end].isLetter()
                if (boundedBefore && boundedAfter) {
                    found += word
                    for (k in at until end) work[k] = ' '
                }
                from = end
            }
        }
        return found
    }

    private val NUMBER_WORDS: List<NumberWord> = (
        listOf(
            // Fractions: a per cent.
            NumberWord("two thirds", percent = 66.7), NumberWord("three quarters", percent = 75.0),
            NumberWord("one third", percent = 33.3), NumberWord("a third", percent = 33.3),
            NumberWord("one quarter", percent = 25.0), NumberWord("a quarter", percent = 25.0),
            NumberWord("a fifth", percent = 20.0), NumberWord("half", percent = 50.0),
            NumberWord("deux tiers", percent = 66.7), NumberWord("trois quarts", percent = 75.0),
            NumberWord("un tiers", percent = 33.3), NumberWord("un quart", percent = 25.0),
            NumberWord("un cinquième", percent = 20.0), NumberWord("moitié", percent = 50.0),
            // Ratios: never a number of the input.
            NumberWord("twice"), NumberWord("double"), NumberWord("doubled"), NumberWord("triple"), NumberWord("tripled"),
            NumberWord("doublé"), NumberWord("triplé"), NumberWord("dozen"), NumberWord("douzaine"), NumberWord("dizaine"),
            NumberWord("vingtaine"),
            NumberWord("centaine"), NumberWord("hundreds"), NumberWord("thousands"),
        ) + listOf(
            "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
            "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
            "eighteen" to 18, "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
            "seventy" to 70, "eighty" to 80, "ninety" to 90, "hundred" to 100, "thousand" to 1000,
            // French: a hyphen is read as a space, so "dix-sept" is "dix sept". "six" is in the English part.
            "deux" to 2, "trois" to 3, "quatre" to 4, "cinq" to 5, "sept" to 7, "huit" to 8, "neuf" to 9, "dix" to 10, "onze" to 11,
            "douze" to 12, "treize" to 13, "quatorze" to 14, "quinze" to 15, "seize" to 16, "dix sept" to 17, "dix huit" to 18,
            "dix neuf" to 19, "vingt" to 20, "trente" to 30, "quarante" to 40, "cinquante" to 50, "soixante" to 60,
            "soixante dix" to 70, "quatre vingt" to 80, "quatre vingts" to 80, "quatre vingt dix" to 90, "cent" to 100, "mille" to 1000,
        ).map { (w, n) -> NumberWord(w, count = n) }
        ).sortedByDescending { it.text.length }

    private val PERCENT_PHRASES = listOf("per cent", "pour cent")

    /** Vulgar fraction characters: not digits, so not read as numbers, and always refused. */
    private val FRACTION_CHARS: Set<Char> = setOf('¼', '½', '¾') + ('\u2150'..'\u215E') + '\u2189'

    /** Spaces that may group the thousands of a number: no-break, thin and narrow no-break space. */
    private val GROUP_SPACES: Set<Char?> = setOf('\u00A0', '\u2009', '\u202F')

    /** Spaces that may stand between a number and its unit. */
    private val UNIT_SPACES: Set<Char> = setOf(' ', '\u00A0', '\u2009', '\u202F')

    /**
     * Units that read a number as an hour of the day.
     *
     * The old comment here said the input has no durations in hours. It does: `ReportLlmInput`
     * sends `stress_hours`, `stress_hours_above_180`, `hours_above_180`, `hours_checked` and
     * `possible_stress_hours`. Those go to [AllowedNumbers.hourCounts], so a count of hours the
     * input really holds is accepted after this unit, and only such a count. A number that is
     * neither an hour of the day of the input nor one of those counts is still refused.
     */
    private val HOUR_WORDS: Set<String> = setOf("h", "hr", "hrs", "hour", "hours", "heure", "heures", "am", "pm")

    /** Keys whose value is a number of hours, not an hour of the day. See [HOUR_WORDS]. */
    private fun isHourCountKey(key: String): Boolean =
        !key.endsWith("_pct") && (key == "hours_checked" || key.contains("hours"))

    /** The only names where digits glued after a letter are not a value. Lower case, the whole word. */
    val GLUED_NAMES: Set<String> = setOf("hba1c", "a1c", "t1d", "t2d", "dt1", "dt2", "p5", "p10", "p25", "p50", "p75", "p90", "p95")

    private fun isAsciiDigit(c: Char?): Boolean = c != null && c in '0'..'9'

    private fun isGroupOfThree(text: String, from: Int): Boolean =
        (0 until 3).all { isAsciiDigit(text.getOrNull(from + it)) } && !isAsciiDigit(text.getOrNull(from + 3))

    /** The letters just after a number at [end], glued or after one space, in lower case. Empty when there are none. */
    private fun unitWord(text: String, end: Int): String {
        var k = end
        if (text.getOrNull(k) in UNIT_SPACES) k++
        val from = k
        while (k < text.length && text[k].isLetter()) k++
        return text.substring(from, k).lowercase()
    }

    private fun hourOfDay(value: Double, unit: String): Double = when {
        unit == "am" && value == 12.0 -> 0.0
        unit == "pm" && value < 12.0  -> value + 12.0
        else                          -> value
    }

    /** True when the digits from [start] to [end] are inside one of [GLUED_NAMES]. */
    private fun isGluedName(text: String, start: Int, end: Int): Boolean {
        var from = start
        while (from > 0 && text[from - 1].isLetterOrDigit()) from--
        var to = end
        while (to < text.length && text[to].isLetterOrDigit()) to++
        return text.substring(from, to).lowercase() in GLUED_NAMES
    }

    private fun isListNumber(text: String, start: Int, raw: String, after: Char?, afterNext: Char?): Boolean {
        val n = raw.toIntOrNull() ?: return false
        if (n !in 1..MAX_LIST_NUMBER) return false
        if (after != '.' && after != ')') return false
        if (afterNext != null && !afterNext.isWhitespace()) return false
        var k = start - 1
        while (k >= 0 && (text[k] == ' ' || text[k] == '\t')) k--
        return k < 0 || text[k] == '\n'
    }

    /** [raw] as a number. With [thousandsMark] the dot or comma is a thousands mark. Only 0-9 reach here. */
    private fun parse(raw: String, thousandsMark: Boolean = false): Double {
        val digits = raw.filter { it !in GROUP_SPACES }
        return if (thousandsMark) digits.filter { it != '.' && it != ',' }.toDouble() else digits.replace(',', '.').toDouble()
    }

    private fun roundings(v: Double): List<Double> = listOf(v, round(v), round(v * 10.0) / 10.0)

    private fun lastKey(path: String): String = path.substringAfterLast('.').substringBefore('[')

    /** Every number of [element] with the key it is under. A number in a list takes the key of the list. */
    private fun numbersOf(element: JsonElement, key: String = ""): List<Pair<String, Double>> = when (element) {
        is JsonObject    -> element.entries.flatMap { (k, v) -> numbersOf(v, k) }
        is JsonArray     -> element.flatMap { numbersOf(it, key) }
        is JsonPrimitive -> if (element.isString) emptyList() else listOfNotNull(element.doubleOrNull?.let { key to it })
    }
}
