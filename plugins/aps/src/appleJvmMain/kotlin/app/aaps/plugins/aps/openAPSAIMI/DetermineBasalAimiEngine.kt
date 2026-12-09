package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.plugins.aimicontracts.AimiDecisionTrace
import app.aaps.plugins.aimicontracts.AimiEngineState
import app.aaps.plugins.aimicontracts.AimiInputSnapshot
import app.aaps.plugins.aimicontracts.AimiModelBundle
import app.aaps.plugins.aimicontracts.AimiSafetyReport
import app.aaps.plugins.aimicontracts.AimiTherapyCommand
import app.aaps.plugins.aimicontracts.AimiTickResult
import app.aaps.plugins.aimicontracts.toAimiTickResult
import app.aaps.plugins.aimiengine.AimiEngine
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectApplier
import app.aaps.plugins.aps.openAPSAIMI.extensions.withStableBand
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIInsulinDecisionAdapterMTR
import app.aaps.plugins.aps.openAPSAIMI.report.ReportJournal
import kotlinx.coroutines.runBlocking

/**
 * Wires [AimiEngine.evaluate] to [DetermineBasalaimiSMB2.determine_basal].
 *
 * Lives in `:plugins:aps` (not `:plugins:aimi-engine`) because the dependency
 * direction is `aps -> aimi-engine`: putting it in aimi-engine would create a
 * cycle.
 *
 * The snapshot carries glucose deltas, the full profile and IOB history.
 * Remaining gaps are documented in [GAPS].
 */
class DetermineBasalAimiEngine(
    private val plugin: DetermineBasalaimiSMB2,
    private val physioAdapter: AIMIInsulinDecisionAdapterMTR,
) : AimiEngine {

    private val therapyNotesReader = AimiTherapyNotesReader { plugin.persistenceLayer }

    /** The report journal of this engine, made at the first record of a tick, with the time of that tick as its start. */
    private var reportJournal: ReportJournal? = null

    /** The time of the tick whose effects are being applied. Only for the start time of [reportJournal]. */
    private var effectsTickTimeMs: Long = 0L

    /** Applies the effects each tick gives back, see `AimiShellEffectHandlers`. The records of the report journal go to [reportJournal]. */
    private val tickEffectApplier = AimiTickEffectApplier(
        handlers = plugin.shellEffectHandlers(
            reportRecord = { record ->
                val journal = reportJournal ?: ReportJournal(plugin.storage, startedAtMs = effectsTickTimeMs).also { reportJournal = it }
                journal.record(record.stream, record.payload)
            },
        ),
        onFailure = { effect, failure -> plugin.aapsLogger.error(LTag.APS, "AIMI: the effect ${effect.encode()} of the tick could not be applied", failure) },
    )

    override fun evaluate(
        input: AimiInputSnapshot,
        state: AimiEngineState,
        models: AimiModelBundle,
    ): AimiTickResult {
        // Fail-closed on missing glucose (C3): Android's OpenAPSAIMIPlugin returns
        // early without calling determine_basal when glucose data is absent.
        // A missing reading must never become 0.0 mg/dL.
        val glucoseMgdl = input.glucose.glucoseMgdl.valueOrNull
        if (glucoseMgdl == null) {
            return AimiTickResult(
                command = AimiTherapyCommand.Hold(reasonCode = "NO_GLUCOSE_DATA"),
                nextState = state.copy(generation = state.generation + 1),
                trainingEvents = emptyList(),
                persistenceEvents = emptyList(),
                telemetry = AimiDecisionTrace(reasonCode = "NO_GLUCOSE_DATA"),
                safety = AimiSafetyReport(holdReasonCode = "NO_GLUCOSE_DATA"),
                pairedCommand = null,
            )
        }
        // The glucose table is not in the snapshot yet (see GAPS), so it is copied here one time,
        // before the tick, from the IOB calculator of the engine. The stable band of the status
        // below is made from the same copy.
        val glucoseInput = plugin.glucoseInputForTick()
        val glucoseStatus = GlucoseStatusAIMI(
            glucose = glucoseMgdl,
            delta = input.glucose.delta.valueOrNull ?: 0.0,
            shortAvgDelta = input.glucose.shortAvgDelta.valueOrNull ?: 0.0,
            longAvgDelta = input.glucose.longAvgDelta.valueOrNull ?: 0.0,
            noise = input.glucose.noise.valueOrNull ?: 0.0,
            date = input.meta.wallClockEpochMs,
        ).withStableBand(
            // A copy that failed has no rows: the tick then ends in its safe hold, and the band of
            // its status is not used.
            plugin.glucoseStatusCalculatorAimi.compute(glucoseInput.rows, allowOldData = true).features
        )
        val currentTemp = CurrentTemp(
            duration = ((input.pump.tempBasalRemainingMs ?: 0L) / 60_000L).toInt(),
            rate = input.pump.tempBasalUPerHour.valueOrNull ?: 0.0,
            minutesrunning = null,
        )
        // Full IOB history when the shell captured it; single current point otherwise.
        val iobData = if (input.insulin.iobHistory.isNotEmpty()) {
            input.insulin.iobHistory.toTypedArray()
        } else {
            arrayOf(
                IobTotal(
                    time = input.meta.wallClockEpochMs,
                    iob = input.insulin.iobU.valueOrNull ?: 0.0,
                    activity = input.insulin.activityUPerHour.valueOrNull ?: 0.0,
                ),
            )
        }
        // Full profile comes from the snapshot now; no neutral defaults.
        val profile = input.profile.profile
        // Autosens ratio from the snapshot. Falls back to 1.0 (neutral) ONLY when
        // the snapshot marks it Missing (autosens did not run this tick). This is
        // the same default AutosensResult itself declares ("autosens not available").
        val autosensData = AutosensResult(
            ratio = input.autosens.ratio.valueOrNull ?: 1.0,
        )
        val mealData = MealData(
            mealCOB = input.meal.cobG.valueOrNull ?: 0.0,
            slopeFromMaxDeviation = input.meal.slopeFromMaxDeviation.valueOrNull ?: 0.0,
            slopeFromMinDeviation = input.meal.slopeFromMinDeviation.valueOrNull ?: 999.0,
            lastCarbTime = input.meal.lastCarbTimeMs ?: 0L,
            lastBolusTime = input.meal.lastBolusTimeMs ?: 0L,
        )
        // PKPD IOB array: pass only when the shell computed learned kinetics.
        // Null means "not available": the engine falls back to iob_data_array.
        val pkpdIobData: Array<IobTotal>? =
            input.insulin.pkpdIobHistory.toTypedArray().takeIf { it.isNotEmpty() }

        // Full SMB enablement chain (C2), mirroring Android's
        // constraintsChecker.isSMBModeEnabled():
        // - pump hardware can do SMB
        // - user enabled SMB (ApsUseSmb preference)
        // - closed loop allowed (SafetyPlugin.isClosedLoopAllowed)
        // Note: ObjectivesPlugin's SMB-objective gate has no snapshot field yet;
        // the shell must set apsUseSmb=false until objectives are satisfied.
        val microBolusAllowed = input.pump.pumpCanSmb &&
            input.config.values.apsUseSmb &&
            input.capabilities.closedLoopAllowed

        // The therapy notes are not in the snapshot yet (see GAPS), so they are read here, before the
        // tick, from the database of the engine. A failed read gives the last good read, or no notes.
        val therapyNotes = runBlocking { therapyNotesReader.read(input.meta.wallClockEpochMs) }

        // The state of the reactivity learner is not in the snapshot yet (see GAPS), so it is copied
        // here, before the tick, from the learner of the engine.
        val reactivity = plugin.reactivityInputForTick()

        // The physiology of the person is not in the snapshot yet (see GAPS), so it is taken here,
        // before the tick, from the physiology adapter of this device.
        val physio = physioAdapter.inputForTick()

        // The meal advisor command and estimate are not in the snapshot yet (see GAPS), so they are
        // read here, one time, before the tick, from the preferences of the engine.
        val mealAdvisor = plugin.mealAdvisorInputForTick()

        val outcome = plugin.determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = currentTemp,
            iob_data_array = iobData,
            profile = profile,
            autosens_data = autosensData,
            mealData = mealData,
            microBolusAllowed = microBolusAllowed,
            // The snapshot holds no time zone yet (see GAPS), so the tick runs in the zone of this device.
            tickTime = AimiTickTime.of(input.meta.wallClockEpochMs),
            flatBGsDetected = input.bgQuality.flatBGsDetected,
            dynIsfMode = input.dynIsfMode,
            uiInteraction = SilentUiInteraction,
            therapyNotes = therapyNotes,
            reactivity = reactivity,
            physio = physio,
            glucose = glucoseInput,
            mealAdvisor = mealAdvisor,
            // Looked up here, before the tick. A failed look-up counts nothing, and is logged.
            uamModelPresent = AimiUamHandler.modelPresentForTick { failed ->
                plugin.aapsLogger.error(LTag.APS, "AIMI: the look-up of the UAM model failed, this tick is not counted as 'model missing'", failed)
            },
            // Read here one time, before the tick, where the tick used to read it at each use. The
            // snapshot does not hold it yet (see GAPS).
            uamConfidence = AimiUamHandler.confidenceOrZero(),
            // The UAM model that is installed now, read here one time, where the tick used to ask the handler at each call.
            uamPredictor = AimiUamHandler.predictorForTick(),
            pkpd_iob_data_array = pkpdIobData,
            effective_dia_hours = input.kinetics.effectiveDiaHours,
            effective_peak_minutes = input.kinetics.effectivePeakMinutes,
        )
        // The effects of the tick are applied here, by the caller of the tick. An effect of a kind
        // or version that cannot be read refuses the whole output: the result is then the safe hold.
        val checked = plugin.checkedTickOutput(outcome)
        val rt = checked.result
        effectsTickTimeMs = input.meta.wallClockEpochMs
        tickEffectApplier.applyBeforeResult(checked.effects)
        tickEffectApplier.applyAfterResult(checked.effects)
        // The analysis of the reactivity learner that the tick asked for. The next tick sees it.
        plugin.learnReactivityAfterTick(nightHeartRateAlert = physioAdapter::nightHeartRateAlert)
        // The tick wrote its loop decision into its own copy of the physiology trace. It is stored back.
        plugin.physioTraceAfterTick()?.let(physioAdapter::storeDecisionTrace)
        return rt.toAimiTickResult(state)
    }

    companion object {
        /**
         * Snapshot fields with no determine_basal equivalent (documented gaps):
         * - the bucketed glucose table is not in the snapshot: it is copied from the plugin's IOB
         *   calculator one time just before the tick, so a replay of a captured snapshot on another
         *   device sees that device's table
         * - the stable band (duraISFminutes / duraISFaverage) is not in the snapshot: it is made
         *   from that same copy of the table with the plugin's own glucose calculator, like
         *   `OpenAPSAIMIPlugin` does, so a replay sees that device's band
         * - parabola features (left at 0, like `OpenAPSAIMIPlugin`)
         * - the therapy notes are not in the snapshot: they are read from the plugin's database
         *   just before the tick, so a replay of a captured snapshot sees the notes of that device
         * - the state of the reactivity learner is not in the snapshot: it is copied from the plugin's
         *   learner just before the tick, so a replay of a captured snapshot sees the learner of that device
         * - the physiology input (health snapshot, context, heart rate) is not in the snapshot: it is taken
         *   from the physiology adapter just before the tick, so a replay sees the health data of that device
         * - the UAM confidence is not in the snapshot: it is read from `AimiUamHandler` just before the
         *   tick, so a replay of a captured snapshot sees the confidence of that device
         * - TDD windows, TIR quality, physio windows (partially in snapshot)
         * - 7 persist keys live in AimiCausalState (transitional mirrors, see syncFromLegacyPrebolus)
         *
         * Config consumption (C4): evaluate() now reads the SMB enablement chain
         * from input.config (apsUseSmb) and input.capabilities (closedLoopAllowed).
         * The remaining 100+ config keys are consumed inside determine_basal via
         * the plugin's Preferences; a config-backed Preferences for iOS shells is
         * still pending so the shell must mirror prefs into input.config.
         *
         * Closed: glucose deltas, full OapsProfileAimi, IOB history,
         * MealData slopes, lastCarbTime and lastBolusTime,
         * autosens ratio, flatBGsDetected, dynIsfMode, PKPD IOB array,
         * effective DIA hours and peak minutes, SMB enablement chain,
         * fail-closed on missing glucose, SMB+TBR paired commands.
         */
        const val GAPS = "see KDoc"
    }
}

/** No-op UiInteraction: the engine path never touches the UI. */
private object SilentUiInteraction : UiInteraction {
    override val mainActivity: kotlin.reflect.KClass<*> = Unit::class
    override val errorHelperActivity: kotlin.reflect.KClass<*> = Unit::class
    override fun runAlarm(status: String, title: String, sound: app.aaps.core.interfaces.notifications.AlarmSound?) = Unit
    override fun stopAlarm(reason: String) = Unit
}

