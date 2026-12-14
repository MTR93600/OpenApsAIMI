// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.serving.ModelGestureResult

/**
 * The gestures of the user on the model list (spec 7 section 2.2: only a gesture of the user turns a
 * model on). The rules here are pure, so they are tested without a screen.
 */
enum class MlModelAction {

    /** On a READY row: turn this model on. */
    TURN_ON,

    /** On the ACTIVE row: turn the model off. The host then uses its usual value. */
    TURN_OFF,

    /** Spec 7 D7-19: on a SHADOW or READY AIMI row, with the expert switch on and no trial running: start the direct trial. */
    USE_NOW,

    /** Spec 7 D7-19: on the row of the running trial: stop the trial. The model is kept. */
    STOP_TRIAL,
}

/** The button of a model row, or null when the row has none. */
internal fun modelAction(state: ModelState): MlModelAction? = when (state) {
    ModelState.READY  -> MlModelAction.TURN_ON
    ModelState.ACTIVE -> MlModelAction.TURN_OFF
    ModelState.SHADOW, ModelState.RETIRED, ModelState.REJECTED, ModelState.QUARANTINED -> null
}

/**
 * Spec 7 D7-19: the button of [row] in [section]. With the direct trial allowed, the row of the running
 * trial gets [MlModelAction.STOP_TRIAL] and, when no trial runs, a SHADOW or READY row gets
 * [MlModelAction.USE_NOW]. Otherwise the usual button of its state ([modelAction]).
 */
internal fun rowAction(row: MlModelRow, section: MlModelSection): MlModelAction? {
    val trial = section.trial
    if (trial != null && trial.allowed) {
        if (trial.modelId != null && row.modelId == trial.modelId) return MlModelAction.STOP_TRIAL
        if (trial.modelId == null && (row.state == ModelState.SHADOW || row.state == ModelState.READY)) return MlModelAction.USE_NOW
    }
    return modelAction(row.state)
}

/**
 * True when the button [action] can be pressed. Nothing can be pressed while a gesture runs
 * ([working]). A model can be turned on only where the model engine works ([kernelAvailable]):
 * otherwise it would be active and never answer. Turning off is always possible.
 */
internal fun actionEnabled(action: MlModelAction, kernelAvailable: Boolean, working: Boolean): Boolean = when {
    working                         -> false
    action == MlModelAction.TURN_ON -> kernelAvailable
    action == MlModelAction.USE_NOW -> kernelAvailable
    else                            -> true
}

/** One paragraph of the turn on dialog. The screen gives each one its own string, per host. */
enum class MlTurnOnLine {

    /**
     * What changes. AIMI: the model value can replace the usual AIMI value, within every AIMI safety
     * step. OpenAPS SMB: the model can add or remove a little insulin to the SMB.
     */
    WHAT_CHANGES,

    /**
     * OpenAPS SMB only: how much, at most 0.05 U per SMB and at most a quarter of the SMB of
     * OpenAPS SMB, half of that or nothing in a situation with little data.
     */
    SMB_LIMITS,

    /** OpenAPS SMB only: it never gives an SMB when OpenAPS SMB gives none. */
    SMB_NEVER_CREATES,

    /** OpenAPS SMB only: max IOB, max SMB and the stop at low glucose still apply after it. */
    SMB_HOST_LIMITS,

    /** Another model is active now and will be turned off. Needs the short id of that model. */
    REPLACES_ACTIVE,

    /** The switch is off: the model is used only once the switch is on. */
    SWITCH_OFF,

    /** The switch is on but the plugin is off: the model is used only once the plugin is on. */
    PLUGIN_OFF,

    /** How to undo it: Turn off on this screen, or the switch. */
    HOW_TO_UNDO,

    /**
     * A safety check that stops the model (for example a low after the model added insulin) brings
     * back by itself an earlier model the user turned on and did not turn off, or else the usual
     * value.
     */
    AUTO_ROLLBACK,

    /** This is not medical advice. Talk to your care team before you turn it on. */
    NOT_MEDICAL_ADVICE,
}

/**
 * The paragraphs of the turn on dialog, in order. [switch] is the state of the switch of [host];
 * [activeShortId] is the short id of the model ACTIVE now, or null. Every dialog says what changes,
 * how to undo it, the automatic rollback and the medical note. The OpenAPS SMB dialog also says how
 * much the model can change, that it never gives an SMB alone, and that every limit still applies.
 */
internal fun turnOnDialogLines(switch: MlSwitchState, activeShortId: String?, host: MlModelHost): List<MlTurnOnLine> = buildList {
    add(MlTurnOnLine.WHAT_CHANGES)
    if (host == MlModelHost.OPENAPS_SMB) {
        add(MlTurnOnLine.SMB_LIMITS)
        add(MlTurnOnLine.SMB_NEVER_CREATES)
        add(MlTurnOnLine.SMB_HOST_LIMITS)
    }
    if (activeShortId != null) add(MlTurnOnLine.REPLACES_ACTIVE)
    when (switch) {
        MlSwitchState.OFF           -> add(MlTurnOnLine.SWITCH_OFF)
        MlSwitchState.ON_PLUGIN_OFF -> add(MlTurnOnLine.PLUGIN_OFF)
        MlSwitchState.ON            -> Unit
    }
    add(MlTurnOnLine.HOW_TO_UNDO)
    add(MlTurnOnLine.AUTO_ROLLBACK)
    add(MlTurnOnLine.NOT_MEDICAL_ADVICE)
}

/** The confirmation dialog shown before a gesture. */
sealed interface MlModelDialog {

    /** The host of the model: the gesture goes to the holder of this host. */
    val host: MlModelHost

    /** Turn on [modelId] (shown as [shortId]). [activeShortId] is the model active now, or null. */
    data class TurnOn(
        val modelId: String,
        val shortId: String,
        val activeShortId: String?,
        val lines: List<MlTurnOnLine>,
        override val host: MlModelHost,
    ) : MlModelDialog

    /** Turn off the active model [shortId]. */
    data class TurnOff(val shortId: String, override val host: MlModelHost) : MlModelDialog

    /** Spec 7 D7-19: start the direct trial of [modelId] (shown as [shortId]). */
    data class UseNow(val modelId: String, val shortId: String, override val host: MlModelHost) : MlModelDialog

    /** Spec 7 D7-19: stop the direct trial of [shortId]. */
    data class StopTrial(val shortId: String, override val host: MlModelHost) : MlModelDialog
}

/** The dialog for [action] on [row], or null when the row has no such gesture. */
internal fun dialogFor(action: MlModelAction, row: MlModelRow, model: MlModelSection): MlModelDialog? {
    if (rowAction(row, model) != action) return null
    return when (action) {
        MlModelAction.TURN_ON    -> {
            val active = (model.registry as? MlRegistryView.Models)?.activeModelId
            MlModelDialog.TurnOn(row.modelId, row.shortId, active, turnOnDialogLines(model.switch, active, model.host), model.host)
        }
        MlModelAction.TURN_OFF   -> MlModelDialog.TurnOff(row.shortId, model.host)
        MlModelAction.USE_NOW    -> MlModelDialog.UseNow(row.modelId, row.shortId, model.host)
        MlModelAction.STOP_TRIAL -> MlModelDialog.StopTrial(row.shortId, model.host)
    }
}

/** The message shown after a gesture: what was asked, on which host, and what happened. */
@Immutable
data class MlGestureNotice(val action: MlModelAction, val result: ModelGestureResult, val host: MlModelHost) {

    /** Shown in the error color: the change was not done as asked. */
    val isError: Boolean get() = result != ModelGestureResult.DONE
}
