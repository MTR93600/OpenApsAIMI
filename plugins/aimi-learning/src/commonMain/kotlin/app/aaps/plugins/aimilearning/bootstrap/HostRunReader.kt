// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.history.between
import app.aaps.plugins.aimilearning.sample.PendingSampleBuffer
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.max

/** Versions written on every bootstrap row. */
object BootstrapVersions {

    /** `reconstructionVersion` (spec 1 section 3.2). Raise it when a rule of the readers changes. */
    const val RECONSTRUCTION_VERSION = 1

    /**
     * `baselineFormulaVersion` of a bootstrap row that carries the proxy formula of spec 1 section
     * 3.6 (AIMI rows). Not 1: the native rows of both hosts already use 1 for their own baseline (the
     * host baseline version, spec 6 section 3.1, A2), and the two must never look the same.
     */
    const val PROXY_BASELINE_FORMULA_VERSION = 0

    /**
     * `baselineFormulaVersion` of an OpenAPS SMB bootstrap row: the exact host baseline
     * (insulinReq / 2 before the caps, or 0.0), rebuilt from the stored run (decision of 2026-11-22).
     * Must always be equal to `SmbMlTick.HOST_BASELINE_VERSION` in `:plugins:aps`: when the host raises
     * its version, [SmbRunReader] must change too, and this value with it.
     */
    const val OPENAPS_SMB_HOST_BASELINE_VERSION = 1
}

/**
 * Reads one stored run of one host into a [RebuiltTick] (spec 1 section 3.3, spec 6 section 5.1).
 * Every host has its own reader, because each host writes its own JSON classes; the parts that are
 * the same for every host are here. Pure: [read] never throws and never invents a value.
 *
 * The production writer leaves out a field that has its default value (kotlinx `encodeDefaults` is
 * off). So when the glucose status, the meal data or the IOB object exists, a missing `delta`,
 * `mealCOB` or `iob` means the default value 0.0, the same value `fromDb` would give back.
 */
abstract class HostRunReader(val hostId: String) {

    /** The JSON objects of one run. [result] is always there; the others can be null. */
    protected class RunJson(
        val result: JsonObject,
        val glucoseStatus: JsonObject?,
        val profile: JsonObject?,
        val meal: JsonObject?,
        val autosens: JsonObject?,
        val iobNow: JsonObject?,
    )

    /** The ISF this host really used for the dose of the run, or null when it cannot be known. */
    protected abstract fun sensUsed(run: RunJson): Double?

    /** The +30 min point of the curve that gave eventualBG, and that curve. Null when it cannot be known. */
    protected abstract fun prediction(run: RunJson, eventualBgMgdl: Double?): Pair<Double?, RebuiltPredCurve?>

    /** The SMB interval of the run, in minutes, or null. */
    protected abstract fun smbIntervalMin(run: RunJson): Int?

    /** The baseline of a row and its `baselineFormulaVersion`, or the proof that it cannot be rebuilt. */
    protected sealed interface BaselineRead {

        /** [smbU] null means "unknown" (a missing input of the proxy formula). */
        data class Known(val smbU: Double?, val formulaVersion: Int) : BaselineRead

        /** The host baseline cannot be rebuilt exactly: the run gives no row ([RejectReason.NO_EXACT_HOST_BASELINE]). */
        data object NotExact : BaselineRead
    }

    /**
     * The baseline of the row. Default: the proxy formula ([proxyBaseline]) with
     * [BootstrapVersions.PROXY_BASELINE_FORMULA_VERSION]. A host whose own baseline can be rebuilt
     * exactly returns it with its host baseline version, or [BaselineRead.NotExact].
     */
    protected open fun readBaseline(run: RunJson, eventualBgMgdl: Double?, targetBgMgdl: Double?, sensMgdlPerU: Double?): BaselineRead =
        BaselineRead.Known(proxyBaseline(eventualBgMgdl, targetBgMgdl, sensMgdlPerU), BootstrapVersions.PROXY_BASELINE_FORMULA_VERSION)

    /** What the ML plugin did on the run. Default: nothing (a host whose runs never log a plugin answer). */
    protected open fun mlUse(run: RunJson): RebuiltMlUse = RebuiltMlUse.None

    /**
     * The label of a run that has no `units` field. Null means "unknown" (the row stays out of the
     * corpus). A host whose writer leaves `units` out when it decides no SMB returns 0.0 here.
     */
    protected open fun labelWithoutUnits(run: RunJson): Double? = null

    /**
     * Rebuilds the run. [history] must hold the readings and the profile switches around the run
     * (the window of `HistoryWindow.forTicks`): they give the deltas when the glucose status is
     * missing, the end of insulin action and the outcome.
     */
    fun read(run: StoredApsRun, history: TreatmentHistory): ReadResult {
        val result = ApsJson.objectOf(run.resultJson) ?: return ReadResult.Rejected(RejectReason.NO_RESULT_JSON)
        val json = RunJson(
            result = result,
            // A status without a readable glucose cannot be decoded by the production class either.
            glucoseStatus = ApsJson.objectOf(run.glucoseStatusJson)?.takeIf { it.finiteDouble("glucose") != null },
            profile = ApsJson.objectOf(run.profileJson),
            meal = ApsJson.objectOf(run.mealDataJson),
            autosens = ApsJson.objectOf(run.autosensDataJson),
            iobNow = ApsJson.arrayOf(run.iobDataJson)?.firstOrNull() as? JsonObject,
        )
        val tick = run.timestamp
        val status = json.glucoseStatus

        // BG: the glucose status the run used, else the result, else a stored reading within 2.5 min.
        val nearReading = nearestReading(history, tick)
        val bgFromRun = status?.finiteDouble("glucose") ?: result.finiteDouble("bg")
        val bg: Double
        val bgTimestamp: Long
        if (bgFromRun != null) {
            bg = bgFromRun
            bgTimestamp = status?.long("date")?.takeIf { it > 0L } ?: tick
        } else {
            val reading = nearReading ?: return ReadResult.Rejected(RejectReason.NO_BG)
            bg = reading.valueMgdl
            bgTimestamp = reading.timestamp
        }

        val deltas = if (status != null) {
            Deltas(status.withDefault("delta"), status.withDefault("shortAvgDelta"), status.withDefault("longAvgDelta"))
        } else {
            RecalcDeltas.compute(history.glucose, tick)
        }

        val profile = json.profile
        val eventual = result.finiteDouble("eventualBG")
        val target = result.finiteDouble("targetBG") ?: profile?.finiteDouble("target_bg")
        val sens = sensUsed(json)?.takeIf { it > 0.0 }
        val baseline = when (val read = readBaseline(json, eventual, target, sens)) {
            is BaselineRead.Known -> read
            BaselineRead.NotExact -> return ReadResult.Rejected(RejectReason.NO_EXACT_HOST_BASELINE)
        }
        val (predBg30, predCurve) = prediction(json, eventual)
        val outcome = outcome(history, tick)
        val local = RunLocalTime.of(tick, run.utcOffset)

        return ReadResult.Rebuilt(
            RebuiltTick(
                apsResultId = run.id,
                hostId = hostId,
                timestamp = tick,
                utcOffset = run.utcOffset,
                bgMgdl = bg,
                bgTimestampMs = bgTimestamp,
                deltaMgdl5m = deltas.delta,
                shortAvgDeltaMgdl5m = deltas.shortAvgDelta,
                longAvgDeltaMgdl5m = deltas.longAvgDelta,
                iobU = json.iobNow?.withDefault("iob") ?: result.finiteDouble("IOB"),
                cobG = json.meal?.withDefault("mealCOB") ?: result.finiteDouble("COB"),
                targetBgMgdl = target,
                sensUsedMgdlPerU = sens,
                sensitivityRatio = result.finiteDouble("sensitivityRatio") ?: json.autosens?.withDefault("ratio", 1.0),
                hourOfDay = local.hour,
                isWeekend = if (local.isWeekend) 1 else 0,
                profileIsfMgdlPerU = profile?.finiteDouble("sens"),
                profileIcGPerU = profile?.finiteDouble("carb_ratio"),
                profileBasalUPerH = profile?.finiteDouble("current_basal"),
                insulinEndHours = history.profileAt(tick)?.insulinEndHours?.takeIf { it.isFinite() && it > 0.0 },
                eventualBgMgdl = eventual,
                predBg30Mgdl = predBg30,
                predCurve = predCurve,
                baselineSmbU = baseline.smbU,
                baselineFormulaVersion = baseline.formulaVersion,
                adjustmentCapU = baseline.smbU?.let { AdjustmentCap.stage0(it) },
                maxIobU = profile?.finiteDouble("max_iob"),
                smbIntervalMin = smbIntervalMin(json),
                labelSmbU = if (result.has("units")) result.rawDouble("units") ?: Double.NaN else labelWithoutUnits(json),
                labelPresent = result.has("units") || labelWithoutUnits(json) != null,
                outcomeBg30Mgdl = outcome?.first,
                outcomeTimestampMs = outcome?.second,
                deltasRecalculated = status == null,
                mlUse = mlUse(json),
            )
        )
    }

    /**
     * The real CGM reading nearest to tick + 30 min, accepted only in [+20, +45] min, the earlier one
     * on a tie (spec 1 section 3.8). Same rule and same code as the native capture
     * ([PendingSampleBuffer]), and the same anchor: the time of the run. Null when there is none:
     * an outcome is never invented.
     */
    private fun outcome(history: TreatmentHistory, tickMs: Long): Pair<Double, Long>? {
        val buffer = PendingSampleBuffer<Unit>(capacity = 1)
        buffer.add(tickMs, Unit)
        val window = history.glucose.between(tickMs + PendingSampleBuffer.OUTCOME_MIN_MS, tickMs + PendingSampleBuffer.OUTCOME_MAX_MS) { it.timestamp }
        for (reading in window) buffer.offerReading(reading.timestamp, reading.valueMgdl)
        val resolved = buffer.drainResolved(tickMs + PendingSampleBuffer.OUTCOME_MAX_MS + 1).singleOrNull() ?: return null
        val bg = resolved.outcomeBgMgdl ?: return null
        val at = resolved.outcomeTimestampMs ?: return null
        return bg to at
    }

    private fun nearestReading(history: TreatmentHistory, tickMs: Long): GlucoseEntry? =
        history.glucose.between(tickMs - NEAR_READING_MS, tickMs + NEAR_READING_MS) { it.timestamp }
            .filter { it.valueMgdl.isFinite() && it.valueMgdl > 0.0 }
            .minByOrNull { abs(it.timestamp - tickMs) }

    /** A field with a default value in the production class: missing means [default], NaN means unknown. */
    protected fun JsonObject.withDefault(key: String, default: Double = 0.0): Double? =
        if (containsKey(key)) finiteDouble(key) else default

    companion object {

        const val NEAR_READING_MS = 150_000L

        /**
         * `BASELINE_FORMULA_V1` of spec 1 section 3.6, with the ISF the host used:
         * max(0, (eventualBG - target) / ISF). Null when one input is missing or the ISF is not positive.
         * No max SMB, no rounding: the bound of the past is not known.
         */
        fun proxyBaseline(eventualBgMgdl: Double?, targetBgMgdl: Double?, sensMgdlPerU: Double?): Double? {
            if (eventualBgMgdl == null || targetBgMgdl == null || sensMgdlPerU == null || sensMgdlPerU <= 0.0) return null
            return max(0.0, (eventualBgMgdl - targetBgMgdl) / sensMgdlPerU)
        }
    }
}

/** Local hour and weekend of a time, from its stored UTC offset (spec 1 section 3.3, F14 and F15). */
internal class RunLocalTime(val hour: Int, val isWeekend: Boolean) {

    companion object {

        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 24 * HOUR_MS

        fun of(timestampMs: Long, utcOffsetMs: Long): RunLocalTime {
            val local = timestampMs + utcOffsetMs
            val hour = (local.mod(DAY_MS) / HOUR_MS).toInt()
            // Day 0 (1970-01-01) was a Thursday. With +3, Monday is 0 and Sunday is 6.
            val dayOfWeek = (local.floorDiv(DAY_MS) + 3).mod(7L)
            return RunLocalTime(hour, dayOfWeek >= 5L)
        }
    }
}
