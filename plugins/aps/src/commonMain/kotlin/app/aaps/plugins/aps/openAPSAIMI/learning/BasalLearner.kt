package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.format.NumberFormatPlatform
import app.aaps.core.data.json.OrgJsonCompat.optDoubleCompat
import app.aaps.core.data.json.OrgJsonCompat.optLongCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.concurrent.Volatile
import app.aaps.core.data.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Multi-Scale Basal Learner
 * 
 * Replaces the old single-scale (1x/day) learner with a 3-tier approach:
 * - Short-term (30 min): Reacts to acute changes (stress, illness onset)
 * - Medium-term (6 hours): Captures intra-day patterns
 * - Long-term (24 hours): Structural adjustments based on TDD
 * 
 * Each tier uses exponentially weighted observations to prioritize recent data.
 */
@SingleIn(AppScope::class)
class BasalLearner @Inject constructor(
    private val log: AAPSLogger,
    private val storage: AimiStorage,
) {
    data class StatusSnapshot(
        val shortTermMultiplier: Double,
        val mediumTermMultiplier: Double,
        val longTermMultiplier: Double,
        val combinedMultiplier: Double,
        val shortBufferCount: Int,
        val mediumBufferCount: Int,
        val fastingSampleCount: Int,
        val shortUpdateCount: Long,
        val mediumUpdateCount: Long,
        val longUpdateCount: Long,
        val lastShortUpdate: Long,
        val lastMediumUpdate: Long,
        val lastLongUpdate: Long,
        val updatedAt: Long?,
    )

    private val path: AimiPath by lazy { storage.file(STATE_FILE_NAME) }

    // === Multi-Scale Multipliers ===
    var shortTermMultiplier = 1.0   // Updated every 30 min
        private set
    var mediumTermMultiplier = 1.0  // Updated every 6 hours
        private set
    var longTermMultiplier = 1.0    // Updated every 24 hours
        private set

    // === Timestamps for update scheduling ===
    private var lastShortUpdate = 0L
    private var lastMediumUpdate = 0L
    private var lastLongUpdate = 0L

    // === Accumulators for each scale ===
    private val shortTermBuffer = mutableListOf<TimestampedBg>()
    private val mediumTermBuffer = mutableListOf<TimestampedBg>()

    // === Legacy accumulators (for long-term, fasting-based) ===
    private var fastingSamples = 0
    private var fastingSlopeSum = 0.0
    private var fastingBgSum = 0.0

    // Incremented only from process(), which only runs from DetermineBasalAIMI2's basal-determination
    // tick. That tick is serialized by LoopPlugin's invokeMutex (no two loop ticks run concurrently,
    // and this class has no other caller of process()), so a plain increment on a @Volatile field is
    // safe: single writer, no lost updates. A lock would only add contention no reader needs.
    @Volatile private var shortUpdateCount = 0L
    @Volatile private var mediumUpdateCount = 0L
    @Volatile private var longUpdateCount = 0L

    // Published immutable snapshot: publishStatus() writes it whole, statusSnapshot() reads it
    // lock-free. Never null once the object exists: init() below calls publishStatus() before the
    // constructor returns, so no external caller can observe a null value.
    @Volatile private var statusRef: StatusSnapshot? = null

    // === Lot 4 — exclusion post-hypo ===
    /** Horodatage de la dernière hypo signalée par [onHypoDetected]. */
    private var lastHypoDetectedAt = 0L

    /** Observation only, see [countConverge]. Kept in the state file so two weeks of it survive a restart. */
    internal var convergeUpdates = 0L; private set
    internal var convergeAgainstLearner = 0L; private set
    internal var convergePulledUpU = 0.0; private set
    internal var convergePulledDownU = 0.0; private set
    /** Nombre d'échantillons écartés de l'apprentissage moyen/long depuis le démarrage (télémétrie). */
    private var postHypoExcludedSamples = 0L

    /**
     * How many ticks were dropped because the loop was not allowed to dose. Observation only, and a
     * number worth watching: one declared activity context was measured blocking 42 ticks in a row.
     * See the KDoc of the `insulinBlocked` parameter of [process].
     */
    internal var blockedSamples = 0L; private set

    // === Configuration ===
    companion object {
        /** The file that holds the state of this learner. The learner reads it at its start; the shell writes it. */
        const val STATE_FILE_NAME = "aimi_basal_learner.json"

        private const val SHORT_INTERVAL_MS = 30 * 60 * 1000L       // 30 minutes
        private const val MEDIUM_INTERVAL_MS = 6 * 60 * 60 * 1000L  // 6 hours
        private const val LONG_INTERVAL_MS = 24 * 60 * 60 * 1000L   // 24 hours

        private const val SHORT_WINDOW_MS = 2 * 60 * 60 * 1000L     // 2 hours of data
        private const val MEDIUM_WINDOW_MS = 24 * 60 * 60 * 1000L   // 24 hours of data

        private const val TAU_SHORT_MS = 30 * 60 * 1000.0           // 30 min half-life
        private const val TAU_MEDIUM_MS = 3 * 60 * 60 * 1000.0      // 3 hour half-life

        private const val ALPHA_SHORT = 0.25   // Fast EMA
        private const val ALPHA_MEDIUM = 0.15  // Moderate EMA
        private const val ALPHA_LONG = 0.10    // Slow EMA

        /**
         * Floor of the heuristic (H) basal multiplier. It is 0.70, and it is NOT the 0.80 of the learned
         * (N) channel (`BasalNeuralLearner.RUNTIME_BASAL_FLOOR`). The two floors mean different things and
         * are kept apart on purpose.
         *
         * Read this before trusting any "never below 0.80" claim: the blend keeps the smaller of the two
         * channels as soon as either one is defensive, so this 0.70 can still reach the pump. A multiplier
         * of exactly 0.70 on 100% of ticks was the field symptom on two patient devices 40 days apart, and
         * it stayed ambiguous because several mechanisms print that same number. `n_raw` and `n_source` in
         * the `adaptive_basal` block of AIMI_Decisions.jsonl are what separates them now.
         *
         * Whether H should floor at 0.80 like N is a therapy decision that needs field evidence. Do not
         * change this value as part of a documentation or clean-up change.
         */
        private const val CLAMP_MIN = 0.70
        private const val CLAMP_MAX = 2.0

        /**
         * Lot 4 — durée pendant laquelle les échantillons qui suivent une hypo sont écartés de
         * l'apprentissage moyen/long terme. Couvre le rebond (resucrage + contre-régulation) sans geler
         * durablement l'apprentissage.
         */
        private const val POST_HYPO_EXCLUSION_MS = 3 * 60 * 60 * 1000L // 3 h

        /**
         * Lot 4 — pas de retour au neutre appliqué à chaque mise à jour. Sans lui, `onHypoDetected`
         * (×0,90 sur le terme court) était **irréversible** sur glycémie calme : `updateShortTerm` pose
         * `adjustment = 1.0` quand `|weightedError| <= 0.5`, donc `ema(prev, prev, α) = prev`, un no-op
         * algébrique. Le motif existe déjà dans `UnifiedReactivityLearner` (convergence neutre F1).
         */
        private const val NEUTRAL_CONVERGENCE_STEP = 0.02
    }

    data class TimestampedBg(val timestamp: Long, val bg: Double, val delta: Double)

    init {
        load()
        publishStatus()
    }

    /**
     * Returns the combined multiplier from all three scales.
     * Weights: Short 40%, Medium 35%, Long 25%
     */
    fun getMultiplier(): Double {
        val combined = shortTermMultiplier * 0.40 +
                       mediumTermMultiplier * 0.35 +
                       longTermMultiplier * 0.25
        return combined.coerceIn(CLAMP_MIN, CLAMP_MAX)
    }

    /**
     * Main processing function. Called every 5 minutes from DetermineBasalAIMI2.
     *
     * @param nowMs the time of the tick. It is the time stamp of the observation, and the three update
     * intervals and the window after a low are counted from it. This function reads no clock.
     * @return the state to save: the whole new content of the state file. This function writes no
     * file. The caller gives the state to the shell, which writes it.
     */
    fun process(
        currentBg: Double,
        currentDelta: Double,
        tdd7Days: Double,
        tdd30Days: Double,
        /**
         * The window the slow arm may learn its baseline from. It is the NIGHT, and nothing else.
         *
         * It used to be `isNight && !anyMealActive`, and the meal part is read off the shape of a
         * glucose RISE, so the samples kept were the ones that did not rise. Measured 2026-12-28 on
         * one install: night ticks have a mean delta of -0.354, the filtered subset **-1.776**, five
         * times more negative. The arm needs a positive slope to raise the basal, from a sample
         * selected to be negative, and over 31 nights the filter alone was worth 9 points of basal
         * reduction (0.885 against 0.978). Night is a time; a meal detection is an outcome.
         */
        isBaselineWindow: Boolean,
        /**
         * True when the loop was not allowed to dose on this tick, so the glucose that follows says
         * nothing about whether the basal multiplier is right.
         *
         * Today the only such state is the exercise lockout of a declared activity context, which
         * turns SMB off and zeroes or caps the basal whatever the engine asked for.
         *
         * Why this had to exist. Measured on one install: a lockout that held for about three and a
         * half hours let no insulin reach the pump at all, and this class read the rise that
         * followed as evidence that the basal was too low. The medium arm's next update drew 48 % of
         * its weight from inside the lockout, which turned its branch from x0.94 (lower) into x1.12
         * (raise, the strongest one it has), and the arm then took that upward step for real.
         *
         * It is the same shape as the post-hypo window above, and for the same reason: a stretch of
         * glucose that moved for a cause other than the basal. The difference is that a lockout is
         * longer and the short arm cannot usefully react to it either - it has no dose to give - so
         * a blocked sample is kept out of ALL THREE arms, not only the medium and long ones.
         */
        insulinBlocked: Boolean,
        nowMs: Long,
    ): String {
        val now = nowMs
        val observation = TimestampedBg(now, currentBg, currentDelta)

        // 🧪 Lot 4 — fenêtre d'exclusion post-hypo.
        //
        // Un rebond qui suit une hypo (resucrage ou contre-régulation) est haut et montant : il prend la
        // branche `avgBg > 150 && weightedError >= -0.5 -> ×1,12` de [updateMediumTerm], et la fenêtre
        // moyenne (TAU_MEDIUM_MS = 3 h) le surpondère justement parce qu'il est récent. L'hypo elle-même
        // n'atteint que le terme court, à ×0,90 — soit ≈ -4 % sur la combinaison. Sans exclusion, chaque
        // hypo apprenait donc au moteur à doser **plus**.
        //
        // Les échantillons de la fenêtre sont écartés des buffers moyen/long ; le terme court continue de
        // les voir, car c'est lui qui doit réagir vite à l'hypo.
        val inPostHypoWindow = now - lastHypoDetectedAt < postHypoExclusionMs
        if (insulinBlocked) {
            // Nothing learns from this tick. See the KDoc of [insulinBlocked]: the dose was refused
            // by a rule outside this class, so the glucose that follows measures that rule, not the
            // basal. A long block empties the short buffer by its own two-hour prune, and
            // `updateShortTerm` then returns early, which is what we want.
            blockedSamples++
        } else {
            shortTermBuffer.add(observation)
            if (inPostHypoWindow) {
                postHypoExcludedSamples++
            } else {
                mediumTermBuffer.add(observation)
            }
        }

        // Prune old data
        pruneBuffer(shortTermBuffer, SHORT_WINDOW_MS, now)
        pruneBuffer(mediumTermBuffer, MEDIUM_WINDOW_MS, now)

        // === SHORT-TERM UPDATE (every 30 min) ===
        if (now - lastShortUpdate >= SHORT_INTERVAL_MS && shortTermBuffer.size >= 3) {
            updateShortTerm(now)
            lastShortUpdate = now
            shortUpdateCount++
        }

        // === MEDIUM-TERM UPDATE (every 6 hours) ===
        if (now - lastMediumUpdate >= MEDIUM_INTERVAL_MS && mediumTermBuffer.size >= 12) {
            updateMediumTerm(now)
            lastMediumUpdate = now
            mediumUpdateCount++
        }

        // === LONG-TERM UPDATE (every 24 hours, fasting-based) ===
        if (isBaselineWindow && currentBg > 70.0 && !inPostHypoWindow && !insulinBlocked) {
            fastingSamples++
            fastingSlopeSum += currentDelta
            fastingBgSum += currentBg
        }

        if (now - lastLongUpdate >= LONG_INTERVAL_MS) {
            updateLongTerm(tdd7Days, tdd30Days)
            lastLongUpdate = now
            longUpdateCount++
            // Reset fasting accumulators
            fastingSamples = 0
            fastingSlopeSum = 0.0
            fastingBgSum = 0.0
        }

        publishStatus(now)
        return stateText()
    }

    /**
     * Event-driven update: Force recalculation after hypo events.
     * Called externally when hypo is detected.
     *
     * @param nowMs the time of the tick that saw the low. The window after a low starts at it. This
     * function reads no clock.
     * @return the state to save, see [process].
     */
    fun onHypoDetected(nowMs: Long): String {
        log.info(LTag.AIMI, "BasalLearner: Hypo detected, reducing short-term multiplier")
        // Lot 4 — ouvre la fenêtre d'exclusion : le rebond qui suit ne doit pas entraîner à la hausse.
        lastHypoDetectedAt = nowMs
        shortTermMultiplier = (shortTermMultiplier * 0.90).coerceIn(CLAMP_MIN, CLAMP_MAX)
        publishStatus(nowMs)
        return stateText()
    }

    /**
     * Event-driven update: Force recalculation after persistent hyper.
     * Called externally when hyper > 180 for > 60 min.
     *
     * @param nowMs the time of the tick. The window after a low is counted from it. This function
     * reads no clock.
     * @return the state to save, see [process], or null when the event was left out and nothing changed.
     */
    fun onPersistentHyper(nowMs: Long): String? {
        // 🧪 Lot 4 — garde de cohérence : un rebond consécutif à une hypo est haut et montant, il peut
        // franchir le seuil d'hyper persistante alors qu'il est précisément l'artefact que la fenêtre
        // d'exclusion écarte de l'apprentissage. Le laisser passer ici rouvrirait par la porte
        // événementielle ce que [process] vient de fermer côté buffers.
        val now = nowMs
        if (now - lastHypoDetectedAt < postHypoExclusionMs) {
            log.info(LTag.AIMI, "BasalLearner: Persistent hyper ignored (post-hypo rebound window)")
            return null
        }
        log.info(LTag.AIMI, "BasalLearner: Persistent hyper detected, increasing short-term multiplier")
        shortTermMultiplier = (shortTermMultiplier * 1.10).coerceIn(CLAMP_MIN, CLAMP_MAX)
        publishStatus(now)
        return stateText()
    }

    /**
     * Lot 4 — rapproche un multiplicateur de 1.0 d'un pas borné à chaque mise à jour.
     *
     * Sans ce terme, une réduction posée par [onHypoDetected] ne se défaisait jamais sur glycémie calme :
     * [updateShortTerm] pose `adjustment = 1.0` quand `|weightedError| <= 0.5`, ce qui rend
     * `ema(prev, prev, α) = prev` — un no-op algébrique. Le multiplicateur restait donc bloqué sous 1.0
     * jusqu'à ce qu'une tendance montante apparaisse.
     *
     * Le pas se voulait inférieur à l'amplitude des branches d'apprentissage (×0,90 à ×1,12), pour
     * ramener vers le neutre sans jamais masquer un signal réel. **Il ne l'est pas vers le haut**, et
     * c'est ce que corrige [oneSidedConverge] : voir le calcul qui y est écrit.
     */
    /**
     * When true, [converge] only pulls a multiplier UP toward 1.0, and never holds one down.
     *
     * The step above was meant to be smaller than what the learner can produce. Downward that holds;
     * upward it does not. Every upward step this class can make is smaller than
     * [NEUTRAL_CONVERGENCE_STEP]:
     *
     * ```
     * short   ema(1.0, 1.0 x 1.05, 0.25) = 0.75 + 0.2625 = 1.0125    then -0.02 -> 1.0
     * medium  ema(1.0, 1.0 x 1.12, 0.15) = 0.85 + 0.1680 = 1.018     then -0.02 -> 1.0
     * ```
     *
     * The medium line is kept because it is the arithmetic that made the decision, but since
     * 2026-12-28 it is history: [converge] is applied to the SHORT arm only. The medium and long
     * arms do not call it, so this flag changes nothing for them. See [updateMediumTerm].
     *
     * so the gradual path returns exactly 1.0 however long the rising signal lasts, and the learner can
     * lower the basal but not raise it. Only `onPersistentHyper` gets above 1.0, because its x1.10 skips
     * this function; it then decays at 0.02 per 30-minute update, so about 2.5 h.
     *
     * The KDoc of [converge] states its purpose: a cut made by [onHypoDetected] must not last for ever.
     * That is a rule about coming back UP from below, and this flag keeps exactly that while dropping
     * the side effect.
     *
     * Measured with this class over a 44.9-day corpus, both runs fed the same input: the applied
     * multiplier `combine(H, N)` goes from 0.950 to 0.993 (+4.56 %), ticks above the profile basal from
     * 9 % to 41 %, and across 18 289 samples the largest fall is +0.000 - it never lowers anything.
     * **Not measured: any effect on glucose.** Set from `OApsAIMIBasalConvergeOneSided`, on by default.
     */
    internal var oneSidedConverge: Boolean = false

    /**
     * How long samples that follow a low are kept out of the medium and long learning, and
     * [onPersistentHyper] is refused. A bench seam only; the default is [POST_HYPO_EXCLUSION_MS].
     *
     * Measured on a 44.9-day corpus, so that nobody looks here again: the 3 h windows cover 21 % of the
     * time, but they refuse only 3 of 41 persistent-hyper events, and removing the guard altogether
     * moves the multiplier by +0.06 %. This guard is not what holds the learner down. Nothing else is
     * either, while [oneSidedConverge] is false: a bounded result does not improve with more data.
     */
    internal var postHypoExclusionMs: Long = POST_HYPO_EXCLUSION_MS

    /**
     * The pull to neutral. Called from [updateShortTerm] and from nowhere else.
     *
     * It belongs to the short arm because the short arm is the only one something else writes:
     * `onHypoDetected` multiplies it by 0.90 outside this function, and without the pull that cut
     * would never come back on calm glucose. The medium and long arms have no such cut to undo, and
     * the pull was larger than every step either of them can take, so it floored both at exactly
     * 1.0. They stopped calling this on 2026-12-28; see [updateMediumTerm] and [updateLongTerm].
     */
    private fun converge(value: Double): Double = if (oneSidedConverge && value > 1.0) value else when {
        value > 1.0 -> max(1.0, value - NEUTRAL_CONVERGENCE_STEP)
        value < 1.0 -> min(1.0, value + NEUTRAL_CONVERGENCE_STEP)
        else        -> value
    }

    /**
     * Counts what the pull to neutral did to what the learner asked for. Observation only: it changes
     * no multiplier and no dose.
     *
     * Why it exists. Measured on 2026-12-28 over 18 hours of one install: on 4 of 33 short updates the
     * learner asked to LOWER the multiplier and the value ROSE, once on a weighted error of -3.55,
     * because [NEUTRAL_CONVERGENCE_STEP] is larger than any single step the learner can make near 1.0.
     * Nothing recorded says so - the log line prints the result, never what was asked - and it took 18
     * hours of logs and a replay to see it. These counters make the next person see it in a day.
     *
     * The numbers are meant to answer one question that is NOT an engineering one: a separated safety
     * cut would have to be re-sized, and by how much is a decision for the person and their care team,
     * on data rather than on an opinion.
     *
     * @param before the value the learner produced, before the pull.
     * @param after the value really kept, after the pull and the clamp.
     * @param adjustment what the learner asked for on this update: above 1 to raise, below 1 to lower.
     */
    private fun countConverge(before: Double, after: Double, adjustment: Double) {
        convergeUpdates++
        val moved = after - before
        if (moved > 1e-9) convergePulledUpU += moved
        if (moved < -1e-9) convergePulledDownU += -moved
        val askedDown = adjustment < 1.0 && moved > 1e-9
        val askedUp = adjustment > 1.0 && moved < -1e-9
        if (askedDown || askedUp) convergeAgainstLearner++
    }

    // === Private Update Functions ===

    private fun updateShortTerm(now: Long) {
        if (shortTermBuffer.isEmpty()) return

        // Compute weighted average delta (temporal decay)
        val weightedError = computeWeightedError(shortTermBuffer, now, TAU_SHORT_MS)

        // Adjust multiplier based on error
        // Positive error (rising) → need more basal → increase multiplier
        // Negative error (dropping) → need less basal → decrease multiplier
        val adjustment = when {
            weightedError > 1.0 -> 1.05   // Rising → +5%
            weightedError > 0.5 -> 1.02   // Slightly rising → +2%
            weightedError < -1.0 -> 0.95  // Dropping → -5%
            weightedError < -0.5 -> 0.98  // Slightly dropping → -2%
            else -> 1.0                   // Stable
        }

        val newValue = shortTermMultiplier * adjustment
        val wanted = ema(shortTermMultiplier, newValue, ALPHA_SHORT)
        shortTermMultiplier = converge(wanted).coerceIn(CLAMP_MIN, CLAMP_MAX)
        countConverge(wanted, shortTermMultiplier, adjustment)

        log.debug(LTag.AIMI, "BasalLearner: Short-term update. WeightedError=${aimiFmt2(weightedError)}, " +
            "Adjustment=$adjustment, Wanted=${fmt3(wanted)}, NewMultiplier=${fmt3(shortTermMultiplier)}")
    }

    private fun updateMediumTerm(now: Long) {
        if (mediumTermBuffer.isEmpty()) return

        val weightedError = computeWeightedError(mediumTermBuffer, now, TAU_MEDIUM_MS)
        val avgBg = computeWeightedAvgBg(mediumTermBuffer, now, TAU_MEDIUM_MS)

        // More nuanced adjustment based on both trend and level
        val adjustment = when {
            // High & Stable/Rising → Need significantly more
            avgBg > 150 && weightedError >= -0.5 -> 1.12
            // High & Dropping → Slight increase (still elevated)
            avgBg > 150 && weightedError < -0.5 -> 1.05
            // Low & Stable/Dropping → Need less
            avgBg < 85 && weightedError <= 0.5 -> 0.90
            // Low & Rising → Slight decrease
            avgBg < 85 && weightedError > 0.5 -> 0.95
            // Normal range, adjust based on trend
            weightedError > 1.0 -> 1.06
            weightedError > 0.5 -> 1.03
            weightedError < -1.0 -> 0.94
            weightedError < -0.5 -> 0.97
            else -> 1.0
        }

        val newValue = mediumTermMultiplier * adjustment
        // No pull to neutral on this arm either, for the same reason as [updateLongTerm]. The pull
        // exists to undo the x0.90 that onHypoDetected puts on the SHORT term; nothing writes this
        // arm except the update below, so there is no cut here to undo. And the pull is larger than
        // every step this arm can take: with ALPHA_MEDIUM = 0.15 the widest branch is x0.90, so the
        // largest step down from 1.0 is 0.15 x 0.10 = 0.0150 against a pull of 0.0200. The arm could
        // never go below 1.0, however long the evidence lasted.
        // Measured 2026-12-28 by replaying this class over a real 48.5-day corpus, 18 538 ticks and
        // 188 medium updates: as it shipped the arm sat below 1.0 on 0 of 188 updates, with an exact
        // minimum of 1.0000; without the pull it is below 1.0 on 58 of 188 (31 %), minimum 0.9747.
        // The arm ends at 1.0557 instead of 1.0832, and its maximum falls from 1.1389 to 1.1100, so
        // it becomes less extreme on both sides. It weighs 35 % of the combined multiplier, so that
        // is about -0.9 % on what reaches the pump. No effect on glucose was measured.
        val wanted = ema(mediumTermMultiplier, newValue, ALPHA_MEDIUM)
        mediumTermMultiplier = wanted.coerceIn(CLAMP_MIN, CLAMP_MAX)

        log.debug(LTag.AIMI, "BasalLearner: Medium-term update. AvgBG=${aimiFmt0(avgBg)}, " +
            "WeightedError=${aimiFmt2(weightedError)}, NewMultiplier=${fmt3(mediumTermMultiplier)}")
    }

    private fun updateLongTerm(tdd7Days: Double, tdd30Days: Double) {
        val fastingScore = if (fastingSamples > 10) fastingSlopeSum / fastingSamples else 0.0
        val avgFastingBg = if (fastingSamples > 10) fastingBgSum / fastingSamples else 100.0

        var adjustment = 1.0

        // TDD Trend Analysis
        if (tdd30Days > 0) {
            val tddRatio = tdd7Days / tdd30Days
            adjustment *= when {
                tddRatio > 1.15 -> 1.10  // Significant increase in insulin needs
                tddRatio > 1.05 -> 1.05
                tddRatio < 0.85 -> 0.90  // Significant decrease
                tddRatio < 0.95 -> 0.95
                else -> 1.0
            }
        }

        // Fasting Analysis
        adjustment *= when {
            avgFastingBg > 140 && fastingScore > -0.5 -> 1.10  // High & stable/rising
            avgFastingBg > 120 && fastingScore > 0.5 -> 1.08   // Elevated & rising
            avgFastingBg < 80 && fastingScore < 0.5 -> 0.90    // Low & stable/dropping
            fastingScore > 1.0 -> 1.06                         // Rising
            fastingScore < -1.0 -> 0.94                        // Dropping
            else -> 1.0
        }

        val newValue = longTermMultiplier * adjustment
        // No pull to neutral on this arm. The pull exists for one reason, written in the KDoc of
        // NEUTRAL_CONVERGENCE_STEP: onHypoDetected multiplies the SHORT term by 0.90 and that cut
        // would otherwise never come back on calm glucose. Nothing writes this arm except the update
        // below, so there is no cut here to undo - and the pull was larger than anything this arm
        // can do. With ALPHA_LONG = 0.10 and two buckets bounded to +-10 %, its largest step down is
        // 0.10 x 0.19 = 0.019 against a pull of 0.020, so it could never go below 1.0 at all.
        // Measured 2026-12-28 on 31 nights of one install: the rule said "lower" on 23 of them and
        // the arm stayed at exactly 1.000, while it weighs a quarter of the combined multiplier.
        val wanted = ema(longTermMultiplier, newValue, ALPHA_LONG)
        longTermMultiplier = wanted.coerceIn(CLAMP_MIN, CLAMP_MAX)

        log.info(LTag.AIMI, "BasalLearner: Long-term update. TDD7/30=${aimiFmt2(tdd7Days/max(1.0, tdd30Days))}, " +
            "AvgFastingBG=${aimiFmt0(avgFastingBg)}, FastingSlope=${aimiFmt2(fastingScore)}, " +
            "Wanted=${fmt3(wanted)}, NewMultiplier=${fmt3(longTermMultiplier)}")
    }

    // === Helper Functions ===

    private fun computeWeightedError(buffer: List<TimestampedBg>, now: Long, tau: Double): Double {
        if (buffer.isEmpty()) return 0.0

        var weightedSum = 0.0
        var weightSum = 0.0

        for (obs in buffer) {
            val ageMs = (now - obs.timestamp).toDouble()
            val weight = exp(-ageMs / tau)
            weightedSum += obs.delta * weight
            weightSum += weight
        }

        return if (weightSum > 0) weightedSum / weightSum else 0.0
    }

    private fun computeWeightedAvgBg(buffer: List<TimestampedBg>, now: Long, tau: Double): Double {
        if (buffer.isEmpty()) return 100.0

        var weightedSum = 0.0
        var weightSum = 0.0

        for (obs in buffer) {
            val ageMs = (now - obs.timestamp).toDouble()
            val weight = exp(-ageMs / tau)
            weightedSum += obs.bg * weight
            weightSum += weight
        }

        return if (weightSum > 0) weightedSum / weightSum else 100.0
    }

    private fun pruneBuffer(buffer: MutableList<TimestampedBg>, windowMs: Long, now: Long) {
        buffer.removeAll { now - it.timestamp > windowMs }
    }

    private fun ema(prev: Double, obs: Double, alpha: Double): Double {
        return (1 - alpha) * prev + alpha * obs
    }

    private fun fmt3(value: Double): String =
        NumberFormat.DECIMAL_3.format(value, NumberFormatPlatform.SEPARATOR_DOT)

    // === Persistence ===

    private fun load() {
        // Mirrors AimiStorageHelper.loadFileSafe: missing / unreadable / empty file silently keeps the
        // defaults (multiplier=1.0), a parse failure on real content logs and keeps the defaults too.
        if (!storage.exists(path) || !storage.canRead(path)) return
        val content = storage.readText(path)
        if (content.isNullOrEmpty()) return
        try {
            val json = Json.parseToJsonElement(content).jsonObject
            shortTermMultiplier = json.optDoubleCompat("shortTermMultiplier", 1.0)
            mediumTermMultiplier = json.optDoubleCompat("mediumTermMultiplier", 1.0)
            longTermMultiplier = json.optDoubleCompat("longTermMultiplier", 1.0)
            lastShortUpdate = json.optLongCompat("lastShortUpdate", 0L)
            lastMediumUpdate = json.optLongCompat("lastMediumUpdate", 0L)
            lastLongUpdate = json.optLongCompat("lastLongUpdate", 0L)
            convergeUpdates = json.optLongCompat("convergeUpdates", 0L)
            convergeAgainstLearner = json.optLongCompat("convergeAgainstLearner", 0L)
            convergePulledUpU = json.optDoubleCompat("convergePulledUpU", 0.0)
            convergePulledDownU = json.optDoubleCompat("convergePulledDownU", 0.0)
            log.info(LTag.AIMI, "BasalLearner: ✅ Loaded multipliers S=${fmt3(shortTermMultiplier)} " +
                "M=${fmt3(mediumTermMultiplier)} L=${fmt3(longTermMultiplier)}")
        } catch (e: Exception) {
            log.warn(LTag.AIMI, "BasalLearner: Load failed, using defaults (multiplier=1.0)")
        }
    }

    /** The state [load] reads back, as the text of the state file. */
    private fun stateText(): String = buildJsonObject {
        put("shortTermMultiplier", shortTermMultiplier)
        put("mediumTermMultiplier", mediumTermMultiplier)
        put("longTermMultiplier", longTermMultiplier)
        put("lastShortUpdate", lastShortUpdate)
        put("lastMediumUpdate", lastMediumUpdate)
        put("lastLongUpdate", lastLongUpdate)
        // Observation only, see countConverge. Not read by any decision.
        put("convergeUpdates", convergeUpdates)
        put("convergeAgainstLearner", convergeAgainstLearner)
        put("convergePulledUpU", convergePulledUpU)
        put("convergePulledDownU", convergePulledDownU)
    }.toString()

    fun statusSnapshot(): StatusSnapshot = statusRef!!

    private fun publishStatus(observedAt: Long? = null) {
        val lastEngineUpdate = maxOf(lastShortUpdate, lastMediumUpdate, lastLongUpdate)
        statusRef = StatusSnapshot(
            shortTermMultiplier = shortTermMultiplier,
            mediumTermMultiplier = mediumTermMultiplier,
            longTermMultiplier = longTermMultiplier,
            combinedMultiplier = getMultiplier(),
            shortBufferCount = shortTermBuffer.size,
            mediumBufferCount = mediumTermBuffer.size,
            fastingSampleCount = fastingSamples,
            shortUpdateCount = shortUpdateCount,
            mediumUpdateCount = mediumUpdateCount,
            longUpdateCount = longUpdateCount,
            lastShortUpdate = lastShortUpdate,
            lastMediumUpdate = lastMediumUpdate,
            lastLongUpdate = lastLongUpdate,
            updatedAt = observedAt ?: lastEngineUpdate.takeIf { it > 0L },
        )
    }

    // === Legacy API compatibility ===
    @Deprecated("Use getMultiplier() instead", ReplaceWith("getMultiplier()"))
    val basalMultiplier: Double
        get() = getMultiplier()
}
