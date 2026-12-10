package app.aaps.plugins.aps.openAPSAIMI.patient

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioLatentState
import app.aaps.core.data.math.exp
import app.aaps.core.data.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Time-windowed hypo/hyper load with decay so stale bucketed lows do not peg [PatientEventMemory.recentHypoLoad].
 */
object PatientEventMemoryCalculator {

    const val LOAD_LOOKBACK_MINUTES = 120
    const val HYPO_DECAY_HALF_LIFE_MINUTES = 90.0

    /**
     * The hypo line the load is built around: 70 mg/dL usually, 65 in pregnancy (`PostHypoThreshold`).
     * The ramps sit just above it: history from line + 2 (72), lowest value from line + 5 (75), and a
     * value under line + 15 (85) restarts the decay clock and counts for a crash after a high.
     */
    const val DEFAULT_HYPO_LINE_MGDL = 70.0
    private const val HISTORY_RAMP_ABOVE_LINE_MGDL = 2.0
    private const val FLOOR_RAMP_ABOVE_LINE_MGDL = 5.0
    private const val LOW_ABOVE_LINE_MGDL = 15.0

    fun compute(
        currentBgMgdl: Double,
        windowedSamples: List<TimestampedBgSample>,
        hypoFloor75m: Double,
        latentState: PhysioLatentState?,
        recoveryBurden: Double,
        nowMs: Long,
        hypoLineMgdl: Double = DEFAULT_HYPO_LINE_MGDL,
    ): PatientEventMemory {
        val historyRampMgdl = hypoLineMgdl + HISTORY_RAMP_ABOVE_LINE_MGDL
        val floorRampMgdl = hypoLineMgdl + FLOOR_RAMP_ABOVE_LINE_MGDL
        val lowThresholdMgdl = hypoLineMgdl + LOW_ABOVE_LINE_MGDL
        val windowValues = windowedSamples
            .map { it.bgMgdl }
            .filter { it.isFinite() && it > 39.0 }

        val hyperPeak = max(
            currentBgMgdl,
            windowValues.maxOrNull() ?: currentBgMgdl,
        )
        val hypoFloor = if (windowValues.isEmpty()) {
            min(currentBgMgdl, hypoFloor75m)
        } else {
            min(windowValues.min(), hypoFloor75m)
        }

        val hyperLoad = if (windowValues.isEmpty()) {
            ((currentBgMgdl - 180.0) / 120.0).coerceIn(0.0, 1.0)
        } else {
            windowValues.map { ((it - 180.0) / 120.0).coerceIn(0.0, 1.0) }.average()
        }

        val hypoLoadFromHistory = if (windowValues.isEmpty()) {
            ((historyRampMgdl - currentBgMgdl) / 25.0).coerceIn(0.0, 1.0)
        } else {
            windowValues.map { ((historyRampMgdl - it) / 25.0).coerceIn(0.0, 1.0) }.average()
        }

        val rawHypoLoad = max(
            hypoLoadFromHistory,
            ((floorRampMgdl - hypoFloor) / 25.0).coerceIn(0.0, 1.0),
        )
        val minutesSinceHypo = minutesSinceLastBgBelow(
            samples = windowedSamples,
            thresholdMgdl = lowThresholdMgdl,
            nowMs = nowMs,
        )
        val hypoLoad = decayHypoLoad(
            rawHypoLoad = rawHypoLoad,
            minutesSinceLow = minutesSinceHypo,
            halfLifeMinutes = HYPO_DECAY_HALF_LIFE_MINUTES,
        )

        val hyperCrashScore = if (hyperPeak >= 180.0 && hypoFloor < lowThresholdMgdl) {
            ((hyperPeak - 180.0) / 140.0).coerceIn(0.0, 1.0) *
                ((lowThresholdMgdl - hypoFloor) / 25.0).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val postHyperExhaustionScore = maxOf(
            hyperCrashScore,
            (hyperLoad * 0.58) + (hypoLoad * 0.42),
            recoveryBurden * 0.65,
        ).coerceIn(0.0, 1.0)
        val correctionFragilityScore = maxOf(
            ((latentState?.postHypoReboundProb ?: 0.0) * 0.58) + (hypoLoad * 0.42),
            postHyperExhaustionScore * 0.72,
            recoveryBurden * 0.68,
        ).coerceIn(0.0, 1.0)

        return PatientEventMemory(
            recentHyperLoad = hyperLoad.coerceIn(0.0, 1.0),
            recentHypoLoad = hypoLoad.coerceIn(0.0, 1.0),
            postHyperExhaustionScore = postHyperExhaustionScore,
            correctionFragilityScore = correctionFragilityScore,
        )
    }

    internal fun minutesSinceLastBgBelow(
        samples: List<TimestampedBgSample>,
        thresholdMgdl: Double,
        nowMs: Long,
    ): Double {
        val latestLowMs = samples
            .asSequence()
            .filter { it.bgMgdl < thresholdMgdl }
            .maxOfOrNull { it.timestampMs }
            ?: return Double.POSITIVE_INFINITY
        return (nowMs - latestLowMs).coerceAtLeast(0L) / 60_000.0
    }

    internal fun decayHypoLoad(
        rawHypoLoad: Double,
        minutesSinceLow: Double,
        halfLifeMinutes: Double,
    ): Double {
        if (!rawHypoLoad.isFinite() || rawHypoLoad <= 0.0) return 0.0
        if (!minutesSinceLow.isFinite()) return 0.0
        val decay = exp(-ln(2.0) * minutesSinceLow / halfLifeMinutes)
        return (rawHypoLoad * decay).coerceIn(0.0, 1.0)
    }
}
