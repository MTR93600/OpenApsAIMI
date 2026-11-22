// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.value.ModelGestureResult

/**
 * The gestures of the user on the model list (spec 7 section 2.2: only a gesture of the user turns a
 * model on). The rules here are pure, so they are tested without a screen.
 */
enum class MlModelAction {

    /** On a READY row: turn this model on. */
    TURN_ON,

    /** On the ACTIVE row: turn the model off. AIMI then uses its usual value. */
    TURN_OFF,
}

/** The button of a model row, or null when the row has none. */
internal fun modelAction(state: ModelState): MlModelAction? = when (state) {
    ModelState.READY  -> MlModelAction.TURN_ON
    ModelState.ACTIVE -> MlModelAction.TURN_OFF
    ModelState.SHADOW, ModelState.RETIRED, ModelState.REJECTED, ModelState.QUARANTINED -> null
}

/**
 * True when the button [action] can be pressed. Nothing can be pressed while a gesture runs
 * ([working]). A model can be turned on only where the model engine works ([kernelAvailable]):
 * otherwise it would be active and never answer. Turning off is always possible.
 */
internal fun actionEnabled(action: MlModelAction, kernelAvailable: Boolean, working: Boolean): Boolean = when {
    working                         -> false
    action == MlModelAction.TURN_ON -> kernelAvailable
    else                            -> true
}

/** One paragraph of the turn on dialog. The screen gives each one its own string. */
enum class MlTurnOnLine {

    /** What changes: the model value can replace the usual AIMI value, within every AIMI safety step. */
    WHAT_CHANGES,

    /** Another model is active now and will be turned off. Needs the short id of that model. */
    REPLACES_ACTIVE,

    /** The switch is off: the model is used only once the switch is on. */
    SWITCH_OFF,

    /** The switch is on but the plugin is off: the model is used only once the plugin is on. */
    PLUGIN_OFF,

    /** How to undo it: Turn off on this screen, or the switch. */
    HOW_TO_UNDO,

    /**
     * A safety check that stops the model brings back by itself an earlier model the user turned on
     * and did not turn off, or else the usual value.
     */
    AUTO_ROLLBACK,

    /** This is not medical advice. Talk to your care team before you turn it on. */
    NOT_MEDICAL_ADVICE,
}

/**
 * The paragraphs of the turn on dialog, in order. [switch] is the state of the switch
 * `aimi_ml_aimi_inference`; [activeShortId] is the short id of the model ACTIVE now, or null.
 * Every dialog says what changes, how to undo it, the automatic rollback and the medical note.
 */
internal fun turnOnDialogLines(switch: MlSwitchState, activeShortId: String?): List<MlTurnOnLine> = buildList {
    add(MlTurnOnLine.WHAT_CHANGES)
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

    /** Turn on [modelId] (shown as [shortId]). [activeShortId] is the model active now, or null. */
    data class TurnOn(
        val modelId: String,
        val shortId: String,
        val activeShortId: String?,
        val lines: List<MlTurnOnLine>,
    ) : MlModelDialog

    /** Turn off the active model [shortId]. */
    data class TurnOff(val shortId: String) : MlModelDialog
}

/** The dialog for [action] on [row], or null when the row has no such gesture. */
internal fun dialogFor(action: MlModelAction, row: MlModelRow, model: MlModelSection): MlModelDialog? {
    if (modelAction(row.state) != action) return null
    return when (action) {
        MlModelAction.TURN_ON  -> {
            val active = (model.registry as? MlRegistryView.Models)?.activeModelId
            MlModelDialog.TurnOn(row.modelId, row.shortId, active, turnOnDialogLines(model.switch, active))
        }
        MlModelAction.TURN_OFF -> MlModelDialog.TurnOff(row.shortId)
    }
}

/** The message shown after a gesture: what was asked and what happened. */
@Immutable
data class MlGestureNotice(val action: MlModelAction, val result: ModelGestureResult) {

    /** Shown in the error color: the change was not done as asked. */
    val isError: Boolean get() = result != ModelGestureResult.DONE
}
