package app.aaps.plugins.source.anytime

import kotlin.math.max

internal object AnytimeCt5RawScale {
    private const val MIN_IW_NA = 0.25f
    private const val MIN_SCALE = 1.0f
    private const val MAX_SCALE = 250.0f
    private const val MAX_SAMPLES = 200

    fun learn(
        currentScale: Float,
        sampleCount: Int,
        iwNa: Float,
        glucoseMgdl: Int,
    ): Pair<Float, Int> {
        if (iwNa < MIN_IW_NA || glucoseMgdl !in 20..600) {
            return currentScale to sampleCount
        }
        val observed = (glucoseMgdl.toFloat() / iwNa).coerceIn(MIN_SCALE, MAX_SCALE)
        val nextCount = (sampleCount + 1).coerceAtMost(MAX_SAMPLES)
        val nextScale = if (sampleCount <= 0 || currentScale !in MIN_SCALE..MAX_SCALE) {
            observed
        } else {
            val weight = 1f / nextCount.toFloat().coerceAtMost(25f)
            (currentScale * (1f - weight) + observed * weight).coerceIn(MIN_SCALE, MAX_SCALE)
        }
        return nextScale to nextCount
    }

    fun estimateGlucoseMgdl(scale: Float, sampleCount: Int, iwNa: Float): Float? {
        if (sampleCount <= 0 || scale !in MIN_SCALE..MAX_SCALE || iwNa < MIN_IW_NA) return null
        return max(36f, scale * iwNa).coerceIn(36f, 600f)
    }
}