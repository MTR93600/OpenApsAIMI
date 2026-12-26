// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.DAY_MS
import kotlin.math.ceil

/**
 * How the training would keep and cut the labelled rows, the same way as steps 2 and 8 of the
 * kernel (`rust/aimi-ml/aimi-ml-train/src/pipeline.rs`), before the kernel is called.
 *
 * Step 2 (spec 7 D7-17): the regime of the newest row is the current regime. A row of an older
 * regime marked incoherent is left out. A row less than [TrainRunConstants.WASHOUT_HOURS] after a
 * regime change is left out. Every other row of an older regime is kept, for training only.
 *
 * Step 8: the kernel keeps the last [TrainRunConstants.HELDOUT_DAYS] days of the current regime for
 * the promotion check (older rows in those days are not used), drops [TrainRunConstants.PURGE_ROWS]
 * rows before them, and cuts the current regime in blocks of [TrainRunConstants.BLOCK_ROWS] rows:
 * every [TrainRunConstants.VALIDATION_BLOCK_MODULO]th block is validation, the others are training.
 * The kept rows of older regimes join the training, at most [TrainRunConstants.OLD_REGIME_CAP_PERCENT]
 * of it. When that still gives too few validation rows, every 4th, then every 3rd block is tried
 * ([TrainRunConstants.MIN_VALIDATION_BLOCK_MODULO]). It needs [TrainRunConstants.MIN_TRAIN_ROWS]
 * training rows and [TrainRunConstants.MIN_VALIDATION_ROWS] validation rows. So 2000 rows are not
 * enough: about 14 days of data are needed (7 days to learn and check, 7 days kept aside).
 *
 * The kernel also drops rows of its own (values out of range and more), so a split that is [enough]
 * here can still be refused by the kernel. A split that is not [enough] here is always refused by it.
 *
 * @property heldoutRows rows of the current regime in the last 7 days, kept for the promotion check
 * @property trainRows rows the model would learn from, older regimes included
 * @property validationRows rows that would check the model during the training
 * @property enough true when [trainRows], [validationRows] and the number of rows reach the minimums
 * @property missingRows rows that still have to be older than the 7 days kept aside; 0 when [enough]
 * @property readyAtMs when [missingRows] are expected to be there, at the rate of the recent rows;
 *   null when [enough], or when the rate is not known
 * @property oldRegimeTrainRows rows of older coherent regimes in [trainRows]
 * @property oldRegimeLeftOutRows rows of older regimes left out: incoherent, over the cap, or inside
 *   the held-out days
 * @property washoutRows rows left out because they came less than 6 hours after a regime change
 * @property currentRegimeSinceMs time of the first row of the current regime when an older regime is
 *   in the window, else null
 * @property regimeCount how many regimes the window holds, 1 when the profile never changed enough
 * @property currentRegimeRows labelled rows of the current regime, before any cut
 */
data class TrainingSplit(
    val heldoutRows: Int,
    val trainRows: Int,
    val validationRows: Int,
    val enough: Boolean,
    val missingRows: Int,
    val readyAtMs: Long?,
    val oldRegimeTrainRows: Int = 0,
    val oldRegimeLeftOutRows: Int = 0,
    val washoutRows: Int = 0,
    val currentRegimeSinceMs: Long? = null,
    val regimeCount: Int = 1,
    val currentRegimeRows: Int = 0,
) {

    companion object {

        /** Above this many missing rows the search stops: more than 2 months of a 1-minute sensor. */
        private const val MAX_MISSING_ROWS = 200_000

        private const val HOUR_MS = 60 * 60_000L

        /**
         * The split of the labelled rows at [timesMs] (sorted, oldest first) for a run that ends at
         * [tEndMs]. [native] tells for each row whether it was recorded live; when there are enough
         * live rows, the kernel keeps only live rows for validation (rows that are not live are then
         * dropped, not trained on). Null [native]: every row is live. [regimeIds] and [incoherent]
         * give the regime of each row and whether it is marked incoherent; null: one regime.
         */
        fun estimate(
            timesMs: LongArray,
            tEndMs: Long,
            native: BooleanArray? = null,
            regimeIds: IntArray? = null,
            incoherent: BooleanArray? = null,
        ): TrainingSplit {
            val n = timesMs.size
            require(native == null || native.size == n) { "one native flag per row" }
            require(regimeIds == null || regimeIds.size == n) { "one regime id per row" }
            require(incoherent == null || incoherent.size == n) { "one incoherent flag per row" }
            val isNative: (Int) -> Boolean = { index -> native == null || native[index] }

            // Step 2: regime events on every row, then the rows kept.
            val current = regimeIds?.lastOrNull()
            val washoutMs = TrainRunConstants.WASHOUT_HOURS * HOUR_MS
            var lastEventMs: Long? = null
            var washout = 0
            var incoherentRows = 0
            var currentSince: Long? = null
            var sawOlder = false
            val kept = ArrayList<Int>(n)
            for (i in 0 until n) {
                if (regimeIds != null && i > 0 && regimeIds[i] != regimeIds[i - 1]) lastEventMs = timesMs[i]
                val isCurrent = regimeIds == null || regimeIds[i] == current
                if (!isCurrent) sawOlder = true
                if (isCurrent && sawOlder && currentSince == null) currentSince = timesMs[i]
                when {
                    incoherent != null && incoherent[i]                  -> incoherentRows++
                    lastEventMs.let { it != null && timesMs[i] < it + washoutMs } -> washout++
                    else                                                 -> kept += i
                }
            }
            val isCurrentRow: (Int) -> Boolean = { index -> regimeIds == null || regimeIds[index] == current }
            val regimeCount = regimeIds?.distinct()?.size ?: 1
            val currentRegimeRows = if (regimeIds == null) n else regimeIds.count { it == current }

            // Step 8.
            val heldoutStart = tEndMs - TrainRunConstants.HELDOUT_DAYS * DAY_MS
            val before = kept.filter { timesMs[it] <= heldoutStart }
            val heldoutWindow = kept.filter { timesMs[it] > heldoutStart }
            val heldout = heldoutWindow.count(isCurrentRow)
            val oldInHeldoutWindow = heldoutWindow.size - heldout
            val nativeCount = kept.count(isNative)
            val nativeValidation = nativeCount >= TrainRunConstants.MIN_NATIVE_FOR_NATIVE_VALIDATION
            val now = split(before, 0, isNative, isCurrentRow, nativeValidation)
            val enough = now.isEnough() && kept.size >= TrainRunConstants.MIN_LABELLED_ROWS
            val oldLeftOut = incoherentRows + oldInHeldoutWindow + now.oldCapped
            if (enough) {
                return TrainingSplit(
                    heldout, now.train, now.validation, enough = true, missingRows = 0, readyAtMs = null,
                    oldRegimeTrainRows = now.oldTrain, oldRegimeLeftOutRows = oldLeftOut, washoutRows = washout, currentRegimeSinceMs = currentSince,
                    regimeCount = regimeCount, currentRegimeRows = currentRegimeRows,
                )
            }
            // New rows are recorded live, in the current regime: they come after the rows there are now.
            var more = 0
            while (more < MAX_MISSING_ROWS) {
                more++
                val next = split(before, more, isNative, isCurrentRow, nativeValidation)
                if (next.isEnough() && kept.size + more >= TrainRunConstants.MIN_LABELLED_ROWS) break
            }
            val rate = rowsPerDay(timesMs, tEndMs)
            // A row is usable only once it sits BEFORE the held-out cut, and it takes HELDOUT_DAYS to
            // get there. So the pool does not grow at the recording rate: it grows as the rows already
            // inside the window cross the cut, and only then at the recording rate.
            //
            // Counting `more / rate` straight from now - which is what this did - assumed a new row was
            // usable the moment it was written. On a steady phone with an old regime the two agree,
            // because rows cross the cut as fast as they are written. They part company exactly when it
            // matters: right after a profile change the window holds the whole current regime, nothing
            // has crossed yet, and the old formula answered "tomorrow" where the truth was weeks.
            val heldoutByAge = heldoutWindow.sortedBy { timesMs[it] }
            val readyAt = when {
                more >= MAX_MISSING_ROWS                 -> null
                // The rows that will cross the cut are already recorded: the date is when the one that
                // completes the pool crosses, which is its own time plus the held-out span.
                more <= heldoutByAge.size                -> timesMs[heldoutByAge[more - 1]] + TrainRunConstants.HELDOUT_DAYS * DAY_MS
                // The window runs dry first; the rest has to be recorded, then cross in its turn.
                rate == null || rate <= 0.0              -> null
                else                                     -> tEndMs + TrainRunConstants.HELDOUT_DAYS * DAY_MS +
                    ceil((more - heldoutByAge.size) / rate * DAY_MS).toLong()
            }
            return TrainingSplit(
                heldout, now.train, now.validation, enough = false, missingRows = more, readyAtMs = readyAt,
                oldRegimeTrainRows = now.oldTrain, oldRegimeLeftOutRows = oldLeftOut, washoutRows = washout, currentRegimeSinceMs = currentSince,
                regimeCount = regimeCount, currentRegimeRows = currentRegimeRows,
            )
        }

        /**
         * The kernel split of the kept rows [before] the held-out days, plus [extra] live rows of the
         * current regime after them. With rows of an older regime and too few validation rows, a
         * smaller validation modulo is tried, as the kernel does.
         */
        private fun split(before: List<Int>, extra: Int, isNative: (Int) -> Boolean, isCurrent: (Int) -> Boolean, nativeValidation: Boolean): Counts {
            val total = before.size + extra
            val purge = minOf(total, TrainRunConstants.PURGE_ROWS)
            val rest = total - purge
            // Older regimes come first in time: they are a prefix of the rows.
            var old = 0
            while (old < rest && old < before.size && !isCurrent(before[old])) old++
            val currentRows = rest - old
            // Index k of the current part -> live or not. Extra rows are live.
            val currentNative: (Int) -> Boolean = { k ->
                val index = old + k
                index >= before.size || isNative(before[index])
            }
            val oldNative: (Int) -> Boolean = { k -> k >= before.size || isNative(before[k]) }
            val configured = TrainRunConstants.VALIDATION_BLOCK_MODULO
            var chosen = blocks(currentRows, old, configured, currentNative, oldNative, nativeValidation)
            if (old > 0 && !chosen.isEnough() && configured > TrainRunConstants.MIN_VALIDATION_BLOCK_MODULO) {
                for (modulo in configured - 1 downTo TrainRunConstants.MIN_VALIDATION_BLOCK_MODULO) {
                    val candidate = blocks(currentRows, old, modulo, currentNative, oldNative, nativeValidation)
                    if (candidate.isEnough()) {
                        chosen = candidate
                        break
                    }
                }
            }
            return chosen
        }

        private fun blocks(
            currentRows: Int,
            old: Int,
            modulo: Int,
            isNative: (Int) -> Boolean,
            isNativeOld: (Int) -> Boolean,
            nativeValidation: Boolean,
        ): Counts {
            val block = TrainRunConstants.BLOCK_ROWS
            var currentTrain = 0
            var validation = 0
            var validationBlocks = 0
            // The older rows are blocked the same way, so a validation row of an older regime is
            // still separated from the train rows around it by a whole block. Mirrors the kernel's
            // OLD_REGIME_VALIDATION in `pipeline.rs`.
            var oldTrainPool = 0
            if (TrainRunConstants.OLD_REGIME_VALIDATION) {
                var start = 0
                var k = 0
                while (start < old) {
                    val end = minOf(start + block, old)
                    if (k % modulo == modulo - 1) {
                        validationBlocks++
                        for (index in start until end) if (!nativeValidation || isNativeOld(index)) validation++
                    } else {
                        oldTrainPool += end - start
                    }
                    start = end
                    k++
                }
            } else {
                oldTrainPool = old
            }
            var start = 0
            var k = 0
            while (start < currentRows) {
                val end = minOf(start + block, currentRows)
                if (k % modulo == modulo - 1) {
                    validationBlocks++
                    for (index in start until end) if (!nativeValidation || isNative(index)) validation++
                } else {
                    currentTrain += end - start
                }
                start = end
                k++
            }
            // The share rule `old <= currentTrain` is a MIXING rule, written for when both sides
            // exist. Right after a profile change the current regime has no train row at all before
            // the held-out cut, the share collapses to zero, and the rule stops being a cap and
            // becomes a ban on training. The floor at MIN_TRAIN_ROWS lets the older coherent rows
            // carry the bare minimum on their own, and nothing more. Mirrors the kernel.
            val cap = TrainRunConstants.OLD_REGIME_CAP_PERCENT
            val share = currentTrain * cap / (100 - cap)
            val oldTrain = minOf(oldTrainPool, maxOf(share, TrainRunConstants.MIN_TRAIN_ROWS))
            // What the cap excluded is the rest of the old TRAIN pool, not the old rows that went to
            // validation: those are used. The kernel reports it the same way (`old_capped`).
            return Counts(currentTrain + oldTrain, validation, validationBlocks, oldTrain, oldTrainPool - oldTrain)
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

    private class Counts(val train: Int, val validation: Int, val validationBlocks: Int, val oldTrain: Int, val oldCapped: Int) {

        fun isEnough() = train >= TrainRunConstants.MIN_TRAIN_ROWS &&
            validation >= TrainRunConstants.MIN_VALIDATION_ROWS &&
            validationBlocks > 0
    }
}
