// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

/**
 * What [MlValueModelHolder.recordShadowEvidence] (AIMI) or
 * [app.aaps.plugins.ml.residual.MlResidualModelHolder.recordResidualEvidence] (OpenAPS SMB, which
 * never gives [PROMOTED] or [BACK_TO_SHADOW]) did with the evidence of a challenger.
 */
enum class ShadowEvidenceWrite {

    /** Evidence written, and the SHADOW model passed the promotion rule: it is READY now. */
    PROMOTED,

    /** Evidence written; the model stays in SHADOW (the promotion rule does not pass yet). */
    STILL_SHADOW,

    /** Evidence written; the READY model still passes the rule and stays READY. */
    STILL_READY,

    /** Evidence written; the READY model no longer passes the rule and is back in SHADOW. */
    BACK_TO_SHADOW,

    /** Evidence written; a live hypo veto event rejected the model (`HYPO_VETO_LIVE`). */
    REJECTED_HYPO_VETO,

    /**
     * Nothing written: no new answer changed what was measured (predictions, errors, hypo set), and
     * the model keeps its state. Only the end of the evidence would move, so the registry is not
     * rewritten. This happens while the switch `aimi_ml_aimi_inference` is off.
     */
    UNCHANGED,

    /** Nothing written: the model is no longer the challenger the evidence was computed for. */
    MOVED_ON,

    /** Nothing written: the registry machine refused the evidence (see the log). */
    REFUSED,

    /** Nothing written: the registry cannot be read or is not valid. */
    LIST_NOT_READABLE,

    /** Nothing written: the write failed, or the registry kept changing. */
    NOT_SAVED,
}
