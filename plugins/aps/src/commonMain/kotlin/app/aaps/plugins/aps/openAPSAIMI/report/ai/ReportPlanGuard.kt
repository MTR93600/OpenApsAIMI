package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Checks the causes against the plan of the contract (`ReportAiPrompt`). Pure: no clock, no network.
 *
 * - Each cause cites a number from a different section of the input: the first key of its `evidence_path`
 *   (`glucose`, `derived`, `insulin`, `highlights`...) is never the same twice. In the body block the section is the
 *   sub-block (`body.sleep`, `body.steps`), so a cause on sleep and one on steps can stand side by side.
 * - A cause never names a factor that is never in the data ([NEVER_IN_DATA_WORDS]: digestion, illness, fever,
 *   alcohol). Such a factor may only be asked about in a question for the doctor.
 * - A cause may name activity, sleep, heart rate or stress ([BODY_FACTORS]) only when the input has the matching body
 *   number, and then it must cite it: its `evidence_path` is in one of the sub-blocks of that factor. Without the
 *   number, the factor is treated like one that is not in the data.
 * - A cause that names stress and cites `body.possible_stress` must say "possible": heart rate and few steps are only
 *   a possible sign of stress.
 * - A cause may name the menstrual cycle ([CYCLE_WORDS]) only when the input has the `cycle` block (the person ticked
 *   the option), and then it must cite a number of it. The same for inflammation and thyroid ([CONDITION_WORDS]) with
 *   the `conditions` block. A cause that cites the `conditions` block may also name an illness, because it then rests
 *   on the days with a declared illness or on a declared condition.
 *
 * Like the other guards this is a best-effort filter of the text, not a proof.
 */
object ReportPlanGuard {

    /** Words of factors that are never in the data, lower case, whole words. French and English. */
    val NEVER_IN_DATA_WORDS: List<String> = listOf(
        // English ("digestion" and "infection" are the same words in French)
        "digestion", "illness", "sick", "fever", "infection", "alcohol",
        // French
        "maladie", "malade", "fièvre", "alcool",
    )

    /**
     * A factor that is in the data only through the body block.
     *
     * @param words its words, lower case, whole words, French and English
     * @param sections the sub-blocks of `body` that hold its numbers; a cause naming it must cite one of them
     */
    class BodyFactor(val words: List<String>, val sections: List<String>)

    /** The stress factor. From heart rate and steps it is only a "possible stress", and a cause must say so. */
    private val STRESS = BodyFactor(
        words = listOf("stress", "stressed", "stressful", "anxiety", "anxious", "stressé", "stressée", "stressant", "anxiété", "anxieux", "anxieuse"),
        sections = listOf(ReportLlmInput.BODY_DECLARED_STRESS, ReportLlmInput.BODY_POSSIBLE_STRESS)
    )

    val BODY_FACTORS: List<BodyFactor> = listOf(
        BodyFactor(
            words = listOf(
                "activity", "exercise", "exercising", "workout", "sport", "steps", "walk", "walked", "walking",
                // Not "running" ("glucose running high") and not "marche" ("le traitement marche"): too often not activity.
                "activité", "exercice", "entraînement"
            ),
            sections = listOf(ReportLlmInput.BODY_STEPS, ReportLlmInput.BODY_HYPOS_AFTER_STEPS)
        ),
        BodyFactor(
            words = listOf("sleep", "sleeping", "slept", "asleep", "sleepless", "insomnia", "nap", "sommeil", "dormi", "dormir", "insomnie", "sieste"),
            sections = listOf(ReportLlmInput.BODY_SLEEP, ReportLlmInput.BODY_SLEEP_AND_NEXT_DAY)
        ),
        STRESS,
        BodyFactor(
            words = listOf("heart", "pulse", "cardiaque", "pouls"),
            sections = listOf(ReportLlmInput.BODY_POSSIBLE_STRESS)
        ),
    )

    private const val BODY = "body"

    /**
     * Words of the menstrual cycle, lower case, whole words, French and English. Left out on purpose, because they are
     * common in a glucose report for other reasons: "cycle" (the loop has cycles), "hormone" and "hormonal" (the dawn
     * phenomenon) and "règles" (also "rules" in French).
     */
    val CYCLE_WORDS: List<String> = listOf(
        "menstrual", "menstruation", "menses", "premenstrual", "luteal", "follicular", "ovulation", "ovulatory",
        "menstruel", "menstruelle", "menstruelles", "prémenstruel", "prémenstruelle", "lutéale", "folliculaire",
    )

    /**
     * Words of the declared conditions, lower case, whole words, French and English. Left out on purpose: "poussée"
     * (in French also a glucose surge, "poussée glycémique").
     */
    val CONDITION_WORDS: List<String> = listOf(
        "inflammation", "inflammatory", "hidradenitis", "verneuil", "flare", "flares", "thyroid", "hyperthyroidism", "hypothyroidism", "endometriosis",
        "inflammatoire", "inflammatoires", "thyroïde", "thyroïdien", "thyroïdienne", "hyperthyroïdie", "hypothyroïdie", "endométriose",
    )

    /** The words of [NEVER_IN_DATA_WORDS] a cause may use when it cites the `conditions` block. */
    private val ILLNESS_WORDS = setOf("illness", "sick", "maladie", "malade")

    /** The word a cause on `body.possible_stress` must hold, the same in French and English. */
    private const val POSSIBLE = "possible"

    /** Every problem of the causes of [interpretation], read against [input]. Empty when they pass. */
    fun check(interpretation: ReportAiInterpretation, input: JsonObject): List<ReportAiIssue> = buildList {
        val inInput = bodySections(input)
        val seen = mutableMapOf<String, Int>()
        interpretation.causes.forEachIndexed { i, cause ->
            val section = section(cause.evidencePath)
            val first = seen[section]
            if (first != null) {
                add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i] cites the section '$section' like causes[$first], each cause must cite a different section of INPUT"))
            } else {
                seen[section] = i
            }
            val lower = cause.text.lowercase()
            val citesConditions = ReportLlmInput.CONDITIONS in input && section == ReportLlmInput.CONDITIONS
            NEVER_IN_DATA_WORDS.filter { ReportPrescriptionGuard.containsWord(lower, it) }.filterNot { citesConditions && it in ILLNESS_WORDS }.forEach { word ->
                add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i]: '$word' is not in the data, it may only appear in a question for the doctor"))
            }
            listOf(ReportLlmInput.CYCLE to CYCLE_WORDS, ReportLlmInput.CONDITIONS to CONDITION_WORDS).forEach { (block, words) ->
                val word = words.firstOrNull { ReportPrescriptionGuard.containsWord(lower, it) } ?: return@forEach
                when {
                    block !in input  -> add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i]: '$word' is not in the data, it may only appear in a question for the doctor"))
                    section != block -> add(ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i] names '$word', so its evidence_path must be a number of INPUT.$block"))
                }
            }
            BODY_FACTORS.forEach { factor ->
                val word = factor.words.firstOrNull { ReportPrescriptionGuard.containsWord(lower, it) } ?: return@forEach
                val available = factor.sections.filter { it in inInput }
                when {
                    available.isEmpty()                       -> add(
                        ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i]: '$word' is not in the data, it may only appear in a question for the doctor")
                    )

                    available.none { section == "$BODY.$it" } -> add(
                        ReportAiIssue(
                            ReportAiIssue.Kind.FORMAT,
                            "causes[$i] names '$word', so its evidence_path must be a number of ${available.joinToString(" or ") { "INPUT.$BODY.$it" }}"
                        )
                    )

                    // Heart rate and few steps are only a possible sign: never "stress" alone.
                    factor === STRESS && section == "$BODY.${ReportLlmInput.BODY_POSSIBLE_STRESS}" &&
                        !ReportPrescriptionGuard.containsWord(lower, POSSIBLE) -> add(
                        ReportAiIssue(ReportAiIssue.Kind.FORMAT, "causes[$i] names '$word' from INPUT.$BODY.${ReportLlmInput.BODY_POSSIBLE_STRESS}, it must say \"possible stress\"")
                    )
                }
            }
        }
    }

    /**
     * The section of [path]: its first key (`glucose` for `glucose.time_low_pct`, `highlights` for
     * `highlights[0].count`), or the first two keys in the body block (`body.sleep` for `body.sleep.short_nights`).
     */
    fun section(path: String): String {
        val keys = path.trim().split('.').map { it.substringBefore('[') }
        val first = keys.first()
        return if (first == BODY && keys.size > 1) "$BODY.${keys[1]}" else first
    }

    /** The sub-blocks of `body` that [input] holds. */
    private fun bodySections(input: JsonObject): Set<String> =
        runCatching { input[BODY]?.jsonObject?.keys }.getOrNull().orEmpty()
}
