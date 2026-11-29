package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAIMI.extensions.asRounded
import kotlin.math.max
import kotlin.math.min

/**
 * The arithmetic of [GlucoseStatusCalculatorAimi], taken out of the class in step C2.d: the stable
 * band, the quadratic fit, the combined delta and the night growth test, and the status and the
 * features made from them.
 *
 * Nothing here reads a clock, a cache, a preference or a logger, and nothing is kept from one call
 * to the next: the same rows give the same result, whatever was computed before.
 *
 * The three deltas are an input. `DeltaCalculator` works them out; it is shared with the other APS
 * plugins and holds a logger, so it stays outside for now.
 *
 * Every calculation is the one the class had before, in the same order of operations. A value here
 * is not a statement that it is right, see `GlucoseStatusCalculatorAimiTest`.
 */
object AimiGlucoseFeatureRules {

    /** A reading more than this many minutes after its neighbour ends the stable band. */
    private const val SERIES_GAP_MIN = 13L

    /** A reading more than this many minutes after its neighbour ends the fit. */
    private const val FIT_GAP_MIN = 9L

    /** The fit looks at most this many minutes back. */
    private const val CUTOFF_MIN = 30.0

    /** The half width of the stable band, as a part of its average. */
    private const val BW_FRACTION = 0.05

    /** The part of its old value the acceleration filter keeps at each window. */
    private const val ACCEL_FILTER_KEEP = 0.6

    /** The part of the acceleration of a window the acceleration filter takes in. */
    private const val ACCEL_FILTER_GAIN = 0.4

    /** The weights of the three deltas in the combined delta. */
    data class DeltaWeights(val delta: Double, val shortAvgDelta: Double, val longAvgDelta: Double)

    /**
     * The stable band: how long glucose stayed within 5 % of the running average, going back from
     * the newest row.
     *
     * @property minutes the length of the band in minutes.
     * @property average the average glucose of the band in mg/dL.
     */
    data class StableBand(val minutes: Double, val average: Double)

    /**
     * What the quadratic fit of the best window gives.
     *
     * @property accel the filtered acceleration at the best window, see [filteredAcceleration].
     */
    data class Fit(
        val accel: Double,
        val deltaPl: Double,
        val deltaPn: Double,
        val r2: Double,
        val duraMin: Double,
        val a0: Double,
        val a1: Double,
        val a2: Double,
    )

    /**
     * @property status the glucose status, rounded.
     * @property features the features.
     */
    data class Output(val status: GlucoseStatusAIMI, val features: AimiBgFeatures)

    /**
     * The status and the features of [rows].
     *
     * @param rows the bucketed glucose table, newest first. It must not be empty.
     * @param deltas the three deltas of [rows], from `DeltaCalculator`.
     * @param nightSlopeAgeYears the age the night growth test works with, in years.
     */
    fun compute(
        rows: List<InMemoryGlucoseValue>,
        deltas: DeltaCalculator.DeltaResult,
        weights: DeltaWeights,
        nightSlopeAgeYears: Int,
    ): Output {
        val head = rows[0]
        val band = stableBand(rows)
        val fit = quadraticFit(rows)
        val combinedDelta = combineDelta(
            d = deltas.delta,
            s = deltas.shortAvgDelta,
            l = deltas.longAvgDelta,
            wD = weights.delta,
            wS = weights.shortAvgDelta,
            wL = weights.longAvgDelta,
        )
        val ngrSlopeMin = nightSlopeThreshold(nightSlopeAgeYears, band.minutes)
        val isNg = (fit?.deltaPl ?: 0.0) >= ngrSlopeMin || (fit?.accel ?: 0.0) > 0.0

        val features = AimiBgFeatures(
            accel = fit?.accel ?: 0.0,
            delta5Prev = fit?.deltaPl ?: 0.0,
            delta5Next = fit?.deltaPn ?: 0.0,
            corrR2 = fit?.r2 ?: 0.0,
            parabolaMinutes = fit?.duraMin ?: 0.0,
            a0 = fit?.a0 ?: 0.0,
            a1 = fit?.a1 ?: 0.0,
            a2 = fit?.a2 ?: 0.0,
            stable5pctMinutes = band.minutes,
            stable5pctAverage = band.average,
            combinedDelta = combinedDelta,
            isNightGrowthCandidate = isNg,
        )
        val status = GlucoseStatusAIMI(
            glucose = head.recalculated,
            noise = 0.0,
            delta = deltas.delta,
            shortAvgDelta = deltas.shortAvgDelta,
            longAvgDelta = deltas.longAvgDelta,
            date = head.timestamp,
            duraISFminutes = band.minutes,
            duraISFaverage = band.average,
            parabolaMinutes = features.parabolaMinutes,
            deltaPl = features.delta5Prev,
            deltaPn = features.delta5Next,
            bgAcceleration = features.accel,
            a0 = features.a0,
            a1 = features.a1,
            a2 = features.a2,
            corrSqu = features.corrR2,
            sourceSensor = head.sourceSensor,
        ).asRounded()
        return Output(status, features)
    }

    /**
     * The stable band of [rows] (newest first, not empty). The newest row always starts the band. An
     * older row is left out when its raw value is 39 or below or when it is a filled gap.
     */
    fun stableBand(rows: List<InMemoryGlucoseValue>): StableBand {
        val bw = BW_FRACTION
        val head = rows[0]
        val headTs = head.timestamp
        var sum = head.recalculated
        var avg = sum
        var minutesDur = 0.0
        var n = 1
        for (i in 1 until rows.size) {
            val rec = rows[i]
            if (rec.value <= 39 || rec.filledGap) continue
            val gapMin = (headTs - rec.timestamp) / 60000.0
            val within = rec.recalculated > avg * (1 - bw) && rec.recalculated < avg * (1 + bw)
            if (gapMin - minutesDur > SERIES_GAP_MIN || !within) break
            n++
            sum += rec.recalculated
            avg = sum / n
            minutesDur = gapMin
        }
        return StableBand(minutesDur, avg)
    }

    /**
     * The quadratic fit of [rows] (newest first). It tries a window of 4 valid rows, then 5, and so
     * on up to 30 minutes back, and keeps the window with the best R².
     *
     * The acceleration of the result is not the raw acceleration of the best window. It is filtered
     * over the windows of this call, see [filteredAcceleration].
     *
     * @return the fit of the best window, or null when no window had 4 valid rows.
     */
    fun quadraticFit(rows: List<InMemoryGlucoseValue>): Fit? {
        if (rows.size < 4) return null
        val scaleTime = 300.0
        val scaleBg = 50.0
        val cutoffMin = CUTOFF_MIN
        val fitGapMin = FIT_GAP_MIN
        val t0 = rows[0].timestamp
        var lastTi = 0.0
        var n = 0
        var sumY = 0.0
        var sumX = 0.0
        var sumX2 = 0.0
        var sumX3 = 0.0
        var sumX4 = 0.0
        var sumXY = 0.0
        var sumX2Y = 0.0
        var best: Fit? = null
        var bestR2 = -1.0
        // The raw acceleration of each window that has a fit, in the order of the loop.
        val windowAccels = ArrayList<Double>()
        var bestWindow = -1

        for (i in rows.indices) {
            val r = rows[i]
            if (r.recalculated <= 39 || r.filledGap) continue
            n++
            val ti = (r.timestamp - t0) / 1000.0 / scaleTime
            if (-ti * scaleTime > cutoffMin * 60) break
            if (ti < lastTi - fitGapMin * 60 / scaleTime) break
            lastTi = ti
            val x = ti
            val y = r.recalculated / scaleBg
            val x2 = x * x
            val x3 = x2 * x
            val x4 = x2 * x2
            sumX += x; sumX2 += x2; sumX3 += x3; sumX4 += x4
            sumY += y; sumXY += x * y; sumX2Y += x2 * y

            if (n > 3) {
                val detH = sumX4 * (sumX2 * n - sumX * sumX) -
                    sumX3 * (sumX3 * n - sumX * sumX2) +
                    sumX2 * (sumX3 * sumX - sumX2 * sumX2)
                if (detH == 0.0) continue

                val detA = sumX2Y * (sumX2 * n - sumX * sumX) -
                    sumXY * (sumX3 * n - sumX * sumX2) +
                    sumY * (sumX3 * sumX - sumX2 * sumX2)
                val detB = sumX4 * (sumXY * n - sumY * sumX) -
                    sumX3 * (sumX2Y * n - sumY * sumX2) +
                    sumX2 * (sumX2Y * sumX - sumXY * sumX2)
                val detC = sumX4 * (sumX2 * sumY - sumX * sumXY) -
                    sumX3 * (sumX3 * sumY - sumX * sumX2Y) +
                    sumX2 * (sumX3 * sumXY - sumX2 * sumX2Y)

                val a = detA / detH
                val b = detB / detH
                val c = detC / detH

                // R² is counted over every row from the newest to this one, also the rows the fit left out.
                var ssTot = 0.0
                var ssRes = 0.0
                val yMean = sumY / n
                for (j in 0..i) {
                    val rj = rows[j]
                    val xj = (rj.timestamp - t0) / 1000.0 / scaleTime
                    val yj = rj.recalculated / scaleBg
                    val yHat = a * xj * xj + b * xj + c
                    val d = yj - yHat
                    ssTot += (yj - yMean) * (yj - yMean)
                    ssRes += d * d
                }
                val r2 = if (ssTot != 0.0) 1 - ssRes / ssTot else 0.0

                val dt = 5 * 60 / scaleTime
                val accelCurrent = 2 * a * scaleBg // mg/dL per 5 minutes squared
                windowAccels.add(accelCurrent)

                val deltaPl = -scaleBg * (a * (-dt) * (-dt) - b * dt)
                val deltaPn = scaleBg * (a * (dt) * (dt) + b * dt)

                val a0 = c * scaleBg
                val a1 = b * scaleBg
                val a2 = a * scaleBg

                if (r2 >= bestR2) {
                    val duraMin = (-ti * (scaleTime / 60.0)) * 5.0
                    bestR2 = r2
                    bestWindow = windowAccels.size - 1
                    // The raw acceleration for now. The filtered one needs every window, so it is set
                    // after the loop.
                    best = Fit(accelCurrent, deltaPl, deltaPn, r2, max(0.0, duraMin), a0, a1, a2)
                }
            }
        }
        return best?.copy(accel = filteredAcceleration(windowAccels, bestWindow))
    }

    /**
     * The acceleration at window [index], after the light exponential filter that makes it steadier.
     *
     * The filter moves once for each window, in the order of the loop of the fit:
     * `state = 0.6 * state + 0.4 * acceleration of the window`. The answer is the state right after
     * the move of window [index].
     *
     * The filter keeps nothing from one call to the next. It starts at the one value that a full pass
     * over [windowAccels] gives back unchanged. A pass over `m` windows turns a start `s` into
     * `0.6^m * s + p`, where `p` is what the pass gives from a start of 0, so that value is
     * `p / (1 - 0.6^m)`. It is the value the old filter, which kept its state between calls, came to
     * when it was asked again and again for the same rows.
     *
     * @param windowAccels the raw acceleration of each window that has a fit, in the order of the
     * loop. It must not be empty.
     * @param index the place of the wanted window in [windowAccels].
     */
    fun filteredAcceleration(windowAccels: List<Double>, index: Int): Double {
        var onePassFromZero = 0.0
        var keptPart = 1.0
        for (accel in windowAccels) {
            onePassFromZero = ACCEL_FILTER_KEEP * onePassFromZero + ACCEL_FILTER_GAIN * accel
            keptPart *= ACCEL_FILTER_KEEP
        }
        var state = onePassFromZero / (1.0 - keptPart)
        for (k in 0..index) {
            state = ACCEL_FILTER_KEEP * state + ACCEL_FILTER_GAIN * windowAccels[k]
        }
        return state
    }

    /** The weighted mean of the three deltas. */
    fun combineDelta(d: Double, s: Double, l: Double, wD: Double, wS: Double, wL: Double): Double {
        val sumW = max(1e-9, wD + wS + wL)
        return (wD * d + wS * s + wL * l) / sumW
    }

    /** The slope of the fit, in mg/dL per 5 minutes, from which a rise counts as night growth. */
    fun nightSlopeThreshold(age: Int, stabilityMinutes: Double): Double {
        val ageBase = when {
            age <= 7  -> 3.5
            age <= 12 -> 4.5
            else      -> 5.0
        }
        val stabilityBonus = min(1.0, stabilityMinutes / 60.0)
        return max(2.5, ageBase - stabilityBonus)
    }
}
