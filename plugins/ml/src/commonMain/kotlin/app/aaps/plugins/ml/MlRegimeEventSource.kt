// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeProfile
import app.aaps.plugins.aimilearning.regime.RegimeTimeline
import app.aaps.plugins.aimilearning.regime.ScheduleBlock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject

/**
 * The records that may start a new regime (spec 2 step 2, frame H-F), for the VALUE training
 * corpus. Called by the training, off the loop tick, once per run: never from the tick itself.
 * [RegimeTimeline] decides which of them really start a regime.
 */
interface MlRegimeEventSource {

    /**
     * The events in [fromMs]..[toMs], plus the profile in force at [fromMs], the last pump record
     * before [fromMs] (at most [PUMP_REFERENCE_LOOKBACK_MS] old) and the sensor events of the
     * [SENSOR_LOOKBACK_MS] before [fromMs].
     */
    suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent>
}

/**
 * [MlRegimeEventSource] over the AAPS database. Only valid records are read.
 *
 * - **Profile:** effective profile switches. They hold the values the loop really used (percentage
 *   and time shift applied, basal as the pump gives it), which is what H-F compares.
 * - **Pump:** the pump type of the temporary basals and boluses a pump wrote. There is no "pump
 *   change" therapy event in AAPS, so a change of pump type in these records is the pump change.
 * - **Sensor:** the `SENSOR_CHANGE` and `SENSOR_STARTED` therapy events.
 *
 * Records before `fromMs` only set the state the first regime starts from
 * ([RegimeTimeline] gives no new regime for an event before the first sample).
 */
@ContributesBinding(AppScope::class)
@Inject
class PersistenceMlRegimeEventSource(private val persistenceLayer: PersistenceLayer) : MlRegimeEventSource {

    override suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent> {
        val db = persistenceLayer
        // The "active at" reads give the reference the first regime starts from.
        val profiles = (listOfNotNull(db.getEffectiveProfileSwitchActiveAt(fromMs)) + db.getEffectiveProfileSwitchesFromTimeToTime(fromMs, toMs, true))
            .distinctBy { it.id }
            .map { it.toRegimeEvent() }
        // The pump before the window: without it, the first pump model seen in the window only sets
        // the reference, and a pump change at the start of the window is missed.
        val lookbackFrom = fromMs - PUMP_REFERENCE_LOOKBACK_MS
        val pumpBefore = lastPumpRecordBefore(
            fromMs = fromMs,
            records = (db.getTemporaryBasalsActiveAt(fromMs) + db.getTemporaryBasalsStartingFromTimeToTime(lookbackFrom, fromMs, true))
                .distinctBy { it.id }
                .mapNotNull { pumpSeen(it.timestamp, it.ids) } +
                db.getBolusesFromTimeToTime(lookbackFrom, fromMs, true).mapNotNull { pumpSeen(it.timestamp, it.ids) },
        )
        val pumpRecords = listOfNotNull(pumpBefore) +
            db.getTemporaryBasalsStartingFromTimeToTime(fromMs, toMs, true).mapNotNull { pumpSeen(it.timestamp, it.ids) } +
            db.getBolusesFromTimeToTime(fromMs, toMs, true).mapNotNull { pumpSeen(it.timestamp, it.ids) }
        val sensors = db.getTherapyEventDataFromToTime(fromMs - SENSOR_LOOKBACK_MS, toMs).mapNotNull { it.toRegimeEvent() }
        // Same time: the order of this list is kept by the timeline, so it is fixed here.
        return (profiles + pumpRecords + sensors).sortedBy { it.timestampMs }
    }
}

/**
 * How far back the last pump record before the window is looked for. A pump that wrote nothing for
 * 7 days (no temporary basal, no bolus) gives no reference, and the first model seen in the window
 * then only sets it. Bounded so that one training run never reads the whole history.
 */
internal const val PUMP_REFERENCE_LOOKBACK_MS = 7 * 24 * 60 * 60_000L

/**
 * The regime washout of the training pipeline: `washout_hours` of `Constants::SPEC_V1` in
 * `rust/aimi-ml/aimi-ml-train/src/config.rs` (spec 2 step 2). Kotlin cannot read the Rust value, so
 * it is named once here. Keep both the same.
 */
internal const val REGIME_WASHOUT_HOURS = 6

/** Sensor events are read from this long before the window, so that a change just before it is seen. */
internal const val SENSOR_LOOKBACK_MS = REGIME_WASHOUT_HOURS * 60 * 60_000L

/**
 * The newest of [records] strictly before [fromMs] and not older than [PUMP_REFERENCE_LOOKBACK_MS],
 * or null. Same time: the first one given wins, so the result never depends on chance.
 */
internal fun lastPumpRecordBefore(fromMs: Long, records: List<RegimeEvent.PumpSeen>): RegimeEvent.PumpSeen? =
    records
        .filter { it.timestampMs < fromMs && it.timestampMs >= fromMs - PUMP_REFERENCE_LOOKBACK_MS }
        .maxByOrNull { it.timestampMs }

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

/**
 * A record written by a pump, or null for a record without pump type or only tagged as a user entry
 * or a cached value ([PumpType.RECORD_TAGS]). The type, not the serial: a patch pump gets a new
 * serial with each patch, and that is not a pump change.
 */
internal fun pumpSeen(timestampMs: Long, ids: IDs): RegimeEvent.PumpSeen? {
    val type = ids.pumpType ?: return null
    if (type in PumpType.RECORD_TAGS) return null
    return RegimeEvent.PumpSeen(timestampMs = timestampMs, pumpModel = type.name)
}

/** A new sensor; null for every other therapy event, `SENSOR_STOPPED` included (the next start is the change). */
internal fun TE.toRegimeEvent(): RegimeEvent.SensorChanged? = when (type) {
    TE.Type.SENSOR_CHANGE,
    TE.Type.SENSOR_STARTED -> RegimeEvent.SensorChanged(timestampMs = timestamp)

    else                   -> null
}
