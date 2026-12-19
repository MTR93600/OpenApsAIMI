// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.ExtendedBolusEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import app.aaps.plugins.aimilearning.history.RunningModeEntry
import app.aaps.plugins.aimilearning.history.TempBasalEntry
import app.aaps.plugins.aimilearning.history.TempTargetEntry
import app.aaps.plugins.aimilearning.history.TherapyEventEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject

/**
 * The records the sample rules read around a batch of ticks. Called by the writer of [MlCapture],
 * off the loop tick, once per batch: never from the tick itself (spec 5 section 1.1.2).
 */
interface MlHistorySource {

    suspend fun load(window: HistoryWindow): TreatmentHistory

    /**
     * Only the CGM readings from [fromMs] to [toMs], both included: the same readings as
     * [TreatmentHistory.glucose] of [load] for that window, without reading the treatments. For the
     * hypo veto and the shadow evaluation, which need nothing else. The default reads the whole
     * history and keeps the glucose; the database source reads only the glucose.
     */
    suspend fun loadGlucose(fromMs: Long, toMs: Long): List<GlucoseEntry> =
        load(HistoryWindow(treatmentsFromMs = fromMs, recentFromMs = fromMs, toMs = toMs)).glucose
}

/** [MlHistorySource] over the AAPS database. Only valid records are read. */
@ContributesBinding(AppScope::class)
@Inject
class PersistenceMlHistorySource(private val persistenceLayer: PersistenceLayer) : MlHistorySource {

    override suspend fun load(window: HistoryWindow): TreatmentHistory {
        val from = window.treatmentsFromMs
        val recent = window.recentFromMs
        val to = window.toMs
        val db = persistenceLayer
        // The "active at" reads add the record that started before the window and still runs in it.
        return TreatmentHistory(
            boluses = db.getBolusesFromTimeToTime(from, to, true).map { it.toEntry() },
            extendedBoluses = (db.getExtendedBolusesActiveAt(from) + db.getExtendedBolusesStartingFromTimeToTime(from, to, true))
                .distinctBy { it.id }.map { it.toEntry() },
            tempBasals = (db.getTemporaryBasalsActiveAt(from) + db.getTemporaryBasalsStartingFromTimeToTime(from, to, true))
                .distinctBy { it.id }.map { it.toEntry() },
            profiles = (listOfNotNull(db.getEffectiveProfileSwitchActiveAt(from)) + db.getEffectiveProfileSwitchesFromTimeToTime(from, to, true))
                .distinctBy { it.id }.map { it.toEntry() },
            carbs = db.getCarbsFromTimeNotExpanded(recent, true).filter { it.timestamp in recent..to }.map { it.toEntry() },
            glucose = db.getBgReadingsDataFromTimeToTime(recent, to, true).map { it.toEntry() },
            therapyEvents = db.getTherapyEventDataFromToTime(recent, to).mapNotNull { it.toEntry() },
            tempTargets = (db.getTemporaryTargetsActiveAt(recent) + db.getTemporaryTargetDataFromTime(recent, true).filter { it.timestamp <= to })
                .distinctBy { it.id }.map { it.toEntry() },
            // The permanent mode read gives a made-up record with id 0 when there is none: left out.
            runningModes = (
                listOfNotNull(db.getRunningModeActiveAtOrNull(recent), db.getPermanentRunningModeActiveAt(recent).takeIf { it.id != 0L }) +
                    db.getRunningModesFromTimeToTime(recent, to, true)
                ).distinctBy { it.id }.map { it.toEntry() },
            // Pump totals only: the query leaves out the AAPS cached totals.
            pumpDailyTotals = db.getLastTotalDailyDoses(dailyTotalsToRead(window), false)
                .filter { it.timestamp in from..to }.map { it.toEntry() },
        )
    }

    override suspend fun loadGlucose(fromMs: Long, toMs: Long): List<GlucoseEntry> =
        persistenceLayer.getBgReadingsDataFromTimeToTime(fromMs, toMs, true).map { it.toEntry() }

    private fun dailyTotalsToRead(window: HistoryWindow): Int = ((window.toMs - window.treatmentsFromMs) / DAY_MS).toInt() + 3

    private companion object {

        const val DAY_MS = 24 * 60 * 60_000L
    }
}

internal fun BS.toEntry() = BolusEntry(timestamp = timestamp, amountU = amount, kind = type.toKind())

internal fun BS.Type.toKind(): BolusEntry.Kind = when (this) {
    BS.Type.NORMAL  -> BolusEntry.Kind.NORMAL
    BS.Type.SMB     -> BolusEntry.Kind.SMB
    BS.Type.PRIMING -> BolusEntry.Kind.PRIMING
}

internal fun EB.toEntry() = ExtendedBolusEntry(timestamp = timestamp, durationMs = duration, amountU = amount, emulatesTempBasal = isEmulatingTempBasal)

internal fun TB.toEntry() = TempBasalEntry(
    timestamp = timestamp,
    durationMs = duration,
    rate = rate,
    isAbsolute = isAbsolute,
    isPumpSuspend = type.isPumpSuspend(),
)

internal fun TB.Type.isPumpSuspend(): Boolean = this == TB.Type.PUMP_SUSPEND || this == TB.Type.EMULATED_PUMP_SUSPEND

/**
 * Effective profile switches already hold the final blocks (percentage and time shift applied).
 * The end of insulin action is read the same way as the hosts read it (spec 6 section 6.3).
 *
 * The duration is 0, which [ProfileEntry] reads as "until the next one". An effective switch has no
 * end of its own: when a temporary switch ends, a new effective switch is written, also when it has
 * the same values. So the newest entry at a time is always the one that was in force.
 */
internal fun EPS.toEntry() = ProfileEntry(
    timestamp = timestamp,
    durationMs = 0L,
    basalBlocks = basalBlocks.map { BasalBlock(durationMs = it.duration, rateUPerH = it.amount) },
    insulinEndHours = iCfg.takeIf { it.isUsable }?.let { it.insulinEndTime / 3_600_000.0 },
    concentration = iCfg.concentration,
)

internal fun CA.toEntry() = CarbsEntry(timestamp = timestamp, amountG = amount)

internal fun GV.toEntry() = GlucoseEntry(timestamp = timestamp, valueMgdl = value)

internal fun TE.toEntry(): TherapyEventEntry? = type.toKind()?.let { TherapyEventEntry(timestamp = timestamp, kind = it) }

/** Only the event types the rules read; null for every other type. */
internal fun TE.Type.toKind(): TherapyEventEntry.Kind? = when (this) {
    TE.Type.SENSOR_CHANGE       -> TherapyEventEntry.Kind.SENSOR_CHANGE
    TE.Type.SENSOR_STARTED      -> TherapyEventEntry.Kind.SENSOR_STARTED
    TE.Type.SENSOR_STOPPED      -> TherapyEventEntry.Kind.SENSOR_STOPPED
    TE.Type.CANNULA_CHANGE      -> TherapyEventEntry.Kind.CANNULA_CHANGE
    TE.Type.INSULIN_CHANGE      -> TherapyEventEntry.Kind.INSULIN_CHANGE
    TE.Type.PUMP_BATTERY_CHANGE -> TherapyEventEntry.Kind.PUMP_BATTERY_CHANGE
    TE.Type.TUBE_CHANGE         -> TherapyEventEntry.Kind.TUBE_CHANGE
    TE.Type.RESERVOIR_EMPTY     -> TherapyEventEntry.Kind.RESERVOIR_EMPTY
    TE.Type.OCCLUSION           -> TherapyEventEntry.Kind.OCCLUSION
    else                        -> null
}

internal fun TT.toEntry() = TempTargetEntry(timestamp = timestamp, durationMs = duration)

internal fun RM.toEntry() = RunningModeEntry(timestamp = timestamp, durationMs = duration, stopsClosedLoop = mode.stopsClosedLoop())

/** Filter F4 (spec 1 section 4): the modes in which the loop does not decide the dose. */
internal fun RM.Mode.stopsClosedLoop(): Boolean = when (this) {
    RM.Mode.OPEN_LOOP,
    RM.Mode.DISABLED_LOOP,
    RM.Mode.SUSPENDED_BY_PUMP,
    RM.Mode.SUSPENDED_BY_USER,
    RM.Mode.DISCONNECTED_PUMP -> true

    else                      -> false
}

internal fun TDD.toEntry() = PumpDailyTotal(timestamp = timestamp, totalU = totalAmount, basalU = basalAmount, bolusU = bolusAmount)
