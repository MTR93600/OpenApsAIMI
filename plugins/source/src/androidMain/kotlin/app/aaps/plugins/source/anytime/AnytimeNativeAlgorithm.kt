package app.aaps.plugins.source.anytime

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class AnytimeNativeState(
    val lastValid: Int = 0,
    val lastValue: Double = 0.0,
    val lastValidSlope: Double = 0.0,
    val lastValidAge: Int = 0,
    val kValue: Double = 0.0,
    val rValue: Double = 0.0,
    val rawSmoothLast: Double = 0.0,
    val tempLast: Double = 0.0,
    val tempSmoothLast: Double = 0.0,
    val tempBaseline: Double = 0.0,
    val iwHistory: DoubleArray = DoubleArray(40),
    val iwHistCount: Int = 0,
    val iwHistHead: Int = 0,
    val i0: Double = 0.0,
    val i0Initialized: Int = 0,
    val i0HoldCounter: Int = 0,
    val s: Double = 0.0,
    val sInitialized: Int = 0,
    val sHoldCounter: Int = 0,
    val lastIdx: Int = -1,
    val lastRaw: Double = 0.0,
    val lastTemp: Double = 0.0,
    val lastCalcGlu: Double = 0.0,
    val lastTrend: Int = 4,
    val lastErrCode: Int = 0,
    val lastWarnCode: Int = 0,
    val noiseHighCount: Int = 0,
    val noiseLowCount: Int = 0,
    val detachHighCount: Int = 0,
    val detachLowCount: Int = 0,
    val isFirst: Int = 1,
    val hasCalibrated: Int = 0,
    val lastCalBg: Double = 0.0,
    val lastCalRaw: Double = 0.0,
    val lastCalIdx: Int = -1,
    val lastCalAge: Int = 0,
    val error: Int = 0,
    val glucose: Double = 0.0,
    val trend: Int = 4,
    val isFirstPoint: Int = 0,
    val warn: Int = 0,
    val isFinish: Int = 0,
    val raw: Double = 0.0,
    val k: Double = 0.0,
    val r: Double = 0.0,
) {
    fun copyDeep(): AnytimeNativeState = copy(iwHistory = iwHistory.copyOf())

    fun toHex(): String {
        val buf = ByteBuffer.allocate(STATE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(lastValid)
        buf.putDouble(lastValue)
        buf.putDouble(lastValidSlope)
        buf.putInt(lastValidAge)
        buf.putDouble(kValue)
        buf.putDouble(rValue)
        buf.putDouble(rawSmoothLast)
        buf.putDouble(tempLast)
        buf.putDouble(tempSmoothLast)
        buf.putDouble(tempBaseline)
        for (i in 0 until IW_HIST_CAP) {
            buf.putDouble(iwHistory.getOrElse(i) { 0.0 })
        }
        buf.putInt(iwHistCount)
        buf.putInt(iwHistHead)
        buf.putDouble(i0)
        buf.putInt(i0Initialized)
        buf.putInt(i0HoldCounter)
        buf.putDouble(s)
        buf.putInt(sInitialized)
        buf.putInt(sHoldCounter)
        buf.putInt(lastIdx)
        buf.putDouble(lastRaw)
        buf.putDouble(lastTemp)
        buf.putDouble(lastCalcGlu)
        buf.putInt(lastTrend)
        buf.putInt(lastErrCode)
        buf.putInt(lastWarnCode)
        buf.putInt(noiseHighCount)
        buf.putInt(noiseLowCount)
        buf.putInt(detachHighCount)
        buf.putInt(detachLowCount)
        buf.putInt(isFirst)
        buf.putInt(hasCalibrated)
        buf.putDouble(lastCalBg)
        buf.putDouble(lastCalRaw)
        buf.putInt(lastCalIdx)
        buf.putInt(lastCalAge)
        buf.putInt(error)
        buf.putDouble(glucose)
        buf.putInt(trend)
        buf.putInt(isFirstPoint)
        buf.putInt(warn)
        buf.putInt(isFinish)
        buf.putDouble(raw)
        buf.putDouble(k)
        buf.putDouble(r)
        val arr = buf.array()
        val out = StringBuilder(arr.size * 2)
        for (b in arr) {
            out.append(HEX_CHARS[(b.toInt() ushr 4) and 0xF])
            out.append(HEX_CHARS[b.toInt() and 0xF])
        }
        return out.toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AnytimeNativeState) return false
        return toHex() == other.toHex()
    }

    override fun hashCode(): Int = toHex().hashCode()

    companion object {
        private const val IW_HIST_CAP = 40
        private const val STATE_BYTES = 568
        private const val HEX_CHARS = "0123456789abcdef"

        fun fromHex(hex: String?): AnytimeNativeState? {
            if (hex == null) return null
            val clean = hex.trim()
            if (clean.length != STATE_BYTES * 2) return null
            val bytes = ByteArray(STATE_BYTES)
            for (i in 0 until STATE_BYTES) {
                val hi = Character.digit(clean[i * 2], 16)
                val lo = Character.digit(clean[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val lastValid = buf.int
            val lastValue = buf.double
            val lastValidSlope = buf.double
            val lastValidAge = buf.int
            val kValue = buf.double
            val rValue = buf.double
            val rawSmoothLast = buf.double
            val tempLast = buf.double
            val tempSmoothLast = buf.double
            val tempBaseline = buf.double
            val iwHist = DoubleArray(IW_HIST_CAP) { buf.double }
            val iwHistCount = buf.int
            val iwHistHead = buf.int
            val i0 = buf.double
            val i0Initialized = buf.int
            val i0HoldCounter = buf.int
            val s = buf.double
            val sInitialized = buf.int
            val sHoldCounter = buf.int
            val lastIdx = buf.int
            val lastRaw = buf.double
            val lastTemp = buf.double
            val lastCalcGlu = buf.double
            val lastTrend = buf.int
            val lastErrCode = buf.int
            val lastWarnCode = buf.int
            val noiseHighCount = buf.int
            val noiseLowCount = buf.int
            val detachHighCount = buf.int
            val detachLowCount = buf.int
            val isFirst = buf.int
            val hasCalibrated = buf.int
            val lastCalBg = buf.double
            val lastCalRaw = buf.double
            val lastCalIdx = buf.int
            val lastCalAge = buf.int
            val error = buf.int
            val glucose = buf.double
            val trend = buf.int
            val isFirstPoint = buf.int
            val warn = buf.int
            val isFinish = buf.int
            val raw = buf.double
            val k = buf.double
            val r = buf.double
            return AnytimeNativeState(
                lastValid = lastValid,
                lastValue = lastValue,
                lastValidSlope = lastValidSlope,
                lastValidAge = lastValidAge,
                kValue = kValue,
                rValue = rValue,
                rawSmoothLast = rawSmoothLast,
                tempLast = tempLast,
                tempSmoothLast = tempSmoothLast,
                tempBaseline = tempBaseline,
                iwHistory = iwHist,
                iwHistCount = iwHistCount,
                iwHistHead = iwHistHead,
                i0 = i0,
                i0Initialized = i0Initialized,
                i0HoldCounter = i0HoldCounter,
                s = s,
                sInitialized = sInitialized,
                sHoldCounter = sHoldCounter,
                lastIdx = lastIdx,
                lastRaw = lastRaw,
                lastTemp = lastTemp,
                lastCalcGlu = lastCalcGlu,
                lastTrend = lastTrend,
                lastErrCode = lastErrCode,
                lastWarnCode = lastWarnCode,
                noiseHighCount = noiseHighCount,
                noiseLowCount = noiseLowCount,
                detachHighCount = detachHighCount,
                detachLowCount = detachLowCount,
                isFirst = isFirst,
                hasCalibrated = hasCalibrated,
                lastCalBg = lastCalBg,
                lastCalRaw = lastCalRaw,
                lastCalIdx = lastCalIdx,
                lastCalAge = lastCalAge,
                error = error,
                glucose = glucose,
                trend = trend,
                isFirstPoint = isFirstPoint,
                warn = warn,
                isFinish = isFinish,
                raw = raw,
                k = k,
                r = r,
            )
        }
    }
}

object AnytimeNativeAlgorithm {

    private const val IW_HIST_CAP = 40
    private const val SAMPLE_PERIOD_MIN = 3.0
    private const val MAX_AGE_MINUTES = 23040.0
    private const val GLUCOSE_CLAMP_LOW_MMOL = 2.2
    private const val GLUCOSE_CLAMP_HIGH_MMOL = 22.0
    private const val SENSITIVITY_FALLBACK_NA_PER_MMOL = 0.08
    private const val BASELINE_HOLD_POINTS = 10
    private const val SENSITIVITY_HOLD_POINTS = 10
    private const val NOISE_HIGH_LIMIT = 2
    private const val NOISE_LOW_LIMIT = 2
    private const val DETACH_HIGH_LIMIT = 3
    private const val DETACH_LOW_LIMIT = 3

    fun createState(): AnytimeNativeState = AnytimeNativeState()

    fun setCal(
        state: AnytimeNativeState,
        k: Double,
        r: Double,
        reserve: DoubleArray = DoubleArray(4),
    ): AnytimeNativeState {
        val kVal = if (k > 0.0) k else 1.0
        val rVal = if (r > 0.0) r else 1.0
        val sInit = if (rVal > 0.0) rVal else SENSITIVITY_FALLBACK_NA_PER_MMOL
        val i0Init = if (reserve.isNotEmpty() && reserve[0] > 0.0) reserve[0] else state.i0
        return state.copy(
            kValue = kVal,
            rValue = rVal,
            k = kVal,
            r = rVal,
            i0 = i0Init,
            i0Initialized = if (i0Init > 0.0) 1 else state.i0Initialized,
            s = sInit,
            sInitialized = 1,
            isFirst = 1,
            hasCalibrated = 1,
            lastCalBg = 0.0,
            lastCalRaw = 0.0,
            lastCalIdx = -1,
            lastCalAge = 0,
            error = 0,
            isFinish = 0,
        )
    }

    fun inputBg(
        state: AnytimeNativeState,
        bgValue: Double,
        rawValue: Double,
        curIndex: Int,
        age: Int,
        reserve: DoubleArray = DoubleArray(4),
    ): AnytimeNativeState {
        val kVal = if (state.kValue > 0.0) state.kValue else (if (state.k > 0.0) state.k else 1.0)
        val rVal = if (state.rValue > 0.0) state.rValue else (if (state.r > 0.0) state.r else 1.0)
        val denom = max(0.05, bgValue * kVal)
        val derivedSlope = if (rawValue > 0.0 && bgValue > 0.5) {
            max(0.01, (rawValue - state.i0.coerceAtLeast(0.0)) / denom)
        } else {
            max(0.01, state.s.coerceAtLeast(SENSITIVITY_FALLBACK_NA_PER_MMOL))
        }
        val reserveScale = if (reserve.isNotEmpty() && reserve[0] > 0.0) 1.0 else 1.0
        return state.copy(
            kValue = kVal,
            rValue = rVal,
            k = kVal,
            r = rVal,
            s = derivedSlope * reserveScale,
            sInitialized = 1,
            sHoldCounter = SENSITIVITY_HOLD_POINTS,
            hasCalibrated = 1,
            lastCalBg = bgValue,
            lastCalRaw = rawValue,
            lastCalIdx = curIndex,
            lastCalAge = age,
            error = 0,
        )
    }

    fun calcGlucose(
        state: AnytimeNativeState,
        rawInput: Double,
        tempInput: Double,
        curIndex: Int,
        age: Int,
        reserve: DoubleArray = DoubleArray(4),
    ): AnytimeNativeState {
        val iwHist = state.iwHistory.copyOf()
        val iw = if (rawInput.isFinite() && rawInput >= 0.0) rawInput else state.lastRaw.coerceAtLeast(0.0)
        val temp = if (tempInput.isFinite() && tempInput > -20.0 && tempInput < 60.0) {
            tempInput
        } else if (state.tempLast > -20.0) {
            state.tempLast
        } else {
            35.0
        }

        val count = min(IW_HIST_CAP, state.iwHistCount + 1)
        val head = if (state.iwHistCount == 0) 0 else (state.iwHistHead + 1) % IW_HIST_CAP
        iwHist[head] = iw

        val tempSmooth = if (state.isFirst == 1 || state.tempSmoothLast == 0.0) {
            temp
        } else {
            0.25 * temp + 0.75 * state.tempSmoothLast
        }
        val tempBase = if (state.tempBaseline == 0.0) tempSmooth else state.tempBaseline
        val tempComp = 1.0 + 0.02 * (tempSmooth - tempBase).coerceIn(-8.0, 8.0)

        val rawSmooth = if (state.isFirst == 1 || state.rawSmoothLast == 0.0) {
            iw
        } else {
            0.35 * iw + 0.65 * state.rawSmoothLast
        }

        val iwMean = computeWindowMean(iwHist, count, head, 6)
        val iwStd = computeWindowStd(iwHist, count, head, 10, iwMean)

        var i0 = state.i0
        var i0Init = state.i0Initialized
        var i0Hold = state.i0HoldCounter
        if (i0Init == 0 || (i0Hold <= 0 && iwMean > 0.0)) {
            val candidateBaseline = min(iwMean, iw).coerceAtLeast(0.0)
            i0 = if (i0Init == 0) candidateBaseline else (0.2 * candidateBaseline + 0.8 * i0)
            i0Init = 1
            i0Hold = BASELINE_HOLD_POINTS
        } else if (i0Hold > 0) {
            i0Hold--
        }

        val kVal = if (state.kValue > 0.0) state.kValue else (if (state.k > 0.0) state.k else 1.0)
        val rVal = if (state.rValue > 0.0) state.rValue else (if (state.r > 0.0) state.r else 1.0)
        var sVal = if (state.sInitialized == 1 && state.s > 0.0) {
            state.s
        } else if (rVal > 0.0) {
            rVal
        } else {
            SENSITIVITY_FALLBACK_NA_PER_MMOL
        }
        var sInit = if (state.sInitialized == 1) 1 else 0
        var sHold = state.sHoldCounter
        if (sHold > 0) {
            sHold--
        } else if (state.hasCalibrated == 0 && iwMean > i0 && kVal > 0.0) {
            val autoS = max(0.02, ((iwMean - i0) / kVal) / 6.5)
            sVal = 0.15 * autoS + 0.85 * sVal
            sInit = 1
        }

        var noiseHigh = state.noiseHighCount
        var noiseLow = state.noiseLowCount
        var detachHigh = state.detachHighCount
        var detachLow = state.detachLowCount

        if (iwStd > 3.5) {
            noiseHigh++
            noiseLow = 0
        } else if (iwStd < 0.15 && count >= 12) {
            noiseLow++
            noiseHigh = 0
        } else {
            noiseHigh = max(0, noiseHigh - 1)
            noiseLow = max(0, noiseLow - 1)
        }

        if (iw > 35.0) {
            detachHigh++
            detachLow = 0
        } else if (iw < 0.05 && age > 30) {
            detachLow++
            detachHigh = 0
        } else {
            detachHigh = max(0, detachHigh - 1)
            detachLow = max(0, detachLow - 1)
        }

        var errCode = 0
        var warnCode = 0
        if (detachHigh >= DETACH_HIGH_LIMIT || detachLow >= DETACH_LOW_LIMIT) {
            errCode = 2
            warnCode = 2
        } else if (noiseHigh >= NOISE_HIGH_LIMIT || noiseLow >= NOISE_LOW_LIMIT) {
            errCode = 1
            warnCode = 1
        } else if (age > MAX_AGE_MINUTES.toInt()) {
            warnCode = 4
        }

        val effectiveSignal = max(0.0, (rawSmooth - i0) * tempComp)
        val rawGlucose = if (sVal > 1e-6) {
            (effectiveSignal / max(1e-4, sVal * max(0.2, kVal)))
        } else {
            rawSmooth
        }

        val clampedGlucose = if (errCode != 0 || !rawGlucose.isFinite() || rawGlucose <= 0.0) {
            if (state.lastValid == 1 && state.lastValue > 0.0) state.lastValue else GLUCOSE_CLAMP_LOW_MMOL
        } else {
            rawGlucose.coerceIn(GLUCOSE_CLAMP_LOW_MMOL, GLUCOSE_CLAMP_HIGH_MMOL)
        }

        val dtMin = if (state.lastIdx >= 0 && curIndex > state.lastIdx) {
            ((curIndex - state.lastIdx) * SAMPLE_PERIOD_MIN).coerceAtLeast(SAMPLE_PERIOD_MIN)
        } else {
            SAMPLE_PERIOD_MIN
        }
        val slope = if (errCode == 0 && state.lastValid == 1 && state.lastValue > 0.0 && dtMin > 0.0) {
            ((clampedGlucose - state.lastValue) / dtMin).coerceIn(-0.5, 0.5)
        } else if (errCode == 0) {
            0.0
        } else {
            state.lastValidSlope
        }

        val trend = mapSlopeToTrend(slope)
        val nextLastValid = if (errCode == 0) 1 else state.lastValid
        val nextLastValue = if (errCode == 0) clampedGlucose else state.lastValue
        val nextLastSlope = if (errCode == 0) slope else state.lastValidSlope
        val nextLastAge = if (errCode == 0) age else state.lastValidAge
        val isFirstPt = if (state.isFirst == 1) 1 else 0
        val finishFlag = if (age >= MAX_AGE_MINUTES.toInt()) 1 else 0

        val reserveHint = if (reserve.size >= 2) reserve[1] else 0.0
        val adjustedGlucose = if (reserveHint > 0.0 && errCode == 0) {
            (clampedGlucose * (0.98 + 0.02 * reserveHint.coerceIn(0.0, 2.0)))
                .coerceIn(GLUCOSE_CLAMP_LOW_MMOL, GLUCOSE_CLAMP_HIGH_MMOL)
        } else {
            clampedGlucose
        }

        return state.copy(
            lastValid = nextLastValid,
            lastValue = nextLastValue,
            lastValidSlope = nextLastSlope,
            lastValidAge = nextLastAge,
            kValue = kVal,
            rValue = rVal,
            rawSmoothLast = rawSmooth,
            tempLast = temp,
            tempSmoothLast = tempSmooth,
            tempBaseline = tempBase,
            iwHistory = iwHist,
            iwHistCount = count,
            iwHistHead = head,
            i0 = i0,
            i0Initialized = i0Init,
            i0HoldCounter = i0Hold,
            s = sVal,
            sInitialized = sInit,
            sHoldCounter = sHold,
            lastIdx = curIndex,
            lastRaw = iw,
            lastTemp = temp,
            lastCalcGlu = adjustedGlucose,
            lastTrend = trend,
            lastErrCode = errCode,
            lastWarnCode = warnCode,
            noiseHighCount = noiseHigh,
            noiseLowCount = noiseLow,
            detachHighCount = detachHigh,
            detachLowCount = detachLow,
            isFirst = 0,
            error = errCode,
            glucose = adjustedGlucose,
            trend = trend,
            isFirstPoint = isFirstPt,
            warn = warnCode,
            isFinish = finishFlag,
            raw = iw,
            k = kVal,
            r = rVal,
        )
    }

    private fun computeWindowMean(hist: DoubleArray, count: Int, head: Int, window: Int): Double {
        if (count <= 0) return 0.0
        val n = min(count, window)
        var sum = 0.0
        for (i in 0 until n) {
            val idx = (head - i + IW_HIST_CAP) % IW_HIST_CAP
            sum += hist[idx]
        }
        return sum / n
    }

    private fun computeWindowStd(
        hist: DoubleArray,
        count: Int,
        head: Int,
        window: Int,
        mean: Double,
    ): Double {
        if (count <= 1) return 0.0
        val n = min(count, window)
        var sumSq = 0.0
        for (i in 0 until n) {
            val idx = (head - i + IW_HIST_CAP) % IW_HIST_CAP
            val diff = hist[idx] - mean
            sumSq += diff * diff
        }
        return kotlin.math.sqrt(sumSq / n)
    }

    private fun mapSlopeToTrend(slopeMmolPerMin: Double): Int = when {
        slopeMmolPerMin <= -0.1667 -> 1
        slopeMmolPerMin <= -0.1111 -> 2
        slopeMmolPerMin <= -0.0556 -> 3
        slopeMmolPerMin < 0.0556 -> 4
        slopeMmolPerMin < 0.1111 -> 5
        slopeMmolPerMin < 0.1667 -> 6
        else -> 7
    }

    fun formatSummary(state: AnytimeNativeState): String = String.format(
        Locale.US,
        "glu=%.2f mmol (%.0f mg/dL) err=%d warn=%d trend=%d raw=%.2f temp=%.1f i0=%.2f s=%.4f",
        state.glucose,
        state.glucose * 18.0,
        state.error,
        state.warn,
        state.trend,
        state.raw,
        state.tempLast,
        state.i0,
        state.s,
    )
}