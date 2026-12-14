// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.PromotionBlock
import app.aaps.plugins.aimilearning.registry.RefusalReason
import app.aaps.plugins.aimilearning.registry.RegistryOutcome

/**
 * What a gesture of the user on the status screen gave: [ServedModelHolder.turnOnByUser] or
 * [ServedModelHolder.turnOffByUser]. Only [DONE] means the change is saved.
 */
enum class ModelGestureResult {

    /** The change is saved. */
    DONE,

    /** The list of models (the registry file) could not be read or is not valid. Nothing changed. */
    LIST_NOT_READABLE,

    /** The model is no longer in the list, or no longer ready, or the list kept changing. Nothing changed. */
    LIST_CHANGED,

    /**
     * The model file is missing or could not be read, or one read of it did not match the list and a
     * second read did not confirm it. Nothing changed; the user can try again.
     */
    FILE_NOT_READABLE,

    /**
     * The model file does not match the list (fingerprint or size), on two reads. The model is
     * stopped for safety and the list says so.
     */
    FILE_DAMAGED,

    /** The model engine is not available on this phone. Nothing changed. */
    NO_ENGINE,

    /** The model engine refused the file, or the file does not match the list. Nothing changed. */
    ENGINE_REFUSED,

    /** The model no longer passes the checks needed to turn it on. Nothing changed. */
    CHECKS_NOT_PASSED,

    /** A model was turned on less than 7 days ago, and that is the only check that fails. Nothing changed. */
    TOO_SOON,

    /**
     * The list of models could not be written. Nothing changed in the list. (When the file was
     * damaged, the model is still not used until the app restarts, and the next try writes the stop.)
     */
    NOT_SAVED,

    /**
     * Turn off only: the model is no longer used on this phone (the private record is cleared), but
     * the list of models could not be written, so it still names the model as active.
     */
    OFF_LIST_NOT_SAVED,

    /** Spec 7 D7-19, "Use now": fewer than about 14 days of glucose readings, so the trial cannot be judged. Nothing changed. */
    BASELINE_MISSING,
}

/** The result for a refused turn on. Pure. */
internal fun turnOnRefusal(refused: RegistryOutcome.Refused): ModelGestureResult = when (refused.reason) {
    RefusalReason.UNKNOWN_MODEL, RefusalReason.WRONG_STATE -> ModelGestureResult.LIST_CHANGED
    RefusalReason.REGISTRY_NOT_VALID                       -> ModelGestureResult.LIST_NOT_READABLE
    RefusalReason.INTEGRITY_MISMATCH                       -> ModelGestureResult.FILE_DAMAGED
    RefusalReason.PROMOTION_BLOCKED                        ->
        // "Too soon" only when it is the only block: with other blocks, waiting is not enough.
        if (refused.promotionBlocks == listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION)) ModelGestureResult.TOO_SOON
        else ModelGestureResult.CHECKS_NOT_PASSED
    else                                                   -> ModelGestureResult.CHECKS_NOT_PASSED
}
