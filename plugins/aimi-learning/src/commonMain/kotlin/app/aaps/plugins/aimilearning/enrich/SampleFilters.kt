// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.TherapyEventEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.history.between
import app.aaps.plugins.aimilearning.history.lastIndexAtOrBefore
import app.aaps.plugins.aimilearning.schema.TrainedBgRange

/**
 * What the rules need to know about one tick, already stored in the sample.
 * A null value means "unknown", never 0.
 */
data class SampleFacts(
    val timestampMs: Long,
    /** Local hour of the tick, 0 to 23. */
    val localHour: Int,
    val bgMgdl: Double,
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    val iobU: Double?,
    val cobG: Double?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
    val baselineSmbU: Double?,
    val adjustmentCapU: Double?,
    val labelSmbU: Double?,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    /** True for the degraded bootstrap mode (`RECONSTRUCTED_TREATMENTS`): such a row never enters the corpus. */
    val fromTreatmentsOnly: Boolean = false,
    /**
     * True for a row of the VALUE head (spec 7, `headMode = VALUE`, AIMI). Its baseline is the
     * output of `modelUAM.tflite`, not a residual baseline, so it never enters the residual corpus.
     * The filter of the VALUE corpus is the job of lot L8 (spec 7 section 7).
     */
    val valueHead: Boolean = false,
)

/** Bits of `exclusionFlags`: filter Fi sets bit i - 1 (spec 1 section 4), F11 from spec 6 section 4.4. */
object ExclusionFlags {

    const val F1_CGM_GAP = 0x001
    const val F2_NO_OUTCOME = 0x002
    const val F4_OPEN_LOOP_OR_SUSPENDED = 0x008
    const val F5_TDD = 0x010
    const val F6_SMB_SHADOW = 0x020
    const val F8_BG_RANGE = 0x080
    const val F9_LABEL_ABERRANT = 0x100
    const val F10_SENSOR_WARMUP = 0x200
    const val F11_LABEL_WINDOW_DISTURBED = 0x400
}

/** Bits of `regimeFlags` (spec 1 section 2.3). They mark a row, they never exclude it. */
object RegimeFlags {

    const val PROFILE_SWITCH_NEAR = 1
    const val PUMP_EVENT_NEAR = 2
    const val SENSOR_EVENT_NEAR = 4
    const val TEMP_TARGET_ACTIVE = 8
    const val IOB_SATURATION_SUSPECTED = 16
    const val SMB_SATURATION_SUSPECTED = 32
}

/** The result of the filters for one tick. [labelSmbU] is null when F9 found it aberrant. */
data class FilterResult(val labelSmbU: Double?, val regimeFlags: Int, val exclusionFlags: Int)

/** The closed list of filters (spec 1 section 4, spec 6 section 4.4). F3 has no bit: it acts before a row exists. */
object SampleFilters {

    private const val MINUTE_MS = 60_000L

    const val MAX_BG_AGE_MS = 10 * MINUTE_MS
    const val MAX_READING_GAP_MS = 20 * MINUTE_MS
    const val DEFAULT_SMB_INTERVAL_MIN = 3
    const val MAX_LABEL_U = 15.0
    const val WARMUP_MS = 30 * MINUTE_MS
    const val LABEL_WINDOW_MS = 30 * MINUTE_MS
    const val NEAR_MS = 30 * MINUTE_MS
    const val IOB_HEADROOM_U = 0.05
    const val SMB_SATURATION_LABEL_U = 1.0

    private val pumpEvents = setOf(
        TherapyEventEntry.Kind.CANNULA_CHANGE,
        TherapyEventEntry.Kind.INSULIN_CHANGE,
        TherapyEventEntry.Kind.PUMP_BATTERY_CHANGE,
        TherapyEventEntry.Kind.TUBE_CHANGE,
        TherapyEventEntry.Kind.RESERVOIR_EMPTY,
        TherapyEventEntry.Kind.OCCLUSION,
    )
    private val sensorEvents = setOf(
        TherapyEventEntry.Kind.SENSOR_CHANGE,
        TherapyEventEntry.Kind.SENSOR_STARTED,
        TherapyEventEntry.Kind.SENSOR_STOPPED,
    )
    private val warmupEvents = setOf(TherapyEventEntry.Kind.SENSOR_STARTED, TherapyEventEntry.Kind.SENSOR_CHANGE)

    /**
     * Runs every filter and every regime rule. [tddUncomputable] and [tddDivergent] are the two
     * branches of F5, decided by the TDD rule.
     */
    fun apply(facts: SampleFacts, history: TreatmentHistory, tddUncomputable: Boolean, tddDivergent: Boolean): FilterResult {
        val labelAberrant = isLabelAberrant(facts.labelSmbU)
        val label = if (labelAberrant) null else facts.labelSmbU

        var exclusion = 0
        if (isCgmGap(facts, history)) exclusion = exclusion or ExclusionFlags.F1_CGM_GAP
        if (facts.outcomeBg30Mgdl == null) exclusion = exclusion or ExclusionFlags.F2_NO_OUTCOME
        if (isOpenLoopOrSuspended(history, facts.timestampMs)) exclusion = exclusion or ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED
        if (tddUncomputable || tddDivergent) exclusion = exclusion or ExclusionFlags.F5_TDD
        if (isInSmbShadow(history, facts.timestampMs, facts.smbIntervalMin)) exclusion = exclusion or ExclusionFlags.F6_SMB_SHADOW
        if (isBgOutOfRange(facts.bgMgdl)) exclusion = exclusion or ExclusionFlags.F8_BG_RANGE
        if (labelAberrant) exclusion = exclusion or ExclusionFlags.F9_LABEL_ABERRANT
        if (isSensorWarmup(history, facts.timestampMs)) exclusion = exclusion or ExclusionFlags.F10_SENSOR_WARMUP
        if (isLabelWindowDisturbed(history, facts.timestampMs)) exclusion = exclusion or ExclusionFlags.F11_LABEL_WINDOW_DISTURBED

        return FilterResult(labelSmbU = label, regimeFlags = regimeFlags(facts, history, label), exclusionFlags = exclusion)
    }

    /**
     * F1: (a) no reading within 10 min of the tick, or (b) the two readings around the tick are
     * more than 20 min apart, or one of the three deltas is unknown.
     */
    fun isCgmGap(facts: SampleFacts, history: TreatmentHistory): Boolean {
        if (facts.deltaMgdl5m == null || facts.shortAvgDeltaMgdl5m == null || facts.longAvgDeltaMgdl5m == null) return true
        val tick = facts.timestampMs
        if (history.glucose.between(tick - MAX_BG_AGE_MS, tick + MAX_BG_AGE_MS) { it.timestamp }.isEmpty()) return true
        val before = history.glucose.lastIndexAtOrBefore(tick) { it.timestamp }
        val after = before + 1
        if (before >= 0 && after < history.glucose.size) {
            if (history.glucose[after].timestamp - history.glucose[before].timestamp > MAX_READING_GAP_MS) return true
        }
        return false
    }

    /**
     * F4: positive proof only. The running mode at the tick stops the closed loop, or a pump
     * suspend temporary basal runs at the tick. No running mode record proves nothing.
     */
    fun isOpenLoopOrSuspended(history: TreatmentHistory, tickMs: Long): Boolean =
        history.runningModeAt(tickMs)?.stopsClosedLoop == true ||
            history.tempBasalsActiveAt(tickMs).any { it.isPumpSuspend }

    /**
     * F6: a delivered SMB at s with tick - interval < s < tick (both ends left out).
     * Interval from the sample, else 3 min. Normal boluses make no shadow.
     */
    fun isInSmbShadow(history: TreatmentHistory, tickMs: Long, smbIntervalMin: Int?): Boolean {
        val intervalMs = (smbIntervalMin ?: DEFAULT_SMB_INTERVAL_MIN) * MINUTE_MS
        return history.boluses.between(tickMs - intervalMs + 1, tickMs - 1) { it.timestamp }.any { it.kind == BolusEntry.Kind.SMB }
    }

    /** F8: BG under 40 or over 400 mg/dL ([TrainedBgRange], the same range as the call of a VALUE model). */
    fun isBgOutOfRange(bgMgdl: Double): Boolean = !TrainedBgRange.contains(bgMgdl)

    /** F9: a known label that is not a number, negative or over 15 U. It is set to null, never cut to the bound. */
    fun isLabelAberrant(labelSmbU: Double?): Boolean =
        labelSmbU != null && (!labelSmbU.isFinite() || labelSmbU < 0.0 || labelSmbU > MAX_LABEL_U)

    /** F10: a sensor start or sensor change in (tick - 30 min, tick]. */
    fun isSensorWarmup(history: TreatmentHistory, tickMs: Long): Boolean =
        history.therapyEvents.between(tickMs - WARMUP_MS + 1, tickMs) { it.timestamp }.any { it.kind in warmupEvents }

    /**
     * F11 (spec 6 section 4.4): in (tick, tick + 30 min] carbs > 0 were entered, a normal bolus
     * was given or a temporary target started. SMBs of the host do not count.
     */
    fun isLabelWindowDisturbed(history: TreatmentHistory, tickMs: Long): Boolean {
        val from = tickMs + 1
        val to = tickMs + LABEL_WINDOW_MS
        return history.carbs.between(from, to) { it.timestamp }.any { it.amountG > 0.0 } ||
            history.boluses.between(from, to) { it.timestamp }.any { it.kind == BolusEntry.Kind.NORMAL } ||
            history.tempTargets.between(from, to) { it.timestamp }.any { it.durationMs > 0L }
    }

    /**
     * Regime bits 0 to 3 (events near the tick, temporary target running) and the two F7 marks
     * (bits 4 and 5), which use the label after F9.
     */
    fun regimeFlags(facts: SampleFacts, history: TreatmentHistory, labelSmbU: Double?): Int {
        val tick = facts.timestampMs
        var flags = 0
        if (history.profiles.between(tick - NEAR_MS, tick + NEAR_MS) { it.timestamp }.isNotEmpty()) flags = flags or RegimeFlags.PROFILE_SWITCH_NEAR
        val events = history.therapyEvents.between(tick - NEAR_MS, tick + NEAR_MS) { it.timestamp }
        if (events.any { it.kind in pumpEvents }) flags = flags or RegimeFlags.PUMP_EVENT_NEAR
        if (events.any { it.kind in sensorEvents }) flags = flags or RegimeFlags.SENSOR_EVENT_NEAR
        if (history.tempTargetAt(tick) != null) flags = flags or RegimeFlags.TEMP_TARGET_ACTIVE

        val iob = facts.iobU
        val maxIob = facts.maxIobU
        val baseline = facts.baselineSmbU
        val cap = facts.adjustmentCapU
        // F7, IOB: the baseline wanted insulin, the IOB room was full, nothing came out.
        if (iob != null && maxIob != null && baseline != null && labelSmbU != null &&
            iob >= maxIob - IOB_HEADROOM_U && labelSmbU == 0.0 && baseline > 0.0
        ) flags = flags or RegimeFlags.IOB_SATURATION_SUSPECTED
        // F7, SMB: the label reached 1 U while the baseline asked for more than label + cap.
        if (baseline != null && cap != null && labelSmbU != null &&
            baseline > labelSmbU + cap && labelSmbU >= SMB_SATURATION_LABEL_U
        ) flags = flags or RegimeFlags.SMB_SATURATION_SUSPECTED
        return flags
    }
}

/**
 * Spec 1 section 4.11, amended by spec 6 section 5.1. A VALUE row (spec 7) is never in the residual
 * corpus, so it is never counted as "usable" for the residual mode either.
 */
object ResidualCorpus {

    fun contains(facts: SampleFacts, labelSmbU: Double?, exclusionFlags: Int): Boolean {
        val sens = facts.sensUsedMgdlPerU
        return !facts.fromTreatmentsOnly &&
            !facts.valueHead &&
            labelSmbU != null &&
            facts.baselineSmbU != null &&
            facts.outcomeBg30Mgdl != null &&
            facts.iobU != null &&
            facts.cobG != null &&
            facts.deltaMgdl5m != null &&
            facts.shortAvgDeltaMgdl5m != null &&
            facts.longAvgDeltaMgdl5m != null &&
            facts.predBg30Mgdl != null &&
            sens != null && sens > 0.0 &&
            exclusionFlags == 0
    }
}
