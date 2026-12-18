package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.TDD
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAIMI.AIMIAdaptiveBasal
import app.aaps.plugins.aps.openAPSAIMI.AimiClockSource
import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.AimiTickTime
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotesReader
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.IsfSourceTelemetry
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorProfileFactorCache
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorVerdictCache
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiSmbTrainer
import app.aaps.plugins.aps.openAPSAIMI.patient.AimiCascadeArbitrationArtifacts
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStateRuntimeRepository
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalBaselineStore
import app.aaps.plugins.aps.openAPSAIMI.recursive.RbtEpisodeMemory
import app.aaps.plugins.aps.openAPSAIMI.recursive.RecursiveBeliefMemory
import app.aaps.plugins.aps.openAPSAIMI.retention.AimiAppendGuard
import app.aaps.plugins.aps.openAPSAIMI.AsyncDataState
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalInvocationCaches
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.ISF.SensitivityRatioEstimator
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.activity.ActivityManager
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorStatusTracker
import app.aaps.plugins.aps.openAPSAIMI.advisor.gestation.GestationalAutopilot
import app.aaps.plugins.aps.openAPSAIMI.autodrive.AutodriveEngine
import app.aaps.plugins.aps.openAPSAIMI.autodrive.controller.MpcController
import app.aaps.plugins.aps.openAPSAIMI.autodrive.estimator.ContinuousStateEstimator
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveAuditor
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveDataBackfiller
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveDataLake
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.MechanismAttentionGate
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.OnlineLearner
import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.AutoDriveGater
import app.aaps.plugins.aps.openAPSAIMI.autodrive.safety.ControlBarrierShield
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalDecisionEngine
import app.aaps.plugins.aps.openAPSAIMI.basal.BasalPlanner
import app.aaps.plugins.aps.openAPSAIMI.basal.DynamicBasalController
import app.aaps.plugins.aps.openAPSAIMI.comparison.effectsOfSimulatedTick
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiAutonomyMode
import app.aaps.plugins.aps.openAPSAIMI.extensions.aimiTickGlucoseStatus
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiBehaviorRuntimeProfile
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.context.ContextManager
import app.aaps.plugins.aps.openAPSAIMI.context.ContextParser
import app.aaps.plugins.aps.openAPSAIMI.control.StraightLineTubeAdvisor
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiLoopIntervalHold
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiSingleFlightCache
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectApplier
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectHandlers
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickOutcome
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalMlTrainingCoordinator
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalNeuralLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import app.aaps.plugins.aps.openAPSAIMI.physio.CircadianMealProfileStore
import app.aaps.plugins.aps.openAPSAIMI.physio.EndogenousPhaseHysteresis
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.HormonitorStudyExporter
import app.aaps.plugins.aps.openAPSAIMI.physio.HormonitorStudyExporterProvider
import app.aaps.plugins.aps.openAPSAIMI.physio.MealAbsorptionMemory
import app.aaps.plugins.aps.openAPSAIMI.physio.MealAbsorptionPhaseHysteresis
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioFeaturesMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.pattern.PhysiologicalPatternHysteresis
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdLearnedState
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiAuditor
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiBehaviorProfileSource
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiContextLlm
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiEmergencySos
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiSmbComparison
import app.aaps.plugins.aps.openAPSAIMI.retention.AimiAppendCap
import app.aaps.plugins.aps.openAPSAIMI.scenario.InsulinSlopePreserveHysteresis
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoNotifications
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoPersistence
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryGuard
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryHistoryProvider
import app.aaps.plugins.aps.openAPSAIMI.uam.UamPurePredictor
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiLogger
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.validation.PumpCapabilityValidator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleAdjuster
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleEstimator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleFacade
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleLearner
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCyclePreferences
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone as KotlinTimeZone
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.mockito.invocation.InvocationOnMock
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The leaves of one engine of the rig: the places where the engine and its collaborators reach
 * the world outside. The recording side gives fakes that answer from a scenario, the replay side
 * gives fakes that answer from a capture.
 *
 * @property nowMs what `DateUtil.now()` answers to the collaborators of the engine. Each of them
 * holds its own `DateUtil`, so the recorder does not see these reads.
 * @property engineNowMs what `DateUtil.now()` answers to the engine itself, through its own
 * `dateUtil`. The recorder records these reads.
 * @property bucketedGlucose what `IobCobCalculator.ads.getBucketedDataTableCopy()` answers: the
 * bucketed glucose table, newest first. The rig, as the shell, copies it before each recorded tick.
 * A tick of today does not read it.
 */
internal class AimiRigLeaves(
    val preferences: Preferences,
    val persistenceLayer: PersistenceLayer,
    val tddCalculator: TddCalculator,
    val tirCalculator: TirCalculator,
    val nowMs: () -> Long,
    val engineNowMs: () -> Long,
    val bucketedGlucose: () -> List<InMemoryGlucoseValue>?,
    val storage: RigRecordingStorage,
    val gate: RigGate,
)

/**
 * An engine built by [AimiReplayRig.newEngine], with what the rig needs to run and watch it.
 *
 * @property dateUtilNowReads how often the collaborators of the engine asked `DateUtil.now()` so
 * far, on any thread. The recorder does not record these reads.
 * @property fakedCollaborators the collaborators of the engine that are fakes with fixed answers.
 * What the real ones would read is not exercised by the rig.
 * @property tpo the real TPO of the engine.
 * @property journal the real report journal, which the rig, as the shell, feeds with the records of
 * each tick. It runs on a scope of the rig. The session that built the engine must close it.
 * @property effectApplier applies the effects of a tick, as the shell does. An effect that cannot be
 * applied stops the session: the rig must not lose one without a word.
 */
internal class AimiRigEngine(
    val engine: DetermineBasalaimiSMB2,
    val uiInteraction: UiInteraction,
    val sideEffects: RigSideEffects,
    val dateUtilNowReads: AtomicInteger,
    val fakedCollaborators: List<String>,
    val tpo: RigTpo,
    val journal: RigReportJournal,
    val effectApplier: AimiTickEffectApplier,
)

/** The arguments of one `determine_basal` call, as the rig passes them. */
internal class AimiRigArguments(
    val glucoseStatus: GlucoseStatusAIMI,
    val currentTemp: CurrentTemp,
    val iobArray: Array<IobTotal>,
    val pkpdIobArray: Array<IobTotal>?,
    val profile: OapsProfileAimi,
    val autosens: AutosensResult,
    val mealData: MealData,
    val microBolusAllowed: Boolean,
    val tickTime: AimiTickTime,
    val flatBGsDetected: Boolean,
    val dynIsfMode: Boolean,
    val effectiveDiaHours: Double?,
    val effectivePeakMinutes: Double?,
    val extraDebug: String,
    val therapyNotes: AimiTherapyNotes,
    val reactivity: AimiReactivityInput,
    val physio: AimiPhysioInput,
    val glucose: AimiGlucoseInput,
    val mealAdvisor: AimiMealAdvisorInput,
    val uamConfidence: Double,
)

/**
 * What [AimiReplayRig.record] gives back.
 *
 * @property captures one capture per tick, each after a trip through JSON text, so a replay works
 * from what a file would hold. Empty when recording was off.
 * @property results the result of each tick as JSON, taken right after the tick.
 * @property sideEffects per tick, the calls to notifications, alarms and reports, then the lines
 * the tick gave to the report journal, see [RigReportJournal.drain].
 * @property fakedCollaborators see [AimiRigEngine.fakedCollaborators].
 * @property clockCallers per tick, the places in the AIMI code that asked for the wall clock on the
 * tick thread, in order. Only for telling which read differs when a replay reads the clock more
 * or less often.
 * @property preferenceWrites per tick, the preference writes the tick made.
 * @property timeReads per tick, every time read of the tick thread, see [RigTimeReads].
 * @property glucoseStatuses per tick, the glucose status the tick got as its argument: the one of
 * the scenario, or the one the rig made from the table (`AimiReplayScenario.statusFromTable`).
 * @property tpoSessions per tick, the session TPO holds after the tick, see [RigTpo.sessionText].
 * @property fileWrites per tick, the file writes through the storage, see [RigRecordingStorage].
 * @property keyValueWrites per tick, the writes to the key-value cache, see [RigKeyValueCache.writes].
 * @property notifications per tick, the calls that name a notification, see [RigSideEffects.notifications].
 * @property databaseWrites per tick, the writes the database of the scenario got while the tick ran
 * and then while the rig, as the shell, applied the effects of the tick (a database command),
 * in order, each as `target.method(arguments)`, see [ScenarioDatabase.drainWrites]. With recording on
 * the writes of the tick itself are the same as the effects of the capture: the rig checks that.
 * @property deletedTherapyEvents per tick, the therapy events those writes really took away, each as
 * its type and its note, see [ScenarioDatabase.drainDeleted].
 * @property heldSmbUnits per tick, the SMB of the tick that the shell held inside the SMB interval of
 * the loop, or null when it held none. Only a scenario with `loopSmbIntervalMinutes` can have a hold.
 */
internal class AimiRigSession(
    val captures: List<AimiReplayCapture>,
    val results: List<JsonElement>,
    val sideEffects: List<List<String>>,
    val fakedCollaborators: List<String>,
    val clockCallers: List<List<String>>,
    val preferenceWrites: List<AimiRigPreferenceWrites>,
    val timeReads: List<RigTimeReads>,
    val glucoseStatuses: List<GlucoseStatusAIMI>,
    val tpoSessions: List<String>,
    val fileWrites: List<AimiRigWrites>,
    val keyValueWrites: List<AimiRigWrites>,
    val notifications: List<AimiRigWrites>,
    val databaseWrites: List<List<String>>,
    val deletedTherapyEvents: List<List<String>>,
    val heldSmbUnits: List<Double?> = emptyList(),
)

/**
 * The writes of one kind of one recorded tick, each as the text the dose lock prints.
 *
 * @property beforeTick the writes the tick thread made after the rig read the inputs of the tick and
 * before the tick started, in order: a screen write of the scenario (`screenWritesDuringTick`).
 * @property byTick the writes the tick itself made: the tick thread made them from the start of the
 * tick until the tick gave its result back, in order.
 * @property byShell the writes the shell made on the tick thread after the tick gave its result
 * back, in order: while it applied the effects of the tick, and in its step after the tick.
 * @property ofOtherThreads the writes other threads made from the start of the tick until its
 * background work was over. Their order is not fixed, so they are sorted by their text.
 */
internal class AimiRigWrites(
    val beforeTick: List<String>,
    val byTick: List<String>,
    val byShell: List<String>,
    val ofOtherThreads: List<String>,
) {

    /** The writes of the tick thread, in order: those before the tick, those of the tick, then those of the shell. */
    val ofTick: List<String> get() = beforeTick + byTick + byShell
}

/**
 * The preference writes of one recorded tick, each as the key and the value.
 *
 * @property beforeTick the writes made before the tick started, see [AimiRigWrites.beforeTick].
 * @property byTick the writes the tick itself made, see [AimiRigWrites.byTick].
 * @property byShell the writes the shell made on the tick thread after the tick, see [AimiRigWrites.byShell].
 * @property ofOtherThreads the writes other threads made from the start of the tick until its
 * background work was over. Their order is not fixed, so they are sorted by key and value.
 */
internal class AimiRigPreferenceWrites(
    val beforeTick: List<Pair<String, Any?>>,
    val byTick: List<Pair<String, Any?>>,
    val byShell: List<Pair<String, Any?>>,
    val ofOtherThreads: List<Pair<String, Any?>>,
) {

    /** The writes of the tick thread, in order: those before the tick, those of the tick, then those of the shell. */
    val ofTick: List<Pair<String, Any?>> get() = beforeTick + byTick + byShell
}

/** What the rig took from its four write logs at one moment of a tick. */
private class RigDrainedWrites(
    val preferences: List<RigPreferenceWrite>,
    val files: List<RigWrite>,
    val keyValues: List<RigWrite>,
    val notifications: List<RigWrite>,
)

/**
 * What the replay of one tick did.
 *
 * @property result the result of the replayed tick as JSON.
 * @property preferences the preferences of the replayed tick, with its reads, writes and unrecorded reads.
 * @property unrecordedReads database and calculator reads the capture could not answer.
 * @property unusedReads the recorded database and calculator reads the replay did not ask for, each as `seam.method`.
 * @property effects the database writes the replayed tick asked for.
 * @property clockReads number of wall-clock reads of the replayed tick on the tick thread.
 * @property extraClockReads reads after the recorded list ran out.
 * @property otherThreadClockReads wall-clock reads other threads made during the tick.
 * @property dateUtilReads number of `DateUtil.now()` reads the replayed tick made on the tick
 * thread through the `dateUtil` of the engine.
 * @property extraDateUtilReads such reads after the recorded list ran out.
 * @property otherThreadDateUtilReads reads other threads made through the `dateUtil` of the engine during the tick.
 * @property dateUtilNowReads how often the collaborators of the engine asked their own
 * `DateUtil.now()` during the tick. These reads are not recorded.
 * @property cacheNotes what could not be given back to the caches as it was recorded.
 * @property argumentNotes what could not be given back to the arguments as it was recorded.
 * @property sideEffects the calls to notifications, alarms and reports, then the lines the tick
 * gave to the report journal.
 * @property tickEffects the effects the replayed tick gave back, in order, as the tick gave them.
 * @property uamCallDifferences what differs between the calls the recorded tick made to the UAM model
 * (`AimiReplayCapture.uamCalls`) and the calls of the replayed tick, see [ReplayUamPredictor]. Empty
 * for a capture that holds no calls: the replay then runs the shipped model (`UamPurePredictor`), or
 * answers 0 when the capture says the phone had no UAM model ([NoUamModelPredictor]).
 */
internal class AimiReplayedTick(
    val result: JsonElement,
    val preferences: ReplayPreferences,
    val unrecordedReads: List<AimiUnrecordedRead>,
    val unusedReads: List<String>,
    val effects: List<AimiRecordedEffect>,
    val clockReads: Int,
    val extraClockReads: Int,
    val otherThreadClockReads: Int,
    val dateUtilReads: Int,
    val extraDateUtilReads: Int,
    val otherThreadDateUtilReads: Int,
    val dateUtilNowReads: Int,
    val cacheNotes: List<String>,
    val argumentNotes: List<String>,
    val sideEffects: List<String>,
    val tickEffects: List<AimiTickEffectWire>,
    val uamCallDifferences: List<String>,
)

/**
 * The UAM model of a replayed tick. It runs no model: for each call it gives back the answer and the
 * text lines of the recorded call at the same position, and it notes every call that is not the
 * recorded one (other features, or a text builder where the record had none). A call past the end of
 * the record is answered with 0 and noted.
 */
internal class ReplayUamPredictor(private val recorded: List<AimiRecordedUamCall>) : AimiUamHandler.AimiUamPredictor {

    private var position = 0
    private val found = mutableListOf<String>()

    override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float {
        val index = position++
        val call = recorded.getOrNull(index)
        if (call == null) {
            found += "call $index: not in the capture, the replay answers 0"
            return 0f
        }
        val asked = features.toList()
        if (asked != call.features) {
            val at = call.features.zip(asked).indexOfFirst { (first, second) -> first != second }
            found += if (at >= 0) "call $index, feature $at: ${call.features[at]} | ${asked[at]}" else "call $index, features: ${call.features.size} recorded | ${asked.size} replayed"
        }
        if ((reason != null) != call.withReason) found += "call $index, text builder: ${call.withReason} | ${reason != null}"
        reason?.append(call.reasonText)
        return call.output
    }

    /** What differs from the record, after the tick: the calls noted above, and a record the tick did not use up. */
    fun differences(): List<String> =
        if (position < recorded.size) found + "calls: ${recorded.size} recorded | $position replayed" else found.toList()
}

/**
 * The UAM model of a replayed tick whose capture says that the phone had no UAM model
 * (`AimiReplayArguments.uamModelPresent` is false) and holds no record of the calls. The tick of
 * such a phone got 0 for every call, so the replay answers 0. It writes no line: the capture does
 * not hold what the phone wrote then.
 */
internal object NoUamModelPredictor : AimiUamHandler.AimiUamPredictor {

    override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float = 0f
}

/**
 * The replay rig of step C1.e: it records full ticks of the real `determine_basal` and runs each
 * recorded tick again on a fresh engine that is fed only from the capture.
 *
 * The engine is the real [DetermineBasalaimiSMB2] with real collaborators where they can be built
 * from the leaves, see [newEngine]. The rig lives in `androidHostTest` because it needs Mockito
 * for the big interfaces.
 */
internal object AimiReplayRig {

    private const val QUIET_WAIT_SECONDS = 30L

    /** The cause a tick of `AimiReplayScenario.failedInputTicks` gets for its failed physiology input. Made up. */
    private const val FAILED_PHYSIO_INPUT = "physiology input: IllegalStateException: the health data store did not answer"

    /**
     * The locale of the process while the rig records or replays. The tick formats numbers into
     * its texts, so a session must not follow the locale of the host. Measured on 2026-11-28: with
     * `Locale.FRANCE` here every number and every text of the dose lock scenarios stays the same.
     * The fixed locale is kept as a guard for code that will format with the locale later.
     */
    private val RIG_LOCALE: Locale = Locale.US

    /**
     * Process-wide state that outlives an engine. A session must start from a clean one, and must leave a clean one.
     * A recording and a replay are two sessions, so a replay starts as a new process would: nothing the
     * recording left in this state can reach it. `AimiReplayLeftoverTest` holds that.
     * The prebolus latch is not here: it belongs to the engine (`AimiCausalState.prebolusLatch`).
     */
    private fun resetSingletons() {
        MealAbsorptionMemory.reset()
        MealAbsorptionPhaseHysteresis.reset()
        EndogenousPhaseHysteresis.reset()
        PhysiologicalPatternHysteresis.reset()
        InsulinSlopePreserveHysteresis.reset()
        AuditorStatusTracker.reset()
        CircadianMealProfileStore.resetForTests()
        AimiUamHandler.updateRuntimeConfidence(null)
        // Not in the list of the trace tests, but they also keep state from one engine to the next.
        RbtEpisodeMemory.clearForTests()
        RecursiveBeliefMemory.clearForTests()
        IsfSourceTelemetry.reset()
        AuditorVerdictCache.clear()
        AuditorProfileFactorCache.clear()
        ThermalBaselineStore.resetForTests()
        PatientStateRuntimeRepository.clear()
        AimiCascadeArbitrationArtifacts.clear()
        AimiAppendGuard.resetForTest()
        AimiSmbTrainer.resetForTest()
        // The values with no reset function of their own: what the shell notes for the tick, and what
        // a tick leaves for the screens. A replay must not find what the recording left there.
        AimiRigProcessStatics.resetToNewProcess()
        // The first use of each of these classes in a process reads the wall clock once, when the
        // class is set up. Done here, so that this read does not land in the first tick of the
        // first session only. The rig makes the physiology input of a tick from these classes.
        PhysioContextMTR.NEUTRAL
        HealthContextSnapshot.EMPTY
        PhysioFeaturesMTR.EMPTY
    }

    /**
     * Builds a `DetermineBasalaimiSMB2` on [leaves].
     *
     * Real, built from the leaves: the learners, the Autodrive engine with its controller and
     * shield, the basal decision engine, the cycle classes, the context manager, the trajectory
     * guard and history provider, the tube advisor and the sensitivity estimator.
     *
     * Fakes with fixed answers, see [AimiRigEngine.fakedCollaborators]: the big interfaces of the
     * app (profile, pump, IOB calculator, date), the auditor and the side-effect services.
     *
     * The TPO is the real `TpoOrchestrator`, on the preferences and the storage of the leaves. Its
     * notifications are a side-effect fake, its action history is kept in memory, and its AI service
     * is a fake that fails when it is called, see [RigTpo].
     *
     * The report journal is the real one, on the shell side: the rig gives it the records of each
     * tick. Its writer runs on the thread of the tick, see [RigReportJournal].
     *
     * The glucose calculator is real. The tick does not use it; the rig, as the shell, makes the
     * status of a tick with it, see [shellGlucoseStatus].
     */
    fun newEngine(leaves: AimiRigLeaves): AimiRigEngine {
        val gate = leaves.gate
        val preferences = leaves.preferences
        val storage = leaves.storage
        val persistenceLayer = leaves.persistenceLayer
        val logger: AAPSLogger = NoOpAapsLogger
        val sideEffects = RigSideEffects()
        val nowReads = AtomicInteger(0)
        val faked = mutableListOf<String>()

        fun <T : Any> fake(type: Class<T>, answer: (InvocationOnMock) -> Any? = { NO_RIG_ANSWER }): T {
            faked += type.simpleName
            return rigFake(type, gate, answer)
        }

        fun <T : Any> effectFake(type: Class<T>): T = fake(type) { invocation ->
            sideEffects.add(type.simpleName, invocation.method.name, invocation.callArguments())
            NO_RIG_ANSWER
        }

        val dateUtil = fake(DateUtil::class.java) { invocation ->
            if (invocation.method.name == "now") {
                nowReads.incrementAndGet()
                leaves.nowMs()
            } else {
                NO_RIG_ANSWER
            }
        }
        val textResolver = fake(TextResolver::class.java) { invocation ->
            if (invocation.method.name.startsWith("gs")) "phrase" else NO_RIG_ANSWER
        }
        val uiInteraction = effectFake(UiInteraction::class.java)
        val notificationManager = effectFake(NotificationManager::class.java)
        val fabricPrivacy = effectFake(FabricPrivacy::class.java)
        val auditor = effectFake(AimiAuditor::class.java)
        val comparator = effectFake(AimiSmbComparison::class.java)
        val emergencySos = effectFake(AimiEmergencySos::class.java)
        val decimalFormatter = fake(DecimalFormatter::class.java)
        // This fake answers null to every profile read: nothing stubs getProfile, and rigDefault
        // gives null for a nullable return. That is a known blind spot of the lock, not an
        // oversight, so the engine and the basal training coordinator share ONE instance and see
        // the same null. Two instances could answer differently and the rig would then replay a
        // profile the engine never saw.
        //
        // What this costs: the coordinator runs its response-label fallback, never its
        // outcome-label branch. That branch is covered by
        // BasalMlTrainingCoordinatorTest.smbInEveryWindowStillReachesTraining, which stubs the two
        // methods outcomeProfileOf uses. Do not buy that coverage here by handing the rig a
        // profile: the rig's BasalNeuralLearner is the real one and
        // BooleanKey.OApsAIMIT3cAdaptiveBasalEnabled is on by default, so a model published during
        // a replay would dose the next tick of the same scenario.
        val profileFunction = fake(ProfileFunction::class.java)
        val autosensStore = fake(AutosensDataStore::class.java) { invocation ->
            if (invocation.method.name == "getBucketedDataTableCopy") leaves.bucketedGlucose() else NO_RIG_ANSWER
        }
        val iobCobCalculator = fake(IobCobCalculator::class.java) { invocation ->
            if (invocation.method.name == "getAds") autosensStore else NO_RIG_ANSWER
        }
        val pumpDescription = PumpDescription().also {
            it.basalStep = 0.05
            it.bolusStep = 0.05
        }
        val pump = fake(PumpWithConcentration::class.java) { invocation ->
            when (invocation.method.name) {
                "getPumpDescription"           -> pumpDescription
                "isInitialized", "isConnected" -> true
                else                           -> NO_RIG_ANSWER
            }
        }
        val bgSource = fake(BgSource::class.java)
        val activePlugin = fake(ActivePlugin::class.java) { invocation ->
            when (invocation.method.name) {
                "getActivePump"     -> pump
                "getActiveBgSource" -> bgSource
                else                -> NO_RIG_ANSWER
            }
        }
        val behaviorProfile = AimiBehaviorRuntimeProfile(2, 2, 2, 2, AimiAutonomyMode.Observation)
        val behaviorProfileSource = object : AimiBehaviorProfileSource {
            override fun read(preferences: Preferences): AimiBehaviorRuntimeProfile = behaviorProfile
        }
        faked += "AimiBehaviorProfileSource"

        val continuousStateEstimator = ContinuousStateEstimator(logger)
        val autodriveEngine = AutodriveEngine(
            aapsLogger = logger,
            stateEstimator = continuousStateEstimator,
            mpcController = MpcController(logger, preferences),
            safetyShield = ControlBarrierShield(logger),
            onlineLearner = OnlineLearner(logger),
            autodriveAuditor = AutodriveAuditor(),
            dataLake = AutodriveDataLake(logger, storage),
            dataBackfiller = AutodriveDataBackfiller(logger, storage, persistenceLayer),
            attentionGate = MechanismAttentionGate(logger, storage),
        )
        val wCyclePreferences = WCyclePreferences(preferences)
        val wCycleLearner = WCycleLearner(storage)
        val wCycleFacade = WCycleFacade(WCycleAdjuster(wCyclePreferences, WCycleEstimator(wCyclePreferences), wCycleLearner))
        val adaptiveBasal = AIMIAdaptiveBasal(logger, decimalFormatter)
        val basalNeuralLearner = BasalNeuralLearner(preferences, storage, logger)

        val engine = DetermineBasalaimiSMB2(
            profileUtil = fake(ProfileUtil::class.java),
            fabricPrivacy = fabricPrivacy,
            preferences = preferences,
            pkPdLearnedState = PkPdLearnedState(),
            gestationalAutopilot = GestationalAutopilot(),
            auditorOrchestrator = auditor,
            behaviorProfileSource = behaviorProfileSource,
            uiInteraction = uiInteraction,
            notificationManager = notificationManager,
            wCycleFacade = wCycleFacade,
            wCyclePreferences = wCyclePreferences,
            wCycleLearner = wCycleLearner,
            pumpCapabilityValidator = PumpCapabilityValidator(),
            dynamicBasalController = DynamicBasalController(logger),
            autodriveEngine = autodriveEngine,
            rh = textResolver,
        )
        engine.persistenceLayer = persistenceLayer
        engine.tddCalculator = leaves.tddCalculator
        engine.tirCalculator = leaves.tirCalculator
        engine.dateUtil = RigEngineDateUtil(dateUtil, leaves.engineNowMs)
        engine.profileFunction = profileFunction
        engine.iobCobCalculator = iobCobCalculator
        engine.aimiLogger = AimiLogger(logger)
        engine.activePlugin = activePlugin
        engine.basalDecisionEngine = BasalDecisionEngine(textResolver, adaptiveBasal, BasalPlanner(adaptiveBasal, logger))
        engine.autodriveGater = AutoDriveGater(logger)
        engine.activityManager = ActivityManager()
        engine.glucoseStatusCalculatorAimi = GlucoseStatusCalculatorAimi(logger, iobCobCalculator, dateUtil, decimalFormatter, DeltaCalculator(logger), preferences)
        engine.comparator = comparator
        engine.emergencySos = emergencySos
        engine.basalLearner = BasalLearner(logger, storage)
        engine.unifiedReactivityLearner = UnifiedReactivityLearner(persistenceLayer, dateUtil, preferences, logger, storage)
        engine.basalNeuralLearner = basalNeuralLearner
        engine.basalMlTrainingCoordinator = BasalMlTrainingCoordinator(storage, basalNeuralLearner, logger, profileFunction)
        engine.storage = storage
        val journal = RigReportJournal(storage)
        engine.appendCap = object : AimiAppendCap {
            override fun beforeAppend(path: AimiPath, bytes: Int) = Unit
        }
        engine.hormonitorStudyExporterProvider = object : HormonitorStudyExporterProvider {
            override fun exporter(): HormonitorStudyExporter? = null
        }
        engine.aapsLogger = logger
        engine.trajectoryGuard = TrajectoryGuard(logger)
        engine.trajectoryHistoryProvider = TrajectoryHistoryProvider(persistenceLayer, iobCobCalculator, logger)
        engine.contextManager = ContextManager(fake(AimiContextLlm::class.java), ContextParser(logger), preferences, logger, persistenceLayer, dateUtil)
        engine.contextInfluenceEngine = ContextInfluenceEngine(logger)
        engine.straightLineTubeAdvisor = StraightLineTubeAdvisor(preferences, logger)
        engine.sensitivityRatioEstimator = SensitivityRatioEstimator(storage)
        engine.continuousStateEstimator = continuousStateEstimator
        val aiServiceCalls = Collections.synchronizedList(mutableListOf<String>())
        faked += AiCoachingService::class.java.simpleName
        val tpoHistory = RigKeyValueCache()
        val tpoOrchestrator = TpoOrchestrator(
            preferences = preferences,
            storage = storage,
            aiCoachingService = rigForbidden(AiCoachingService::class.java, aiServiceCalls),
            aapsLogger = logger,
            tpoNotifications = effectFake(TpoNotifications::class.java),
            keyValueCache = tpoHistory,
            rh = textResolver,
        )
        engine.tpoOrchestrator = tpoOrchestrator
        val shellHandlers = engine.shellEffectHandlers(reportRecord = journal::record)
        val effectApplier = AimiTickEffectApplier(
            handlers = object : AimiTickEffectHandlers by shellHandlers {
                // A request can start work on another thread (a training). The rig waits until that
                // work is over before it applies the next effect, so that two runs of one scenario do
                // the same thing. On a phone the next effect does not wait: two requests of one tick
                // for the same training can then find the first one still running.
                override fun request(effect: AimiTickEffect.Request) {
                    shellHandlers.request(effect)
                    awaitCoroutineWorkers()
                }
            },
            onFailure = { effect, failure -> throw IllegalStateException("replay rig: the effect ${effect.encode()} could not be applied", failure) },
        )
        return AimiRigEngine(engine, uiInteraction, sideEffects, nowReads, faked.sorted(), RigTpo(tpoOrchestrator, tpoHistory, aiServiceCalls), journal, effectApplier)
    }

    /**
     * Runs one tick. The UAM confidence is an argument of the tick, so the tick must not ask
     * `AimiUamHandler` for it: a supplier that counts its calls is installed while the tick runs, and
     * one call fails the session. The supplier answers null, which is "no supplier" for the handler.
     *
     * The UAM model needs no such trap: the tick gets [uamPredictor] as an argument and
     * `AimiUamHandler` holds no predictor any more, so there is no other model the tick could use.
     */
    private fun AimiRigEngine.tick(arguments: AimiRigArguments, uamPredictor: AimiUamHandler.AimiUamPredictor): AimiTickOutcome {
        val handlerReads = AtomicInteger(0)
        AimiUamHandler.installConfidenceSupplier {
            handlerReads.incrementAndGet()
            null
        }
        try {
            return tickWith(arguments, uamPredictor)
        } finally {
            AimiUamHandler.installConfidenceSupplier(null)
            check(handlerReads.get() == 0) { "replay rig: the tick asked AimiUamHandler for the UAM confidence ${handlerReads.get()} times, it must use its argument" }
        }
    }

    private fun AimiRigEngine.tickWith(arguments: AimiRigArguments, uamPredictor: AimiUamHandler.AimiUamPredictor): AimiTickOutcome = engine.determine_basal(
        glucose_status = arguments.glucoseStatus,
        currenttemp = arguments.currentTemp,
        iob_data_array = arguments.iobArray,
        profile = arguments.profile,
        autosens_data = arguments.autosens,
        mealData = arguments.mealData,
        microBolusAllowed = arguments.microBolusAllowed,
        tickTime = arguments.tickTime,
        flatBGsDetected = arguments.flatBGsDetected,
        dynIsfMode = arguments.dynIsfMode,
        uiInteraction = uiInteraction,
        therapyNotes = arguments.therapyNotes,
        reactivity = arguments.reactivity,
        physio = arguments.physio,
        glucose = arguments.glucose,
        mealAdvisor = arguments.mealAdvisor,
        uamConfidence = arguments.uamConfidence,
        uamPredictor = uamPredictor,
        pkpd_iob_data_array = arguments.pkpdIobArray,
        effective_dia_hours = arguments.effectiveDiaHours,
        effective_peak_minutes = arguments.effectivePeakMinutes,
        extraDebug = arguments.extraDebug,
        // Not passed by the rig: the kinetics view and the ML tick have no transfer type yet.
        kinetics_view = null,
        mlTick = null,
    )

    private fun <T> fieldsOfType(target: Any, type: Class<T>): List<T> =
        target.javaClass.declaredFields.filter { type.isAssignableFrom(it.type) }.map { field ->
            field.isAccessible = true
            type.cast(field.get(target))
        }

    /**
     * True when a worker thread of the coroutine dispatchers is doing something. A worker with no
     * work is parked. Not every background job of the engine goes through a cache the rig can
     * ask: the learners start their own, so the threads themselves are looked at.
     */
    private fun coroutineWorkersBusy(): Boolean =
        Thread.getAllStackTraces().keys.any { thread ->
            thread.name.startsWith("DefaultDispatcher-worker") && (thread.state == Thread.State.RUNNABLE || thread.state == Thread.State.BLOCKED)
        }

    /** Waits until no coroutine worker runs, see [coroutineWorkersBusy]. A worker that waits at the gate of the rig does not count. */
    private fun awaitCoroutineWorkers() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(QUIET_WAIT_SECONDS)
        var quietLooks = 0
        while (quietLooks < 3) {
            quietLooks = if (coroutineWorkersBusy()) 0 else quietLooks + 1
            check(System.nanoTime() < deadline) { "replay rig: the work a request of a tick started did not end in $QUIET_WAIT_SECONDS s" }
            Thread.sleep(2)
        }
    }

    /**
     * Waits until the background work a tick started is over: no fake is busy, no cache is being
     * refreshed, no coroutine worker runs. Looks three times in a row, because a load is not busy
     * for a short moment between two of its reads.
     */
    private fun awaitQuiet(rig: AimiRigEngine, gate: RigGate) {
        gate.blockedTick?.let { error(it) }
        val caches = fieldsOfType(rig.engine, AimiSingleFlightCache::class.java)
        val invocationCaches = fieldsOfType(rig.engine, DetermineBasalInvocationCaches::class.java).single()
        val loaderFlags = fieldsOfType(invocationCaches, AtomicBoolean::class.java)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(QUIET_WAIT_SECONDS)
        var quietLooks = 0
        while (quietLooks < 3) {
            val busy = gate.busyCalls > 0 || caches.any { it.isRefreshing() } || loaderFlags.any { it.get() } || coroutineWorkersBusy()
            quietLooks = if (busy) 0 else quietLooks + 1
            check(System.nanoTime() < deadline) { "replay rig: the background work of a tick did not end in $QUIET_WAIT_SECONDS s" }
            Thread.sleep(2)
        }
    }

    /**
     * Runs every tick of [scenario] on a fresh engine and gives back what happened.
     *
     * With [recording] on, the real `AimiReplayRecorder` is used around each tick in the same way
     * as in `OpenAPSAIMIPlugin.invoke`, so a capture is what a phone would write. With it off the
     * capture preference is off, the recorder does nothing, and only the results come back.
     *
     * @param statusWithoutFit only for a scenario with `statusFromTable`: true to set what the fit
     * gives (acceleration, both parabola deltas, R²) to 0 in the status of each tick. The calculator
     * is called in the same way. A test uses this twin to show that the fit reaches the dose.
     * @param processZoneId the time zone of the process while the session runs, or null for the zone
     * of the scenario. The tick gets the zone of the scenario as its input in both cases. A test gives
     * another zone here to show that a part of the dose path does not read the zone of the process.
     * @param withoutScreenWrites true to leave out `AimiReplayScenario.screenWritesDuringTick`. A
     * test uses this twin to show that a command written while a tick runs does not change that tick.
     * @param asSimulator true to run every tick as `DualEngineSimulator` runs a simulated tick: with
     * no meal advisor input, and without the effects a simulator leaves out (`effectsOfSimulatedTick`).
     * A test uses it to show that a simulated tick does not use up the command of the user.
     * @param holdDropsCommand only for a scenario with `loopSmbIntervalMinutes`: true for the rule
     * before 2026-12-09, where a held tick still cleared the meal advisor command it had used up. A
     * test uses this twin to measure what the new rule changes.
     * @param uamStandIn a stand-in the rig, as the shell, passes to every tick in place of the UAM
     * model, or null, the default, for the shipped model as a pure function (`UamPurePredictor`),
     * which is what the app passes. Only a test of the calls gives a stand-in.
     */
    fun record(
        scenario: AimiReplayScenario,
        recording: Boolean = true,
        statusWithoutFit: Boolean = false,
        processZoneId: String? = null,
        withoutScreenWrites: Boolean = false,
        asSimulator: Boolean = false,
        holdDropsCommand: Boolean = false,
        uamStandIn: AimiUamHandler.AimiUamPredictor? = null,
    ): AimiRigSession {
        // The model the shell of this session passes to every tick: the shipped model as a pure
        // function, as the app does.
        val uamPredictor: AimiUamHandler.AimiUamPredictor = uamStandIn ?: UamPurePredictor
        resetSingletons()
        val previousZone = TimeZone.getDefault()
        val previousLocale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(processZoneId ?: scenario.zoneId))
        Locale.setDefault(RIG_LOCALE)
        val gate = RigGate()
        val clock = RigClock()
        clock.startTick(scenario.ticks.first().timeMs)
        AimiClockSource.overrideSource = clock::read
        var journal: RigReportJournal? = null
        try {
            val preferences = RigPreferences()
            scenario.preferences(preferences)
            preferences.put(BooleanKey.AimiParityCaptureEnable, recording)
            val database = ScenarioDatabase(scenario, clock)
            val persistenceLayer = rigFake(PersistenceLayer::class.java, gate) { database.answer(it) }
            // The rig is the shell here: it reads the therapy notes before each tick, with the
            // same reader as `OpenAPSAIMIPlugin.invoke`.
            var therapyNotesReader = AimiTherapyNotesReader { persistenceLayer }
            val scenarioHealth = scenario.healthAt
            // Made here, before the first tick starts on the rig clock: the snapshot takes its time
            // from the clock, and a clock read between the start of a tick and the tick would count.
            val restingHealth = AimiReplayScenarioHealth(snapshot = HealthContextSnapshot(hrNow = 72, rhrResting = 60), stepsToday = 0, heartRate = 0)
            // A file the scenario cannot write: the storage answers `false` for every write to it.
            val files = InMemoryAimiStorage()
            scenario.unwritableFiles.forEach { name -> files.deniedPaths += files.file(name).value }
            val storage = RigRecordingStorage(files)
            val leaves = AimiRigLeaves(
                preferences = preferences,
                persistenceLayer = persistenceLayer,
                tddCalculator = ScenarioTddCalculator(scenario, clock, gate),
                tirCalculator = ScenarioTirCalculator(clock, gate),
                nowMs = clock::readCollaboratorDateUtil,
                engineNowMs = clock::readDateUtil,
                bucketedGlucose = { database.bucketedGlucose() },
                storage = storage,
                gate = gate,
            )
            var rig = newEngine(leaves)
            journal = rig.journal
            // The recorder is kept over a restart and asks the engine of the tick it records.
            val recorder = AimiReplayRecorder(seams = { rig.engine.replaySeams() }, sessionId = "rig-${scenario.name}")
            val captures = mutableListOf<AimiReplayCapture>()
            val results = mutableListOf<JsonElement>()
            val sideEffects = mutableListOf<List<String>>()
            val clockCallers = mutableListOf<List<String>>()
            val preferenceWrites = mutableListOf<AimiRigPreferenceWrites>()
            val timeReads = mutableListOf<RigTimeReads>()
            val glucoseStatuses = mutableListOf<GlucoseStatusAIMI>()
            val tpoSessions = mutableListOf<String>()
            val fileWrites = mutableListOf<AimiRigWrites>()
            val keyValueWrites = mutableListOf<AimiRigWrites>()
            val notifications = mutableListOf<AimiRigWrites>()
            val databaseWrites = mutableListOf<List<String>>()
            val deletedTherapyEvents = mutableListOf<List<String>>()
            val heldSmbUnits = mutableListOf<Double?>()
            awaitQuiet(rig, gate)
            scenario.seed?.let { seed ->
                // The clock shows the time of the seed, on this thread too. The first tick sets it again.
                clock.startTick(seed.timeMs)
                seed.run(AimiRigSeedTarget(rig.tpo.orchestrator, preferences))
                awaitQuiet(rig, gate)
                rig.tpo.checkNoLlmPath("the seed of '${scenario.name}'")
            }
            for (tick in scenario.ticks) {
                if (results.size in scenario.restartBeforeTicks) {
                    // The app is started again: what lives only in memory is gone. The preferences,
                    // the database and the files are kept. The clock shows the time of this tick
                    // while the new engine is built; the tick sets it again below.
                    awaitQuiet(rig, gate)
                    rig.journal.close()
                    resetSingletons()
                    clock.startTick(tick.timeMs)
                    rig = newEngine(leaves)
                    journal = rig.journal
                    // The lines the journal of the engine before wrote are no lines of the next tick.
                    rig.journal.drain()
                    therapyNotesReader = AimiTherapyNotesReader { persistenceLayer }
                    awaitQuiet(rig, gate)
                }
                rig.sideEffects.drain()
                rig.sideEffects.notifications.drain()
                preferences.drainWrites()
                storage.writes.drain()
                rig.tpo.history.writes.drain()
                database.drainWrites()
                clock.startTick(tick.timeMs)
                // The glucose table is copied here, one time, as the shell does. The status of the
                // tick is made from the same copy.
                val glucoseInput = rig.engine.glucoseInputForTick()
                val tableStatus = if (scenario.statusFromTable) {
                    shellGlucoseStatus(scenario, rig.engine.glucoseStatusCalculatorAimi, glucoseInput, statusWithoutFit)
                } else {
                    null
                }
                // The calculator read the clock of the rig on this thread. These reads are reads of
                // the shell, not of the tick, so the count of the tick starts again here.
                if (tableStatus != null) clock.startTick(tick.timeMs)
                // Read before the gate closes and outside the recording: the read is not a part
                // of the tick. It runs on another thread, which gets the time of the tick.
                // The copy of the reactivity learner state is taken here too, as the shell does.
                // The physiology input is made here too, from the health data of the scenario.
                val arguments = scenarioArguments(
                    tick = tick,
                    glucoseStatus = tableStatus ?: tick.glucoseStatus,
                    // The rig is the shell: it makes the time of the tick, in the zone of the scenario.
                    tickTime = AimiTickTime.of(tick.timeMs, KotlinTimeZone.of(scenario.zoneId)),
                    therapyNotes = runBlocking { therapyNotesReader.read(tick.timeMs) },
                    reactivity = rig.engine.reactivityInputForTick(),
                    // As a shell whose read of the health data threw: the input holds the failure,
                    // and the tick ends in its safe hold.
                    physio = if (results.size in scenario.failedInputTicks) {
                        AimiPhysioInput.failed(FAILED_PHYSIO_INPUT)
                    } else {
                        rigPhysioInput(scenarioHealth?.invoke(tick.timeMs) ?: restingHealth)
                    },
                    glucose = glucoseInput,
                    // Read here, as the shell does: the last read before the tick. A simulated
                    // tick gets no command and no estimate, as in `DualEngineSimulator`.
                    mealAdvisor = if (asSimulator) AimiMealAdvisorInput.none() else rig.engine.mealAdvisorInputForTick(),
                    // The rig is the shell: it gives the confidence of the scenario, where the shell
                    // of the app reads `AimiUamHandler.confidenceOrZero` one time before the tick.
                    uamConfidence = scenario.uamConfidence,
                )
                // The screen writes a command while the tick runs: after the shell read the input.
                // The tick reads no preference of the command, so "right after the read" is the
                // same for it as any later moment of the tick.
                if (!withoutScreenWrites) scenario.screenWritesDuringTick[results.size]?.invoke(preferences)
                // The shell notes the ISF of the profile before the tick, as `OpenAPSAIMIPlugin.invoke` does.
                scenario.profileStaticIsfMgdl?.let { IsfSourceTelemetry.recordProfileStatic(it) }
                // What was written until here, the tick did not write: it has not started yet.
                val writesBeforeTick = drainWrites(preferences, storage, rig)
                gate.closeForTickOn(Thread.currentThread())
                var writesInTick = RigDrainedWrites(emptyList(), emptyList(), emptyList(), emptyList())
                try {
                    // The tick changes the profile and the meal data in place, so the arguments
                    // are copied before it, in the same way as in `OpenAPSAIMIPlugin.invoke`.
                    val outcome = recorder.recordTick(
                        preferences,
                        today = arguments.tickTime.localDate,
                        argumentsBeforeTick = {
                            AimiReplayArguments.copyOf(
                                glucoseStatusAimi = arguments.glucoseStatus,
                                currentTemp = arguments.currentTemp,
                                iobArray = arguments.iobArray,
                                pkpdIobDataArray = arguments.pkpdIobArray,
                                profile = arguments.profile,
                                autosensResult = arguments.autosens,
                                mealData = arguments.mealData,
                                microBolusAllowed = arguments.microBolusAllowed,
                                tickTime = arguments.tickTime,
                                flatBGsDetected = arguments.flatBGsDetected,
                                dynIsfMode = arguments.dynIsfMode,
                                effectiveDiaHours = arguments.effectiveDiaHours,
                                effectivePeakMinutes = arguments.effectivePeakMinutes,
                                therapyNotes = arguments.therapyNotes,
                                reactivity = arguments.reactivity,
                                physio = arguments.physio,
                                glucose = arguments.glucose,
                                mealAdvisor = arguments.mealAdvisor,
                                uamConfidence = arguments.uamConfidence,
                                // What the rig, as the shell, noted above for this tick.
                                profileStaticIsfMgdl = IsfSourceTelemetry.lastProfileStaticMgdl,
                            )
                        },
                    ) {
                        // As in `OpenAPSAIMIPlugin.invoke`: the recorder notes the calls to the model.
                        rig.tick(arguments, recorder.uamPredictorForTick(uamPredictor))
                    }
                    // Taken right after the tick gave its result back, before any shell step: what
                    // the tick thread wrote since it started, the tick itself wrote.
                    writesInTick = drainWrites(preferences, storage, rig)
                    // The shell steps after the tick, as in `OpenAPSAIMIPlugin.invoke`: close the
                    // recording, check the output, apply the effects.
                    rig.journal.tickTimeMs = tick.timeMs
                    val capture = recorder.endTick(
                        preferences = preferences, kineticsView = null, extraDebug = arguments.extraDebug, rt = outcome.result, tickEffects = outcome.effects,
                    )
                    // The writes the database got while the tick ran. A tick of today makes none:
                    // it asks the shell with a database command. The recorder saw the same writes,
                    // so both lists must agree.
                    val writesOfTick = database.drainWrites()
                    if (capture != null) {
                        check(capture.effects == writesOfTick) {
                            "replay rig: in tick ${results.size} of '${scenario.name}' the database got ${writesOfTick.size} writes " +
                                "and the capture holds ${capture.effects.size} effects, or they are not the same"
                        }
                    }
                    val checked = rig.engine.checkedTickOutput(outcome)
                    // A simulated tick: the simulator leaves some kinds of effects out, and so does the rig.
                    val shellEffects = if (asSimulator) effectsOfSimulatedTick(checked.effects) else checked.effects
                    // Taken before the effects are applied: a clock read of the shell, while it
                    // applies an effect, is no read of the tick.
                    clockCallers += clock.callers()
                    timeReads += clock.timeReads()
                    // The hold of the SMB inside the SMB interval of the loop, as in
                    // `OpenAPSAIMIPlugin.invoke`: decided before the effects, with the newest bolus
                    // of the database. Only a scenario that sets the interval has this step.
                    val held = scenario.loopSmbIntervalMinutes?.let { minutes ->
                        AimiLoopIntervalHold.decide(checked.result, database.newestBolusTimeMs(), minutes, tick.timeMs)
                    }
                    heldSmbUnits.add(held?.units)
                    rig.effectApplier.applyBeforeResult(if (holdDropsCommand) shellEffects else AimiLoopIntervalHold.effectsToApply(shellEffects, held))
                    if (held != null) {
                        AimiLoopIntervalHold.apply(checked.result, held, commandKept = !holdDropsCommand && AimiLoopIntervalHold.madeMealAdvisorBolus(shellEffects))
                    }
                    rig.effectApplier.applyAfterResult(shellEffects)
                    // The writes the shell made while it applied the effects (a database command of
                    // the tick). The gate is still closed: they are a part of this tick for the session.
                    val writesOfShell = database.drainWrites()
                    databaseWrites += (writesOfTick + writesOfShell).map { "${it.target}.${it.method}(${it.arguments.joinToString()})" }
                    deletedTherapyEvents += database.drainDeleted()
                    results += AimiReplayDiff.resultJson(checked.result)
                    glucoseStatuses += arguments.glucoseStatus
                    sideEffects += rig.sideEffects.drain() + rig.journal.drain()
                    if (recording) {
                        checkNotNull(capture) { "replay rig: the recorder gave no capture for tick ${captures.size} of '${scenario.name}'" }
                        captures += AimiReplayCapture.decodeFromString(capture.encodeToString())
                    } else {
                        check(capture == null) { "replay rig: the recorder gave a capture with recording off" }
                    }
                    // The shell step after the tick, as in `OpenAPSAIMIPlugin.invoke`: the analysis
                    // of the reactivity learner, after the recorder closed the tick, so outside the
                    // recording. The clock still gives the time of this tick. The next tick sees
                    // what it learned.
                    // It runs before the gate opens, so that the background reads it starts are
                    // answered only when it is over. With the gate open, a read could come back
                    // while the analysis still runs, and the analysis would then work on old or on
                    // new glucose values from one run to the next. (A phone has this race.)
                    rig.engine.learnReactivityAfterTick(nightHeartRateAlert = { false })
                } finally {
                    gate.open()
                }
                awaitQuiet(rig, gate)
                rig.tpo.checkNoLlmPath("tick ${results.size - 1} of '${scenario.name}'")
                tpoSessions += rig.tpo.sessionText(tick.timeMs)
                val writesAfterTick = drainWrites(preferences, storage, rig)
                val onTickThread = { write: RigPreferenceWrite -> write.thread === Thread.currentThread() }
                preferenceWrites += AimiRigPreferenceWrites(
                    beforeTick = writesBeforeTick.preferences.filter(onTickThread).map { it.key to it.value },
                    byTick = writesInTick.preferences.filter(onTickThread).map { it.key to it.value },
                    byShell = writesAfterTick.preferences.filter(onTickThread).map { it.key to it.value },
                    ofOtherThreads = (writesBeforeTick.preferences + writesInTick.preferences + writesAfterTick.preferences).filterNot(onTickThread)
                        .map { it.key to it.value }.sortedBy { (key, value) -> "$key=$value" },
                )
                fileWrites += rigWrites(writesBeforeTick.files, writesInTick.files, writesAfterTick.files)
                keyValueWrites += rigWrites(writesBeforeTick.keyValues, writesInTick.keyValues, writesAfterTick.keyValues)
                notifications += rigWrites(writesBeforeTick.notifications, writesInTick.notifications, writesAfterTick.notifications)
                // No scenario writes to the database after the effects of its tick were applied.
                // Such a write would be in no list of the session, so it stops the session instead
                // of being lost.
                val databaseWritesAfterTick = database.drainWrites()
                check(databaseWritesAfterTick.isEmpty()) {
                    "replay rig: after the effects of tick ${results.size - 1} of '${scenario.name}' were applied, the shell or a background job wrote to the database: " +
                        databaseWritesAfterTick.joinToString { it.method }
                }
            }
            return AimiRigSession(
                captures, results, sideEffects, rig.fakedCollaborators, clockCallers, preferenceWrites, timeReads, glucoseStatuses, tpoSessions,
                fileWrites, keyValueWrites, notifications, databaseWrites, deletedTherapyEvents, heldSmbUnits,
            )
        } finally {
            gate.open()
            journal?.close()
            AimiClockSource.endRecording()
            AimiClockSource.overrideSource = null
            TimeZone.setDefault(previousZone)
            Locale.setDefault(previousLocale)
            // The session filled the process-wide state too. Tests that run later must not see it.
            resetSingletons()
        }
    }

    /** Takes what the four write logs of a session hold now, and empties them. */
    private fun drainWrites(preferences: RigPreferences, storage: RigRecordingStorage, rig: AimiRigEngine): RigDrainedWrites =
        RigDrainedWrites(preferences.drainWrites(), storage.writes.drain(), rig.tpo.history.writes.drain(), rig.sideEffects.notifications.drain())

    /**
     * The writes of one kind of one tick. The calling thread is the tick thread.
     *
     * @param beforeTick the writes noted before the tick started
     * @param inTick the writes noted from then until the tick gave its result back
     * @param afterTick the writes noted from then until the background work of the tick was over
     */
    private fun rigWrites(beforeTick: List<RigWrite>, inTick: List<RigWrite>, afterTick: List<RigWrite>): AimiRigWrites {
        val onTickThread = { write: RigWrite -> write.thread === Thread.currentThread() }
        return AimiRigWrites(
            beforeTick = beforeTick.filter(onTickThread).map { it.text },
            byTick = inTick.filter(onTickThread).map { it.text },
            byShell = afterTick.filter(onTickThread).map { it.text },
            ofOtherThreads = (beforeTick + inTick + afterTick).filterNot(onTickThread).map { it.text }.sorted(),
        )
    }

    /**
     * The glucose status of a tick, made the way `OpenAPSAIMIPlugin.invoke` makes it: from
     * [glucose], the same copy of the table that goes to the tick, with the glucose calculator.
     *
     * The calculator keeps nothing from one call to the next, so the other calls a phone makes
     * before this one (the shell itself, the screen, the automations, the watch) cannot change the
     * status and are not mirrored.
     *
     * A phone does not run the loop when it gets no fresh status (no table, or a newest row more
     * than 7 minutes old). A scenario must not have such a tick.
     */
    private fun shellGlucoseStatus(scenario: AimiReplayScenario, calculator: GlucoseStatusCalculatorAimi, glucose: AimiGlucoseInput, withoutFit: Boolean): GlucoseStatusAIMI {
        checkNotNull(calculator.getGlucoseStatusData(allowOldData = false)) { "replay rig: '${scenario.name}' has a tick with no fresh glucose, the shell would not run the loop" }
        val pack = calculator.compute(glucose.rows, allowOldData = true)
        val status = checkNotNull(pack.gs) { "replay rig: '${scenario.name}' has a tick with no glucose status" }
        val features = if (withoutFit) pack.features?.copy(accel = 0.0, delta5Prev = 0.0, delta5Next = 0.0, corrR2 = 0.0) else pack.features
        return aimiTickGlucoseStatus(status, features)
    }

    /** Fresh objects for one tick, so that a change the tick makes in place cannot reach the scenario. */
    private fun scenarioArguments(
        tick: AimiReplayScenarioTick,
        glucoseStatus: GlucoseStatusAIMI,
        tickTime: AimiTickTime,
        therapyNotes: AimiTherapyNotes,
        reactivity: AimiReactivityInput,
        physio: AimiPhysioInput,
        glucose: AimiGlucoseInput,
        mealAdvisor: AimiMealAdvisorInput,
        uamConfidence: Double,
    ): AimiRigArguments = AimiRigArguments(
        glucoseStatus = glucoseStatus,
        currentTemp = tick.currentTemp.copy(),
        iobArray = Array(tick.iobArray.size) { tick.iobArray[it].copy(iobWithZeroTemp = tick.iobArray[it].iobWithZeroTemp?.copy()) },
        pkpdIobArray = tick.pkpdIobArray?.let { source -> Array(source.size) { source[it].copy() } },
        profile = tick.profile.copy(),
        autosens = tick.autosens.copy(),
        mealData = tick.mealData.copy(),
        microBolusAllowed = tick.microBolusAllowed,
        tickTime = tickTime,
        flatBGsDetected = tick.flatBGsDetected,
        dynIsfMode = tick.dynIsfMode,
        effectiveDiaHours = tick.effectiveDiaHours,
        effectivePeakMinutes = tick.effectivePeakMinutes,
        extraDebug = tick.extraDebug,
        therapyNotes = therapyNotes,
        reactivity = reactivity,
        physio = physio,
        glucose = glucose,
        mealAdvisor = mealAdvisor,
        uamConfidence = uamConfidence,
    )

    /**
     * The physiology input the rig, as the shell, gives to a tick: the health snapshot, the steps
     * and the heart rate of [health], and nothing more. The context is neutral, there is no awake
     * resting heart rate, no hypo note, no status text and no decision trace.
     *
     * A real shell gives more (a status text, the trace of its own multiplier call). The rig has
     * no physiology adapter, so the dose lock does not exercise these.
     *
     * It reads no clock: it runs between the start of a tick on the rig clock and the tick.
     */
    private fun rigPhysioInput(health: AimiReplayScenarioHealth): AimiPhysioInput = AimiPhysioInput.noData().copy(
        snapshot = health.snapshot,
        stepsToday = health.stepsToday,
        heartRateNow = health.heartRate,
    )

    /** The full arguments of [capture]. A capture from before step C1.g has none and cannot be replayed. */
    private fun fullArguments(capture: AimiReplayCapture): AimiReplayArguments =
        checkNotNull(capture.fullArguments) { "capture ${capture.tickIndex} has no full arguments: it was recorded before they were added" }

    /** The time of the tick of [capture], in the zone of the tick. An old capture has no tick zone: the zone of the phone is taken. */
    private fun replayTickTime(capture: AimiReplayCapture): AimiTickTime {
        val full = fullArguments(capture)
        return AimiTickTime.of(full.currentTime, KotlinTimeZone.of(full.tickZoneId ?: capture.zoneId))
    }

    /** The preferences of the replay of [capture]. The local date of the tick gives the pregnancy due date back, see [ReplayPreferences]. */
    private fun replayPreferences(capture: AimiReplayCapture): ReplayPreferences =
        ReplayPreferences(capture.preferencesBefore, tickDate = replayTickTime(capture).localDate)

    /**
     * The arguments of `determine_basal` from [AimiReplayCapture.fullArguments], plus `extraDebug`
     * from the reads. The version 1 part of the capture is not used: it loses fields.
     *
     * Not given back, and written to [notes] when it matters: the kinetics view.
     */
    private fun captureArguments(capture: AimiReplayCapture, notes: MutableList<String>): AimiRigArguments {
        val full = fullArguments(capture)
        val recordedNotes = full.therapyNotes?.toModel()
        if (recordedNotes == null) notes += "therapyNotes: not in the capture, the replay passes a failed read with no notes"
        val replayNotes = recordedNotes ?: AimiTherapyNotes.failed(full.currentTime)
        if (full.reactivity == null) notes += "reactivity: not in the capture, the replay passes the neutral input (every factor 1.0)"
        val replayReactivity = full.reactivity ?: AimiReactivityInput.neutral()
        if (full.physio == null) notes += "physio: not in the capture, the replay passes the input with no health data"
        val replayPhysio = full.physio?.toModel() ?: AimiPhysioInput.noData()
        val replayGlucose = full.glucose?.toModel() ?: glucoseOfOldCapture(capture, notes)
        if (full.mealAdvisor == null) notes += "mealAdvisor: not in the capture, the replay makes the input from the preferences before the tick"
        val replayMealAdvisor = AimiReplayArguments.mealAdvisorOf(capture)
        if (full.uamConfidence == null) notes += "uamConfidence: not in the capture, the replay passes 0.0, which is what the tick of the rig got before the value was recorded"
        val replayUamConfidence = full.uamConfidence ?: 0.0
        if (full.tickZoneId == null) notes += "tickZoneId: not in the capture, the replay takes the zone of the phone from the capture"
        val replayTickTime = replayTickTime(capture)
        // A copy, because the replayed tick changes the profile and the meal data in place.
        val recorded = with(full) {
            AimiReplayArguments.copyOf(
                glucoseStatusAimi = glucoseStatus,
                currentTemp = currentTemp,
                iobArray = iobArray.toTypedArray(),
                pkpdIobDataArray = pkpdIobArray?.toTypedArray(),
                profile = profile,
                autosensResult = autosens,
                mealData = mealData,
                microBolusAllowed = microBolusAllowed,
                tickTime = replayTickTime,
                flatBGsDetected = flatBGsDetected,
                dynIsfMode = dynIsfMode,
                effectiveDiaHours = effectiveDiaHours,
                effectivePeakMinutes = effectivePeakMinutes,
                therapyNotes = replayNotes,
                reactivity = replayReactivity,
                physio = replayPhysio,
                glucose = replayGlucose,
                mealAdvisor = replayMealAdvisor,
                uamConfidence = replayUamConfidence,
                profileStaticIsfMgdl = profileStaticIsfMgdl,
            )
        }
        val kineticsView = capture.reads.firstOrNull { it.seam == AIMI_SEAM_ARGUMENT && it.method == "kinetics_view" }?.result
        if (kineticsView != null && kineticsView !is JsonNull) notes += "kinetics_view: recorded only in part, the replay passes none"
        val extraDebug = capture.reads.firstOrNull { it.seam == AIMI_SEAM_ARGUMENT && it.method == "extraDebug" }?.result
        return AimiRigArguments(
            glucoseStatus = recorded.glucoseStatus,
            currentTemp = recorded.currentTemp,
            iobArray = recorded.iobArray.toTypedArray(),
            pkpdIobArray = recorded.pkpdIobArray?.toTypedArray(),
            profile = recorded.profile,
            autosens = recorded.autosens,
            mealData = recorded.mealData,
            microBolusAllowed = recorded.microBolusAllowed,
            tickTime = replayTickTime,
            flatBGsDetected = recorded.flatBGsDetected,
            dynIsfMode = recorded.dynIsfMode,
            effectiveDiaHours = recorded.effectiveDiaHours,
            effectivePeakMinutes = recorded.effectivePeakMinutes,
            extraDebug = (extraDebug as? JsonPrimitive)?.content ?: "",
            therapyNotes = replayNotes,
            reactivity = replayReactivity,
            physio = replayPhysio,
            glucose = replayGlucose,
            mealAdvisor = replayMealAdvisor,
            uamConfidence = replayUamConfidence,
        )
    }

    /**
     * The glucose input of a capture written before the input was recorded. The tick then read the
     * table itself, through the seam [AIMI_SEAM_GLUCOSE_TABLE]: the first such read of the capture
     * is the table. A capture with no such read gives no rows.
     *
     * The values the old tick got from its glucose calculator (seam [AIMI_SEAM_GLUCOSE_CALCULATOR])
     * are not given back: the tick now works them out from the rows.
     */
    private fun glucoseOfOldCapture(capture: AimiReplayCapture, notes: MutableList<String>): AimiGlucoseInput {
        val table = capture.reads.firstOrNull { it.seam == AIMI_SEAM_GLUCOSE_TABLE && it.method == "getBucketedDataTableCopy" }?.result
        if (table == null) {
            notes += "glucose: not in the capture and the tick read no table, the replay passes no rows"
            return AimiGlucoseInput.of(null)
        }
        notes += "glucose: not in the capture, the replay passes the first table the recorded tick read itself"
        return if (table is JsonNull) AimiGlucoseInput.of(null) else AimiGlucoseInput(replayDecodeList(AimiBucketedGlucoseDto.serializer(), table) { it.toModel() })
    }

    private fun <T> stateOf(element: JsonElement, value: (JsonElement) -> T): AsyncDataState<T> {
        val state = element.jsonObject
        return when (val kind = state.getValue("state").jsonPrimitive.content) {
            "Fresh"   -> AsyncDataState.Fresh(value(state.getValue("value")), state.getValue("ageMs").jsonPrimitive.long)
            "Stale"   -> AsyncDataState.Stale(value(state.getValue("value")), state.getValue("ageMs").jsonPrimitive.long)
            "Missing" -> AsyncDataState.Missing(state.getValue("reason").jsonPrimitive.content)
            else      -> error("unknown cache state '$kind'")
        }
    }

    private fun <T> recordedStates(capture: AimiReplayCapture, name: String, value: (JsonElement) -> T): List<AsyncDataState<T>> =
        capture.reads.filter { it.seam == AIMI_SEAM_INVOCATION_CACHE && it.method == name }.map { stateOf(it.result, value) }

    /** How the value of each read-ahead cache of the engine gets back from JSON, by the name of the cache. */
    private val cacheDecoders: Map<String, (JsonElement) -> Any?> = mapOf(
        "pumpAgeDaysCache" to { element -> element.jsonPrimitive.float },
        "lastSmbCache" to { element -> replayDecodeOrNull(AimiBolusDto.serializer(), element) { it.toModel() } },
        "tirWarmupCache" to { element -> replayDecodeOrNull(AimiTirWarmupDto.serializer(), element) { it.toModel() } },
        "carbContextCache" to { element -> replayDecodeOrNull(AimiCarbContextDto.serializer(), element) { it.toModel() } },
        "tdd2DaysCache" to { element -> if (element is JsonNull) null else element.jsonPrimitive.float },
        "tdd30DaysCache" to { element -> if (element is JsonNull) null else element.jsonPrimitive.double },
        "sensorInsertionMsCache" to { element -> if (element is JsonNull) null else element.jsonPrimitive.long },
        "stepsCache" to { element -> replayDecodeList(AimiStepsCountDto.serializer(), element) { it.toModel() } },
        "heartRatesCache" to { element -> replayDecodeList(AimiHeartRateDto.serializer(), element) { it.toModel() } },
        "tempBasalsCache" to { element -> replayDecodeList(AimiTemporaryBasalDto.serializer(), element) { it.toModel() } },
        "bolusCache" to { element -> replayDecodeList(AimiBolusDto.serializer(), element) { it.toModel() } },
        "trajectoryHistoryCache" to { element -> replayDecodeList(AimiPhaseSpaceStateDto.serializer(), element) { it.toModel() } },
        // The effective profile has no transfer type. Only "no profile" can be given back.
        "effectiveProfileCache" to { element -> if (element is JsonNull) null else error("the effective profile has no transfer type") },
    )

    /** Tells [onRead] the name of [cache] on every read of it. Null takes the observer away. A function with its own type parameter, so it works for a cache of any value type. */
    private fun <T> observeCache(cache: AimiSingleFlightCache<T>, onRead: ((name: String) -> Unit)?) {
        cache.observe(if (onRead == null) null else { name, _ -> onRead(name) })
    }

    /**
     * Freezes every cache of the engine for one replayed tick: on the first value the recorded
     * tick got from it, or on the value it has now when the recorded tick did not read it or the
     * value cannot be given back. A frozen cache starts no load.
     */
    private fun freezeCaches(seams: AimiReplaySeams, capture: AimiReplayCapture, notes: MutableList<String>) {
        for (cache in seams.caches) {
            @Suppress("UNCHECKED_CAST")
            val open = cache as AimiSingleFlightCache<Any?>
            val recorded = capture.reads.filter { it.seam == AIMI_SEAM_CACHE && it.method == cache.name }.map { it.result }
            if (recorded.isEmpty()) {
                open.freeze(open.get())
                continue
            }
            if (recorded.distinct().size > 1) notes += "${cache.name}: the recorded tick got ${recorded.distinct().size} different values, the replay gives the first"
            val value = try {
                val decode = checkNotNull(cacheDecoders[cache.name]) { "no decoder" }
                decode(recorded.first())
            } catch (notDecoded: Exception) {
                notes += "${cache.name}: not seeded (${notDecoded.message})"
                open.freeze(open.get())
                continue
            }
            open.freeze(value)
        }
        seams.invocationCaches.seed(
            tdd24h = recordedStates(capture, DetermineBasalInvocationCaches.NAME_TDD_24H) { it.jsonPrimitive.double },
            tdd1Day = recordedStates<LongSparseArray<TDD>>(capture, DetermineBasalInvocationCaches.NAME_TDD_1_DAY) { element ->
                replayDecode(ListSerializer(AimiTddEntryDto.serializer()), element).toTddSparseArray()
            },
            tir1Day = recordedStates<LongSparseArray<TIR>>(capture, DetermineBasalInvocationCaches.NAME_TIR_1_DAY_65_180) { element ->
                replayDecode(ListSerializer(AimiTirEntryDto.serializer()), element).toTirSparseArray()
            },
        )
    }

    /**
     * Puts the state of TPO back as it was just before the recorded tick, from the reads with the
     * seam [AIMI_SEAM_TPO_STATE]: its files in [storage] and the "preferences changed" flag of [tpo].
     * A capture with no such read leaves both as they are.
     */
    private fun restoreTpoState(capture: AimiReplayCapture, storage: AimiStorage, tpo: TpoOrchestrator) {
        val state = capture.reads.filter { it.seam == AIMI_SEAM_TPO_STATE }.associate { it.method to it.result }
        val texts = (state - AIMI_TPO_PREFS_CHANGED_NAME).mapValues { (_, value) -> (value as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content }
        TpoPersistence(storage).restoreFileTexts(texts)
        state[AIMI_TPO_PREFS_CHANGED_NAME]?.let { tpo.prefsChangedThisTick = it.jsonPrimitive.boolean }
    }

    /** Says where two lists of names first differ. The lists must not be equal. */
    private fun firstOtherEntry(recorded: List<String>, replayed: List<String>): String {
        val position = recorded.zip(replayed).indexOfFirst { (first, second) -> first != second }
        return when {
            position >= 0                  -> "first other entry is ${recorded[position]} in the record and ${replayed[position]} in the replay"
            recorded.size > replayed.size -> "the replay stops before ${recorded[replayed.size]}"
            else                           -> "the replay goes on with ${replayed[recorded.size]}"
        }
    }

    /**
     * Runs [captures] again, in order, on a fresh engine that is fed only from them, and gives
     * back what each replayed tick did. The captures must be all ticks of one session, from its
     * first tick on: the engine keeps state between ticks.
     *
     * A capture after the first one that was the first tick of its engine says that the app was
     * started again before it (`AimiReplayScenario.restartBeforeTicks`). The replay then goes on
     * with a new engine too, on the same files.
     *
     * For each tick: the preferences are a `ReplayPreferences` over the dump of the tick, every
     * cache is frozen on its recorded value, the database and the calculators answer from the
     * recorded reads, the TPO files are put back as they were before the tick (see [restoreTpoState]),
     * the arguments are the full arguments of the capture (the glucose rows are
     * one of them; for a capture from before that, see [glucoseOfOldCapture]), the wall clock and the `dateUtil` of the engine give the recorded values back, and
     * the time zone of the process is the recorded one. The `DateUtil.now()` reads of the
     * collaborators of the engine are not recorded: they get the time of the tick and are counted.
     *
     * The shell step after a tick (`learnReactivityAfterTick`) is not run: the reactivity learner of
     * the replay engine learns nothing, and each tick gets the recorded copy of the learner state.
     *
     * A read the capture cannot answer is noted and throws `UnrecordedRead`. The code that made
     * the read decides what happens then: it can catch the error, or the tick ends in a safe hold.
     *
     * @param recordedClockCallers [AimiRigSession.clockCallers] of the recording, or null. With
     * it, a tick that reads the clock at other places than the recorded tick gets a note that
     * names the first such place.
     * @param tamperOutput only for a test of the shell rule: changes the list of effects a replayed
     * tick gave back, before the rig, as the shell, checks it.
     * @param unwritableFiles [AimiReplayScenario.unwritableFiles] of the recorded session. This is a
     * state of the storage of the shell, not an input of the tick: the tick gets no answer of a file
     * write, so a capture does not hold it. The shell of the replay needs it to do what the shell of
     * the recording did with the records of a tick (a row it cannot write, and the count of that in
     * the report journal).
     */
    fun replay(
        captures: List<AimiReplayCapture>,
        recordedClockCallers: List<List<String>>? = null,
        tamperOutput: (tick: Int, output: List<AimiTickEffectWire>) -> List<AimiTickEffectWire> = { _, output -> output },
        unwritableFiles: Set<String> = emptySet(),
    ): List<AimiReplayedTick> {
        require(captures.isNotEmpty()) { "nothing to replay" }
        resetSingletons()
        val previousZone = TimeZone.getDefault()
        val previousLocale = Locale.getDefault()
        Locale.setDefault(RIG_LOCALE)
        val gate = RigGate()
        val reads = ReplayReads(gate)
        val firstPreferences = replayPreferences(captures.first())
        val switching = SwitchingPreferences(firstPreferences)
        val database = ReplayPersistenceLayer(reads, gate)
        val engineClock = ReplayDateUtilClock(fullArguments(captures.first()).currentTime)
        val files = InMemoryAimiStorage()
        unwritableFiles.forEach { name -> files.deniedPaths += files.file(name).value }
        val storage = RigRecordingStorage(files)
        var journal: RigReportJournal? = null
        val bucketedGlucose: () -> List<InMemoryGlucoseValue>? = {
            reads.answer<List<InMemoryGlucoseValue>?>(AIMI_SEAM_GLUCOSE_TABLE, "getBucketedDataTableCopy", emptyList()) { element ->
                if (element is JsonNull) null else replayDecodeList(AimiBucketedGlucoseDto.serializer(), element) { it.toModel() }.toMutableList()
            }
        }
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(captures.first().zoneId))
            val leaves = AimiRigLeaves(
                preferences = switching.preferences,
                persistenceLayer = database.layer,
                tddCalculator = ReplayTddCalculator(reads, gate),
                tirCalculator = ReplayTirCalculator(reads, gate),
                nowMs = { engineClock.tickTimeMs },
                engineNowMs = engineClock::read,
                bucketedGlucose = bucketedGlucose,
                storage = storage,
                gate = gate,
            )
            var rig = newEngine(leaves)
            journal = rig.journal
            awaitQuiet(rig, gate)
            // The number of the capture that was the first tick of the engine that runs now.
            var engineStartIndex = 0
            return captures.mapIndexed { index, shortened ->
                val capture = shortened.copy(reads = expandRepeatedReads(shortened.reads))
                require(capture.schemaVersion == AIMI_REPLAY_SCHEMA_VERSION) { "capture $index has schema version ${capture.schemaVersion}" }
                TimeZone.setDefault(TimeZone.getTimeZone(capture.zoneId))
                val preferences = if (index == 0) firstPreferences else replayPreferences(capture)
                switching.current = preferences
                if (index > 0 && capture.ticksSinceEngineCreated == 0) {
                    // The recorded session started the app again before this tick (a first tick of
                    // an engine that is not the first capture). The replay does the same: a new
                    // engine, on the same reads and files. The capture alone says so. As for the
                    // first engine, the preferences of the tick are in place while it is built.
                    rig.journal.close()
                    resetSingletons()
                    rig = newEngine(leaves)
                    journal = rig.journal
                    // The lines the journal of the engine before wrote are no lines of the next tick.
                    rig.journal.drain()
                    awaitQuiet(rig, gate)
                    engineStartIndex = index
                }
                require(capture.ticksSinceEngineCreated == index - engineStartIndex) {
                    "capture $index was the tick number ${capture.ticksSinceEngineCreated} of its engine, and the replay engine is at its tick number " +
                        "${index - engineStartIndex}: a replay must start at the first tick of an engine and miss none"
                }
                reads.load(capture)
                val cacheNotes = mutableListOf<String>()
                val argumentNotes = mutableListOf<String>()
                val seams = rig.engine.replaySeams()
                freezeCaches(seams, capture, cacheNotes)
                val cacheReads = Collections.synchronizedList(mutableListOf<String>())
                for (cache in seams.caches) observeCache(cache) { name -> if (gate.onTickThread) cacheReads += name }
                seams.invocationCaches.observe { name, _ -> if (gate.onTickThread) cacheReads += name }
                val arguments = captureArguments(capture, argumentNotes)
                // The model of the replay is the record of the calls. A capture with no such record (written
                // before the calls were recorded) replays with the shipped model as a pure function, with a note.
                // A capture with no such record that says the phone had no model file (`uamModelPresent`
                // false) replays with no model: the answer of the tick was 0 then, and the shipped model
                // would give another one.
                val recordedUamCalls = capture.uamCalls?.let { ReplayUamPredictor(it) }
                val uamPredictor: AimiUamHandler.AimiUamPredictor = when {
                    recordedUamCalls != null                              -> recordedUamCalls
                    fullArguments(capture).uamModelPresent == false       -> {
                        argumentNotes += "uamCalls: not in the capture, and the capture says the phone had no UAM model: the replay answers 0 and writes no line"
                        NoUamModelPredictor
                    }
                    else                                                  -> {
                        argumentNotes += "uamCalls: not in the capture, the replay runs the shipped UAM model"
                        UamPurePredictor
                    }
                }
                restoreTpoState(capture, storage, rig.tpo.orchestrator)
                // The shell of the replay notes the ISF of the profile before the tick, as the shell of the
                // recording did, from the capture. The tick reads it from `IsfSourceTelemetry`. A capture
                // from before the value was recorded gives null: no note, as in a new process.
                IsfSourceTelemetry.recordProfileStatic(fullArguments(capture).profileStaticIsfMgdl)
                rig.sideEffects.drain()
                val nowReadsBefore = rig.dateUtilNowReads.get()
                var clockReads = 0
                val clockCallers = mutableListOf<String>()
                val result: JsonElement
                val extraClockReads: Int
                val otherThreadClockReads: Int
                val tickDatabaseWrites: List<AimiRecordedEffect>
                val tickEffects: List<AimiTickEffectWire>
                engineClock.startTick(capture.dateUtilReads, arguments.tickTime.epochMs)
                gate.closeForTickOn(Thread.currentThread())
                try {
                    AimiClockSource.replayFrom(capture.clockReads)
                    val recordedClock = checkNotNull(AimiClockSource.overrideSource)
                    AimiClockSource.overrideSource = {
                        if (gate.onTickThread) {
                            clockReads++
                            rigClockCaller()?.let { clockCallers += it }
                        }
                        recordedClock()
                    }
                    rig.journal.tickTimeMs = arguments.tickTime.epochMs
                    val outcome = rig.tick(arguments, uamPredictor)
                    tickEffects = outcome.effects
                    val checked = rig.engine.checkedTickOutput(outcome, tamperOutput(index, outcome.effects))
                    // The writes of the tick itself are taken here. A capture is closed before the
                    // shell applies the effects, so it does not hold what the shell writes then (the
                    // clear of a command after an Ack, a database command). The replay leaves these
                    // writes of its shell out in the same way.
                    tickDatabaseWrites = database.drainEffects()
                    val tickPreferenceWrites = preferences.writes.size
                    rig.effectApplier.applyBeforeResult(checked.effects)
                    rig.effectApplier.applyAfterResult(checked.effects)
                    database.drainEffects()
                    while (preferences.writes.size > tickPreferenceWrites) preferences.writes.removeAt(preferences.writes.lastIndex)
                    result = AimiReplayDiff.resultJson(checked.result)
                    extraClockReads = AimiClockSource.extraReads
                    otherThreadClockReads = AimiClockSource.otherThreadReads
                } finally {
                    AimiClockSource.stopReplay()
                    for (cache in seams.caches) observeCache(cache, onRead = null)
                    seams.invocationCaches.observe(null)
                    engineClock.endTick()
                    gate.open()
                }
                val nowReads = rig.dateUtilNowReads.get() - nowReadsBefore
                val sideEffects = rig.sideEffects.drain() + rig.journal.drain()
                awaitQuiet(rig, gate)
                rig.tpo.checkNoLlmPath("the replay of tick $index")
                val recordedCacheReads = capture.reads.filter { it.seam == AIMI_SEAM_CACHE || it.seam == AIMI_SEAM_INVOCATION_CACHE }.map { it.method }
                val replayedCacheReads = synchronized(cacheReads) { cacheReads.toList() }
                if (recordedCacheReads != replayedCacheReads) cacheNotes += "cache reads differ from the record: " + firstOtherEntry(recordedCacheReads, replayedCacheReads)
                val recordedCallers = recordedClockCallers?.get(index)
                if (recordedCallers != null && recordedCallers != clockCallers) cacheNotes += "clock reads differ from the record: " + firstOtherEntry(recordedCallers, clockCallers)
                AimiReplayedTick(
                    result = result,
                    preferences = preferences,
                    unrecordedReads = reads.drainUnrecorded(),
                    unusedReads = reads.unused(),
                    // With a write a background job of the tick made late: it is no write of the shell, and it shows as a difference.
                    effects = tickDatabaseWrites + database.drainEffects(),
                    clockReads = clockReads,
                    extraClockReads = extraClockReads,
                    otherThreadClockReads = otherThreadClockReads,
                    dateUtilReads = engineClock.tickThreadReads,
                    extraDateUtilReads = engineClock.extraReads,
                    otherThreadDateUtilReads = engineClock.otherThreadReads,
                    dateUtilNowReads = nowReads,
                    cacheNotes = cacheNotes,
                    argumentNotes = argumentNotes,
                    sideEffects = sideEffects,
                    tickEffects = tickEffects,
                    uamCallDifferences = recordedUamCalls?.differences().orEmpty(),
                )
            }
        } finally {
            gate.open()
            journal?.close()
            AimiClockSource.stopReplay()
            TimeZone.setDefault(previousZone)
            Locale.setDefault(previousLocale)
            // The session filled the process-wide state too. Tests that run later must not see it.
            resetSingletons()
        }
    }
}
