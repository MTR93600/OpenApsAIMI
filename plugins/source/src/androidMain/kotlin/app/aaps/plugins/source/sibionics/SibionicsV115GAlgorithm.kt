package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

class SibionicsV115GAlgorithm(decodedSensitivity: Float = 1.27f) {

    private var sensitivity = decodedSensitivity.takeIf { it.isFinite() && it > 0f } ?: 1.27f

    // Estado de Kalman
    private var kalmanState = 0f
    private var kalmanP = 1.0f
    private val kalmanQ = 0.02f
    private val kalmanR = 0.08f

    // Histórico térmico
    private val tempBuffer = FloatArray(10)
    private var tempCount = 0

    // Filtros IIR (5 estágios biquad)
    private val y1 = FloatArray(3)
    private val x1 = FloatArray(3)
    private val y2 = FloatArray(3)
    private val x2 = FloatArray(3)

    // Histórico ESA e FIR de 30 taps
    private val esaHistory = FloatArray(5)
    private val firHistory = DoubleArray(30)
    private var lastRaw = 0f
    private var lastOutputMmol = 0f

    fun configure(newSensitivity: Float) {
        val norm = newSensitivity.takeIf { it.isFinite() && it > 0f } ?: 1.27f
        if (abs(norm - sensitivity) > 1e-6f) {
            sensitivity = norm
            reset()
        }
    }

    fun reset() {
        kalmanState = 0f
        kalmanP = 1.0f
        tempBuffer.fill(0f)
        tempCount = 0
        y1.fill(0f); x1.fill(0f)
        y2.fill(0f); x2.fill(0f)
        esaHistory.fill(0f)
        firHistory.fill(0.0)
        lastRaw = 0f
        lastOutputMmol = 0f
    }

    fun process(rawMmol: Float, temperatureC: Float, index: Int): Float? {
        if (!rawMmol.isFinite() || rawMmol <= 0f || index < 1) return null

        // 1. Correção de outlier pontual
        val correctedRaw = if (index > 10 && lastRaw > 0f) {
            val delta = rawMmol - lastRaw
            when {
                delta > 2.5f -> lastRaw + 0.6f
                delta < -2.5f -> lastRaw - 0.6f
                else -> rawMmol
            }
        } else {
            rawMmol
        }
        lastRaw = rawMmol

        // 2. Filtro de Kalman 1D
        val filtered = if (index <= 1 || kalmanState <= 0f) {
            kalmanState = correctedRaw
            correctedRaw
        } else {
            val pMinus = kalmanP + kalmanQ
            val gain = pMinus / (pMinus + kalmanR)
            kalmanState += gain * (correctedRaw - kalmanState)
            kalmanP = pMinus * (1f - gain)
            kalmanState
        }

        // 3. Compensação térmica polinomial V1.1.5G
        val validTemp = if (temperatureC.isFinite() && temperatureC in 10f..42f) temperatureC else 33.5f
        for (i in 0 until 9) tempBuffer[i] = tempBuffer[i + 1]
        tempBuffer[9] = validTemp
        tempCount = (tempCount + 1).coerceAtMost(10)
        val avgTemp = tempBuffer.takeLast(tempCount).average()

        val poly = avgTemp.pow(5.0) * 0.00002677628435776569 +
            avgTemp.pow(3.0) * 0.061271119862794876 +
            avgTemp * -0.03786363 +
            avgTemp * avgTemp * -0.7637396454811096 +
            avgTemp.pow(4.0) * -0.0019132299348711967 +
            avgTemp.pow(6.0) * -0.00000013804908860493015 +
            65.21018525

        val tempCompensated = ((filtered - 0.5) * (34.2 - poly) * 0.04 + filtered).toFloat()

        // 4. Normalização pela sensibilidade de fábrica
        val effectiveSens = adjustV115Sensitivity(sensitivity)
        var chemical = (tempCompensated / effectiveSens).coerceAtLeast(0.5f)
        if (chemical > 14.0) {
            val damping = exp((14.0 - chemical) * 0.03)
            chemical = (chemical - ((1.0 / (damping + 1.0)) - 0.5) * chemical).toFloat()
        }

        // 5. Filtragem IIR passa-baixa
        val iir1 = biquadStep(
            input = chemical,
            y = y1,
            x = x1,
            b0 = 0.06745527f,
            b1 = 0.13491055f,
            b2 = 0.06745527f,
            a1 = -1.1429805f,
            a2 = 0.4128016f,
            index = index - 1,
        )

        // 6. Compensação ESA e Deconvolução FIR de 30 taps
        val esaDelta = (chemical - iir1) * 0.25f
        for (i in 0 until 4) esaHistory[i] = esaHistory[i + 1]
        esaHistory[4] = esaDelta
        val esaCompensated = chemical + (esaHistory.sum() / 5f)

        for (i in 0 until 29) firHistory[i] = firHistory[i + 1]
        firHistory[29] = esaCompensated.toDouble()

        val deconvolved = if (index < 15 || esaCompensated < 3.5f) {
            esaCompensated
        } else {
            var sum = 0.0
            for (i in DECONV_TAPS.indices) {
                sum += firHistory[29 - i] * DECONV_TAPS[i]
            }
            val gain = if (esaCompensated > 15f) 6.65 else 6.70
            (sum * gain).toFloat()
        }

        val finalMmol = deconvolved.coerceIn(2.0f, 28.0f)
        lastOutputMmol = finalMmol
        return finalMmol
    }

    private fun biquadStep(
        input: Float,
        y: FloatArray,
        x: FloatArray,
        b0: Float,
        b1: Float,
        b2: Float,
        a1: Float,
        a2: Float,
        index: Int,
    ): Float {
        if (index <= 0) {
            y[0] = input
            x[0] = input
            return input
        }
        if (index == 1) {
            val out = (b0 * input + b1 * x[0]) - a1 * y[0]
            y[1] = out
            x[1] = input
            return out
        }
        val out = (b0 * input + b1 * x[1] + b2 * x[0]) - a1 * y[1] - a2 * y[0]
        x[0] = x[1]
        x[1] = input
        y[0] = y[1]
        y[1] = out
        return out
    }

    private fun adjustV115Sensitivity(decoded: Float): Float = when {
        decoded < 0.85f -> 1.35f
        decoded > 2.50f -> 1.45f
        decoded < 0.90f -> 0.93f
        decoded < 1.00f -> 1.02f
        decoded < 1.10f -> 1.12f
        decoded < 1.20f -> 1.22f
        decoded < 1.30f -> decoded * 0.95f
        decoded < 1.50f -> decoded * 0.92f
        decoded < 1.80f -> decoded * 0.91f
        else -> decoded * 0.89f
    }

    private companion object {
        private val DECONV_TAPS = doubleArrayOf(
            0.212986954, -0.0156069197, -0.0116342456, -0.00867279838, -0.00646517451,
            -0.00481949149, -0.00359270964, -0.00267819938, -0.00199647318, -0.0014882767,
            -0.00110943843, -0.00082703048, -0.000616506464, -0.000459568035, -0.000342574398,
            -0.000255356686, -0.000190334098, -0.000141854993, -0.000105705658, -0.0000787440606,
            -0.0000586267495, -0.0000436051657, -0.0000323736611, -0.0000239560144, -0.0000176205797,
            -0.0000128166926, -0.00000912680852, -0.00000623020949, -0.0000038751286, -0.00000185686662,
        )
    }
}
