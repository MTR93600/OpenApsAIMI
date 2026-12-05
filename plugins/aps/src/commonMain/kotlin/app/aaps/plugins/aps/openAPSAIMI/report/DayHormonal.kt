package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlin.math.abs

/**
 * One loop tick of the Hormonitor event stream (`AIMI_HORMONITOR_event_stream_v1.jsonl`), with only the fields the
 * report reads. A field the line does not have is null.
 *
 * @property basalMult the WCycle basal multiplier the tick computed (`WCycleInfo.basalMultiplier`). It is the intent
 *   of WCycle, not the value the endocrine governor finally gave the pump.
 * @property smbMult the WCycle SMB multiplier of the tick, also the intent of WCycle
 * @property isfMult the ISF multiplier the governor really used (`EndocrineAmplitudeGovernor.productionAmp`)
 * @property inflammation the hidradenitis (Verneuil) status set in the WCycle settings at that tick
 * @property thyroid the status of the thyroid module (hyperthyroidism) at that tick. Not the thyroid status of the
 *   WCycle settings, which has no history.
 */
data class HormonalTick(
    val timeMs: Long,
    val phase: CyclePhase?,
    val cycleDay: Int?,
    val trackingMode: CycleTrackingMode?,
    val basalMult: Double?,
    val smbMult: Double?,
    val isfMult: Double?,
    val inflammation: VerneuilStatus?,
    val thyroid: ThyroidModuleStatus?
)

/**
 * What the loop recorded about the menstrual cycle and the declared conditions over one day, for the report only.
 * Read only: built from the Hormonitor event stream, which the loop writes for each tick. The report never writes to
 * WCycle or to any setting.
 *
 * Kept in the stored day ([DayAggregate.hormonal]), so it lasts longer than the 31 days the event stream is kept.
 *
 * @property tickSlots 5-minute slots of the day with at least one tick, so the time the loop ran, whatever the CGM rate
 * @property ticks ticks of the day
 * @property phaseTicks ticks of each cycle phase; ticks with no phase are not in the map
 * @property maxCycleDay the highest cycle day of the day, or null when no tick had one
 * @property trackingMode the tracking mode of most ticks, or null. A day in a mode with no real cycle gets no
 *   [phase] ([noRealPhase]). [maxCycleDay] is not shown yet; it is kept because the event stream drops it after 31 days
 *   and it cannot be read again later.
 * @property isfMultMedian median of [HormonalTick.isfMult] over the ticks that had one
 * @property basalMultMedian median of [HormonalTick.basalMult]
 * @property smbMultMedian median of [HormonalTick.smbMult]
 * @property multTicks ticks with an ISF or a basal multiplier
 * @property adjustedTicks of those, the ticks where the ISF or the basal multiplier was not 1
 * @property inflammationTicks ticks of each hidradenitis status
 * @property thyroidTicks ticks of each thyroid module status
 */
data class DayHormonal(
    val tickSlots: Int,
    val ticks: Int,
    val phaseTicks: Map<CyclePhase, Int>,
    val maxCycleDay: Int?,
    val trackingMode: CycleTrackingMode?,
    val isfMultMedian: Double?,
    val basalMultMedian: Double?,
    val smbMultMedian: Double?,
    val multTicks: Int,
    val adjustedTicks: Int,
    val inflammationTicks: Map<VerneuilStatus, Int>,
    val thyroidTicks: Map<ThyroidModuleStatus, Int>
) {

    /** True when the loop ran at least [MIN_SLOTS] slots (12 hours) of the day. Only such a day gets a phase or a status. */
    val covered: Boolean get() = tickSlots >= MIN_SLOTS

    /**
     * The phase of the day: the phase of at least [DOMINANT_SHARE] of the ticks of a [covered] day. Null otherwise, and
     * null on a day in [noRealPhase] mode.
     */
    val phase: CyclePhase? get() = if (noRealPhase) null else dominant(phaseTicks)?.takeIf { it != CyclePhase.UNKNOWN }

    /**
     * True when the day was tracked in a mode with no real cycle. With a long-acting contraceptive (LARC), WCycle writes
     * "luteal" on every tick, but that is not a phase of a cycle; in menopause it writes no phase at all.
     */
    val noRealPhase: Boolean get() = trackingMode == CycleTrackingMode.NO_MENSES_LARC || trackingMode == CycleTrackingMode.MENOPAUSE

    /** The hidradenitis status of the day, under the same rule as [phase]. */
    val inflammation: VerneuilStatus? get() = dominant(inflammationTicks)

    /** The thyroid module status of the day, under the same rule as [phase]. UNKNOWN is no status. */
    val thyroid: ThyroidModuleStatus? get() = dominant(thyroidTicks)?.takeIf { it != ThyroidModuleStatus.UNKNOWN }

    /** True when at least one tick had a known cycle phase in a mode with a real cycle: WCycle followed a cycle that day. */
    val usesCycle: Boolean get() = !noRealPhase && phaseTicks.any { (phase, n) -> phase != CyclePhase.UNKNOWN && n > 0 }

    /** True when at least one tick had a hidradenitis status other than NONE. */
    val hasInflammation: Boolean get() = inflammationTicks.any { (status, n) -> status != VerneuilStatus.NONE && n > 0 }

    /** True when at least one tick had a thyroid module status other than EUTHYROID and UNKNOWN. */
    val hasThyroid: Boolean
        get() = thyroidTicks.any { (status, n) -> status != ThyroidModuleStatus.EUTHYROID && status != ThyroidModuleStatus.UNKNOWN && n > 0 }

    private fun <T> dominant(counts: Map<T, Int>): T? {
        if (!covered || ticks <= 0) return null
        val top = counts.maxByOrNull { it.value } ?: return null
        return top.key.takeIf { top.value >= ticks * DOMINANT_SHARE }
    }

    companion object {

        /** Length of one slot of [tickSlots]: one loop cycle of a 5-minute CGM. */
        const val SLOT_MS = 5L * 60_000L

        /** A day needs ticks in this many slots (12 hours) to get a phase or a status. */
        const val MIN_SLOTS = 144

        /** The phase or status of a day must cover this share of its ticks. A day with less is a mixed day. */
        const val DOMINANT_SHARE = 0.7

        /** A multiplier this close to 1 is "no change". */
        const val NEUTRAL_EPSILON = 0.005
    }
}

/** Builds the [DayHormonal] of one day from its ticks. Pure. */
object DayHormonalAggregator {

    /**
     * @param ticks the ticks of one local day, any order
     * @return null when there is no tick
     */
    fun of(ticks: List<HormonalTick>): DayHormonal? {
        if (ticks.isEmpty()) return null
        val withMult = ticks.filter { it.isfMult != null || it.basalMult != null }
        return DayHormonal(
            tickSlots = ticks.map { it.timeMs.floorDiv(DayHormonal.SLOT_MS) }.distinct().size,
            ticks = ticks.size,
            phaseTicks = counts(ticks.mapNotNull { it.phase }),
            maxCycleDay = ticks.mapNotNull { it.cycleDay }.maxOrNull(),
            trackingMode = counts(ticks.mapNotNull { it.trackingMode }).maxByOrNull { it.value }?.key,
            isfMultMedian = median(ticks.mapNotNull { it.isfMult }),
            basalMultMedian = median(ticks.mapNotNull { it.basalMult }),
            smbMultMedian = median(ticks.mapNotNull { it.smbMult }),
            multTicks = withMult.size,
            adjustedTicks = withMult.count { notNeutral(it.isfMult) || notNeutral(it.basalMult) },
            inflammationTicks = counts(ticks.mapNotNull { it.inflammation }),
            thyroidTicks = counts(ticks.mapNotNull { it.thyroid })
        )
    }

    private fun notNeutral(value: Double?): Boolean = value != null && abs(value - 1.0) > DayHormonal.NEUTRAL_EPSILON

    private fun <T> counts(values: List<T>): Map<T, Int> = values.groupingBy { it }.eachCount()

    internal fun median(values: List<Double>): Double? {
        val finite = values.filter { it.isFinite() }.sorted()
        if (finite.isEmpty()) return null
        val mid = finite.size / 2
        return if (finite.size % 2 == 1) finite[mid] else (finite[mid - 1] + finite[mid]) / 2.0
    }
}
