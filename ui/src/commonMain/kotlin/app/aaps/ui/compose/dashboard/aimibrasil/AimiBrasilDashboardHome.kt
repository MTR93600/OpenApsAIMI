package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.source.CgmWarmupStatus
import app.aaps.core.ui.compose.LocalClientRole
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.ui.compose.notificationsSheet.NotificationBottomSheet
import app.aaps.ui.compose.notificationsSheet.NotificationFab
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.statusLights.StatusViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

private val NOTIFICATION_FAB_BOTTOM = 68.dp
private val NOTIFICATION_FAB_CLEARANCE = 124.dp

@Composable
fun AimiBrasilDashboardHome(
    graphViewModel: GraphViewModel,
    chipsViewModel: ChipsViewModel,
    statusViewModel: StatusViewModel,
    notifications: List<AapsNotification>,
    onDismissNotification: (AapsNotification) -> Unit,
    onNotificationActionClick: (AapsNotification) -> Unit,
    availablePluginClassNames: Set<String>,
    bgSourcePluginClassName: String?,
    commandsAllowed: Boolean,
    onNavigate: (NavigationRequest) -> Unit,
    onOpenActions: () -> Unit,
    modifier: Modifier = Modifier,
    externalStepsFlow: Flow<AimiBrStepsToday?> = emptyFlow(),
    cgmWarmupStatus: StateFlow<CgmWarmupStatus?>? = null,
    homeViewModel: AimiBrHomeViewModel = metroViewModel(),
) {
    val hasAimiPlugin: Boolean = availablePluginClassNames.isNotEmpty() || bgSourcePluginClassName != null
    val effectiveCommandsAllowed: Boolean = commandsAllowed && (hasAimiPlugin || commandsAllowed)

    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val decimalFormatter = LocalDecimalFormatter.current
    val isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val bgInfoState by graphViewModel.bgInfoState.collectAsStateWithLifecycle()
    val nowMs by graphViewModel.nowTimestamp.collectAsStateWithLifecycle()
    val noCgmWarmup = remember { MutableStateFlow<CgmWarmupStatus?>(null) }
    val cgmWarmup by (cgmWarmupStatus ?: noCgmWarmup).collectAsStateWithLifecycle()
    val iobState by chipsViewModel.iobUiState.collectAsStateWithLifecycle()
    val statusLights by statusViewModel.uiState.collectAsStateWithLifecycle()
    val homeStatus by homeViewModel.status.collectAsStateWithLifecycle()
    val externalSteps by externalStepsFlow.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(externalSteps) { homeViewModel.onExternalStepsToday(externalSteps) }

    val treatmentData by graphViewModel.treatmentGraphFlow.collectAsStateWithLifecycle()
    val bgInfo = bgInfoState.bgInfo
    val liveBgText = homeStatus.liveBgText
    val liveBgTs = homeStatus.liveBgTimestampMs
    val useLiveBg = liveBgText != null && liveBgTs != null && (bgInfo == null || liveBgTs > bgInfo.timestamp)

    val effectiveTimestamp = if (useLiveBg) liveBgTs else bgInfo?.timestamp
    val deltaValue: String = bgInfo?.shortAvgDeltaText?.takeIf { bgInfo.shortAvgDelta?.isFinite() == true }
        ?: bgInfo?.deltaText ?: "--"
    val deltaText: String = "\u0394 $deltaValue"
    val iobTotal = iobState.iobTotal.takeIf { iobState.text.isNotEmpty() }
    val iobText: String? = iobTotal?.let {
        val formatted = decimalFormatter.to2Decimal(it)
        if (it >= 0) "$formatted U" else "$formatted U"
    }
    val timeAgo: String = effectiveTimestamp?.let { dateUtil.minAgoShort(it) } ?: ""

    val baseState: AimiBrUiState = buildAimiBrUiState(
        bgInfo = bgInfo,
        timeAgo = timeAgo,
        deltaText = deltaText,
        unitText = profileUtil.units.displayLabel,
        iobText = iobText,
        bolusIobText = homeStatus.bolusIobText,
        basalIobText = homeStatus.basalIobText,
        cobText = homeStatus.activeCobText,
        lights = statusLights,
        homeStatus = homeStatus,
        treatmentData = treatmentData,
        warmup = cgmWarmup,
        nowMs = nowMs,
    )

    val state: AimiBrUiState = if (useLiveBg) {
        baseState.copy(
            currentBg = liveBgText,
            glucoseTimestampMs = liveBgTs,
            isGlucoseActual = (nowMs - liveBgTs) < 15 * 60_000L,
        )
    } else {
        baseState
    }

    val isMmol: Boolean = profileUtil.units == GlucoseUnit.MMOL
    val lowLine: Float = if (isMmol) 3.9f else 70f
    val highLine: Float = if (isMmol) 10.0f else 180f
    val currentBgValue: Float = remember(state.currentBg) {
        state.currentBg.replace(",", ".").toFloatOrNull() ?: 0f
    }

    val clientRole = LocalClientRole.current
    val commands = remember(onNavigate, effectiveCommandsAllowed, clientRole, bgSourcePluginClassName) {
        AimiBrNavigationCommands(
            onNavigate = onNavigate,
            commandsAllowed = effectiveCommandsAllowed,
            clientRole = clientRole,
            bgSourcePluginClassName = bgSourcePluginClassName,
        )
    }

    CompositionLocalProvider(LocalAimiBrHeroCommands provides commands) {
        AimiBrasilOverviewContent(
            graphViewModel = graphViewModel,
            state = state,
            currentBgValue = currentBgValue,
            lowLine = lowLine,
            highLine = highLine,
            isMmol = isMmol,
            isDark = isDark,
            nowMs = nowMs,
            onOpenActions = commands::openAimiV4,
            notifications = notifications,
            onDismissNotification = onDismissNotification,
            onNotificationActionClick = onNotificationActionClick,
            pumpStatus = homeStatus.pumpStatus,
            modifier = modifier,
        )
    }
}

@Composable
internal fun AimiBrasilOverviewContent(
    graphViewModel: GraphViewModel,
    state: AimiBrUiState,
    currentBgValue: Float,
    lowLine: Float,
    highLine: Float,
    isMmol: Boolean,
    isDark: Boolean,
    nowMs: Long,
    onOpenActions: () -> Unit,
    notifications: List<AapsNotification>,
    onDismissNotification: (AapsNotification) -> Unit,
    onNotificationActionClick: (AapsNotification) -> Unit,
    pumpStatus: AimiBrPumpStatusLine? = null,
    modifier: Modifier = Modifier,
) {
    val commands = LocalAimiBrHeroCommands.current
    var showNotificationSheet: Boolean by remember { mutableStateOf(false) }

    var visualStyle: AimiBrVisualStyle by remember {
        mutableStateOf(AimiBrPrefsStore.getVisualStyle())
    }
    var arrowStyle: AimiBrArrowStyle by remember {
        mutableStateOf(AimiBrPrefsStore.getArrowStyle())
    }
    var activeMetrics: List<AimiBrMetricItem> by remember {
        val savedIds = AimiBrPrefsStore.getActiveMetricIds()
        val initial = if (savedIds == null) {
            AimiBrMetricItem.defaultOrder
        } else {
            savedIds.mapNotNull { id -> AimiBrMetricItem.fromId(id) }
        }
        mutableStateOf(initial.take(8))
    }
    var activeSideButtons: List<AimiBrSideActionItem> by remember {
        val savedIds = AimiBrPrefsStore.getActiveSideButtonIds()
        val initial = if (savedIds == null) {
            AimiBrSideActionItem.defaultOrder
        } else {
            savedIds.mapNotNull { id -> AimiBrSideActionItem.entries.firstOrNull { it.id == id } }
        }
        mutableStateOf(initial)
    }
    var isImmersive: Boolean by remember {
        mutableStateOf(AimiBrPrefsStore.isImmersive())
    }
    var flatBorderless: Boolean by remember {
        mutableStateOf(AimiBrPrefsStore.getFlatBorderless())
    }

    val stale: Boolean = isBgStale(state.isGlucoseActual, state.glucoseTimestampMs, nowMs)
    val zone: AimiBrGlucoseZone = classifyAimiBrZone(currentBgValue, stale, lowLine, highLine, isMmol)
    val zonePalette: AimiBrZoneColors = zone.zoneColors()

    LaunchedEffect(isImmersive) {
        AimiBrImmersiveState.value = isImmersive
    }
    LaunchedEffect(zonePalette.glow, visualStyle) {
        AimiBrActiveZoneGlowState.value = zonePalette.glow
        AimiBrActiveStyleNameState.value = visualStyle.name
    }
    DisposableEffect(Unit) {
        onDispose { AimiBrImmersiveState.value = false }
    }

    val screenBg = when (visualStyle) {
        AimiBrVisualStyle.NEUTRAL -> if (isDark) {
            Brush.verticalGradient(listOf(Color(0xFF101318), Color(0xFF0A0C10), Color(0xFF12151C)))
        } else {
            Brush.verticalGradient(listOf(Color(0xFFE8ECF2), Color(0xFFDDE3EC), Color(0xFFF1F4F8)))
        }

        AimiBrVisualStyle.DYNAMIC_BG -> {
            val ringTint = zonePalette.core
            if (isDark) {
                Brush.verticalGradient(
                    listOf(
                        ringTint.copy(alpha = 0.11f),
                        Color(0xFF0A0D13),
                        ringTint.copy(alpha = 0.07f),
                    )
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        ringTint.copy(alpha = 0.09f),
                        Color(0xFFF8FAFC),
                        ringTint.copy(alpha = 0.06f),
                    )
                )
            }
        }

        AimiBrVisualStyle.LIQUID_GLASS -> if (isDark) {
            Brush.verticalGradient(listOf(Color(0xFF0C1220), Color(0xFF070B14), Color(0xFF101729)))
        } else {
            Brush.verticalGradient(listOf(Color(0xFFE0F2FE), Color(0xFFDBEAFE), Color(0xFFF0F9FF)))
        }
    }

    val statusBarTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val columnScrollModifier = if (isImmersive) {
        Modifier
    } else {
        Modifier.verticalScroll(rememberScrollState())
    }

    Box(modifier = modifier.fillMaxSize().background(screenBg)) {
        if (visualStyle == AimiBrVisualStyle.LIQUID_GLASS) {
            AimiBrLiquidBackdrop(
                isDark = isDark,
                zoneGlow = zonePalette.glow,
                modifier = Modifier.matchParentSize()
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(columnScrollModifier)
                .padding(
                    start = 8.dp,
                    end = 8.dp,
                    top = statusBarTopInset + (if (isImmersive) 6.dp else 10.dp),
                    bottom = navBarBottomInset + (if (isImmersive) 62.dp else 10.dp),
                ),
            verticalArrangement = Arrangement.spacedBy(if (isImmersive) 6.dp else 8.dp),
        ) {
            AimiBrasilStatusCard(
                state = state,
                pumpStatus = pumpStatus,
                isDark = isDark,
                nowMs = nowMs,
                commands = commands,
                onOpenTools = onOpenActions,
                currentBgValue = currentBgValue,
                lowLine = lowLine,
                highLine = highLine,
                isMmol = isMmol,
                onOpenMealAdvisor = commands::openMealAdvisor,
                onOpenAimiContext = commands::openAimiContext,
                visualStyle = visualStyle,
                onChangeVisualStyle = {
                    visualStyle = it
                    AimiBrPrefsStore.setVisualStyle(it)
                },
                arrowStyle = arrowStyle,
                onChangeArrowStyle = {
                    arrowStyle = it
                    AimiBrPrefsStore.setArrowStyle(it)
                },
                activeMetrics = activeMetrics,
                onChangeActiveMetrics = {
                    val limited = it.take(8)
                    activeMetrics = limited
                    AimiBrPrefsStore.setActiveMetricIds(limited.map { m -> m.id })
                },
                activeSideButtons = activeSideButtons,
                onChangeActiveSideButtons = {
                    activeSideButtons = it
                    AimiBrPrefsStore.setActiveSideButtonIds(it.map { s -> s.id })
                },
                isImmersive = isImmersive,
                onToggleImmersive = {
                    val next = !isImmersive
                    isImmersive = next
                    AimiBrPrefsStore.setImmersive(next)
                },
                flatBorderless = flatBorderless,
                onToggleBorderless = {
                    val next = !flatBorderless
                    flatBorderless = next
                    AimiBrPrefsStore.setFlatBorderless(next)
                },
            )

            val graphSurfaceModifier = Modifier
                .fillMaxWidth()
                .then(if (isImmersive) Modifier.weight(1f) else Modifier)
                .aimiBrSurface(
                    isDark = isDark,
                    style = visualStyle,
                    zoneAccent = zonePalette.core,
                    radius = 20.dp,
                    flatBorderless = flatBorderless
                )
                .padding(6.dp)

            AimiBrGlucoseGraphCard(
                graphViewModel = graphViewModel,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zonePalette.glow,
                nowMs = nowMs,
                fillAvailableHeight = isImmersive,
                flatBorderless = flatBorderless,
                modifier = graphSurfaceModifier
            )

            if (!isImmersive && notifications.isNotEmpty()) {
                Spacer(modifier = Modifier.height(NOTIFICATION_FAB_CLEARANCE))
            }
        }

        NotificationFab(
            notificationCount = notifications.size,
            highestLevel = notifications.minByOrNull { it.level.ordinal }?.level,
            onClick = { showNotificationSheet = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = navBarBottomInset + NOTIFICATION_FAB_BOTTOM),
        )
    }

    if (showNotificationSheet && notifications.isNotEmpty()) {
        NotificationBottomSheet(notifications, { showNotificationSheet = false }, onDismissNotification, onNotificationActionClick)
    }
}