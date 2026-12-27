// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.aimi.AimiTrialStatus
import app.aaps.plugins.ml.aimi.AimiTrialTexts
import app.aaps.plugins.ml.aimi.MlAimiPath
import app.aaps.plugins.ml.residual.MlResidualPath
import app.aaps.plugins.ml.serving.MlLastAnswer
import app.aaps.plugins.ml.serving.MlServingStatus
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.RegistryStatus

/** The host of a model card. Each host has its own models, switch and texts. */
enum class MlModelHost {

    /** AIMI, RESIDUAL models (spec 7 D7-18): the model can add or remove a little insulin to the UAM model value. */
    AIMI,

    /** OpenAPS SMB, RESIDUAL models: the model can add or remove a little insulin to the SMB. */
    OPENAPS_SMB,
}

/**
 * The "Model" section of one host on the status screen (spec 6 section 5 bis, spec 7). Made from
 * [MlServingStatus] by `toModelSection`. Only real state, never an invented value.
 */
@Immutable
data class MlModelSection(
    val kernelAvailable: Boolean,
    val switch: MlSwitchState,
    val registry: MlRegistryView,
    /** Null before the first AIMI loop run since the app started. */
    val lastOutcome: MlOutcomeRow?,
    /** One row per kind with at least one loop run, in the order of [MlOutcomeKind]. */
    val outcomes: List<MlOutcomeRow>,
    /** The full model folder, or null when this device has none. */
    val folderPath: String?,
    val folderIsFallback: Boolean,
    val host: MlModelHost,
    /** Spec 7 D7-19: the direct trial of the AIMI host; null for OpenAPS SMB or when not read. */
    val trial: MlTrialView? = null,
)

/**
 * Spec 7 D7-19: the direct trial as the screen shows it. [allowed] is the expert switch (with the AIMI
 * switch); [modelId] the model of the running trial, or null. [lastStopReason] is the reason of the last
 * automatic stop in words, or null. [daily] are the per-day errors of the last silent evaluation of
 * [dailyShortId]; [vetoEvents] how often that model asked for more insulin than the usual value before
 * a low.
 */
@Immutable
data class MlTrialView(
    val allowed: Boolean,
    val modelId: String?,
    val shortId: String?,
    val startMs: Long?,
    val stops: Long,
    val lastStopMs: Long?,
    val lastStopReason: TextRef?,
    val dailyShortId: String?,
    val daily: List<MlTrialDay>,
    val vetoEvents: Int?,
)

/** One day of the trial screen: [day] in epoch days of the phone's time zone, errors in U. */
@Immutable
data class MlTrialDay(val day: Long, val ticks: Int, val modelMaeU: Double, val referenceMaeU: Double)

/** The switch of the host (`aimi_ml_aimi_inference` or `aimi_ml_smb_adjustment`) as the model sees it. */
enum class MlSwitchState {

    /** Switch off: the model is never asked. */
    OFF,

    /** Switch on and plugin on: the model is asked. */
    ON,

    /** Switch on, but the plugin is off: the model is never asked. */
    ON_PLUGIN_OFF,
}

/** The registry of one host, as the screen shows it. */
sealed interface MlRegistryView {

    /** The registry could not be read. The screen must not say "no model": it does not know. */
    data object NotReadable : MlRegistryView

    /** The registry was read and holds no model. */
    data object NoModel : MlRegistryView

    /**
     * The models of the registry: the active one first, then the challenger, then the others, newest
     * first.
     * - [activeModelId]: the short id of the ACTIVE model, null when there is none.
     * - [activeUse]: which model gives the value now, and if none does, why.
     * - [trialModelId]: the short id of the model on direct trial, null when no trial runs.
     */
    data class Models(
        val rows: List<MlModelRow>,
        val activeModelId: String?,
        val activeUse: MlActiveUse,
        val trialModelId: String? = null,
    ) : MlRegistryView
}

/**
 * Which model gives the value now. The screen says "in use" only for [IN_USE], which needs the same
 * conditions as the tick: switch on, plugin on, engine available, model turned on on this phone, and
 * served by the holder ([RegistryStatus.Known.activeServed]). The first condition that fails gives the
 * reason, in the order of this enum.
 */
enum class MlActiveUse {

    /**
     * A model runs on a direct trial AND it gave the value on the last loop run. In production.
     *
     * First of this enum because the tick asks the trial first: `MlAimiPath.compute` returns the
     * answer of the trial model before it ever reads the registry, so a trial wins over an ACTIVE
     * model as well as over no model at all. The screen used to miss this completely - the trial is
     * kept in its own setting and never written to the registry, so the registry said "no model is
     * in use" while the trial was setting the SMB.
     *
     * This one is said on evidence, not on the setting: `MlServingStatus.lastAnswer` names the model
     * that really answered, and its run must be the last run the path saw.
     */
    DIRECT_TRIAL,

    /**
     * A trial is set, but no loop run has happened yet, so nothing is known.
     *
     * The evidence lives in memory and starts empty, so this is what the screen shows for a few
     * minutes after the app starts. Saying "it is not answering" there would be a lie: it has not
     * been asked.
     */
    DIRECT_TRIAL_NO_RUN,

    /**
     * A trial is set and the loop ran, but the trial did NOT give the value on that run.
     *
     * The usual reason is the one the tick logs as `OUTCOME_TRIAL_NOT_LOADED`: the model file is not
     * loaded, so the ordinary path answered. Before this state existed the screen announced the
     * trial anyway.
     */
    DIRECT_TRIAL_SILENT,

    /** The registry has no ACTIVE model. */
    NONE,

    /** The ACTIVE model was not turned on on this phone. */
    NOT_BOUND,

    /** The switch is off. */
    SWITCH_OFF,

    /** The switch is on, but the plugin is off. */
    PLUGIN_OFF,

    /** The model engine is not available on this phone. */
    NO_ENGINE,

    /** The holder does not serve it now: file not loaded or checked yet, stopped for safety, or list not checked recently. */
    NOT_SERVED,

    /**
     * Every condition is met, but the ACTIVE model did not give the value on the last loop run.
     *
     * Conditions are a setup; this is what happened. The two can differ, and when they do the user
     * needs to be told the model is NOT in production, whatever the settings say.
     */
    NOT_ANSWERING,

    /** The ACTIVE model is used on the loop runs of its host, within every limit of the host. */
    IN_USE,
}

/**
 * One model of the list. [modelId] is the full id, for the turn on gesture; the screen shows
 * [shortId]. [onTrial] is true for the model of a running direct trial: its row must not read its
 * registry state, because that state says the value is not used while the trial is setting the SMB.
 */
@Immutable
data class MlModelRow(val shortId: String, val state: ModelState, val modelId: String, val onTrial: Boolean = false)

/**
 * What happened on one kind of loop run. One string per kind. [codes] keeps the raw outcome
 * codes with their counts, for support; the screen shows them in small text for the kinds that
 * group several codes ([MlOutcomeKind.groupsCodes]).
 */
@Immutable
data class MlOutcomeRow(val kind: MlOutcomeKind, val count: Long, val codes: List<MlOutcomeCode>)

@Immutable
data class MlOutcomeCode(val code: String, val count: Long)

/**
 * The kinds of [MlAimiPath] and [MlResidualPath] outcomes. The order is the order of the rows on the
 * screen.
 */
enum class MlOutcomeKind(val groupsCodes: Boolean = false) {

    /**
     * The direct trial gave the value on this run. First, because these are the runs where a model
     * really set the dose - and until 2026-12-27 they had no kind at all and fell into [OTHER],
     * which put the most important ticks of the screen in the bucket meant for codes nobody reads.
     */
    ANSWERED_TRIAL,

    ANSWERED_ACTIVE,
    ANSWERED_SHADOW,

    /** A trial was set, but its model was not loaded, so the ordinary path answered instead. */
    TRIAL_NOT_LOADED,
    SWITCH_OFF,
    NO_MODEL(groupsCodes = true),
    ACTIVE_NOT_BOUND,
    ACTIVE_STALE,
    MISSING_INPUT(groupsCodes = true),
    KERNEL_FAILED(groupsCodes = true),
    NON_FINITE,
    MAX_SMB_UNKNOWN,
    NOT_VALUE_HOST,

    /** The host gave no SMB on this run (UAM model value 0 for AIMI): the model never creates one. */
    NO_HOST_SMB,

    /** The context of the run had no data, or was not known: the cap was 0. */
    CONTEXT_OFF(groupsCodes = true),

    /** An `error:` outcome or a code this screen does not know. */
    OTHER(groupsCodes = true),
}

/** The kind of the raw outcome [code] of [MlAimiPath] or [MlResidualPath]. */
internal fun outcomeKind(code: String): MlOutcomeKind = when {
    code == MlAimiPath.OUTCOME_TRIAL                                                 -> MlOutcomeKind.ANSWERED_TRIAL
    code == MlAimiPath.OUTCOME_TRIAL_NOT_LOADED                                      -> MlOutcomeKind.TRIAL_NOT_LOADED
    code == MlAimiPath.OUTCOME_ACTIVE                                                -> MlOutcomeKind.ANSWERED_ACTIVE
    code == MlAimiPath.OUTCOME_SHADOW                                                -> MlOutcomeKind.ANSWERED_SHADOW
    code == MlAimiPath.OUTCOME_SWITCH_OFF                                            -> MlOutcomeKind.SWITCH_OFF
    code == MlAimiPath.OUTCOME_NOT_VALUE_HOST                                        -> MlOutcomeKind.NOT_VALUE_HOST
    code == MlAimiPath.OUTCOME_NON_FINITE                                            -> MlOutcomeKind.NON_FINITE
    code == MlAimiPath.OUTCOME_MAX_SMB_UNKNOWN                                       -> MlOutcomeKind.MAX_SMB_UNKNOWN
    code == MlResidualPath.OUTCOME_BASELINE_ZERO                                      -> MlOutcomeKind.NO_HOST_SMB
    code == MlResidualPath.OUTCOME_CONTEXT_UNKNOWN                                    -> MlOutcomeKind.CONTEXT_OFF
    code.startsWith(MlResidualPath.OUTCOME_CONTEXT_OFF)                               -> MlOutcomeKind.CONTEXT_OFF
    code == MlAimiPath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_NOT_BOUND -> MlOutcomeKind.ACTIVE_NOT_BOUND
    code == MlAimiPath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_STALE     -> MlOutcomeKind.ACTIVE_STALE
    code.startsWith(MlAimiPath.OUTCOME_NO_MODEL)                                     -> MlOutcomeKind.NO_MODEL
    code.startsWith(MlAimiPath.OUTCOME_FALLBACK)                                     -> MlOutcomeKind.MISSING_INPUT
    code.startsWith(MlAimiPath.OUTCOME_KERNEL)                                       -> MlOutcomeKind.KERNEL_FAILED
    else                                                                              -> MlOutcomeKind.OTHER
}

/** The rows of the outcome counters: one per kind that happened, codes sorted by count, then by name. */
internal fun outcomeRows(counts: Map<String, Long>): List<MlOutcomeRow> =
    counts.entries
        .filter { it.value > 0 }
        .groupBy { outcomeKind(it.key) }
        .map { (kind, entries) ->
            MlOutcomeRow(
                kind = kind,
                count = entries.sumOf { it.value },
                codes = entries.map { MlOutcomeCode(it.key, it.value) }.sortedWith(compareByDescending<MlOutcomeCode> { it.count }.thenBy { it.code }),
            )
        }
        .sortedBy { it.kind.ordinal }

/** The short id of a model for the screen: the first [SHORT_ID_LENGTH] characters, then "…". */
internal fun shortModelId(modelId: String): String =
    if (modelId.length <= SHORT_ID_LENGTH) modelId else modelId.take(SHORT_ID_LENGTH) + "…"

internal const val SHORT_ID_LENGTH = 12

/** The order of the model rows: active, then challenger, then the others; newest first in each group. */
private fun ModelEntry.rank(): Int = when (state) {
    ModelState.ACTIVE      -> 0
    ModelState.READY       -> 1
    ModelState.SHADOW      -> 1
    ModelState.RETIRED     -> 2
    ModelState.QUARANTINED -> 3
    ModelState.REJECTED    -> 4
}

/**
 * [trialId] is the FULL id of the model on direct trial, or null - full, so a row is matched on the
 * whole id and not on the shortened one two models could share. It comes first in [MlActiveUse]
 * because the tick asks the trial first, so it decides the value whether or not the registry has an
 * ACTIVE model.
 *
 * [answeredLastRun] is what the serving path recorded for the LAST run it saw, or null when no model
 * answered it. [sawARun] says whether there has been a run at all. Together they turn "a model is set
 * up to answer" into "a model answered", which is the only thing that means in production.
 */
internal fun RegistryStatus.toView(
    switch: MlSwitchState,
    kernelAvailable: Boolean,
    trialId: String? = null,
    answeredLastRun: MlLastAnswer? = null,
    sawARun: Boolean = false,
): MlRegistryView = when (this) {
    RegistryStatus.NotReadable -> MlRegistryView.NotReadable
    is RegistryStatus.Known    -> {
        val models = registry.models.sortedWith(compareBy<ModelEntry> { it.rank() }.thenByDescending { it.createdAtMs })
        if (models.isEmpty()) MlRegistryView.NoModel
        else MlRegistryView.Models(
            rows = models.map { MlModelRow(shortModelId(it.modelId), it.state, it.modelId, onTrial = it.modelId == trialId) },
            activeModelId = registry.active?.let { shortModelId(it.modelId) },
            trialModelId = trialId?.let { shortModelId(it) },
            activeUse = when {
                trialId != null && !sawARun           -> MlActiveUse.DIRECT_TRIAL_NO_RUN
                trialId != null                       ->
                    if (answeredLastRun?.modelId == trialId) MlActiveUse.DIRECT_TRIAL else MlActiveUse.DIRECT_TRIAL_SILENT
                registry.active == null               -> MlActiveUse.NONE
                !activeBound                          -> MlActiveUse.NOT_BOUND
                switch == MlSwitchState.OFF           -> MlActiveUse.SWITCH_OFF
                switch == MlSwitchState.ON_PLUGIN_OFF -> MlActiveUse.PLUGIN_OFF
                !kernelAvailable                      -> MlActiveUse.NO_ENGINE
                !activeServed                         -> MlActiveUse.NOT_SERVED
                // Before the first run there is no evidence either way. Saying "not answering" then
                // would read as a fault, so the set up answer stands until a run contradicts it.
                sawARun && answeredLastRun?.modelId != registry.active?.modelId -> MlActiveUse.NOT_ANSWERING
                else                                  -> MlActiveUse.IN_USE
            },
        )
    }
}

/**
 * The pure part of the model section of one host: from the real state to what the screen shows. Same
 * rules for both hosts.
 *
 * [trial] is passed in rather than put on the result afterwards, so ONE function decides what the
 * section says. It used to be attached with `copy(trial = ...)` after this function had already
 * written "no model is in use", and the two could not agree because neither could see the other.
 * Only the AIMI host has a trial; the OpenAPS SMB host passes null.
 */
internal fun MlServingStatus.toModelSection(trial: MlTrialView? = null): MlModelSection {
    val rows = outcomeRows(outcomeCounts)
    val last = lastOutcome?.let { MlOutcomeRow(outcomeKind(it), outcomeCounts[it] ?: 0L, listOf(MlOutcomeCode(it, outcomeCounts[it] ?: 0L))) }
    val switch = when {
        !switchOn -> MlSwitchState.OFF
        !pluginOn -> MlSwitchState.ON_PLUGIN_OFF
        else      -> MlSwitchState.ON
    }
    // A trial decides only while it is allowed and names a model: `MlAimiTrial.modelId()` already
    // returns null when the setting is off, so turning the setting off takes the sentence back.
    val trialId = trial?.takeIf { it.allowed }?.modelId
    // Evidence, not setup: an answer counts only when it belongs to the LAST run the path saw. That
    // comparison replaces a freshness window, which would have been a number to guess and to tune.
    val answeredLastRun = lastAnswer?.takeIf { it.atMs == lastTickMs }
    return MlModelSection(
        trial = trial,
        kernelAvailable = kernelAvailable,
        switch = switch,
        registry = registry.toView(switch, kernelAvailable, trialId, answeredLastRun, sawARun = lastTickMs != null),
        lastOutcome = last,
        outcomes = rows,
        folderPath = folder.shownPath,
        folderIsFallback = folder.shownPath != null && folder.isFallback,
        host = host,
    )
}

/**
 * Spec 7 D7-19: the direct trial for the screen. Pure. [registry] gives the veto count of the model the
 * per-day errors are about.
 */
internal fun AimiTrialStatus.toTrialView(registry: RegistryStatus): MlTrialView {
    val vetoEvents = (registry as? RegistryStatus.Known)?.registry?.models?.firstOrNull { it.modelId == dailyModelId }?.liveVetoEvents
    return MlTrialView(
        allowed = allowed,
        modelId = modelId,
        shortId = modelId?.let { shortModelId(it) },
        startMs = startMs,
        stops = stops,
        lastStopMs = lastStopMs,
        lastStopReason = if (lastStopCode != null && lastStopDetail != null) AimiTrialTexts.reason(lastStopCode, lastStopDetail) else null,
        dailyShortId = dailyModelId?.let { shortModelId(it) },
        daily = daily.map { MlTrialDay(it.day, it.ticks, it.modelMaeU, it.referenceMaeU) },
        vetoEvents = vetoEvents,
    )
}
