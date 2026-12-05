// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.history

/**
 * Plain copies of the AAPS records that the sample rules read (spec 1 sections 2.3, 3.5, 4, 6.3).
 * The ML plugin fills them from the database; this module never sees the database types.
 * Only valid records go in (no invalid, no record that was replaced by a newer version).
 * All times are epoch milliseconds, all durations milliseconds.
 */
data class BolusEntry(val timestamp: Long, val amountU: Double, val kind: Kind) {

    enum class Kind { NORMAL, SMB, PRIMING }
}

data class ExtendedBolusEntry(
    val timestamp: Long,
    val durationMs: Long,
    val amountU: Double,
    /** True when the pump uses this extended bolus to run a temporary basal. */
    val emulatesTempBasal: Boolean,
) {

    /** Rate in U/h, as `EB.rate` in AAPS. 0 for a record without duration. */
    val rateUPerH: Double get() = if (durationMs > 0L) amountU * 3_600_000.0 / durationMs else 0.0

    fun isActiveAt(t: Long): Boolean = t >= timestamp && t < timestamp + durationMs
}

data class TempBasalEntry(
    val timestamp: Long,
    val durationMs: Long,
    /** U/h when [isAbsolute], else percent of the profile basal. */
    val rate: Double,
    val isAbsolute: Boolean,
    /** True for a pump suspend (real or emulated). */
    val isPumpSuspend: Boolean,
) {

    fun isActiveAt(t: Long): Boolean = t >= timestamp && t < timestamp + durationMs
}

/** One basal block of a profile: [durationMs] long, from local midnight, in order. */
data class BasalBlock(val durationMs: Long, val rateUPerH: Double)

/**
 * An effective profile switch. [durationMs] 0 means permanent.
 * [insulinEndHours] is the end of insulin action of this profile, in hours, or null when unknown.
 * [concentration] is the insulin concentration of this profile: 1.0 for U100, 2.0 for U200. The
 * treatments are stored in real insulin units, but the pump counts its daily total in its own units
 * (U100 volume), so a U200 pump reports half of the real insulin.
 */
data class ProfileEntry(
    val timestamp: Long,
    val durationMs: Long,
    val basalBlocks: List<BasalBlock>,
    val insulinEndHours: Double? = null,
    val concentration: Double = 1.0,
) {

    fun isActiveAt(t: Long): Boolean = t >= timestamp && (durationMs <= 0L || t < timestamp + durationMs)

    /** Basal rate of the block that covers [msOfDay] (milliseconds since local midnight), or null when there are no blocks. */
    fun basalAt(msOfDay: Long): Double? {
        if (basalBlocks.isEmpty()) return null
        var elapsed = 0L
        for (block in basalBlocks) {
            if (msOfDay >= elapsed && msOfDay < elapsed + block.durationMs) return block.rateUPerH
            elapsed += block.durationMs
        }
        // Same rule as AAPS: past the end of the list, the last block applies.
        return basalBlocks.last().rateUPerH
    }
}

data class CarbsEntry(val timestamp: Long, val amountG: Double)

data class GlucoseEntry(val timestamp: Long, val valueMgdl: Double)

data class TherapyEventEntry(val timestamp: Long, val kind: Kind) {

    /** Only the event types the rules read. Other types are not copied. */
    enum class Kind {
        SENSOR_CHANGE,
        SENSOR_STARTED,
        SENSOR_STOPPED,
        CANNULA_CHANGE,
        INSULIN_CHANGE,
        PUMP_BATTERY_CHANGE,
        TUBE_CHANGE,
        RESERVOIR_EMPTY,
        OCCLUSION,
    }
}

data class TempTargetEntry(val timestamp: Long, val durationMs: Long) {

    fun isActiveAt(t: Long): Boolean = t >= timestamp && t < timestamp + durationMs
}

/**
 * A running mode. [durationMs] 0 means permanent.
 * [stopsClosedLoop] is true for open loop, disabled loop, pump suspended (by pump or user) and
 * pump disconnected (spec 1 section 4, filter F4).
 */
data class RunningModeEntry(val timestamp: Long, val durationMs: Long, val stopsClosedLoop: Boolean) {

    val isTemporary: Boolean get() = durationMs > 0L
}

/**
 * A daily total read from the pump (never an AAPS cached value). In pump units: with a concentrated
 * insulin it is not the real insulin (see [ProfileEntry.concentration]).
 */
data class PumpDailyTotal(val timestamp: Long, val totalU: Double, val basalU: Double, val bolusU: Double) {

    /** Same rule as AAPS: a total of 0 means "basal + bolus". */
    val effectiveTotalU: Double get() = if (totalU == 0.0) basalU + bolusU else totalU
}

/**
 * Every record the rules need around a batch of ticks. Lists are sorted by time here, so the
 * caller can pass them in any order.
 */
class TreatmentHistory(
    boluses: List<BolusEntry> = emptyList(),
    extendedBoluses: List<ExtendedBolusEntry> = emptyList(),
    tempBasals: List<TempBasalEntry> = emptyList(),
    profiles: List<ProfileEntry> = emptyList(),
    carbs: List<CarbsEntry> = emptyList(),
    glucose: List<GlucoseEntry> = emptyList(),
    therapyEvents: List<TherapyEventEntry> = emptyList(),
    tempTargets: List<TempTargetEntry> = emptyList(),
    runningModes: List<RunningModeEntry> = emptyList(),
    pumpDailyTotals: List<PumpDailyTotal> = emptyList(),
) {

    val boluses = boluses.sortedBy { it.timestamp }
    val extendedBoluses = extendedBoluses.sortedBy { it.timestamp }
    val tempBasals = tempBasals.sortedBy { it.timestamp }
    val profiles = profiles.sortedBy { it.timestamp }
    val carbs = carbs.sortedBy { it.timestamp }
    val glucose = glucose.sortedBy { it.timestamp }
    val therapyEvents = therapyEvents.sortedBy { it.timestamp }
    val tempTargets = tempTargets.sortedBy { it.timestamp }
    val runningModes = runningModes.sortedBy { it.timestamp }
    val pumpDailyTotals = pumpDailyTotals.sortedBy { it.timestamp }

    private val longestTempBasalMs = this.tempBasals.maxOfOrNull { it.durationMs } ?: 0L
    private val longestTempTargetMs = this.tempTargets.maxOfOrNull { it.durationMs } ?: 0L
    private val emulatingExtendedBoluses = this.extendedBoluses.filter { it.emulatesTempBasal }
    private val longestEmulatingExtendedBolusMs = emulatingExtendedBoluses.maxOfOrNull { it.durationMs } ?: 0L

    /** The last started profile switch that is still active at [t] (spec 1 section 3.4). */
    fun profileAt(t: Long): ProfileEntry? {
        var i = profiles.lastIndexAtOrBefore(t) { it.timestamp }
        while (i >= 0) {
            if (profiles[i].isActiveAt(t)) return profiles[i]
            i--
        }
        return null
    }

    /** The last started temporary basal that is still running at [t], like the AAPS query. */
    fun tempBasalAt(t: Long): TempBasalEntry? {
        var i = tempBasals.lastIndexAtOrBefore(t) { it.timestamp }
        while (i >= 0 && tempBasals[i].timestamp + longestTempBasalMs > t) {
            if (tempBasals[i].isActiveAt(t)) return tempBasals[i]
            i--
        }
        return null
    }

    /**
     * The last started extended bolus that runs a temporary basal and is still running at [t].
     * Some pumps (Dana R with "use extended boluses") give a high temporary basal as an extended
     * bolus: AAPS then stores only the extended bolus, with no temporary basal record.
     */
    fun emulatedTempBasalAt(t: Long): ExtendedBolusEntry? {
        var i = emulatingExtendedBoluses.lastIndexAtOrBefore(t) { it.timestamp }
        while (i >= 0 && emulatingExtendedBoluses[i].timestamp + longestEmulatingExtendedBolusMs > t) {
            if (emulatingExtendedBoluses[i].isActiveAt(t)) return emulatingExtendedBoluses[i]
            i--
        }
        return null
    }

    /** Every temporary basal running at [t], also those that overlap. */
    fun tempBasalsActiveAt(t: Long): List<TempBasalEntry> =
        tempBasals.between(t - longestTempBasalMs, t) { it.timestamp }.filter { it.isActiveAt(t) }

    /** The last started temporary target that is still running at [t]. */
    fun tempTargetAt(t: Long): TempTargetEntry? {
        var i = tempTargets.lastIndexAtOrBefore(t) { it.timestamp }
        while (i >= 0 && tempTargets[i].timestamp + longestTempTargetMs > t) {
            if (tempTargets[i].isActiveAt(t)) return tempTargets[i]
            i--
        }
        return null
    }

    /**
     * The running mode at [t], same rule as AAPS: the last temporary mode still running and the
     * last permanent mode both compete, the one started later wins. Null when no record covers [t].
     */
    fun runningModeAt(t: Long): RunningModeEntry? {
        var temporary: RunningModeEntry? = null
        var permanent: RunningModeEntry? = null
        var i = runningModes.lastIndexAtOrBefore(t) { it.timestamp }
        while (i >= 0 && (temporary == null || permanent == null)) {
            val mode = runningModes[i]
            if (mode.isTemporary) {
                if (temporary == null && t < mode.timestamp + mode.durationMs) temporary = mode
            } else if (permanent == null) {
                permanent = mode
            }
            i--
        }
        return when {
            temporary == null -> permanent
            permanent == null -> temporary
            permanent.timestamp > temporary.timestamp -> permanent
            else -> temporary
        }
    }
}

/** Index of the last element whose time is <= [t], or -1. The list must be sorted by [time]. */
internal inline fun <T> List<T>.lastIndexAtOrBefore(t: Long, time: (T) -> Long): Int {
    var low = 0
    var high = size - 1
    var found = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (time(this[mid]) <= t) {
            found = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}

/** Elements whose time is in [from, to] (both ends included). The list must be sorted by [time]. */
internal inline fun <T> List<T>.between(from: Long, to: Long, time: (T) -> Long): List<T> {
    if (to < from) return emptyList()
    val last = lastIndexAtOrBefore(to, time)
    if (last < 0) return emptyList()
    val first = lastIndexAtOrBefore(from - 1, time) + 1
    if (first > last) return emptyList()
    return subList(first, last + 1)
}

/**
 * The time ranges to read for a batch of ticks from [HistoryWindow.forTicks]:
 * insulin and profile records from [treatmentsFromMs] (7 days, for the TDD), the other records
 * from [recentFromMs] (6 hours, the longest look back of the other rules), all up to [toMs]
 * (45 minutes after the last tick: outcome window, filter F11, regime flags).
 */
data class HistoryWindow(val treatmentsFromMs: Long, val recentFromMs: Long, val toMs: Long) {

    companion object {

        /**
         * 8 days and 2 hours. The TDD needs 7 days. Filter F5 (a) also checks the whole local day
         * that holds tick - 7 d, and that day can start up to 25 h before it (daylight saving
         * change). The rest is margin for the 5 minute steps.
         */
        const val TREATMENTS_BEFORE_MS = 8 * 24 * 60 * 60_000L + 2 * 60 * 60_000L
        const val RECENT_BEFORE_MS = 6 * 60 * 60_000L
        const val AFTER_MS = 45 * 60_000L

        fun forTicks(firstTickMs: Long, lastTickMs: Long) = HistoryWindow(
            treatmentsFromMs = firstTickMs - TREATMENTS_BEFORE_MS,
            recentFromMs = firstTickMs - RECENT_BEFORE_MS,
            toMs = lastTickMs + AFTER_MS,
        )
    }
}
