package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.utils.MidnightTime
import app.aaps.plugins.aps.openAPSAIMI.llm.claude.ClaudeModelResolver
import app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiModelResolver
import app.aaps.plugins.aps.openAPSAIMI.extensions.aimiTickGlucoseStatus
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiKeyValueCache
import app.aaps.plugins.aps.openAPSAIMI.retention.aimiRunRetentionPassNow
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiTickCaptureHook
import app.aaps.plugins.aps.openAPSAIMI.parity.AimiReplayArguments
import app.aaps.plugins.aps.openAPSAIMI.parity.AimiReplayRecorder
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiLoopIntervalHold
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectApplier
import app.aaps.plugins.aps.openAPSAIMI.report.ReportJournal
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import kotlin.concurrent.Volatile
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiBehaviorProfileSource
import app.aaps.plugins.aps.ApsStrings
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.compose.OpenAPSComposeContent
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.wcycle.EndometriosisFlareSwitchWatcher
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPlatformActions
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPlatformPreferenceItems
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPlatformPreferenceSlot
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import app.aaps.plugins.aps.openAPSAIMI.steps.UnifiedActivityProviderMTR
import app.aaps.core.data.aps.SMBDefaults
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.ui.AuditorStatusStateHolder
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiHttp
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.dashboard.AimiGlassDashboardData
import app.aaps.core.interfaces.profiling.Profiler
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalMlTrainingCoordinator
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIInsulinDecisionAdapterMTR
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.context.ActiveContextSummary
import app.aaps.plugins.aps.openAPSAIMI.context.ContextManager
import app.aaps.plugins.aps.openAPSAIMI.dashboard.AimiGlassDashboardSnapshotFeed
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiAuditorNotifier
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPhysioLifecycle
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiStepsLifecycle
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiStorageStatusSource
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiTrainingScheduler
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.maintenance.ImportExportPrefs
import app.aaps.core.interfaces.protection.ExportPasswordDataStore
import app.aaps.core.interfaces.sharedPreferences.KeyValueStore
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.AimiMealFactorScaleRepair
import app.aaps.core.keys.AimiRetiredSettings
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.IntentKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.ComposeScreenContent
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.data.model.getPassedDurationToTimeInMinutes
import app.aaps.core.objects.extensions.plannedRemainingMinutes
import app.aaps.core.objects.extensions.put
import app.aaps.core.objects.extensions.store
import app.aaps.core.objects.extensions.target
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.ui.compose.icons.IcPluginOpenAPS
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.events.EventResetOpenAPSGui
import app.aaps.plugins.aps.openAPS.TddStatus
import app.aaps.plugins.aps.openAPSAIMI.ISF.CommandedIsf
import app.aaps.plugins.aps.openAPSAIMI.ISF.DynIsfCache
import app.aaps.plugins.aps.openAPSAIMI.ISF.DynIsfTrajectoryTuning
import app.aaps.plugins.aps.openAPSAIMI.ISF.DynamicSensitivityPolicy
import app.aaps.plugins.aps.openAPSAIMI.ISF.IsfAdjustmentEngine
import app.aaps.plugins.aps.openAPSAIMI.ISF.StressIsfFloor
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.EndogenousPhaseHysteresis
import app.aaps.plugins.aps.openAPSAIMI.scenario.InsulinSlopePreserveHysteresis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.IntKey as MetroIntKey
import dev.zacsweers.metro.binding
import kotlin.math.floor
import kotlin.math.max
import app.aaps.plugins.aps.openAPSAIMI.ISF.IsfBlender
import app.aaps.plugins.aps.openAPSAIMI.pkpd.IsfFusion
import app.aaps.plugins.aps.openAPSAIMI.pkpd.IsfFusionBounds
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ProfileInsulin
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinActivityStage
import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinKineticsAuthority
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkpdLearningDiagnostics
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdIntegration
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdLearnedState
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdCsvLogger
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdRuntime
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkpdSmbTailDamping
import app.aaps.plugins.aps.openAPSAIMI.pkpd.LearnedPredictionKinetics
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkpdTickTelemetry
import app.aaps.plugins.aps.openAPSAIMI.pkpd.TapPeakGovernor
import app.aaps.plugins.aps.openAPSAIMI.compose.PkpdTailPrudence
import app.aaps.plugins.aps.openAPSAIMI.pkpd.TapSitePeakShift
import app.aaps.plugins.aps.openAPSAIMI.pkpd.TrajectoryPeakBias
import app.aaps.plugins.aps.openAPSAIMI.pkpd.TrajectoryPeakMismatchScorer
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiAdaptationStatusBuilder
import app.aaps.plugins.aps.openAPSAIMI.trajectory.StableOrbit
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryGuard
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryHistoryProvider
import kotlin.math.abs
import app.aaps.core.data.math.exp
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService
import app.aaps.plugins.aps.openAPSAIMI.llm.AimiLlmSettings
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiSharing
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiLearnedLive
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiLearnedScreen
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiBasalLimitMode
import app.aaps.plugins.aps.openAPSAIMI.compose.isSpecialBasalMode
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiEssentialsLive
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiEssentialsContent
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiPreferenceTree
import app.aaps.plugins.aps.openAPSAIMI.compose.aimiPregnancyDashboard
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiSettingsAuditScreen
import app.aaps.plugins.aps.openAPSAIMI.report.ReportRepository
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiBackend
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiInterpreter
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiLanguage
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiTexts
import app.aaps.plugins.aps.openAPSAIMI.report.ui.AimiReportScreen
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportAiActions
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportPdfActions
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.ReportPdfExport
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.ReportPdfExporter
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiNightGrowthStateScreen
import app.aaps.plugins.aps.openAPSAIMI.compose.AimiPkpdSettingsScreen
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIPhysioContextStoreMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextRepository
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoSessionStatus
import app.aaps.plugins.aps.openAPSAIMI.uam.UamPurePredictor
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiSmbTrainer
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import app.aaps.plugins.aps.openAPSAIMI.physio.DailyPhysioPublisher
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay

// Key 250: the APS-algorithm range is 200 (Loop), 210/220/230 (AMA/SMB/AutoISF) and 240
// (Autotune), all unchanged per ApsPluginRegistrations.kt's own note. 250 is the next free slot in
// that range - grepped every @IntKey/@MetroIntKey in the tree before picking it.
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@MetroIntKey(250)
@OptIn(ExperimentalAtomicApi::class)
@SingleIn(AppScope::class)
open class OpenAPSAIMIPlugin  @Inject constructor(
    aapsLogger: AAPSLogger,
    // Not a `val`: PluginBase already keeps it as a protected property, so a second one here would
    // shadow it. This only carries it to the super constructor.
    notificationManager: NotificationManager,
    private val rxBus: RxBus,
    private val constraintsChecker: ConstraintsChecker,
    override val rh: TextResolver,
    private val profileFunction: ProfileFunction,
    private val profileUtil: ProfileUtil,
    config: Config,
    private val activePlugin: ActivePlugin,
    private val iobCobCalculator: IobCobCalculator,
    private val hardLimits: HardLimits,
    private val preferences: Preferences,
    private val pkPdLearnedState: PkPdLearnedState,
    private val sp: KeyValueStore,
    protected val dateUtil: DateUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val persistenceLayer: PersistenceLayer,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val glucoseStatusCalculatorAimi: GlucoseStatusCalculatorAimi,
    private val tddCalculator: TddCalculator,
    private val bgQualityCheck: BgQualityCheck,
    private val uiInteraction: UiInteraction,
    private val determineBasalaimiSMB2: DetermineBasalaimiSMB2,
    private val profiler: Profiler,
    private val apsResultProvider: () -> APSResult,
    private val unifiedReactivityLearner: UnifiedReactivityLearner, // ?? Brain Injection
    private val stepsManager: AimiStepsLifecycle, // ?? Steps Manager MTR
    private val physioManager: AimiPhysioLifecycle, // ?? Physiological Manager MTR
    // ?? Physiological Decision Adapter (The Safety Gate)
    private val physioAdapter: AIMIInsulinDecisionAdapterMTR,
    private val auditorOrchestrator: AuditorOrchestrator, // ?? AI Auditor MTR
    // The two halves of the auditor notification: the state to watch, and the thing that tells the
    // user. See [auditorNotifyJob].
    private val auditorStatusStateHolder: AuditorStatusStateHolder,
    private val auditorNotificationManager: AimiAuditorNotifier,
    private val contextManager: ContextManager, // ?? Context Manager
    private val healthContextRepository: HealthContextRepository,
    private val physioContextStore: AIMIPhysioContextStoreMTR, // holds the daily physio narrative shown on the Context screen
    // The settings entries that only the platform can build. Android also builds the cloud backup
    // manager through this port, see `AndroidAimiPlatformPreferenceItems`.
    private val platformItems: AimiPlatformPreferenceItems,
    // The settings actions that only the platform host can do, such as opening the profile screen
    // from the Essentials targets.
    private val platformActions: AimiPlatformActions,
    // Not nullable, and no default value, on purpose. This was written as
    // `AimiTickCaptureHook? = null` first, on the idea that Metro would inject the binding where a
    // platform has one and leave null where none does. It does not: it took the default even on
    // Android, where `AndroidAimiTickCaptureHook` is bound, so the parity recorder stopped running
    // without any error. A required parameter makes the compiler check it instead. A platform that
    // has no recorder keeps the whole plugin out of its graph rather than passing a silent null -
    // see the `excludes` on `DesktopAppGraph` and `IosAppGraph`.
    private val tickCaptureHook: AimiTickCaptureHook,
    private val aimiMlTrainingScheduler: AimiTrainingScheduler,
    private val storageHelper: AimiStorageStatusSource,
    private val storage: AimiStorage,
    private val keyValueCache: AimiKeyValueCache,
    private val geminiModelResolver: GeminiModelResolver,
    private val behaviorProfileSource: AimiBehaviorProfileSource,
    private val ch: ConcentrationHelper,
    private val trajectoryHistoryProvider: TrajectoryHistoryProvider,
    private val trajectoryGuard: TrajectoryGuard,
    private val dynIsfTrajectoryTuning: DynIsfTrajectoryTuning,
    private val tpoOrchestrator: TpoOrchestrator,
    private val fabricPrivacy: FabricPrivacy,
    private val tirCalculator: TirCalculator,
    private val importExportPrefs: ImportExportPrefs,
    private val exportPasswordDataStore: ExportPasswordDataStore,
    private val aiCoachingService: AiCoachingService,
    private val sharing: AimiSharing,
    private val aimiHttp: AimiHttp,
    // AIMI ML plugin (spec 6). Always bound: when the ML plugin is off, it answers null and the dose is
    // exactly the AIMI dose. Required, like tickCaptureHook, so the compiler checks the binding.
    private val mlSmbAdjuster: MlSmbAdjuster,
    // The report for the doctor: builds the days of a period, with a cache. Only read by its screen.
    private val reportRepository: ReportRepository,
    // Writes the PDF of the report. Bound on every platform; where it cannot write one it says so and the screen
    // shows no export button.
    private val reportPdfExporter: ReportPdfExporter,
    // Sends one physiology summary a day to Nightscout when its switch is on (off by default).
    private val dailyPhysioPublisher: DailyPhysioPublisher,
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.APS)
        .composeContent { plugin ->
            OpenAPSComposeContent(
                apsPlugin = plugin as APS,
                rxBus = rxBus,
                rh = rh,
                dateUtil = dateUtil
            )
        }
        .icon(IcPluginOpenAPS)
        .pluginName(ApsStrings.openapsaimi)
        .preferencesVisibleInSimpleMode(false)
        // Upstream dropped `specialShowInListCondition()`, so its test moves in here. This is the
        // two old gates joined: the build has to be an APS build, and the pump has to take a temp
        // basal. The lambda runs when the list is built, so it reads the pump of the moment.
        .showInList({ config.APS && activePlugin.activePump.pumpDescription.isTempBasalCapable })
        // Was `specialEnableCondition()`, which upstream replaced with enforcements. Same rule: a
        // pump that cannot take a temp basal cannot run AIMI, so the plugin is forced off.
        // The old code answered "capable" when the read threw, because the pump may not be up yet
        // during start up, and this is asked on a hot path that must not throw. `getOrDefault(true)`
        // keeps exactly that: on an error the rule does not apply and the user's choice stands.
        .enforce(EnforcedState.Disabled) {
            !runCatching { activePlugin.activePump.pumpDescription.isTempBasalCapable }.getOrDefault(true)
        }
        .description(ApsStrings.description_openapsaimi)
        .setDefault(),
    aapsLogger, rh, notificationManager
), APS, PluginConstraints {

    /** Background work for plugin startup (avoids blocking the thread that calls [onStart]). */
    private val aimiPluginIoScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)

    /**
     * One-time migration after the classic (V1/V2) Autodrive engine was removed in favour of V3.
     * A user who had classic enabled but V3 disabled would otherwise silently lose all autodrive.
     * If the legacy key was stored and was on while V3 is off, enable V3 to preserve that intent,
     * then drop the legacy key so this never re-runs (and a later manual V3-off is respected).
     */
    private fun migrateClassicAutodriveToV3() {
        val legacyClassicKey = "key_use_Aimi_autoDrive"
        if (!sp.contains(legacyClassicKey)) return
        if (sp.getBoolean(legacyClassicKey, true) && !preferences.get(BooleanKey.OApsAIMIautoDriveActive)) {
            preferences.put(BooleanKey.OApsAIMIautoDriveActive, true)
            aapsLogger.info(LTag.APS, "Autodrive V1?V3 migration: enabled V3 (classic was on, V3 was off)")
        }
        sp.remove(legacyClassicKey)
    }

    override suspend fun onStart() {
        super.onStart()
        AimiGlassDashboardSnapshotFeed.configureContextScreenAvailable(
            platformItems.item(AimiPlatformPreferenceSlot.CONTEXT) != null,
        )
        AimiGlassDashboardSnapshotFeed.configureActiveContextProvider {
            val aimiActive = activePlugin.activeAPS === this
            ActiveContextSummary.summarize(
                intents = contextManager.getAllIntents().values,
                moduleOn = contextManager.isEnabled(),
                aimiActive = aimiActive,
                lastTickMs = if (aimiActive) lastAPSResult?.date else null,
                nowMs = dateUtil.now(),
            )
        }
        AimiGlassDashboardSnapshotFeed.configurePregnancyProvider {
            aimiPregnancyDashboard(
                preferences = preferences,
                aimiActive = activePlugin.activeAPS === this,
                today = Instant.fromEpochMilliseconds(dateUtil.now()).toLocalDateTime(SystemTimeZone.current()).date,
            )
        }
        AimiGlassDashboardSnapshotFeed.configureKeyFactorsProvider {
            val result = activePlugin.activeAPS?.lastAPSResult
            val profile = result?.oapsProfileAimi
            AimiGlassDashboardData.KeyFactors(
                targetBgMgdl = result?.targetBG?.takeIf { it.isFinite() },
                maxIobUnits = profile?.max_iob?.takeIf { it.isFinite() },
                maxSmbUnits = preferences.get(DoubleKey.OApsAIMIMaxSMB).takeIf { it.isFinite() },
                isfMgdlPerUnit = result?.variableSens?.takeIf { it.isFinite() },
                stableBgMinutes = glucoseStatusCalculatorAimi
                    .getAimiFeatures(allowOldData = true)
                    ?.stable5pctMinutes
                    ?.takeIf { it.isFinite() },
            )
        }
        AimiGlassDashboardSnapshotFeed.configureSafetyMetricsProvider {
            val tdd = tddCalculator.averageTDD(tddCalculator.calculate(7L, allowMissingDays = true))
                ?.data
                ?.totalAmount
                ?.takeIf { it.isFinite() }
                ?.div(24.0)
            val lowTirHour = tirCalculator.averageTIR(tirCalculator.calculateHour(70.0, 180.0))
                .takeIf { it.count > 0 }
                ?.belowPct()
                ?.takeIf { it.isFinite() }
            val lowTirToday = tirCalculator.averageTIR(tirCalculator.calculateDaily(70.0, 180.0))
                .takeIf { it.count > 0 }
                ?.belowPct()
                ?.takeIf { it.isFinite() }
            val now = dateUtil.now()
            val stepsLast5Minutes = persistenceLayer.getLastStepsCountFromTimeToTime(
                now - 24L * 60L * 60L * 1000L,
                now,
            )?.steps5min
            // Display only. The repository keeps its own short cache, as on dev_OAPSAIMI.
            val dayStart = dateUtil.beginOfDay(now)
            val stepsToday = healthContextRepository.getHcRepo()
                .fetchTodayStepsTotalAggregated(dayStart, now)
                ?.let { AimiGlassDashboardData.StepsToday(dayStartMs = dayStart, steps = it) }
            AimiGlassDashboardData.Safety(
                tdd7DaysPerHour = tdd,
                lowTirLastHourPercent = lowTirHour,
                lowTirTodayPercent = lowTirToday,
                stepsLast5Minutes = stepsLast5Minutes,
                stepsToday = stepsToday,
            )
        }
        // Fresh cross-tick hysteresis for a new plugin lifetime (not per APS tick).
        EndogenousPhaseHysteresis.reset()
        InsulinSlopePreserveHysteresis.reset()
        migrateClassicAutodriveToV3()
        ClaudeModelResolver.bind(preferences)
        preferences.registerPreferences(AimiLongKey.entries)
        preferences.registerPreferences(AimiStringKey.entries)

        // Diagnostic (2026-07-22): trace the simplified PK/PD "tail power" slider key to pin the
        // reported startup reset. The startup snapshot answers "did the value survive the restart?";
        // each runtime change is fingerprinted by its landing value (the old Stability ladder
        // 0.76/0.81/0.86, removed in step S2; migrate / applyLevel-centre 0.85; raw key default 0.5). Marker: PKPD_TAIL_TRACE.
        logTailDampingSnapshot("startup")
        // One-shot startup migration: a legacy tail floor (0.55 or lower) is stored as the 0.85 the
        // loop already reads for it, so screens and the Advisor see the value in use. It used to
        // run when the old Control Center opened; a screen must not write when it opens. No dosing
        // change: every dosing reader goes through PkpdSmbTailDamping.effectiveStoredValue. After
        // the first run the stored value is above the cutoff, so this does nothing again.
        if (PkpdSmbTailDamping.migrateLegacyStoredPreference(preferences)) {
            aapsLogger.info(LTag.APS, "PKPD_TAIL_TRACE legacy tail floor stored as ${PkpdSmbTailDamping.DAMPING_NEUTRAL}")
        }
        // One-shot (step T2): a meal factor the old TPO wrote on the 1.0 scale (below 2, for example
        // 1.15) goes back to its default. Also done by the Android start-up migration; this one sets
        // the done flag and covers iOS. Changes dosing only for such a user (default meal SMB back).
        AimiMealFactorScaleRepair.repairOnce(preferences).forEach {
            aapsLogger.info(LTag.APS, "AIMI meal factor repaired (old TPO scale): $it")
        }
        // One-shot (step S3): the stored values of the deleted AIMI settings go, four of which could
        // hold an API key. Also done by the Android start-up migration; this one covers iOS, which
        // runs the preference migrations only on an import. Only the names are logged, never a value.
        AimiRetiredSettings.removeStored(
            contains = sp::contains,
            read = { name -> sp.getAll()[name] },
            putString = sp::putString,
            remove = sp::remove,
        ).takeIf { it.isNotEmpty() }?.let {
            aapsLogger.info(LTag.APS, "AIMI deleted settings removed: $it")
        }
        tailDampingTraceJob?.cancel()
        tailDampingTraceJob = rxBus.toFlow(EventPreferenceChange::class)
            .onEach { event ->
                if (event.isChanged(DoubleKey.OApsAIMISmbTailDamping.key)) logTailDampingSnapshot("change")
            }
            .catch { t -> aapsLogger.error(LTag.APS, "PKPD_TAIL_TRACE subscription error", t) }
            .launchIn(aimiPluginIoScope)
        // A pain flare starts when it is switched on, so switching it off and on again starts a new
        // one (step S3b). Watches the setting itself, not a loop run. See EndometriosisFlareSwitchWatcher.
        endoFlareStartJob?.cancel()
        endoFlareStartJob = EndometriosisFlareSwitchWatcher
            .storeStarts(preferences.observe(BooleanKey.AimiEndometriosisPainFlare), preferences)
            .catch { t -> aapsLogger.error(LTag.APS, "AIMI pain flare start watcher error", t) }
            .launchIn(aimiPluginIoScope)
        // See [auditorNotifyJob]. showInsightAvailable decides for itself whether this state is
        // worth a notification and never posts the same verdict twice, so collecting every state
        // is right - the rule about when to tell the user stays in one place.
        // runCatching inside onEach, not only catch: a failed notification must not end the
        // collection, or the next verdict would go unannounced too.
        startRetentionSwitchWatcher()
        auditorNotifyJob?.cancel()
        dailyPhysioJob?.cancel()
        dailyPhysioJob = aimiPluginIoScope.launch {
            // Leave Nightscout a moment to connect after a start.
            delay(DailyPhysioPublisher.FIRST_RUN_DELAY_MS)
            while (isActive) {
                try {
                    dailyPhysioPublisher.runOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    aapsLogger.error(LTag.APS, "Daily physio run failed", e)
                }
                delay(DailyPhysioPublisher.RUN_EVERY_MS)
            }
        }
        auditorNotifyJob = auditorStatusStateHolder.uiState
            .onEach { state ->
                runCatching { auditorNotificationManager.showInsightAvailable(state) }
                    .onFailure { t -> aapsLogger.error(LTag.APS, "AIMI auditor notification failed", t) }
            }
            .catch { t -> aapsLogger.error(LTag.APS, "AIMI auditor notification subscription error", t) }
            .launchIn(aimiPluginIoScope)
        // Read the therapy notes once at plugin start, so that the basal limit does not see
        // "no notes" before the first tick. See [basalLimitModeNow].
        aimiPluginIoScope.launch {
            runCatching { therapyNotesReader.read(aimiWallClockMs()) }
                .onFailure { t -> aapsLogger.error(LTag.APS, "Failed to read the therapy notes at plugin start", t) }
        }

        // ?? Start AIMI Steps Manager (Health Connect + Phone Sensor sync)
        try {
            stepsManager.start()
            aapsLogger.info(LTag.APS, "? AIMI Steps Manager started successfully")
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "? Failed to start AIMI Steps Manager", e)
        }
        
        // ?? Start AIMI Physiological Manager
        try {
            physioManager.start()
            aapsLogger.info(LTag.APS, "? AIMI Physiological Manager started successfully")
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "? Failed to start AIMI Physiological Manager", e)
        }

        physioPreferenceJob?.cancel()
        physioPreferenceJob = rxBus.toFlow(EventPreferenceChange::class)
            .onEach { event ->
                if (!event.isChanged(BooleanKey.AimiPhysioAssistantEnable.key)) return@onEach
                try {
                    if (preferences.get(BooleanKey.AimiPhysioAssistantEnable)) {
                        physioManager.start()
                    } else {
                        physioManager.stop()
                    }
                } catch (e: Exception) {
                    aapsLogger.error(LTag.APS, "Physio preference toggle handling failed", e)
                }
            }
            .catch { t -> aapsLogger.error(LTag.APS, "Physio preference Rx error", t) }
            .launchIn(aimiPluginIoScope)
        
        // ?? Basal / T3C ML trainer (6h); Autodrive attention stays on 24h schedule in AutodriveNeuralTrainer
        try {
            aimiMlTrainingScheduler.schedule()
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "? Failed to schedule AIMI basal/T3C ML trainer", e)
        }
        
        // There was a `AimiUamHandler.clearCache(rh)` call here. That function has never existed on
        // AimiUamHandler, in any commit, so the line never ran - the Android build was red and hid
        // it. Nothing is lost by dropping it: the handler keeps no cache to clear, the detector
        // pushes a fresh runtime confidence every tick, and the supplier is re-installed just below.
        // The UAM model needs no start step: it is a pure function (UamPurePredictor), the same on
        // every platform, and `invoke` passes it to each tick. No model file is installed or read.
        AimiUamHandler.installConfidenceSupplier {
            // retourne null si tu veux "laisser la main" au runtime
            preferences.get(DoubleKey.AimiUamConfidence)
        }
        aimiPluginIoScope.launch {
            try {
                var count = 0
                val apsResults =
                    persistenceLayer.getApsResults(dateUtil.now() - T.days(1).msecs(), dateUtil.now())
                apsResults.forEach {
                    val glucose = it.glucoseStatus?.glucose ?: return@forEach
                    val variableSens = it.variableSens ?: return@forEach
                    // These history rows carry the late DetermineBasal value, so they already hold
                    // the physiological factor. They are loaded so `getIsfMgdl` has a value right
                    // after a restart; the first refresh of the tick writes a freshly computed value
                    // on top of them, and that is what `newest()` then serves.
                    dynIsfCache.put(atMs = it.date, isfMgdl = variableSens, glucoseMgdl = glucose)
                    count++
                }
                aapsLogger.debug(LTag.APS, "Loaded $count variable sensitivity values from database")
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Dyn ISF cache warm-up failed", e)
            }
        }

        // ?? Pre-load ML model into memory for O(1) SMB inference on hot path
        try {
            val (status, path, error) = storageHelper.getStorageStatus()
            PkPdCsvLogger.configureStorage(storage, aapsLogger)
            val aimiDirectory = storage.directory()
            AimiGlassDashboardSnapshotFeed.configureTrainingStorage(storage, aimiDirectory)
            AimiSmbTrainer.loadModel(storage, aimiDirectory)
            aapsLogger.info(LTag.APS, "AIMI storage status=$status path=${path ?: "n/a"} error=${error ?: "none"}")
            aapsLogger.info(LTag.APS, "? AimiSmbTrainer: model load requested (async)")
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "? AimiSmbTrainer: failed to request model load", e)
        }
    }
    override fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatus? =
        glucoseStatusCalculatorAimi.getGlucoseStatusData(allowOldData)
    /** Diagnostic snapshot of the simplified PK/PD tail-power slider key ([phase] = startup|change). */
    private fun logTailDampingSnapshot(phase: String) {
        val raw = preferences.get(DoubleKey.OApsAIMISmbTailDamping)
        aapsLogger.info(
            LTag.APS,
            "PKPD_TAIL_TRACE $phase raw=$raw effective=${PkpdSmbTailDamping.effectiveStoredValue(raw)} " +
                "uiLevel=${PkpdTailPrudence.readUiLevel(preferences)}",
        )
    }

    override suspend fun onStop() {
        super.onStop()

        physioPreferenceJob?.cancel()
        physioPreferenceJob = null
        tailDampingTraceJob?.cancel()
        tailDampingTraceJob = null
        endoFlareStartJob?.cancel()
        endoFlareStartJob = null
        auditorNotifyJob?.cancel()
        auditorNotifyJob = null
        dailyPhysioJob?.cancel()
        dailyPhysioJob = null
        retentionRunNowJob?.cancel()
        retentionRunNowJob = null

        // ?? Stop AIMI Steps Manager
        try {
            stepsManager.stop()
            aapsLogger.info(LTag.APS, "?? AIMI Steps Manager stopped")
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "Error stopping AIMI Steps Manager", e)
        }
        
        // ?? Stop AIMI Physiological Manager
        try {
            physioManager.stop()
            aapsLogger.info(LTag.APS, "?? AIMI Physiological Manager stopped")
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "Error stopping AIMI Physiological Manager", e)
        }

        try {
            aimiMlTrainingScheduler.cancel()
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "Error stopping AIMI basal/T3C ML trainer", e)
        }

        // A `AimiUamHandler.close(rh)` call sat here. Like the `clearCache` call in onStart, that
        // function has never existed on AimiUamHandler, so it never ran. The handler holds no
        // resource to close - two volatile fields, nothing more.
    }
    // last values
    override var lastAPSRun: Long = 0
    override val algorithm = APSResult.Algorithm.AIMI
    override var lastAPSResult: APSResult? = null
    override fun usingDynamicIsf(): Boolean = preferences.get(BooleanKey.ApsUseDynamicSensitivity)
    override fun offersDynamicSensitivity(): Boolean = true
    private val pkpdIntegration = PkPdIntegration(preferences, pkPdLearnedState, behaviorProfileSource)

    /** Last unannounced meal AIMI detected, for the meal signal of the ML plugin only (spec 7 section 5). */
    private val mlUamMemory = AimiMlUamMemory()

    /** Records what each tick read, for a later replay. Does nothing while the parity capture preference is off. */
    private val replayRecorder = AimiReplayRecorder(seams = { determineBasalaimiSMB2.replaySeams() })

    /**
     * The report journal: bolus intent, meal mode starts, technical problems. The tick gives its
     * lines back as records, and [tickEffectApplier] hands them over here. It is made at the first
     * record, with the time of that tick as its start: its `installed` lines and the session of its
     * health counts carry that time.
     */
    @Volatile
    private var reportJournal: ReportJournal? = null

    /** The time of the tick whose effects are being applied. Only for the start time of [reportJournal]. */
    @Volatile
    private var effectsTickTimeMs: Long = 0L

    /**
     * Applies the effects each tick gives back, see `AimiShellEffectHandlers`. The records of the
     * report journal go to [reportJournal]. An effect that cannot be applied is logged and the
     * others go on.
     */
    private val tickEffectApplier = AimiTickEffectApplier(
        handlers = determineBasalaimiSMB2.shellEffectHandlers(
            reportRecord = { record ->
                val journal = reportJournal ?: ReportJournal(storage, startedAtMs = effectsTickTimeMs).also { reportJournal = it }
                journal.record(record.stream, record.payload)
            },
        ),
        onFailure = { effect, failure -> aapsLogger.error(LTag.APS, "AIMI: the effect ${effect.encode()} of the tick could not be applied", failure) },
    )

    /**
     * Reads the therapy notes for the tick, before the tick, and keeps the last good read for
     * [basalLimitModeNow]. The tick itself does not read the notes.
     */
    private val therapyNotesReader = AimiTherapyNotesReader { persistenceLayer }
    private var lastPkpdScale: Double = 1.0
    // Dans votre classe principale (ou plugin), vous pouvez d?clarer :
    private val kalmanISFCalculator = KalmanISFCalculator(tddCalculator, preferences, aapsLogger)
    // Fusion lente (TDD/profile) + rate-limit de blend
    private val isfBlender = IsfBlender()
    // top-level (? c?t? de isfBlender / pkpdIntegration)
    private val isfAdjEngine = IsfAdjustmentEngine()

    /** R?agit au switch Physio sans red?marrer l?app (planifie / annule WorkManager). */
    private var physioPreferenceJob: Job? = null

    /** Diagnostic: rx subscription tracing writes to `OApsAIMISmbTailDamping` (PKPD_TAIL_TRACE). */
    private var tailDampingTraceJob: Job? = null
    private var endoFlareStartJob: Job? = null

    /**
     * Raises the auditor notification when a new verdict arrives.
     *
     * On `master` the XML `OverviewFragment` and `DashboardFragment` each observed the auditor
     * state and called `AuditorNotificationManager.showInsightAvailable` themselves. The Compose
     * migration replaced those observers with the Overview chip, which only draws a badge, so the
     * notification stopped firing. This job is where that call went.
     *
     * It hangs off the plugin and not off a screen on purpose. The old observers were bound to
     * `viewLifecycleOwner`, so a verdict that landed while the user was on another screen was
     * never announced. The auditor belongs to AIMI, so the notification should live exactly as
     * long as AIMI runs.
     */
    private var auditorNotifyJob: Job? = null
    private var dailyPhysioJob: Job? = null

    /** The hand crank of [BooleanKey.OApsAIMIRetentionRunNow]; see [startRetentionSwitchWatcher]. */
    private var retentionRunNowJob: Job? = null

    /**
     * Watches the "tidy up now" switch and runs one retention pass when it goes on.
     *
     * The daily pass is scheduled by the platform. On iOS that is a `BGProcessingTask`, which the
     * system may simply never run: on the device this was written for, no pass had ever run and the
     * decision journal had reached 511 MB with no archive beside it. This gives the person a way to
     * start one.
     *
     * The switch is turned off again as soon as the pass is picked up, not when it finishes, so a
     * pass that is interrupted - a kill, a restart - does not come back and run again on the next
     * start. The work itself is safe to repeat; a surprise repeat on a large file is not what the
     * person asked for.
     *
     * Runs on [aimiPluginIoScope], never on the dosing thread: a first pass over a large journal
     * reads and rewrites the whole file and can take minutes.
     */
    private fun startRetentionSwitchWatcher() {
        retentionRunNowJob?.cancel()
        retentionRunNowJob = preferences.observe(BooleanKey.OApsAIMIRetentionRunNow)
            .filter { on -> on }
            .onEach {
                preferences.put(BooleanKey.OApsAIMIRetentionRunNow, false)
                aapsLogger.info(LTag.APS, "retention: manual pass asked for")
                val changed = runCatching {
                    aimiRunRetentionPassNow(
                        storage = storage,
                        log = { message -> aapsLogger.info(LTag.APS, message) },
                        warn = { message -> aapsLogger.warn(LTag.APS, message) },
                    )
                }.onFailure { t -> aapsLogger.error(LTag.APS, "retention: manual pass failed", t) }.getOrNull()
                if (changed != null) aapsLogger.info(LTag.APS, "retention: manual pass finished, $changed file(s) changed")
            }
            .catch { t -> aapsLogger.error(LTag.APS, "retention: switch watcher error", t) }
            .launchIn(aimiPluginIoScope)
    }

    /**
     * Instant the current unbroken stress signature started, or null when there is none.
     *
     * Held here because [StressIsfFloor] is pure and keeps no state. Null at start-up, which is what
     * makes a restart break the hold time, and null again on every break of the signature.
     */
    private var stressIsfSignatureSinceMs: Long? = null

    /** Instant of the previous stress evaluation, so a gap longer than 10 min breaks continuity. */
    private var stressIsfLastEvalMs: Long? = null

    /** Verdict of the previous stress evaluation, so only an active floor may use its grace time. */
    private var stressIsfWasActive: Boolean = false

    /** Instant the signature stopped holding while the floor was still on, or null when it holds. */
    private var stressIsfBreakStartedMs: Long? = null

    // ?tat EMA persistant (cl? Prefs ? cr?er si tu veux le garder entre runs)
    private var tddEma: Double? = null
    private val TDD_EMA_ALPHA = 0.2 // ou pref
    @Volatile private var cachedCannulaSiteAgeDays: Float = 0f
    private val cannulaSiteRefreshInFlight = AtomicBoolean(false)


    // Recr?e les bornes de la fusion ISF depuis les pr?f?rences (m?mes cl?s que PkPdIntegration)
    private fun isfFusion(): IsfFusion {
        val bounds = IsfFusionBounds(
            minFactor = preferences.get(DoubleKey.OApsAIMIIsfFusionMinFactor),
            maxFactor = preferences.get(DoubleKey.OApsAIMIIsfFusionMaxFactor),
            maxChangePer5Min = preferences.get(DoubleKey.OApsAIMIIsfFusionMaxChangePerTick)
        )
        return IsfFusion(bounds)
    }

    /**
     * Age of current infusion site in days (0 if no cannula change in the look-back window).
     * Same window as main AIMI loop site logic (7 days of therapy events).
     */
    private fun computeCannulaSiteAgeDays(): Float {
        refreshCannulaSiteAgeAsync()
        return cachedCannulaSiteAgeDays
    }

    private fun refreshCannulaSiteAgeAsync() {
        if (!cannulaSiteRefreshInFlight.compareAndSet(false, true)) return
        aimiPluginIoScope.launch {
            try {
                val fromTime = aimiWallClockMs() - (7).days.inWholeMilliseconds
                val siteChanges = persistenceLayer.getTherapyEventDataFromTime(fromTime, TE.Type.CANNULA_CHANGE, true)
                cachedCannulaSiteAgeDays = if (siteChanges.isNotEmpty()) {
                    val latestChangeTimestamp = siteChanges.last().timestamp
                    ((aimiWallClockMs() - latestChangeTimestamp).toFloat() / (1000f * 60f * 60f * 24f))
                } else {
                    0f
                }
            } catch (_: Exception) {
                cachedCannulaSiteAgeDays = 0f
            } finally {
                cannulaSiteRefreshInFlight.store(false)
            }
        }
    }

    /**
     * Rebuild the forward insulin-activity array using the LEARNED PK/PD kinetics (adaptive DIA/peak) instead
     * of the fixed insulin profile, so the AIMI prediction curves (eventual / minPred / pkpd graph) reflect how
     * this patient's insulin actually acts. Reuses the production [IobCobCalculator.calculateIobArrayInDia] with
     * a profile whose [ICfg] carries the learned kinetics ? no parallel IOB math, same treatment iteration.
     *
     * Always on since step P3 (it was the key `OApsAIMIPkpdPredictionKinetics`, default on).
     * Fail-safe: returns null (? caller falls back to the static-profile array) when the learner
     * exposes no valid DIA/peak, the exponential model would be numerically invalid (peak must stay < DIA/2), or
     * anything throws. Only the prediction curves consume this array; SMB IOB accounting is untouched.
     */
    private suspend fun buildLearnedKineticsIobArray(
        effectiveProfile: EffectiveProfile,
        learnedDiaHrs: Double?,
        learnedPeakMin: Double?,
    ): Array<IobTotal>? {
        // The learner clamps DIA and peak independently, so a high-peak / short-DIA combo can break the
        // exponential model (peak must stay below DIA/2); fromLearned then returns null and we fall back.
        val kinetics = LearnedPredictionKinetics.fromLearned(learnedDiaHrs, learnedPeakMin) ?: return null
        val diaHrs = kinetics.insulinEndTimeMs / 3_600_000.0
        val peakMin = kinetics.insulinPeakTimeMs / 60_000.0
        return try {
            val learnedICfg: ICfg = effectiveProfile.iCfg.copy(
                insulinEndTime = kinetics.insulinEndTimeMs,
                insulinPeakTime = kinetics.insulinPeakTimeMs,
            )
            val learnedProfile = object : EffectiveProfile by effectiveProfile { override val iCfg: ICfg = learnedICfg }
            iobCobCalculator.calculateIobArrayInDia(learnedProfile).also {
                aapsLogger.debug(LTag.APS, "PK/PD prediction kinetics: curves on learned DIA=${aimiFmt1(diaHrs)}h peak=${peakMin.toInt()}m")
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "PK/PD learned-kinetics prediction array failed; using profile kinetics", e)
            null
        }
    }

    private fun mapInsulinActivityStageToHistoryStage(stage: InsulinActivityStage): ActivityStage =
        when (stage) {
            InsulinActivityStage.PRE_ONSET, InsulinActivityStage.RISING -> ActivityStage.RISING
            InsulinActivityStage.PEAK -> ActivityStage.PEAK
            InsulinActivityStage.TAIL, InsulinActivityStage.EXHAUSTED -> ActivityStage.TAIL
        }

    /**
     * Trajectory geometry ? small bounded peak nudge for [TapPeakGovernor] (TAP-G Phase D, same APS tick).
     */
    private suspend fun computeTrajectoryPeakNudgeForGovernor(
        nowMsForPkpd: Long,
        profile: EffectiveProfile,
        glucoseStatus: GlucoseStatus,
        pkpdRuntimeForActivity: PkPdRuntime?,
        mealCobForPkpd: Double,
        pkpdWindowSinceDoseMinForPkpd: Int,
        currentBasalUph: Double,
        targetBgMgdl: Double,
    ): Double {
        if (!preferences.get(BooleanKey.OApsAIMITrajectoryGuardEnabled)) return 0.0
        if (!preferences.get(BooleanKey.OApsAIMIPeakGovernorEnabled)) return 0.0
        return try {
            val stage = pkpdRuntimeForActivity?.activity?.stage?.let(::mapInsulinActivityStageToHistoryStage)
                ?: ActivityStage.PEAK
            val activityNow = pkpdRuntimeForActivity?.activity?.relativeActivity ?: 0.0
            val iobNow = iobCobCalculator.calculateFromTreatmentsAndTemps(nowMsForPkpd, profile).iob
            val accel = glucoseStatus.delta - glucoseStatus.shortAvgDelta
            val history = trajectoryHistoryProvider.buildHistory(
                nowMillis = nowMsForPkpd,
                historyMinutes = 90,
                currentBg = glucoseStatus.glucose,
                currentDelta = glucoseStatus.delta,
                currentAccel = accel,
                insulinActivityNow = activityNow,
                iobNow = iobNow,
                pkpdStage = stage,
                timeSinceLastBolus = pkpdWindowSinceDoseMinForPkpd,
                cobNow = mealCobForPkpd,
                effectiveProfile = profile,
                historicalInsulinPeakMinutes = profile.iCfg.peak.coerceAtLeast(35),
            )
            val orbit = StableOrbit.fromProfile(
                targetBg = targetBgMgdl,
                basalRate = currentBasalUph.coerceAtLeast(0.05),
            )
            val analysis = trajectoryGuard.analyzeTrajectory(history, orbit) ?: return 0.0
            val geometryNudge = TrajectoryPeakBias.minutesNudge(
                analysis = analysis,
                lastBolusAgeMinutes = pkpdWindowSinceDoseMinForPkpd,
                cobGrams = mealCobForPkpd,
            )
            val mismatchNudge = if (geometryNudge == 0.0) {
                TrajectoryPeakMismatchScorer.minutesNudgeFromHistoryOrZero(
                    history = history,
                    insulinPeakMinutes = profile.iCfg.peak.coerceAtLeast(35),
                    lastBolusAgeMinutes = pkpdWindowSinceDoseMinForPkpd,
                    cobGrams = mealCobForPkpd,
                )
            } else {
                0.0
            }
            geometryNudge + mismatchNudge
        } catch (_: Exception) {
            0.0
        }
    }

    /**
     * Reads the newest cache entry and records **which source was used** in [IsfSourceTelemetry].
     *
     * Diagnostic only — it does not change which value is returned. [DynIsfCache] is keyed on time
     * alone, so `newest()` is really the most recent sample, and the sample carries its own write
     * time, so the age reported here is exact.
     *
     * A stale value is still returned. It is reported as stale, never turned into `null`: a `null`
     * makes the caller fall back to the static profile ISF, which is usually lower and would command
     * **more** insulin. See `docs/adr/0003-dynisf-cache-read-path.md`.
     */
    private fun readNewestDynIsfAndRecordSource(now: Long): Double? {
        val sample = dynIsfCache.newest()
        if (sample == null) {
            IsfSourceTelemetry.record(IsfSourceTelemetry.SOURCE_PROFILE_FALLBACK, null, null)
            return null
        }
        val ageMs = (now - sample.atMs).coerceAtLeast(0L)
        val source =
            if (ageMs > IsfSourceTelemetry.STALE_AFTER_MS) IsfSourceTelemetry.SOURCE_DYNAMIC_STALE
            else IsfSourceTelemetry.SOURCE_DYNAMIC_FRESH
        IsfSourceTelemetry.record(
            source,
            sample.isfMgdl,
            ageMs,
            cacheKey = sample.atMs,
            cacheGlucoseMgdl = sample.glucoseMgdl?.toLong(),
        )
        return sample.isfMgdl
    }

    override fun getIsfMgdl(profile: Profile, caller: String): Double? {
        val start = dateUtil.now()
        val multiplier = (profile as? ProfileSealed.EPS)?.value?.originalPercentage?.div(100.0)
            ?: run {
                IsfSourceTelemetry.record(IsfSourceTelemetry.SOURCE_NO_EPS, null, null)
                return null
            }

        if (aimiIsMainThread()) {
            // Keep UI path non-blocking; use latest cache and refresh in background.
            val cached = readNewestDynIsfAndRecordSource(start)
            if (dynIsfRefreshDue(start)) {
                aimiPluginIoScope.launch { runCatching { calculateVariableIsf(start, useDbShortcut = false) } }
            }
            return cached?.let { it * multiplier }
        }

        val cached = readNewestDynIsfAndRecordSource(start)
        if (dynIsfRefreshDue(start)) {
            aimiPluginIoScope.launch { runCatching { calculateVariableIsf(start, useDbShortcut = false) } }
        }
        profiler.log(
            LTag.APS,
            "getIsfMgdl() CACHE $cached src=${IsfSourceTelemetry.lastSource} " +
                "age=${IsfSourceTelemetry.lastAgeMs} ${dateUtil.dateAndTimeAndSecondsString(start)} $caller",
            start
        )
        return cached?.let { it * multiplier }
    }

    // The ISF for carbs (COB, bolus wizard, overview) no longer comes from the APS plugin: since
    // upstream #5404 every phone works it out with `IsfForCarbs` from the stored loop results, where
    // AIMI writes its variable sensitivity (`rT.variable_sens`). That gives the same value on the
    // master and on its clients. This cache only serves `getIsfMgdl` now.
    private val dynIsfCache = DynIsfCache()

    /** Time of the last background refresh that was started, used by [dynIsfRefreshDue]. */
    private val dynIsfRefreshGate = AtomicLong(0L)

    /** Shortest gap between two background dynamic ISF refreshes. Field, not a companion: this class is Metro-injected. */
    private val dynIsfRefreshMinIntervalMs = 60_000L

    /**
     * True at most once per [dynIsfRefreshMinIntervalMs], for the caller that wins the race.
     *
     * `getIsfMgdl` is called many times per tick, and every call used to start a full recomputation
     * on the background scope. Now that the refresh no longer takes the database short cut it is a
     * real computation, so it is started once per minute at most.
     */
    private fun dynIsfRefreshDue(nowMs: Long): Boolean {
        val last = dynIsfRefreshGate.load()
        if (nowMs - last < dynIsfRefreshMinIntervalMs) return false
        return dynIsfRefreshGate.compareAndSet(last, nowMs)
    }

    // Exemple de fonction pour pr?dire le delta futur ? partir d'un historique r?cent
    private fun predictedDelta(deltaHistory: List<Double>): Double {
        if (deltaHistory.isEmpty()) return 0.0
        // Par exemple, on peut utiliser une moyenne pond?r?e avec des poids croissants pour donner plus d'importance aux valeurs r?centes
        val weights = (1..deltaHistory.size).map { it.toDouble() }
        val weightedSum = deltaHistory.zip(weights).sumOf { it.first * it.second }
        return weightedSum / weights.sum()
    }
    private fun estimateKalmanTrustFromDelta(delta: Double?): Double {
        val d = kotlin.math.abs(delta ?: 0.0)
        // 0..10 mg/dL/5min -> 0.1..0.9
        return (d / 10.0).coerceIn(0.1, 0.9)
    }

    // ISF bas? TDD (ancre 1800/TDD 24h) avec garde-fous
    private suspend fun tddIsf24hOr(profileIsf: Double): Double {
        val tdd24 = tddCalculator
            .averageTDD(tddCalculator.calculate(1, allowMissingDays = false))
            ?.data?.totalAmount
            ?: preferences.get(DoubleKey.OApsAIMITDD7) // fallback 7j
        val anchored = if (tdd24 > 0.1) 1800.0 / tdd24 else profileIsf
        return anchored.coerceIn(5.0, 400.0)
    }
    /**
     * Situational multiplier on the estimated sensitivity.
     *
     * ## What this used to do, and why it was wrong
     *
     * The hyperglycaemia arm carried two terms. The linear one reduced the sensitivity by up to half
     * between BG 110 and 200 and kept going, with no lower bound: it reaches 0.0 at BG 290 and turns
     * **negative** above it. The second term was an exponential in the rise rate,
     * `exp(-0.3 * (combinedDelta - 10))`, which took over whenever the rise exceeded 10 mg/dL per
     * 5 min — so the steeper the rise, the harder the sensitivity was crushed. At a combined delta of
     * +26 it returns **0.0073**. Measured in production on 2026-08-14 at BG 186.6 rising +26.4:
     * `isf_dynamic_factor` was 0.01, and the commanded sensitivity fell to **4.54 mg/dL/U** against a
     * static profile of 30 — a factor of 6.6 — held only by the `coerceIn(5.0, 300.0)` at the exit of
     * `calculateVariableIsf`. On 2026-08-12 at BG 290 the factor was measured at **-0.00**, and at
     * BG 297 at **-0.04**. That absolute clamp, which ADR 0008 records as never binding, is the only
     * thing standing between the pump and a negative sensitivity.
     *
     * Both terms are dose policy — "correct harder" — written inside the number every prediction, the
     * MPC and `ControlBarrierShield` read. ADR 0008 says they belong in an urgency term applied at the
     * dose terminal, not in `S`. This is step 3 of that migration, done for the rise arm only.
     *
     * ## What the corpus says the BG dependence actually is
     *
     * Insulin sensitivity was estimated from outcomes over **96 clean descents** (>= 30 min, >= 25
     * mg/dL fall, no carbs on board, appearance rate below 0.30, at least 0.8 U absorbed), as
     * `-dBG / insulin absorbed`. Endogenous glucose production is ignored, so every figure is a lower
     * bound on the true sensitivity. Median by starting glucose:
     *
     * | starting BG | n  | median estimate | relative |
     * |---|---|---|---|
     * | 70-140      | 27 | 24.3 mg/dL/U | 1.00 |
     * | 140-200     | 45 | 22.6 mg/dL/U | 0.93 |
     * | 200-400     | 24 | 18.7 mg/dL/U | 0.77 |
     *
     * So this patient really is less sensitive when high — by about **x1.3 across the whole range**.
     * The old code applied up to x137 between a fall and a steep rise. The linear coefficient is now
     * 0.15 instead of 0.5, which reproduces the measured 0.77 at BG 240 (0.783), and it is bounded
     * below at 0.75 so it cannot leave the range the measurement covers.
     *
     * The rise-rate term is **removed**, not re-tuned: there is no support in the corpus for the
     * sensitivity depending on how fast glucose is climbing. The aggressiveness that term was
     * expressing is legitimate, and it belongs downstream, where it is bounded and audited.
     *
     * ## What is deliberately not changed
     *
     * The falling arm (`exp(0.15 * |combinedDelta|)`, capped at 1.4) is left exactly as it was. It
     * raises the sensitivity on a fall, which makes the loop predict a larger effect from the insulin
     * already on board and dose less. Lowering that cap would permit **more** insulin on a fall. That is
     * a hypoglycaemia path and it is not touched here, even though the same 96 descents give no support
     * for it either.
     *
     * @param delta the current 5-minute glucose delta, mg/dL.
     * @param predicted the weighted mean of the recent deltas, mg/dL per 5 min.
     * @param bg current glucose, mg/dL.
     */
    private fun dynamicDeltaCorrectionFactor(delta: Double?, predicted: Double?, bg: Double?): Double =
        DynamicSensitivityPolicy.factorFor(delta = delta, predicted = predicted, bgMgdl = bg)

    private fun getRecentDeltas(): List<Double> {
        val data = iobCobCalculator.ads.getBucketedDataTableCopy() ?: return emptyList()
        val smb = glucoseStatusCalculatorAimi.getGlucoseStatusData(true) ?: return emptyList()
        val bg = smb.glucose
        val deltaNow = smb.delta
        if (data.isEmpty()) return emptyList()

        val standardWindow = if (bg < 130) 30f else 15f
        val rapidRiseWindow = 10f
        val intervalMinutes = if (deltaNow > 15) rapidRiseWindow else standardWindow

        val nowTs = data.first().timestamp
        val recent = mutableListOf<Double>()
        for (i in 1 until data.size) {
            val r = data[i]
            if (r.value > 39 && !r.filledGap) {
                val minAgo = ((nowTs - r.timestamp) / 60000.0).toFloat()
                if (minAgo in 0.0f..intervalMinutes) {
                    val d = (data.first().recalculated - r.recalculated) / minAgo * 5f
                    recent.add(d)
                }
            }
        }
        return recent
    }
    /**
     * Estimates the dynamic sensitivity and, on the `CALC` path only, stores it in [dynIsfCache].
     *
     * @param useDbShortcut when true, a sensitivity already written to the database for a nearby
     *   time is reused instead of running the chain again. The loop wants that: it would otherwise
     *   pay for the whole chain twice on the same tick. The background refresh must not take it.
     *
     *   Taking the short cut is exactly what starved the cache: `getApsResultCloseTo` matches within
     *   5 minutes and the loop really runs about once a minute, so the `DB` path was taken on nearly
     *   every cycle, the `CALC` path almost never ran, and nothing was ever written.
     *
     *   The database row cannot stand in for a recomputation either. It carries the late
     *   DetermineBasal value, which already holds the physiological factor, while this function
     *   returns the estimate **without** it. Storing one in place of the other would apply that
     *   factor twice. See `docs/adr/0002-sensitivity-three-levels.md` and
     *   `docs/adr/0003-dynisf-cache-read-path.md`.
     */
    private suspend fun calculateVariableIsf(
        timestamp: Long,
        pkpdScaleForTick: Double = lastPkpdScale,
        fusedSlowIsfOverride: Double? = null,
        useDbShortcut: Boolean = true,
    ): Pair<String, Double?> {
        if (!preferences.get(BooleanKey.ApsUseDynamicSensitivity)) {
            IsfSourceTelemetry.recordCalcPath("OFF", dynIsfCache.size())
            return "OFF" to null
        }

        // 0) cache DB existant
        if (useDbShortcut) {
            val result = persistenceLayer.getApsResultCloseTo(timestamp)
            if (result?.variableSens != null) {
                IsfSourceTelemetry.recordCalcPath("DB", dynIsfCache.size())
                return "DB" to result.variableSens
            }
        }

        // 1) BG & deltas actuels
        val glucose = glucoseStatusProvider.glucoseStatusData?.glucose ?: run {
            IsfSourceTelemetry.recordCalcPath("GLUC", dynIsfCache.size())
            return "GLUC" to null
        }
        val currentDelta = glucoseStatusProvider.glucoseStatusData?.delta
        val recentDeltas = getRecentDeltas()
        val predictedDelta = predictedDelta(recentDeltas)

        // 2) facteur historique (comme avant)
        val dynamicFactor = dynamicDeltaCorrectionFactor(currentDelta, predictedDelta, glucose)

        // The static profile ISF is read here, before the Kalman call, so it can bound the fast
        // estimator from below. `getProfileIsfMgdl()` only reads the profile ISF blocks: it is pure,
        // and it does not call back into `getIsfMgdl`, so there is no re-entrancy.
        val profileIsf = profileFunction.getProfile()?.getProfileIsfMgdl() ?: 20.0

        // 3) ISF rapide #1 : Kalman existant
        val kalmanFastIsf = kalmanISFCalculator.calculateISF(glucose, currentDelta, predictedDelta, profileIsf)
        aapsLogger.debug(LTag.APS, "Adaptive ISF via Kalman: $kalmanFastIsf for BG: $glucose")

        // 4) ISF lent (socle) : profil/TDD fusionn? + pkpdScale (inchang?)
        val tddIsf = tddIsf24hOr(profileIsf)
        val fusedSlowIsf = fusedSlowIsfOverride?.takeIf { it.isFinite() && it > 0.0 }
            // isfFusion() builds a throwaway instance, so its slew limiter is inert anyway:
            // there is no anchor to carry over between ticks. Downstream smoothing is done by
            // isfBlender.
            ?: isfFusion().fused(
                profileIsf = profileIsf,
                tddIsf = tddIsf,
                pkpdScale = pkpdScaleForTick,
                nowMs = timestamp,
                // The slew anchor stays with the loop. The background refresh runs off the tick, so
                // it must not move the anchor the loop measures its next step against.
                authoritative = useDbShortcut
            )
        aapsLogger.debug(LTag.APS, "Fused slow ISF: $fusedSlowIsf (profile=$profileIsf, tddIsf=$tddIsf, pkpdScale=$pkpdScaleForTick)")

        // 5) EMA TDD (stabilise l?ajustement AF)
        val tdd24 = tddCalculator.calculateDaily(-24, 0)?.totalAmount ?: tddIsf /* fallback */
        tddEma = when (val prev = tddEma) {
            null -> tdd24
            else -> prev + TDD_EMA_ALPHA * (tdd24 - prev)
        }

        // 6) proxys de confiance (si variance non expos?e ici)
        val kalmanTrustProxy = estimateKalmanTrustFromDelta(currentDelta)             // 0..1
        val kalmanVarProxy = (1.0 - kalmanTrustProxy).coerceIn(0.0, 1.0)             // 1-trust
        val sippConfidence = AimiUamHandler.confidenceOrZero().coerceIn(0.0, 1.0)

        // 7) ISF rapide #2 : IsfAdjustmentEngine (AF ln(BG/55) + TDD-EMA + rate-limit)
        val isfAdj = isfAdjEngine.compute(
            bgKalman = glucose,
            tddEma   = (tddEma ?: tdd24),
            profileIsf = profileIsf,
            sippConfidence = sippConfidence,
            kalmanVar = kalmanVarProxy,
            nowMs = aimiWallClockMs()
        )
        aapsLogger.debug(LTag.APS, "Adaptive ISF via IsfAdjustmentEngine: $isfAdj (tddEma=$tddEma, sipp=$sippConfidence, var=$kalmanVarProxy)")

        // 8) Combine the two fast estimators.
        //
        // This was written as `listOf(kalmanFastIsf, isfAdj).sorted()[1]` and described as a "robust
        // median". Two values have no median: `sorted()[1]` is the maximum. The behaviour is kept
        // because the maximum is the **conservative** choice here — a higher ISF means the loop
        // assumes insulin acts more strongly, so it doses less — but it is now named for what it is.
        //
        // Whether max, min or mean is right is a calibration question, not a naming one. It needs the
        // replay corpus and a shadow period, so it is deliberately not changed here.
        val fastConservative = max(kalmanFastIsf, isfAdj)

        // 9) Blend final (socle lent vs rapide), avec rate-limit temporel de IsfBlender
        var blended = isfBlender.blend(
            fusedIsf = fusedSlowIsf,
            kalmanIsf = fastConservative,
            trustFast = kalmanTrustProxy,
            nowMs = aimiWallClockMs()
        )

        // 10) facteur dynamique + bornes globales
        blended *= dynamicFactor

        // 10b) ajustement trajectoire (g?om?trie CGM type AutoISF), born? ? avant physio pour limiter le cumul
        val profileForPhysio = profileFunction.getProfile()
        val physioIsfFactor: Double
        val physioMultsNullable: PhysioMultipliersMTR?
        if (profileForPhysio != null) {
            val iobForPhysio = iobCobCalculator.calculateFromTreatmentsAndTemps(timestamp, profileForPhysio)
            val mealForPhysio = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
            val physioMults = physioAdapter.getMultipliers(
                currentBG = glucose,
                currentDelta = currentDelta ?: 0.0,
                iob = iobForPhysio.iob,
                cob = mealForPhysio.carbs,
            )
            physioIsfFactor = physioMults.isfFactor
            physioMultsNullable = physioMults
        } else {
            physioIsfFactor = 1.0
            physioMultsNullable = null
        }
        val trajectoryTuning = dynIsfTrajectoryTuning.computeAdjustedIsf(
            blendedMgdlPerU = blended,
            profileIsfMgdlPerU = profileIsf,
            bgMgdl = glucose,
            bgQualityState = bgQualityCheck.state,
            physioIsfFactor = physioIsfFactor,
        )
        blended = trajectoryTuning.isfMgdlPerU

        // 🏥 The physiological factor is NOT applied here.
        //
        // It used to be, and the callers applied it again on their own value, so `profile.sens`
        // carried it twice (0.72–1.32 instead of 0.85–1.15) while `profile.variable_sens` carried it
        // once — two fields meant to hold the same quantity, differing by one factor.
        //
        // What this function returns is the **estimated** sensitivity. The physiological factor is a
        // situational modulation, applied once by each caller on a fresh value; keeping it out of the
        // cached estimate also stops a 30-minute-old factor from being frozen into it.
        // See `docs/adr/0002-sensitivity-three-levels.md`.

        blended = blended.coerceIn(5.0, 300.0)

        // Diagnostic only: keep the intermediate terms so a support package can attribute the
        // movement of the commanded sensitivity. See `docs/adr/0002-sensitivity-three-levels.md`.
        IsfSourceTelemetry.recordComponents(
            kalmanFastIsf = kalmanFastIsf,
            isfAdjEngine = isfAdj,
            fusedSlowIsf = fusedSlowIsf,
            trustFast = kalmanTrustProxy,
            dynamicFactor = dynamicFactor,
            trajectoryMultiplier = trajectoryTuning.trajectoryMultiplier,
        )

        aapsLogger.debug(LTag.APS, "Final DynISF: $blended")
        aapsLogger.debug(
            LTag.APS,
            "DynISF inputs: fusedSlowIsf=$fusedSlowIsf, kalmanFastIsf=$kalmanFastIsf, isfAdj=$isfAdj, trustFast=$kalmanTrustProxy, pkpdScale=$pkpdScaleForTick"
        )

        // 11) cache
        dynIsfCache.put(atMs = timestamp, isfMgdl = blended, glucoseMgdl = glucose)
        IsfSourceTelemetry.recordCalcPath("CALC", dynIsfCache.size())

        return "CALC" to blended
    }


    override suspend fun invoke(initiator: String, tempBasalFallback: Boolean): Unit = withContext(Dispatchers.Default) {
        aapsLogger.debug(LTag.APS, "invoke from $initiator tempBasalFallback: $tempBasalFallback")
        lastAPSResult = null
        val glucoseStatus = getGlucoseStatusData(false)
        if (glucoseStatus == null) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(ApsStrings.openapsma_no_glucose_data)))
            aapsLogger.debug(LTag.APS, rh.gs(ApsStrings.openapsma_no_glucose_data))
            return@withContext
        }
        val profile = profileFunction.getProfile()
        val pump = activePlugin.activePump

        if (profile == null) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(CoreUiStrings.no_profile_set)))
            aapsLogger.debug(LTag.APS, rh.gs(CoreUiStrings.no_profile_set))
            return@withContext
        }
        if (!isEnabled()) {
            rxBus.send(EventResetOpenAPSGui(rh.gs(ApsStrings.openapsma_disabled)))
            aapsLogger.debug(LTag.APS, rh.gs(ApsStrings.openapsma_disabled))
            return@withContext
        }

        val inputConstraints = ConstraintObject(0.0, aapsLogger) // fake. only for collecting all results

        val eff = profile as EffectiveProfile
        if (!hardLimits.checkHardLimits(eff.iCfg.dia, InterfacesStrings.profile_dia, hardLimits.diaRange())) return@withContext
        if (!hardLimits.checkHardLimits(
                profile.getIcTimeFromMidnight(MidnightTime.secondsFromMidnight(SystemTimeZone.current())),
                InterfacesStrings.profile_carbs_ratio_value,
                hardLimits.icRange()
            )
        ) return@withContext
        if (!hardLimits.checkHardLimits(profile.getIsfMgdl("OpenAPSAIMIPlugin"), InterfacesStrings.profile_sensitivity_value, HardLimits.LIMIT_ISF)) return@withContext
        if (!hardLimits.checkHardLimits(profile.getMaxDailyBasal(), CoreUiStrings.profile_max_daily_basal_value, 0.02, hardLimits.maxBasal())) return@withContext
        if (!hardLimits.checkHardLimits(ch.fromPump(pump.baseBasalRate), CoreUiStrings.current_basal_value, 0.01, hardLimits.maxBasal())) return@withContext

        // End of check, start gathering data
        
        // ?? PHYSIO INTEGRATION: Retrieve Context & Multipliers
        val glucoseForPhysio = glucoseStatusProvider.glucoseStatusData?.glucose ?: 100.0
        val deltaForPhysio = glucoseStatusProvider.glucoseStatusData?.delta ?: 0.0
        
        // Calculate IOB/COB early for Physio Adapter
        val nowMs = dateUtil.now()
        val iobCalc = iobCobCalculator.calculateFromTreatmentsAndTemps(nowMs, profile) // Uses 'profile' from enabled check above
        val mealDataForPhysio = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
        
        val physioMults = physioAdapter.getMultipliers(
            currentBG = glucoseForPhysio, 
            currentDelta = deltaForPhysio,
            iob = iobCalc.iob,
            cob = mealDataForPhysio.carbs
        )
        
        if (!physioMults.isNeutral()) {
            aapsLogger.info(LTag.APS, "?? LOOP: Applying Physio Factors: ISF x${physioMults.isfFactor}, Basal x${physioMults.basalFactor}, SMB x${physioMults.smbFactor}")
        }

        val dynIsfMode = preferences.get(BooleanKey.ApsUseDynamicSensitivity)
        val smbEnabled = preferences.get(BooleanKey.ApsUseSmb)
        val advancedFiltering = constraintsChecker.isAdvancedFilteringEnabled().also { inputConstraints.copyReasons(it) }.value()

        val now = dateUtil.now()
        val tb = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)
        val currentTemp = CurrentTemp(
            duration = tb?.plannedRemainingMinutes ?: 0,
            rate = tb?.convertedToAbsolute(now, profile) ?: 0.0,
            minutesrunning = tb?.getPassedDurationToTimeInMinutes(now)
        )
        var minBg = hardLimits.verifyHardLimits(Round.roundTo(profile.getTargetLowMgdl(), 0.1), InterfacesStrings.profile_low_target, HardLimits.LIMIT_MIN_BG)
        var maxBg = hardLimits.verifyHardLimits(Round.roundTo(profile.getTargetHighMgdl(), 0.1), InterfacesStrings.profile_high_target, HardLimits.LIMIT_MAX_BG)
        var targetBg = hardLimits.verifyHardLimits(profile.getTargetMgdl(), CoreUiStrings.temp_target_value, HardLimits.LIMIT_TARGET_BG)
        var isTempTarget = false
        persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())?.let { tempTarget ->
            isTempTarget = true
            minBg = hardLimits.verifyHardLimits(tempTarget.lowTarget, CoreUiStrings.temp_target_low_target, HardLimits.LIMIT_TEMP_MIN_BG)
            maxBg = hardLimits.verifyHardLimits(tempTarget.highTarget, CoreUiStrings.temp_target_high_target, HardLimits.LIMIT_TEMP_MAX_BG)
            targetBg = hardLimits.verifyHardLimits(tempTarget.target(), CoreUiStrings.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG)
        }
        val insulinDivisor = when {
            profile.iCfg.peak > 65 -> 55 // rapid peak: 75
            profile.iCfg.peak > 50 -> 65 // ultra rapid peak: 55
            else                  -> 45 // lyumjev peak: 45
        }

        var autosensResult = AutosensResult()
        val tddStatus: TddStatus?
        val variableSensitivity = 0.0
        val tdd = 0.0
        if (true) { // FIX: Always run, DetermineBasalAIMI2 handles dynIsfMode internally
            val tdd7P: Double = preferences.get(DoubleKey.OApsAIMITDD7)
//
// // Plancher pour ?viter des TDD trop faibles au d?marrage
            val minTDD = 10.0
//
// R?cup?ration et ajustement du TDD sur 7 jours
            val tdd7D = tddCalculator.averageTDD(tddCalculator.calculate(7, allowMissingDays = false))
            if (tdd7D != null && tdd7D.data.totalAmount > tdd7P && tdd7D.data.totalAmount > 1.3 * tdd7P) {
                tdd7D.data.totalAmount = 1.2 * tdd7P
                aapsLogger.info(LTag.APS, "TDD for 7 days limited to 10% increase. New TDD7D: ${tdd7D.data.totalAmount}")
            }
            if (tdd7D != null && tdd7D.data.totalAmount < tdd7P * 0.9) {
                tdd7D.data.totalAmount = tdd7P * 0.9
                aapsLogger.info(LTag.APS, "TDD for 7 days was too low. Adjusted to 90% of TDD7P: ${tdd7D.data.totalAmount}")
            }

            // Calcul du TDD sur 2 jours
            var tdd2Days = tddCalculator.averageTDD(tddCalculator.calculate(2, allowMissingDays = false))?.data?.totalAmount ?: 0.0
            // `!isFinite()` first: NaN and ±Infinity slip through `== 0.0` and `< tdd7P` (every
            // comparison with NaN is false), so without it a broken value would pass the floor
            // untouched and spread to the weighted tdd below. No change for any finite value.
            if (!tdd2Days.isFinite() || tdd2Days == 0.0 || tdd2Days < tdd7P) tdd2Days = tdd7P
//
            val tdd2DaysPerHour = tdd2Days / 24
            val tddLast4H = tdd2DaysPerHour * 4
//
// Calcul du TDD sur 1 jour avec une limite minimale pour ?viter des instabilit?s
            var tddDaily = tddCalculator.averageTDD(tddCalculator.calculate(1, allowMissingDays = false))?.data?.totalAmount ?: 0.0
            if (!tddDaily.isFinite() || tddDaily == 0.0 || tddDaily < tdd7P / 2) tddDaily = maxOf(tdd7P, minTDD)

            if (tddDaily > tdd7P && tddDaily > 1.1 * tdd7P) {
                tddDaily = 1.1 * tdd7P
                aapsLogger.info(LTag.APS, "TDD for 1 day limited to 10% increase. New TDDDaily: $tddDaily")
            }
// // Calcul du TDD sur 24 heures
            var tdd24Hrs = tddCalculator.calculateDaily(-24, 0)?.totalAmount ?: 0.0
            if (!tdd24Hrs.isFinite() || tdd24Hrs == 0.0) tdd24Hrs = tdd7P
            val tdd24HrsPerHour = tdd24Hrs / 24
            val tddLast8to4H = tdd24HrsPerHour * 4
// // Calcul pond?r? du TDD r?cent pour ?viter les fluctuations extr?mes
            val tddWeightedFromLast8H = ((1.2 * tdd2DaysPerHour) + (0.3 * tddLast4H) + (0.5 * tddLast8to4H)) * 3
            val tdd = (tddWeightedFromLast8H * 0.20) + (tdd2Days * 0.50) + (tddDaily * 0.30)

            // On r?cup?re la glyc?mie et le delta actuel
            val gsData = glucoseStatusProvider.glucoseStatusData
            val currentBG = gsData?.glucose
            if (currentBG == null) {
                aapsLogger.error(LTag.APS, "Donn?es de glyc?mie indisponibles, impossibilit? de calculer l'ISF adaptatif.")
                return@withContext
            }
            val currentDelta = gsData?.delta
            val recentDeltas = getRecentDeltas()
            val predictedDelta = predictedDelta(recentDeltas)

            // Calcul adaptatif de l'ISF via la fonction centralis?e encapsulant le tout (incluant l'alimentation du cache)
            val mealCobForEarlyPkpd = mealDataForPhysio.carbs.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val pkpdRuntimeForActivity = pkpdIntegration.computeRuntime(
                epochMillis = now,
                bg = currentBG,
                deltaMgDlPer5 = currentDelta ?: 0.0,
                iobU = iobCalc.iob,
                carbsActiveG = mealCobForEarlyPkpd,
                windowMin = 90,
                exerciseFlag = false,
                profileIsf = profile.getProfileIsfMgdl(),
                tdd24h = tdd24Hrs,
                combinedDelta = currentDelta ?: 0.0,
                uamConfidence = AimiUamHandler.confidenceOrZero(),
                // Read-only by design: signal-prep is the only learning path per tick. This call
                // passes a fixed window and no bolus samples, so letting it learn would pollute the
                // shared learned state.
                allowLearning = false,
                // Distinct PkPdIntegration instance: this is its ONLY fused() call per tick, so it must
                // own the slew anchor or the limiter stays inert. Without it the 0.45-1.40 per-tick
                // ISF limit never applied on this branch (dev_OAPSAIMI parity, 2026-10-26).
                isfRateLimitAuthority = true,
                // The running profile insulin: seed, anchor and bounds of the learner. A new insulin
                // here starts the learned state again from these values.
                profileInsulin = ProfileInsulin.of(eff.iCfg.dia, profile.iCfg.peak.toDouble()),
            )
            lastPkpdScale = pkpdRuntimeForActivity?.pkpdScale ?: 1.0

            val (source, calcSensitivity) = calculateVariableIsf(
                timestamp = now,
                pkpdScaleForTick = lastPkpdScale,
                fusedSlowIsfOverride = pkpdRuntimeForActivity?.fusedIsf,
            )
            var variableSensitivity = calcSensitivity ?: profile.getProfileIsfMgdl()
            
            aapsLogger.debug(LTag.APS, "Adaptive ISF computed (source: $source): $variableSensitivity for BG: $currentBG, currentDelta: $currentDelta, predictedDelta: $predictedDelta")

            // 🏥 Physiological modulation, applied here on every path — `calculateVariableIsf` returns
            // the estimate without it (see the note at its physio step). Previously this branch only
            // ran on the fallback path, so the dynamic path ended up with the factor once in
            // `variable_sens` and twice in `sens`.
            if (physioMults.isfFactor != 1.0) {
                variableSensitivity *= physioMults.isfFactor
                aapsLogger.debug(LTag.APS, "🏥 LOOP: DynISF modulated: $variableSensitivity (x${physioMults.isfFactor})")
            }
            // Profile-relative lower bound, unconditional and after every multiplier — ADR 0008 step 1,
            // lower half only. It can only raise the sensitivity, which can only tighten the barrier and
            // make the predictions attribute more effect to the insulin already on board.
            variableSensitivity = DynamicSensitivityPolicy.floorAgainstProfile(
                commandedMgdlPerU = variableSensitivity,
                profileIsfMgdlPerU = runCatching { profile.getProfileIsfMgdl() }.getOrNull(),
            )
            variableSensitivity = variableSensitivity.coerceIn(5.0, 300.0)

            aapsLogger.debug(LTag.APS, "Final adaptive ISF after clamping: $variableSensitivity")

// ?? Cr?ation du r?sultat final (Convention: Ratio < 1 = R?sistant)
            autosensResult = AutosensResult(
                ratio = tdd2Days / tdd24Hrs,
                ratioFromTdd = tdd2Days / tdd24Hrs,
                ratioFromCarbs = 1.0 
            )

            // ?? AIMI BRAIN INTEGRATION (UnifiedReactivityLearner)
            // "The Cognitive Bridge": Adjusts BOTH Sensitivity (ISF) and Resistance (Autosens Ratio)
            //
            // ? Skipped in T3C brittle mode: T3C has its own aggressiveness pipeline
            // (rawAggressiveness / adaptiveMult / CFRD boost). Applying Brain Boost on top would
            // create a redundant, conflicting autosens manipulation ? and could amplify the
            // pre-bolus preserved from applyLegacyMealModes, violating T3C's TBR-only design intent.
            val t3cBrittleActive = preferences.get(BooleanKey.OApsAIMIT3cBrittleMode)
            if (t3cBrittleActive) {
                aapsLogger.debug(LTag.APS, "?? Brain Boost: skipped (T3C brittle mode active ? TBR-only path)")
            }
            if (!t3cBrittleActive) try {
                // ?? TRIPLE-SIGNAL CONFIRMATION for Confirmed Rise
                val gsAimi = gsData as? GlucoseStatusAIMI
                val accel = gsAimi?.bgAcceleration ?: 0.0
                val combDelta = ((gsData?.delta ?: 0.0) + predictedDelta) / 2.0
                val isConfirmedHighRise = (gsData?.glucose ?: 0.0) > 150.0 && combDelta > 1.5 && accel > 0.4

                unifiedReactivityLearner.nightHeartRateAlert =
                    runCatching { healthContextRepository.nightHeartRateAlert() }.getOrDefault(false)
                unifiedReactivityLearner.processIfNeeded(isConfirmedHighRise)
                var brainFactor = unifiedReactivityLearner.getCombinedFactor()
                val bgNow = gsData?.glucose ?: 0.0
                val targetLow = profile.getTargetLowMgdl()
                val targetHigh = profile.getTargetHighMgdl()
                val nearTargetMargin = 15.0
                val isNearTargetBand = bgNow in (targetLow - nearTargetMargin)..(targetHigh + nearTargetMargin)
                val evidenceScore = run {
                    var score = 0
                    val deltaNow = gsData?.delta ?: 0.0
                    val shortNow = gsData?.shortAvgDelta ?: 0.0
                    val longNow = gsData?.longAvgDelta ?: 0.0
                    if (deltaNow > 1.2) score += 25
                    if (shortNow > 1.0) score += 20
                    if (longNow > 0.6) score += 10
                    if (combDelta > 1.5) score += 15
                    if (accel > 0.4) score += 15
                    if (predictedDelta > 1.5) score += 10
                    if (bgNow > targetHigh + 20.0) score += 10
                    if (deltaNow > 2.5 && accel > 0.6) score += 10
                    score.coerceIn(0, 100)
                }
                val hasFormalMealEvidence = evidenceScore >= 60
                
                // ?? SAFETY OVERRIDE (FCL 10.3) - Refined for "Blind Spot" Removal:
                // If we are in Hyper (>150) AND Rising/Stable, we MUST NOT be protective (<1.0).
                // ANTI-LAG: Lower threshold to 110 if rising fast (delta > 3.0)
                val isFastRise = (gsData?.delta ?: 0.0) > 3.0
                val overrideThreshold = if (isFastRise) 110.0 else 150.0
                val isHyper = (gsData?.glucose ?: 0.0) > overrideThreshold
                val isRising = (gsData?.delta ?: 0.0) > -0.5
                
                if (isHyper && isRising && brainFactor < 1.0) {
                    aapsLogger.debug(LTag.APS, "?? Brain Override: IGNORING protective factor ${aimiFmt2(brainFactor)} because BG ${gsData?.glucose ?: 0.0} is > $overrideThreshold & stable/rising.")
                    brainFactor = 1.0
                }

                // ??? Evidence Gate: near target, do not over-correct without formal rise evidence.
                if (isNearTargetBand && !hasFormalMealEvidence && brainFactor > 1.02) {
                    aapsLogger.debug(
                        LTag.APS,
                        "??? Evidence Gate: Near-target BG=${aimiFmt1(bgNow)} score=$evidenceScore ? cap brainFactor ${aimiFmt2(brainFactor)}?1.02"
                    )
                    brainFactor = 1.02
                }

                // ?? EXPLOSIVE RISE BOOST: If delta is very high, force a slight aggressive factor
                if (glucoseStatus.delta > 6.0 && brainFactor < 1.1 && (!isNearTargetBand || hasFormalMealEvidence)) {
                    aapsLogger.debug(LTag.APS, "?? Brain Boost: Forcing factor 1.1 due to explosive rise (delta=${glucoseStatus.delta})")
                    brainFactor = 1.1
                }
                if (glucoseStatus.delta > 6.0 && isNearTargetBand && !hasFormalMealEvidence) {
                    aapsLogger.debug(LTag.APS, "??? Evidence Gate: Explosive boost blocked near target (score=$evidenceScore, BG=${aimiFmt1(bgNow)})")
                }

                if (brainFactor != 1.0) {
                    val originalRatio = autosensResult.ratio
                    val originalISF = variableSensitivity
                    
                    // 1. Modulate Autosens Ratio (Basal/Targets/ISF)
                    // High Brain Factor (Aggressive) -> Ratio decreases (e.g. 0.8 / 1.5 = 0.53) -> More Resistant
                    autosensResult.ratio = originalRatio / brainFactor
                    
                    // ?? IMPORTANT: variableSensitivity (Dynamic ISF) is NO LONGER modulated here.
                    // It will be modulated by autosensResult.ratio in DetermineBasalAIMI2.kt 
                    // to ensure a single, consistent point of application for the "Resistance" multiplier.
                    
                    aapsLogger.debug(LTag.APS, "?? AIMI Brain Override: " +
                        "Autosens ${aimiFmt2(originalRatio)}->${aimiFmt2(autosensResult.ratio)} " +
                        "(Factor ${aimiFmt2(brainFactor)})")
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Failed to apply AIMI Brain factor", e)
            }

            val iobArray = iobCobCalculator.calculateIobArrayForSMB(autosensResult, SMBDefaults.exercise_mode, SMBDefaults.half_basal_exercise_target, isTempTarget)
            val mealData = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
            val nowMsForPkpd = dateUtil.now()
            val bgNowForPkpd = glucoseStatus.glucose
            val deltaNowForPkpd = glucoseStatus.delta
            val iobNowForPkpd = iobCobCalculator.calculateFromTreatmentsAndTemps(nowMsForPkpd, profile).iob
            val profileIsfRawForPkpd = profile.getProfileIsfMgdl()
            val iobHeadForPkpd = iobArray.firstOrNull()
            val pkpdWindowSinceDoseMinForPkpd = if (iobHeadForPkpd != null && iobHeadForPkpd.lastBolusTime > 0L) {
                ((nowMsForPkpd - iobHeadForPkpd.lastBolusTime) / 60000.0).toInt().coerceAtLeast(0)
            } else {
                90
            }
            val mealCobForPkpd = mealData.mealCOB.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            // R?utilise le runtime PKPD calcul? avant DynISF (m?me tick, pkpdScale/fusedIsf align?s snapshot)
            aapsLogger.debug(
                LTag.APS,
                "PK/PD: pkpdScale=$lastPkpdScale (bg=$bgNowForPkpd, delta=$deltaNowForPkpd, iob=$iobNowForPkpd, tdd24=$tdd24Hrs, isfRaw=$profileIsfRawForPkpd)",
            )
            // Prediction curves on learned/effective PK/PD kinetics via InsulinKineticsAuthority.
            val trajectoryPeakNudgeMinutes = computeTrajectoryPeakNudgeForGovernor(
                nowMsForPkpd = nowMsForPkpd,
                profile = profile as EffectiveProfile,
                glucoseStatus = glucoseStatus,
                pkpdRuntimeForActivity = pkpdRuntimeForActivity,
                mealCobForPkpd = mealCobForPkpd,
                pkpdWindowSinceDoseMinForPkpd = pkpdWindowSinceDoseMinForPkpd,
                currentBasalUph = profile.getBasal(),
                targetBgMgdl = targetBg,
            )
            val sitePeakShiftMinutes = TapSitePeakShift.minutesForSiteAge(computeCannulaSiteAgeDays())
            // One resolution per tick: this view doses and is the one written to the log. It uses the
            // causal posterior of the previous tick (null on the first tick or when too old).
            val resolvedKinetics = determineBasalaimiSMB2.resolveDosingKinetics(nowMsForPkpd) { kineticsContextPosterior ->
                InsulinKineticsAuthority.ResolveInput(
                    accountingIobArray = iobArray,
                    profileDiaHours = eff.iCfg.dia,
                    profilePeakMinutes = profile.iCfg.peak,
                    pkpdRuntime = pkpdRuntimeForActivity,
                    causalPosterior = kineticsContextPosterior,
                    physioPeakShiftMinutes = physioMults.peakShiftMinutes,
                    sitePeakShiftMinutes = sitePeakShiftMinutes,
                    trajectoryPeakNudgeMinutes = trajectoryPeakNudgeMinutes,
                    preferences = preferences,
                    learningDiagnostics = PkpdLearningDiagnostics.from(
                        causalStatePosterior = kineticsContextPosterior,
                        allowLearning = false,
                        exerciseFlag = false,
                        iobU = iobNowForPkpd,
                        carbsActiveG = mealCobForPkpd,
                        bg = bgNowForPkpd,
                        deltaMgDlPer5 = deltaNowForPkpd,
                    ),
                )
            }
            val pkpdIobDataArray: Array<IobTotal>? = buildLearnedKineticsIobArray(
                effectiveProfile = profile as EffectiveProfile,
                learnedDiaHrs = resolvedKinetics.effective.diaHours,
                learnedPeakMin = resolvedKinetics.effective.peakMinutes,
            )
            val kineticsView = resolvedKinetics.copy(
                predictionIobArray = pkpdIobDataArray ?: iobArray,
                predictionUsesLearnedKinetics = pkpdIobDataArray != null,
            )
            val peakGovernorForActivity = kineticsView.peakGovernor
            aapsLogger.debug(
                LTag.APS,
                "PK/PD kinetics: DIA=${aimiFmt2(kineticsView.effective.diaHours)}h " +
                    "peak=${aimiFmt1(kineticsView.effective.peakMinutes)}m " +
                    "(target: DIA=${aimiFmt2(kineticsView.targetEffective.diaHours)}h " +
                    "peak=${aimiFmt1(kineticsView.targetEffective.peakMinutes)}m) " +
                    "(no context: DIA=${aimiFmt2(kineticsView.noContextEffective.diaHours)}h " +
                    "peak=${aimiFmt1(kineticsView.noContextEffective.peakMinutes)}m) " +
                    "context=${kineticsView.contextReason}",
            )
            kineticsView.diaGovernor.logLine?.let { line -> aapsLogger.debug(LTag.APS, line) }
            peakGovernorForActivity.logLine?.let { line -> aapsLogger.debug(LTag.APS, line) }
            PkpdTickTelemetry.peakGovConsole.record(peakGovernorForActivity.logLine)

            // H.1: peak branch data for the PK/PD status card. In memory since step P3, not preferences.
            // The DIA and peak are the ones that dose, after the rate limit.
            PkpdTickTelemetry.recordKinetics(
                PkpdTickTelemetry.Kinetics(
                    effectiveDiaHours = kineticsView.effective.diaHours,
                    effectivePeakMinutes = kineticsView.effective.peakMinutes,
                    profileDiaHours = eff.iCfg.dia,
                    profilePeakMinutes = profile.iCfg.peak.toDouble(),
                    peakPrior = peakGovernorForActivity.peakPrior,
                    peakPhysio = peakGovernorForActivity.peakPhysio,
                    peakSite = peakGovernorForActivity.peakSite,
                    peakTrajectory = peakGovernorForActivity.peakTrajectory,
                    dominantBranch = peakGovernorForActivity.dominantBranch,
                    atMs = nowMsForPkpd,
                ),
            )

            val peakTimeMinutesForProfile = kineticsView.effective.peakMinutes
            var currentActivity = 0.0
            for (i in -4..0) { //MP: -4 to 0 calculates all the insulin active during the last 5 minutes
                val iob = iobCobCalculator.calculateFromTreatmentsAndTemps(aimiWallClockMs() - (i.toLong()).minutes.inWholeMilliseconds, profile)
                currentActivity += iob.activity
            }
            var futureActivity = 0.0

            // Cosine / activity integration uses the same governed peak as OapsProfileAimi.peakTime
            val safepk = peakTimeMinutesForProfile.toInt().coerceAtLeast(35)
            
            for (i in -4..0) { //MP: calculate 5-minute-insulin activity centering around peakTime
                val iob = iobCobCalculator.calculateFromTreatmentsAndTemps(aimiWallClockMs() + (safepk.toLong() - i).minutes.inWholeMilliseconds, profile)
                futureActivity += iob.activity
            }
            val sensorLag = -10L //MP Assume that the glucose value measurement reflect the BG value from 'sensorlag' minutes ago & calculate the insulin activity then
            var sensorLagActivity = 0.0
            for (i in -4..0) {
                val iob = iobCobCalculator.calculateFromTreatmentsAndTemps(aimiWallClockMs() + (sensorLag - i).minutes.inWholeMilliseconds, profile)
                sensorLagActivity += iob.activity
            }

            val activityHistoric = -20L //MP Activity at the time in minutes from now. Used to calculate activity in the past to use as target activity.
            var historicActivity = 0.0
            for (i in -2..2) {
                val iob = iobCobCalculator.calculateFromTreatmentsAndTemps(aimiWallClockMs() + (activityHistoric - i).minutes.inWholeMilliseconds, profile)
                historicActivity += iob.activity
            }
// R?cup?re GS standard + features AIMI
            // The glucose table is an input of the tick: copied here one time. The status that goes
            // to the tick is made from the same copy, so the status and the tick see the same rows.
            // A copy that failed gives an input marked as failed, and the tick ends in its safe hold.
            // The status is then made the old way, with the calculator's own read of the table.
            val glucoseInput = determineBasalaimiSMB2.glucoseInputForTick()
            val pack = if (glucoseInput.failure == null) {
                glucoseStatusCalculatorAimi.compute(glucoseInput.rows, allowOldData = true)
            } else {
                glucoseStatusCalculatorAimi.compute(allowOldData = true)
            }
            val gs = pack.gs ?: run {
                rxBus.send(EventResetOpenAPSGui(rh.gs(ApsStrings.openapsma_no_glucose_data)))
                aapsLogger.debug(LTag.APS, rh.gs(ApsStrings.openapsma_no_glucose_data))
                return@withContext
            }
            val f = pack.features

// Construit l?objet attendu par determine_basal
            // The stable band (duraISFminutes and its real average) comes from the features.
            // parabolaMinutes and a0-a2 stay 0 on purpose, see `aimiTickGlucoseStatus`.
            val glucoseStatusAimi = aimiTickGlucoseStatus(gs, f)
            futureActivity = Round.roundTo(futureActivity, 0.0001)
            sensorLagActivity = Round.roundTo(sensorLagActivity, 0.0001)
            historicActivity = Round.roundTo(historicActivity, 0.0001)
            currentActivity = Round.roundTo(currentActivity, 0.0001)
            val tdd4D = tddCalculator.averageTDD(tddCalculator.calculate(4, allowMissingDays = false))
            // Diagnostic only: capture the static profile ISF next to the command value written into
            // `sens` below, so a support package can show the gap between the two.
            // See `docs/adr/0002-sensitivity-three-levels.md`.
            IsfSourceTelemetry.recordProfileStatic(
                runCatching { profile.getProfileIsfMgdl() }.getOrNull()
            )
            IsfSourceTelemetry.recordPhysioFactor(physioMults.isfFactor)

            // --- Stress ISF floor -------------------------------------------------------------------
            // Steps and heart rate come from the snapshot `physioAdapter.getMultipliers` already
            // refreshed earlier in this same tick (it calls `HealthContextRepository.fetchSnapshot`
            // before reading anything). `fetchSnapshotForAutodriveGater` therefore serves that
            // few-hundred-millisecond-old value; on the two paths where `getMultipliers` returns early
            // (BG under its minimum, or a recent hypoglycaemia) the snapshot is older than the 90 s
            // reuse window, so the gater falls through to a fresh synchronous read. Both paths read
            // this tick, never the previous one.
            val stressSnapshot = runCatching { healthContextRepository.fetchSnapshotForAutodriveGater() }.getOrNull()
            // The baseline is the AWAKE resting heart rate, not `stressSnapshot.rhrResting`, which is
            // the lowest SLEEPING value of the last seven days and was pinned at 50 bpm on every tick
            // of three support packages. Against that sleeping number the signature really meant
            // "heart rate at least 70 bpm" and held for 36 % to 57 % of each day. A null here means no
            // honest baseline could be measured, and it is passed on as a resting rate of 0, which
            // `StressIsfFloor` already reads as missing data and never activates. The verdict then
            // names the baseline, not the heart rate, as the missing input — see
            // [StressIsfFloor.REASON_NO_BASELINE] and [AwakeRestingHeartRate].
            val awakeRestingBpm = runCatching { healthContextRepository.awakeRestingHeartRateBpm() }.getOrNull()
            val stressVerdict = StressIsfFloor.evaluate(
                hrNowBpm = stressSnapshot?.hrNow ?: 0,
                rhrRestingBpm = awakeRestingBpm ?: 0,
                stepsLast15m = stressSnapshot?.stepsLast15m ?: 0,
                nowMs = dateUtil.now(),
                signatureSinceMs = stressIsfSignatureSinceMs,
                lastEvaluatedMs = stressIsfLastEvalMs,
                wasActive = stressIsfWasActive,
                breakStartedMs = stressIsfBreakStartedMs,
                // The heart rate may not take this protection away during a fast rise — see
                // [StressIsfFloor.REASON_RISE_HOLD].
                deltaMgdl5m = gs.delta,
            )
            stressIsfSignatureSinceMs = stressVerdict.signatureSinceMs
            stressIsfLastEvalMs = stressVerdict.lastEvaluatedMs
            stressIsfWasActive = stressVerdict.active
            stressIsfBreakStartedMs = stressVerdict.breakStartedMs
            val stressFloorArmed = preferences.get(BooleanKey.OApsAIMIStressIsfFloor)
            val stressFloorMultiplier =
                if (stressVerdict.active && stressFloorArmed) StressIsfFloor.ARMED_FLOOR_MULTIPLIER
                else DynamicSensitivityPolicy.PROFILE_RELATIVE_FLOOR
            // Observation only: which bound the commanded sensitivity was held against this tick.
            IsfSourceTelemetry.recordCommandFloorMultiplier(stressFloorMultiplier)

            // The commanded sensitivity after every multiplier and before the floor. Read here, at the
            // same place the old code read it, so the number the loop commands is unchanged.
            val preFloorIsfMgdl = profile.getIsfMgdl("OpenAPSAIMIPlugin") * physioMults.isfFactor
            val profileIsfForFloorMgdl = runCatching { profile.getProfileIsfMgdl() }.getOrNull()
            // The profile-relative lower bound is applied here too, because this is the value that
            // becomes `profile.sens` — the number read by the predictions, the tube advisor and the
            // hypoglycaemia guard, and exported as `command_isf_mgdl`. Without it the bound would sit
            // before the multipliers that undo it, which is the defect ADR 0008 keeps recording: the
            // physiological factor is applied after the `coerceIn(5.0, 300.0)` on this path, which is
            // how a commanded sensitivity of 4.54 mg/dL/U was reached on 2026-08-14 (5.00 x 0.908).
            // The shadow witness of that same bound used to be recorded here, on the value the
            // floor had **already** raised. Its own lower bound is the same 0.5 x profile, so it
            // could never fire again: `isf_profile_relative_bound_hit` was false on 709 night
            // ticks out of 709 while the floor was really setting the value on 244 of them. The
            // order now lives in [CommandedIsf], which measures first and floors after.
            // See `docs/adr/0008-isf-decision-architecture.md`.
            val commandedIsfMgdl = CommandedIsf.floorAgainstProfileAndRecordShadow(
                preFloorMgdlPerU = preFloorIsfMgdl,
                profileIsfMgdlPerU = profileIsfForFloorMgdl,
                floorMultiplier = stressFloorMultiplier,
            )
            // Shadow measure, written on every tick whether the key is armed or not: what the floor at
            // 1.0 x profile would command.
            val stressFlooredIsfMgdl = DynamicSensitivityPolicy.floorAgainstProfile(
                commandedMgdlPerU = preFloorIsfMgdl,
                profileIsfMgdlPerU = profileIsfForFloorMgdl,
                floorMultiplier = StressIsfFloor.ARMED_FLOOR_MULTIPLIER,
            )
            // The lower bound the dose-facing sensitivity may not fall under while the signature holds
            // and the key is armed. `null` on every other tick, and `null` means "no floor", so with
            // the key off nothing downstream changes. The commanded value above keeps the floor
            // exactly as before, so `command_isf_mgdl` stays comparable with the past packages.
            val stressFloorForDoseMgdl = profileIsfForFloorMgdl
                ?.takeIf { stressVerdict.active && stressFloorArmed && it.isFinite() && it > 0.0 }
                ?.times(StressIsfFloor.ARMED_FLOOR_MULTIPLIER)
            IsfSourceTelemetry.recordStressIsfFloor(
                active = stressVerdict.active,
                reason = stressVerdict.reason,
                // Written whenever the signature is active, armed or not. It used to carry
                // `takeIf { it != commandedIsfMgdl }`, and while the key is armed those two values are
                // equal by construction, so the one field added to measure the gesture was null on
                // 0 of 159, 0 of 953 and 0 of 710 active ticks — silent exactly when the gesture was on.
                flooredIsfMgdl = stressFlooredIsfMgdl.takeIf { stressVerdict.active },
                awakeRestingBpm = awakeRestingBpm,
            )

            val oapsProfile = OapsProfileAimi(
                dia = eff.iCfg.dia,
                min_5m_carbimpact = 0.0, // not used
                max_iob = constraintsChecker.getMaxIOBAllowed().also { inputConstraints.copyReasons(it) }.value(),
                max_daily_basal = profile.getMaxDailyBasal(),
                max_basal = constraintsChecker.getMaxBasalAllowed(profile).also { inputConstraints.copyReasons(it) }.value(),
                min_bg = minBg,
                max_bg = maxBg,
                target_bg = targetBg,
                carb_ratio = profile.getIc(),
                // Computed just above, together with the stress-floor verdict.
                sens = commandedIsfMgdl,
                autosens_adjust_targets = false, // not used
                max_daily_safety_multiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier) * physioMults.smbFactor, // ?? SMB Cap modulation
                current_basal_safety_multiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier) * physioMults.basalFactor, // ?? Basal Cap modulation
                lgsThreshold = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsLgsThreshold)).toInt(),
                high_temptarget_raises_sensitivity = false,
                low_temptarget_lowers_sensitivity = false,
                sensitivity_raises_target = preferences.get(BooleanKey.ApsSensitivityRaisesTarget),
                resistance_lowers_target = preferences.get(BooleanKey.ApsResistanceLowersTarget),
                adv_target_adjustments = SMBDefaults.adv_target_adjustments,
                exercise_mode = SMBDefaults.exercise_mode,
                half_basal_exercise_target = SMBDefaults.half_basal_exercise_target,
                maxCOB = SMBDefaults.maxCOB,
                skip_neutral_temps = pump.setNeutralTempAtFullHour(),
                remainingCarbsCap = SMBDefaults.remainingCarbsCap,
                enableUAM = constraintsChecker.isUAMEnabled().also { inputConstraints.copyReasons(it) }.value(),
                A52_risk_enable = SMBDefaults.A52_risk_enable,
                SMBInterval = preferences.get(IntKey.ApsMaxSmbFrequency),
                enableSMB_with_COB = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithCob),
                enableSMB_with_temptarget = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithLowTt),
                allowSMB_with_high_temptarget = smbEnabled && preferences.get(BooleanKey.ApsUseSmbWithHighTt),
                enableSMB_always = smbEnabled && preferences.get(BooleanKey.ApsUseSmbAlways) && advancedFiltering,
                enableSMB_after_carbs = smbEnabled && preferences.get(BooleanKey.ApsUseSmbAfterCarbs) && advancedFiltering,
                maxSMBBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb),
                maxUAMSMBBasalMinutes = preferences.get(IntKey.ApsUamMaxMinutesOfBasalToLimitSmb),
                bolus_increment = pump.pumpDescription.bolusStep,
                carbsReqThreshold = preferences.get(IntKey.ApsCarbsRequestThreshold),
                current_basal = ch.fromPump(activePlugin.activePump.baseBasalRate) * physioMults.basalFactor, // ?? Basal Rate Modulation
                temptargetSet = isTempTarget,
                autosens_max = preferences.get(DoubleKey.AutosensMax),
                out_units = if (profileFunction.getUnits() == GlucoseUnit.MMOL) "mmol/L" else "mg/dl",
                variable_sens = variableSensitivity,
                insulinDivisor = insulinDivisor,
                TDD = if (tdd4D == null) preferences.get(DoubleKey.OApsAIMITDD7) else tdd,
                peakTime = peakTimeMinutesForProfile,
                futureActivity = futureActivity,
                sensorLagActivity = sensorLagActivity,
                historicActivity = historicActivity,
                currentActivity = currentActivity,
                // The floor the DOSE must respect. `sens` above carries the same floor for the
                // predictions and the guards, but every SMB path rebuilds its own sensitivity from
                // `variable_sens` and the PKPD fusion and never reads `sens`, so the floor has to
                // travel to them as its own number. See `WorkingIsf`.
                stress_floor_isf_mgdl = stressFloorForDoseMgdl,
                // What the chain commanded before ANY floor. Carried per tick because a basal is
                // sized with it — see `BasalDecisionEngine.Input.preFloorCommandedSens`.
                // This boost numerator is written whether `OApsAIMIStressIsfFloor` is armed or not.
                pre_floor_isf_mgdl = preFloorIsfMgdl.takeIf { it.isFinite() && it > 0.0 },
            )

            // Keep AIMI aligned with the upstream SMB/AutoISF crash guard: these values feed divisions in
            // determine_basal and a non-finite/non-positive input can otherwise cascade into NaN dosing fields.
            // TDD is checked for finiteness only, and outside the dynIsfMode gate on purpose.
            // Unlike SMB, AIMI always has a TDD: it falls back to the OApsAIMITDD7 preference, so
            // `TDD <= 0.0` cannot happen and adding it would be dead code that only creates a
            // dependency on that preference's lower bound. A NaN, on the other hand, is not caught
            // by the `== 0.0 || < tdd7P` floors that build it (every comparison with NaN is false),
            // and it would reach `basalaimi` and `ci` in DetermineBasalAIMI2. Those floors are now
            // NaN-proof too; this check stays as the backstop.
            val invalidInputs = !oapsProfile.sens.isFinite() || oapsProfile.sens <= 0.0 ||
                !oapsProfile.carb_ratio.isFinite() || oapsProfile.carb_ratio <= 0.0 ||
                !autosensResult.ratio.isFinite() || autosensResult.ratio <= 0.0 ||
                !oapsProfile.TDD.isFinite() ||
                (dynIsfMode && (!oapsProfile.variable_sens.isFinite() || oapsProfile.variable_sens <= 0.0))
            if (invalidInputs) {
                val msg = "OpenAPS AIMI aborting: invalid ISF inputs " +
                    "dynIsfMode=$dynIsfMode sens=${oapsProfile.sens} carb_ratio=${oapsProfile.carb_ratio} " +
                    "autosensRatio=${autosensResult.ratio} variable_sens=${oapsProfile.variable_sens} " +
                    "TDD=${oapsProfile.TDD}"
                aapsLogger.error(LTag.APS, msg)
                // Parity with OpenAPSSMBPlugin: without these two the abort is invisible - it never
                // reaches Crashlytics and the APS card keeps showing the previous run.
                fabricPrivacy.logException(IllegalStateException(msg))
                rxBus.send(EventResetOpenAPSGui(msg))
                rxBus.send(EventOpenAPSUpdateGui())
                return@withContext
            }

            val microBolusAllowed = constraintsChecker.isSMBModeEnabled(ConstraintObject(tempBasalFallback.not(), aapsLogger)).also { inputConstraints.copyReasons(it) }.value()
            val flatBGsDetected = bgQualityCheck.state == BgQualityCheck.State.FLAT

            aapsLogger.debug(LTag.APS, ">>> Invoking determine_basal AIMI <<<")
            aapsLogger.debug(LTag.APS, "Glucose status:     $glucoseStatus")
            aapsLogger.debug(LTag.APS, "Current temp:       $currentTemp")
            aapsLogger.debug(LTag.APS, "IOB data:           ${iobArray.joinToString()}")
            aapsLogger.debug(LTag.APS, "Profile:            $oapsProfile")
            aapsLogger.debug(LTag.APS, "Autosens data:      $autosensResult")
            aapsLogger.debug(LTag.APS, "Meal data:          $mealData")
            aapsLogger.debug(LTag.APS, "MicroBolusAllowed:  $microBolusAllowed")
            aapsLogger.debug(LTag.APS, "flatBGsDetected:    $flatBGsDetected")
            aapsLogger.debug(LTag.APS, "DynIsfMode:         $dynIsfMode")

            // AIMI ML plugin (spec 7, section 2.1, VALUE mode): this tick calls the plugin once and reports
            // its final SMB. The end of insulin action comes from the effective profile, not from
            // OapsProfileAimi.dia.
            val mlTick = AimiMlTick(
                adjuster = mlSmbAdjuster,
                insulinEndHours = eff.iCfg.takeIf { it.isUsable }?.let { it.insulinEndTime / 3_600_000.0 },
                uamMemory = mlUamMemory,
            )

            // The effects of this tick that are applied after its decision was given to the loop.
            var tickEffectsAfterResult: List<AimiTickEffect.Output> = emptyList()

            // The hold of the SMB of this tick inside the SMB interval of the loop, or null for no hold.
            // Decided right after the tick, applied to the decision further down.
            var smbHold: AimiLoopIntervalHold.Held? = null

            // The time of the tick and its time zone are an input of the tick: made here one time, from
            // the time this function took at its start and the zone of the phone. The tick reads no zone.
            val tickTime = AimiTickTime.of(now)

            // The therapy notes are an input of the tick: read here, before the tick and outside the
            // recording. A failed read gives the last good read, or no notes, marked as failed.
            val therapyNotes = therapyNotesReader.read(now)

            // The state of the reactivity learner is an input of the tick too: copied here, after
            // the analysis that this function ran above (`processIfNeeded`) and before the tick.
            val reactivity = determineBasalaimiSMB2.reactivityInputForTick()

            // The physiology of the person is an input of the tick too: the health snapshot is
            // refreshed here one time, and the tick refreshes nothing. This is the last shell step
            // before the tick, where the tick used to make its own first refresh.
            // Neither this call nor the copy of the learner state above throws when it fails: each
            // gives an input marked as failed, and the tick then ends in its safe hold.
            val physio = physioAdapter.inputForTick()

            // The UAM confidence is an input of the tick too: read here one time, on the same path the
            // tick used for each of its own reads (`AimiUamHandler.confidenceOrZero`), so the value is
            // the same. Every stage of the tick now works with this one value.
            val uamConfidence = AimiUamHandler.confidenceOrZero()

            // The UAM model is passed to the tick too: the shipped model as a pure function, the
            // same on every platform. The tick calls it with features it works out itself, so the
            // model is a call of the tick and not an input value.
            val uamPredictor: AimiUamHandler.AimiUamPredictor = UamPurePredictor

            // The meal advisor command of the user and the last carb estimate are an input of the tick
            // too: read here one time, as the last step before the tick. A command the screen writes
            // after this read is seen by the next tick, whole.
            val mealAdvisor = determineBasalaimiSMB2.mealAdvisorInputForTick()

            // The replay recorder watches this one call. It must stay the only thing in the block,
            // and `endTick` must be the first thing after it. See AimiReplayRecorder.
            // The tick changes the profile and the meal data in place. A replay needs the arguments
            // as they were before the tick, so they are copied, but only when this tick is recorded.
            replayRecorder.recordTick(
                preferences,
                today = tickTime.localDate,
                argumentsBeforeTick = {
                    AimiReplayArguments.copyOf(
                        glucoseStatusAimi = glucoseStatusAimi,
                        currentTemp = currentTemp,
                        iobArray = iobArray,
                        pkpdIobDataArray = pkpdIobDataArray,
                        profile = oapsProfile,
                        autosensResult = autosensResult,
                        mealData = mealData,
                        microBolusAllowed = microBolusAllowed,
                        tickTime = tickTime,
                        flatBGsDetected = flatBGsDetected,
                        dynIsfMode = dynIsfMode,
                        effectiveDiaHours = kineticsView.effective.diaHours,
                        effectivePeakMinutes = kineticsView.effective.peakMinutes,
                        therapyNotes = therapyNotes,
                        reactivity = reactivity,
                        physio = physio,
                        glucose = glucoseInput,
                        mealAdvisor = mealAdvisor,
                        uamConfidence = uamConfidence,
                        // What this shell noted above for this tick. The tick reads it from the same place.
                        profileStaticIsfMgdl = IsfSourceTelemetry.lastProfileStaticMgdl,
                    )
                },
            ) {
                determineBasalaimiSMB2.determine_basal(
                    glucose_status = glucoseStatusAimi,
                    currenttemp = currentTemp,
                    iob_data_array = iobArray,
                    profile = oapsProfile,
                    autosens_data = autosensResult,
                    mealData = mealData,
                    microBolusAllowed = microBolusAllowed,
                    tickTime = tickTime,
                    flatBGsDetected = flatBGsDetected,
                    dynIsfMode = dynIsfMode,
                    uiInteraction = uiInteraction,
                    therapyNotes = therapyNotes,
                    reactivity = reactivity,
                    physio = physio,
                    glucose = glucoseInput,
                    mealAdvisor = mealAdvisor,
                    uamConfidence = uamConfidence,
                    // With recording off this is `uamPredictor` itself. With recording on, the recorder
                    // notes each call and passes the answer of `uamPredictor` on unchanged.
                    uamPredictor = replayRecorder.uamPredictorForTick(uamPredictor),
                    pkpd_iob_data_array = pkpdIobDataArray,
                    effective_dia_hours = kineticsView.effective.diaHours,
                    effective_peak_minutes = kineticsView.effective.peakMinutes,
                    extraDebug = physioMults.detailedReason,
                    kinetics_view = kineticsView,
                    mlTick = mlTick,
                )
            }.let { outcome ->
                // The effects of the tick came back with its result. They are applied by this shell, not by the tick.
                // Replay capture (version 2): the same tick with everything it read. Null when the
                // preference is off, and then nothing was recorded.
                replayRecorder.endTick(
                    preferences = preferences,
                    kineticsView = kineticsView,
                    extraDebug = physioMults.detailedReason,
                    rt = outcome.result,
                    tickEffects = outcome.effects,
                )?.let { replayCapture -> tickCaptureHook.writeReplayCapture(storage, replayCapture) }
                // An effect of a kind or version this shell does not know refuses the whole output:
                // no effect is applied and the decision becomes the safe hold of the tick.
                val checked = determineBasalaimiSMB2.checkedTickOutput(outcome)
                effectsTickTimeMs = now
                // The hold of the SMB is decided here, before the effects: when the held SMB is the
                // advisor bolus the user asked for, the command is kept and the next tick runs it.
                smbHold = decideSmbHoldInsideLoopInterval(checked.result, now)
                // Step 1 of the effects, before the decision is given to the loop: what the next tick must see.
                tickEffectApplier.applyBeforeResult(AimiLoopIntervalHold.effectsToApply(checked.effects, smbHold))
                tickEffectsAfterResult = checked.effects
                checked.result
            }.also {
                // The analysis of the reactivity learner that the tick asked for. It used to run
                // inside the tick; it runs here, after the recorder closed the tick, so its database
                // reads and file writes are no part of the tick. The next tick sees what it learned.
                determineBasalaimiSMB2.learnReactivityAfterTick(nightHeartRateAlert = physioAdapter::nightHeartRateAlert)
                // The tick worked on its own copy of the physiology decision trace and wrote its
                // loop decision into it. It is stored back, so that the adapter holds the trace
                // of the tick, as when the tick wrote into the adapter itself.
                determineBasalaimiSMB2.physioTraceAfterTick()?.let(physioAdapter::storeDecisionTrace)
                // Parity capture: records this tick's inputs + RT for byte-for-byte
                // replay. Off by default: the expert preference AimiParityCaptureEnable is false.
                // Zero behavior change when off: single volatile read.
                tickCaptureHook.maybeCapture(
                    storage = storage,
                    glucoseStatusAimi = glucoseStatusAimi,
                    currentTemp = currentTemp,
                    iobArray = iobArray,
                    profile = oapsProfile,
                    autosensResult = autosensResult,
                    mealData = mealData,
                    microBolusAllowed = microBolusAllowed,
                    currentTime = now,
                    flatBGsDetected = flatBGsDetected,
                    dynIsfMode = dynIsfMode,
                    pkpdIobDataArray = pkpdIobDataArray,
                    effectiveDiaHours = kineticsView.effective.diaHours,
                    effectivePeakMinutes = kineticsView.effective.peakMinutes,
                    rt = it,
                )
                it.aimiAdaptationStatus = it.aimiAdaptationStatus?.let { status ->
                    AimiAdaptationStatusBuilder.enrichGovernors(
                        status = status,
                        now = nowMsForPkpd,
                        pkpdEnabled = preferences.get(BooleanKey.OApsAIMIPkpdEnabled),
                        peakGovernorEnabled = preferences.get(BooleanKey.OApsAIMIPeakGovernorEnabled),
                        // Show the values that dose (after the rate limit), not the governor target.
                        peakGovernor = peakGovernorForActivity.copy(effectivePeakMinutes = kineticsView.effective.peakMinutes),
                        diaGovernorEnabled = preferences.get(BooleanKey.OApsAIMIDiaGovernorEnabled),
                        diaGovernor = kineticsView.diaGovernor.copy(effectiveDiaHours = kineticsView.effective.diaHours),
                    )
                }
                smbHold?.let { held -> holdSmbInsideLoopInterval(it, held, tickEffectsAfterResult) }
                // After the last change to the SMB of this tick: report the SMB really decided (rule A10).
                mlTick.finish(it) { message -> aapsLogger.error(LTag.APS, message) }
                val determineBasalResult = apsResultProvider().with(it)
                
                if (it.predBGs != null) {
                    // FCL 11.1: Force Populate predictionsAsGv for UI (OverviewViewModel)
                    // If 'with(RT)' failed to populate the list, we do it manually here.
                    if (determineBasalResult.predictionsAsGv.isEmpty()) {
                        it.predBGs?.IOB?.forEachIndexed { index, value ->
                             val time = now + index * 300000L // 5 mins
                             val gv = GV(
                                 timestamp = time,
                                 value = value.toDouble(),
                                 raw = value.toDouble(),
                                 trendArrow = TrendArrow.NONE,
                                 noise = 0.0,
                                 sourceSensor = SourceSensor.IOB_PREDICTION
                             )
                             determineBasalResult.predictionsAsGv.add(gv)
                         }
                    }
                }

                // Preserve input data
                determineBasalResult.inputConstraints = inputConstraints
                determineBasalResult.autosensResult = autosensResult
                determineBasalResult.iobData = iobArray
                determineBasalResult.glucoseStatus = glucoseStatus
                determineBasalResult.currentTemp = currentTemp
                determineBasalResult.oapsProfileAimi = oapsProfile
                determineBasalResult.mealData = mealData
                lastAPSResult = determineBasalResult
                lastAPSRun = now
                aapsLogger.debug(LTag.APS, "Result: $it")
                rxBus.send(EventAPSCalculationFinished())
                // Step 3 of the effects, after the decision was given to the loop. Each effect is
                // applied on its own: one that fails does not stop the others.
                tickEffectApplier.applyAfterResult(tickEffectsAfterResult)
            }

            rxBus.send(EventOpenAPSUpdateGui())
        }
    }

    override fun isSuperBolusEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        value.set(false)
        return value
    }

    override suspend fun applyMaxIOBConstraints(maxIob: Constraint<Double>): Constraint<Double> {
        if (isEnabled()) {
            val maxIobPref = preferences.get(DoubleKey.ApsSmbMaxIob)
            maxIob.setIfSmaller(maxIobPref, rh.gs(ApsStrings.limiting_iob, maxIobPref, rh.gs(ApsStrings.maxvalueinpreferences)), this)
            maxIob.setIfSmaller(hardLimits.maxIobSMB(), rh.gs(ApsStrings.limiting_iob, hardLimits.maxIobSMB(), rh.gs(ApsStrings.hardlimit)), this)
        }
        return maxIob
    }
    fun detectMealOnset(delta: Float, predictedDelta: Float, acceleration: Float): Boolean {
        val combinedDelta = (delta + predictedDelta) / 2.0f
        return combinedDelta > 3.0f && acceleration > 1.2f
    }

    /**
     * Which max basal key [applyBasalConstraints] uses now: meal mode (a meal therapy event or a meal
     * from the context), early Autodrive (day time, no meal or sport mode, Autodrive on and engaged),
     * else the normal one. Null when there is no glucose data: then AIMI sets no max basal of its own.
     * The Essentials page shows the same choice.
     */
    private fun basalLimitModeNow(): AimiBasalLimitMode? {
        // Not in a tick, and this must not wait for the database: take the last good read of the
        // notes. Before the first read there are no notes, so every mode is off.
        val therapyNowMs = aimiWallClockMs()
        val therapy = Therapy(therapyNotesReader.latest(therapyNowMs) ?: AimiTherapyNotes.failed(therapyNowMs), therapyNowMs)

        // Context integration (remote / AI)
        val contextSnapshot = contextManager.getSnapshot(dateUtil.now())

        val isMealMode = therapy.snackTime
            || therapy.highCarbTime
            || therapy.mealTime
            || therapy.lunchTime
            || therapy.dinnerTime
            || therapy.bfastTime
            || contextSnapshot.hasMealRisk // a remote "Lunch/Meal" turns this on

        val isSportMode = therapy.sportTime || contextSnapshot.hasActivity // a remote "Sport" turns this on

        val hour = aimiLocalHour()
        val night = hour <= 7
        val isAutodriveEnabled = preferences.get(BooleanKey.OApsAIMIautoDriveActive)
        glucoseStatusCalculatorAimi.getGlucoseStatusData(false) ?: return null

        val isEarlyAutodrive = !night && !isMealMode && !isSportMode && isAutodriveEnabled &&
            determineBasalaimiSMB2.isAutodriveEngaged()

        return when {
            isMealMode       -> AimiBasalLimitMode.MEAL
            isEarlyAutodrive -> AimiBasalLimitMode.AUTODRIVE
            else             -> AimiBasalLimitMode.NORMAL
        }
    }

    /** See [isSpecialBasalMode]; the Essentials page uses the same rule. */
    private fun isSpecialBasalModeNow(mode: AimiBasalLimitMode): Boolean =
        isSpecialBasalMode(mode, t3cBrittleMode = preferences.get(BooleanKey.OApsAIMIT3cBrittleMode))

    override fun applyBasalConstraints(
        absoluteRate: Constraint<Double>,
        profile: Profile
    ): Constraint<Double> {
        // 1 + 2: which max basal key applies now (meal mode, early Autodrive or the normal one)
        val mode = basalLimitModeNow() ?: return absoluteRate
        val isSpecialMode = isSpecialBasalModeNow(mode)
        var maxBasal = when (mode) {
            AimiBasalLimitMode.MEAL      -> preferences.get(DoubleKey.meal_modes_MaxBasal)
            AimiBasalLimitMode.AUTODRIVE -> preferences.get(DoubleKey.autodriveMaxBasal)
            AimiBasalLimitMode.NORMAL    -> preferences.get(DoubleKey.ApsMaxBasal)
        }

        if (isEnabled()) {
            // 3?? On remonte au maxDailyBasal si besoin
            if (maxBasal < profile.getMaxDailyBasal()) {
                maxBasal = profile.getMaxDailyBasal()
                absoluteRate.addReason(
                    rh.gs(ApsStrings.increasing_max_basal),
                    this
                )
            }

            // 4?? On bride toujours sur maxBasal
            absoluteRate.setIfSmaller(
                maxBasal,
                rh.gs(
                    CoreUiStrings.limitingbasalratio,
                    maxBasal,
                    rh.gs(ApsStrings.maxvalueinpreferences)
                ),
                this
            )

            // ???> **Si on est dans un mode sp?cial, on s?arr?te l? :**
            if (isSpecialMode) {
                return absoluteRate
            }

            // ????????????????????????????????????????????????????
            // 5?? Sinon, on applique en plus le multiplicateur ?current basal?
            val maxBasalMultiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)
            val maxFromBasalMultiplier = floor(maxBasalMultiplier * profile.getBasal() * 100) / 100
            absoluteRate.setIfSmaller(
                maxFromBasalMultiplier,
                rh.gs(
                    CoreUiStrings.limitingbasalratio,
                    maxFromBasalMultiplier,
                    rh.gs(ApsStrings.max_basal_multiplier)
                ),
                this
            )

            // 6?? Et le multiplicateur ?daily basal?
            val maxDailyMultiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier)
            val maxFromDaily = floor(profile.getMaxDailyBasal() * maxDailyMultiplier * 100) / 100
            absoluteRate.setIfSmaller(
                maxFromDaily,
                rh.gs(
                    CoreUiStrings.limitingbasalratio,
                    maxFromDaily,
                    rh.gs(ApsStrings.max_daily_basal_multiplier)
                ),
                this
            )
        }

        return absoluteRate
    }

    override suspend fun isSMBModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        val enabled = preferences.get(BooleanKey.ApsUseSmb)
        if (!enabled) value.set(false, rh.gs(ApsStrings.smb_disabled_in_preferences), this)
        return value
    }

    override fun isUAMEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        val enabled = preferences.get(BooleanKey.ApsUseUam)
        if (!enabled) value.set(false, rh.gs(ApsStrings.uam_disabled_in_preferences), this)
        return value
    }

    override fun isAutosensModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        if (preferences.get(BooleanKey.ApsUseDynamicSensitivity)) {
            // DynISF mode
            if (!preferences.get(BooleanKey.ApsDynIsfAdjustSensitivity))
                value.set(false, rh.gs(ApsStrings.autosens_disabled_in_preferences), this)
        } else {
            // SMB mode
            val enabled = preferences.get(BooleanKey.ApsUseAutosens)
            if (!enabled) value.set(false, rh.gs(ApsStrings.autosens_disabled_in_preferences), this)
        }
        return value
    }

    /**
     * Required for the Compose settings list (`AllPreferencesScreen`): only plugins that return a
     * [PreferenceSubScreenDef] appear there. The tree itself is built by [AimiPreferenceTree], so a
     * test can check it without this plugin's many services.
     */
    override fun getPreferenceScreenContent(): PreferenceSubScreenDef =
        AimiPreferenceTree(
            platformItems = platformItems,
            essentials = AimiEssentialsContent(
                preferences = preferences,
                loadLive = ::loadEssentialsLive,
                platformActions = platformActions,
            ),
            learned = ComposeScreenContent { onBack ->
                AimiLearnedScreen(
                    preferences = preferences,
                    loadLive = ::loadLearnedLive,
                    currentTpoSession = tpoOrchestrator::currentSession,
                    revertTpo = tpoOrchestrator::revertNow,
                    storage = storage,
                    onBack = onBack,
                )
            },
            report = ComposeScreenContent { onBack ->
                val format = reportFormat()
                AimiReportScreen(
                    load = { period, onProgress -> reportRepository.report(period, onProgress) },
                    format = format,
                    now = dateUtil::now,
                    onBack = onBack,
                    pdf = reportPdfActions(format),
                    ai = reportAiActions(),
                )
            },
            settingsAudit = ComposeScreenContent { onBack ->
                AimiSettingsAuditScreen(
                    preferences = preferences,
                    onBack = onBack,
                )
            },
            nightGrowthState = ComposeScreenContent { onBack ->
                AimiNightGrowthStateScreen(preferences = preferences, onBack = onBack)
            },
        ).build(icon = pluginDescription.icon)

    /**
     * The PDF export of the report screen, or null where this platform cannot write a PDF. The text comes from [rh],
     * so the PDF is in the phone language like the screen. The file is written off the main thread; the share sheet
     * is opened from the screen's own scope.
     */
    private fun reportPdfActions(format: ReportFormat): ReportPdfActions? {
        if (!reportPdfExporter.isAvailable) return null
        val export = ReportPdfExport(reportPdfExporter, sharing, { rh.gs(it) }, format)
        return ReportPdfActions(
            write = { report, generatedAtMs, ai ->
                withContext(Dispatchers.Default) {
                    val extra = listOfNotNull(ai?.let { ReportAiTexts.pdfSection(it, format) { ref -> rh.gs(ref) } })
                    export.write(report, generatedAtMs, extra)
                }
            },
            share = { path, report -> export.share(path, report) },
            onError = { aapsLogger.error(LTag.APS, "AIMI report PDF export failed", it) },
        )
    }

    /**
     * The AI reading of the report screen. It uses the provider and the key of the AI settings, the same way the
     * coach screen does (`AimiLlmSettings.resolve`), and the plain text request of [aiCoachingService]. Nothing is
     * sent while `OApsAIMIReportAiInterpretation` is off: the screen then has no button. The cycle and condition numbers
     * are sent only while `OApsAIMIReportAiConditions` is on, which the box of the AI card sets.
     *
     * The AI writes in the language of the report texts, read from the report strings through [rh] like the screen,
     * not in the language of the phone: the two differ when the app language is set by hand.
     */
    private fun reportAiActions(): ReportAiActions = ReportAiActions(
        enabled = { preferences.get(BooleanKey.OApsAIMIReportAiInterpretation) },
        interpret = { report ->
            val language = ReportAiLanguage(rh.gs(ApsStrings.aimi_report_ai_language_code), rh.gs(ApsStrings.aimi_report_ai_language_name))
            // The cycle and condition numbers go to the AI only when the person ticked the separate box (off by default).
            reportAiInterpreter.interpret(report, language, includeConditions = preferences.get(BooleanKey.OApsAIMIReportAiConditions))
        },
        onError = { aapsLogger.error(LTag.APS, "AIMI report AI interpretation failed", it) },
        includeConditions = { preferences.get(BooleanKey.OApsAIMIReportAiConditions) },
        // A report setting only: it decides what the AI gets, never a dose.
        setIncludeConditions = { preferences.put(BooleanKey.OApsAIMIReportAiConditions, it) },
    )

    /** Lives as long as the plugin, so its cache of validated texts outlives one visit of the screen. */
    private val reportAiInterpreter: ReportAiInterpreter by lazy {
        ReportAiInterpreter(
            backend = {
                val selection = AimiLlmSettings.resolve(preferences)
                ReportAiBackend(
                    provider = providerLabel(selection.provider),
                    model = aiCoachingService.requestedModelName(selection.provider),
                    ask = { prompt -> aiCoachingService.fetchTextResult(prompt, selection.apiKey, selection.provider) },
                )
            },
            now = dateUtil::now,
            log = { aapsLogger.warn(LTag.APS, it) },
        )
    }

    /** The provider as people know it, for the AI badge. Product names: not translated. */
    private fun providerLabel(provider: AiCoachingService.Provider): String = when (provider) {
        AiCoachingService.Provider.OPENAI   -> "OpenAI"
        AiCoachingService.Provider.GEMINI   -> "Gemini"
        AiCoachingService.Provider.DEEPSEEK -> "DeepSeek"
        AiCoachingService.Provider.CLAUDE   -> "Claude"
    }

    /** Glucose in the user's unit and dates in the phone's format, for the report screen. */
    private fun reportFormat(): ReportFormat {
        // The mean glucose is also shown in the other unit, as people often know both.
        val otherUnit = if (profileUtil.units == GlucoseUnit.MGDL) GlucoseUnit.MMOL else GlucoseUnit.MGDL
        return ReportFormat(
            glucose = { profileUtil.fromMgdlToStringInUnits(it) },
            glucoseWithUnit = { profileUtil.fromMgdlToStringWithUnits(it) },
            glucoseUnit = profileUtil.units.displayLabel,
            date = { dateUtil.dateString(it.atStartOfDayIn(SystemTimeZone.current()).toEpochMilliseconds()) },
            dateTime = { dateUtil.dateAndTimeString(it) },
            dayStartMs = { it.atStartOfDayIn(SystemTimeZone.current()).toEpochMilliseconds() },
            otherGlucose = { profileUtil.fromMgdlToStringInUnits(it, otherUnit) },
            otherGlucoseUnit = otherUnit.displayLabel,
        )
    }

    /**
     * What the loop uses now, for the Essentials page: the active basal mode with the max basal after
     * the same constraint call `invoke` makes (it belongs to the max basal key of that mode only, so
     * the result depends on the mode), the profile max daily basal the loop raises every max basal key
     * to, whether the current basal multiplier caps now, the SMB switch after the constraint call,
     * the profile target, and the values of an active
     * TPO session. Max IOB is not read here: AIMI gates on its own value, which it changes on every
     * decision. It only reads.
     */
    private suspend fun loadEssentialsLive(): AimiEssentialsLive = withContext(Dispatchers.Default) {
        val profile = profileFunction.getProfile()
        val tpoSession = tpoOrchestrator.currentSession()?.takeIf { it.status == TpoSessionStatus.ACTIVE }
        // applyBasalConstraints sets no max basal of its own when AIMI is not enabled.
        val aimiEnabled = isEnabled()
        val basalMode = if (aimiEnabled && profile != null) basalLimitModeNow() else null
        AimiEssentialsLive(
            basalMode = basalMode,
            maxBasalInUse = profile?.let { constraintsChecker.getMaxBasalAllowed(it).value() },
            profileMaxDailyBasal = profile?.getMaxDailyBasal()?.takeIf { aimiEnabled },
            currentBasalMultiplierApplies = basalMode?.let { !isSpecialBasalModeNow(it) },
            smbAllowed = constraintsChecker.isSMBModeEnabled().value(),
            targetLowMgdl = profile?.getTargetLowMgdl(),
            targetHighMgdl = profile?.getTargetHighMgdl(),
            tpoOverlay = tpoSession?.overlay.orEmpty(),
            tpoBaseline = tpoSession?.baseline.orEmpty(),
        )
    }

    /**
     * What the loop knows now, for the "What AIMI learned" page: the insulin of the running profile,
     * the sensitivity the last loop run used against the profile ISF, and the state of the two
     * machine learning models. It only reads.
     */
    private suspend fun loadLearnedLive(): AimiLearnedLive = withContext(Dispatchers.Default) {
        val profile = profileFunction.getProfile()
        val insulin = profile?.iCfg?.takeIf { it.isUsable }
        AimiLearnedLive(
            profileDiaHours = insulin?.dia,
            profilePeakMin = insulin?.peak?.toDouble(),
            isfInUseMgdl = lastAPSResult?.variableSens,
            profileIsfMgdl = profile?.getProfileIsfMgdl(),
            smbModel = runCatching { AimiSmbTrainer.dashboardSnapshot(storage, storage.directory()) }.getOrNull(),
            basalModel = BasalMlTrainingCoordinator.instance?.dashboardSnapshot(),
        )
    }

    /**
     * Drops an SMB the loop would refuse for coming too soon after the last bolus.
     *
     * AIMI has its own SMB spacing, which can be shorter than the "Max SMB frequency" setting
     * ([IntKey.ApsMaxSmbFrequency]). The loop used to set such an SMB to 0 before it set the temp
     * basal, so the temp basal AIMI chose for this tick still went out. Upstream (3e210eadab7) moved
     * that check after the temp basal: the SMB is refused there, and the loop runs the whole APS again
     * one second later without SMB, which for AIMI means a second tick with a different temp basal
     * and every learner moved twice. Applying the loop's own rule here keeps the old result: no SMB
     * this tick, the temp basal of this tick.
     *
     * The rule is read one time, right after the tick ([decideSmbHoldInsideLoopInterval]), and the
     * SMB is set to 0 later ([holdSmbInsideLoopInterval]), where it always was. See [AimiLoopIntervalHold].
     *
     * @return the hold, or null when the SMB of [rt] is not held.
     */
    private suspend fun decideSmbHoldInsideLoopInterval(rt: RT, now: Long): AimiLoopIntervalHold.Held? {
        val units = rt.units ?: return null
        if (units <= 0.0) return null
        val intervalMinutes = preferences.get(IntKey.ApsMaxSmbFrequency)
        val lastBolusTime = persistenceLayer.getNewestBolus()?.timestamp ?: 0L
        return AimiLoopIntervalHold.decide(rt, lastBolusTime, intervalMinutes, now)
    }

    /**
     * Sets the held SMB of [rt] to 0.
     *
     * @param tickEffects the effects of the tick, to say whether the meal advisor command was kept.
     */
    private fun holdSmbInsideLoopInterval(rt: RT, held: AimiLoopIntervalHold.Held, tickEffects: List<AimiTickEffect.Output>) {
        val commandKept = AimiLoopIntervalHold.madeMealAdvisorBolus(tickEffects)
        aapsLogger.debug(
            LTag.APS,
            "AIMI SMB ${held.units}U held: still inside the ${held.intervalMinutes} min SMB interval of the loop" +
                if (commandKept) ", the meal advisor command is kept for the next tick" else "",
        )
        AimiLoopIntervalHold.apply(rt, held, commandKept)
    }

}
