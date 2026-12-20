package app.aaps.plugins.aps.openAPSAIMI.ml

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt4

/**
 * Small in-memory queue that holds SMB training rows until their outcome can be observed.
 *
 * Why it exists: the SMB model is trained on the `smbGiven` column, which is the dose that was
 * really delivered. That column says nothing about **where** the dose came from, and nothing about
 * what happened next. Measured on 26 days, about four units in ten leave with the model output at
 * zero, so the model learns to copy the safety net roughly one time in two.
 *
 * This class does not change the label, the training filter or the model input vector. It only
 * carries five origin fields plus one delayed outcome field to the end of each CSV row, so the
 * question can be answered offline.
 *
 * Two things happen with a delay, so a row cannot be written at the moment it is built:
 *  - the origin fields are only complete at the end of the tick, when the binding trace is built;
 *  - the realised glucose is only known about half an hour later.
 *
 * The row therefore waits here and is written once its outcome window has passed. A row whose
 * outcome never arrives inside the window is still written, but with an **empty** outcome field:
 * an empty field must never be read as a value, and a stale reading must never be written as if it
 * were the outcome. This mirrors `BasalNeuralLearner.fillRealisedOutcomes`, which leaves a sample
 * unrealised rather than labelling it with an old value.
 *
 * Source: `origin/dev_OAPSAIMI` @ `c5db5a0333` (file SHA `c81be0e456`, introduced `7f8aa0109c`,
 * `smbMpcRequestedU` added `db21308e6c`). Study wiring: commonMain class + tick `private val`
 * (one consumer, like [app.aaps.plugins.aps.openAPSAIMI.ISF.ObservedSensitivityMeter]). KMP
 * adaptation only: [AapsLock] instead of `@Synchronized` (`@Synchronized` is JVM-only),
 * `kotlin.collections.ArrayDeque` instead of `java.util.ArrayDeque`, [aimiFmt4] / [aimiFmt1]
 * instead of `String.format(Locale.US)`. Clinical formulas, horizons, and column order are
 * unchanged. No File I/O here — drain returns rendered rows; the tick appends them through the
 * existing `oapsaimiML2_records.csv` writer.
 *
 * ⚠️ ASYNC IMPACT: [AapsLock] around enqueue / stamp / fill / drain. Same monitor contract as
 * the reference `@Synchronized` methods. No coroutines, no shared Metro singleton.
 */
internal class SmbTrainingRowBuffer(
    private val maxPendingRows: Int = MAX_PENDING_ROWS,
) {

    /**
     * One CSV row waiting for its label, its origin stamp and its outcome.
     *
     * The row is stored in two halves because the label sits between them and is bound late. See
     * [deliveredUnits]. [valuesHead] is everything up to but not including the label, [valuesTail]
     * everything after it; neither carries the trailing newline.
     */
    internal data class PendingRow(
        val timestampMs: Long,
        val valuesHead: String,
        val valuesTail: String,
        /**
         * The dose really delivered on this tick, in U, stamped at the end of the tick.
         *
         * This is the training label. It used to be written when the row was built, inside the SMB
         * executor, which is BEFORE every floor, cap and guard has run, so the column named "the
         * dose that was really delivered" held the value before capping.
         *
         * `null` means the dose of that tick is UNKNOWN, and the row is then rendered with an empty
         * label that the trainer drops. It does NOT mean "nothing was given": a tick that ran and
         * chose to give nothing is stamped with `0.0`, because "here nothing was needed" is half of
         * what the model has to learn. Writing an empty cell for those ticks hid about one row in
         * eleven from the trainer.
         */
        var deliveredUnits: Double? = null,
        var smbModelU: Double? = null,
        var smbFloorU: Double? = null,
        /**
         * How much of the decided dose never reached the pump, in U, and the stage that took it.
         *
         * The label of this corpus is the **delivered** dose. That is the right label for "what
         * happened", and the wrong one for "what was needed": a tick where a cap refused the dose
         * is recorded as a tick where nothing was wanted. Measured on one phone over 2026-12-05 to
         * 2026-12-20, the median recorded dose falls as glucose rises - 0.17 U at 100-140 mg/dL,
         * 0.05 U at 180-220, 0.04 U above 220 - and on 299 rows above 180 the MPC had asked a
         * median 0.34 U while the row records 0.00. A model trained on that learns that
         * hyperglycaemia asks for nothing, and the loop then delivers nothing, which writes the
         * same row again.
         *
         * These two columns do not change the label. They let the trainer **see** the censorship
         * and weigh or drop such rows, which it cannot do today.
         */
        var smbRefusedU: Double? = null,
        var smbRefusedBy: String? = null,
        var bindingStage: String? = null,
        var originOwner: String? = null,
        /** Solver request before the control barrier, in U. `null` means unknown, never zero. */
        var smbMpcRequestedU: Double? = null,
        var originStamped: Boolean = false,
        var bgRealisedAfter: Double? = null,
    )

    // Dedicated lock: @Synchronized is JVM-only. Same monitor contract as the reference methods.
    private val lock = AapsLock()

    private val pending = ArrayDeque<PendingRow>()

    /** Adds the row of the current tick. Oldest rows are dropped if the queue grows past its cap. */
    fun enqueue(timestampMs: Long, valuesHead: String, valuesTail: String) {
        lock.withLock {
            val row = PendingRow(timestampMs = timestampMs, valuesHead = valuesHead, valuesTail = valuesTail)
            // The origin of this tick may already be known: the row is queued late on a tick that
            // decided no dose. See [stampOrigin].
            applyHeldOrigin(row)
            pending.addLast(row)
            while (pending.size > maxPendingRows) pending.removeFirst()
        }
    }

    /**
     * Writes the training label on the row queued by the tick [tickKey].
     *
     * Called once per tick from the tick tail, where the delivered dose is final. Matching is on the
     * tick key for the same reason [stampOrigin] does it: a tick that queued no row of its own must
     * label nothing rather than label someone else's row.
     */
    fun stampDeliveredUnits(tickKey: Long, deliveredUnits: Double?) {
        lock.withLock {
            val row = pending.lastOrNull { it.timestampMs == tickKey && it.deliveredUnits == null } ?: return@withLock
            row.deliveredUnits = deliveredUnits
        }
    }

    /**
     * Records what the chain refused on this tick, and which stage took it.
     *
     * Observation only, next to the label and never instead of it. See `PendingRow.smbRefusedU`.
     *
     * @param decidedU the largest dose any stage of this tick held before the reductions.
     * @param deliveredU what reached the pump.
     * @param stage the stage that took the dose to zero, or the one that reduced it most.
     */
    fun stampRefusal(tickKey: Long, decidedU: Double?, deliveredU: Double?, stage: String?) {
        lock.withLock {
            val row = pending.lastOrNull { it.timestampMs == tickKey } ?: return@withLock
            if (decidedU == null || deliveredU == null) return@withLock
            if (!decidedU.isFinite() || !deliveredU.isFinite()) return@withLock
            val refused = decidedU - deliveredU
            if (refused <= REFUSAL_EPSILON_U) return@withLock
            row.smbRefusedU = refused
            row.smbRefusedBy = stage
        }
    }

    /**
     * The origin of a tick whose row did not exist yet when the origin was known.
     *
     * A row is queued from two places. The SMB executor queues it early, and only when it runs.
     * When no SMB was decided the row is queued late instead, by the catch-up in
     * `stageAndFlushSmbTrainingRow`, which runs **after** the point that knows the origin. The
     * stamp then found nothing and returned in silence.
     *
     * That silence was not uniform: it fell on the ticks that decided no dose, which is where
     * glucose is high and the model is quiet. Measured on one phone over 2026-12-05 to 2026-12-20,
     * 657 of the 1618 corpus rows above 180 mg/dL - 40 % - carried no origin at all, so nothing
     * could tell "nothing was needed" from "the loop asked and a cap refused". On 299 of those rows
     * the MPC had asked for a median 0.34 U and the row records 0.00.
     *
     * The origin is now held until the row appears. It is dropped if the row never comes.
     */
    private class PendingOrigin(
        val smbModelU: Double?,
        val smbFloorU: Double?,
        val bindingStage: String?,
        val originOwner: String?,
        val smbMpcRequestedU: Double?,
    )

    private var heldOriginTickKey: Long = 0L
    private var heldOrigin: PendingOrigin? = null

    /**
     * Stamps the five origin fields on the row queued by the tick [tickKey].
     *
     * Called at the end of the tick, from the single point every export path goes through. The match
     * is on the tick key and not on "the newest unstamped row": some ticks reach the export without
     * having queued a row, and some queue a row and then leave before the export, so the newest
     * unstamped row can belong to another tick. Writing one tick's origin on another tick's row
     * would be worse than writing nothing.
     *
     * A tick with no row **yet** no longer stamps nothing: the origin is held for that tick key and
     * applied by [enqueue] when the row arrives. See [PendingOrigin].
     */
    fun stampOrigin(
        tickKey: Long,
        smbModelU: Double?,
        smbFloorU: Double?,
        bindingStage: String?,
        originOwner: String?,
        smbMpcRequestedU: Double?,
    ) {
        lock.withLock {
            val row = pending.lastOrNull { it.timestampMs == tickKey && !it.originStamped }
            if (row == null) {
                heldOriginTickKey = tickKey
                heldOrigin = PendingOrigin(smbModelU, smbFloorU, bindingStage, originOwner, smbMpcRequestedU)
                return@withLock
            }
            row.smbModelU = smbModelU
            row.smbFloorU = smbFloorU
            row.bindingStage = bindingStage
            row.originOwner = originOwner
            row.smbMpcRequestedU = smbMpcRequestedU
            row.originStamped = true
        }
    }

    /** Applies a held origin to a row that has just been queued for the same tick. */
    private fun applyHeldOrigin(row: PendingRow) {
        val held = heldOrigin ?: return
        if (heldOriginTickKey != row.timestampMs) return
        row.smbModelU = held.smbModelU
        row.smbFloorU = held.smbFloorU
        row.bindingStage = held.bindingStage
        row.originOwner = held.originOwner
        row.smbMpcRequestedU = held.smbMpcRequestedU
        row.originStamped = true
        heldOrigin = null
        heldOriginTickKey = 0L
    }

    /**
     * Fills [PendingRow.bgRealisedAfter] on rows that have reached the outcome horizon.
     *
     * `observedBg` is the glucose measured now, which is the realised outcome of a tick recorded
     * about [OUTCOME_HORIZON_MS] ago. Rows outside the acceptance window are left alone.
     */
    fun fillRealisedOutcomes(nowMs: Long, observedBg: Double) {
        lock.withLock {
            if (!observedBg.isFinite() || observedBg <= 0.0) return@withLock
            pending.forEach { row ->
                if (row.bgRealisedAfter != null) return@forEach
                val age = nowMs - row.timestampMs
                if (age in OUTCOME_HORIZON_MIN_MS..OUTCOME_HORIZON_MAX_MS) {
                    row.bgRealisedAfter = observedBg
                }
            }
        }
    }

    /**
     * Removes and renders every row whose outcome window has closed, oldest first.
     *
     * A row leaves with the outcome it got inside the window, or with an empty outcome field if it
     * got none. Rows still inside their window stay here.
     *
     * Every row is checked, not only the first one. The loop used to stop at the first row still in
     * its window, so one row with a time in the future (the phone clock went back) held every row
     * behind it until the queue cap pushed it out, about 64 ticks later. A row more than
     * [FUTURE_TOLERANCE_MS] in the future leaves at once with an empty outcome: its age cannot be
     * trusted, so any glucose matched to it later would be a wrong outcome.
     */
    fun drainWritableRows(nowMs: Long): List<String> =
        lock.withLock {
            val out = mutableListOf<String>()
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val row = iterator.next()
                val age = nowMs - row.timestampMs
                when {
                    age > OUTCOME_HORIZON_MAX_MS -> {
                        iterator.remove()
                        out.add(render(row))
                    }

                    age < -FUTURE_TOLERANCE_MS   -> {
                        iterator.remove()
                        out.add(render(row.copy(bgRealisedAfter = null)))
                    }
                }
            }
            out
        }

    /** Number of rows still waiting. Used by tests and by diagnostics. */
    fun pendingCount(): Int = lock.withLock { pending.size }

    /** Renders one row: the head, the late-bound label, the tail, then the six new fields. */
    internal fun render(row: PendingRow): String =
        row.valuesHead +
            "," + formatUnits(row.deliveredUnits) +
            "," + row.valuesTail +
            "," + formatUnits(row.smbModelU) +
            "," + formatUnits(row.smbFloorU) +
            "," + formatText(row.bindingStage) +
            "," + formatText(row.originOwner) +
            "," + formatGlucose(row.bgRealisedAfter) +
            "," + formatUnits(row.smbMpcRequestedU) +
            "," + formatUnits(row.smbRefusedU) +
            "," + formatText(row.smbRefusedBy)

    private fun formatUnits(value: Double?): String =
        value?.takeIf { it.isFinite() }?.let { aimiFmt4(it) } ?: ""

    private fun formatGlucose(value: Double?): String =
        value?.takeIf { it.isFinite() }?.let { aimiFmt1(it) } ?: ""

    /** Keeps the CSV grid intact: a separator or a line break inside a name would shift columns. */
    private fun formatText(value: String?): String =
        value?.replace(',', ';')?.replace('\n', ' ')?.replace('\r', ' ') ?: ""

    companion object {

        /** Column names added at the end of the `oapsaimiML2_records.csv` header, in write order. */
        val ADDED_COLUMN_NAMES: List<String> = listOf(
            "smbModelU",
            "smbFloorU",
            "smbBindingStage",
            "smbOriginOwner",
            "bgRealisedAfter",
            // Added last on purpose: a new column at the end leaves every existing column index
            // untouched, so an older parser reads the same cells it always did.
            "smbMpcRequestedU",
            // Same rule: appended, never inserted. See `PendingRow.smbRefusedU`.
            "smbRefusedU",
            "smbRefusedBy",
        )

        /** Delay after which a tick's outcome is considered observable. Same value as the basal head. */
        const val OUTCOME_HORIZON_MS = 30L * 60_000
        const val OUTCOME_HORIZON_MIN_MS = 20L * 60_000
        const val OUTCOME_HORIZON_MAX_MS = 45L * 60_000

        /**
         * A row stamped more than this after "now" comes from a clock that went back. It is written at
         * once with no outcome instead of waiting. A few minutes cover the normal jitter of the tick time.
         */
        const val FUTURE_TOLERANCE_MS = 5L * 60_000

        /** Below this a difference is rounding, not a refusal. One tenth of the smallest pump step. */
        const val REFUSAL_EPSILON_U = 0.005

        /** About four hours of five-minute ticks. A safety cap, not a working size. */
        const val MAX_PENDING_ROWS = 64
    }
}
