// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusRow
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.label.ResidualLabel
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Spec 6 section 4.3: a label above 1.0 U in size is an outlier, the same bound as the training. Used
 * by both [ResidualTrainingReference.countsRow] and [ResidualShadowEvidenceBuilder].
 */
private const val LABEL_OUTLIER_U = TrainRunConstants.LABEL_OUTLIER_MILLI_UNITS / 1000.0

/**
 * One stored tick of the OpenAPS SMB host where a RESIDUAL challenger answered in shadow (spec 6
 * section 5.4). Pure input type: `:plugins:ml` maps its stored sample to it. A null value always
 * means "unknown", never 0.
 *
 * - [provenance]: only [CorpusProvenance.NATIVE] ticks are read (spec 4 section 0.1 "evidence of
 *   the gates", spec 6 section 5.4 "native rows only"). Other ticks are counted and left out.
 * - [residualU]: the raw output `r(t)` of the challenger, in U, BEFORE the cap (spec 4 section 0.1).
 * - [baselineSmbU]: the host baseline `B(t)` (spec 6 section 3.3). Only used for the cap.
 * - [outcomeBg30Mgdl], [predBg30Mgdl], [sensUsedMgdlPerU]: the inputs of the label (spec 6
 *   section 4.3).
 * - [exclusionFlags]: the `exclusionFlags` of the row (spec 1 section 4, spec 6 section 4.4).
 * - [decisionOrigin]: who decided the dose of this tick (`decisionOrigin`).
 * - [appliedAdjustmentU]: the adjustment `a(t)` of the ACTIVE model that the host really used on
 *   this tick, after the cap (stored `predictedActiveU`). Only read when [decisionOrigin] is ML.
 *   null = unknown.
 */
data class ResidualShadowTick(
    val tickMs: Long,
    val provenance: CorpusProvenance,
    val residualU: Double,
    val baselineSmbU: Double?,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    val exclusionFlags: Int,
    val decisionOrigin: SampleDecisionOrigin,
    val appliedAdjustmentU: Double?,
    /**
     * Spec 7 D7-19: the SMB the host would propose without any plugin model, before its guards (AIMI:
     * TFLite refined by `neuralnetwork5`). null = unknown. Only read for the direct trial.
     */
    val referenceSmbU: Double? = null,
    /** maxSMB of the tick, in U. null = unknown. Only read for the direct trial. */
    val maxSmbU: Double? = null,
)

/**
 * Spec 7 D7-19: the errors of one day (in the time zone of the caller) for the direct trial screen.
 * [modelMaeU] is `mean |y - r|`, [referenceMaeU] is `mean |y - (reference - B)|`: how far the model's
 * correction and the correction the usual value makes over the TFLite value were from the label `y`.
 * Ticks where a model gave the dose are counted too: this is a view for the user, not evidence.
 */
data class DailyResidualError(val day: Long, val ticks: Int, val modelMaeU: Double, val referenceMaeU: Double)

/**
 * The two constants of the training labels that the reference errors use (spec 4 step 1, changed
 * by spec 6 section 5.4), in U:
 *
 * - [medianLabelU]: `median_train(y)`, the best constant under MAE;
 * - [meanLabelU]: `mean_train(y)`, the best constant under RMSE.
 *
 * The `.aimi` file does not hold them. The training on the phone computes them from the rows of
 * its corpus ([fromLabels], [countsRow]) and stores them with the model in the registry
 * ([ModelEntry.trainingReference]).
 */
data class ResidualTrainingReference(
    val medianLabelU: Double,
    val meanLabelU: Double,
) {

    /** True when both values are finite. */
    val isFinite: Boolean get() = medianLabelU.isFinite() && meanLabelU.isFinite()

    companion object {

        /**
         * True when the label of [row] counts for the reference: the row is one the training can
         * use as far as Kotlin knows. It has the required features
         * ([CorpusPresence.REQUIRED_FEATURES]), no marker (shadow or ML influenced) and a label that
         * is not an outlier ([TrainRunConstants.LABEL_OUTLIER_MILLI_UNITS]). The same rules as the
         * error part of [ResidualShadowEvidenceBuilder].
         *
         * Known gap: the Rust training also drops rows for the time window, the regime washout, the
         * cap on rebuilt rows, values out of domain and the balance of zeros (steps 2 to 7). Kotlin
         * cannot see its final row set, so the reference uses this larger set.
         */
        fun countsRow(row: CorpusRow): Boolean =
            row.presence and CorpusPresence.REQUIRED_FEATURES != 0 &&
                row.markers == 0 &&
                row.label.isFinite() &&
                abs(row.label) <= LABEL_OUTLIER_U

        /**
         * The median and the mean of the first [count] values of [labels]. The median of an even
         * count is the mean of the two middle values. Null when there is no finite label.
         */
        fun fromLabels(labels: DoubleArray, count: Int = labels.size): ResidualTrainingReference? {
            val finite = labels.copyOf(count.coerceIn(0, labels.size)).filter { it.isFinite() }.sorted()
            if (finite.isEmpty()) return null
            val middle = finite.size / 2
            val median = if (finite.size % 2 == 1) finite[middle] else (finite[middle - 1] + finite[middle]) / 2.0
            return ResidualTrainingReference(medianLabelU = median, meanLabelU = finite.sum() / finite.size)
        }
    }
}

/**
 * What the shadow evaluation of one RESIDUAL challenger measured (spec 6 section 5.4). It covers the
 * ticks from [fromMs] to [toMs], and [fromMs] must be the shadow start of the model, like
 * [ShadowEvidence].
 *
 * - [predictions]: native ticks where the model answered and the label is known and usable.
 * - [modelMaeU], [modelRmseU]: error of the raw output, `mean |y - r|` and `sqrt(mean (y - r)^2)`.
 * - [constantMaeU], [constantRmseU]: error of the training constants on the same ticks,
 *   `mean |y - median_train(y)|` and `sqrt(mean (y - mean_train(y))^2)`.
 * - [hypo]: the live hypo veto over the native ticks.
 *
 * Stored with the model in the registry ([ModelEntry.residualEvidence], [RegistryMachine.recordResidualShadowEvidence]).
 * [ShadowEvidence] holds the VALUE numbers only.
 */
data class ResidualShadowEvidence(
    val fromMs: Long,
    val toMs: Long,
    val predictions: Int,
    val modelMaeU: Double,
    val constantMaeU: Double,
    val modelRmseU: Double,
    val constantRmseU: Double,
    val hypo: HypoVetoSummary,
    val recordedAtMs: Long,
)

/**
 * Builds the [ResidualShadowEvidence] of one RESIDUAL challenger from its shadow ticks (spec 6
 * section 5.4, spec 4 step 1 and step 3). Pure, no I/O. The caller
 * gives the ticks page by page with the CGM readings that cover them ([add]).
 *
 * Only [CorpusProvenance.NATIVE] ticks are read, for both parts. Other ticks are counted in
 * [nonNativeTicks] and do nothing else. A tick outside `[fromMs ; toMs]`, or with a not finite raw
 * output, is not counted.
 *
 * Error part (spec 6 section 5.4, step 1): a tick counts as one prediction only when it is a row the
 * training could have used:
 * - the label `y = (outcomeBg30 - predBg30) / sensUsed` is known (spec 6 section 4.3);
 * - `|y|` is not above the outlier bound ([TrainRunConstants.LABEL_OUTLIER_MILLI_UNITS], spec 6
 *   section 4.3: the row is left out, never bounded);
 * - the baseline is known (spec 6 section 5.1, it is needed for the cap);
 * - `exclusionFlags` is 0 (spec 1 section 4.11, the rule of the residual corpus);
 * - the tick is not ML influenced, by the same rule as the corpus
 *   ([ResidualCorpusBuilder.isMlInfluenced], spec 6 section 4.3).
 *
 * The error uses the raw output `r(t)` before the cap, as spec 6 section 5.4 writes
 * (`MAE_cand = mean |y(t) - r(t)|`). Spec 4 section 0.1 says an error is always measured on the
 * composition, never on the residual alone; spec 6 section 5.4 replaces that rule for this metric.
 * With no prediction at all, every error is 0.0, and the promotion rule refuses (too few
 * predictions, and nothing to learn).
 *
 * Hypo veto part (spec 6 section 5.4, step 3): every native tick where the model answered is checked,
 * with no other filter. The excess is `a(t)` ([HypoVetoRule.residualExcessU]). The lowest reading in
 * `(t ; t + 60 min]` comes from the [GlucoseEntry] list given with the page. A tick whose 60 minutes
 * are not over at [glucoseKnownUntilMs] is not in the set `H`.
 *
 * A [reference] with a value that is not finite gives not finite constant errors, and the promotion
 * rule then refuses with [PromotionBlock.ERROR_NOT_VALID].
 */
class ResidualShadowEvidenceBuilder(
    val fromMs: Long,
    val toMs: Long,
    private val glucoseKnownUntilMs: Long,
    private val reference: ResidualTrainingReference,
    /**
     * Spec 7 D7-19: true while the direct trial is allowed. The hypo veto excess is then the trial
     * dose minus the reference ([HypoVetoRule.directExcessU]) when both are known.
     */
    private val directTrial: Boolean = false,
    /** The day of a tick, for [dailyErrors]. Default: the UTC day. */
    private val dayOf: (Long) -> Long = { it / DAY_MS },
) {

    /** Per day: ticks, sum of the model errors, sum of the reference errors. */
    private val daily = mutableMapOf<Long, DoubleArray>()

    private var predictions = 0
    private var modelAbsSumU = 0.0
    private var modelSquareSum = 0.0
    private var constantAbsSumU = 0.0
    private var constantSquareSum = 0.0

    /** Only the ticks of the set `H` (followed by a low) are kept: they are few. */
    private val hypoSetTicks = mutableListOf<VetoTick>()

    /** Native shadow ticks seen in the range, with or without a label (for the log). */
    var answeredTicks: Int = 0
        private set

    /** Ticks in the range that are not native: left out of both parts (for the log). */
    var nonNativeTicks: Int = 0
        private set

    /** Adds the shadow [ticks] of one page. [glucose] must cover `(first tick ; last tick + 60 min]`, in any order. */
    fun add(ticks: List<ResidualShadowTick>, glucose: List<GlucoseEntry>) {
        if (ticks.isEmpty()) return
        val readings = glucose.filter { it.valueMgdl.isFinite() }.sortedBy { it.timestamp }
        for (tick in ticks) {
            if (tick.tickMs < fromMs || tick.tickMs > toMs) continue
            if (tick.provenance != CorpusProvenance.NATIVE) {
                nonNativeTicks++
                continue
            }
            if (!tick.residualU.isFinite()) continue
            answeredTicks++
            addError(tick)
            addDaily(tick)
            val directExcess = if (directTrial) HypoVetoRule.directExcessU(tick.residualU, tick.baselineSmbU, tick.referenceSmbU, tick.maxSmbU) else null
            val veto = VetoTick(
                tickMs = tick.tickMs,
                excessU = directExcess ?: HypoVetoRule.residualExcessU(tick.residualU, tick.baselineSmbU),
                lowestBgNext60MinMgdl = HypoVetoRule.lowestReadingAfter(readings, tick.tickMs),
                horizonComplete = tick.tickMs + HypoVetoRule.HORIZON_MS <= glucoseKnownUntilMs,
            )
            if (HypoVetoRule.inHypoSet(veto)) hypoSetTicks += veto
        }
    }

    /** The evidence of every tick added so far. */
    fun build(recordedAtMs: Long): ResidualShadowEvidence = ResidualShadowEvidence(
        fromMs = fromMs,
        toMs = toMs,
        predictions = predictions,
        modelMaeU = mean(modelAbsSumU),
        constantMaeU = mean(constantAbsSumU),
        modelRmseU = sqrt(mean(modelSquareSum)),
        constantRmseU = sqrt(mean(constantSquareSum)),
        hypo = HypoVetoRule.summarize(hypoSetTicks),
        recordedAtMs = recordedAtMs,
    )

    private fun mean(sum: Double): Double = if (predictions == 0) 0.0 else sum / predictions

    /** Spec 7 D7-19: the errors per day, oldest first. */
    fun dailyErrors(): List<DailyResidualError> = daily.entries.sortedBy { it.key }.map { (day, v) ->
        DailyResidualError(day = day, ticks = v[0].toInt(), modelMaeU = v[1] / v[0], referenceMaeU = v[2] / v[0])
    }

    private fun addDaily(tick: ResidualShadowTick) {
        val label = ResidualLabel.compute(tick.outcomeBg30Mgdl, tick.predBg30Mgdl, tick.sensUsedMgdlPerU) ?: return
        if (abs(label) > LABEL_OUTLIER_U) return
        if (tick.exclusionFlags != 0) return
        val baseline = tick.baselineSmbU?.takeIf { it.isFinite() }
        val referenceCorrection = tick.referenceSmbU?.takeIf { it.isFinite() }?.let { ref -> baseline?.let { ref - it } } ?: 0.0
        val v = daily.getOrPut(dayOf(tick.tickMs)) { DoubleArray(3) }
        v[0] += 1.0
        v[1] += abs(label - tick.residualU)
        v[2] += abs(label - referenceCorrection)
    }

    private fun addError(tick: ResidualShadowTick) {
        val label = ResidualLabel.compute(tick.outcomeBg30Mgdl, tick.predBg30Mgdl, tick.sensUsedMgdlPerU) ?: return
        if (abs(label) > LABEL_OUTLIER_U) return
        if (tick.baselineSmbU == null || !tick.baselineSmbU.isFinite()) return
        if (tick.exclusionFlags != 0) return
        if (ResidualCorpusBuilder.isMlInfluenced(tick.decisionOrigin, tick.appliedAdjustmentU)) return
        val modelError = label - tick.residualU
        val medianError = label - reference.medianLabelU
        val meanError = label - reference.meanLabelU
        predictions++
        modelAbsSumU += abs(modelError)
        modelSquareSum += modelError * modelError
        constantAbsSumU += abs(medianError)
        constantSquareSum += meanError * meanError
    }
}
