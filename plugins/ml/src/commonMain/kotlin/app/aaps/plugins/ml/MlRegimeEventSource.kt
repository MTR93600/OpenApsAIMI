// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.data.Block
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeProfile
import app.aaps.plugins.aimilearning.regime.RegimeTimeline
import app.aaps.plugins.aimilearning.regime.ScheduleBlock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject

/**
 * The records that may start a new regime (spec 2 step 2, frame H-F, decision D7-16 of spec 7), for
 * the VALUE training corpus. Called by the training, off the loop tick, once per run: never from the
 * tick itself. [RegimeTimeline] decides which of them really start a regime.
 */
interface MlRegimeEventSource {

    /**
     * The permanent profiles put in force in [fromMs]..[toMs], plus the permanent profile in force at
     * [fromMs] (looked for at most [PROFILE_REFERENCE_LOOKBACK_MS] back when a temporary profile runs
     * at [fromMs]). A record made from the same profile switch as the record before it is left out.
     */
    suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent>
}

/**
 * [MlRegimeEventSource] over the AAPS database. Only valid records are read.
 *
 * Only **permanent** effective profile switches are given. They hold the values the loop really used
 * (percentage and time shift applied, basal as the pump gives it), which is what H-F compares. A
 * temporary profile (a switch with a duration, also a percentage or time shift set for a while) is
 * left out: it never starts a regime and never becomes the reference (D7-16). When it ends, AAPS
 * writes a new effective switch for the permanent profile again, equal to the reference.
 *
 * A pump model change is not a regime event (D7-16). The basal of an effective switch is the basal
 * the pump gives, rounded to the step of that pump. When a new pump gives another basal for the same
 * profile switch, `CommandQueueImplementation.onProfileChanged` writes a second effective switch for
 * it. That record is left out ([sameRequestLeftOut]): it is the same request sent to another pump, so
 * the rounding of the new pump never cuts a regime.
 *
 * A sensor, cannula or reservoir change is not a regime event either: no record of it is read here.
 * Today only a sensor start or change leaves rows out of the corpus (the F10 sensor warm-up filter,
 * 30 min, `SampleFilters`). A cannula, insulin or reservoir change only sets a mark on the row, it
 * leaves nothing out.
 *
 * Records before `fromMs` only set the state the first regime starts from
 * ([RegimeTimeline] gives no new regime for an event before the first sample).
 */
@ContributesBinding(AppScope::class)
@Inject
class PersistenceMlRegimeEventSource(private val persistenceLayer: PersistenceLayer) : MlRegimeEventSource {

    override suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent> {
        val db = persistenceLayer
        // The effective switch does not hold the duration of the switch that made it any more: the copy
        // went stale when the switch changed. The duration is on the profile switch, so the switches of
        // the window are read once and their ids answer for every effective switch.
        val temporaryPsIds = db.getProfileSwitchesFromTime(fromMs - PROFILE_REFERENCE_LOOKBACK_MS, true)
            .filter { it.duration > 0L }.map { it.id }.toSet()
        val activeAt = db.getEffectiveProfileSwitchActiveAt(fromMs)
        // Only read when a temporary profile runs at fromMs: the permanent one under it is the reference.
        val before = if (activeAt == null || !activeAt.isTemporary(temporaryPsIds)) emptyList()
        else db.getEffectiveProfileSwitchesFromTimeToTime(fromMs - PROFILE_REFERENCE_LOOKBACK_MS, fromMs, false)
        val reference = permanentReference(activeAt, before, temporaryPsIds)
        val inWindow = db.getEffectiveProfileSwitchesFromTimeToTime(fromMs, toMs, true).filterNot { it.isTemporary(temporaryPsIds) }
        // Same time: the order of this list is kept by the timeline, so it is fixed here.
        return sameRequestLeftOut((listOfNotNull(reference) + inWindow).distinctBy { it.id }.sortedBy { it.timestamp })
            .map { it.toRegimeEvent() }
    }
}

/**
 * [records] (permanent, in time order) without each record made from the same profile switch as the
 * record kept just before it (same `originalPsId`, not null). Such a record is the same request set
 * again in a pump: a new pump with another basal step, or a basal changed on the pump itself, and
 * also the record AAPS writes when a temporary profile ends. Only its pump rounding can differ, so it
 * must not cut a regime (D7-16). A record without `originalPsId` (old or synced records) is always
 * kept and compared as before.
 *
 * Limit: a NEW profile switch made after a pump change (another `originalPsId`) is compared like any
 * profile, with the basal rounded by the new pump. On a very small basal the rounding alone can then
 * pass 10 % and cut a regime. The basal before rounding is not in the effective switch.
 */
internal fun sameRequestLeftOut(records: List<EPS>): List<EPS> {
    val kept = ArrayList<EPS>(records.size)
    for (record in records) {
        val psId = record.originalPsId
        if (psId != null && psId == kept.lastOrNull()?.originalPsId) continue
        kept += record
    }
    return kept
}

/**
 * How far back the permanent profile under a temporary one is looked for. A permanent profile older
 * than this gives no reference, and the first permanent profile seen in the window then only sets it.
 * Bounded so that one training run never reads the whole history.
 */
internal const val PROFILE_REFERENCE_LOOKBACK_MS = 30 * 24 * 60 * 60_000L

/**
 * True for a temporary profile: a profile switch with a duration. A percentage or a time shift used
 * for a while is stored the same way, with its duration. Such a profile never cuts a regime (D7-16).
 *
 * [temporaryPsIds] are the ids of the profile switches that have a duration. A record without
 * `originalPsId` - an old record, or one synced from Nightscout - counts as permanent, because
 * nothing says what its duration was. It is then used as a reference, as a permanent record is.
 */
internal fun EPS.isTemporary(temporaryPsIds: Set<Long>): Boolean = originalPsId?.let { it in temporaryPsIds } == true

/**
 * The permanent profile in force at the start of the window: [activeAt] when it is permanent, else the
 * newest permanent one of [before] (given newest first, as the database gives it). Null when there is
 * none: the first permanent profile of the window then only sets the reference.
 */
internal fun permanentReference(activeAt: EPS?, before: List<EPS>, temporaryPsIds: Set<Long>): EPS? {
    if (activeAt == null) return null
    if (!activeAt.isTemporary(temporaryPsIds)) return activeAt
    return before.filter { !it.isTemporary(temporaryPsIds) && it.timestamp <= activeAt.timestamp }.maxByOrNull { it.timestamp }
}

/** ISF in mg/dL per U whatever the unit of the switch, so that a change of unit is not read as a change of ISF. */
internal fun EPS.toRegimeEvent() = RegimeEvent.ProfileApplied(
    timestampMs = timestamp,
    profile = RegimeProfile(
        isfBlocks = isfBlocks.toSchedule(if (glucoseUnit == GlucoseUnit.MMOL) Constants.MMOLL_TO_MGDL else 1.0),
        icBlocks = icBlocks.toSchedule(1.0),
        basalBlocks = basalBlocks.toSchedule(1.0),
    ),
)

private fun List<Block>.toSchedule(factor: Double) = map { ScheduleBlock(durationMs = it.duration, value = it.amount * factor) }
