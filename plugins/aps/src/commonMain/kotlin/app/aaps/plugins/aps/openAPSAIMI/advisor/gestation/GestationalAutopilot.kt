package app.aaps.plugins.aps.openAPSAIMI.advisor.gestation

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.todayIn
import kotlin.math.round
import kotlin.time.Clock

/**
 * 🤰 AIMI Gestational Autopilot.
 *
 * From the due date it works out the week of pregnancy (SA, weeks since the last period) and one
 * factor for the insulin need of that week. The loop multiplies the profile basal by it, divides ISF
 * and CR by it, and scales the SMB and IOB limits with it (see `applyGestationalAutopilot` and
 * `decideTickClockMaxSmb`).
 *
 * The curve is an average for type 1 pregnancies. It does not learn from the person. Needs differ a
 * lot between pregnancies, so the care team stays in charge of the settings.
 *
 * Safety rules kept here, so a test can hold them:
 * - the curve is continuous, there is no overnight jump;
 * - more than [POST_TERM_STOP_DAYS] days after the due date the mode stops by itself (factor 1.0),
 *   because the need falls sharply right after birth;
 * - a due date more than 280 days away cannot be a pregnancy, so it is treated as a wrong date.
 */
@SingleIn(AppScope::class)
class GestationalAutopilot @Inject constructor() {

    private val dateProvider: () -> LocalDate = { Clock.System.todayIn(TimeZone.currentSystemDefault()) }

    enum class Status {
        /** The factor is applied. */
        ACTIVE,

        /** Past the due date, still applied. The user must turn the mode off right after birth. */
        ACTIVE_PAST_DUE_DATE,

        /** More than [POST_TERM_STOP_DAYS] days past the due date: factor 1.0. */
        STOPPED_POST_TERM,

        /** The due date is more than 280 days away: factor 1.0. */
        DATE_TOO_FAR,
    }

    data class GestationalState(
        val gestationalWeek: Double, // SA (Semaines d'Aménorrhée)
        val trimester: Int, // 1, 2, 3
        val resistanceFactor: Double, // Multiplier for Basal (e.g., 1.5 = +50%)
        val description: String,
        val status: Status,
        val daysUntilDue: Int,
    ) {
        /** True when the factor is applied to the loop. */
        val applied: Boolean get() = status == Status.ACTIVE || status == Status.ACTIVE_PAST_DUE_DATE
    }

    /**
     * Calculate current gestational state based on Due Date
     * @param dueDate Expected date of delivery (40 SA)
     */
    fun calculateState(dueDate: LocalDate): GestationalState = calculateState(dueDate, dateProvider())

    /** Same as [calculateState] with an explicit [today], for tests. */
    fun calculateState(dueDate: LocalDate, today: LocalDate): GestationalState {
        val daysUntilDue = today.daysUntil(dueDate)

        // Standard pregnancy is 280 days (40 weeks)
        val daysPregnant = PREGNANCY_DAYS - daysUntilDue
        val sa = (daysPregnant / 7.0).coerceIn(0.0, MAX_WEEK)

        val trimester = when {
            sa < 14 -> 1
            sa < 28 -> 2
            else -> 3
        }

        val status = when {
            daysUntilDue > PREGNANCY_DAYS -> Status.DATE_TOO_FAR
            daysUntilDue < -POST_TERM_STOP_DAYS -> Status.STOPPED_POST_TERM
            daysUntilDue < 0 -> Status.ACTIVE_PAST_DUE_DATE
            else -> Status.ACTIVE
        }
        val factor = if (status == Status.ACTIVE || status == Status.ACTIVE_PAST_DUE_DATE) factorForWeek(sa) else 1.0

        val desc = when (status) {
            Status.STOPPED_POST_TERM -> "Post term: mode stopped, turn it off"
            Status.DATE_TOO_FAR -> "Due date too far away: check the date"
            Status.ACTIVE_PAST_DUE_DATE -> "Past due date: turn off right after birth"
            Status.ACTIVE -> when {
                factor < 1.0 -> "T1 Sensitivity (Protect Hypo)"
                factor > 1.5 -> "T3 High Resistance (Aggressive)"
                daysUntilDue < 3 -> "Near Term (Be Ready)"
                else -> "T${trimester} Progressive"
            }
        }

        return GestationalState(
            gestationalWeek = sa,
            trimester = trimester,
            resistanceFactor = round(factor * 100.0) / 100.0,
            description = desc,
            status = status,
            daysUntilDue = daysUntilDue,
        )
    }

    /**
     * Recommends profile adjustments
     */
    fun getProfileMultipliers(state: GestationalState): Map<String, Double> {
        val f = state.resistanceFactor
        // Basal increases with resistance
        // ISF decreases with resistance (inverse)
        // CR decreases with resistance (inverse) - stronger ratio
        return mapOf(
            "basal" to f,
            "isf" to (1.0 / f),
            "cr" to (1.0 / f)
        )
    }

    companion object {

        const val PREGNANCY_DAYS = 280
        const val MAX_WEEK = 42.0

        /** Days after the due date when the mode stops by itself (42 SA). */
        const val POST_TERM_STOP_DAYS = 14

        /**
         * While the mode is applied, the loop target is never higher than this. 100 mg/dL is the middle
         * of the 65–140 mg/dL range used in pregnancy. A lower target set by the user is kept, a temp
         * target is never touched, and the raised target that AIMI uses while BG falls is kept.
         */
        const val TARGET_CEILING_MGDL = 100.0

        /**
         * Factor of the insulin need for a week of pregnancy (SA).
         *
         * Straight lines between these points, so the factor moves a little every day and never jumps:
         * - 0–7 SA: 0.95; 9–12 SA: 0.85 (more sensitive, more risk of hypo); 14 SA: 1.0;
         * - 14 → 28 SA: 1.0 → 1.4 (placenta grows);
         * - 28 → 36 SA: 1.4 → 1.8 (highest need);
         * - 36 → 38 SA: 1.8 → 1.7, then 1.7 to the end.
         */
        /**
         * The part of the pregnancy factor that the dynamic ISF still needs.
         *
         * The dynamic ISF is built from the recent total daily insulin (1800/TDD and a TDD average). When
         * the need has already gone up, the TDD has gone up too, and the dynamic ISF has already come down
         * by about [tddNow] / [tddBeforePregnancy]. Dividing it again by the full [curveFactor] would count
         * the same rise twice. So the dynamic ISF gets only what is left: `curveFactor / (tddNow / tddBefore)`.
         *
         * The result always stays between 1.0 and [curveFactor]: it never goes further than the curve, and
         * never the other way round. Without a usable [tddBeforePregnancy] (0 = not set) or [tddNow], the
         * full [curveFactor] is used, as before.
         */
        fun dynamicIsfFactor(curveFactor: Double, tddNow: Double, tddBeforePregnancy: Double): Double {
            if (!curveFactor.isFinite() || curveFactor <= 0.0) return 1.0
            if (!tddBeforePregnancy.isFinite() || tddBeforePregnancy <= 0.0) return curveFactor
            if (!tddNow.isFinite() || tddNow <= 0.0) return curveFactor
            val alreadyRisen = tddNow / tddBeforePregnancy
            val low = minOf(1.0, curveFactor)
            val high = maxOf(1.0, curveFactor)
            return (curveFactor / alreadyRisen).coerceIn(low, high)
        }

        fun factorForWeek(sa: Double): Double {
            val w = sa.coerceIn(0.0, MAX_WEEK)
            for (i in 1 until CURVE.size) {
                val (w0, f0) = CURVE[i - 1]
                val (w1, f1) = CURVE[i]
                if (w <= w1) return f0 + (f1 - f0) * (w - w0) / (w1 - w0)
            }
            return CURVE.last().second
        }

        private val CURVE = listOf(
            0.0 to 0.95,
            7.0 to 0.95,
            9.0 to 0.85,
            12.0 to 0.85,
            14.0 to 1.0,
            28.0 to 1.4,
            36.0 to 1.8,
            38.0 to 1.7,
            MAX_WEEK to 1.7,
        )
    }
}
