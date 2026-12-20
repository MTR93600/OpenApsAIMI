package app.aaps.plugins.aps.openAPSAIMI

/**
 * Why a number that came out of a computation carries no information.
 *
 * ## The defect this names
 *
 * Several parts of the loop answer `0`, or a clamp bound, for reasons that need opposite responses,
 * and nothing downstream can tell them apart. Measured on one phone over 2026-11-11 to 2026-12-20:
 *
 *  - the prediction curves clip every step into `[39, 401]`, and the clip is absorbing. The raw path
 *    ran **below zero on 35.5 % of ticks** and below the floor on 48.4 %, and 38.4 % of the insulin
 *    went out on a tick whose curve had left the representable range. A reader of the clipped value
 *    sees 39 and cannot say whether the arithmetic reached 38 or -68.
 *  - `UamPurePredictor` returns `0` for a schema mismatch, for a raw output that is not finite, for
 *    a raw output above 30 U, and for a true "no insulin needed".
 *  - the dose-facing terminal sat on the 401 ceiling on 6.7 % of ticks and on 36.4 % of the insulin.
 *
 * A glucose of -68 mg/dL is not a low forecast, it is a model outside its domain. A model that
 * cannot read its inputs has not decided that no insulin is needed. **The two need opposite
 * responses, and a bare `0` asks for the dangerous one.**
 *
 * ## What this is, and what it is not
 *
 * It is a label travelling beside a value, so a consumer can ask the question. It changes no dose by
 * itself: a caller that ignores it behaves exactly as before. The point is that a caller **can**
 * ask, which today nothing can.
 */
enum class DegenerateState {

    /** The value is a real reading of the thing it names. */
    USABLE,

    /** The computation left the representable range: an infinity, a NaN, or a glucose below zero. */
    OUT_OF_DOMAIN,

    /** The value sits on a clamp bound, so the real value is at or beyond it and is not known. */
    ON_A_RAIL,

    /** The inputs could not be read, so the component has no opinion. Not "no insulin needed". */
    NO_INPUT,

    /** The answer was refused by a plausibility check, so its size is not believed. */
    NOT_BELIEVED,
}

/**
 * One number and the reason it may mean nothing.
 *
 * @param value the number as it is used today, unchanged, so an existing caller is not touched.
 * @param state why it carries no information, or [DegenerateState.USABLE].
 */
data class Interpretable(
    val value: Double,
    val state: DegenerateState = DegenerateState.USABLE,
) {

    /** True when the value may be read as the quantity it names. */
    val usable: Boolean get() = state == DegenerateState.USABLE

    /** The value, or null when it carries no information. For a caller that wants the question asked. */
    val orNull: Double? get() = value.takeIf { usable }

    companion object {

        /** A value that means what it says. */
        fun usable(value: Double): Interpretable = Interpretable(value, DegenerateState.USABLE)

        /**
         * A glucose that came out of a curve, labelled against the clamp bounds it was cut to.
         *
         * @param clipped the value after the clamp, which is what the loop reads today.
         * @param reached what the path reached before the clamp, null when it never left the range.
         * @param floor the lower clamp bound, [ceiling] the upper one.
         */
        fun glucoseFromCurve(clipped: Double, reached: Double?, floor: Double, ceiling: Double): Interpretable {
            if (!clipped.isFinite()) return Interpretable(clipped, DegenerateState.OUT_OF_DOMAIN)
            if (reached != null && reached < 0.0) return Interpretable(clipped, DegenerateState.OUT_OF_DOMAIN)
            if (clipped <= floor || clipped >= ceiling) return Interpretable(clipped, DegenerateState.ON_A_RAIL)
            return Interpretable(clipped, DegenerateState.USABLE)
        }
    }
}
