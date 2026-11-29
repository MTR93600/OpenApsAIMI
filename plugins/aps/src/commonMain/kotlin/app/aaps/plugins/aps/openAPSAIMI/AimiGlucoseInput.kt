package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
import kotlin.math.abs

/**
 * What one AIMI tick knows about the glucose history: a copy of the bucketed glucose table of the
 * IOB calculator, taken by the caller of `determine_basal` one time, just before the tick, with
 * `DetermineBasalaimiSMB2.glucoseInputForTick`.
 *
 * The tick does not ask the glucose calculator or the glucose table anything. It reads this value,
 * so every stage of one tick sees the same rows, and a recorded tick can be run again with them. A
 * reading that arrives while the tick runs is seen by the next tick.
 *
 * The tick must not change a row.
 *
 * @property rows the bucketed glucose table, newest first. Each row is a copy, so a later change of
 * the table (a new reading, a smoothing pass) cannot reach the tick. It can be empty: no table, or
 * a table with no row, is not a failure. The tick then has no glucose status of its own, as before.
 * @property failure null for a good input. Not null when the caller could not copy the table: the
 * text says what failed, and the tick ends in a safe hold. See [failed].
 */
data class AimiGlucoseInput(
    val rows: List<InMemoryGlucoseValue>,
    val failure: String? = null,
) {

    /** The glucose of every row, newest first, with no row left out. */
    fun recentGlucose(): List<Float> = rows.map { it.recalculated.toFloat() }

    /**
     * The valid readings within [lookbackMinutes] of the newest row, newest first. The time of the
     * newest row is the reference, not the time of the tick. A row is left out when its raw value
     * is 39 or below, when it is a filled gap, or when its glucose is not a number above 39.
     */
    fun sinceMinutes(lookbackMinutes: Int): List<TimestampedBgSample> {
        if (rows.isEmpty()) return emptyList()
        val cutoff = rows.first().timestamp - lookbackMinutes * 60_000L
        return buildList {
            for (row in rows) {
                if (row.timestamp < cutoff) continue
                if (row.value <= 39 || row.filledGap) continue
                val bg = row.recalculated
                if (!bg.isFinite() || bg <= 39.0) continue
                add(TimestampedBgSample(timestampMs = row.timestamp, bgMgdl = bg))
            }
        }
    }

    /**
     * The lowest glucose (mg/dL) within [lookbackMinutes] of the newest row, or null when there is
     * no row, or no row in that time that is valid (raw value above 39 and not a filled gap). The
     * time of the newest row is the reference, not the time of the tick.
     */
    fun minInLastMinutesOrNull(lookbackMinutes: Int): Double? {
        if (rows.isEmpty()) return null
        val cutoff = rows.first().timestamp - lookbackMinutes * 60_000L
        var minVal = Double.MAX_VALUE
        for (row in rows) {
            if (row.timestamp < cutoff) continue
            if (row.value <= 39 || row.filledGap) continue
            val v = row.recalculated
            if (v < minVal) minVal = v
        }
        return if (minVal == Double.MAX_VALUE) null else minVal
    }

    /**
     * At most [count] glucose values, newest first, one per 5 minutes. It stops at the first row
     * that is not valid or that is not 5 minutes (give or take 90 seconds) before its neighbour, so
     * a short result means the history is not clean.
     */
    fun cleanNewestFirst(count: Int): List<Double> {
        val clean = ArrayList<Double>(count)
        var previousTs = 0L
        for (row in rows) {
            if (row.value <= 39 || row.filledGap) break
            if (clean.isNotEmpty() && abs(previousTs - row.timestamp - 5 * 60_000L) > 90_000L) break
            clean.add(row.recalculated)
            previousTs = row.timestamp
            if (clean.size >= count) break
        }
        return clean
    }

    companion object {

        /**
         * The input made from [table], which is what `getBucketedDataTableCopy()` gave. Null (no
         * table yet) gives no rows, like an empty table: every reader of the tick treated the two
         * in the same way.
         */
        fun of(table: List<InMemoryGlucoseValue>?): AimiGlucoseInput = AimiGlucoseInput(rows = table?.map { it.copy() } ?: emptyList())

        /**
         * The input of a caller that could not copy the table. It is not "no rows": the tick must
         * not go on as if the glucose history were only empty. The tick throws on it at its start
         * and ends in its safe hold, as when the failed read was inside the tick.
         *
         * @param cause what failed, for the log and the reason of the safe hold.
         */
        fun failed(cause: String): AimiGlucoseInput = AimiGlucoseInput(rows = emptyList(), failure = cause)
    }
}
