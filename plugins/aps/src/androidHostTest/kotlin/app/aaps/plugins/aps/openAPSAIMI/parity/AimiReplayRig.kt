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
import app.aaps.core.interfaces.aps.RT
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
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.IsfSourceTelemetry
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
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiAutonomyMode
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiBehaviorRuntimeProfile
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.context.ContextManager
import app.aaps.plugins.aps.openAPSAIMI.context.ContextParser
import app.aaps.plugins.aps.openAPSAIMI.control.StraightLineTubeAdvisor
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiSingleFlightCache
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalMlTrainingCoordinator
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalNeuralLearner
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIInsulinDecisionAdapterMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.CircadianMealProfileStore
import app.aaps.plugins.aps.openAPSAIMI.physio.EndogenousPhaseHysteresis
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.HormonitorStudyExporter
import app.aaps.plugins.aps.openAPSAIMI.physio.HormonitorStudyExporterProvider
import app.aaps.plugins.aps.openAPSAIMI.physio.MealAbsorptionMemory
import app.aaps.plugins.aps.openAPSAIMI.physio.MealAbsorptionPhaseHysteresis
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.pattern.PhysiologicalPatternHysteresis
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdLearnedState
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiAuditor
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiBehaviorProfileSource
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiContextLlm
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiEmergencySos
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiHealthContext
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiSmbComparison
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiTpo
import app.aaps.plugins.aps.openAPSAIMI.retention.AimiAppendCap
import app.aaps.plugins.aps.openAPSAIMI.scenario.InsulinSlopePreserveHysteresis
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryGuard
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryHistoryProvider
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiLogger
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.validation.PumpCapabilityValidator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleAdjuster
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleCsvLogger
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleEstimator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleFacade
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleLearner
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCyclePreferences
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.mockito.invocation.InvocationOnMock
import java.util.Collections
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The leaves of one engine of the rig: the places where the engine and its collaborators reach
 * the world outside. The recording side gives fakes that answer from a scenario, the replay side
 * gives fakes that answer from a capture.
 *
 * @property nowMs what `DateUtil.now()` answers.
 * @property bucketedGlucose what `IobCobCalculator.ads.getBucketedDataTableCopy()` answers: the
 * glucose table the tick reads through its glucose calculator, newest first.
 */
internal class AimiRigLeaves(
    val preferences: Preferences,
    val persistenceLayer: PersistenceLayer,
    val tddCalculator: TddCalculator,
    val tirCalculator: TirCalculator,
    val nowMs: () -> Long,
    val bucketedGlucose: () -> List<InMemoryGlucoseValue>?,
    val storage: AimiStorage,
    val gate: RigGate,
)

/**
 * An engine built by [AimiReplayRig.newEngine], with what the rig needs to run and watch it.
 *
 * @property dateUtilNowReads how often `DateUtil.now()` was asked so far. The recorder does not
 * record these reads.
 * @property fakedCollaborators the collaborators of the engine that are fakes with fixed answers.
 * What the real ones would read is not exercised by the rig.
 */
internal class AimiRigEngine(
    val engine: DetermineBasalaimiSMB2,
    val uiInteraction: UiInteraction,
    val sideEffects: RigSideEffects,
    val dateUtilNowReads: AtomicInteger,
    val fakedCollaborators: List<String>,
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
    val currentTime: Long,
    val flatBGsDetected: Boolean,
    val dynIsfMode: Boolean,
    val effectiveDiaHours: Double?,
    val effectivePeakMinutes: Double?,
    val extraDebug: String,
)

/**
 * What [AimiReplayRig.record] gives back.
 *
 * @property captures one capture per tick, each after a trip through JSON text, so a replay works
 * from what a file would hold. Empty when recording was off.
 * @property results the result of each tick as JSON, taken right after the tick.
 * @property sideEffects per tick, the calls to notifications, alarms and reports.
 * @property fakedCollaborators see [AimiRigEngine.fakedCollaborators].
 * @property bridge the inputs of the session that the captures do not hold.
 * @property clockCallers per tick, the places in the AIMI code that asked for the wall clock on the
 * tick thread, in order. Only for telling which read differs when a replay reads the clock more
 * or less often.
 */
internal class AimiRigSession(
    val captures: List<AimiReplayCapture>,
    val results: List<JsonElement>,
    val sideEffects: List<List<String>>,
    val fakedCollaborators: List<String>,
    val bridge: AimiRigBridge,
    val clockCallers: List<List<String>>,
)

/**
 * Inputs a tick reads that no capture holds, carried from the recording to the replay beside the
 * captures. Every entry here is a known gap of the recorder. A replay with a bridge is not gate
 * G1: it only shows what lies behind the first gap.
 *
 * @property bucketedGlucose per tick, the glucose table the tick read through its glucose
 * calculator (`IobCobCalculator.ads.getBucketedDataTableCopy()`), newest first.
 */
internal class AimiRigBridge(
    val bucketedGlucose: List<List<InMemoryGlucoseValue>>,
)

/** [AimiUnrecordedRead.seam] of the glucose table read. It is not a seam of the recorder: nothing records it. */
internal const val RIG_SEAM_GLUCOSE_TABLE: String = "iobCobCalculator.ads"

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
 * @property dateUtilNowReads how often `DateUtil.now()` was asked during the tick.
 * @property cacheNotes what could not be given back to the caches as it was recorded.
 * @property argumentNotes what could not be given back to the arguments as it was recorded.
 * @property sideEffects the calls to notifications, alarms and reports.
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
    val dateUtilNowReads: Int,
    val cacheNotes: List<String>,
    val argumentNotes: List<String>,
    val sideEffects: List<String>,
)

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

    /** Process-wide state that outlives an engine. A session must start from a clean one. */
    private fun resetSingletons() {
        DetermineBasalaimiSMB2.resetLegacyPrebolusMemoryForTrace()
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
        // The first use of this class in a process reads the wall clock once, when the class is set
        // up. Done here, so that this read does not land in the first tick of the first session only.
        PhysioContextMTR.NEUTRAL
    }

    /**
     * Builds a `DetermineBasalaimiSMB2` on [leaves].
     *
     * Real, built from the leaves: the learners, the Autodrive engine with its controller and
     * shield, the basal decision engine, the cycle classes, the context manager, the trajectory
     * guard and history provider, the tube advisor and the sensitivity estimator.
     *
     * Fakes with fixed answers, see [AimiRigEngine.fakedCollaborators]: the big interfaces of the
     * app (profile, pump, IOB calculator, date), the glucose calculator, the physiology adapter,
     * the auditor, the TPO and the side-effect services.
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
            sideEffects.add(type.simpleName, invocation.method.name)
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
        val healthSnapshot = HealthContextSnapshot(hrNow = 72, rhrResting = 60)
        val health = fake(AimiHealthContext::class.java) { invocation ->
            if (invocation.method.returnType == HealthContextSnapshot::class.java) healthSnapshot else NO_RIG_ANSWER
        }
        val physioAdapter = fake(AIMIInsulinDecisionAdapterMTR::class.java) { invocation ->
            when (invocation.method.returnType) {
                HealthContextSnapshot::class.java                           -> healthSnapshot
                PhysioContextMTR::class.java                                -> PhysioContextMTR.NEUTRAL
                PhysioMultipliersMTR::class.java                            -> PhysioMultipliersMTR.NEUTRAL
                AIMIInsulinDecisionAdapterMTR.RealTimeActivity::class.java -> AIMIInsulinDecisionAdapterMTR.RealTimeActivity(stepsToday = 0, heartRate = 0)
                else                                                        -> NO_RIG_ANSWER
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
        val wCycleFacade = WCycleFacade(WCycleAdjuster(wCyclePreferences, WCycleEstimator(wCyclePreferences), wCycleLearner), WCycleCsvLogger(storage))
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
        engine.dateUtil = dateUtil
        engine.profileFunction = fake(ProfileFunction::class.java)
        engine.iobCobCalculator = iobCobCalculator
        engine.aimiLogger = AimiLogger(logger)
        engine.activePlugin = activePlugin
        engine.basalDecisionEngine = BasalDecisionEngine(textResolver, adaptiveBasal, BasalPlanner(adaptiveBasal, logger))
        engine.autodriveGater = AutoDriveGater(health, logger)
        engine.activityManager = ActivityManager()
        engine.glucoseStatusCalculatorAimi = GlucoseStatusCalculatorAimi(logger, iobCobCalculator, dateUtil, decimalFormatter, DeltaCalculator(logger), preferences)
        engine.comparator = comparator
        engine.emergencySos = emergencySos
        engine.basalLearner = BasalLearner(logger, storage)
        engine.unifiedReactivityLearner = UnifiedReactivityLearner(persistenceLayer, dateUtil, preferences, logger, storage)
        engine.basalNeuralLearner = basalNeuralLearner
        engine.basalMlTrainingCoordinator = BasalMlTrainingCoordinator(storage, basalNeuralLearner, logger)
        engine.storage = storage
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
        engine.physioAdapter = physioAdapter
        engine.straightLineTubeAdvisor = StraightLineTubeAdvisor(preferences, logger)
        engine.sensitivityRatioEstimator = SensitivityRatioEstimator(storage)
        engine.continuousStateEstimator = continuousStateEstimator
        engine.tpoOrchestrator = fake(AimiTpo::class.java)
        return AimiRigEngine(engine, uiInteraction, sideEffects, nowReads, faked.sorted())
    }

    private fun AimiRigEngine.tick(arguments: AimiRigArguments): RT = engine.determine_basal(
        glucose_status = arguments.glucoseStatus,
        currenttemp = arguments.currentTemp,
        iob_data_array = arguments.iobArray,
        profile = arguments.profile,
        autosens_data = arguments.autosens,
        mealData = arguments.mealData,
        microBolusAllowed = arguments.microBolusAllowed,
        currentTime = arguments.currentTime,
        flatBGsDetected = arguments.flatBGsDetected,
        dynIsfMode = arguments.dynIsfMode,
        uiInteraction = uiInteraction,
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
     * ask: `Therapy` and the learners start their own, so the threads themselves are looked at.
     */
    private fun coroutineWorkersBusy(): Boolean =
        Thread.getAllStackTraces().keys.any { thread ->
            thread.name.startsWith("DefaultDispatcher-worker") && (thread.state == Thread.State.RUNNABLE || thread.state == Thread.State.BLOCKED)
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
     */
    fun record(scenario: AimiReplayScenario, recording: Boolean = true): AimiRigSession {
        resetSingletons()
        val previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(scenario.zoneId))
        val gate = RigGate()
        val clock = RigClock()
        clock.startTick(scenario.ticks.first().timeMs)
        AimiClockSource.overrideSource = clock::read
        try {
            val preferences = RigPreferences()
            preferences.put(BooleanKey.AimiParityCaptureEnable, recording)
            val database = ScenarioDatabase(scenario, clock)
            val rig = newEngine(
                AimiRigLeaves(
                    preferences = preferences,
                    persistenceLayer = rigFake(PersistenceLayer::class.java, gate) { database.answer(it) },
                    tddCalculator = ScenarioTddCalculator(scenario, clock, gate),
                    tirCalculator = ScenarioTirCalculator(clock, gate),
                    nowMs = { clock.tickTimeMs },
                    bucketedGlucose = { database.bucketedGlucose() },
                    storage = InMemoryAimiStorage(),
                    gate = gate,
                )
            )
            val bucketedGlucose = mutableListOf<List<InMemoryGlucoseValue>>()
            val recorder = AimiReplayRecorder(seams = { rig.engine.replaySeams() }, sessionId = "rig-${scenario.name}")
            val captures = mutableListOf<AimiReplayCapture>()
            val results = mutableListOf<JsonElement>()
            val sideEffects = mutableListOf<List<String>>()
            val clockCallers = mutableListOf<List<String>>()
            awaitQuiet(rig, gate)
            for (tick in scenario.ticks) {
                val arguments = scenarioArguments(tick)
                // The tick changes the profile and the meal data in place, see `OpenAPSAIMIPlugin.invoke`.
                var profileBeforeTick = arguments.profile
                var mealDataBeforeTick = arguments.mealData
                rig.sideEffects.drain()
                clock.startTick(tick.timeMs)
                bucketedGlucose += database.bucketedGlucose()
                gate.closeForTickOn(Thread.currentThread())
                try {
                    val rt = recorder.recordTick(
                        preferences,
                        whenRecording = {
                            profileBeforeTick = arguments.profile.copy()
                            mealDataBeforeTick = arguments.mealData.copy()
                        },
                    ) {
                        rig.tick(arguments)
                    }
                    val capture = recorder.endTick(
                        preferences = preferences,
                        glucoseStatusAimi = arguments.glucoseStatus,
                        currentTemp = arguments.currentTemp,
                        iobArray = arguments.iobArray,
                        profile = profileBeforeTick,
                        autosensResult = arguments.autosens,
                        mealData = mealDataBeforeTick,
                        microBolusAllowed = arguments.microBolusAllowed,
                        currentTime = arguments.currentTime,
                        flatBGsDetected = arguments.flatBGsDetected,
                        dynIsfMode = arguments.dynIsfMode,
                        pkpdIobDataArray = arguments.pkpdIobArray,
                        effectiveDiaHours = arguments.effectiveDiaHours,
                        effectivePeakMinutes = arguments.effectivePeakMinutes,
                        kineticsView = null,
                        extraDebug = arguments.extraDebug,
                        rt = rt,
                    )
                    results += AimiReplayDiff.resultJson(rt)
                    clockCallers += clock.callers()
                    sideEffects += rig.sideEffects.drain()
                    if (recording) {
                        checkNotNull(capture) { "replay rig: the recorder gave no capture for tick ${captures.size} of '${scenario.name}'" }
                        captures += AimiReplayCapture.decodeFromString(capture.encodeToString())
                    } else {
                        check(capture == null) { "replay rig: the recorder gave a capture with recording off" }
                    }
                } finally {
                    gate.open()
                }
                awaitQuiet(rig, gate)
            }
            return AimiRigSession(captures, results, sideEffects, rig.fakedCollaborators, AimiRigBridge(bucketedGlucose), clockCallers)
        } finally {
            gate.open()
            AimiClockSource.endRecording()
            AimiClockSource.overrideSource = null
            TimeZone.setDefault(previousZone)
        }
    }

    /** Fresh objects for one tick, so that a change the tick makes in place cannot reach the scenario. */
    private fun scenarioArguments(tick: AimiReplayScenarioTick): AimiRigArguments = AimiRigArguments(
        glucoseStatus = tick.glucoseStatus,
        currentTemp = tick.currentTemp.copy(),
        iobArray = Array(tick.iobArray.size) { tick.iobArray[it].copy(iobWithZeroTemp = tick.iobArray[it].iobWithZeroTemp?.copy()) },
        pkpdIobArray = tick.pkpdIobArray?.let { source -> Array(source.size) { source[it].copy() } },
        profile = tick.profile.copy(),
        autosens = tick.autosens.copy(),
        mealData = tick.mealData.copy(),
        microBolusAllowed = tick.microBolusAllowed,
        currentTime = tick.timeMs,
        flatBGsDetected = tick.flatBGsDetected,
        dynIsfMode = tick.dynIsfMode,
        effectiveDiaHours = tick.effectiveDiaHours,
        effectivePeakMinutes = tick.effectivePeakMinutes,
        extraDebug = tick.extraDebug,
    )

    /**
     * The arguments of `determine_basal` from the version 1 part of [capture], built the way
     * `DetermineBasalAimiEngine.evaluate` builds them, plus `extraDebug` from the reads.
     *
     * Different from that adapter in two points, both written to [notes] when they matter:
     * - the adapter also needs `config.values.apsUseSmb`, which the capture leaves at false, so
     *   it would never allow an SMB. The rig takes `pump.pumpCanSmb` alone, which is where the
     *   capture keeps `microBolusAllowed`;
     * - the adapter reads the stable band from the glucose calculator of the phone that replays.
     *   The rig leaves it at 0, which is what the capture holds.
     *
     * Lost in the version 1 shape, so not given back: all fields of the glucose status but
     * glucose, noise and the three deltas; `minutesrunning` of the temp; all fields of autosens
     * but the ratio; `carbs` and `usedMinCarbsImpact` of the meal data; the kinetics view.
     */
    private fun captureArguments(capture: AimiReplayCapture, notes: MutableList<String>): AimiRigArguments {
        val input = capture.arguments.input
        val now = input.meta.wallClockEpochMs
        if (!input.config.values.apsUseSmb && input.pump.pumpCanSmb) {
            notes += "microBolusAllowed: the capture says true in pump.pumpCanSmb, but config.values.apsUseSmb is false, so the adapter of version 1 would pass false"
        }
        val kineticsView = capture.reads.firstOrNull { it.seam == AIMI_SEAM_ARGUMENT && it.method == "kinetics_view" }?.result
        if (kineticsView != null && kineticsView !is JsonNull) notes += "kinetics_view: recorded only in part, the replay passes none"
        val extraDebug = capture.reads.firstOrNull { it.seam == AIMI_SEAM_ARGUMENT && it.method == "extraDebug" }?.result
        return AimiRigArguments(
            glucoseStatus = GlucoseStatusAIMI(
                glucose = checkNotNull(input.glucose.glucoseMgdl.valueOrNull) { "the capture has no glucose" },
                delta = input.glucose.delta.valueOrNull ?: 0.0,
                shortAvgDelta = input.glucose.shortAvgDelta.valueOrNull ?: 0.0,
                longAvgDelta = input.glucose.longAvgDelta.valueOrNull ?: 0.0,
                noise = input.glucose.noise.valueOrNull ?: 0.0,
                date = now,
            ),
            currentTemp = CurrentTemp(
                duration = ((input.pump.tempBasalRemainingMs ?: 0L) / 60_000L).toInt(),
                rate = input.pump.tempBasalUPerHour.valueOrNull ?: 0.0,
                minutesrunning = null,
            ),
            iobArray = input.insulin.iobHistory.toTypedArray(),
            pkpdIobArray = input.insulin.pkpdIobHistory.toTypedArray().takeIf { it.isNotEmpty() },
            profile = input.profile.profile,
            autosens = AutosensResult(ratio = input.autosens.ratio.valueOrNull ?: 1.0),
            mealData = MealData(
                mealCOB = input.meal.cobG.valueOrNull ?: 0.0,
                slopeFromMaxDeviation = input.meal.slopeFromMaxDeviation.valueOrNull ?: 0.0,
                slopeFromMinDeviation = input.meal.slopeFromMinDeviation.valueOrNull ?: 999.0,
                lastCarbTime = input.meal.lastCarbTimeMs ?: 0L,
                lastBolusTime = input.meal.lastBolusTimeMs ?: 0L,
            ),
            microBolusAllowed = input.pump.pumpCanSmb,
            currentTime = now,
            flatBGsDetected = input.bgQuality.flatBGsDetected,
            dynIsfMode = input.dynIsfMode,
            effectiveDiaHours = input.kinetics.effectiveDiaHours,
            effectivePeakMinutes = input.kinetics.effectivePeakMinutes,
            extraDebug = (extraDebug as? JsonPrimitive)?.content ?: "",
        )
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
     * For each tick: the preferences are a `ReplayPreferences` over the dump of the tick, every
     * cache is frozen on its recorded value, the database and the calculators answer from the
     * recorded reads, the wall clock gives the recorded values back, and the time zone of the
     * process is the recorded one. `DateUtil.now()` is not recorded: it answers the time of the
     * tick, and its reads are counted.
     *
     * @param lenient false: a read the capture cannot answer throws `UnrecordedRead`, and the
     * tick then ends in a safe hold. True: such a read gets a neutral value, so the tick goes on
     * and all gaps of the tick can be listed. Preference reads are always strict.
     * @param bridge null for gate G1: the replay then has the captures and nothing more. With a
     * bridge, the inputs in it are answered from the recording session, see [AimiRigBridge].
     * @param recordedClockCallers [AimiRigSession.clockCallers] of the recording, or null. With
     * it, a tick that reads the clock at other places than the recorded tick gets a note that
     * names the first such place.
     */
    fun replay(
        captures: List<AimiReplayCapture>,
        lenient: Boolean = false,
        bridge: AimiRigBridge? = null,
        recordedClockCallers: List<List<String>>? = null,
    ): List<AimiReplayedTick> {
        require(captures.isNotEmpty()) { "nothing to replay" }
        resetSingletons()
        val previousZone = TimeZone.getDefault()
        val gate = RigGate()
        val reads = ReplayReads(gate, lenient)
        val firstPreferences = ReplayPreferences(captures.first().preferencesBefore)
        val switching = SwitchingPreferences(firstPreferences)
        val database = ReplayPersistenceLayer(reads, gate)
        var tickTimeMs = captures.first().arguments.input.meta.wallClockEpochMs
        var tickIndex = 0
        val bucketedGlucose: () -> List<InMemoryGlucoseValue>? = {
            bridge?.bucketedGlucose?.get(tickIndex)
                ?: reads.unrecorded(RIG_SEAM_GLUCOSE_TABLE, "getBucketedDataTableCopy", emptyList()) { null }
        }
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(captures.first().zoneId))
            val rig = newEngine(
                AimiRigLeaves(
                    preferences = switching.preferences,
                    persistenceLayer = database.layer,
                    tddCalculator = ReplayTddCalculator(reads, gate),
                    tirCalculator = ReplayTirCalculator(reads, gate),
                    nowMs = { tickTimeMs },
                    bucketedGlucose = bucketedGlucose,
                    storage = InMemoryAimiStorage(),
                    gate = gate,
                )
            )
            awaitQuiet(rig, gate)
            return captures.mapIndexed { index, capture ->
                require(capture.schemaVersion == AIMI_REPLAY_SCHEMA_VERSION) { "capture $index has schema version ${capture.schemaVersion}" }
                require(capture.ticksSinceEngineCreated == index) {
                    "capture $index was the tick number ${capture.ticksSinceEngineCreated} of its engine: a replay must start at the first tick"
                }
                TimeZone.setDefault(TimeZone.getTimeZone(capture.zoneId))
                tickTimeMs = capture.arguments.input.meta.wallClockEpochMs
                tickIndex = index
                val preferences = if (index == 0) firstPreferences else ReplayPreferences(capture.preferencesBefore)
                switching.current = preferences
                reads.load(capture)
                val cacheNotes = mutableListOf<String>()
                val argumentNotes = mutableListOf<String>()
                val seams = rig.engine.replaySeams()
                freezeCaches(seams, capture, cacheNotes)
                val cacheReads = Collections.synchronizedList(mutableListOf<String>())
                for (cache in seams.caches) observeCache(cache) { name -> if (gate.onTickThread) cacheReads += name }
                seams.invocationCaches.observe { name, _ -> if (gate.onTickThread) cacheReads += name }
                val arguments = captureArguments(capture, argumentNotes)
                rig.sideEffects.drain()
                val nowReadsBefore = rig.dateUtilNowReads.get()
                var clockReads = 0
                val clockCallers = mutableListOf<String>()
                val result: JsonElement
                val extraClockReads: Int
                val otherThreadClockReads: Int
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
                    result = AimiReplayDiff.resultJson(rig.tick(arguments))
                    extraClockReads = AimiClockSource.extraReads
                    otherThreadClockReads = AimiClockSource.otherThreadReads
                } finally {
                    AimiClockSource.stopReplay()
                    for (cache in seams.caches) observeCache(cache, onRead = null)
                    seams.invocationCaches.observe(null)
                    gate.open()
                }
                val nowReads = rig.dateUtilNowReads.get() - nowReadsBefore
                val sideEffects = rig.sideEffects.drain()
                awaitQuiet(rig, gate)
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
                    effects = database.drainEffects(),
                    clockReads = clockReads,
                    extraClockReads = extraClockReads,
                    otherThreadClockReads = otherThreadClockReads,
                    dateUtilNowReads = nowReads,
                    cacheNotes = cacheNotes,
                    argumentNotes = argumentNotes,
                    sideEffects = sideEffects,
                )
            }
        } finally {
            gate.open()
            AimiClockSource.stopReplay()
            TimeZone.setDefault(previousZone)
        }
    }
}
