package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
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

/**
 * The glucose status and the glucose features of AIMI, for the callers outside the AIMI tick: the
 * loop shell, the screens, the constraints and the iOS engine.
 *
 * It is a thin class over [aimiGlucosePackOf]. It keeps nothing from one call to the next: every
 * call reads the table again (or takes the rows it is given) and works the result out again. It
 * reads the clock only for the freshness test of a call that does not allow old data.
 *
 * The AIMI tick does not use this class. It works from its own copy of the table, see
 * [AimiGlucoseInput].
 */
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
    }

    data class Result(
        val gs: GlucoseStatusAIMI?,
        val features: AimiBgFeatures?
    )

    /** API “standard” pour le plugin: renvoie un GlucoseStatusAIMI. */
    fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatusAIMI? = compute(allowOldData).gs

    /** API AIMI: renvoie les features (accélération, deltas paraboliques, etc.). */
    fun getAimiFeatures(allowOldData: Boolean): AimiBgFeatures? = compute(allowOldData).features

    /** Recalcule et renvoie (GS AIMI + features). */
    fun compute(allowOldData: Boolean): Result = compute(iobCobCalculator.ads.getBucketedDataTableCopy(), allowOldData)

    /**
     * The status and the features of [rows], a bucketed glucose table that the caller already holds
     * (newest first; null or empty gives an empty result). For a caller that must work on the same
     * table as the AIMI tick, see [AimiGlucoseInput].
     *
     * @param allowOldData false refuses a table whose newest row is more than 7 minutes old (an
     * empty result). True takes any table and reads no clock.
     */
    fun compute(rows: List<InMemoryGlucoseValue>?, allowOldData: Boolean): Result {
        val data = rows?.toMutableList()
        if (data == null || data.isEmpty()) {
            log.debug(LTag.GLUCOSE, "AIMI GS: no data")
            return Result(null, null)
        }

        if (!allowOldData && data[0].timestamp < dateUtil.now() - Defaults.FRESHNESS_MIN * 60 * 1000L) {
            log.debug(LTag.GLUCOSE, "AIMI GS: old data")
            return Result(null, null)
        }

        // Standard deltas. They need the logger of `DeltaCalculator`, so they are made here.
        val deltas = deltaCalculator.calculateDeltas(data)
        val output = aimiGlucosePackOf(data, deltas, preferences)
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

        return Result(gsAimi, features)
    }
}

/**
 * The status and the features of [rows], with the weights of the combined delta and the age of the
 * night growth test read from [preferences]. It reads no clock and keeps nothing.
 *
 * [GlucoseStatusCalculatorAimi] and the AIMI tick both call it, each with its own preferences, so
 * the two cannot drift apart.
 *
 * A weight whose read fails becomes 1.0 and an age whose read fails becomes "never stored", with no
 * message. This is what the calculator always did; it is not a decision that it is right.
 *
 * @param rows the bucketed glucose table, newest first. It must not be empty.
 * @param deltas the three deltas of [rows], from `DeltaCalculator`.
 */
internal fun aimiGlucosePackOf(
    rows: List<InMemoryGlucoseValue>,
    deltas: DeltaCalculator.DeltaResult,
    preferences: Preferences,
): AimiGlucoseFeatureRules.Output {
    val weights = AimiGlucoseFeatureRules.DeltaWeights(
        delta = 1.0,
        shortAvgDelta = runCatching { preferences.get(DoubleKey.OApsAIMIAutodriveAcceleration) }.getOrNull() ?: 1.0,
        longAvgDelta = runCatching { preferences.get(DoubleKey.OApsAIMIcombinedDelta) }.getOrNull() ?: 1.0,
    )
    // Step D1: an age never stored means an adult. Same threshold as the old key default 14.
    val pediatricAge = NightGrowthActivation.nightSlopeAgeYears(runCatching { preferences.getIfExists(IntKey.OApsAIMINightGrowthAgeYears) }.getOrNull())
    // The arithmetic: stable band, quadratic fit, combined delta, night growth test.
    return AimiGlucoseFeatureRules.compute(
        rows = rows,
        deltas = deltas,
        weights = weights,
        nightSlopeAgeYears = pediatricAge,
    )
}
