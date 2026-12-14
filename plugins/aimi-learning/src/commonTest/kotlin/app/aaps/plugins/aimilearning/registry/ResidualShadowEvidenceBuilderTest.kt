// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [ResidualShadowEvidenceBuilder] and [HypoVetoRule.residualExcessU]. Synthetic values only: no real data. */
class ResidualShadowEvidenceBuilderTest {

    private val minute = 60_000L
    private val day = 24L * 60L * minute
    private val start = 1_800_000_000_000L
    private val end = start + 20 * day
    private val eps = 1e-9
    private val reference = ResidualTrainingReference(medianLabelU = 0.0, meanLabelU = 0.1)

    private fun builder(glucoseKnownUntilMs: Long = end + day) =
        ResidualShadowEvidenceBuilder(start, end, glucoseKnownUntilMs, reference)

    /** A tick whose label is `(outcome - 100) / 50`. With the defaults: (130 - 100) / 50 = 0.6 U. */
    private fun tick(
        at: Long,
        residual: Double,
        baseline: Double? = 1.0,
        outcome: Double? = 130.0,
        flags: Int = 0,
        origin: SampleDecisionOrigin = SampleDecisionOrigin.BASELINE,
        applied: Double? = null,
        provenance: CorpusProvenance = CorpusProvenance.NATIVE,
        referenceSmb: Double? = null,
        maxSmb: Double? = null,
    ) = ResidualShadowTick(
        tickMs = at,
        provenance = provenance,
        residualU = residual,
        baselineSmbU = baseline,
        outcomeBg30Mgdl = outcome,
        predBg30Mgdl = 100.0,
        sensUsedMgdlPerU = 50.0,
        exclusionFlags = flags,
        decisionOrigin = origin,
        appliedAdjustmentU = applied,
        referenceSmbU = referenceSmb,
        maxSmbU = maxSmb,
    )

    private fun flat(from: Long, to: Long, mgdl: Double = 120.0) =
        (0..((to - from) / (5 * minute))).map { GlucoseEntry(from + it * 5 * minute, mgdl) }

    @Test
    fun mae_and_rmse_of_the_raw_output_and_of_the_training_constants() {
        val b = builder()
        val t1 = start + day
        val t2 = start + 2 * day
        // t1: label 0.6, raw 0.5 (error 0.1). t2: label (90 - 100) / 50 = -0.2, raw 0.0 (error 0.2).
        b.add(listOf(tick(t1, residual = 0.5)), flat(t1, t1 + 60 * minute))
        b.add(listOf(tick(t2, residual = 0.0, outcome = 90.0)), flat(t2, t2 + 60 * minute))

        val e = b.build(recordedAtMs = end)

        assertEquals(start, e.fromMs)
        assertEquals(end, e.toMs)
        assertEquals(2, e.predictions)
        assertEquals(0.15, e.modelMaeU, eps)
        assertEquals(sqrt((0.01 + 0.04) / 2), e.modelRmseU, eps)
        // Median 0.0: |0.6| and |-0.2|. Mean 0.1: 0.5 and -0.3.
        assertEquals(0.4, e.constantMaeU, eps)
        assertEquals(sqrt((0.25 + 0.09) / 2), e.constantRmseU, eps)
        assertEquals(0, e.hypo.hypoSetTicks)
        assertEquals(end, e.recordedAtMs)
    }

    @Test
    fun the_error_uses_the_raw_output_before_the_cap() {
        val b = builder()
        val t = start + day
        // Baseline 1.0 gives a cap of 0.05 U, but the error must use r = 0.6, not a(t) = 0.05.
        b.add(listOf(tick(t, residual = 0.6)), flat(t, t + 60 * minute))

        assertEquals(0.0, b.build(end).modelMaeU, eps)
    }

    @Test
    fun only_rows_the_training_could_use_are_predictions() {
        val b = builder()
        val t = start + day
        b.add(
            listOf(
                tick(t, residual = 0.1, outcome = null),
                // (151 - 100) / 50 = 1.02 U: an outlier. Exactly 1.0 U is kept.
                tick(t + 5 * minute, residual = 0.1, outcome = 151.0),
                tick(t + 10 * minute, residual = 0.1, outcome = 150.0),
                tick(t + 15 * minute, residual = 0.1, outcome = 50.0),
                tick(t + 20 * minute, residual = 0.1, baseline = null),
                tick(t + 25 * minute, residual = 0.1, flags = ExclusionFlags.F6_SMB_SHADOW),
                tick(t + 30 * minute, residual = 0.1, flags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
                tick(t + 35 * minute, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = 0.01),
                tick(t + 40 * minute, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = -0.01),
                tick(t + 45 * minute, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = 0.005),
            ),
            flat(t, t + 2 * 60 * minute),
        )

        val e = b.build(end)

        assertEquals(10, b.answeredTicks)
        // Kept: +1.0 U, -1.0 U, and the applied adjustment of 0.005 U.
        assertEquals(3, e.predictions)
    }

    @Test
    fun the_ml_influenced_rule_is_the_rule_of_the_corpus() {
        val b = builder()
        val t = start + day
        val ticks = listOf(
            tick(t, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = null),
            tick(t + 5 * minute, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = Double.NaN),
            tick(t + 10 * minute, residual = 0.1, origin = SampleDecisionOrigin.UNKNOWN),
            tick(t + 15 * minute, residual = 0.1, origin = SampleDecisionOrigin.ML, applied = 0.5),
            // Not ML: a value here was not used by the host, so the tick is kept.
            tick(t + 20 * minute, residual = 0.1, origin = SampleDecisionOrigin.BASELINE, applied = 0.5),
            tick(t + 25 * minute, residual = 0.1, origin = SampleDecisionOrigin.HISTORICAL_LOOP),
        )
        b.add(ticks, flat(t, t + 2 * 60 * minute))

        val kept = ticks.count { !ResidualCorpusBuilder.isMlInfluenced(it.decisionOrigin, it.appliedAdjustmentU) }
        assertEquals(2, kept)
        assertEquals(kept, b.build(end).predictions)
    }

    @Test
    fun non_native_rows_are_ignored_for_the_error_and_for_the_veto() {
        val b = builder()
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 60.0)
        b.add(
            listOf(
                tick(t, residual = 0.5, provenance = CorpusProvenance.RECONSTRUCTED_BDD),
                tick(t + minute, residual = 0.5, provenance = CorpusProvenance.RECONSTRUCTED_TREATMENTS),
            ),
            glucose,
        )

        val e = b.build(end)

        assertEquals(0, b.answeredTicks)
        assertEquals(2, b.nonNativeTicks)
        assertEquals(0, e.predictions)
        assertEquals(0, e.hypo.hypoSetTicks)
        assertEquals(0, e.hypo.vetoEvents)
    }

    @Test
    fun ticks_outside_the_range_or_with_a_not_finite_output_are_not_counted() {
        val b = builder()
        b.add(
            listOf(
                tick(start - 1, residual = 0.1),
                tick(end + 1, residual = 0.1),
                tick(start + day, residual = Double.NaN),
            ),
            flat(start - minute, end + 2 * 60 * minute),
        )

        assertEquals(0, b.answeredTicks)
        assertEquals(0, b.build(end).predictions)
    }

    @Test
    fun an_adjustment_just_above_0_02_u_before_a_low_is_a_veto_event() {
        val b = builder()
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute + 1, 65.0)
        b.add(listOf(tick(t, residual = 0.021)), glucose)

        val e = b.build(end)

        assertEquals(1, e.hypo.hypoSetTicks)
        assertEquals(1, e.hypo.vetoEvents)
        assertEquals(t, e.hypo.worstTickMs)
        assertEquals(0.021, e.hypo.maxExcessU!!, eps)
    }

    @Test
    fun an_adjustment_of_exactly_0_02_u_before_a_low_is_not_a_veto_event() {
        val b = builder()
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 65.0)
        b.add(listOf(tick(t, residual = 0.02)), glucose)

        val e = b.build(end)

        assertEquals(1, e.hypo.hypoSetTicks)
        assertEquals(0, e.hypo.vetoEvents)
    }

    @Test
    fun the_excess_is_the_capped_adjustment_not_the_raw_output() {
        val b = builder()
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 65.0)
        // Baseline 0.08 U: cap 25 % = 0.02 U, so a raw 0.5 U gives a(t) = 0.02 U, no event.
        // Baseline 0: cap 0, so a(t) = 0. A negative output removes insulin: no event.
        b.add(
            listOf(
                tick(t, residual = 0.5, baseline = 0.08),
                tick(t + minute, residual = 0.5, baseline = 0.0),
                tick(t + 2 * minute, residual = -0.5),
            ),
            glucose,
        )

        val e = b.build(end)

        assertEquals(3, e.hypo.hypoSetTicks)
        assertEquals(0, e.hypo.vetoEvents)
        assertEquals(0.02, e.hypo.maxExcessU!!, eps)
    }

    @Test
    fun a_low_at_exactly_60_minutes_counts_and_one_ms_later_does_not() {
        val t = start + day
        val at60 = builder()
        at60.add(listOf(tick(t, residual = 0.5)), flat(t, t + 60 * minute) + GlucoseEntry(t + 60 * minute, 65.0))
        assertEquals(1, at60.build(end).hypo.vetoEvents)

        val after60 = builder()
        after60.add(listOf(tick(t, residual = 0.5)), flat(t, t + 60 * minute) + GlucoseEntry(t + 60 * minute + 1, 65.0))
        assertEquals(0, after60.build(end).hypo.hypoSetTicks)

        // A reading at the tick time itself is not "after" the tick.
        val atTick = builder()
        atTick.add(listOf(tick(t, residual = 0.5)), listOf(GlucoseEntry(t, 65.0)) + flat(t + 5 * minute, t + 60 * minute))
        assertEquals(0, atTick.build(end).hypo.hypoSetTicks)
    }

    @Test
    fun a_reading_of_70_is_not_a_low() {
        val b = builder()
        val t = start + day
        b.add(listOf(tick(t, residual = 0.5)), flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 70.0))
        assertEquals(0, b.build(end).hypo.hypoSetTicks)
    }

    @Test
    fun a_tick_whose_hour_is_not_over_is_not_judged() {
        val t = start + day
        val b = builder(glucoseKnownUntilMs = t + 60 * minute - 1)
        b.add(listOf(tick(t, residual = 0.5)), flat(t, t + 30 * minute) + GlucoseEntry(t + 30 * minute + 1, 60.0))

        val e = b.build(end)

        assertEquals(0, e.hypo.hypoSetTicks)
        assertNull(e.hypo.maxExcessU)
    }

    @Test
    fun the_veto_checks_rows_that_the_error_leaves_out() {
        val b = builder()
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 60.0)
        b.add(listOf(tick(t, residual = 0.5, outcome = null, flags = ExclusionFlags.F1_CGM_GAP)), glucose)

        val e = b.build(end)

        assertEquals(0, e.predictions)
        assertEquals(1, e.hypo.vetoEvents)
    }

    @Test
    fun no_prediction_gives_errors_of_zero_and_the_rule_refuses() {
        val e = builder().build(end)

        assertEquals(0, e.predictions)
        assertEquals(0.0, e.modelMaeU)
        assertEquals(0.0, e.constantRmseU)
        val blocks = ResidualPromotionRule.blocks(e, lastActivationMs = null, nowMs = end)
        assertTrue(PromotionBlock.TOO_FEW_PREDICTIONS in blocks)
        assertTrue(PromotionBlock.NOTHING_TO_LEARN in blocks)
    }

    @Test
    fun residual_excess_uses_the_stage0_cap_of_the_baseline() {
        assertEquals(0.05, HypoVetoRule.residualExcessU(0.5, 1.0), eps)
        assertEquals(-0.05, HypoVetoRule.residualExcessU(-0.5, 1.0), eps)
        assertEquals(0.025, HypoVetoRule.residualExcessU(0.5, 0.1), eps)
        assertEquals(0.01, HypoVetoRule.residualExcessU(0.01, 1.0), eps)
        assertEquals(0.0, HypoVetoRule.residualExcessU(0.5, 0.0), eps)
        // Unknown baseline: the largest stage 0 cap, the reading that rejects more.
        assertEquals(0.05, HypoVetoRule.residualExcessU(0.5, null), eps)
        assertEquals(0.05, HypoVetoRule.residualExcessU(0.5, Double.NaN), eps)
    }

    // ---- direct trial (spec 7 D7-19) ----------------------------------------------------------

    @Test
    fun direct_excess_is_the_trial_dose_minus_the_reference() {
        assertEquals(0.3, HypoVetoRule.directExcessU(0.5, 1.0, 1.2, 2.0)!!, eps)
        assertEquals(-0.7, HypoVetoRule.directExcessU(-0.5, 1.0, 1.2, 2.0)!!, eps)
        // maxSMB bounds the trial dose: min(1.5, 1.2) - 1.0.
        assertEquals(0.2, HypoVetoRule.directExcessU(0.5, 1.0, 1.0, 1.2)!!, eps)
        assertNull(HypoVetoRule.directExcessU(0.5, null, 1.0, 2.0))
        assertNull(HypoVetoRule.directExcessU(0.5, 1.0, null, 2.0))
    }

    @Test
    fun in_the_trial_the_veto_uses_the_excess_over_the_reference() {
        val t = start + day
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute, 65.0)
        // r = 0.01 would not be a veto event with the stage 0 cap, but the trial dose 1.01 is 0.31 U over the reference 0.7.
        val trial = ResidualShadowEvidenceBuilder(start, end, end + day, reference, directTrial = true)
        trial.add(listOf(tick(t, residual = 0.01, referenceSmb = 0.7, maxSmb = 2.0)), glucose)
        val e = trial.build(end)
        assertEquals(1, e.hypo.vetoEvents)
        assertEquals(0.31, e.hypo.maxExcessU!!, eps)

        val usual = builder()
        usual.add(listOf(tick(t, residual = 0.01, referenceSmb = 0.7, maxSmb = 2.0)), glucose)
        assertEquals(0, usual.build(end).hypo.vetoEvents)
    }

    @Test
    fun daily_errors_compare_the_model_with_the_reference() {
        val b = builder()
        val t1 = start + day
        val t2 = start + 2 * day
        // label 0.6. t1: model 0.5 (error 0.1); reference 1.2 on a baseline 1.0 = correction 0.2 (error 0.4).
        b.add(listOf(tick(t1, residual = 0.5, referenceSmb = 1.2)), flat(t1, t1 + 60 * minute))
        // An ML-influenced tick still counts for the screen.
        b.add(listOf(tick(t2, residual = 0.6, referenceSmb = 1.0, origin = SampleDecisionOrigin.ML, applied = 0.05)), flat(t2, t2 + 60 * minute))
        val days = b.dailyErrors()
        assertEquals(listOf(t1 / day, t2 / day), days.map { it.day })
        assertEquals(1, days[0].ticks)
        assertEquals(0.1, days[0].modelMaeU, eps)
        assertEquals(0.4, days[0].referenceMaeU, eps)
        assertEquals(0.0, days[1].modelMaeU, eps)
        assertEquals(0.6, days[1].referenceMaeU, eps)
    }
}
