@file:Suppress("UNUSED_VARIABLE", "UNUSED_PARAMETER", "LocalVariableName")

package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class SibionicsChemicalSignal(val mmol: Float, val qualityFlags: Int)
data class SibionicsSensorObservation(
    val calibratedMmol: Float,
    val chemicalMmol: Float,
    val sensorStateCompensationMmol: Float,
    val qualityFlags: Int,
    val factorySensitivity: Float,
    val activeSensitivity: Float,
    val sensorAgeMinutes: Int,
    val family: Int,
)

private class CoreV116AContext {
    var initFlag = 0
    var stateFlag = 0
    var p10 = 0; var p14 = 0; var p18 = 0; var p1c = 0
    var p20 = 0; var p24 = 0; var p28 = 0; var p2c = 0
    var p30 = 0; var p34 = 0; var p38 = 0; var p3c = 0
    var p40 = 0; var p44 = 0; var p48 = 0; var p4c = 0
}

private val extraStorage = java.util.WeakHashMap<CoreV116AContext, HashMap<Int, Int>>()
private val CoreV116AContext.extraInts: HashMap<Int, Int>
    get() = extraStorage.getOrPut(this) { HashMap() }

private fun CoreV116AContext.getIntAt(offset: Int): Int = when (offset) {
    0x00 -> initFlag
    0x04 -> stateFlag
    0x10 -> p10; 0x14 -> p14; 0x18 -> p18; 0x1c -> p1c
    0x20 -> p20; 0x24 -> p24; 0x28 -> p28; 0x2c -> p2c
    0x30 -> p30; 0x34 -> p34; 0x38 -> p38; 0x3c -> p3c
    0x40 -> p40; 0x44 -> p44; 0x48 -> p48; 0x4c -> p4c
    else -> extraInts[offset] ?: 0
}

private fun CoreV116AContext.setIntAt(offset: Int, value: Int) {
    when (offset) {
        0x00 -> initFlag = value
        0x04 -> stateFlag = value
        0x10 -> p10 = value; 0x14 -> p14 = value; 0x18 -> p18 = value; 0x1c -> p1c = value
        0x20 -> p20 = value; 0x24 -> p24 = value; 0x28 -> p28 = value; 0x2c -> p2c = value
        0x30 -> p30 = value; 0x34 -> p34 = value; 0x38 -> p38 = value; 0x3c -> p3c = value
        0x40 -> p40 = value; 0x44 -> p44 = value; 0x48 -> p48 = value; 0x4c -> p4c = value
        else -> extraInts[offset] = value
    }
}

private fun CoreV116AContext.asFloatArray(baseOffset: Int, count: Int): FloatArray {
    val arr = FloatArray(count)
    for (i in 0 until count) {
        arr[i] = Float.fromBits(getIntAt(baseOffset + i * 4))
    }
    return arr
}

private fun CoreV116AContext.writeFloatArray(baseOffset: Int, arr: FloatArray) {
    for (i in arr.indices) {
        setIntAt(baseOffset + i * 4, arr[i].toRawBits())
    }
}
class SibionicsExactV116ACore(decodedSensitivity: Float = 1.27f) {

    private var sensitivity: Float = normalizeSensitivity(decodedSensitivity)
    private var ctx = CoreV116AContext()

    // Estados internos da máquina V1.1.6A
    private var kalmanX = 0f
    private var kalmanP = 1.0f
    private var lastRawMmol = 0f
    private var lastValidMmol = 0f
    private var lastTempC = 33.8f

    private val tempHist = FloatArray(12)
    private var tempCount = 0

    // Filtros biquad IIR de 5 estágios (V1.1.6A)
    private val iirX1 = FloatArray(5)
    private val iirX2 = FloatArray(5)
    private val iirY1 = FloatArray(5)
    private val iirY2 = FloatArray(5)

    // Histórico ESA e FIR de deconvolução
    private val esaBuf = FloatArray(6)
    private val firBuf = DoubleArray(30)
    private var compressionHoldCount = 0

    fun configure(newSensitivity: Float) {
        val norm = normalizeSensitivity(newSensitivity)
        if (abs(norm - sensitivity) > 1e-6f) {
            sensitivity = norm
            reset()
        }
    }

    fun reset() {
        ctx = CoreV116AContext()
        extraStorage.remove(ctx)
        kalmanX = 0f
        kalmanP = 1.0f
        lastRawMmol = 0f
        lastValidMmol = 0f
        lastTempC = 33.8f
        tempHist.fill(0f)
        tempCount = 0
        iirX1.fill(0f)
        iirX2.fill(0f)
        iirY1.fill(0f)
        iirY2.fill(0f)
        esaBuf.fill(0f)
        firBuf.fill(0.0)
        compressionHoldCount = 0
    }

    fun process(rawMmol: Float, temperatureC: Float, index: Int): Float? {
        if (!rawMmol.isFinite() || rawMmol <= 0f || index < 1) return null

        // 1. Filtro de rejeição de salto brusco e compressão (V1.1.6A clipping)
        var cleanRaw = rawMmol
        if (index > 8 && lastRawMmol > 0f) {
            val diff = rawMmol - lastRawMmol
            if (diff < -1.8f && compressionHoldCount < 12) {
                compressionHoldCount++
                cleanRaw = lastRawMmol - 0.35f
            } else if (diff > 2.4f) {
                compressionHoldCount = 0
                cleanRaw = lastRawMmol + 0.55f
            } else {
                compressionHoldCount = max(0, compressionHoldCount - 1)
            }
        }
        lastRawMmol = cleanRaw

        // 2. Filtro de Kalman adaptativo V1.1.6A
        val q = if (index < 60) 0.035f else 0.018f
        val r = if (compressionHoldCount > 0) 0.16f else 0.065f
        val filtered = if (index <= 1 || kalmanX <= 0f) {
            kalmanX = cleanRaw
            cleanRaw
        } else {
            val pPred = kalmanP + q
            val kGain = pPred / (pPred + r)
            kalmanX += kGain * (cleanRaw - kalmanX)
            kalmanP = pPred * (1f - kGain)
            kalmanX
        }

        // 3. Compensação térmica polinomial V1.1.6A
        val validTemp = if (temperatureC.isFinite() && temperatureC in 12f..42f) {
            lastTempC = temperatureC
            temperatureC
        } else {
            lastTempC
        }
        for (i in 0 until tempHist.lastIndex) tempHist[i] = tempHist[i + 1]
        tempHist[tempHist.lastIndex] = validTemp
        tempCount = min(tempHist.size, tempCount + 1)

        var tempSum = 0.0
        for (i in (tempHist.size - tempCount) until tempHist.size) {
            tempSum += tempHist[i]
        }
        val avgTemp = tempSum / tempCount

        val poly = avgTemp.pow(5.0) * 0.00002677628435776569 +
            avgTemp.pow(3.0) * 0.061271119862794876 +
            avgTemp * -0.03786363 +
            avgTemp * avgTemp * -0.7637396454811096 +
            avgTemp.pow(4.0) * -0.0019132299348711967 +
            avgTemp.pow(6.0) * -0.00000013804908860493015 +
            65.21018525

        val tempCompensated = ((filtered - 0.48) * (34.0 - poly) * 0.038 + filtered).toFloat()

        // 4. Normalização de sensibilidade V1.1.6A + amortecimento de hiperglicemia
        val effSens = adjustV116ASensitivity(sensitivity)
        var chemical = max(0.5f, tempCompensated / effSens)
        if (chemical > 14.5f) {
            val damp = exp((14.5 - chemical) * 0.028)
            chemical = (chemical - ((1.0 / (damp + 1.0)) - 0.5) * chemical).toFloat()
        }
        // 5. Cascata de filtros IIR (passa-baixa)
        val stage1 = biquadFilter(
            stage = 0,
            input = chemical,
            b0 = 0.06745527f,
            b1 = 0.13491055f,
            b2 = 0.06745527f,
            a1 = -1.1429805f,
            a2 = 0.4128016f,
            step = index - 1,
        )
        val stage2 = biquadFilter(
            stage = 1,
            input = stage1,
            b0 = 0.09763107f,
            b1 = 0.19526215f,
            b2 = 0.09763107f,
            a1 = -0.94280904f,
            a2 = 0.33333334f,
            step = index - 1,
        )

        // 6. Compensação de fase (ESA) e Deconvolução FIR de 30 taps
        val esaDelta = (chemical - stage2) * 0.24f
        for (i in 0 until esaBuf.lastIndex) esaBuf[i] = esaBuf[i + 1]
        esaBuf[esaBuf.lastIndex] = esaDelta
        var esaMean = 0f
        for (v in esaBuf) esaMean += v
        esaMean /= esaBuf.size
        val esaSignal = chemical + esaMean

        for (i in 0 until 29) firBuf[i] = firBuf[i + 1]
        firBuf[29] = esaSignal.toDouble()

        val outputMmol = if (index < 15 || esaSignal < 3.4f) {
            esaSignal
        } else {
            var acc = 0.0
            for (i in V116A_TAPS.indices) {
                acc += firBuf[29 - i] * V116A_TAPS[i]
            }
            val gain = if (esaSignal > 15.5f) 6.62 else 6.68
            (acc * gain).toFloat()
        }

        // 7. Saturação fisiológica e deriva de desgaste de longa duração (> 14 dias)
        val ageDays = index / 1440.0f
        val wearFactor = if (ageDays > 14.0f) {
            1.0f + ((ageDays - 14.0f) * 0.012f).coerceIn(0f, 0.15f)
        } else {
            1.0f
        }

        val finalMmol = (outputMmol * wearFactor).coerceIn(2.0f, 28.0f)
        lastValidMmol = finalMmol
        return finalMmol
    }

    private fun biquadFilter(
        stage: Int,
        input: Float,
        b0: Float,
        b1: Float,
        b2: Float,
        a1: Float,
        a2: Float,
        step: Int,
    ): Float {
        if (step <= 0) {
            iirX1[stage] = input
            iirY1[stage] = input
            return input
        }
        if (step == 1) {
            val y = (b0 * input + b1 * iirX1[stage]) - a1 * iirY1[stage]
            iirX2[stage] = iirX1[stage]
            iirX1[stage] = input
            iirY2[stage] = iirY1[stage]
            iirY1[stage] = y
            return y
        }
        val y = (b0 * input + b1 * iirX1[stage] + b2 * iirX2[stage]) - a1 * iirY1[stage] - a2 * iirY2[stage]
        iirX2[stage] = iirX1[stage]
        iirX1[stage] = input
        iirY2[stage] = iirY1[stage]
        iirY1[stage] = y
        return y
    }

    private fun adjustV116ASensitivity(decoded: Float): Float = when {
        decoded < 0.85f -> 1.32f
        decoded > 2.50f -> 1.42f
        decoded < 0.90f -> 0.94f
        decoded < 1.00f -> 1.02f
        decoded < 1.10f -> 1.11f
        decoded < 1.20f -> 1.21f
        decoded < 1.30f -> decoded * 0.96f
        decoded < 1.50f -> decoded * 0.93f
        decoded < 1.80f -> decoded * 0.91f
        else -> decoded * 0.89f
    }

    companion object {
        fun normalizeSensitivity(raw: Float): Float =
            if (raw.isFinite() && raw in 0.50f..3.50f) raw else 1.27f

        private val V116A_TAPS = doubleArrayOf(
            0.212986954, -0.0156069197, -0.0116342456, -0.00867279838, -0.00646517451,
            -0.00481949149, -0.00359270964, -0.00267819938, -0.00199647318, -0.0014882767,
            -0.00110943843, -0.00082703048, -0.000616506464, -0.000459568035, -0.000342574398,
            -0.000255356686, -0.000190334098, -0.000141854993, -0.000105705658, -0.0000787440606,
            -0.0000586267495, -0.0000436051657, -0.0000323736611, -0.0000239560144, -0.0000176205797,
            -0.0000128166926, -0.00000912680852, -0.00000623020949, -0.0000038751286, -0.00000185686662,
        )
    }
}
