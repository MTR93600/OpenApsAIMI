package app.aaps.plugins.aps.openAPSAIMI.trajectory

/**
 * Turns the trajectory stage's decision into the multipliers the dose path **used to** apply.
 *
 * ## The dose channels are cut (2026-12-22)
 *
 * Neither multiplier reaches a dose any more. Both consumers only write a shadow line now:
 * `TRAJ_SMB_SHADOW` in `DetermineBasalaimiSMB2.finalizeAndCapSMB` and `TRAJ_INTERVAL_SHADOW` in
 * `calculateSMBInterval`. Everything below still describes how the factors are built, because the
 * shadow keeps measuring them.
 *
 * The reason is the classification itself, not the plumbing. Measured over 55 ticks on
 * 2026-12-22: the class changed between two consecutive ticks **58 %** of the time, and 20 of 25
 * of those changes happened while the glucose the classifier uses kept moving the same way. During
 * one walk the glucose rose strictly from 94 to 111 over nine ticks and the class changed five
 * times; the same rise was read as `CLOSING_CONVERGING` (x0.90, and a longer SMB wait) at 12:39 and
 * as `OPEN_DIVERGING` (x1.30) at 12:49. Both answers cannot be right.
 *
 * Hysteresis does not fix it: the median jump of `convergenceVelocity` at a spurious flip was 0.80,
 * against a dead zone of 0.30 between the two thresholds, while the two genuine reversals in the
 * window jumped only 0.6 and 0.2. The noise is larger than the signal, so no threshold separates
 * them. The fix is upstream, in
 * [TrajectoryMetricsCalculator.calculateConvergenceVelocity]: it derives from an unsigned norm that
 * also carries the CGM delta and the insulin activity, so it moves when the glucose does not.
 *
 * Re-arm only after that is rebuilt and the shadow shows a class that holds on a monotone glucose.
 *
 * ## What this fixes
 *
 * [TrajectoryGuard] was written as soft modulation - its own KDoc says *"NOT a hard blocker -
 * generates modulation factors and warnings"*. The trajectory stage already applies most of what it
 * produces: `intervalStretch` goes to the SMB interval, `safetyMarginExpand` goes to the IOB ceiling
 * (with a floor of half the user's `ApsSmbMaxIob`), and `smbDamping` goes to the SMB **ceiling**.
 * One thing was missing: a ceiling only binds when the proposal reaches it, and on a damped tick it
 * usually does not. On 2026-12-21 the ceiling was 1.75 U and the proposal 0.63 U, so the damping
 * changed nothing at all.
 *
 * This object closes that one hole: the same damping, applied once, to the proposal.
 *
 * ## One owner per quantity
 *
 * The trajectory stage owns the IOB ceiling. This object owns the SMB proposal and the SMB
 * interval. An earlier version also multiplied the IOB ceiling here, and it was then cut twice in
 * the same tick: 20 → 14 U in the stage and 14 → 9.8 U here, which is 0.7 twice and below the 10 U
 * floor the stage had just honoured.
 *
 * The interval is the other way round. The stage writes `intervalsmb`, but `calculateSMBInterval()`
 * never reads that field and the SMB execution writes its own answer back over it, so the stage's
 * stretch reaches nothing. This object is the only live path to the refractory window, and removing
 * it would have dropped 166 minutes of SMB lock-out over 63 ticks of the 2026-12-20/21 window -
 * on `TIGHT_SPIRAL`, which is the class that means insulin is piling up. It therefore stays, and
 * like the damping it uses the stage's EFFECTIVE value, relax included.
 *
 * ## Why the damping must be the stage's EFFECTIVE value
 *
 * The stage relaxes the catalogue's damping on a meal rise - `TIGHT_SPIRAL` asks for 0.30 and the
 * relax lifts it to 0.70. A first version of this object read the catalogue value straight from the
 * analysis and so applied 0.30 while the stage applied 0.70. [TrajectoryStageOutcome] therefore
 * carries what the stage really decided, never the raw catalogue number.
 *
 * Measured over 2026-12-20 15:09 to 2026-12-21 13:04 UTC on one phone, **271 loop ticks**: the
 * relax fired on 3 ticks and cut a real bolus on 2 of them, 0.63 U → 0.19 U and 0.68 U → 0.20 U,
 * where the stage had decided 0.70. Counting method matters here: each console block is
 * re-serialised about five times into the uploaded DeviceStatus objects, so a plain `grep -c`
 * over-counts by roughly seven. An earlier version of this KDoc said "31 of 31 ticks" from exactly
 * that mistake.
 *
 * The same reading also removed the relevance blend this object used to apply. That blend moved
 * every factor toward 1.0 with the catalogue's own relevance, which the stage does not do, so the
 * two disagreed on 67 further ticks of that window - 22 of them would now get more insulin and 42
 * less. That is a far wider change than the 2 relax ticks, and it is the reason the two layers can
 * be reasoned about at all.
 *
 * With one shared damping `d`, a ceiling `c` and a proposal `p`, the tick gives
 * `min(p * d, c * d) = d * min(p, c)`: the damping lands exactly once, whichever of the two binds.
 * This is a statement about arithmetic, not a safety property: for `d > 1` - `OPEN_DIVERGING` asks
 * for 1.30 and 1.40 - the stage raises the ceiling too, so the pair bounds nothing on its own and
 * the guards below the chain are what hold the result.
 *
 * This object is pure: no clock, no preference, no state, so a replay gives the same answer.
 */
object TrajectoryModulationApply {

    /** Bounds on the SMB multiplier, from the widest values the catalogue can produce. */
    const val SMB_FACTOR_MIN = 0.30
    const val SMB_FACTOR_MAX = 1.40

    /** The SMB interval is only ever stretched, never shortened. */
    const val INTERVAL_FACTOR_MIN = 1.00
    const val INTERVAL_FACTOR_MAX = 1.80

    /**
     * What the dose path should multiply, for one tick.
     *
     * @property armed false when the guard is off, the stage produced nothing, or the stage's own
     *   gate refused. A caller that ignores an unarmed result behaves exactly as before.
     * @property smbFactor multiplies the proposed SMB, before every guard. It is the same number
     *   the stage applied to the SMB ceiling, so the two together are one application.
     * @property intervalFactor multiplies the minimum time between two SMB. It is only ever at or
     *   above 1.0, so a tick can never be allowed to dose sooner than the safety rules already
     *   said.
     * @property gateRelevance the stage's relevance score, for the log only. It is NOT a blend
     *   weight: blending here would make the proposal and the ceiling use different numbers again.
     */
    data class Applied(
        val armed: Boolean,
        val smbFactor: Double,
        val intervalFactor: Double,
        val gateRelevance: Double,
        val classification: String?,
        val reason: String,
    ) {

        /** True when every factor is 1.0, so applying it is the same as skipping it. */
        val neutral: Boolean
            get() = !armed || (smbFactor == 1.0 && intervalFactor == 1.0)

        companion object {

            val OFF = Applied(
                armed = false,
                smbFactor = 1.0,
                intervalFactor = 1.0,
                gateRelevance = 0.0,
                classification = null,
                reason = "trajectory modulation off",
            )
        }
    }

    /**
     * Reads what the trajectory stage decided on this tick.
     *
     * @param enabled the trajectory guard key. False gives [Applied.OFF].
     * @param outcome the stage's own decision, null when the guard is off, still warming up, or
     *   failed. [TrajectoryStageOutcome.armed] false means the stage's gate refused, and then this
     *   object must refuse too: the proposal may not be cut by a rule the ceiling was spared.
     */
    fun resolve(enabled: Boolean, outcome: TrajectoryStageOutcome?): Applied {
        if (!enabled || outcome == null || !outcome.armed) return Applied.OFF
        val damping = outcome.smbDamping.takeIf { it.isFinite() } ?: return Applied.OFF
        val factor = damping.coerceIn(SMB_FACTOR_MIN, SMB_FACTOR_MAX)
        val stretch = (outcome.intervalStretch.takeIf { it.isFinite() } ?: 1.0)
            .coerceIn(INTERVAL_FACTOR_MIN, INTERVAL_FACTOR_MAX)
        return Applied(
            armed = true,
            smbFactor = factor,
            intervalFactor = stretch,
            gateRelevance = outcome.gateRelevance,
            classification = outcome.classification,
            reason = outcome.reason,
        )
    }
}

/**
 * What the trajectory stage decided for one tick, AFTER its own gate and its meal-rise relax.
 *
 * The stage builds this at the moment it applies its factors, so a reader can never pick up the
 * catalogue's raw numbers by mistake. See [TrajectoryModulationApply].
 *
 * @property armed the stage's gate let the modulation act: relevance above its threshold and the
 *   modulation significant. False means the stage changed nothing.
 * @property smbDamping the damping the stage really used, relax included.
 * @property intervalStretch the interval stretch the stage really used, relax included. The stage
 *   writes it to `intervalsmb`, where nothing reads it back; this value is what actually reaches
 *   the refractory window.
 * @property gateRelevance the relevance the stage gated on.
 */
data class TrajectoryStageOutcome(
    val armed: Boolean,
    val smbDamping: Double,
    val intervalStretch: Double,
    val gateRelevance: Double,
    val classification: String,
    val reason: String,
)
