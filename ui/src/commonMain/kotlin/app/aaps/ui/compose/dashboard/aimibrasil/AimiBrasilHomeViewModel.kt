package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.extensions.isInProgress
import app.aaps.core.ui.compose.pump.tickerFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

data class AimiBrStepsToday(
    val dayStartMs: Long,
    val steps: Long,
)

@OptIn(ExperimentalCoroutinesApi::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class AimiBrHomeViewModel(
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val profileUtil: ProfileUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val iobCobCalculator: IobCobCalculator,
    private val loop: Loop,
    private val dateUtil: DateUtil,
    private val decimalFormatter: DecimalFormatter,
    private val aapsLogger: AAPSLogger,
    private val activePlugin: ActivePlugin,
    private val preferences: Preferences,
) : ViewModel() {

    private val _status = MutableStateFlow(AimiBrHomeStatus())
    val status: StateFlow<AimiBrHomeStatus> = _status.asStateFlow()

    private val externalStepsToday = MutableStateFlow<AimiBrStepsToday?>(null)

    fun onExternalStepsToday(stepsToday: AimiBrStepsToday?) {
        externalStepsToday.value = stepsToday
    }

    private var yesterdayDayStart: Long? = null
    private var yesterdayInRangePct: Double? = null

    init {
        _status.subscriptionCount
            .map { it > 0 }
            .distinctUntilChanged()
            .flatMapLatest { visible -> if (visible) refreshTriggers() else emptyFlow() }
            .onEach { refresh() }
            .launchIn(viewModelScope)
    }

    private fun refreshTriggers(): Flow<Unit> = merge(
        tickerFlow(30_000L),
        persistenceLayer.observeChanges(GV::class).map { },
        persistenceLayer.observeChanges(TT::class).map { },
        persistenceLayer.observeChanges(TB::class).map { },
        persistenceLayer.observeChanges(RM::class).map { },
        persistenceLayer.observeChanges(HR::class).map { },
        persistenceLayer.observeChanges(SC::class).map { },
        persistenceLayer.observeChanges(TE::class).map { },
        persistenceLayer.observeChanges(PS::class).map { },
        activePlugin.activePump.reservoirLevel.map { },
        persistenceLayer.databaseClearedFlow.map { },
        externalStepsToday.map { },
    )

    private var refreshJob: Job? = null

    private fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                _status.value = withContext(aapsIoDispatcher) { buildStatus() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.CORE, "AimiBr home status failed", e)
            }
        }
    }
    private suspend fun buildStatus(): AimiBrHomeStatus {
        val now = dateUtil.now()
        val profile = profileFunction.getProfile()
        val profileName = profileFunction.getProfileName().takeIf { it.isNotBlank() } ?: NO_VALUE

        val activeTemporaryTarget = persistenceLayer.getTemporaryTargetActiveAt(now)
        val lowMgdl = activeTemporaryTarget?.lowTarget ?: profile?.getTargetLowMgdl(now) ?: loop.lastRun?.request?.targetBG
        val highMgdl = activeTemporaryTarget?.highTarget ?: profile?.getTargetHighMgdl(now) ?: loop.lastRun?.request?.targetBG
        val targetText = if (lowMgdl != null && highMgdl != null) {
            profileUtil.toTargetRangeString(low = lowMgdl, high = highMgdl, sourceUnits = GlucoseUnit.MGDL)
        } else null

        val iobTotal = iobCobCalculator.calculateIobFromBolus()
        val basalIob = iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended()
        val bolusIobText = "${decimalFormatter.to2Decimal(iobTotal.iob)} U"
        val basalIobText = if (basalIob.basaliob >= 0) {
            "+${decimalFormatter.to2Decimal(basalIob.basaliob)} U"
        } else {
            "${decimalFormatter.to2Decimal(basalIob.basaliob)} U"
        }

        val cobInfo = iobCobCalculator.getCobInfo("AimiBrHomeViewModel")
        val activeCobText = when {
            cobInfo.displayCob != null && cobInfo.futureCarbs > 0.0 ->
                "${decimalFormatter.to0Decimal(cobInfo.displayCob!!)} g (${decimalFormatter.to0Decimal(cobInfo.futureCarbs)} g)"
            cobInfo.displayCob != null ->
                "${decimalFormatter.to0Decimal(cobInfo.displayCob!!)} g"
            cobInfo.futureCarbs > 0.0 ->
                "0 g (${decimalFormatter.to0Decimal(cobInfo.futureCarbs)} g)"
            else -> "0 g"
        }

        val request = loop.lastRun?.request
        val autosensRatio = request?.autosensResult?.ratio ?: 1.0
        val profileIsfMgdl = profile?.getIsfMgdl("AimiBrHomeViewModel")
        val variableIsfMgdl = profileIsfMgdl?.let { it / autosensRatio }
        val avgIsfMgdl = if (profileIsfMgdl != null && variableIsfMgdl != null) (profileIsfMgdl + variableIsfMgdl) / 2.0 else profileIsfMgdl

        val units = profileFunction.getUnits()
        val unitSuffix = if (units == GlucoseUnit.MGDL) "mg/dL/U" else "mmol/L/U"
        val profileIsfStr = profileIsfMgdl?.takeIf { it > 0 && it.isFinite() }?.let { profileUtil.fromMgdlToStringInUnits(it) } ?: NO_VALUE
        val variableIsfStr = variableIsfMgdl?.takeIf { it > 0 && it.isFinite() }?.let { profileUtil.fromMgdlToStringInUnits(it) } ?: profileIsfStr
        val avgIsfStr = avgIsfMgdl?.takeIf { it > 0 && it.isFinite() }?.let { profileUtil.fromMgdlToStringInUnits(it) } ?: profileIsfStr
        val autosensRatioText = "${(autosensRatio * 100).roundToInt()}%"

        val trendArrowSymbol = when {
            variableIsfMgdl != null && profileIsfMgdl != null && variableIsfMgdl > profileIsfMgdl + 0.05 -> "↗"
            variableIsfMgdl != null && profileIsfMgdl != null && variableIsfMgdl < profileIsfMgdl - 0.05 -> "↘"
            else -> "→"
        }
        val isfInlineText = if (profileIsfStr != NO_VALUE) {
            "$profileIsfStr $trendArrowSymbol $variableIsfStr ($autosensRatioText)"
        } else {
            NO_VALUE
        }
        val isfText = if (profileIsfStr != NO_VALUE) "$profileIsfStr $unitSuffix" else NO_VALUE

        val tempTargetText = if (activeTemporaryTarget != null) {
            profileUtil.toTargetRangeString(low = activeTemporaryTarget.lowTarget, high = activeTemporaryTarget.highTarget, sourceUnits = GlucoseUnit.MGDL)
        } else {
            targetText ?: NO_VALUE
        }
        val tempTargetRemainingText = if (activeTemporaryTarget != null) {
            val remMin = ((activeTemporaryTarget.end - now) / 60_000L).coerceAtLeast(0L)
            if (remMin >= 60) "${remMin / 60}h${(remMin % 60).toString().padStart(2, '0')}m" else "${remMin}m"
        } else ""

        val activeTempBasal = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)?.takeIf { it.isInProgress(dateUtil) }
        val scheduledBasal = profile?.getBasal(now)
        val effectiveBasalRateUh = when {
            activeTempBasal != null && activeTempBasal.isAbsolute -> activeTempBasal.rate
            activeTempBasal != null && scheduledBasal != null -> scheduledBasal * (activeTempBasal.rate / 100.0)
            else -> scheduledBasal
        }
        val tempBasalPct = when {
            activeTempBasal == null -> 100
            !activeTempBasal.isAbsolute -> activeTempBasal.rate.roundToInt()
            scheduledBasal != null && scheduledBasal > 0.0 -> ((activeTempBasal.rate / scheduledBasal) * 100.0).roundToInt()
            else -> 100
        }
        val basalPercentOnlyText = if (effectiveBasalRateUh != null) "$tempBasalPct%" else NO_VALUE
        val basalRateOnlyText = if (effectiveBasalRateUh != null) "${decimalFormatter.to2Decimal(effectiveBasalRateUh)} U/h" else NO_VALUE
        val effectiveBasalText = if (effectiveBasalRateUh != null) {
            val baseStr = "${decimalFormatter.to2Decimal(effectiveBasalRateUh)} U/h"
            if (activeTempBasal != null) "$baseStr ($tempBasalPct%)" else baseStr
        } else null
        val loopMode = persistenceLayer.getRunningModeActiveAt(now).mode

        val dayStart = dateUtil.beginOfDay(now)
        val todayReadings = persistenceLayer.getBgReadingsDataFromTimeToTime(dayStart, now, true)
        val todayMgdl = todayReadings.map { it.value }
        if (yesterdayDayStart != dayStart) {
            val yesterdayMgdl = persistenceLayer.getBgReadingsDataFromTimeToTime(dateUtil.beginOfDay(dayStart - 1), dayStart, true).map { it.value }
            yesterdayInRangePct = AimiBrHomeStats.inRangePct(yesterdayMgdl)
            yesterdayDayStart = dayStart
        }
        val tir = AimiBrHomeStats.tir(todayMgdl, yesterdayInRangePct, (now - dayStart) / 3_600_000.0)

        val latestGv = todayReadings.maxByOrNull { it.timestamp }
            ?: persistenceLayer.getBgReadingsDataFromTimeToTime(now - 30 * 60_000L, now, true).maxByOrNull { it.timestamp }
        val liveBgText = latestGv?.let { profileUtil.fromMgdlToStringInUnits(it.value) }
        val liveBgTimestampMs = latestGv?.timestamp

        val steps = AimiBrHomeStats.chooseStepsToday(
            healthStoreSteps = externalStepsToday.value?.takeIf { it.dayStartMs == dayStart }?.steps,
            databaseSteps = AimiBrHomeStats.stepsToday(persistenceLayer.getStepsCountFromTimeToTime(dayStart, now)),
        )
        val stepsText = when {
            steps == null -> NO_VALUE
            steps > 1.0 -> decimalFormatter.to0Decimal(steps)
            else -> decimalFormatter.to0Decimal(0.0)
        }
        val lastHr = persistenceLayer.getHeartRatesFromTimeToTime(now - HR_WINDOW_MS - HR_OVERLAP_MS, now)
            .maxByOrNull { it.timestamp }?.beatsPerMinute?.takeIf { it > 0 }
        val hrText = lastHr?.let { decimalFormatter.to0Decimal(it) } ?: NO_VALUE

        return AimiBrHomeStatus(
            pumpStatus = buildPumpStatus(now),
            targetText = targetText,
            isTempTargetActive = activeTemporaryTarget != null,
            effectiveBasalText = effectiveBasalText,
            basalPercentText = basalPercentOnlyText,
            basalRateText = basalRateOnlyText,
            loopMode = loopMode,
            loopStatusText = aimiBrLoopModeLabel(loopMode),
            loopIsRunning = !loopMode.pausesLoopExecution(),
            stepsText = stepsText,
            hrText = hrText,
            tir = tir,
            profileName = profileName,
            isfText = isfText,
            isfInlineText = isfInlineText,
            autosensRatioText = autosensRatioText,
            profileIsfText = profileIsfStr,
            variableIsfText = variableIsfStr,
            algorithmAutosensText = autosensRatioText,
            averageIsfText = avgIsfStr,
            bolusIobText = bolusIobText,
            basalIobText = basalIobText,
            activeCobText = activeCobText,
            tempTargetText = tempTargetText,
            tempTargetRemainingText = tempTargetRemainingText,
            liveBgText = liveBgText,
            liveBgTimestampMs = liveBgTimestampMs,
        )
    }

    private suspend fun buildPumpStatus(now: Long): AimiBrPumpStatusLine {
        val pump = activePlugin.activePump
        val reservoirUnits = pump.reservoirLevel.value?.cU ?: 0.0
        val reservoirText = if (reservoirUnits > 0) "${decimalFormatter.to0Decimal(reservoirUnits)} U" else NO_VALUE
        val siteAgeMs = persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.CANNULA_CHANGE)?.let { now - it.timestamp }
        val sensorAgeMs = persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)?.let { now - it.timestamp }
        val alertEnabled = preferences.get(BooleanKey.AlertPumpUnreachable)
        val thresholdMin = preferences.get(IntKey.AlertsPumpUnreachableThreshold)
        val unreachable = alertEnabled && pump.lastDataTime.value > 0L && (now - pump.lastDataTime.value) > thresholdMin * 60_000L

        return AimiBrPumpStatusLine(
            reservoirText = reservoirText,
            unreachableText = if (unreachable) "Unreachable" else null,
            siteAgeText = formatAimiBrAge(siteAgeMs),
            siteAgeWarning = siteAgeMs != null && siteAgeMs > 3 * 24 * 3600_000L,
            sensorAgeText = formatAimiBrAge(sensorAgeMs),
            sensorAgeWarning = sensorAgeMs != null && sensorAgeMs > 9 * 24 * 3600_000L,
        )
    }

    private fun formatAimiBrAge(ageMs: Long?): String? {
        if (ageMs == null || ageMs < 0L) return null
        val totalHours = ageMs / 3_600_000L
        val days = totalHours / 24L
        val hours = totalHours % 24L
        return if (days > 0) "${days}d${hours}h" else "${hours}h"
    }

    private companion object {
        const val NO_VALUE = "--"
        const val HR_WINDOW_MS = 3 * 60 * 60 * 1000L
        const val HR_OVERLAP_MS = 15 * 60 * 1000L
    }
}

internal fun aimiBrLoopModeLabel(mode: RM.Mode): String = when (mode) {
    RM.Mode.SUPER_BOLUS -> "Super Bolus"
    RM.Mode.DISCONNECTED_PUMP -> "Disconnected"
    RM.Mode.SUSPENDED_BY_PUMP -> "Pump Suspended"
    RM.Mode.SUSPENDED_BY_USER -> "Loop Suspended"
    RM.Mode.SUSPENDED_BY_DST -> "DST Suspended"
    RM.Mode.CLOSED_LOOP_LGS -> "Closed Loop (LGS)"
    RM.Mode.CLOSED_LOOP -> "Closed Loop"
    RM.Mode.OPEN_LOOP -> "Open Loop"
    RM.Mode.DISABLED_LOOP -> "Disabled Loop"
    RM.Mode.RESUME -> "Resume Loop"
}

data class AimiBrHomeStatus(
    val pumpStatus: AimiBrPumpStatusLine? = null,
    val targetText: String? = null,
    val isTempTargetActive: Boolean = false,
    val effectiveBasalText: String? = null,
    val basalPercentText: String = "--",
    val basalRateText: String = "--",
    val loopMode: RM.Mode = RM.Mode.CLOSED_LOOP,
    val loopStatusText: String? = null,
    val loopIsRunning: Boolean = true,
    val stepsText: String = "--",
    val hrText: String = "--",
    val tir: AimiBrTir? = null,
    val profileName: String = "--",
    val isfText: String = "--",
    val isfInlineText: String = "--",
    val autosensRatioText: String = "--",
    val profileIsfText: String = "--",
    val variableIsfText: String = "--",
    val algorithmAutosensText: String = "--",
    val averageIsfText: String = "--",
    val bolusIobText: String = "--",
    val basalIobText: String = "--",
    val activeCobText: String = "--",
    val tempTargetText: String = "--",
    val tempTargetRemainingText: String = "",
    val liveBgText: String? = null,
    val liveBgTimestampMs: Long? = null,
)

internal object AimiBrHomeStats {
    private const val LOW_MGDL = 70.0
    private const val HIGH_MGDL = 180.0
    private const val FIVE_MIN_MS = 5 * 60 * 1000L

    fun inRangePct(valuesMgdl: List<Double>): Double? =
        valuesMgdl.takeIf { it.isNotEmpty() }?.let { list -> list.count { it in LOW_MGDL..HIGH_MGDL } * 100.0 / list.size }

    fun tir(todayMgdl: List<Double>, yesterdayInRangePct: Double?, hoursSinceDayStart: Double): AimiBrTir? {
        if (todayMgdl.isEmpty() || hoursSinceDayStart < 6.0) return null
        val count = todayMgdl.size.toDouble()
        val inRange = todayMgdl.count { it in LOW_MGDL..HIGH_MGDL } / count * 100.0
        val below = todayMgdl.count { it < LOW_MGDL } / count * 100.0
        val above = todayMgdl.count { it > HIGH_MGDL } / count * 100.0
        return AimiBrTir(below.toFloat(), inRange.toFloat(), above.toFloat(), yesterdayInRangePct?.let { (inRange - it).roundToInt() })
    }

    fun stepsToday(rows: List<SC>): Double? {
        if (rows.isEmpty()) return null
        return rows.filter { it.device.isNotBlank() }.groupBy { it.device }.values.maxOfOrNull { deviceRows ->
            deviceRows.groupBy { it.timestamp / FIVE_MIN_MS }.values.sumOf { slot -> slot.maxOf { it.steps5min.coerceAtLeast(0) } }.toDouble()
        } ?: 0.0
    }

    fun chooseStepsToday(healthStoreSteps: Long?, databaseSteps: Double?): Double? = when {
        healthStoreSteps != null -> max(healthStoreSteps.toDouble().coerceAtLeast(0.0), (databaseSteps ?: 0.0).coerceAtLeast(0.0))
        else -> databaseSteps
    }
}
