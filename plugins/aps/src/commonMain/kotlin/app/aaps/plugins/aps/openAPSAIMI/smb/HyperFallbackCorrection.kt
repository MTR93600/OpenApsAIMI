package app.aaps.plugins.aps.openAPSAIMI.smb

import app.aaps.plugins.aps.openAPSAIMI.DegenerateState
import kotlin.math.min

/**
 * A conventional correction, proposed only when the producer of the tick has no opinion.
 *
 * ## The hole it fills
 *
 * Above 180 mg/dL the thing that proposes a dose goes quiet. Measured on one adult phone over
 * 2026-11-11 to 2026-12-20: the dose-facing model answers exactly 0 on **86 % of ticks above 180**
 * and **93 % above 220**. On a small child's loop, with no trained model and no refinement at all,
 * the same silence appears. The loop then has **no producer**, and the chain below it has nothing
 * to reduce: the guards are healthy, they simply bound a zero.
 *
 * `aggressiveRiseSmbFloorU` was the de facto answer, and it is not a good one. It reads a rise, not
 * an absence of opinion; it writes a fixed preference (1.0 U) rather than a quantity related to the
 * gap; it sits **upstream of `ControlBarrierShield`**, so no guard can see it; and it has no memory,
 * so it re-arms every tick - its own KDoc measured that as a 19 U/h floor for as long as a rise
 * lasted. Switching it off on 2026-12-20 is what made the silence visible.
 *
 * ## What this does instead
 *
 * It **proposes**, it never writes. The value goes into the same chain as any other demand, so the
 * barrier, the PKPD guards, the throttle, the refractory and every cap still apply - and on this
 * corpus that chain keeps about 18 % of the ticks it sees, at about half the asked value.
 *
 * Measured on the 321 ticks where the producer was silent above 180: at
 * [DEFAULT_FRACTION_OF_CLASSIC] the proposal totals 104.9 U over 15.6 days, which the chain reduces
 * to roughly 10 U - about 2 % of the 498 U delivered in that period. For scale, the classic
 * correction on those same ticks has a median of 1.85 U and the old floor created 2.2 U per tick.
 *
 * ## Why it also matters for training
 *
 * A loop that never doses in hyperglycaemia writes a corpus that never shows a dose in
 * hyperglycaemia, and the next model learns that hyperglycaemia asks for nothing. The recorded
 * median dose falls from 0.17 U at 100-140 mg/dL to 0.04 U above 220. A proposal that reaches the
 * pump also reaches the training row, which is the only way that loop opens.
 *
 * ## What it must never do
 *
 * It must not fire when the producer **decided** that nothing is needed. Today a bare `0` cannot
 * tell "I decided nothing" from "I have no opinion", which is the defect [DegenerateState] names.
 * Until that state is carried all the way to this call site, [propose] takes it as a parameter and
 * **refuses to arm on [DegenerateState.USABLE]**: a producer that answered usably and said zero is
 * believed.
 */
object HyperFallbackCorrection {

    /** No proposal below this glucose, whatever the producer said. */
    const val MIN_BG_MGDL = 180.0

    /**
     * Share of the classic correction `(bg - target) / isf` the fallback asks for.
     *
     * Not the whole correction: this fires where the model has no opinion, which is where the loop
     * knows least. Measured over 15.6 days, 0.15 asks 72.2 U and 0.25 asks 104.9 U on the same
     * ticks; above 0.40 the total barely moves because `maxSMB` and the IOB headroom already bind.
     */
    const val DEFAULT_FRACTION_OF_CLASSIC = 0.25

    /** A fall this steep means the problem is solving itself. No proposal then. */
    const val FALLING_MGDL_PER_5MIN = -2.0

    /** The name this stage carries in the binding trace, so it can be counted afterwards. */
    const val STAGE_NAME = "HYPER_FALLBACK"

    /**
     * One tick's proposal.
     *
     * @property units what the fallback asks for, 0 when it does not arm.
     * @property armed true when it proposes something.
     * @property reason why it did not arm, for the trace. Empty when [armed].
     */
    data class Proposal(val units: Double, val armed: Boolean, val reason: String)

    private fun refused(reason: String) = Proposal(0.0, false, reason)

    /**
     * Weighs one tick. Pure: no clock, no preference, no state, so a replay gives the same answer.
     *
     * @param producerUnits what the producer of this tick proposed, in U.
     * @param producerState why [producerUnits] may carry no information.
     * @param bgMgdl current glucose.
     * @param targetBgMgdl the target of this tick.
     * @param isfMgdlPerU the sensitivity the dose really uses, mg/dL per unit.
     * @param maxSmbU the ceiling of this tick, which the proposal never exceeds.
     * @param iobHeadroomU how much insulin on board is still allowed, which it never exceeds either.
     * @param deltaMgdlPer5min the 15 minute average delta.
     * @param fractionOfClassic see [DEFAULT_FRACTION_OF_CLASSIC].
     */
    fun propose(
        producerUnits: Double,
        producerState: DegenerateState,
        bgMgdl: Double,
        targetBgMgdl: Double,
        isfMgdlPerU: Double,
        maxSmbU: Double,
        iobHeadroomU: Double,
        deltaMgdlPer5min: Double,
        fractionOfClassic: Double = DEFAULT_FRACTION_OF_CLASSIC,
    ): Proposal {
        if (producerState == DegenerateState.USABLE) return refused("producer_decided")
        if (producerUnits > 0.0) return refused("producer_already_asked")
        if (!bgMgdl.isFinite() || bgMgdl < MIN_BG_MGDL) return refused("bg_below_fallback_band")
        if (deltaMgdlPer5min.isFinite() && deltaMgdlPer5min <= FALLING_MGDL_PER_5MIN) return refused("falling")
        if (!isfMgdlPerU.isFinite() || isfMgdlPerU <= 0.0) return refused("no_sensitivity")
        if (!targetBgMgdl.isFinite() || targetBgMgdl <= 0.0) return refused("no_target")

        val gap = bgMgdl - targetBgMgdl
        if (gap <= 0.0) return refused("at_or_below_target")

        val classic = gap / isfMgdlPerU
        val asked = classic * fractionOfClassic.coerceIn(0.0, 1.0)
        val ceiling = min(
            maxSmbU.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
            iobHeadroomU.takeIf { it.isFinite() } ?: 0.0,
        )
        val bounded = min(asked, ceiling)
        if (bounded <= 0.0) return refused("no_room")
        return Proposal(bounded, true, "")
    }
}
