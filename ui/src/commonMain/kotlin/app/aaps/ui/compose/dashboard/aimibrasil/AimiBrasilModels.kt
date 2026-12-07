package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.source.CgmWarmupStatus
import app.aaps.core.keys.interfaces.ClientRole
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.ui.compose.overview.statusLights.StatusUiState

private const val NO_VALUE = "--"
private const val STALE_THRESHOLD_MS = 15 * 60_000L

@Suppress("SpellCheckingInspection")
private const val AIMI_PLUGIN_CLASS_NAME = "OpenAPSAIMIPlugin"
private const val AIMI_PROFILE_ADVISOR_SCREEN_KEY = "aimi_profile_advisor_compose"
private const val AIMI_MEAL_ADVISOR_SCREEN_KEY = "aimi_meal_advisor_compose"
private const val AIMI_CONTEXT_SCREEN_KEY = "aimi_context_compose"

internal fun isBgStale(isGlucoseActual: Boolean, glucoseTimestampMs: Long?, nowMs: Long): Boolean {
    if (!isGlucoseActual) return true
    val ts = glucoseTimestampMs ?: return true
    return (nowMs - ts) > STALE_THRESHOLD_MS
}

internal enum class AimiBrGlucoseZone {
    VERY_LOW,
    LOW,
    IN_RANGE,
    HIGH,
    VERY_HIGH,
    NO_DATA
}

internal data class AimiBrZoneColors(val core: Color, val deep: Color, val glow: Color, val border: Color)

internal fun AimiBrGlucoseZone.zoneColors(): AimiBrZoneColors = when (this) {
    AimiBrGlucoseZone.VERY_LOW -> AimiBrZoneColors(Color(0xFFD32F2F), Color(0xFF7F0000), Color(0xFFFF1744), Color(0xFFFF8A80))
    AimiBrGlucoseZone.LOW -> AimiBrZoneColors(Color(0xFFE53935), Color(0xFF8E0000), Color(0xFFFF5252), Color(0xFFFFCDD2))
    AimiBrGlucoseZone.IN_RANGE -> AimiBrZoneColors(Color(0xFF1B8A5A), Color(0xFF0A472C), Color(0xFF00E676), Color(0xFFA5D6A7))
    AimiBrGlucoseZone.HIGH -> AimiBrZoneColors(Color(0xFFD48817), Color(0xFF7A4900), Color(0xFFFFB300), Color(0xFFFFE082))
    AimiBrGlucoseZone.VERY_HIGH -> AimiBrZoneColors(Color(0xFFE65100), Color(0xFF872600), Color(0xFFFF9100), Color(0xFFFFCC80))
    AimiBrGlucoseZone.NO_DATA -> AimiBrZoneColors(Color(0xFF455A64), Color(0xFF1C313A), Color(0xFF90A4AE), Color(0xFFCFD8DC))
}

internal fun classifyAimiBrZone(bg: Float, stale: Boolean, low: Float, high: Float, isMmol: Boolean): AimiBrGlucoseZone {
    if (stale || bg <= 0f || !bg.isFinite()) return AimiBrGlucoseZone.NO_DATA
    val vLow = if (isMmol) 0.8f else 15f
    val vHigh = if (isMmol) 2.2f else 40f
    return when {
        bg < low - vLow -> AimiBrGlucoseZone.VERY_LOW
        bg < low -> AimiBrGlucoseZone.LOW
        bg <= high -> AimiBrGlucoseZone.IN_RANGE
        bg <= high + vHigh -> AimiBrGlucoseZone.HIGH
        else -> AimiBrGlucoseZone.VERY_HIGH
    }
}

data class AimiBrUiState(
    val currentBg: String = "--",
    val unit: String = "mg/dL",
    val glucoseRange: BgRange? = null,
    val deltaText: String = "",
    val trendArrow: TrendArrow? = null,
    val timeAgo: String = "--",
    val insulinAge: String = "--",
    val insulinAgeStatus: StatusLevel = StatusLevel.UNSPECIFIED,
    val insulinLabel: String? = null,
    val cannulaAge: String = "--",
    val cannulaAgeStatus: StatusLevel = StatusLevel.UNSPECIFIED,
    val cannulaLabel: String? = null,
    val batteryAge: String = "--",
    val batteryAgeStatus: StatusLevel = StatusLevel.UNSPECIFIED,
    val batteryLabel: String? = null,
    val sensorAge: String = "--",
    val sensorAgeStatus: StatusLevel = StatusLevel.UNSPECIFIED,
    val sensorLabel: String? = null,
    val loopMode: RM.Mode = RM.Mode.CLOSED_LOOP,
    val loopStatusText: String? = null,
    val loopIsRunning: Boolean = true,
    val iobText: String = "--",
    val bolusIobText: String = "--",
    val basalIobText: String = "--",
    val isTempTargetActive: Boolean = false,
    val targetText: String = "--",
    val basalPercentText: String = "--",
    val basalRateText: String = "--",
    val stepsText: String = "--",
    val hrText: String = "--",
    val lastBolusText: String = "--",
    val lastCarbsText: String = "--",
    val activeCobText: String = "--",
    val profileName: String = "--",
    val isfText: String = "--",
    val isfInlineText: String = "--",
    val autosensRatioText: String = "--",
    val profileIsfText: String = "--",
    val variableIsfText: String = "--",
    val algorithmAutosensText: String = "--",
    val averageIsfText: String = "--",
    val tempTargetText: String = "--",
    val tempTargetRemainingText: String = "",
    val tir: AimiBrTir? = null,
    val warmup: CgmWarmupStatus? = null,
    val isGlucoseActual: Boolean = true,
    val glucoseTimestampMs: Long? = null,
)

data class AimiBrTir(
    val belowPct: Float,
    val inRangePct: Float,
    val abovePct: Float,
    val deltaVsYesterday: Int?,
)

data class AimiBrPumpStatusLine(
    val reservoirText: String,
    val unreachableText: String? = null,
    val siteAgeText: String? = null,
    val siteAgeWarning: Boolean = false,
    val sensorAgeText: String? = null,
    val sensorAgeWarning: Boolean = false,
)

internal interface AimiBrHeroCommands {
    fun openLoop()
    fun openLoopDashboard()
    fun openTarget()
    fun openFullTempTarget()
    fun openProfile()
    fun openCalculator()
    fun openInsulin()
    fun openPump()
    fun openCannula()
    fun openBattery()
    fun openBasal()
    fun openSensorInsert()
    fun openSensorQuality()
    fun openStatsScreen()
    fun openTreatmentsScreen()
    fun openBgSourceSettings()
    fun openMealAdvisor()
    fun openAimiContext()
    fun openAimiV4()
}

internal object NoopAimiBrHeroCommands : AimiBrHeroCommands {
    override fun openLoop() {}
    override fun openLoopDashboard() {}
    override fun openTarget() {}
    override fun openFullTempTarget() {}
    override fun openProfile() {}
    override fun openCalculator() {}
    override fun openInsulin() {}
    override fun openPump() {}
    override fun openCannula() {}
    override fun openBattery() {}
    override fun openBasal() {}
    override fun openSensorInsert() {}
    override fun openSensorQuality() {}
    override fun openStatsScreen() {}
    override fun openTreatmentsScreen() {}
    override fun openBgSourceSettings() {}
    override fun openMealAdvisor() {}
    override fun openAimiContext() {}
    override fun openAimiV4() {}
}

internal val LocalAimiBrHeroCommands = compositionLocalOf<AimiBrHeroCommands> { NoopAimiBrHeroCommands }

val AimiBrImmersiveState = mutableStateOf(false)
val AimiBrActiveZoneGlowState = mutableStateOf(Color(0xFF00E676))
val AimiBrActiveStyleNameState = mutableStateOf("NEUTRAL")

internal class AimiBrNavigationCommands(
    private val onNavigate: (NavigationRequest) -> Unit,
    private val commandsAllowed: Boolean,
    private val clientRole: ClientRole,
    private val bgSourcePluginClassName: String? = null,
) : AimiBrHeroCommands {

    private fun element(type: ElementType) = onNavigate(NavigationRequest.Element(type))

    override fun openLoop() = element(ElementType.RUNNING_MODE)
    override fun openLoopDashboard() = element(ElementType.LOOP)
    override fun openTarget() = element(ElementType.TEMP_TARGET_MANAGEMENT)
    override fun openFullTempTarget() = element(ElementType.TEMP_TARGET_MANAGEMENT)
    override fun openProfile() = element(ElementType.PROFILE_MANAGEMENT)
    override fun openCalculator() = element(ElementType.BOLUS_WIZARD)
    override fun openInsulin() = element(ElementType.INSULIN)
    override fun openPump() = element(ElementType.PUMP)
    override fun openCannula() = element(ElementType.CANNULA_CHANGE)
    override fun openBattery() = element(ElementType.PUMP)
    override fun openBasal() = element(ElementType.TEMP_BASAL)
    override fun openSensorInsert() = element(ElementType.SENSOR_INSERT)
    override fun openSensorQuality() = element(ElementType.STATISTICS)
    override fun openStatsScreen() = element(ElementType.STATISTICS)
    override fun openTreatmentsScreen() = element(ElementType.TREATMENTS)

    override fun openBgSourceSettings() {
        val pluginName = bgSourcePluginClassName?.takeIf { it.isNotBlank() } ?: return
        onNavigate(NavigationRequest.PluginPreferences(pluginKey = pluginName))
    }

    override fun openMealAdvisor() = onNavigate(
        NavigationRequest.PluginPreferences(
            pluginKey = AIMI_PLUGIN_CLASS_NAME,
            composeScreenKey = AIMI_MEAL_ADVISOR_SCREEN_KEY,
            requiredProtection = ProtectionCheck.Protection.BOLUS,
        )
    )

    override fun openAimiContext() = onNavigate(
        NavigationRequest.PluginPreferences(
            pluginKey = AIMI_PLUGIN_CLASS_NAME,
            composeScreenKey = AIMI_CONTEXT_SCREEN_KEY,
            requiredProtection = ProtectionCheck.Protection.BOLUS,
        )
    )

    override fun openAimiV4() = onNavigate(
        NavigationRequest.PluginPreferences(
            pluginKey = AIMI_PLUGIN_CLASS_NAME,
            composeScreenKey = AIMI_PROFILE_ADVISOR_SCREEN_KEY,
            requiredProtection = ProtectionCheck.Protection.BOLUS,
        )
    )
}

internal fun buildAimiBrUiState(
    bgInfo: BgInfoData?,
    timeAgo: String,
    deltaText: String,
    unitText: String,
    iobText: String?,
    bolusIobText: String? = null,
    basalIobText: String? = null,
    cobText: String? = null,
    lights: StatusUiState?,
    homeStatus: AimiBrHomeStatus?,
    treatmentData: TreatmentGraphData?,
    warmup: CgmWarmupStatus?,
    nowMs: Long,
): AimiBrUiState {
    val defaults = AimiBrUiState()
    return AimiBrUiState(
        currentBg = bgInfo?.bgText ?: defaults.currentBg,
        unit = unitText,
        glucoseRange = bgInfo?.bgRange,
        deltaText = deltaText,
        trendArrow = bgInfo?.trendArrow,
        timeAgo = timeAgo.ifEmpty { defaults.timeAgo },
        insulinAge = lights?.insulinStatus?.age ?: NO_VALUE,
        insulinAgeStatus = lights?.insulinStatus?.ageStatus ?: StatusLevel.UNSPECIFIED,
        insulinLabel = lights?.insulinStatus?.label,
        cannulaAge = lights?.cannulaStatus?.age ?: NO_VALUE,
        cannulaAgeStatus = lights?.cannulaStatus?.ageStatus ?: StatusLevel.UNSPECIFIED,
        cannulaLabel = lights?.cannulaStatus?.label,
        batteryAge = lights?.batteryStatus?.age ?: NO_VALUE,
        batteryAgeStatus = lights?.batteryStatus?.ageStatus ?: StatusLevel.UNSPECIFIED,
        batteryLabel = lights?.batteryStatus?.label,
        sensorAge = lights?.sensorStatus?.age ?: NO_VALUE,
        sensorAgeStatus = lights?.sensorStatus?.ageStatus ?: StatusLevel.UNSPECIFIED,
        sensorLabel = lights?.sensorStatus?.label,
        loopMode = homeStatus?.loopMode ?: RM.Mode.CLOSED_LOOP,
        loopStatusText = homeStatus?.loopStatusText,
        loopIsRunning = homeStatus?.loopIsRunning ?: defaults.loopIsRunning,
        iobText = iobText ?: NO_VALUE,
        bolusIobText = bolusIobText ?: homeStatus?.bolusIobText ?: NO_VALUE,
        basalIobText = basalIobText ?: homeStatus?.basalIobText ?: NO_VALUE,
        isTempTargetActive = homeStatus?.isTempTargetActive ?: false,
        targetText = homeStatus?.targetText ?: NO_VALUE,
        basalPercentText = homeStatus?.basalPercentText ?: NO_VALUE,
        basalRateText = homeStatus?.basalRateText ?: NO_VALUE,
        stepsText = homeStatus?.stepsText ?: NO_VALUE,
        hrText = homeStatus?.hrText ?: NO_VALUE,
        lastBolusText = treatmentData?.boluses
            ?.filter { it.isValid && it.timestamp <= nowMs }
            ?.maxByOrNull { it.timestamp }?.label ?: NO_VALUE,
        lastCarbsText = treatmentData?.carbs
            ?.filter { it.isValid && it.timestamp <= nowMs }
            ?.maxByOrNull { it.timestamp }?.label ?: NO_VALUE,
        activeCobText = cobText ?: homeStatus?.activeCobText ?: NO_VALUE,
        profileName = homeStatus?.profileName ?: NO_VALUE,
        isfText = homeStatus?.isfText ?: NO_VALUE,
        isfInlineText = homeStatus?.isfInlineText ?: homeStatus?.isfText ?: NO_VALUE,
        autosensRatioText = homeStatus?.autosensRatioText ?: NO_VALUE,
        profileIsfText = homeStatus?.profileIsfText ?: NO_VALUE,
        variableIsfText = homeStatus?.variableIsfText ?: NO_VALUE,
        algorithmAutosensText = homeStatus?.algorithmAutosensText ?: NO_VALUE,
        averageIsfText = homeStatus?.averageIsfText ?: NO_VALUE,
        tempTargetText = homeStatus?.tempTargetText ?: NO_VALUE,
        tempTargetRemainingText = homeStatus?.tempTargetRemainingText ?: "",
        tir = homeStatus?.tir,
        warmup = warmup,
        isGlucoseActual = bgInfo?.isOutdated?.not() ?: defaults.isGlucoseActual,
        glucoseTimestampMs = bgInfo?.timestamp,
    )
}