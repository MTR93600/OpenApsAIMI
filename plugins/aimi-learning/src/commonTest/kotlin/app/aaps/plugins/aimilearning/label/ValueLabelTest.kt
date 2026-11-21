// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.label

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Spec 7, decision D7-3. Synthetic values only. */
class ValueLabelTest {

    private fun label(
        delivered: Double? = 0.5,
        outcome: Double? = 150.0,
        pred: Double? = 150.0,
        sens: Double? = 50.0,
        maxSmb: Double? = 2.0,
    ) = ValueLabel.compute(delivered, outcome, pred, sens, maxSmb)

    @Test
    fun a_perfect_prediction_gives_the_delivered_dose() {
        assertEquals(0.5, label()!!, 1e-12)
    }

    @Test
    fun bg_higher_than_predicted_adds_insulin() {
        // (200 - 150) / 50 = 1.0 U more.
        assertEquals(1.5, label(outcome = 200.0)!!, 1e-12)
    }

    @Test
    fun bg_lower_than_predicted_removes_insulin() {
        // (140 - 150) / 50 = -0.2 U.
        assertEquals(0.3, label(outcome = 140.0)!!, 1e-12)
    }

    @Test
    fun the_label_is_never_below_zero() {
        assertEquals(0.0, label(outcome = 60.0)!!, 0.0)
    }

    @Test
    fun the_label_is_never_above_max_smb() {
        assertEquals(2.0, label(outcome = 400.0)!!, 0.0)
        assertEquals(0.0, label(outcome = 400.0, maxSmb = 0.0)!!, 0.0)
    }

    @Test
    fun no_dose_and_a_good_prediction_is_zero() {
        assertEquals(0.0, label(delivered = 0.0)!!, 0.0)
    }

    @Test
    fun a_missing_input_gives_no_label() {
        assertNull(label(delivered = null))
        assertNull(label(outcome = null))
        assertNull(label(pred = null))
        assertNull(label(sens = null))
        assertNull(label(maxSmb = null))
    }

    @Test
    fun a_value_that_is_not_finite_gives_no_label() {
        assertNull(label(delivered = Double.NaN))
        assertNull(label(outcome = Double.POSITIVE_INFINITY))
        assertNull(label(pred = Double.NaN))
        assertNull(label(sens = Double.POSITIVE_INFINITY))
        assertNull(label(maxSmb = Double.NaN))
    }

    @Test
    fun an_isf_of_zero_or_less_gives_no_label() {
        assertNull(label(sens = 0.0))
        assertNull(label(sens = -10.0))
    }

    @Test
    fun a_negative_dose_or_max_smb_gives_no_label() {
        assertNull(label(delivered = -0.1))
        assertNull(label(maxSmb = -1.0))
    }
}
