package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.plugins.aps.openAPSAIMI.Interpretable
/**
 * Distinct IOB / COB / UAM / ZT prediction paths for graphing and safety composite (Phase 4A).
 * [hybrid] matches legacy [AdvancedPredictionEngine.predict] — insulin + COB + UAM momentum combined.
 *
 * Wave4 H3: when endogenous reversion is enabled, insulin-only series share EGP with hybrid.
 * [insulinPathMinRawMgdl] / [insulinPathMinSoftMgdl] support JSON study (pre-EGP vs published).
 * Field correction 2026-07-22: Guard A caps the EGP anchor at current BG; Guard B suspends EGP on
 * hard falls ([endogenousReversionSuppressedByTrend]).
 */
data class AdvancedPredictionCurves(
    val iob: List<Double>,
    val cob: List<Double>,
    val uam: List<Double>,
    val zt: List<Double>,
    val hybrid: List<Double>,
    /** Min of insulin-only points before EGP lift (null if not tracked). */
    val insulinPathMinRawMgdl: Double? = null,
    /** Min of published insulin-only points after EGP (null if not tracked). */
    val insulinPathMinSoftMgdl: Double? = null,
    /** True when EGP actually raised at least one insulin-only step. */
    val endogenousReversionOnInsulinCurves: Boolean = false,
    /** Guard B — true when EGP was suspended for this tick because BG was falling hard. */
    val endogenousReversionSuppressedByTrend: Boolean = false,
    /**
     * Minimum of the insulin-only path **with the numeric floor removed**, so a published minimum of
     * 39 can be told apart from a genuine forecast of 39.
     *
     * The published paths clip every step into `[NUMERIC_FLOOR, NUMERIC_CEILING]`, and that clip is
     * absorbing: once a step lands on the floor the path stays there for the rest of the horizon. A
     * consumer reading the published minimum therefore cannot distinguish "this patient is predicted
     * to reach 39" from "the arithmetic ran off the bottom of the scale and stopped". Those two need
     * opposite responses, and the second is common during an undeclared meal, where the insulin-only
     * path subtracts `IOB x ISF` from the current BG with no appearance term on the other side.
     *
     * This value is diagnostic only. Nothing doses on it.
     */
    val insulinPathMinUnclippedMgdl: Double? = null,
    /**
     * How many horizon steps were clipped at the numeric floor, on any of the four curves that can
     * reach it. 0 means the published min is real.
     *
     * It used to count only `IOB`. The same subtraction of `insulinImpact` drives IOB, COB, UAM and
     * the hybrid, so a run that clips clips several of them, and counting one was counting a part.
     */
    val numericFloorClippedSteps: Int = 0,
    /**
     * The lowest value any curve reached **before** the floor clipped it, null when none did.
     *
     * The twin of [hybridTerminalUnclippedMgdl], and it exists for the same reason: the ceiling
     * already kept what it reached, while the floor threw it away. A curve held at 39 therefore
     * read like a forecast of 39, whether the arithmetic had reached 38 or -68.
     *
     * The difference between those two is not academic. A value below zero is not a low glucose,
     * it is a model that has left its domain: the insulin term alone has taken the path further
     * than any glucose can fall. Measured on one 24 h export of a small child (profile ISF 250 to
     * 400 mg/dL per unit), the raw path ran below zero on 13 % of ticks and below the floor on
     * 36 %. The same export from an adult at ISF ~65 shows far less, because the term that drives
     * the dive is proportional to the sensitivity.
     *
     * Diagnostic only. Nothing doses on it. It exists so that a consumer **can** tell the two
     * apart, which today nothing can.
     */
    val floorReachedMgdl: Double? = null,
    /**
     * How many horizon steps of the hybrid curve were clipped at the numeric ceiling, and the value
     * the curve reached before any clipping.
     *
     * Only the floor was counted. So a dosing value of 401 that had been held there for forty steps
     * read exactly like a forecast of 401, and nothing downstream could tell them apart. Measured
     * on 108 days of one phone, the value sits on the ceiling on 8 % of ticks.
     *
     * Diagnostic only. Nothing doses on either of them.
     */
    val numericCeilingClippedSteps: Int = 0,
    /** The hybrid terminal before the ceiling, null when it never reached it. */
    val hybridTerminalUnclippedMgdl: Double? = null,
    /** The sensitivity (mg/dL/U) the engine actually integrated. Not always the commanded value. */
    val effectiveSensitivityUsedMgdlPerU: Double? = null,
) {
    val uamTerminal: Double? get() = uam.lastOrNull()?.takeIf { it.isFinite() }
    val cobTerminal: Double? get() = cob.lastOrNull()?.takeIf { it.isFinite() }
    val hybridTerminal: Double? get() = hybrid.lastOrNull()?.takeIf { it.isFinite() }

    /**
     * The dosing terminal with the reason it may mean nothing.
     *
     * [hybridTerminal] is a bare number, and on this corpus it sat on the 401 ceiling on 6.7 % of
     * ticks carrying 36.4 % of the insulin. A reader of the number alone cannot tell a forecast of
     * 401 from a computation that left the range at 401 and stopped. See [Interpretable].
     *
     * Nothing doses on this yet: the existing callers read [hybridTerminal] and are untouched.
     */
    val hybridTerminalInterpretable: Interpretable?
        get() = hybridTerminal?.let {
            Interpretable.glucoseFromCurve(
                clipped = it,
                reached = hybridTerminalUnclippedMgdl ?: floorReachedMgdl,
                floor = AdvancedPredictionEngine.NUMERIC_FLOOR_MGDL,
                ceiling = AdvancedPredictionEngine.NUMERIC_CEILING_MGDL,
            )
        }

    /**
     * The path minimum with the reason it may mean nothing. This is the one that matters for a hypo
     * guard: the raw path ran below zero on 35.5 % of ticks, and the clipped value says 39 either
     * way.
     */
    val pathMinInterpretable: Interpretable?
        get() = insulinPathMinSoftMgdl?.let {
            Interpretable.glucoseFromCurve(
                clipped = it,
                reached = floorReachedMgdl ?: insulinPathMinUnclippedMgdl,
                floor = AdvancedPredictionEngine.NUMERIC_FLOOR_MGDL,
                ceiling = AdvancedPredictionEngine.NUMERIC_CEILING_MGDL,
            )
        }
}
