package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope

/** Features additionnels pour AIMI, calculés en même temps que GlucoseStatusAIMI. */
data class AimiBgFeatures(
    val accel: Double,
    val delta5Prev: Double,
    val delta5Next: Double,
    val corrR2: Double,
    val parabolaMinutes: Double,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val stable5pctMinutes: Double,
    val stable5pctAverage: Double,
    val combinedDelta: Double,
    val isNightGrowthCandidate: Boolean
)

@SingleIn(AppScope::class)
class GlucoseStatusCalculatorAimi @Inject constructor(
    private val log: AAPSLogger,
    private val iobCobCalculator: IobCobCalculator,
    private val dateUtil: DateUtil,
    private val fmt: DecimalFormatter,
    private val deltaCalculator: DeltaCalculator,
    private val preferences: Preferences
) {
    private object Defaults {
        const val FRESHNESS_MIN = 7L
        const val CACHE_TTL_MS = 30_000L
    }

    data class Result(
        val gs: GlucoseStatusAIMI?,
        val features: AimiBgFeatures?
    )

    private var last: Result? = null
    private var lastTs: Long = 0L

    /** API “standard” pour le plugin: renvoie un GlucoseStatusAIMI. */
    fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatusAIMI? =
        (if (shouldRecompute(allowOldData)) compute(allowOldData) else last)?.gs

    /** API AIMI: renvoie les features (accélération, deltas paraboliques, etc.). */
    fun getAimiFeatures(allowOldData: Boolean): AimiBgFeatures? =
        (if (shouldRecompute(allowOldData)) compute(allowOldData) else last)?.features

    /** Renvoie l'historique récent des glycémies (pour safetyAdjustment). */
    fun getRecentGlucose(): List<Float> {
        val data = iobCobCalculator.ads.getBucketedDataTableCopy()
        return data?.map { it.recalculated.toFloat() } ?: emptyList()
    }

    /** Bucketed glucose within [lookbackMinutes] of the newest sample (newest-first table). */
    fun getBucketedGlucoseSinceMinutes(lookbackMinutes: Int): List<TimestampedBgSample> {
        val data = iobCobCalculator.ads.getBucketedDataTableCopy() ?: return emptyList()
        if (data.isEmpty()) return emptyList()
        val nowTimestamp = data.first().timestamp
        val cutoff = nowTimestamp - lookbackMinutes * 60_000L
        return buildList {
            for (row in data) {
                if (row.timestamp < cutoff) continue
                if (row.value <= 39 || row.filledGap) continue
                val bg = row.recalculated
                if (!bg.isFinite() || bg <= 39.0) continue
                add(TimestampedBgSample(timestampMs = row.timestamp, bgMgdl = bg))
            }
        }
    }

    /** Recalcule et renvoie (GS AIMI + features). */
    fun compute(allowOldData: Boolean): Result {
        val data = iobCobCalculator.ads.getBucketedDataTableCopy()
        if (data == null || data.isEmpty()) {
            log.debug(LTag.GLUCOSE, "AIMI GS: no data")
            return storeAndReturn(null, null)
        }

        val now = dateUtil.now()
        if (data[0].timestamp < now - Defaults.FRESHNESS_MIN * 60 * 1000L && !allowOldData) {
            log.debug(LTag.GLUCOSE, "AIMI GS: old data")
            return storeAndReturn(null, null)
        }

        // 1) Standard deltas. They need the logger of `DeltaCalculator`, so they stay here.
        val deltas = deltaCalculator.calculateDeltas(data)

        // 2) What the rules need from the preferences: the weights of the combined delta and the
        // age for the night growth test.
        val weights = AimiGlucoseFeatureRules.DeltaWeights(
            delta = 1.0,
            shortAvgDelta = preferences.getOr(DoubleKey.OApsAIMIAutodriveAcceleration, 1.0),
            longAvgDelta = preferences.getOr(DoubleKey.OApsAIMIcombinedDelta, 1.0),
        )
        // Step D1: an age never stored means an adult. Same threshold as the old key default 14.
        val pediatricAge = NightGrowthActivation.nightSlopeAgeYears(runCatching { preferences.getIfExists(IntKey.OApsAIMINightGrowthAgeYears) }.getOrNull())

        // 3) The arithmetic: stable band, quadratic fit, combined delta, night growth test. The
        // filter state of the process goes in and its new state comes back.
        val output = AimiGlucoseFeatureRules.compute(
            rows = data,
            deltas = deltas,
            weights = weights,
            nightSlopeAgeYears = pediatricAge,
            accelFilter = accelFiltered,
        )
        accelFiltered = output.accelFilter
        val head = data[0]
        val features = output.features
        val gsAimi = output.status
        val isNg = features.isNightGrowthCandidate

        log.debug(
            LTag.GLUCOSE,
            "AIMI GS: g=${head.recalculated} " +
                "Δ=${fmt.to1Decimal(deltas.delta)} " +
                "SA=${fmt.to1Decimal(deltas.shortAvgDelta)} " +
                "LA=${fmt.to1Decimal(deltas.longAvgDelta)} " +
                "acc=${fmt.to2Decimal(features.accel)} " +
                "combΔ=${fmt.to2Decimal(features.combinedDelta)} " +
                "R2=${fmt.to2Decimal(features.corrR2)} " +
                "fitMin=${fmt.to1Decimal(features.parabolaMinutes)} " +
                "NG=$isNg " +
                "sensor=${head.sourceSensor}"
        )

        return storeAndReturn(gsAimi, features)
    }

    private fun storeAndReturn(gs: GlucoseStatusAIMI?, features: AimiBgFeatures?): Result {
        val res = Result(gs, features)
        last = res
        lastTs = dateUtil.now()
        return res
    }

    private fun shouldRecompute(allowOldData: Boolean): Boolean {
        if (last == null) return true
        val staleness = dateUtil.now() - lastTs
        return (!allowOldData) || staleness > Defaults.CACHE_TTL_MS
    }

    private fun Preferences.getOr(key: DoubleKey, default: Double): Double =
        runCatching { this.get(key) }.getOrNull() ?: default

    companion object {

        /**
         * The state of the acceleration filter. It is shared by the whole process, nothing sets it
         * back, and no lock guards it. `AimiGlucoseFeatureRules.quadraticFit` says how it moves.
         */
        private var accelFiltered = 0.0

        /**
         * Sets the acceleration filter back to 0, the value it has when the process starts. The
         * filter is shared by the whole process and nothing else resets it, so a test or the replay
         * rig calls this to start from a known state. Production code must not call it.
         */
        internal fun resetAccelerationFilterForTest() {
            accelFiltered = 0.0
        }
    }
}
