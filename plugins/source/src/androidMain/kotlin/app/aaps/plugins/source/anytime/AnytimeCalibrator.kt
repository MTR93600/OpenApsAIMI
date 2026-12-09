package app.aaps.plugins.source.anytime

import kotlin.math.abs

data class AnytimeCalibratedReading(
    val glucoseId: Int,
    val rawCurrentNa: Float,
    val backgroundCurrentNa: Float,
    val temperatureC: Float,
    val glucoseMmol: Float,
    val glucoseMgdl: Float,
    val hasReferenceCalibration: Boolean,
)

class AnytimeCalibrator(
    private val k: Float,
    private val r: Float,
) {
    private var tempSmoothPrev: Float? = null
    private var filteredPrev: Float? = null
    private var lastGlucoseId: Int = -1
    private var lastReferenceBgMmol: Float? = null
    private var lastReferenceGlucoseId: Int? = null
    private var scaleFactor: Float = 1.0f

    fun setReferenceBgMmol(bgMmol: Float, glucoseId: Int) {
        if (bgMmol <= 0f || !bgMmol.isFinite()) return
        lastReferenceBgMmol = bgMmol
        lastReferenceGlucoseId = glucoseId
    }

    fun applyReferenceBgMmol(bgMmol: Float, currentGlucoseId: Int, currentEstimateMmol: Float): Float {
        if (bgMmol <= 0f || currentEstimateMmol <= 0f) return currentEstimateMmol
        lastReferenceBgMmol = bgMmol
        lastReferenceGlucoseId = currentGlucoseId
        scaleFactor = (bgMmol / currentEstimateMmol).coerceIn(0.5f, 2.0f)
        return (currentEstimateMmol * scaleFactor).coerceAtLeast(AnytimeConstants.ALGO_MMOL_FLOOR.toFloat())
    }

    fun calibrate(record: AnytimeRawRecord): AnytimeCalibratedReading {
        val id = record.glucoseId
        val dtReadings = if (lastGlucoseId >= 0 && id > lastGlucoseId) id - lastGlucoseId else 1
        lastGlucoseId = id

        val tempSmooth = smoothTemperature(record.temperatureC, dtReadings)
        val effectiveCurrent = (record.iwNa - record.ibNa).coerceAtLeast(0.05f)
        val filteredCurrent = filterCurrent(effectiveCurrent, dtReadings)

        val safeK = if (k > 0f) k else 1.0f
        val safeR = if (r > 0f) r else 1.0f
        val baseMmol = ((filteredCurrent / (safeK * safeR)) * scaleFactor)
            .coerceAtLeast(AnytimeConstants.ALGO_MMOL_FLOOR.toFloat())
        val baseMgdl = baseMmol * 18.0f

        return AnytimeCalibratedReading(
            glucoseId = id,
            rawCurrentNa = record.iwNa,
            backgroundCurrentNa = record.ibNa,
            temperatureC = tempSmooth,
            glucoseMmol = baseMmol,
            glucoseMgdl = baseMgdl,
            hasReferenceCalibration = lastReferenceBgMmol != null,
        )
    }

    fun exportTempSmoothPrev(): Float? = tempSmoothPrev

    fun exportFilteredPrev(): Float? = filteredPrev

    fun exportLastGlucoseId(): Int = lastGlucoseId

    fun restoreState(
        tempSmooth: Float?,
        filtered: Float?,
        lastId: Int,
        refBgMmol: Float?,
        refBgId: Int?,
        appliedBgId: Int?,
    ) {
        tempSmoothPrev = tempSmooth
        filteredPrev = filtered
        lastGlucoseId = lastId
        lastReferenceBgMmol = refBgMmol
        lastReferenceGlucoseId = appliedBgId ?: refBgId
    }

    private fun smoothTemperature(tempC: Float, dtReadings: Int): Float {
        val prev = tempSmoothPrev ?: run {
            tempSmoothPrev = tempC
            return tempC
        }
        val alpha = (0.25f * dtReadings.coerceIn(1, 10)).coerceAtMost(0.85f)
        val next = prev + alpha * (tempC - prev)
        tempSmoothPrev = next
        return next
    }

    private fun filterCurrent(currentNa: Float, dtReadings: Int): Float {
        val prev = filteredPrev ?: run {
            filteredPrev = currentNa
            return currentNa
        }
        val jump = abs(currentNa - prev)
        val baseAlpha = if (jump > 5f) 0.2f else 0.45f
        val alpha = (baseAlpha * dtReadings.coerceIn(1, 10)).coerceAtMost(0.9f)
        val next = prev + alpha * (currentNa - prev)
        filteredPrev = next
        return next
    }
}