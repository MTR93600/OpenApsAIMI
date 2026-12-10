// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.regime

import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import kotlin.math.abs

/**
 * One block of a daily schedule: [value] holds for [durationMs], and the blocks follow each other
 * from midnight of the profile.
 */
data class ScheduleBlock(val durationMs: Long, val value: Double)

/**
 * The three parameters of a profile that decide a regime (spec 2 step 2, frame H-F): ISF, carb
 * ratio (IC) and basal. These are the values the loop really used: percentage and time shift
 * already applied. Units must be the same in every profile given to one timeline: ISF in mg/dL
 * per U, IC in g per U, basal in U/h.
 */
data class RegimeProfile(
    val isfBlocks: List<ScheduleBlock>,
    val icBlocks: List<ScheduleBlock>,
    val basalBlocks: List<ScheduleBlock>,
)

/**
 * An event that may start a new regime. Pure input type: `:plugins:ml` maps the AAPS records to it.
 *
 * Only a profile is an event here (D7-16 in spec 7). A pump, sensor, cannula or reservoir change is
 * never a regime event. Of these, today only a sensor start or change leaves rows out of the corpus
 * (the F10 sensor warm-up filter, 30 min, in `SampleFilters`). A cannula, insulin or reservoir change
 * only marks the row (`RegimeFlags.PUMP_EVENT_NEAR`), it leaves nothing out.
 */
sealed interface RegimeEvent {

    val timestampMs: Long

    /**
     * A permanent profile was put in force at [timestampMs] (an effective profile switch without a
     * duration). A temporary profile must never be given here: it does not start a regime, and it
     * must not become the reference either (D7-16).
     */
    data class ProfileApplied(override val timestampMs: Long, val profile: RegimeProfile) : RegimeEvent
}

/**
 * A stored sample, as the timeline needs it. [hostId] and [baselineVersion] come from the row
 * itself: a change of host, or of the host baseline version, is a regime event (spec 6 A2 and
 * section 5.2).
 *
 * [provenance] is needed because a native row and a rebuilt row of the same tick live side by side
 * in the store, and they may carry another host or baseline version (a bootstrap row has version
 * 0). The host and the version are only compared between rows of the same provenance.
 */
data class RegimeSample(
    val timestampMs: Long,
    val hostId: String?,
    val baselineVersion: Int,
    val provenance: CorpusProvenance,
)

/** Why a regime started. */
enum class RegimeCause { PROFILE, HOST, BASELINE_VERSION }

/** A new regime that starts at the sample [timestampMs], with every [causes] seen since the sample before. */
data class RegimeChange(val timestampMs: Long, val regimeId: Int, val causes: Set<RegimeCause>)

/**
 * The result of [RegimeTimeline.assign]: [regimeIds] has one id per sample, in the order of the
 * samples given. [changes] lists the new regimes in time order.
 *
 * [incoherentRegimeIds] are the older regimes whose rows the training must leave out (spec 7
 * D7-17): their profile is not coherent with the profile of the current (last) regime
 * ([RegimeTimeline.coherent]), or a change of host or baseline version lies between them and the
 * current regime. The rows of every other older regime are trained on. The current regime is
 * never in it.
 */
data class RegimeAssignment(
    val regimeIds: List<Int>,
    val changes: List<RegimeChange>,
    val incoherentRegimeIds: Set<Int> = emptySet(),
)

/**
 * Gives each sample its regime id (spec 2 step 2, frame H-F, spec 6 section 5.2, decision D7-16 of
 * spec 7). Pure, no I/O, never throws, deterministic: the same input always gives the same ids.
 *
 * A regime event is, and nothing else is:
 * - a permanent profile in which ISF, IC or basal differs by 10 % or more, at any time of the day,
 *   from the profile in force when the current regime started ([PROFILE_CHANGE_RATIO]);
 * - a change of host, or of the host baseline version, from one sample to the next sample of the
 *   same provenance. A native row next to a rebuilt row is never a change by itself.
 *
 * Not regime events: a temporary profile (the caller leaves it out, see [RegimeEvent.ProfileApplied]),
 * a profile switch with changes under 10 % (the same profile set again, a small percentage), the end
 * of insulin action or the insulin type (H-F: DIA is not a trigger), a change of pump model (the user
 * may simply get insulin from another pump), a sensor, cannula, reservoir, tube or battery change, a
 * temporary target.
 *
 * Ids start at 0 for the first sample and grow by 1 at each new regime, so they grow with time.
 * Every event at or before a sample applies to that sample. Several events between two samples
 * make one new regime only. Events before the first sample only set the state the first regime
 * starts from: they give no new regime, because no sample was taken before them.
 *
 * The first profile sets the reference without a new regime: there is nothing to compare it with.
 * The same holds for the first row of each provenance.
 *
 * A profile equal to the reference is never a change, even when it cannot be read: an unreadable
 * profile starts one new regime, and the same unreadable profile set again does not start another.
 */
object RegimeTimeline {

    /** H-F: a relative change of 10 % or more is a regime event. */
    const val PROFILE_CHANGE_RATIO = 0.10

    /** Floating point slack, so that 1.0 to 0.9 U/h (exactly 10 %) still counts. */
    private const val RATIO_SLACK = 1e-9

    /**
     * Spec 7 D7-17: an older profile stays coherent with the current one while the mean of the day
     * of ISF, IC and basal each stays between /2 and x2 of the current one.
     */
    const val COHERENT_MEAN_RATIO = 2.0

    fun assign(samples: List<RegimeSample>, events: List<RegimeEvent>): RegimeAssignment {
        if (samples.isEmpty()) return RegimeAssignment(emptyList(), emptyList())
        // Stable sorts: same time keeps the order given, so the result never depends on chance.
        val order = samples.indices.sortedBy { samples[it].timestampMs }
        val sortedEvents = events.sortedBy { it.timestampMs }
        val ids = IntArray(samples.size)
        val changes = ArrayList<RegimeChange>()

        var referenceProfile: RegimeProfile? = null
        var nextEvent = 0
        var regimeId = 0
        val previousByProvenance = HashMap<CorpusProvenance, RegimeSample>()
        var first = true
        // The profile in force at the last sample of each regime, by regime id.
        val regimeProfiles = ArrayList<RegimeProfile?>()

        for (index in order) {
            val sample = samples[index]
            val causes = LinkedHashSet<RegimeCause>()
            while (nextEvent < sortedEvents.size && sortedEvents[nextEvent].timestampMs <= sample.timestampMs) {
                when (val event = sortedEvents[nextEvent]) {
                    is RegimeEvent.ProfileApplied -> {
                        val reference = referenceProfile
                        if (reference == null || (reference != event.profile && profileChanged(reference, event.profile))) {
                            if (reference != null) causes += RegimeCause.PROFILE
                            referenceProfile = event.profile
                        }
                    }
                }
                nextEvent++
            }
            if (first) {
                // Events before the first sample give no new regime (see the class comment).
                causes.clear()
                first = false
            }
            val before = previousByProvenance[sample.provenance]
            if (before != null) {
                if (before.hostId != sample.hostId) causes += RegimeCause.HOST
                if (before.baselineVersion != sample.baselineVersion) causes += RegimeCause.BASELINE_VERSION
            }
            if (causes.isNotEmpty()) {
                regimeId++
                changes += RegimeChange(timestampMs = sample.timestampMs, regimeId = regimeId, causes = causes)
            }
            ids[index] = regimeId
            if (regimeProfiles.size == regimeId) regimeProfiles += referenceProfile else regimeProfiles[regimeId] = referenceProfile
            previousByProvenance[sample.provenance] = sample
        }
        return RegimeAssignment(regimeIds = ids.toList(), changes = changes, incoherentRegimeIds = incoherent(regimeProfiles, changes))
    }

    /**
     * The older regimes the training leaves out (see [RegimeAssignment.incoherentRegimeIds]). A
     * regime before the last change of host or baseline version is always left out: the label has
     * another meaning there.
     */
    private fun incoherent(profiles: List<RegimeProfile?>, changes: List<RegimeChange>): Set<Int> {
        val current = profiles.size - 1
        if (current <= 0) return emptySet()
        val lastHardCut = changes.lastOrNull { RegimeCause.HOST in it.causes || RegimeCause.BASELINE_VERSION in it.causes }?.regimeId ?: 0
        return (0 until current).filterTo(LinkedHashSet()) { id -> id < lastHardCut || !coherent(profiles[id], profiles[current]) }
    }

    /**
     * True when the rows of an older regime with profile [older] may be trained on while [current]
     * is in force (spec 7 D7-17): the mean of the day of ISF, IC and basal each stays between /2 and
     * x2 ([COHERENT_MEAN_RATIO]). Two unknown profiles are coherent (nothing changed that we know
     * of); one unknown profile is not, nor a schedule that cannot be read.
     */
    fun coherent(older: RegimeProfile?, current: RegimeProfile?): Boolean {
        if (older == null || current == null) return older == null && current == null
        return meanCoherent(older.isfBlocks, current.isfBlocks) &&
            meanCoherent(older.icBlocks, current.icBlocks) &&
            meanCoherent(older.basalBlocks, current.basalBlocks)
    }

    private fun meanCoherent(older: List<ScheduleBlock>, current: List<ScheduleBlock>): Boolean {
        if (!readable(older) || !readable(current)) return false
        val a = dailyMean(older)
        val b = dailyMean(current)
        if (a == 0.0 || b == 0.0) return a == b
        val ratio = b / a
        return ratio <= COHERENT_MEAN_RATIO + RATIO_SLACK && ratio >= 1.0 / COHERENT_MEAN_RATIO - RATIO_SLACK
    }

    /** The mean over one day of a readable schedule. Past the end of the blocks, the last block holds. */
    private fun dailyMean(blocks: List<ScheduleBlock>): Double {
        val starts = blockStarts(blocks).filter { it < DAY_MS }
        var sum = 0.0
        for ((k, start) in starts.withIndex()) {
            val end = if (k + 1 < starts.size) starts[k + 1] else DAY_MS
            sum += valueAt(blocks, start) * (end - start)
        }
        return sum / DAY_MS
    }

    /**
     * True when ISF, IC or basal of [candidate] differs by [PROFILE_CHANGE_RATIO] or more from
     * [reference] at any time of the day. A schedule that cannot be read (empty, a value not finite
     * or negative, a duration of 0 or less) counts as a change: we cannot prove it is the same.
     */
    fun profileChanged(reference: RegimeProfile, candidate: RegimeProfile): Boolean =
        scheduleChanged(reference.isfBlocks, candidate.isfBlocks) ||
            scheduleChanged(reference.icBlocks, candidate.icBlocks) ||
            scheduleChanged(reference.basalBlocks, candidate.basalBlocks)

    private fun scheduleChanged(reference: List<ScheduleBlock>, candidate: List<ScheduleBlock>): Boolean {
        if (!readable(reference) || !readable(candidate)) return true
        // Every block start of either schedule over one day: between two of them both values are constant.
        val starts = (blockStarts(reference) + blockStarts(candidate)).filter { it < DAY_MS }.distinct()
        return starts.any { at -> relativeChange(valueAt(reference, at), valueAt(candidate, at)) }
    }

    private fun relativeChange(reference: Double, candidate: Double): Boolean {
        if (reference == 0.0) return candidate != 0.0
        return abs(candidate - reference) / reference >= PROFILE_CHANGE_RATIO - RATIO_SLACK
    }

    private fun readable(blocks: List<ScheduleBlock>): Boolean =
        blocks.isNotEmpty() && blocks.all { it.durationMs > 0 && it.value.isFinite() && it.value >= 0.0 }

    private fun blockStarts(blocks: List<ScheduleBlock>): List<Long> {
        val starts = ArrayList<Long>(blocks.size)
        var at = 0L
        for (block in blocks) {
            starts += at
            at += block.durationMs
        }
        return starts
    }

    /** The value in force at [atMs] after midnight. Past the end of the blocks, the last block holds. */
    private fun valueAt(blocks: List<ScheduleBlock>, atMs: Long): Double {
        var end = 0L
        for (block in blocks) {
            end += block.durationMs
            if (atMs < end) return block.value
        }
        return blocks.last().value
    }

    private const val DAY_MS = 24 * 60 * 60_000L
}
