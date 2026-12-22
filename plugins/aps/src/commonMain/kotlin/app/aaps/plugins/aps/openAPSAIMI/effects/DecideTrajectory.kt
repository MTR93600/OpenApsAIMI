package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinActionState
import app.aaps.plugins.aps.openAPSAIMI.trajectory.PhaseSpaceState
import app.aaps.plugins.aps.openAPSAIMI.trajectory.StableOrbit
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryAnalysis
import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryStageOutcome
import app.aaps.plugins.aps.openAPSAIMI.trajectory.WarningSeverity
import kotlin.math.abs
import kotlin.math.max

/**
 * Android reads and writes of [decideTrajectoryAnalysis], each at the line that uses it.
 * History refresh and the notification stay Android.
 */
internal interface AimiTrajectoryCalls {
    fun refreshEffectiveProfile(currentTime: Long)
    fun trajectoryHistory(
        currentTime: Long,
        bg: Double,
        delta: Double,
        bgacc: Double,
        iobActivityNow: Double,
        iob: Float,
        insulinActionState: InsulinActionState,
        lastBolusAgeMinutes: Double,
        cob: Float,
        profile: OapsProfileAimi,
    ): List<PhaseSpaceState>
    fun analyze(history: List<PhaseSpaceState>, orbit: StableOrbit): TrajectoryAnalysis?

    /** Stores the analysis of this loop run for the later readers, or null to clear the old one. */
    fun recordAnalysis(analysis: TrajectoryAnalysis?)
    fun uamConfidence(): Double
    fun maxSmb(): Double
    fun setMaxSmb(value: Double)
    fun maxSmbHb(): Double
    fun setMaxSmbHb(value: Double)
    fun intervalSmb(): Int
    fun setIntervalSmb(value: Int)
    fun maxIob(): Double
    fun setMaxIob(value: Double)
    /** Gives a critical warning back as a notification effect. It shows nothing itself. */
    fun postTrajectoryWarning(message: String)
    fun logTrajectoryFailure(error: Exception)
}

/**
 * `applyTrajectoryAnalysis`.
 *
 * When the guard is on and the modulation is significant, the SMB ceiling is scaled by the
 * damping. In the locked scene 2.00 U becomes 1.00 U. A critical warning is given back as a
 * notification effect: the shell shows it after the tick, and the tick does not know whether that
 * worked. The outer failure still logs `Trajectory: ❌ Error` and disables the flag.
 */
internal fun decideTrajectoryAnalysis(
    currentTime: Long,
    bg: Double,
    delta: Double,
    bgacc: Double,
    iobActivityNow: Double,
    iob: Float,
    insulinActionState: InsulinActionState,
    lastBolusAgeMinutes: Double,
    cob: Float,
    targetBg: Double,
    profile: OapsProfileAimi,
    rT: RT,
    relevanceScore: Double,
    preferences: Preferences,
    consoleLog: MutableList<String>,
    calls: AimiTrajectoryCalls,
): TrajectoryStageOutcome? {
    var outcome: TrajectoryStageOutcome? = null
    val trajectoryFlagEnabled = preferences.get(BooleanKey.OApsAIMITrajectoryGuardEnabled)

    rT.trajectoryRelevanceScore = relevanceScore

    if (trajectoryFlagEnabled) {
        try {
            calls.refreshEffectiveProfile(currentTime)
            val trajectoryHistory = calls.trajectoryHistory(
                currentTime = currentTime,
                bg = bg,
                delta = delta,
                bgacc = bgacc,
                iobActivityNow = iobActivityNow,
                iob = iob,
                insulinActionState = insulinActionState,
                lastBolusAgeMinutes = lastBolusAgeMinutes,
                cob = cob,
                profile = profile,
            )

            // How old the newest point of the history is. The provider appends the current state
            // last, so this should read 0. It does not: the history comes from a read-ahead cache
            // that never waits (`AimiSingleFlightCache`), so the tick classifies a position that
            // is already some minutes old. Measured on 2026-12-22 at 10 minutes. The number is
            // logged rather than assumed, because every class and every factor hangs on it.
            val historyAgeMin = trajectoryHistory.lastOrNull()
                ?.let { ((currentTime - it.timestamp) / 60_000L).toInt() }
                ?: -1

            // The glucose the classification is really built on, next to the glucose of this tick.
            // Both are printed because the difference was read from `dev` by inverse arithmetic
            // before, and the two methods did not agree. Two numbers side by side need no method.
            val historyLastBg = trajectoryHistory.lastOrNull()?.bg ?: -1.0

            val stableOrbit = StableOrbit.fromProfile(targetBg, profile.current_basal)
            val traj = calls.analyze(trajectoryHistory, stableOrbit)
            // This run's result replaces the old one, also when it is null (warming up).
            calls.recordAnalysis(traj)

            if (traj == null) {
                consoleLog.add("🌀 Trajectory: ⏳ Warming up (${trajectoryHistory.size}/4 states, need 20min, age=${historyAgeMin}m)")
                rT.trajectoryEnabled = false
            } else {
                val analysis = traj
                val statusEmoji = analysis.classification.emoji()
                val typeDesc = analysis.classification.description()

                // `target` is the value THIS stage used to build the orbit, which is not always the
                // one the tick's summary prints: `targetBg` is a var and is rewritten later in the
                // tick. Measured on 2026-12-21 it moved between 80 and 110 mg/dL from one 5-minute
                // tick to the next, and the whole classification is anchored to it, so it has to be
                // readable here. `dev` and `down` are what the direction rule actually decided on.
                consoleLog.add(
                    "🌀 Trajectory: $statusEmoji $typeDesc | κ=${aimiFmt2(analysis.metrics.curvature)} " +
                        "conv=${aimiFmt1(analysis.metrics.convergenceVelocity)} " +
                        "health=${aimiFmt0(analysis.metrics.healthScore * 100)}% " +
                        "target=${aimiFmt0(targetBg)} dev=${aimiFmt0(analysis.metrics.targetDeviation)} " +
                        "down=${analysis.metrics.isDivergingDownward} " +
                        "age=${historyAgeMin}m last=${aimiFmt0(historyLastBg)} now=${aimiFmt0(bg)}"
                )

                val artLines = analysis.classification.asciiArt().split("\n")
                artLines.forEach { line -> consoleLog.add("  $line") }
                consoleLog.add("  📊 Metrics: Coherence=${aimiFmt2(analysis.metrics.coherence)} Energy=${aimiFmt1(analysis.metrics.energyBalance)}U Openness=${aimiFmt2(analysis.metrics.openness)}")

                val mod = analysis.modulation
                val uamConfidence = calls.uamConfidence()
                val strongMealRiseContext =
                    bg >= 145.0 &&
                        delta >= 1.8 &&
                        (cob >= 6.0 || uamConfidence >= 0.45)
                if (relevanceScore > 0.4 && mod.isSignificant()) {
                    val effectiveSmbDamping = if (strongMealRiseContext) {
                        mod.smbDamping.coerceAtLeast(0.70)
                    } else {
                        mod.smbDamping
                    }
                    val effectiveIntervalStretch = if (strongMealRiseContext) {
                        mod.intervalStretch.coerceAtMost(1.10)
                    } else {
                        mod.intervalStretch
                    }
                    if (strongMealRiseContext && (effectiveSmbDamping != mod.smbDamping || effectiveIntervalStretch != mod.intervalStretch)) {
                        consoleLog.add(
                            "  🚀 TRAJ_RELAX meal-rise: SMB×${aimiFmt2(mod.smbDamping)}→${aimiFmt2(effectiveSmbDamping)} " +
                                "Int×${aimiFmt2(mod.intervalStretch)}→${aimiFmt2(effectiveIntervalStretch)} " +
                                "(BG=${aimiFmt0(bg)} Δ=${aimiFmt1(delta)} COB=${aimiFmt1(cob)} UAM=${aimiFmt2(uamConfidence)})"
                        )
                    }
                    consoleLog.add("  🎛 Modulation: SMB×${aimiFmt2(effectiveSmbDamping)} Int×${aimiFmt2(effectiveIntervalStretch)} (${mod.reason})")
                    // What the stage really decided, relax included. The dose path reads THIS, never
                    // the catalogue's raw `mod.smbDamping`. See `TrajectoryModulationApply`.
                    outcome = TrajectoryStageOutcome(
                        armed = true,
                        smbDamping = effectiveSmbDamping,
                        intervalStretch = effectiveIntervalStretch,
                        gateRelevance = relevanceScore,
                        classification = analysis.classification.name,
                        reason = mod.reason,
                    )

                    if (abs(effectiveSmbDamping - 1.0) > 0.05) {
                        val orig = calls.maxSmb()
                        calls.setMaxSmb(orig * effectiveSmbDamping)
                        calls.setMaxSmbHb(calls.maxSmbHb() * effectiveSmbDamping)
                        consoleLog.add("    → SMB: ${aimiFmt2(orig)}U → ${aimiFmt2(calls.maxSmb())}U")
                    }
                    if (abs(effectiveIntervalStretch - 1.0) > 0.05) {
                        val orig = calls.intervalSmb()
                        calls.setIntervalSmb((orig * effectiveIntervalStretch).toInt().coerceIn(1, 20))
                        consoleLog.add("    → Interval: ${orig}min → ${calls.intervalSmb()}min")
                    }
                    if (abs(mod.safetyMarginExpand - 1.0) > 0.05) {
                        val origLimit = preferences.get(DoubleKey.ApsSmbMaxIob)
                        val floor = if (delta > 0.3) origLimit * 0.5 else 0.0
                        val candidate = calls.maxIob() * mod.safetyMarginExpand
                        val beforeMod = calls.maxIob()
                        calls.setMaxIob(max(candidate, floor))

                        if (calls.maxIob() < beforeMod) {
                            consoleLog.add("    → MaxIOB Modulation: ${aimiFmt2(beforeMod)}U → ${aimiFmt2(calls.maxIob())}U (Floor=${aimiFmt2(floor)}U)")
                        }
                    }
                } else if (relevanceScore <= 0.4) {
                    consoleLog.add("  ⏸ Modulation Gated (Relevance ${aimiFmt2(relevanceScore)} <= 0.4)")
                }

                analysis.warnings.filter { it.severity >= WarningSeverity.HIGH }.forEach { w ->
                    consoleLog.add("  🚨 ${w.severity.emoji()} ${w.message}")
                    if (w.severity == WarningSeverity.CRITICAL) calls.postTrajectoryWarning(w.message)
                }
                analysis.predictedConvergenceTime?.let {
                    consoleLog.add("  ⏱ Est. convergence: ${it}min")
                }

                rT.trajectoryEnabled = true
                rT.trajectoryType = analysis.classification.name
                rT.trajectoryCurvature = analysis.metrics.curvature
                rT.trajectoryConvergence = analysis.metrics.convergenceVelocity
                rT.trajectoryCoherence = analysis.metrics.coherence
                rT.trajectoryEnergy = analysis.metrics.energyBalance
                rT.trajectoryOpenness = analysis.metrics.openness
                rT.trajectoryHealth = (analysis.metrics.healthScore * 100).toInt()
                rT.trajectoryModulationActive = relevanceScore > 0.4 && analysis.modulation.isSignificant()
                rT.trajectoryWarningsCount = analysis.warnings.size
                rT.trajectoryConvergenceETA = analysis.predictedConvergenceTime
            }
        } catch (e: Exception) {
            consoleLog.add("🌀 Trajectory: ❌ Error (${e.message})")
            calls.logTrajectoryFailure(e)
            calls.recordAnalysis(null)
            rT.trajectoryEnabled = false
            // A half-finished stage must not steer the dose path.
            outcome = null
        }
    } else {
        consoleLog.add("🌀 Trajectory: ⏸ Disabled")
        // An analysis from before the switch went off must not act any more.
        calls.recordAnalysis(null)
        rT.trajectoryEnabled = false
    }
    return outcome
}
