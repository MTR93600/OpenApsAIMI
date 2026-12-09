package app.aaps.plugins.source.sibionics

import kotlin.math.abs

class SibionicsAlgorithmEngine(
    private var variant: SibionicsConstants.Variant = SibionicsConstants.Variant.SB2_SPLIT,
    private var decodedSensitivity: Float = 1.27f,
) {
    private val v115g = SibionicsV115GAlgorithm(decodedSensitivity)
    private val v116a = SibionicsExactV116ACore(decodedSensitivity)

    private var calibrationSlope: Float = 1.0f
    private var calibrationOffsetMmol: Float = 0.0f
    private var lastRawMmol: Float = Float.NaN

    fun configure(newVariant: SibionicsConstants.Variant, newSensitivity: Float) {
        val normSens = newSensitivity.takeIf { it.isFinite() && it in 0.5f..3.5f } ?: 1.27f
        val changed = (variant != newVariant) || abs(decodedSensitivity - normSens) > 1e-5f
        variant = newVariant
        decodedSensitivity = normSens
        v115g.configure(normSens)
        v116a.configure(normSens)
        if (changed) {
            calibrationSlope = 1.0f
            calibrationOffsetMmol = 0.0f
        }
    }

    fun reset() {
        v115g.reset()
        v116a.reset()
        calibrationSlope = 1.0f
        calibrationOffsetMmol = 0.0f
        lastRawMmol = Float.NaN
    }

    fun applyCalibration(fingerstickMgdl: Int, currentSensorMgdl: Float?) {
        if (fingerstickMgdl !in 20..600) return
        val targetMmol = fingerstickMgdl / 18.0f
        val baseMmol = (currentSensorMgdl?.div(18.0f)) ?: lastRawMmol
        if (!baseMmol.isFinite() || baseMmol <= 1.0f) {
            calibrationOffsetMmol = (targetMmol - 5.5f).coerceIn(-3.0f, 3.0f)
            return
        }
        val ratio = (targetMmol / baseMmol).coerceIn(0.65f, 1.45f)
        calibrationSlope = (0.7f * ratio + 0.3f * calibrationSlope).coerceIn(0.65f, 1.45f)
        val residual = targetMmol - (baseMmol * calibrationSlope)
        calibrationOffsetMmol = residual.coerceIn(-2.0f, 2.0f)
    }

    fun clearCalibrations() {
        calibrationSlope = 1.0f
        calibrationOffsetMmol = 0.0f
    }

    fun processReading(record: SibionicsRawRecord): Float? {
        val baseMmol = if (variant.usesV116A) {
            v116a.process(record.rawCurrent, record.temperatureC, record.index)
        } else {
            v115g.process(record.rawCurrent, record.temperatureC, record.index)
        } ?: return null

        lastRawMmol = baseMmol
        val calibratedMmol = (baseMmol * calibrationSlope + calibrationOffsetMmol).coerceIn(2.0f, 30.0f)
        return calibratedMmol * 18.0f
    }
}
