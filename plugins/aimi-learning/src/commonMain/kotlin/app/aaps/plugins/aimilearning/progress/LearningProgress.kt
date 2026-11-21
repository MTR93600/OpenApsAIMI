// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.progress

import kotlin.math.ceil

/**
 * The stage of the learning for one host, as the user sees it (spec 6 section 5 bis.2).
 *
 * In this version only [COLLECTING] can be reached. The model registry exists (package
 * `app.aaps.plugins.aimilearning.registry`, with the states SHADOW, READY and ACTIVE), but it is not
 * linked to this stage yet: nothing here reads the registry, so nothing can move a host to
 * [SHADOW], [READY] or [ACTIVE]. They exist so the screen and its texts are ready for the later
 * lots; nothing in the code sets them today, and [SlowPathProgress.of] always answers [COLLECTING].
 */
enum class LearningStage {

    /** Samples are recorded. No model, no dose change. */
    COLLECTING,

    /** A model is evaluated on every loop run without changing any dose. Not reachable yet. */
    SHADOW,

    /** A model passed every check; the user can choose to turn the adjustment on. Not reachable yet. */
    READY,

    /** The user turned the adjustment on. Not reachable yet. */
    ACTIVE
}

/** A real counter: what is done and what is needed. Never a percentage. [done] can be more than [needed]. */
data class ProgressCounter(val done: Int, val needed: Int) {

    val isMet: Boolean get() = done >= needed

    /** What is still missing, never below 0. */
    val remaining: Int get() = (needed - done).coerceAtLeast(0)
}

/**
 * The counts the progress rule reads, over one set of native samples of one host.
 * Same meaning as `MlSampleCounts` in core:interfaces (this module cannot see that type).
 */
data class CollectionCounts(
    val samples: Int,
    val usableSamples: Int,
    val dosedSamples: Int,
    val dosedOutsideMealSamples: Int,
    val collectionDays: Int,
)

/**
 * The progress of one host.
 * [nextStageEstimateMs] is an estimate, never a promise (spec 6 section 5 bis.2 point 3). It is
 * null when it cannot be computed: no recent sample, a counter with no progress in the recent
 * window, less than one day of data, or every collection target already reached (the next stage
 * does not exist in this version).
 */
data class HostProgress(
    val stage: LearningStage,
    val collectionDays: ProgressCounter,
    val usableSamples: ProgressCounter,
    val dosedSamples: ProgressCounter,
    val dosedOutsideMealSamples: ProgressCounter,
    val nextStageEstimateMs: Long?,
) {

    /** True when the four collection targets of the slow path are all reached. */
    val collectionTargetsMet: Boolean
        get() = collectionDays.isMet && usableSamples.isMet && dosedSamples.isMet && dosedOutsideMealSamples.isMet
}

/**
 * Progress of the slow path, for a user who starts from zero (spec 4 section 3, "voie lente 0 -> 1",
 * and spec 6 section 5 bis.2): at least [NEEDED_COLLECTION_DAYS] days of collection,
 * [NEEDED_USABLE_SAMPLES] usable samples and [NEEDED_DOSED_SAMPLES] dosed samples, of which
 * [NEEDED_DOSED_OUTSIDE_MEAL_SAMPLES] outside a meal: no meal signal in the 120 minutes before the
 * tick (spec 7 section 5; the database query decides, see `MlSampleCounts`).
 *
 * Reaching these targets does not start anything in this version: the training and the shadow
 * evaluation are not built yet.
 */
object SlowPathProgress {

    const val NEEDED_COLLECTION_DAYS = 7
    const val NEEDED_USABLE_SAMPLES = 2_000
    const val NEEDED_DOSED_SAMPLES = 50
    const val NEEDED_DOSED_OUTSIDE_MEAL_SAMPLES = 15

    const val DAY_MS = 24 * 60 * 60_000L

    /** The rate of progress is measured over the last 3 days (spec 6 section 5 bis.2 point 3). */
    const val RATE_WINDOW_MS = 3 * DAY_MS

    /** With less data than this, the rate means nothing and no date is given. */
    const val MIN_RATE_SPAN_MS = DAY_MS

    /**
     * [all] counts every native sample of the host, [recent] the ones taken at or after
     * `nowMs - RATE_WINDOW_MS`. [firstSampleMs] is the time of the first sample, null when there is none.
     */
    fun of(all: CollectionCounts, recent: CollectionCounts, firstSampleMs: Long?, nowMs: Long): HostProgress {
        val days = ProgressCounter(all.collectionDays, NEEDED_COLLECTION_DAYS)
        val usable = ProgressCounter(all.usableSamples, NEEDED_USABLE_SAMPLES)
        val dosed = ProgressCounter(all.dosedSamples, NEEDED_DOSED_SAMPLES)
        val outsideMeal = ProgressCounter(all.dosedOutsideMealSamples, NEEDED_DOSED_OUTSIDE_MEAL_SAMPLES)
        val progress = HostProgress(
            stage = LearningStage.COLLECTING,
            collectionDays = days,
            usableSamples = usable,
            dosedSamples = dosed,
            dosedOutsideMealSamples = outsideMeal,
            nextStageEstimateMs = null,
        )
        return progress.copy(nextStageEstimateMs = estimateEndOfCollectionMs(progress, recent, firstSampleMs, nowMs))
    }

    /**
     * Time when the last missing target should be reached at the rate of the recent window.
     * Each sample counter needs `remaining / rate`; the days counter needs at least one calendar day
     * per missing day, more when the recent window has days without samples. The slowest counter gives the date.
     */
    private fun estimateEndOfCollectionMs(progress: HostProgress, recent: CollectionCounts, firstSampleMs: Long?, nowMs: Long): Long? {
        if (progress.collectionTargetsMet) return null
        if (firstSampleMs == null || recent.samples <= 0) return null
        val spanMs = (nowMs - firstSampleMs).coerceAtMost(RATE_WINDOW_MS)
        if (spanMs < MIN_RATE_SPAN_MS) return null

        val waits = mutableListOf<Long>()
        if (!progress.collectionDays.isMet) {
            // A user who collects only on some days adds fewer days than calendar days pass.
            if (recent.collectionDays <= 0) return null
            val msPerDay = maxOf(DAY_MS, ceil(spanMs.toDouble() / recent.collectionDays).toLong())
            waits += progress.collectionDays.remaining * msPerDay
        }
        val sampleCounters = listOf(
            progress.usableSamples to recent.usableSamples,
            progress.dosedSamples to recent.dosedSamples,
            progress.dosedOutsideMealSamples to recent.dosedOutsideMealSamples,
        )
        for ((counter, recentDone) in sampleCounters) {
            if (counter.isMet) continue
            // No progress in the recent window: no honest date can be given.
            if (recentDone <= 0) return null
            waits += ceil(counter.remaining.toDouble() * spanMs / recentDone).toLong()
        }
        return nowMs + (waits.maxOrNull() ?: return null)
    }
}
