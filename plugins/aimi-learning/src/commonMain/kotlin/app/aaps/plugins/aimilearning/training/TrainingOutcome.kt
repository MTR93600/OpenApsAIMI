// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

/** How a training run on the phone ended. The status screen shows it. */
enum class TrainingOutcomeKind {

    /** A model was trained, read back, written, and added to the registry as a SHADOW challenger. */
    MODEL_ADDED,

    /** Fewer rows with a label than the training needs. The kernel was not called. */
    NOT_ENOUGH_DATA,

    /** The kernel refused the run or ended it without a model ([TrainingOutcome.failureCode] says why). */
    KERNEL_FAILED,

    /** The kernel gave a model, but the reader refused it, or its facts are not those of an AIMI model. */
    MODEL_NOT_ACCEPTED,

    /** The registry could not be read. Nothing was trained. */
    REGISTRY_NOT_READABLE,

    /** The registry refused the new model (for example the same data was already trained on). */
    REGISTRY_REFUSED,

    /** The model file or the registry could not be written. */
    FILE_NOT_WRITTEN,

    /** The stored samples or the regime events could not be read. */
    DATA_NOT_READ,

    /** The phone gave no secure random number for the master seed. */
    NO_SEED,

    /** The run configuration could not be written (a value out of range). */
    CONFIG_NOT_VALID,

    /** An unexpected error in the phone code around the run. */
    INTERNAL_ERROR,

    /** The plugin was turned off during the run: the run was stopped and nothing was added. */
    PLUGIN_TURNED_OFF,
}

/**
 * The last training run, kept for the status screen.
 *
 * @property atMs when the run started
 * @property failureCode for [TrainingOutcomeKind.KERNEL_FAILED]: the name of the kernel failure (for
 *   example `MODEL_REFUSED` or `INSUFFICIENT_DATA`); for [TrainingOutcomeKind.REGISTRY_REFUSED]: the
 *   refusal reason. Null otherwise.
 * @property modelId the model added, or the model that was refused; null when there was none
 * @property corpusRows rows with a label given to the training; null when the corpus was not built
 * @property detail a short text for the log and the status screen, never used for a decision
 */
data class TrainingOutcome(
    val atMs: Long,
    val kind: TrainingOutcomeKind,
    val failureCode: String? = null,
    val modelId: String? = null,
    val corpusRows: Int? = null,
    val detail: String = "",
) {

    val isSuccess: Boolean get() = kind == TrainingOutcomeKind.MODEL_ADDED
}

/**
 * [TrainingOutcome] as one line of text, for a setting of the plugin:
 * `1|<atMs>|<kind>|<failureCode>|<modelId>|<corpusRows>|<detail>`, an empty field for null.
 * The detail is last, so it may hold `|`. Line breaks are replaced by spaces and the detail is cut
 * at [MAX_DETAIL] characters.
 */
object TrainingOutcomeText {

    const val MAX_DETAIL = 300
    private const val VERSION = "1"
    private const val SEPARATOR = '|'
    private const val FIELDS = 7

    fun encode(outcome: TrainingOutcome): String = listOf(
        VERSION,
        outcome.atMs.toString(),
        outcome.kind.name,
        clean(outcome.failureCode.orEmpty()),
        clean(outcome.modelId.orEmpty()),
        outcome.corpusRows?.toString().orEmpty(),
        cleanDetail(outcome.detail),
    ).joinToString(SEPARATOR.toString())

    /** Null for an empty or broken text, or a text of another version. */
    fun decode(text: String): TrainingOutcome? {
        val parts = text.split(SEPARATOR, limit = FIELDS)
        if (parts.size != FIELDS || parts[0] != VERSION) return null
        val atMs = parts[1].toLongOrNull() ?: return null
        val kind = TrainingOutcomeKind.entries.firstOrNull { it.name == parts[2] } ?: return null
        val rows = if (parts[5].isEmpty()) null else parts[5].toIntOrNull() ?: return null
        return TrainingOutcome(
            atMs = atMs,
            kind = kind,
            failureCode = parts[3].ifEmpty { null },
            modelId = parts[4].ifEmpty { null },
            corpusRows = rows,
            detail = parts[6],
        )
    }

    /**
     * The kind field of [text] as it is written, also for a kind or a version this code does not
     * know (where [decode] gives null). For the status screen, so it can show the raw code instead of
     * "no run". Null when [text] has no kind field, or an empty one.
     */
    fun storedKind(text: String): String? = text.split(SEPARATOR, limit = FIELDS).getOrNull(2)?.ifEmpty { null }

    /**
     * The time field of [text] (epoch ms), also where [decode] gives null. Null when the field is
     * missing or is not a number. Used with [storedKind] by the status screen.
     */
    fun storedAtMs(text: String): Long? = text.split(SEPARATOR, limit = FIELDS).getOrNull(1)?.toLongOrNull()

    /** The detail as it is stored: no line break, at most [MAX_DETAIL] characters. */
    fun cleanDetail(detail: String): String = detail.replace('\n', ' ').replace('\r', ' ').take(MAX_DETAIL)

    private fun clean(field: String): String = field.replace(SEPARATOR, '_').replace('\n', ' ').replace('\r', ' ')
}
