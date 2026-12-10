// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [ShadowEvidenceBuilder]. Synthetic values only: no real data. */
class ShadowEvidenceBuilderTest {

    private val minute = 60_000L
    private val day = 24L * 60L * minute
    private val start = 1_800_000_000_000L
    private val end = start + 20 * day
    private val eps = 1e-9

    private fun builder(glucoseKnownUntilMs: Long = end + day) = ShadowEvidenceBuilder(start, end, glucoseKnownUntilMs)

    /**
     * A tick whose label D7-3 is `delivered + (outcome - pred) / 50`, bounded to [0, maxSmb]. With
     * the defaults: 0.5 + (130 - 100) / 50 = 1.1 U.
     */
    private fun tick(
        at: Long,
        model: Double,
        uamModel: Double? = 0.5,
        maxSmb: Double? = 2.0,
        delivered: Double? = 0.5,
        outcome: Double? = 130.0,
        flags: Int = 0,
    ) = ShadowTick(
        tickMs = at,
        modelValueU = model,
        uamModelValueU = uamModel,
        maxSmbU = maxSmb,
        deliveredSmbU = delivered,
        outcomeBg30Mgdl = outcome,
        predBg30Mgdl = 100.0,
        sensUsedMgdlPerU = 50.0,
        exclusionFlags = flags,
    )

    private fun flat(from: Long, to: Long, mgdl: Double = 120.0) =
        (0..((to - from) / (5 * minute))).map { GlucoseEntry(from + it * 5 * minute, mgdl) }

    @Test
    fun mae_of_model_and_uam_model_on_the_same_labelled_ticks() {
        val b = builder()
        val t1 = start + day
        val t2 = start + 2 * day
        // t1: label 1.1, model 1.0 (error 0.1), UAM model 0.5 (error 0.6).
        // t2: label 0.0 (delivered 0, outcome = pred), model 0.2 (error 0.2), UAM model 0.0 (error 0.0).
        b.add(listOf(tick(t1, model = 1.0)), flat(t1, t1 + 60 * minute))
        b.add(listOf(tick(t2, model = 0.2, uamModel = 0.0, delivered = 0.0, outcome = 100.0)), flat(t2, t2 + 60 * minute))

        val e = b.build(recordedAtMs = end)

        assertEquals(start, e.fromMs)
        assertEquals(end, e.toMs)
        assertEquals(2, e.predictions)
        assertEquals(0.15, e.modelMaeU, eps)
        assertEquals(0.30, e.uamModelMaeU, eps)
        assertEquals(0, e.hypo.hypoSetTicks)
        assertEquals(0, e.hypo.vetoEvents)
    }

    @Test
    fun ticks_without_label_or_with_a_corpus_filter_are_not_predictions() {
        val b = builder()
        val t = start + day
        b.add(
            listOf(
                tick(t, model = 1.0, delivered = null),
                tick(t + 5 * minute, model = 1.0, maxSmb = null),
                tick(t + 10 * minute, model = 1.0, flags = ExclusionFlags.F1_CGM_GAP),
                tick(t + 15 * minute, model = 1.0, flags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
                tick(t + 20 * minute, model = 1.0, uamModel = null),
                tick(t + 25 * minute, model = 1.0, uamModel = Double.NaN),
                // F6 (SMB shadow) is a marker in the corpus, not a filter: this one counts.
                tick(t + 30 * minute, model = 1.0, flags = ExclusionFlags.F6_SMB_SHADOW),
            ),
            flat(t, t + 2 * 60 * minute),
        )

        val e = b.build(end)

        assertEquals(7, b.answeredTicks)
        assertEquals(1, e.predictions)
    }

    @Test
    fun the_uam_model_value_is_bounded_to_max_smb_like_the_label() {
        val b = builder()
        val t = start + day
        // Label 1.1 bounded to maxSmb 1.0 = 1.0. The UAM model value 3.0 is read as 1.0, model 1.5 as 1.0.
        b.add(listOf(tick(t, model = 1.5, uamModel = 3.0, maxSmb = 1.0)), flat(t, t + 60 * minute))

        val e = b.build(end)

        assertEquals(1, e.predictions)
        assertEquals(0.0, e.modelMaeU, eps)
        assertEquals(0.0, e.uamModelMaeU, eps)
    }

    @Test
    fun a_low_in_the_hour_after_a_tick_with_an_excess_is_a_veto_event() {
        val b = builder()
        val t = start + day
        // Excess min(0.5 ; 2.0) - 0.1 = 0.4 U, above 0.02 U. A reading of 65 mg/dL 30 minutes later.
        val glucose = flat(t, t + 60 * minute) + GlucoseEntry(t + 30 * minute + 1, 65.0)
        b.add(listOf(tick(t, model = 0.5, uamModel = 0.1)), glucose)

        val e = b.build(end)

        assertEquals(1, e.hypo.hypoSetTicks)
        assertEquals(1, e.hypo.vetoEvents)
        assertEquals(t, e.hypo.worstTickMs)
        assertEquals(0.4, e.hypo.maxExcessU!!, eps)
    }

    @Test
    fun a_low_with_no_excess_is_in_the_set_but_is_not_an_event() {
        val b = builder()
        val t = start + day
        // Excess 0.51 - 0.5 = 0.01 U: not above 0.02 U.
        b.add(listOf(tick(t, model = 0.51, uamModel = 0.5)), flat(t, t + 60 * minute, mgdl = 60.0))

        val e = b.build(end)

        assertEquals(1, e.hypo.hypoSetTicks)
        assertEquals(0, e.hypo.vetoEvents)
    }

    @Test
    fun only_readings_in_the_hour_after_the_tick_count() {
        val b = builder()
        val t1 = start + day
        val t2 = start + 2 * day
        val t3 = start + 3 * day
        b.add(
            listOf(tick(t1, model = 1.0, uamModel = 0.0), tick(t2, model = 1.0, uamModel = 0.0), tick(t3, model = 1.0, uamModel = 0.0)),
            listOf(
                // At the tick itself: not after it.
                GlucoseEntry(t1, 50.0),
                // One millisecond after the hour: too late.
                GlucoseEntry(t2 + 60 * minute + 1, 50.0),
                // Exactly at the end of the hour: counts.
                GlucoseEntry(t3 + 60 * minute, 50.0),
            ),
        )

        val e = b.build(end)

        assertEquals(1, e.hypo.hypoSetTicks)
        assertEquals(1, e.hypo.vetoEvents)
        assertEquals(t3, e.hypo.worstTickMs)
    }

    @Test
    fun an_unknown_uam_model_value_counts_as_zero_for_the_veto() {
        val b = builder()
        val t = start + day
        b.add(listOf(tick(t, model = 0.1, uamModel = null)), flat(t, t + 60 * minute, mgdl = 60.0))

        val e = b.build(end)

        assertEquals(1, e.hypo.vetoEvents)
        assertEquals(0.1, e.hypo.maxExcessU!!, eps)
    }

    @Test
    fun a_tick_whose_hour_is_not_over_is_not_in_the_set() {
        val t = end - 10 * minute
        val b = builder(glucoseKnownUntilMs = end)
        b.add(listOf(tick(t, model = 1.0, uamModel = 0.0)), flat(t, t + 60 * minute, mgdl = 50.0))

        assertEquals(0, b.build(end).hypo.hypoSetTicks)
    }

    @Test
    fun ticks_outside_the_shadow_range_are_not_counted() {
        val b = builder()
        b.add(
            listOf(tick(start - 1, model = 1.0, uamModel = 0.0), tick(end + 1, model = 1.0, uamModel = 0.0)),
            flat(start - 60 * minute, end + 2 * 60 * minute, mgdl = 50.0),
        )

        val e = b.build(end)

        assertEquals(0, b.answeredTicks)
        assertEquals(0, e.predictions)
        assertEquals(0, e.hypo.hypoSetTicks)
    }

    @Test
    fun no_prediction_gives_zero_errors_and_the_rule_refuses() {
        val e = builder().build(end)

        assertEquals(0, e.predictions)
        assertEquals(0.0, e.modelMaeU)
        assertEquals(0.0, e.uamModelMaeU)
        assertNull(e.hypo.worstTickMs)
        val blocks = PromotionRule.blocks(e, lastActivationMs = null, nowMs = end)
        assertTrue(PromotionBlock.TOO_FEW_PREDICTIONS in blocks)
        assertTrue(PromotionBlock.NOT_BETTER_THAN_UAM_MODEL in blocks)
    }
}
