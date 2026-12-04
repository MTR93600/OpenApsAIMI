package app.aaps.core.utils.glucosestats

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Glucose statistics weighted by minutes, that can be added up.
 *
 * One accumulator can hold one day. Two accumulators can be merged, and the result is the same as if all readings
 * had gone into one accumulator. This lets a report over 3 months add 90 stored days instead of reading all the
 * glucose values again.
 *
 * All values are in mg/dL. The caller gives the local hour of each reading, so this class has no time zone in it.
 *
 * Percentiles come from a histogram with bins of 2 mg/dL, so they are exact to about 1 mg/dL. The time in each band
 * is counted exactly, not from the histogram.
 *
 * Not thread-safe: fill one accumulator from one thread.
 */
class GlucoseAccumulator private constructor(
    /** Minutes per hour (24) and per [GlucoseBand] (5), as `hour * BAND_COUNT + band.ordinal`. */
    private val bandMinutes: DoubleArray,
    /** Minutes per hour (24) and per bin ([BIN_COUNT]), as `hour * BIN_COUNT + bin`. */
    private val histogram: DoubleArray,
    /** Sum of the low-BG risk (Kovatchev) times minutes, per hour. */
    private val lbgiSum: DoubleArray,
    /** Sum of the high-BG risk (Kovatchev) times minutes, per hour. */
    private val hbgiSum: DoubleArray,
    private var weightedSum: Double,
    private var weightedSquareSum: Double,
    private var readings: Int
) {

    constructor() : this(
        bandMinutes = DoubleArray(HOURS * BAND_COUNT),
        histogram = DoubleArray(HOURS * BIN_COUNT),
        lbgiSum = DoubleArray(HOURS),
        hbgiSum = DoubleArray(HOURS),
        weightedSum = 0.0,
        weightedSquareSum = 0.0,
        readings = 0
    )

    /**
     * Adds one reading.
     *
     * @param valueMgdl glucose in mg/dL. Values below 39 mg/dL are sensor errors and are skipped, as are values that
     * are not finite.
     * @param minutes how long this reading stands for, see [readingMinutes]. Zero, negative or not finite: skipped.
     * @param hour the local hour of the reading, 0..23
     */
    fun add(valueMgdl: Double, minutes: Double, hour: Int) {
        require(hour in 0 until HOURS) { "hour must be 0..23, was $hour" }
        if (!valueMgdl.isFinite() || valueMgdl < MIN_VALID_MGDL || !minutes.isFinite() || minutes <= 0.0) return
        bandMinutes[hour * BAND_COUNT + GlucoseBand.of(valueMgdl).ordinal] += minutes
        histogram[hour * BIN_COUNT + binOf(valueMgdl)] += minutes
        val risk = riskOf(valueMgdl)
        if (risk < 0.0) lbgiSum[hour] += 10.0 * risk * risk * minutes
        else hbgiSum[hour] += 10.0 * risk * risk * minutes
        weightedSum += valueMgdl * minutes
        weightedSquareSum += valueMgdl * valueMgdl * minutes
        readings++
    }

    /** Adds all readings of [other] to this accumulator. */
    fun merge(other: GlucoseAccumulator) {
        for (i in bandMinutes.indices) bandMinutes[i] += other.bandMinutes[i]
        for (i in histogram.indices) histogram[i] += other.histogram[i]
        for (i in lbgiSum.indices) lbgiSum[i] += other.lbgiSum[i]
        for (i in hbgiSum.indices) hbgiSum[i] += other.hbgiSum[i]
        weightedSum += other.weightedSum
        weightedSquareSum += other.weightedSquareSum
        readings += other.readings
    }

    /** Number of valid readings added. */
    val readingCount: Int get() = readings

    /** Minutes covered by valid readings. */
    val minutes: Double get() = bandMinutes.sum()

    private fun minutes(hour: Int): Double = (0 until BAND_COUNT).sumOf { bandMinutes[hour * BAND_COUNT + it] }

    private fun minutes(band: GlucoseBand): Double = (0 until HOURS).sumOf { bandMinutes[it * BAND_COUNT + band.ordinal] }

    private fun minutes(band: GlucoseBand, hour: Int): Double = bandMinutes[hour * BAND_COUNT + band.ordinal]

    /** Builds the summary. Returns null when no valid reading was added. */
    fun summary(): GlucoseSummary? {
        val total = minutes
        if (total <= 0.0) return null
        val mean = weightedSum / total
        // E[x²] - E[x]² is safe here: mg/dL values lose about one digit of the double precision.
        val sd = sqrt((weightedSquareSum / total - mean * mean).coerceAtLeast(0.0))
        val allHours = DoubleArray(BIN_COUNT)
        for (hour in 0 until HOURS) for (bin in 0 until BIN_COUNT) allHours[bin] += histogram[hour * BIN_COUNT + bin]
        return GlucoseSummary(
            minutes = total,
            readingCount = readings,
            meanMgdl = mean,
            standardDeviationMgdl = sd,
            coefficientOfVariation = sd / mean * 100.0,
            gmiPercent = gmiPercent(mean),
            eA1cPercent = eA1cPercent(mean),
            bandPercent = GlucoseBand.entries.associateWith { minutes(it) / total * 100.0 },
            medianMgdl = percentileOfBins(allHours, 0.5),
            lbgi = lbgiSum.sum() / total,
            hbgi = hbgiSum.sum() / total,
            hourly = (0 until HOURS).mapNotNull { hourSummary(it) }
        )
    }

    private fun hourSummary(hour: Int): GlucoseHourSummary? {
        val total = minutes(hour)
        if (total <= 0.0) return null
        val bins = histogram.copyOfRange(hour * BIN_COUNT, (hour + 1) * BIN_COUNT)
        return GlucoseHourSummary(
            hour = hour,
            minutes = total,
            p10Mgdl = percentileOfBins(bins, 0.10),
            p25Mgdl = percentileOfBins(bins, 0.25),
            medianMgdl = percentileOfBins(bins, 0.50),
            p75Mgdl = percentileOfBins(bins, 0.75),
            p90Mgdl = percentileOfBins(bins, 0.90),
            belowPercent = (minutes(GlucoseBand.VERY_LOW, hour) + minutes(GlucoseBand.LOW, hour)) / total * 100.0,
            veryLowPercent = minutes(GlucoseBand.VERY_LOW, hour) / total * 100.0,
            lbgi = lbgiSum[hour] / total,
            hbgi = hbgiSum[hour] / total
        )
    }

    /** The raw state, to store a day and read it back with [restore]. The arrays are copies. */
    fun snapshot(): GlucoseAccumulatorState = GlucoseAccumulatorState(
        layoutVersion = LAYOUT_VERSION,
        bandMinutes = bandMinutes.copyOf(),
        histogram = histogram.copyOf(),
        lbgiSum = lbgiSum.copyOf(),
        hbgiSum = hbgiSum.copyOf(),
        weightedSum = weightedSum,
        weightedSquareSum = weightedSquareSum,
        readingCount = readings
    )

    companion object {

        /** Changes when the layout of [GlucoseAccumulatorState] changes. Stored days of another layout must be built again. */
        const val LAYOUT_VERSION = 1

        internal const val HOURS = 24
        internal val BAND_COUNT = GlucoseBand.entries.size

        /** Readings below this are sensor errors (LOW or ??? on the receiver). Same limit as `DexcomTirImpl`. */
        internal const val MIN_VALID_MGDL = 39.0

        /** The histogram starts here. Lower values go into the first bin. */
        internal const val HISTOGRAM_LOW_MGDL = 40.0

        /** The histogram ends here. Higher values go into the last bin. */
        internal const val HISTOGRAM_HIGH_MGDL = 400.0
        internal const val BIN_WIDTH_MGDL = 2.0
        internal val BIN_COUNT = ((HISTOGRAM_HIGH_MGDL - HISTOGRAM_LOW_MGDL) / BIN_WIDTH_MGDL).toInt()

        /**
         * Rebuilds an accumulator from [snapshot]. Throws when the state has another [LAYOUT_VERSION] or other array
         * sizes. The caller then builds that day again from the readings.
         */
        fun restore(state: GlucoseAccumulatorState): GlucoseAccumulator {
            require(state.layoutVersion == LAYOUT_VERSION) { "layout ${state.layoutVersion}, expected $LAYOUT_VERSION" }
            require(state.bandMinutes.size == HOURS * BAND_COUNT) { "bandMinutes size ${state.bandMinutes.size}" }
            require(state.histogram.size == HOURS * BIN_COUNT) { "histogram size ${state.histogram.size}" }
            require(state.lbgiSum.size == HOURS && state.hbgiSum.size == HOURS) { "risk size" }
            return GlucoseAccumulator(
                bandMinutes = state.bandMinutes.copyOf(),
                histogram = state.histogram.copyOf(),
                lbgiSum = state.lbgiSum.copyOf(),
                hbgiSum = state.hbgiSum.copyOf(),
                weightedSum = state.weightedSum,
                weightedSquareSum = state.weightedSquareSum,
                readings = state.readingCount
            )
        }

        private fun binOf(valueMgdl: Double): Int =
            ((valueMgdl - HISTOGRAM_LOW_MGDL) / BIN_WIDTH_MGDL).toInt().coerceIn(0, BIN_COUNT - 1)

        /**
         * Kovatchev's symmetric BG risk. Below 0 means a low-BG risk, above 0 a high-BG risk. The risk of a reading
         * is `10 * f²`. LBGI and HBGI are the mean of that risk on the low or the high side.
         */
        private fun riskOf(valueMgdl: Double): Double = 1.509 * (ln(valueMgdl).pow(1.084) - 5.381)

        /**
         * The value below which [fraction] of the minutes lie. Inside a bin the minutes are taken as spread evenly
         * over the bin, so the answer can fall between the bin edges. For whole mg/dL values this reads up to 1
         * mg/dL high (a median of readings all at 100 gives 101), which is within the 2 mg/dL resolution.
         */
        private fun percentileOfBins(bins: DoubleArray, fraction: Double): Double {
            val total = bins.sum()
            val target = fraction * total
            var below = 0.0
            for (bin in bins.indices) {
                val inBin = bins[bin]
                if (inBin > 0.0 && below + inBin >= target) {
                    val part = ((target - below) / inBin).coerceIn(0.0, 1.0)
                    return HISTOGRAM_LOW_MGDL + (bin + part) * BIN_WIDTH_MGDL
                }
                below += inBin
            }
            return HISTOGRAM_HIGH_MGDL
        }
    }
}

/**
 * The fixed clinical bands of the international consensus on time in range (Battelino 2019). They do not follow
 * the user's own low and high limits, so reports from different users and apps can be compared.
 */
enum class GlucoseBand {

    /** Below 54 mg/dL. */
    VERY_LOW,

    /** 54 to below 70 mg/dL. */
    LOW,

    /** 70 to 180 mg/dL, both included. */
    IN_RANGE,

    /** Above 180 up to 250 mg/dL. */
    HIGH,

    /** Above 250 mg/dL. */
    VERY_HIGH;

    companion object {

        fun of(valueMgdl: Double): GlucoseBand = when {
            valueMgdl < 54.0   -> VERY_LOW
            valueMgdl < 70.0   -> LOW
            valueMgdl <= 180.0 -> IN_RANGE
            valueMgdl <= 250.0 -> HIGH
            else               -> VERY_HIGH
        }
    }
}

/**
 * The stored form of a [GlucoseAccumulator]. Plain arrays so any storage layer can write it. Most histogram cells
 * are 0, so a store should write it sparse.
 */
class GlucoseAccumulatorState(
    val layoutVersion: Int,
    val bandMinutes: DoubleArray,
    val histogram: DoubleArray,
    val lbgiSum: DoubleArray,
    val hbgiSum: DoubleArray,
    val weightedSum: Double,
    val weightedSquareSum: Double,
    val readingCount: Int
)

data class GlucoseSummary(
    val minutes: Double,
    val readingCount: Int,
    val meanMgdl: Double,
    val standardDeviationMgdl: Double,
    /** SD divided by mean, in %. */
    val coefficientOfVariation: Double,
    val gmiPercent: Double,
    val eA1cPercent: Double,
    /** Share of the time in each band, in %. The five values add up to 100. */
    val bandPercent: Map<GlucoseBand, Double>,
    val medianMgdl: Double,
    /** Low Blood Glucose Index (Kovatchev). Below 1.1 is a low risk, above 5 a high risk. */
    val lbgi: Double,
    /** High Blood Glucose Index (Kovatchev). */
    val hbgi: Double,
    /** One entry per local hour that has data, sorted by hour. Hours without data are left out. */
    val hourly: List<GlucoseHourSummary>
) {

    /** Time below 70 mg/dL, in %. */
    val belowPercent: Double get() = (bandPercent[GlucoseBand.VERY_LOW] ?: 0.0) + (bandPercent[GlucoseBand.LOW] ?: 0.0)

    /** Time above 180 mg/dL, in %. */
    val abovePercent: Double get() = (bandPercent[GlucoseBand.HIGH] ?: 0.0) + (bandPercent[GlucoseBand.VERY_HIGH] ?: 0.0)
}

/** One local hour of the AGP and of the hypo risk chart. */
data class GlucoseHourSummary(
    val hour: Int,
    val minutes: Double,
    val p10Mgdl: Double,
    val p25Mgdl: Double,
    val medianMgdl: Double,
    val p75Mgdl: Double,
    val p90Mgdl: Double,
    /** Time below 70 mg/dL in this hour, in %. */
    val belowPercent: Double,
    /** Time below 54 mg/dL in this hour, in %. */
    val veryLowPercent: Double,
    val lbgi: Double,
    val hbgi: Double
)

/** Glucose Management Indicator (Bergenstal 2018), in %. */
fun gmiPercent(meanMgdl: Double): Double = 3.31 + 0.02392 * meanMgdl

/** Estimated A1c (Nathan 2008), in %. */
fun eA1cPercent(meanMgdl: Double): Double = (meanMgdl + 46.7) / 28.7
