// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.label.ValueLabel
import kotlin.math.abs
import kotlin.math.min

/**
 * One stored tick where the challenger answered in shadow (spec 7 section 2.2). Pure input type:
 * `:plugins:ml` maps its stored sample to it. A null value always means "unknown", never 0.
 *
 * - [modelValueU]: the value of the challenger on this tick, in U (stored `predictedShadowU` of
 *   the row whose `shadowModelId` is the challenger).
 * - [uamModelValueU]: the UAM model output of the same tick (stored `baselineSmbU`, baseline
 *   version 3 for AIMI, spec 7 section 2.1 point 6).
 * - the other fields are the inputs of the label D7-3 ([ValueLabel]) and the `exclusionFlags` of
 *   the row.
 */
data class ShadowTick(
    val tickMs: Long,
    val modelValueU: Double,
    val uamModelValueU: Double?,
    val maxSmbU: Double?,
    val deliveredSmbU: Double?,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    val exclusionFlags: Int,
)

/**
 * Builds the [ShadowEvidence] of one challenger from its shadow ticks (spec 7 section 2.2, spec 4
 * section 1 step 3, D7-15). Pure, no I/O. The caller reads the ticks page by page and gives each
 * page with the CGM readings that cover it ([add]); only small numbers are kept in memory.
 *
 * The evidence covers `[fromMs ; toMs]`, and [fromMs] must be the shadow start of the model (a
 * sliding window is refused by [RegistryMachine.recordShadowEvidence]). A tick outside this range
 * is not counted.
 *
 * Error part (the promotion rule needs "model error < UAM model error on the same ticks"):
 * - a tick counts as one prediction only when the label D7-3 is known, the UAM model value is known
 *   and finite, and the row passes the same filters as the training corpus (F1, F4, F5, F8, F10,
 *   F11, see `ValueCorpusBuilder`). So the model is judged on the kind of rows it learned from;
 * - both values are compared as the host would use them: the model value as `min(value ; maxSMB)`
 *   (spec 7 section 2.1 point 3), and the UAM model value also bounded to `[0 ; maxSMB]`, the range of
 *   the label. Without this bound, a UAM model value above maxSMB would count as a UAM model error that
 *   the host never makes (its later caps cut it), and the model would look better than it is;
 * - with no prediction at all, both errors are 0.0. The promotion rule still refuses (too few
 *   predictions, and 0.0 is not strictly below 0.0).
 *
 * Hypo veto part (spec 4 section 1 step 3, D7-15): every tick where the model answered is checked,
 * with no filter, because safety must see every row. The excess is
 * [HypoVetoRule.valueExcessU]: `min(value ; maxSMB) - UAM model`. When the UAM model value is unknown,
 * 0 is used in its place: the reading that gives the larger excess, so the one that rejects more.
 * The lowest reading in `(t ; t + 60 min]` comes from the [GlucoseEntry] list given with the page.
 * A tick whose 60 minutes are not over at [glucoseKnownUntilMs] is not in the set `H`.
 */
class ShadowEvidenceBuilder(
    val fromMs: Long,
    val toMs: Long,
    private val glucoseKnownUntilMs: Long,
) {

    private var predictions = 0
    private var modelErrorSumU = 0.0
    private var uamModelErrorSumU = 0.0

    /** Only the ticks of the set `H` (followed by a low) are kept: they are few. */
    private val hypoSetTicks = mutableListOf<VetoTick>()

    /** Shadow ticks seen in the range, with or without a label (for the log). */
    var answeredTicks: Int = 0
        private set

    /** Adds the shadow [ticks] of one page. [glucose] must cover `(first tick ; last tick + 60 min]`, in any order. */
    fun add(ticks: List<ShadowTick>, glucose: List<GlucoseEntry>) {
        if (ticks.isEmpty()) return
        val readings = glucose.filter { it.valueMgdl.isFinite() }.sortedBy { it.timestamp }
        for (tick in ticks) {
            if (tick.tickMs < fromMs || tick.tickMs > toMs || !tick.modelValueU.isFinite()) continue
            answeredTicks++
            addError(tick)
            val veto = VetoTick(
                tickMs = tick.tickMs,
                excessU = HypoVetoRule.valueExcessU(tick.modelValueU, tick.maxSmbU, tick.uamModelValueU?.takeIf { it.isFinite() } ?: 0.0),
                lowestBgNext60MinMgdl = HypoVetoRule.lowestReadingAfter(readings, tick.tickMs),
                horizonComplete = tick.tickMs + HypoVetoRule.HORIZON_MS <= glucoseKnownUntilMs,
            )
            if (HypoVetoRule.inHypoSet(veto)) hypoSetTicks += veto
        }
    }

    /** The evidence of every tick added so far. */
    fun build(recordedAtMs: Long): ShadowEvidence = ShadowEvidence(
        fromMs = fromMs,
        toMs = toMs,
        predictions = predictions,
        modelMaeU = if (predictions == 0) 0.0 else modelErrorSumU / predictions,
        uamModelMaeU = if (predictions == 0) 0.0 else uamModelErrorSumU / predictions,
        hypo = HypoVetoRule.summarize(hypoSetTicks),
        recordedAtMs = recordedAtMs,
    )

    private fun addError(tick: ShadowTick) {
        val label = ValueLabel.compute(
            deliveredSmbU = tick.deliveredSmbU,
            outcomeBg30Mgdl = tick.outcomeBg30Mgdl,
            predBg30Mgdl = tick.predBg30Mgdl,
            sensUsedMgdlPerU = tick.sensUsedMgdlPerU,
            maxSmbU = tick.maxSmbU,
        ) ?: return
        if (ValueCorpusBuilder.exclusionFromFlags(tick.exclusionFlags) != null) return
        val uamModel = tick.uamModelValueU?.takeIf { it.isFinite() } ?: return
        // A label exists, so maxSMB is known, finite and 0 or more.
        val maxSmb = tick.maxSmbU ?: return
        val model = min(tick.modelValueU, maxSmb).coerceAtLeast(0.0)
        val baseline = uamModel.coerceIn(0.0, maxSmb)
        predictions++
        modelErrorSumU += abs(model - label)
        uamModelErrorSumU += abs(baseline - label)
    }
}
