// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

/** Why a check did not record evidence. Nothing is written for these; the next check tries again. */
enum class MlShadowSkip {

    /** The plugin is off. */
    PLUGIN_OFF,

    /** A check is already going on. */
    ALREADY_RUNNING,

    /** No SHADOW or READY model, or the registry cannot be read. */
    NO_CHALLENGER,

    /** The shadow phase started less than [ShadowSchedule.EVIDENCE_LAG_MS] ago: no tick is final yet. */
    TOO_EARLY,

    /** The clock is before the end of the evidence already stored (the clock went back). */
    CLOCK_WENT_BACK,

    /**
     * Samples of the capture that are older than the end of the evidence are not in the table yet
     * as final rows (still in memory, being written, or pending in the table), and no tick after the
     * stored evidence could be judged.
     */
    SAMPLES_NOT_WRITTEN_YET,

    /** The samples or the glucose could not be read. */
    DATA_NOT_READ,

    /** The plugin was turned off while the samples were read. */
    PLUGIN_TURNED_OFF,

    /** OpenAPS SMB only: no native kernel, so the challenger cannot be run on the stored ticks. */
    KERNEL_MISSING,

    /** OpenAPS SMB only: the challenger has no training reference, so no error can be compared. */
    NO_REFERENCE,

    /** OpenAPS SMB only: the file of the challenger is missing, does not match, or the kernel refuses it. */
    MODEL_NOT_READABLE,
}
