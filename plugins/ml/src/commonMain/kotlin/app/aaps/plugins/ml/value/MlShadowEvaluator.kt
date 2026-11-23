// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.registry.ShadowEvidence
import app.aaps.plugins.aimilearning.registry.ShadowEvidenceBuilder
import app.aaps.plugins.aimilearning.registry.ShadowTick
import app.aaps.plugins.ml.MlHistorySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Why a check did not record evidence. Nothing is written for these; the next check tries again. */
enum class MlShadowSkip {

    /** The plugin is off. */
    PLUGIN_OFF,

    /** A check is already going on. */
    ALREADY_RUNNING,

    /** No SHADOW or READY model, or the registry cannot be read. */
    NO_CHALLENGER,

    /** The shadow phase started less than [MlShadowEvaluator.EVIDENCE_LAG_MS] ago: no tick is final yet. */
    TOO_EARLY,

    /** The clock is before the end of the evidence already stored (the clock went back). */
    CLOCK_WENT_BACK,

    /**
     * Samples of the capture that are older than the end of the evidence are not in the table yet
     * as final rows (still in memory, being written, or pending in the table), and no tick after the
     * stored evidence could be judged.
     */
    SAMPLES_NOT_WRITTEN_YET,

    /** The samples or the glucose could not be read. */
    DATA_NOT_READ,

    /** The plugin was turned off while the samples were read. */
    PLUGIN_TURNED_OFF,

    /** OpenAPS SMB only: no native kernel, so the challenger cannot be run on the stored ticks. */
    KERNEL_MISSING,

    /** OpenAPS SMB only: the challenger has no training reference, so no error can be compared. */
    NO_REFERENCE,

    /** OpenAPS SMB only: the file of the challenger is missing, does not match, or the kernel refuses it. */
    MODEL_NOT_READABLE,
}

/** The result of [MlShadowEvaluator.evaluateNow]. */
sealed interface MlShadowCheck {

    data class Skipped(val reason: MlShadowSkip) : MlShadowCheck

    /** Evidence was computed for [modelId] and given to the registry writer, which did [write]. */
    data class Evaluated(val modelId: String, val evidence: ShadowEvidence, val write: ShadowEvidenceWrite) : MlShadowCheck
}

/**
 * The silent evaluation of the AIMI challenger (spec 7 section 2.2, spec 4 section 1 step 3,
 * D7-15). Without it a model trained on the phone stays in SHADOW for ever and the user can never
 * turn it on.
 *
 * When it runs: [onTick] is called on each AIMI loop tick, next to the training check. On the tick
 * it only compares two times in memory and, at most every [CHECK_EVERY_MS], posts [evaluateNow] on
 * [scope] (the IO dispatcher in the app). Nothing heavy runs on the tick thread.
 *
 * What a check does:
 * - only when the plugin is on; else nothing is read or written;
 * - reads the challenger of the registry ([MlValueModelHolder.readChallenger]);
 * - reads every stored native AIMI sample of its shadow phase, page by page, from the shadow start
 *   to [EVIDENCE_LAG_MS] before now. The evidence always starts at the shadow start, so it covers
 *   the whole shadow phase (a hypo veto event early in the shadow is never forgotten). A tick is
 *   written as a pending row a few seconds after it was taken, and its row is completed up to about
 *   1 h 45 min after the tick (45 min wait for the BG at +30 min, then up to 60 min in the write
 *   batch), or later by a table scan after a restart. The hypo veto needs the 60 min after the
 *   tick plus late CGM readings: [EVIDENCE_LAG_MS] covers both, so the ticks it reads do not
 *   change any more. The end is also kept before the oldest tick whose final row is not written
 *   yet ([oldestUnwrittenTickMs]: in the memory of the capture, or pending in the table): a row that
 *   is not complete yet (it may be a hypo veto event) is never left out of a check that covers it.
 *   A pending row read anyway is not a tick ([toShadowTick]);
 * - keeps the rows where the challenger answered (`shadowModelId` is the challenger and
 *   `predictedShadowU` is set), reads the CGM readings of each page from [history], and builds the
 *   evidence with [ShadowEvidenceBuilder] (pure, in `:plugins:aimi-learning`);
 * - gives the evidence to [MlValueModelHolder.recordShadowEvidence], the only registry writer of the
 *   VALUE path. The holder stores it, makes the model READY when the promotion rule passes, puts a
 *   READY model back to SHADOW when it no longer passes, and rejects it on a live hypo veto event.
 *
 * It never makes a model ACTIVE: only a gesture of the user does that.
 */
class MlShadowEvaluator(
    private val samples: MlSampleStore,
    private val history: MlHistorySource,
    private val holder: MlValueModelHolder,
    private val isPluginEnabled: () -> Boolean,
    private val oldestUnwrittenTickMs: suspend () -> Long?,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val log: (String) -> Unit,
    private val logError: (String) -> Unit,
) {

    private val gate = ShadowCheckGate(CHECK_EVERY_MS)

    /** On the AIMI tick: posts a check at most every [CHECK_EVERY_MS]. Memory work only. */
    fun onTick(nowMs: Long) {
        if (gate.isRunning || !isPluginEnabled()) return
        // A clock that went back (now before the last check) allows a check at once.
        if (!gate.takeSlot(nowMs)) return
        scope.launch {
            try {
                evaluateNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML shadow evaluation failed: ${e.message}")
            }
        }
    }

    /** Runs one check now. Off the tick only. */
    suspend fun evaluateNow(): MlShadowCheck = gate.runAlone<MlShadowCheck>(MlShadowCheck.Skipped(MlShadowSkip.ALREADY_RUNNING)) { check() }

    private suspend fun check(): MlShadowCheck {
        if (!isPluginEnabled()) return MlShadowCheck.Skipped(MlShadowSkip.PLUGIN_OFF)
        val challenger = holder.readChallenger() ?: return MlShadowCheck.Skipped(MlShadowSkip.NO_CHALLENGER)
        val fromMs = challenger.shadowStartedAtMs ?: return MlShadowCheck.Skipped(MlShadowSkip.NO_CHALLENGER)
        val nowMs = now()
        // Read after the challenger: a row the capture writes later is then still counted as not written.
        val range = when (val r = shadowRange(fromMs, challenger.shadowEvidence?.toMs, nowMs, oldestUnwrittenTickMs)) {
            is ShadowRange.Skip  -> return MlShadowCheck.Skipped(r.reason)
            is ShadowRange.Judge -> r
        }
        val builder = ShadowEvidenceBuilder(fromMs = range.fromMs, toMs = range.toMs, glucoseKnownUntilMs = nowMs)
        try {
            val complete = readShadowPages<ShadowTick>(
                samples = samples,
                history = history,
                hostId = HOST,
                fromMs = range.fromMs,
                toMs = range.toMs,
                isPluginEnabled = isPluginEnabled,
                toTicks = { page -> page.mapNotNull { it.sample.toShadowTick(challenger.modelId) } },
                tickMs = { it.tickMs },
                add = builder::add,
            )
            if (!complete) return MlShadowCheck.Skipped(MlShadowSkip.PLUGIN_TURNED_OFF)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML shadow evaluation of ${challenger.modelId}: data not read, tried again later: ${e.message}")
            return MlShadowCheck.Skipped(MlShadowSkip.DATA_NOT_READ)
        }
        val evidence = builder.build(recordedAtMs = now())
        log(
            "AIMI_ML shadow evaluation of ${challenger.modelId}: ${builder.answeredTicks} answers, ${evidence.predictions} predictions, " +
                "MAE model ${evidence.modelMaeU} U, TFLite ${evidence.tfliteMaeU} U, hypo set ${evidence.hypo.hypoSetTicks}, veto events ${evidence.hypo.vetoEvents}",
        )
        val write = holder.recordShadowEvidence(challenger.modelId, evidence)
        return MlShadowCheck.Evaluated(challenger.modelId, evidence, write)
    }

    companion object {

        const val HOST = MlValueModelHolder.HOST

        /** How often the tick may post a check. Spec: "at most every few hours". */
        const val CHECK_EVERY_MS = 4L * 60L * 60_000L

        /**
         * The evidence ends this long before now: the samples of older ticks are in the table and
         * their 60 minutes of glucose (with late readings) are known (see the class documentation).
         */
        const val EVIDENCE_LAG_MS = 3L * 60L * 60_000L

        /** Samples read per page, so the whole shadow phase is never in memory at once. */
        const val PAGE_SIZE = 2_000
    }
}

/**
 * The stored sample as a [ShadowTick] of the challenger [modelId], or null when the challenger did
 * not answer on this tick, or when the row is still pending. Only rows recorded live by this phone ([MlSample.Provenance.NATIVE]) of
 * the AIMI host in VALUE mode count. The value of the challenger is `predictedShadowU`: it is set
 * both when the challenger answered alone (then it is also `pluginValueU`) and when it ran next to
 * an ACTIVE model (then `pluginValueU` is the value of the ACTIVE model).
 */
internal fun MlSample.toShadowTick(modelId: String): ShadowTick? {
    // A pending row has no result yet.
    if (resolvedAtMs == null) return null
    if (provenance != MlSample.Provenance.NATIVE || hostId != MlShadowEvaluator.HOST) return null
    if (headMode != MlHeadMode.VALUE || shadowModelId != modelId) return null
    val value = predictedShadowU?.takeIf { it.isFinite() } ?: return null
    return ShadowTick(
        tickMs = timestamp,
        modelValueU = value,
        tfliteValueU = baselineSmbU,
        maxSmbU = maxSmbU,
        deliveredSmbU = deliveredSmbU,
        outcomeBg30Mgdl = outcomeBg30Mgdl,
        predBg30Mgdl = predBg30Mgdl,
        sensUsedMgdlPerU = sensUsedMgdlPerU,
        exclusionFlags = exclusionFlags,
    )
}
