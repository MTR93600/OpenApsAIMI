package app.aaps.plugins.source.anytime

import kotlin.math.sqrt

internal object AnytimeTrendEstimator {

    data class Point(val timestampMs: Long, val mmol: Float)

    data class Estimate(val slopeMmolPerMin: Float, val noiseMmol: Float)

    fun estimate(points: List<Point>): Estimate? {
        if (points.size < 3) return null
        val t0 = points.first().timestampMs
        val xs = points.map { (it.timestampMs - t0) / 60_000.0 }
        val ys = points.map { it.mmol.toDouble() }
        val meanX = xs.average()
        val meanY = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in points.indices) {
            val dx = xs[i] - meanX
            sxx += dx * dx
            sxy += dx * (ys[i] - meanY)
        }
        if (sxx <= 1e-9) return Estimate(slopeMmolPerMin = 0f, noiseMmol = 0f)
        val slope = sxy / sxx
        val intercept = meanY - slope * meanX
        var sse = 0.0
        for (i in points.indices) {
            val residual = ys[i] - (intercept + slope * xs[i])
            sse += residual * residual
        }
        val noise = sqrt(sse / points.size)
        return Estimate(slopeMmolPerMin = slope.toFloat(), noiseMmol = noise.toFloat())
    }
}