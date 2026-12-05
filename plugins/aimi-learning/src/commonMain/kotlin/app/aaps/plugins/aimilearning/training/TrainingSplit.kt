// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.DAY_MS
import kotlin.math.ceil

/**
 * How the training would cut the labelled rows, the same way as step 8 of the kernel
 * (`rust/aimi-ml/aimi-ml-train/src/pipeline.rs`), before the kernel is called.
 *
 * The kernel keeps the last [TrainRunConstants.HELDOUT_DAYS] days for the promotion check, drops
 * [TrainRunConstants.PURGE_ROWS] rows before them, and cuts the rest in blocks of
 * [TrainRunConstants.BLOCK_ROWS] rows: every [TrainRunConstants.VALIDATION_BLOCK_MODULO]th block is
 * validation, the others are training. It needs [TrainRunConstants.MIN_TRAIN_ROWS] training rows and
 * [TrainRunConstants.MIN_VALIDATION_ROWS] validation rows. So 2000 rows are not enough: about 14 days
 * of data are needed (7 days to learn and check, 7 days kept aside).
 *
 * The kernel also drops rows of its own (regime washout, values out of range and more), so a split
 * that is [enough] here can still be refused by the kernel. A split that is not [enough] here is
 * always refused by it.
 *
 * @property heldoutRows rows of the last 7 days, kept for the promotion check
 * @property trainRows rows the model would learn from
 * @property validationRows rows that would check the model during the training
 * @property enough true when [trainRows], [validationRows] and the number of rows reach the minimums
 * @property missingRows rows that still have to be older than the 7 days kept aside; 0 when [enough]
 * @property readyAtMs when [missingRows] are expected to be there, at the rate of the recent rows;
 *   null when [enough], or when the rate is not known
 */
data class TrainingSplit(
    val heldoutRows: Int,
    val trainRows: Int,
    val validationRows: Int,
    val enough: Boolean,
    val missingRows: Int,
    val readyAtMs: Long?,
) {

    companion object {

        /** Above this many missing rows the search stops: more than 2 months of a 1-minute sensor. */
        private const val MAX_MISSING_ROWS = 200_000

        /**
         * The split of the labelled rows at [timesMs] (sorted, oldest first) for a run that ends at
         * [tEndMs]. [native] tells for each row whether it was recorded live; when there are enough
         * live rows, the kernel keeps only live rows for validation (rows that are not live are then
         * dropped, not trained on). Null [native]: every row is live.
         */
        fun estimate(timesMs: LongArray, tEndMs: Long, native: BooleanArray? = null): TrainingSplit {
            require(native == null || native.size == timesMs.size) { "one native flag per row" }
            val heldoutStart = tEndMs - TrainRunConstants.HELDOUT_DAYS * DAY_MS
            val before = timesMs.count { it <= heldoutStart }
            val nativeCount = native?.count { it } ?: timesMs.size
            val nativeValidation = nativeCount >= TrainRunConstants.MIN_NATIVE_FOR_NATIVE_VALIDATION
            val isNative: (Int) -> Boolean = { index -> native == null || index >= native.size || native[index] }
            val now = split(before, nativeValidation, isNative)
            val enough = now.isEnough() && timesMs.size >= TrainRunConstants.MIN_LABELLED_ROWS
            val heldout = timesMs.size - before
            if (enough) return TrainingSplit(heldout, now.train, now.validation, enough = true, missingRows = 0, readyAtMs = null)
            // New rows are recorded live: they come after the rows there are now.
            var more = 0
            while (more < MAX_MISSING_ROWS) {
                more++
                val next = split(before + more, nativeValidation, isNative)
                if (next.isEnough() && timesMs.size + more >= TrainRunConstants.MIN_LABELLED_ROWS) break
            }
            val rate = rowsPerDay(timesMs, tEndMs)
            val readyAt = if (rate == null || more >= MAX_MISSING_ROWS) null else tEndMs + ceil(more / rate * DAY_MS).toLong()
            return TrainingSplit(heldout, now.train, now.validation, enough = false, missingRows = more, readyAtMs = readyAt)
        }

        /** The kernel split of the first [rows] rows before the held-out days. */
        private fun split(rows: Int, nativeValidation: Boolean, isNative: (Int) -> Boolean): Counts {
            val purge = minOf(rows, TrainRunConstants.PURGE_ROWS)
            val rest = rows - purge
            val block = TrainRunConstants.BLOCK_ROWS
            val modulo = TrainRunConstants.VALIDATION_BLOCK_MODULO
            var train = 0
            var validation = 0
            var validationBlocks = 0
            var start = 0
            var k = 0
            while (start < rest) {
                val end = minOf(start + block, rest)
                if (k % modulo == modulo - 1) {
                    validationBlocks++
                    for (index in start until end) if (!nativeValidation || isNative(index)) validation++
                } else {
                    train += end - start
                }
                start = end
                k++
            }
            return Counts(train, validation, validationBlocks)
        }

        /**
         * Labelled rows per day: those of the last 7 days when the rows go back that far, else all the
         * rows over the days they cover (at least one). Null when there is no row.
         */
        private fun rowsPerDay(timesMs: LongArray, tEndMs: Long): Double? {
            if (timesMs.isEmpty()) return null
            val days = TrainRunConstants.HELDOUT_DAYS
            val weekStart = tEndMs - days * DAY_MS
            val rate = if (timesMs.first() <= weekStart) {
                timesMs.count { it > weekStart }.toDouble() / days
            } else {
                val spanDays = maxOf(1.0, (tEndMs - timesMs.first()).toDouble() / DAY_MS)
                timesMs.size / spanDays
            }
            return rate.takeIf { it > 0.0 }
        }
    }

    private class Counts(val train: Int, val validation: Int, val validationBlocks: Int) {

        fun isEnough() = train >= TrainRunConstants.MIN_TRAIN_ROWS &&
            validation >= TrainRunConstants.MIN_VALIDATION_ROWS &&
            validationBlocks > 0
    }
}
