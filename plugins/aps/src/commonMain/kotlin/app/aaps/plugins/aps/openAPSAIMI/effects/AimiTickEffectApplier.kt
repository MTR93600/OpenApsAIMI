package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the shell may use of one tick, see `DetermineBasalaimiSMB2.checkedTickOutput`.
 *
 * @property result the decision to give to the loop: the result of the tick, or its safe hold when the output was refused.
 * @property effects the effects to apply. Empty when the output was refused.
 * @property refusal why the output was refused, or null when it was accepted.
 */
internal class AimiCheckedTickOutput(
    val result: RT,
    val effects: List<AimiTickEffect.Output>,
    val refusal: String?,
)

/** The output of a tick holds an effect the shell cannot read. The tick then ends in its safe hold. */
internal class AimiTickOutputRefusedException(reason: String) : IllegalStateException("the output of the tick is refused ($reason)")

/**
 * What the shell does for each kind of effect of a tick. A shell overrides the kinds it can apply.
 * A kind that is not overridden throws, and [AimiTickEffectApplier] reports it as a failed effect:
 * an effect must never be dropped without a word.
 */
internal interface AimiTickEffectHandlers {

    fun ack(effect: AimiTickEffect.Ack): Unit = noHandler(effect)

    fun settingsOverlay(effect: AimiTickEffect.SettingsOverlay): Unit = noHandler(effect)

    fun dbCommand(effect: AimiTickEffect.DbCommand): Unit = noHandler(effect)

    fun notify(effect: AimiTickEffect.Notify): Unit = noHandler(effect)

    fun dismiss(effect: AimiTickEffect.Dismiss): Unit = noHandler(effect)

    fun record(effect: AimiTickEffect.Record): Unit = noHandler(effect)

    fun request(effect: AimiTickEffect.Request): Unit = noHandler(effect)

    fun publish(effect: AimiTickEffect.Publish): Unit = noHandler(effect)

    private fun noHandler(effect: AimiTickEffect.Output): Nothing =
        throw UnsupportedOperationException("this shell has no handler for the effect kind ${effect.kind} (${effect::class.simpleName})")
}

/**
 * Applies the effects of one tick, in the order of the design
 * (`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, section 12 decies):
 *
 * 1. [applyBeforeResult], right after the tick and before the shell gives the decision to the loop:
 *    every [AimiTickEffect.Ack], then every [AimiTickEffect.SettingsOverlay], then every
 *    [AimiTickEffect.DbCommand], then every [AimiTickEffect.Record] that holds the state of a learner
 *    (`AimiTickRecords.STATE_STREAMS`). The next tick must see these.
 * 2. The shell gives the decision to the loop.
 * 3. [applyAfterResult]: the notifications, the other records, the requests and the publications,
 *    in the order of the list.
 *
 * Inside each group the order of the list is kept.
 *
 * **One effect that fails does not stop the others and does not change the decision.** The failure
 * goes to [onFailure] and the next effect is applied. A cancelled coroutine is not a failure: it is
 * thrown on.
 *
 * The list must have passed [aimiCheckTickEffects] before: this class knows every kind it gets.
 *
 * @param onFailure told about each effect that could not be applied. It must not throw.
 */
internal class AimiTickEffectApplier(
    private val handlers: AimiTickEffectHandlers,
    private val onFailure: (effect: AimiTickEffect.Output, failure: Exception) -> Unit,
) {

    /** Step 1: the effects the next tick must see. */
    fun applyBeforeResult(effects: List<AimiTickEffect.Output>) {
        effects.forEach { if (it is AimiTickEffect.Ack) isolated(it) { handlers.ack(it) } }
        effects.forEach { if (it is AimiTickEffect.SettingsOverlay) isolated(it) { handlers.settingsOverlay(it) } }
        effects.forEach { if (it is AimiTickEffect.DbCommand) isolated(it) { handlers.dbCommand(it) } }
        effects.forEach { if (it is AimiTickEffect.Record && isLearnerState(it)) isolated(it) { handlers.record(it) } }
    }

    /** Step 3: everything [applyBeforeResult] did not apply. */
    fun applyAfterResult(effects: List<AimiTickEffect.Output>) {
        effects.forEach { effect ->
            when (effect) {
                is AimiTickEffect.Notify                                                           -> isolated(effect) { handlers.notify(effect) }
                is AimiTickEffect.Dismiss                                                          -> isolated(effect) { handlers.dismiss(effect) }
                is AimiTickEffect.Record                                                           -> if (!isLearnerState(effect)) isolated(effect) { handlers.record(effect) }
                is AimiTickEffect.Request                                                          -> isolated(effect) { handlers.request(effect) }
                is AimiTickEffect.Publish                                                          -> isolated(effect) { handlers.publish(effect) }
                is AimiTickEffect.Ack, is AimiTickEffect.SettingsOverlay, is AimiTickEffect.DbCommand -> Unit
            }
        }
    }

    private fun isLearnerState(record: AimiTickEffect.Record): Boolean = record.stream in AimiTickRecords.STATE_STREAMS

    private inline fun isolated(effect: AimiTickEffect.Output, apply: () -> Unit) {
        try {
            apply()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(effect, failure)
        }
    }
}
