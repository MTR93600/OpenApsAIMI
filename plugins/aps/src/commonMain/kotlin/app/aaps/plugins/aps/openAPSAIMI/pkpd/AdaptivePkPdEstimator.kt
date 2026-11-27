package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.concurrent.Volatile
import kotlin.math.abs
import app.aaps.core.data.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Configuration values controlling the online learning loop. */
data class PkPdLearningConfig(
    val bounds: PkPdBounds = PkPdBounds(),
    val minWindowMin: Int = 20,
    val maxWindowMin: Int = 180,
    val minIOBForLearningU: Double = 0.3,
    val maxRateChangeScale: Double = 1.0,
    /**
     * Gain of one learning step (hours for DIA, minutes for peak, before the rate cap).
     *
     * Raised from 0.02 to 0.04 (2026-11-15). Field data, 24 h and 286 ticks: 12 accepted steps,
     * each DIA step capped at 0.0017 h by the NORMAL pace (0.5 h/day x 5 min) and pulled back about
     * 0.0007 h toward an anchor below the learned value, so at most about 0.02 h/day net.
     * The anchor is now the profile insulin and the default pace is FASTER (2 h/day, 20 min/day,
     * cap 0.0069 h and 0.069 min per 5 min tick). For DIA the cap still binds on most ticks, so the
     * gain matters little there. For the peak the gain is the limit, also under FASTER: at most
     * 0.04 min per accepted step (was 0.02), below the 0.069 min cap.
     *
     * Realistic per-day numbers, at the field rate of about 12 accepted steps per day: DIA up to about
     * 0.08 h/day (12 x 0.0069 h), peak up to about 0.5 min/day (12 x 0.04 min; before about 0.24).
     * About 11.5 min/day for the peak is only the theoretical limit, if every 5 min tick of the day
     * were accepted. Judge the daily exports against the realistic numbers.
     */
    val lr: Double = 0.04,
    val tailWeight: Double = 1.5,
    /** Soft regularization target for learned DIA (hours). */
    val anchorDiaHrs: Double = 4.0,
    /** Soft regularization target for learned peak (minutes). */
    val anchorPeakMin: Double = 75.0,
)

enum class PkPdUpdateReason {
    NOT_UPDATED,
    ACCEPTED,
    WINDOW_OUT_OF_RANGE,
    IOB_TOO_LOW,
    CARBS_ACTIVE,
    EXERCISE,
    RISE_TOO_FAST,
    HYPO,
    NEAR_HYPO_FALLING,
    FAST_FALL,
}

data class AdaptivePkPdStatusSnapshot(
    val params: PkPdParams,
    val acceptedUpdateCount: Long,
    val latestReason: PkPdUpdateReason,
    val lastAcceptedUpdateAt: Long?,
    val updatedAt: Long?,
    /** Last raw DIA learning step, in hours, before the anchor pull and before any clamp. */
    val lastDiaLearnStepH: Double = 0.0,
    /** Last DIA pull back toward the anchor, in hours. Negative means "pull DIA down". */
    val lastDiaRegPullH: Double = 0.0,
)

class AdaptivePkPdEstimator(
    private val kernel: Kernel = ExponentialKernel(),
    private val cfg: PkPdLearningConfig = PkPdLearningConfig(),
    initial: PkPdParams = PkPdParams(diaHrs = 4.0, peakMin = 75.0)
) {

    companion object {
        /** Must match [PkPdLearningConfig.minWindowMin] / `PkPdIntegration` learning clamp. */
        const val LEARNING_WINDOW_MIN_MIN = 20
        /** Must match [PkPdLearningConfig.maxWindowMin]. */
        const val LEARNING_WINDOW_MAX_MIN = 180

        /** Skip learning below this BG — insulin/glucose dynamics are dominated by hypo recovery. */
        const val HYPO_LEARN_SKIP_BG_MGDL = 75.0

        /** Skip learning when BG is still near hypo and falling. */
        const val HYPO_CAUTION_BG_MGDL = 90.0

        /** Skip learning on fast falls — observed drop is not a reliable PK/PD signal. */
        const val FAST_FALL_DELTA_MGDL5 = -3.0
    }

    private val lock = AapsLock()
    private var state: PkPdParams = initial
    private var lastUpdateEpochMin: Long = 0
    private var acceptedUpdateCount = 0L
    private var status = AdaptivePkPdStatusSnapshot(
        params = initial,
        acceptedUpdateCount = 0L,
        latestReason = PkPdUpdateReason.NOT_UPDATED,
        lastAcceptedUpdateAt = null,
        updatedAt = null,
    )

    fun params(): PkPdParams = lock.withLock { state }

    fun update(
        epochMin: Long,
        bg: Double,
        deltaMgDlPer5: Double,
        iobU: Double,
        carbsActiveG: Double,
        windowMin: Int,
        exerciseFlag: Boolean
    ) {
        lock.withLock {
            if (windowMin < cfg.minWindowMin || windowMin > cfg.maxWindowMin) {
                recordSkipped(epochMin, PkPdUpdateReason.WINDOW_OUT_OF_RANGE)
                return
            }
            if (iobU < cfg.minIOBForLearningU) {
                recordSkipped(epochMin, PkPdUpdateReason.IOB_TOO_LOW)
                return
            }
            // RELAXED: Allow learning with moderate carbs (was 5g, now 15g)
            if (carbsActiveG > 15.0) {
                recordSkipped(epochMin, PkPdUpdateReason.CARBS_ACTIVE)
                return
            }
            if (exerciseFlag) {
                recordSkipped(epochMin, PkPdUpdateReason.EXERCISE)
                return
            }
            // RELAXED: Allow learning during slower rises (was 3.0, now 5.0)
            if (deltaMgDlPer5 > 5.0) {
                recordSkipped(epochMin, PkPdUpdateReason.RISE_TOO_FAST)
                return
            }
            if (bg < HYPO_LEARN_SKIP_BG_MGDL) {
                recordSkipped(epochMin, PkPdUpdateReason.HYPO)
                return
            }
            if (bg < HYPO_CAUTION_BG_MGDL && deltaMgDlPer5 < -1.0) {
                recordSkipped(epochMin, PkPdUpdateReason.NEAR_HYPO_FALLING)
                return
            }
            if (deltaMgDlPer5 <= FAST_FALL_DELTA_MGDL5) {
                recordSkipped(epochMin, PkPdUpdateReason.FAST_FALL)
                return
            }

            val p0 = state
            val isfTddMgDlPerU = IsfTddProvider.isfTdd()
            //val dIoBdt = approximateAction(iobU, p0)
            //val expectedDropPer5 = dIoBdt * isfTddMgDlPerU * (5.0 / 60.0)
            val action = kernel.actionAt(windowMin.toDouble(), p0).coerceAtLeast(1e-6)
            val expectedDropPer5 = action * iobU * isfTddMgDlPerU * (5.0 / 60.0)
            val err = (-deltaMgDlPer5) - expectedDropPer5
            val tailFactor = 1.0 + cfg.tailWeight * max(0.0, (windowMin - p0.peakMin) / max(1.0, p0.peakMin))
            val diaAdj = cfg.lr * tailFactor * sign(err) * min(1.0, abs(err) / 10.0)
            // Wave3 F2: drop ×0.5 so NORMAL 5 min/day rate cap can bind on clean ticks.
            val tpAdj = cfg.lr * sign(err) * min(1.0, abs(err) / 10.0)
            val diaReg = 0.002
            // Peak soft-reg weaker so sustained |peak−anchor| can reach ~±20 (was ±5 at reg=0.002).
            val peakReg = 0.001

            val diaRegPull = -diaReg * (p0.diaHrs - cfg.anchorDiaHrs)
            val diaAdjReg = diaAdj + diaRegPull
            val tpAdjReg = tpAdj - peakReg * (p0.peakMin - cfg.anchorPeakMin)

            val now = epochMin
            val minutesPerDay = 60.0 * 24.0
            val dtDays = if (lastUpdateEpochMin == 0L) {
                min(1.0, 5.0 / minutesPerDay)
            } else {
                min(1.0, (now - lastUpdateEpochMin) / minutesPerDay)
            }
            lastUpdateEpochMin = now
            val bounds = cfg.bounds
            val maxDiaStep = bounds.maxDiaChangePerDayH * cfg.maxRateChangeScale * dtDays
            val maxTpStep = bounds.maxPeakChangePerDayMin * cfg.maxRateChangeScale * dtDays
            val newDia = (p0.diaHrs + diaAdjReg)
                .coerceIn(p0.diaHrs - maxDiaStep, p0.diaHrs + maxDiaStep)
                .coerceIn(bounds.diaMinH, bounds.diaMaxH)
            val newTp = (p0.peakMin + tpAdjReg)
                .coerceIn(p0.peakMin - maxTpStep, p0.peakMin + maxTpStep)
                .coerceIn(bounds.peakMinMin, bounds.peakMinMax)
            val newParams = PkPdParams(newDia, newTp)
            state = newParams
            acceptedUpdateCount += 1
            val acceptedCount = acceptedUpdateCount
            val updateAt = epochMin * 60_000L
            status = AdaptivePkPdStatusSnapshot(
                params = newParams,
                acceptedUpdateCount = acceptedCount,
                latestReason = PkPdUpdateReason.ACCEPTED,
                lastAcceptedUpdateAt = updateAt,
                updatedAt = updateAt,
                lastDiaLearnStepH = diaAdj,
                lastDiaRegPullH = diaRegPull,
            )
        }
    }

    fun statusSnapshot(): AdaptivePkPdStatusSnapshot = lock.withLock { status.copy() }

    private fun recordSkipped(epochMin: Long, reason: PkPdUpdateReason) {
        val previous = status
        status = AdaptivePkPdStatusSnapshot(
            params = state,
            acceptedUpdateCount = acceptedUpdateCount,
            latestReason = reason,
            lastAcceptedUpdateAt = previous.lastAcceptedUpdateAt,
            updatedAt = epochMin * 60_000L,
            lastDiaLearnStepH = previous.lastDiaLearnStepH,
            lastDiaRegPullH = previous.lastDiaRegPullH,
        )
    }

    private fun approximateAction(iobU: Double, p: PkPdParams): Double {
        val diaMin = p.diaHrs * 60.0
        return iobU / max(60.0, diaMin)
    }

    fun iobResidualAt(minFromDose: Double): Double {
        val params = lock.withLock { state }
        val cdfFrac = kernel.normalizedCdf(minFromDose, params)
        return (1.0 - cdfFrac).coerceIn(0.0, 1.0)
    }

    fun actionAt(minFromDose: Double): Double =
        kernel.actionAt(minFromDose, lock.withLock { state }).coerceAtLeast(0.0)

    fun activityStateAt(minFromDose: Double): InsulinActivityState {
        val params = lock.withLock { state }
        val window = kernel.activityWindow(params)
        val diaMin = window.diaMin
        val clampedMin = minFromDose.coerceIn(0.0, diaMin)
        val peakAction = kernel.actionAt(window.peakMin, params).coerceAtLeast(1e-6)
        val currentAction = if (clampedMin <= 0.0) 0.0 else kernel.actionAt(clampedMin, params) / peakAction
        val normalizedPosition = window.normalizedPosition(clampedMin)
        val postWindow = window.postWindowFraction(clampedMin)
        val minutesUntilOnset = (window.onsetMin - clampedMin).coerceAtLeast(0.0)
        val anticipation = if (minutesUntilOnset <= 0.0) 0.0 else exp(-minutesUntilOnset / 45.0)
        val stage = when {
            clampedMin < window.onsetMin - 1e-6 -> InsulinActivityStage.PRE_ONSET
            clampedMin < window.peakMin -> InsulinActivityStage.RISING
            clampedMin <= window.offsetMin -> InsulinActivityStage.PEAK
            clampedMin < diaMin - 1e-6 -> InsulinActivityStage.TAIL
            else -> InsulinActivityStage.EXHAUSTED
        }
        return InsulinActivityState(
            window = window,
            relativeActivity = currentAction.coerceIn(0.0, 1.0),
            normalizedPosition = normalizedPosition.coerceIn(0.0, 1.0),
            postWindowFraction = postWindow.coerceIn(0.0, 1.0),
            anticipationWeight = anticipation.coerceIn(0.0, 1.0),
            minutesUntilOnset = minutesUntilOnset,
            stage = stage
        )
    }
}

object IsfTddProvider {
    @Volatile
    private var isf: Double = 45.0

    fun isfTdd(): Double = isf

    fun set(valueMgDlPerU: Double) {
        isf = valueMgDlPerU
    }
}
