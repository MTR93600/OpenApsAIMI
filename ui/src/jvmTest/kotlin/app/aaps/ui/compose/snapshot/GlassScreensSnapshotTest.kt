package app.aaps.ui.compose.snapshot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TTPreset
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.overview.PluginStatusBadge
import app.aaps.core.interfaces.overview.PluginStatusLevel
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.AapsFloatingToolbar
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.ConfigPluginCard
import app.aaps.core.ui.compose.ConfigPluginUiModel
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.SelectionMode
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.TimeRangePicker
import app.aaps.core.ui.compose.dashboard.DashboardAdjustmentCardUiState
import app.aaps.core.ui.compose.dashboard.DashboardAdjustmentComposeCard
import app.aaps.core.ui.compose.dashboard.DashboardCardStrings
import app.aaps.core.ui.compose.dashboard.DashboardCircleTopCompose
import app.aaps.core.ui.compose.dashboard.DashboardGraphCardStrings
import app.aaps.core.ui.compose.dashboard.DashboardGraphCardUiState
import app.aaps.core.ui.compose.dashboard.DashboardGraphComposeCard
import app.aaps.core.ui.compose.dashboard.DashboardGraphPoint
import app.aaps.core.ui.compose.dashboard.DashboardGraphRenderInput
import app.aaps.core.ui.compose.dashboard.DashboardHeroColors
import app.aaps.core.ui.compose.dashboard.DashboardHeroStrings
import app.aaps.core.ui.compose.dashboard.DashboardHeroUiState
import app.aaps.core.ui.compose.dashboard.GlucoseHeroUiState
import app.aaps.core.ui.compose.dashboard.GraphFreshnessLevel
import app.aaps.core.ui.compose.dashboard.QuickActionsStrings
import app.aaps.core.ui.compose.dashboard.TrendArrow as HeroTrendArrow
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.ui.compose.carbsDialog.CarbsDialogContent
import app.aaps.ui.compose.carbsDialog.CarbsDialogUiState
import app.aaps.ui.compose.insulinDialog.InsulinDialogContent
import app.aaps.ui.compose.insulinDialog.InsulinDialogUiState
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.overview.BgInfoSection
import app.aaps.ui.compose.overview.HeaderLayout
import app.aaps.ui.compose.overview.OverviewBannerCard
import app.aaps.ui.compose.overview.OverviewHeader
import app.aaps.ui.compose.overview.OverviewStatusSection
import app.aaps.ui.compose.overview.SmbState
import app.aaps.ui.compose.overview.chips.CobUiState
import app.aaps.ui.compose.overview.chips.InsulinDirection
import app.aaps.ui.compose.overview.chips.InsulinNowUiState
import app.aaps.ui.compose.overview.chips.IobUiState
import app.aaps.ui.compose.overview.chips.SensitivityUiState
import app.aaps.ui.compose.overview.graphs.BgInfoUiState
import app.aaps.ui.compose.overview.headerLayout
import app.aaps.ui.compose.overview.statusLights.StatusItem
import app.aaps.ui.compose.profileManagement.ProfileCarouselCard
import app.aaps.ui.compose.tempTarget.TempTargetCarouselCard
import app.aaps.ui.compose.treatmentDialog.TreatmentDialogContent
import app.aaps.ui.compose.treatmentDialog.TreatmentDialogUiState
import app.aaps.ui.compose.wizardDialog.WizardDialogContent
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import java.util.Locale
import kotlin.math.sin
import kotlin.test.Test

/**
 * Draws the screens that the Glass style wave 2 changed into PNG files: the overview header, the dose
 * dialogs, the carousels, the AIMI dashboard cards, Config Builder cards, the floating toolbar and the
 * time range picker. Each in glass light, glass dark, classic and classic dark.
 *
 * Like [GlassSnapshotTest] it writes nothing unless `AAPS_SNAPSHOT_DIR` names a folder, and it checks
 * nothing. The numbers on the screens are made up.
 */
class GlassScreensSnapshotTest {

    private val dateUtil: DateUtil = SnapshotSupport.fake(DateUtil::class.java, mapOf("now" to { _ -> NOW }))
    private val profileUtil: ProfileUtil = SnapshotSupport.fake(
        ProfileUtil::class.java,
        mapOf(
            "fromMgdlToStringInUnits" to { _ -> "110 mg/dL" },
            "getUnits" to { _ -> GlucoseUnit.MGDL }
        )
    )

    /** Every method that gives a string formats its first number with one decimal. */
    private val decimalFormatter: DecimalFormatter = SnapshotSupport.fake(
        DecimalFormatter::class.java,
        DecimalFormatter::class.java.methods
            .filter { it.returnType == String::class.java }
            .associate { method -> method.name to { args: Array<out Any?> -> String.format(Locale.US, "%.1f", (args.firstOrNull() as? Number)?.toDouble() ?: 0.0) } }
    )

    @Test
    fun drawSnapshots() {
        val dir = SnapshotSupport.outDir() ?: return
        SnapshotSupport.registerStrings()
        SnapshotSupport.renderAll(
            dir,
            listOf(
                "overview" to { Locals { OverviewScreen(problem = false) } },
                "overview-problem" to { Locals { OverviewScreen(problem = true) } },
                "overview-layouts" to { Locals { HeaderLayoutsScreen() } },
                "treatment-dialog" to { Locals { TreatmentDialog() } },
                "insulin-dialog" to { Locals { InsulinDialog() } },
                "carbs-dialog" to { Locals { CarbsDialog() } },
                "carousels" to { Locals { CarouselsScreen() } },
                "aimi-dashboard" to { Locals { AimiDashboardScreen() } },
                "config-builder" to { Locals { ConfigBuilderScreen() } },
                "toolbar-timerange" to { Locals { ToolbarScreen() } },
            )
        )
        // The calculator is long: drawn taller so its result card is on the picture.
        SnapshotSupport.renderAll(dir, listOf("wizard-dialog" to { Locals { WizardDialog() } }), heightDp = WIZARD_HEIGHT_DP)
    }

    @Composable
    private fun Locals(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil) { content() }
    }

    @Composable
    private fun Screen(title: String, content: @Composable (PaddingValues) -> Unit) {
        Scaffold(
            topBar = {
                AapsTopAppBar(
                    title = { Text(title) },
                    navigationIcon = { IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } }
                )
            },
            containerColor = MaterialTheme.colorScheme.background,
            content = content
        )
    }

    private fun bgData(value: Double, range: BgRange, outdated: Boolean = false) = BgInfoData(
        bgValue = value,
        bgText = value.toInt().toString(),
        bgRange = range,
        isOutdated = outdated,
        timestamp = NOW - 60_000L,
        trendArrow = TrendArrow.FORTY_FIVE_UP,
        trendDescription = "Rising",
        delta = 4.0,
        deltaText = "+4",
        shortAvgDelta = 3.5,
        shortAvgDeltaText = "+3.5",
        longAvgDelta = 2.0,
        longAvgDeltaText = "+2.0"
    )

    private val insulinNow = InsulinNowUiState(direction = InsulinDirection.MORE, rateText = "0.95 U/h", smbText = "+0.4 U")
    private val sensitivity = SensitivityUiState(dialogText = "Insulin works as your profile expects.", ratio = 1.0, hasData = true)
    private val tempTargetText = "110 mg/dL"

    private val iob = IobUiState(text = "2.40 U", iobTotal = 2.4)
    private val cob = CobUiState(text = "18 g", cobValue = 18.0)

    @Composable
    private fun Header(layout: HeaderLayout, problem: Boolean, bg: BgInfoData = bgData(124.0, BgRange.IN_RANGE)) {
        OverviewHeader(
            layout = layout,
            runningMode = if (problem) RM.Mode.SUSPENDED_BY_USER else RM.Mode.CLOSED_LOOP,
            runningModeText = if (problem) "Suspended" else "Closed loop",
            runningModeRemaining = if (problem) "25 min" else "",
            runningModeSceneManaged = false,
            sceneRunning = false,
            smbState = SmbState.ON,
            profileName = if (problem) "" else "Default",
            isProfileModified = false,
            profileProgress = 0f,
            tempTargetText = tempTargetText,
            tempTargetState = TempTargetChipState.Active,
            tempTargetProgress = 0.4f,
            tempTargetReason = TT.Reason.EATING_SOON,
            onOpenScenes = {},
            insulinNow = insulinNow,
            iobUiState = iob,
            cobUiState = cob,
            sensitivityUiState = sensitivity,
            onNavigate = {},
            onTbrChipClick = {},
            onIobChipClick = {},
            commandsAllowed = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 8.dp),
            horizontalPadding = 8.dp,
            pluginBadge = if (problem) PluginStatusBadge(level = PluginStatusLevel.WARNING, badgeCount = 2, statusMessage = "2 notes") else null,
            bg = { BgInfoSection(bgInfo = bg, timeAgoText = "1 min") }
        )
    }

    private fun status(label: String, age: String, level: String?, ageStatus: StatusLevel = StatusLevel.NORMAL) =
        StatusItem(label = label, age = age, ageStatus = ageStatus, level = level, levelStatus = StatusLevel.NORMAL, icon = Icons.Filled.Circle)

    /** The stacked phone overview, without the graphs (they need the real graph view model). */
    @Composable
    private fun OverviewScreen(problem: Boolean) {
        Screen("AAPS") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
            ) {
                OverviewBannerCard(
                    icon = Icons.Filled.Restaurant,
                    color = AapsTheme.generalColors.adjusted,
                    title = "Eat in 12 min",
                    lines = listOf("Started 8 min ago"),
                    progress = 0.4f,
                    actions = { TextButton(onClick = {}) { Text("Stop") } }
                )
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val bg = if (problem) bgData(62.0, BgRange.LOW) else bgData(124.0, BgRange.IN_RANGE)
                    Header(layout = headerLayout(maxWidth, insulinNow, tempTargetText, sensitivity), problem = problem, bg = bg)
                }
                OverviewStatusSection(
                    sensorStatus = status("Sensor", "3d5h", "82%", StatusLevel.WARNING),
                    insulinStatus = status("Insulin", "16h", "124 U"),
                    cannulaStatus = status("Cannula", "16h", null),
                    batteryStatus = status("Battery", "2d7h", "68%"),
                    showFill = true,
                    showPumpBatteryChange = true,
                    onNavigate = {},
                    statusLightsDef = PreferenceSubScreenDef(key = "snapshot", title = TextRef.Literal("Status lights")),
                    expanded = false,
                    onExpandedChange = {}
                )
            }
        }
    }

    /** The three phone header layouts one under the other, to see where the glass card edge falls. */
    @Composable
    private fun HeaderLayoutsScreen() {
        Screen("AAPS") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
            ) {
                Header(layout = HeaderLayout.CHIPS_BESIDE_BG, problem = false)
                Header(layout = HeaderLayout.UNDER_BG, problem = true, bg = bgData(212.0, BgRange.HIGH))
            }
        }
    }

    private val dialogBg = BgInfoUiState(bgInfo = bgData(124.0, BgRange.IN_RANGE), timeAgoText = "1 min ago")

    @Composable
    private fun TreatmentDialog() {
        TreatmentDialogContent(
            uiState = TreatmentDialogUiState(insulin = 2.4, carbs = 30, maxInsulin = 10.0, maxCarbs = 100, bolusStep = 0.1),
            bgInfo = dialogBg,
            iob = iob,
            cob = cob,
            bolusFormat = NumberFormat.DECIMAL_1,
            onInsulinChange = {},
            onCarbsChange = {},
            onNavigateBack = {},
            onConfirmClick = {}
        )
    }

    @Composable
    private fun InsulinDialog() {
        InsulinDialogContent(
            uiState = InsulinDialogUiState(
                insulin = 2.5,
                selectedIcfg = null,
                insulins = ArrayList(),
                maxInsulin = 10.0,
                bolusStep = 0.1,
                insulinButtonIncrement1 = 0.5,
                insulinButtonIncrement2 = 1.0,
                insulinButtonIncrement3 = 2.0,
                showNotesFromPreferences = true
            ),
            bgInfo = BgInfoUiState(bgInfo = bgData(62.0, BgRange.LOW), timeAgoText = "1 min ago"),
            iob = iob,
            cob = cob,
            dateString = "06/12/2026",
            timeString = "14:30",
            bolusFormat = NumberFormat.DECIMAL_1,
            formatAmount = { NumberFormat.DECIMAL_1.format(it) },
            onEatingSoonChange = {},
            onRecordOnlyChange = {},
            onInsulinChange = {},
            onAddInsulin = {},
            onTimeOffsetChange = {},
            onNotesChange = {},
            onDateClick = {},
            onTimeClick = {},
            onSettingsClick = null,
            onNavigateBack = {},
            onConfirmClick = {},
            onInsulinTypeSelect = {}
        )
    }

    @Composable
    private fun CarbsDialog() {
        CarbsDialogContent(
            uiState = CarbsDialogUiState(
                carbs = 15,
                maxCarbs = 100,
                carbsButtonIncrement1 = 5,
                carbsButtonIncrement2 = 10,
                carbsButtonIncrement3 = 20,
                showNotesFromPreferences = true,
                showBolusReminder = true
            ),
            bgInfo = BgInfoUiState(bgInfo = bgData(212.0, BgRange.HIGH, outdated = true), timeAgoText = "25 min ago"),
            iob = iob,
            cob = cob,
            dateString = "06/12/2026",
            timeString = "14:30",
            onHypoChange = {},
            onEatingSoonChange = {},
            onActivityChange = {},
            onCarbsChange = {},
            onAddCarbs = {},
            onTimeOffsetChange = {},
            onAlarmChange = {},
            onDurationChange = {},
            onBolusReminderChange = {},
            onNotesChange = {},
            onDateClick = {},
            onTimeClick = {},
            onSettingsClick = {},
            onNavigateBack = {},
            onConfirmClick = {}
        )
    }

    @Composable
    private fun WizardDialog() {
        WizardDialogContent(
            uiState = WizardDialogUiState(
                initialized = true,
                bg = 156.0,
                carbs = 45,
                maxCarbs = 100,
                maxBolus = 10.0,
                profileNames = listOf("Default", "Sport"),
                carbsButtonIncrement1 = 5,
                carbsButtonIncrement2 = 10,
                carbsButtonIncrement3 = 20,
                calculationExpanded = true,
                insulinFromBG = 0.6,
                insulinFromCarbs = 4.5,
                insulinFromBolusIOB = -1.2,
                insulinFromBasalIOB = -0.3,
                totalInsulin = 3.6,
                totalBeforePercentage = 3.6,
                insulinAfterConstraints = 3.6,
                isf = 50.0,
                ic = 10.0,
                totalIOB = 1.5,
                targetBGLow = 100.0,
                targetBGHigh = 110.0,
                hasResult = true,
                okVisible = true,
                effectiveCarbs = 45,
                hasBgData = true,
                bgAgeMinutes = 1
            ),
            decimalFormatter = decimalFormatter,
            unitsLabel = "mg/dL",
            onBgChange = {},
            onCarbsChange = {},
            onAddCarbs = {},
            onCarbsTypeChange = {},
            onPercentageChange = {},
            onDirectCorrectionChange = {},
            onCarbTimeChange = {},
            onNotesChange = {},
            onProfileSelect = {},
            onBgToggle = {},
            onTTToggle = {},
            onTrendToggle = {},
            onIOBToggle = {},
            onCOBToggle = {},
            onAlarmToggle = {},
            onCalculationExpandToggle = {},
            onNavigateBack = {},
            onConfirmClick = {},
            onSettingsClick = {}
        )
    }

    @Composable
    private fun CarouselsScreen() {
        Screen("Profiles and targets") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ProfileCarouselCard(
                    profileName = "Default",
                    basalSum = 18.4,
                    isActive = true,
                    hasErrors = false,
                    pumpIncompatible = false,
                    activeProfileSwitch = null,
                    nextProfileName = null,
                    formatBasalSum = { "18.4 U" },
                    modifier = Modifier.fillMaxWidth()
                )
                ProfileCarouselCard(
                    profileName = "Weekend",
                    basalSum = 17.1,
                    isActive = false,
                    hasErrors = false,
                    pumpIncompatible = false,
                    activeProfileSwitch = null,
                    nextProfileName = null,
                    formatBasalSum = { "17.1 U" },
                    modifier = Modifier.fillMaxWidth()
                )
                ProfileCarouselCard(
                    profileName = "Broken",
                    basalSum = 0.0,
                    isActive = false,
                    hasErrors = true,
                    pumpIncompatible = false,
                    activeProfileSwitch = null,
                    nextProfileName = null,
                    formatBasalSum = { "0.0 U" },
                    modifier = Modifier.fillMaxWidth()
                )
                TempTargetCarouselCard(
                    preset = null,
                    activeTT = TT(timestamp = NOW - 10 * 60_000L, reason = TT.Reason.HYPOGLYCEMIA, highTarget = 140.0, lowTarget = 140.0, duration = 30 * 60_000L),
                    isSelected = false,
                    units = GlucoseUnit.MGDL,
                    modifier = Modifier.fillMaxWidth()
                )
                TempTargetCarouselCard(
                    preset = TTPreset(id = "p1", name = null, displayName = "Eating soon", reason = TT.Reason.EATING_SOON, targetValue = 90.0, duration = 45 * 60_000L),
                    activeTT = null,
                    isSelected = true,
                    units = GlucoseUnit.MGDL,
                    modifier = Modifier.fillMaxWidth()
                )
                TempTargetCarouselCard(
                    preset = TTPreset(id = "p2", name = null, displayName = "Activity", reason = TT.Reason.ACTIVITY, targetValue = 140.0, duration = 60 * 60_000L),
                    activeTT = null,
                    isSelected = false,
                    units = GlucoseUnit.MGDL,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    private val cardStrings = DashboardCardStrings(
        unavailableShort = "--",
        adjustmentsTitle = "Adjustments",
        pumpReservoir = "Reservoir",
        pumpReservoirA11y = "Reservoir",
        pumpSite = "Site",
        pumpSiteA11y = "Site",
        pumpSensor = "Sensor",
        pumpSensorA11y = "Sensor",
        noAdjustments = "No adjustments",
        runLoop = "Run loop",
        statsButton = "Stats",
        range6h = "6 h",
        range12h = "12 h",
        range18h = "18 h",
        range24h = "24 h",
        treatmentsLabel = "Treatments",
        notificationsCompactHeader = "Notifications",
        snooze = "Snooze",
        stagingTitleWarmup = "Warm-up",
        stagingWarmupCountdown = "%s",
        stagingTitleSettling = "Settling",
        stagingReadings = "%d readings",
        stagingReady = "Ready",
        stagingPromoteButton = "Use this sensor",
    )

    @Composable
    private fun AimiDashboardScreen() {
        val scheme = MaterialTheme.colorScheme
        val inRange = AapsTheme.generalColors.bgInRange
        Screen("AIMI") { padding -> Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DashboardCircleTopCompose(
                state = DashboardHeroUiState(
                    glucoseText = "124",
                    glucoseColorArgb = inRange.toArgb(),
                    trendArrow = HeroTrendArrow.UP,
                    trendDescription = "Rising",
                    deltaText = "+4",
                    iobText = "2.40 U",
                    cobText = "COB: 18 g",
                    loopStatusText = "Closed loop",
                    timeAgo = "1 min",
                    isGlucoseActual = true,
                    glucoseMgdl = 124,
                    reservoirText = "124 U",
                    infusionAgeText = "16 h",
                    pumpBatteryText = "68 %",
                    sensorAgeText = "3d5h",
                    stepsText = "4 210",
                    hrText = "72",
                    tbrRateText = "0.95 U/h",
                    tbrRateCompactText = "0.95",
                    heroRingState = GlucoseHeroUiState(
                        mainText = "124",
                        subLeftText = "mg/dL",
                        subRightText = "+4",
                        ringColorArgb = inRange.toArgb(),
                        centerTextColorArgb = scheme.onSurface.toArgb(),
                        subTextColorArgb = scheme.onSurfaceVariant.toArgb(),
                        surfaceColorArgb = scheme.surface.toArgb(),
                        telemetryProgress = 0.7f,
                        telemetryColorArgb = scheme.primary.toArgb()
                    )
                ),
                strings = DashboardHeroStrings(
                    aimiContext = "Context",
                    warmupA11y = "Warm-up",
                    metricsOverflowA11y = "More",
                    metricsModeSimple = "Simple",
                    metricsModeExtended = "Extended",
                    stepsLabel = "Steps",
                    iobLabel = "IOB",
                    hrLabel = "HR",
                    tbrLabel = "TBR",
                    sensorBadgeShort = { it },
                    sensorDialogTitle = "Sensor",
                    cgmSmoothingChipTwo = { a, b -> "$a $b" },
                    cgmSmoothingDialogTitle = "Smoothing",
                    heroStatusSensorLine = { it },
                    aimiAdaptationLabel = "Adaptation",
                    insightsLine = { a, b, c -> "$a $b $c" },
                    pulseLine = { a, b -> "$a $b" }
                ),
                colors = DashboardHeroColors(
                    chipBorder = scheme.outlineVariant,
                    metricAttention = scheme.error,
                    metricInfo = scheme.primary,
                    chipBorderWarning = scheme.tertiary
                ),
                cardStrings = cardStrings,
                extendedMetrics = true,
                onExtendedMetricsChanged = {},
                showAimiPulse = false,
                auditorContent = {},
                onPromoteStaging = {},
                onToast = {},
                onShowDialog = { _, _ -> },
                quickActionsStrings = QuickActionsStrings(
                    advisorLabel = "Advisor",
                    advisorContentDescription = "Advisor",
                    advisorAnnounced = "Advisor",
                    adjustLabel = "Adjust",
                    adjustContentDescription = "Adjust",
                    adjustAnnounced = "Adjust",
                    mealLabel = "Meal",
                    mealContentDescription = "Meal",
                    mealAnnounced = "Meal",
                    contextLabel = "Context",
                    contextContentDescription = "Context",
                    contextAnnounced = "Context"
                )
            )
            DashboardGraphComposeCard(
                state = DashboardGraphCardUiState(
                    renderInput = DashboardGraphRenderInput(
                        fromTimeEpochMs = NOW - GRAPH_SPAN_MS,
                        toTimeEpochMs = NOW + GRAPH_SPAN_MS / 6,
                        nowEpochMs = NOW,
                        targetLowMgdl = 70.0,
                        targetHighMgdl = 180.0,
                        points = (0..72).map { i -> DashboardGraphPoint(NOW - GRAPH_SPAN_MS + i * 5 * 60_000L, 130.0 + 50.0 * sin(i / 9.0)) }
                    ),
                    statusSummary = "6 h",
                    freshnessText = "1 min ago",
                    freshnessLevel = GraphFreshnessLevel.FRESH,
                    yAxisLabels = listOf("250", "180", "70"),
                    tickLabels = listOf("09:00", "11:00", "13:00", "15:00")
                ),
                strings = DashboardGraphCardStrings(
                    graphHeader = "Glucose",
                    bloodGlucoseA11y = "Glucose graph",
                    scenarioFloorLabel = "Floor",
                    scenarioBestLabel = "Best",
                    predictionShort = "Pred",
                    predictionIobLabel = "IOB",
                    predictionCobLabel = "COB",
                    predictionAbsorbedCobLabel = "aCOB",
                    predictionUamLabel = "UAM",
                    predictionZeroTempLabel = "ZT",
                    smbLegend = "SMB",
                    tbrLegend = "TBR",
                    scenarioNearBgHint = "",
                    smbToast = { it },
                    statsButton = "Stats",
                    range6h = "6 h",
                    range12h = "12 h",
                    range18h = "18 h",
                    range24h = "24 h",
                    treatmentsLabel = "Treatments"
                )
            )
            DashboardAdjustmentComposeCard(
                state = DashboardAdjustmentCardUiState(
                    glycemiaLine = "BG 124 mg/dL, +4",
                    predictionLine = "In 30 min: 136 mg/dL",
                    iobActivityLine = "IOB 2.40 U, activity 0.02",
                    decisionLine = "SMB 0.40 U",
                    modeLine = "Meal mode off",
                    pumpReservoirPlain = "124 U",
                    pumpSitePlain = "16 h",
                    pumpSensorPlain = "3d5h",
                    safetyLine = "Max IOB 8.0 U",
                    adjustments = listOf("ISF x1.10", "Basal x0.90"),
                    onOpenAdjustmentDetails = {},
                    onRunLoopRequested = {}
                ),
                strings = cardStrings
            )
        } }
    }

    private fun plugin(name: String, enabled: Boolean, description: String) = ConfigPluginUiModel(
        id = name,
        name = name,
        description = description,
        composeIcon = null,
        isEnabled = enabled,
        canToggle = true,
        showPreferences = true,
        hasContent = true
    )

    @Composable
    private fun ConfigBuilderScreen() {
        Screen("Config Builder") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("APS", style = MaterialTheme.typography.titleSmall)
                ConfigPluginCard(plugin("OpenAPS AIMI", true, "The AIMI algorithm"), SelectionMode.SINGLE_SELECT, {}, {}, {})
                ConfigPluginCard(plugin("OpenAPS SMB", false, "The oref1 algorithm"), SelectionMode.SINGLE_SELECT, {}, {}, {})
                Spacer(Modifier.height(8.dp))
                Text("Synchronization", style = MaterialTheme.typography.titleSmall)
                ConfigPluginCard(plugin("Nightscout", true, "Upload to Nightscout"), SelectionMode.MULTI_SELECT, {}, {}, {})
                ConfigPluginCard(plugin("Tidepool", false, "Upload to Tidepool"), SelectionMode.MULTI_SELECT, {}, {}, {})
            }
        }
    }

    @Composable
    private fun ToolbarScreen() {
        Screen("Automation") { padding ->
            Box(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                Column(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TimeRangePicker(label = "Active between", startSeconds = 8 * 3600, endSeconds = 22 * 3600, onStartChange = {}, onEndChange = {})
                    repeat(8) { index -> Text("List row ${index + 1}: text under the toolbar must not show through", style = MaterialTheme.typography.bodyLarge) }
                }
                AapsFloatingToolbar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 360.dp)
                ) {
                    IconButton(onClick = {}) { Icon(Icons.Filled.Edit, contentDescription = "Edit") }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = {}) { Icon(Icons.Filled.Share, contentDescription = "Share") }
                    IconButton(onClick = {}) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
                }
            }
        }
    }

    private companion object {

        /** A fixed instant, so every run draws the same. */
        const val NOW = 1_780_000_000_000L
        const val GRAPH_SPAN_MS = 6 * 60 * 60_000L
        const val WIZARD_HEIGHT_DP = 1500
    }
}
