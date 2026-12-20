package app.aaps.plugins.aps.openAPSAIMI.physio.pattern

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class PhysiologicalPatternPolicyTest {

    @Test
    fun meal_active_publishes_soft_proposal_while_protective_hard_still_binds() {
        val snapshot = PhysiologicalPatternPolicy.aggregate(
            listOf(
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.MEAL_UNDECLARED_FAST,
                    confidence = 0.88,
                    reason = "mealLike",
                ),
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.EXERCISE_ACUTE,
                    confidence = 0.85,
                    reason = "steps+hr",
                ),
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.MEAL_FIRST_WAVE,
                    confidence = 0.80,
                    reason = "FIRST_WAVE",
                ),
            ),
        )

        assertThat(snapshot.smbCapU!!).isWithin(0.01).of(1.20)
        assertThat(snapshot.smbCapKind).isEqualTo(PatternCapKind.SOFT)
        assertThat(snapshot.mealPatternCap?.kind).isEqualTo(PatternCapKind.SOFT)
        // Soft meal is a proposal for Harmonia; co-active HARD protectors still bind via min().
        assertThat(snapshot.softProposedCapU()!!).isWithin(0.01).of(1.20)
        assertThat(snapshot.hardBindingCapU()!!).isWithin(0.01).of(0.40)
        assertThat(snapshot.suppressHyperRelease).isFalse()
        assertThat(snapshot.suppressMealInterpretation).isFalse()
    }

    @Test
    fun meal_soft_alone_has_no_hard_binding_cap() {
        val snapshot = PhysiologicalPatternPolicy.aggregate(
            listOf(
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.MEAL_FIRST_WAVE,
                    confidence = 0.80,
                    reason = "FIRST_WAVE",
                ),
            ),
        )
        assertThat(snapshot.softProposedCapU()!!).isWithin(0.01).of(1.20)
        assertThat(snapshot.hardBindingCapU()).isNull()
    }

    @Test
    fun non_meal_context_keeps_restrictive_hard_min_cap() {
        val snapshot = PhysiologicalPatternPolicy.aggregate(
            listOf(
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.EXERCISE_ACUTE,
                    confidence = 0.85,
                    reason = "steps+hr",
                ),
                PhysiologicalPatternReading(
                    id = PhysiologicalPatternId.IOB_STACKING_SURVEILLANCE,
                    confidence = 0.88,
                    reason = "surveillance",
                ),
            ),
        )

        assertThat(snapshot.smbCapU!!).isWithin(0.01).of(0.40)
        assertThat(snapshot.smbCapKind).isEqualTo(PatternCapKind.HARD)
        assertThat(snapshot.hardBindingCapU()!!).isWithin(0.01).of(0.40)
        assertThat(snapshot.softProposedCapU()).isNull()
        assertThat(snapshot.suppressHyperRelease).isTrue()
    }

    @Test
    fun catalog_marks_first_wave_and_undeclared_as_soft() {
        assertThat(PhysiologicalPatternCatalog.definitionOf(PhysiologicalPatternId.MEAL_FIRST_WAVE).capKind)
            .isEqualTo(PatternCapKind.SOFT)
        assertThat(PhysiologicalPatternCatalog.definitionOf(PhysiologicalPatternId.MEAL_UNDECLARED_FAST).capKind)
            .isEqualTo(PatternCapKind.SOFT)
        // A guard answering a measured state, so PROTECTIVE; a standing belief, so HARD. Both bind.
        assertThat(PhysiologicalPatternCatalog.definitionOf(PhysiologicalPatternId.EXERCISE_ACUTE).capKind)
            .isEqualTo(PatternCapKind.PROTECTIVE)
        assertThat(PhysiologicalPatternCatalog.definitionOf(PhysiologicalPatternId.POOR_SLEEP_MORNING_RISE).capKind)
            .isEqualTo(PatternCapKind.HARD)
    }

    /**
     * The split must stay dose-neutral: every kind except SOFT takes part in the binding min().
     *
     * If a later change makes PROTECTIVE and HARD behave differently, this test is the place that
     * says so out loud, because every min() path in the loop reads [PatternCapKind.bindsMin].
     */
    @Test
    fun only_a_soft_cap_stays_out_of_the_binding_min() {
        assertThat(PatternCapKind.SOFT.bindsMin).isFalse()
        assertThat(PatternCapKind.HARD.bindsMin).isTrue()
        assertThat(PatternCapKind.PROTECTIVE.bindsMin).isTrue()
    }

    /** A pattern that holds a cap must say which of the two meanings it carries. */
    @Test
    fun every_capped_pattern_has_a_deliberate_kind() {
        val capped = PhysiologicalPatternCatalog.all.filter { it.smbCapFraction != null }
        assertThat(capped).isNotEmpty()
        val protective = capped.filter { it.capKind == PatternCapKind.PROTECTIVE }.map { it.id }
        assertThat(protective).containsExactly(
            PhysiologicalPatternId.EXERCISE_ACUTE,
            PhysiologicalPatternId.POST_EXERCISE_SENSITIVITY,
            PhysiologicalPatternId.EXERCISE_LOCKOUT,
            PhysiologicalPatternId.IOB_STACKING_SURVEILLANCE,
            PhysiologicalPatternId.POST_HYPO_REBOUND,
            PhysiologicalPatternId.CONTEXT_ACTIVITY_INTENT,
        )
        // No endocrine belief may claim a guard's authority.
        val endocrineProtective = capped.filter {
            it.category == PhysiologicalPatternCategory.ENDOCRINE && it.capKind == PatternCapKind.PROTECTIVE
        }
        assertThat(endocrineProtective).isEmpty()
    }
}
