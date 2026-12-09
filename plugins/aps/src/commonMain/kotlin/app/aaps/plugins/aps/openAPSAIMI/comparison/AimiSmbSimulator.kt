package app.aaps.plugins.aps.openAPSAIMI.comparison

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.takeWholeChars
import app.aaps.plugins.aps.openAPSSMB.DetermineBasalSMB
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.AimiTickTime
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectApplier
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectsCheck
import app.aaps.plugins.aps.openAPSAIMI.effects.aimiCheckTickEffects
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIInsulinDecisionAdapterMTR
import app.aaps.core.interfaces.utils.DateUtil
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The effects of a simulated tick the simulator applies: all but two kinds.
 *
 * - An `Ack` is dropped: it would clear a command of the user (the meal advisor trigger) that only
 *   the real loop may use up. A simulated tick gets no command, so it gives no such Ack today.
 * - A `DbCommand` is dropped: it would change the database of the real loop (delete the mode notes
 *   after a stop note). A simulated tick gets no therapy notes, so it gives no such command today,
 *   and before this rule it made no such delete either.
 */
internal fun effectsOfSimulatedTick(effects: List<AimiTickEffect.Output>): List<AimiTickEffect.Output> =
    effects.filterNot { it is AimiTickEffect.Ack || it is AimiTickEffect.DbCommand }

/**
 * =============================================================================
 * DUAL ENGINE SIMULATOR
 * =============================================================================
 *
 * Runs BOTH AIMI and OpenAPS SMB algorithms on the same input data,
 * collecting decisions for later KPI calculation and comparison.
 *
 * Usage:
 *   val simulator = DualEngineSimulator(...)
 *   val results = simulator.runSimulation(inputs)
 *   val comparison = PerformanceScorer.compare(aimiKpi, smbKpi, "7 days")
 * =============================================================================
 */
@SingleIn(AppScope::class)
class DualEngineSimulator @Inject constructor(
    private val aimiLogic: DetermineBasalaimiSMB2,
    private val physioAdapter: AIMIInsulinDecisionAdapterMTR,
    private val smbLogic: DetermineBasalSMB,
    private val aapsLogger: AAPSLogger,
    private val uiInteraction: UiInteraction,
    private val virtualGlucoseEngine: VirtualGlucoseEngine, // 🧪 NOUVEAU
    private val dateUtil: DateUtil          // Dependency for time
) {
    // Virtual Patient State for SMB
    private val virtualReservoir = VirtualInsulinReservoir()
    private val virtualIobCalculator = VirtualIobCalculator(virtualReservoir, dateUtil)

    /**
     * Input for simulation - contains all data needed to run both engines.
     */
    data class SimulationTick(
        val timestamp: Long,
        val glucoseStatus: GlucoseStatusAIMI,
        val currentTemp: CurrentTemp,
        val iobData: Array<IobTotal>,
        val profileAimi: OapsProfileAimi,
        val autosens: AutosensResult,
        val mealData: MealData,
        val microBolusAllowed: Boolean,
        val dynIsfMode: Boolean = true
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (this::class != other?.let { it::class }) return false
            other as SimulationTick
            return timestamp == other.timestamp &&
                   glucoseStatus == other.glucoseStatus &&
                   iobData.contentEquals(other.iobData)
        }

        override fun hashCode(): Int {
            var result = timestamp.hashCode()
            result = 31 * result + glucoseStatus.hashCode()
            result = 31 * result + iobData.contentHashCode()
            return result
        }
    }

    /**
     * Result of simulation containing decisions from both algorithms.
     */
    data class SimulationResult(
        val aimiDecisions: List<ComparisonDecision>,
        val smbDecisions: List<ComparisonDecision>,
        val periodStart: Long,
        val periodEnd: Long,
        val ticksProcessed: Int,
        val errors: List<String>
    )

    /**
     * Run simulation on a list of input ticks.
     * Executes BOTH AIMI and SMB on each tick and collects decisions.
     */
    fun runSimulation(ticks: List<SimulationTick>): SimulationResult {
        val aimiDecisions = mutableListOf<ComparisonDecision>()
        val smbDecisions = mutableListOf<ComparisonDecision>()
        val errors = mutableListOf<String>()

        if (ticks.isEmpty()) {
            return SimulationResult(emptyList(), emptyList(), 0, 0, 0, listOf("No input ticks"))
        }

        val periodStart = ticks.first().timestamp
        val periodEnd = ticks.last().timestamp

        // Reset Virtual State at start of simulation
        virtualReservoir.clear()
        virtualReservoir.virtualBg = ticks.firstOrNull()?.glucoseStatus?.glucose
        virtualReservoir.virtualDelta = ticks.firstOrNull()?.glucoseStatus?.delta

        aapsLogger.info(LTag.APS, "DualEngineSimulator: Starting simulation with ${ticks.size} ticks")

        for (tick in ticks) {
            try {
                // === RUN AIMI ===
                val aimiResult = runAimi(tick)
                if (aimiResult != null) {
                    aimiDecisions.add(convertToDecision(tick, aimiResult, AlgorithmType.AIMI))
                }

                // === RUN SMB ===
                // === RUN SMB (Counter-Factual Mode) ===
                val smbResult = runSmb(tick)
                if (smbResult != null) {
                    val decision = convertToDecision(tick, smbResult, AlgorithmType.OPENAPS_SMB)
                    smbDecisions.add(decision)

                    // UPDATE VIRTUAL STATE
                    // SMB thinks it delivered this. We must record it so next cycle reflects it.
                    virtualReservoir.addDecision(smbResult, tick.timestamp)
                }

            } catch (e: Exception) {
                errors.add("Error at ${tick.timestamp}: ${e.message}")
                aapsLogger.error(LTag.APS, "DualEngineSimulator error", e)
            }
        }

        aapsLogger.info(LTag.APS, "DualEngineSimulator: Completed. AIMI=${aimiDecisions.size}, SMB=${smbDecisions.size}")

        return SimulationResult(
            aimiDecisions = aimiDecisions,
            smbDecisions = smbDecisions,
            periodStart = periodStart,
            periodEnd = periodEnd,
            ticksProcessed = ticks.size,
            errors = errors
        )
    }

    /**
     * Run AIMI algorithm on a single tick.
     */
    private fun runAimi(tick: SimulationTick): RT? {
        return try {
            // As before this step, a simulated tick runs with the live state of the reactivity
            // learner of the engine, and the learner runs its analysis after it.
            val reactivity = aimiLogic.reactivityInputForTick()
            // As before this step, a simulated tick runs with the health data of now, also for a
            // tick of last week. A simulation tick holds no health data of its own.
            val physio = physioAdapter.inputForTick()
            // As before this step, a simulated tick runs with the glucose table of now, also for a
            // tick of last week. A simulation tick holds no glucose table of its own.
            val glucose = aimiLogic.glucoseInputForTick()
            val outcome = aimiLogic.determine_basal(
                glucose_status = tick.glucoseStatus,
                currenttemp = tick.currentTemp,
                iob_data_array = tick.iobData,
                profile = tick.profileAimi,
                autosens_data = tick.autosens,
                mealData = tick.mealData,
                microBolusAllowed = tick.microBolusAllowed,
                // The zone of the phone of today, also for a tick of last week: a simulation tick holds no zone.
                tickTime = AimiTickTime.of(tick.timestamp),
                flatBGsDetected = false,
                dynIsfMode = tick.dynIsfMode,
                uiInteraction = uiInteraction,
                // A simulation tick holds no therapy notes, so the engine runs with none. Before,
                // the engine read the notes of today here, also for a tick of last week.
                therapyNotes = AimiTherapyNotes.none(readAtMs = tick.timestamp),
                reactivity = reactivity,
                physio = physio,
                glucose = glucose,
                // A simulated tick must never see or use up the meal advisor command of the user: it
                // gets no command and no estimate. Before, a simulated tick read the live preferences
                // and could clear the command the real loop had not handled yet.
                mealAdvisor = AimiMealAdvisorInput.none(),
                uamModelPresent = AimiUamHandler.modelPresentForTick { failed ->
                    aapsLogger.error(LTag.APS, "AIMI: the look-up of the UAM model failed in a simulated tick", failed)
                },
                // As before this step, a simulated tick runs with the UAM confidence of now. It is read
                // here one time, where the tick used to read it at each use.
                uamConfidence = AimiUamHandler.confidenceOrZero(),
                // As before this step, a simulated tick runs the UAM model that is installed now.
                uamPredictor = AimiUamHandler.predictorForTick(),
            )
            applySimulatedTickEffects(outcome.effects)
            aimiLogic.learnReactivityAfterTick(nightHeartRateAlert = physioAdapter::nightHeartRateAlert)
            // The trace of a simulated tick is not stored back into the adapter: it is the
            // decision of a tick that never ran on the pump. Before, a simulation wrote its
            // decisions into the trace of the live loop.
            outcome.result
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI engine error: ${e.message}")
            null
        }
    }

    /**
     * Applies the effects of a simulated tick, kind by kind, so that a simulation does what it did
     * when the tick made these writes itself:
     * - the records of the report journal (bolus intent, meal mode starts, tick counts) are dropped:
     *   they are lines of a tick that never ran on the pump;
     * - the telemetry and training records (`AimiTickRecords`) are written, as before: a simulated
     *   tick has always added its decision line and its training rows to the files of the live loop;
     * - the requests (`AimiTickRequests`) are done, as before: a simulated tick has always started
     *   the trainings and done the upkeep of the training corpus;
     * - the notifications (`AimiTickNotifications`) are shown and taken away, as before: a simulated
     *   tick has always posted the notifications of the live loop (hypo risk, safe hold, ...).
     *
     * - an `Ack` and a `DbCommand` are dropped, see [effectsOfSimulatedTick].
     * An effect that cannot be applied is logged and never changes the simulated decision.
     */
    private fun applySimulatedTickEffects(output: List<AimiTickEffectWire>) {
        when (val check = aimiCheckTickEffects(output)) {
            is AimiTickEffectsCheck.Refused  -> aapsLogger.error(LTag.APS, "DualEngineSimulator: the effects of a simulated tick cannot be read: ${check.reason}")
            is AimiTickEffectsCheck.Accepted -> {
                val effects = effectsOfSimulatedTick(check.effects)
                simulatedEffectApplier.applyBeforeResult(effects)
                simulatedEffectApplier.applyAfterResult(effects)
            }
        }
    }

    private val simulatedEffectApplier = AimiTickEffectApplier(
        handlers = aimiLogic.shellEffectHandlers(reportRecord = null),
        onFailure = { effect, failure -> aapsLogger.error(LTag.APS, "DualEngineSimulator: the effect ${effect.encode()} of a simulated tick could not be applied", failure) },
    )

    /**
     * Run OpenAPS SMB algorithm on a single tick.
     */
    private fun runSmb(tick: SimulationTick): RT? {
        return try {
            val now = tick.timestamp
            // Convert AIMI profile to SMB profile
            val smbProfile = mapProfileForSmb(tick.profileAimi)

            // 🧪 VIRTUAL GLUCOSE EVOLUTION
            // We calculate what the BG would be for SMB based on its own past decisions
            val lastSimBg = virtualReservoir.virtualBg ?: tick.glucoseStatus.glucose

            // Real Activity from input tick
            val realTotalIob = tick.iobData.firstOrNull() ?: IobTotal(now)

            // Sim Activity from virtual reservoir
            val simTotalIob = virtualIobCalculator.calculateIobTotalForTime(now, smbProfile)

            val virtualBg = virtualGlucoseEngine.calculateNextBg(
                realBg = tick.glucoseStatus.glucose,
                lastSimBg = lastSimBg,
                realActivity = realTotalIob.activity,
                simActivity = simTotalIob.activity,
                isf = tick.profileAimi.sens,
                tickMinutes = 5.0
            )

            val virtualDelta = virtualBg - (virtualReservoir.virtualBg ?: virtualBg)
            virtualReservoir.virtualBg = virtualBg
            virtualReservoir.virtualDelta = virtualDelta

            // Convert GlucoseStatusAIMI to GlucoseStatus with VIRTUAL values
            val smbGlucoseStatus = convertGlucoseStatus(tick.glucoseStatus, virtualBg, virtualDelta)

            // CALCULATE VIRTUAL IOB
            val virtualIob = virtualIobCalculator.calculateIobArrayForSMB(
                profile = smbProfile,
                lastAutosensResult = tick.autosens,
                exerciseMode = tick.profileAimi.exercise_mode,
                halfBasalExerciseTarget = tick.profileAimi.half_basal_exercise_target,
                isTempTarget = tick.profileAimi.high_temptarget_raises_sensitivity || tick.profileAimi.low_temptarget_lowers_sensitivity
            )

            smbLogic.determine_basal(
                glucose_status = smbGlucoseStatus,
                currenttemp = tick.currentTemp,
                iob_data_array = virtualIob,
                profile = smbProfile,
                autosens_data = tick.autosens,
                meal_data = tick.mealData,
                microBolusAllowed = tick.microBolusAllowed,
                currentTime = tick.timestamp,
                flatBGsDetected = false,
                dynIsfMode = tick.dynIsfMode
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "SMB engine error: ${e.message}")
            null
        }
    }

    /**
     * Convert RT result to ComparisonDecision.
     */
    private fun convertToDecision(tick: SimulationTick, result: RT, algo: AlgorithmType): ComparisonDecision {
        return ComparisonDecision(
            timestamp = tick.timestamp,
            algo = algo,
            bgMgdl = tick.glucoseStatus.glucose,
            smbU = result.units ?: 0.0,
            basalRateUph = result.rate ?: 0.0,
            profileBasalUph = tick.profileAimi.current_basal,
            tempBasalDurationMin = result.duration ?: 0,
            eventualBg = result.eventualBG,
            predictedBg = result.predBGs?.IOB?.lastOrNull()?.toDouble(),
            iob = tick.iobData.firstOrNull()?.iob ?: 0.0,
            cob = tick.mealData.mealCOB,
            reason = result.reason.toString().takeWholeChars(200) // Truncate for storage
        )
    }

    /**
     * Map OapsProfileAimi to OapsProfile for SMB plugin.
     */
    private fun mapProfileForSmb(p: OapsProfileAimi): OapsProfile {
        return OapsProfile(
            dia = p.dia,
            min_5m_carbimpact = p.min_5m_carbimpact,
            max_iob = p.max_iob,
            max_daily_basal = p.max_daily_basal,
            max_basal = p.max_basal,
            min_bg = p.min_bg,
            max_bg = p.max_bg,
            target_bg = p.target_bg,
            carb_ratio = p.carb_ratio,
            sens = p.sens,
            autosens_adjust_targets = p.autosens_adjust_targets,
            max_daily_safety_multiplier = p.max_daily_safety_multiplier,
            current_basal_safety_multiplier = p.current_basal_safety_multiplier,
            high_temptarget_raises_sensitivity = p.high_temptarget_raises_sensitivity,
            low_temptarget_lowers_sensitivity = p.low_temptarget_lowers_sensitivity,
            sensitivity_raises_target = p.sensitivity_raises_target,
            resistance_lowers_target = p.resistance_lowers_target,
            adv_target_adjustments = p.adv_target_adjustments,
            exercise_mode = p.exercise_mode,
            half_basal_exercise_target = p.half_basal_exercise_target,
            maxCOB = p.maxCOB,
            skip_neutral_temps = p.skip_neutral_temps,
            remainingCarbsCap = p.remainingCarbsCap,
            enableUAM = p.enableUAM,
            A52_risk_enable = p.A52_risk_enable,
            SMBInterval = p.SMBInterval,
            enableSMB_with_COB = p.enableSMB_with_COB,
            enableSMB_with_temptarget = p.enableSMB_with_temptarget,
            allowSMB_with_high_temptarget = p.allowSMB_with_high_temptarget,
            enableSMB_always = p.enableSMB_always,
            enableSMB_after_carbs = p.enableSMB_after_carbs,
            maxSMBBasalMinutes = p.maxSMBBasalMinutes,
            maxUAMSMBBasalMinutes = p.maxUAMSMBBasalMinutes,
            bolus_increment = p.bolus_increment,
            carbsReqThreshold = p.carbsReqThreshold,
            current_basal = p.current_basal,
            temptargetSet = p.temptargetSet,
            autosens_max = p.autosens_max,
            out_units = p.out_units,
            lgsThreshold = p.lgsThreshold,
            variable_sens = p.variable_sens,
            insulinDivisor = p.insulinDivisor,
            TDD = p.TDD
        )
    }

    /**
     * Convert GlucoseStatusAIMI to GlucoseStatus.
     */
    private fun convertGlucoseStatus(
        aimiStatus: GlucoseStatusAIMI,
        virtualBg: Double,
        virtualDelta: Double
    ): GlucoseStatus {
        return object : GlucoseStatus {
            override val glucose = virtualBg
            override val noise = aimiStatus.noise
            override val delta = virtualDelta
            override val shortAvgDelta = virtualDelta
            override val longAvgDelta = virtualDelta
            override val date = aimiStatus.date
        }
    }
}
