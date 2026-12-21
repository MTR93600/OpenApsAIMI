package app.aaps.plugins.aps.openAPSAIMI.trajectory

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.format.NumberFormatPlatform
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.abs

/**
 * Trajectory Guard - Phase-Space Control System
 * 
 * Analyzes insulin-glucose dynamics as geometric trajectories in phase space
 * rather than purely temporal sequences. Provides soft modulation of SMB/basal
 * decisions to guide the system toward stable orbits.
 * 
 * NOT a hard blocker - generates modulation factors and warnings.
 * 
 * Key principles:
 * - Open diverging trajectory → permit more aggressive action
 * - Closing converging trajectory → reduce intervention, allow natural convergence
 * - Tight spiral → strong damping, expand safety margins
 * - Stable orbit → minimal intervention
 * 
 * @see docs/research/PKPD_TRAJECTORY_CONTROLLER.md
 */
@SingleIn(AppScope::class)
class TrajectoryGuard @Inject constructor(
    private val aapsLogger: AAPSLogger
) {
    
    /**
     * The analysis of the last loop run, read by the spiral bridge, RBT, the prediction authority, the
     * scenario engine and the traces. Only the loop run writes it, with [recordTickAnalysis]: the
     * Auditor and the peak nudge call [analyzeTrajectory] too, but that does not store anything.
     */
    private var lastAnalysis: TrajectoryAnalysis? = null
    private var lastAnalysisAtMs: Long = 0L

    /**
     * The analysis of the last loop run, or null when that run had none (guard off, not enough
     * history, error) or when it is older than [MAX_ANALYSIS_AGE_MS].
     *
     * @param nowMs the time of the tick that asks. The age is counted from the time of the tick that
     * stored the analysis, see [recordTickAnalysis]. This function reads no clock.
     */
    fun getLastAnalysis(nowMs: Long): TrajectoryAnalysis? {
        val analysis = lastAnalysis ?: return null
        val ageMs = nowMs - lastAnalysisAtMs
        return if (ageMs in 0..MAX_ANALYSIS_AGE_MS) analysis else null
    }

    /**
     * Stores what the loop run decided: its analysis, or null to clear the old one. Called by the loop
     * run only, also when the guard is off, so an old analysis can never act after the switch is off.
     *
     * @param nowMs the time of the tick that stores the analysis. This function reads no clock.
     */
    fun recordTickAnalysis(analysis: TrajectoryAnalysis?, nowMs: Long) {
        lastAnalysis = analysis
        lastAnalysisAtMs = nowMs
    }

    companion object {
        /** An analysis older than this is not used: 3 missed 5-minute loop runs. */
        const val MAX_ANALYSIS_AGE_MS = 15L * 60_000L

        // Metric thresholds for classification
        const val CURVATURE_HIGH = 0.3          // Tight spiral warning
        const val CONVERGENCE_SLOW = -0.5       // Diverging threshold
        const val COHERENCE_LOW = 0.3           // Poor insulin response

        /** `basalPreference` value that favours neither channel. */
        const val BASAL_PREFERENCE_NEUTRAL = 0.5
        const val ENERGY_STACKING = 2.0         // Accumulation risk
        const val OPENNESS_DIVERGING = 0.7      // Wide open trajectory
        
        // Minimum history requirements (reduced for faster activation)
        const val MIN_HISTORY_STATES = 4        // 20 minutes minimum (was 6/30min)
        const val IDEAL_HISTORY_STATES = 18     // 90 minutes ideal
    }
    
    /**
     * Main analysis function - analyzes trajectory and returns modulation
     * 
     * @param history Phase-space history (ideally 60-90 minutes)
     * @param stableOrbit Target orbit definition
     * @return Complete trajectory analysis with modulation factors
     *
     * Only computes: it does not change [getLastAnalysis]. The loop run stores its own result with
     * [recordTickAnalysis].
     */
    fun analyzeTrajectory(
        history: List<PhaseSpaceState>,
        stableOrbit: StableOrbit
    ): TrajectoryAnalysis? {
        
        // Require minimum history
        if (history.size < MIN_HISTORY_STATES) {
            aapsLogger.debug(LTag.AIMI, "TrajectoryGuard: Insufficient history (${history.size} states, need $MIN_HISTORY_STATES)")
            return null
        }
        
        // Calculate metrics
        val metrics = TrajectoryMetricsCalculator.calculateAll(history, stableOrbit)
            ?: return null
        
        // Classify trajectory type
        val classification = classifyTrajectory(metrics, history, stableOrbit)
        
        // Compute modulation factors
        val modulation = computeModulation(classification, metrics, history)
        
        // Generate warnings
        val warnings = generateWarnings(metrics, classification, history)
        
        // Calculate distance to orbit and convergence estimate
        val orbitDistance = history.last().distanceTo(stableOrbit.toPhaseSpaceState())
        val convergenceTime = TrajectoryMetricsCalculator.estimateConvergenceTime(history, stableOrbit)
        
        val analysis = TrajectoryAnalysis(
            classification = classification,
            metrics = metrics,
            modulation = modulation,
            warnings = warnings,
            stableOrbitDistance = orbitDistance,
            predictedConvergenceTime = convergenceTime
        )
        
        // Log analysis
        aapsLogger.debug(
            LTag.AIMI,
            "TrajectoryGuard: ${classification.emoji()} ${classification.name} " +
                "κ=${fmt3(metrics.curvature)} v_conv=${aimiFmt2(metrics.convergenceVelocity)} " +
                "ρ=${aimiFmt2(metrics.coherence)} E=${aimiFmt2(metrics.energyBalance)} Θ=${aimiFmt2(metrics.openness)}"
        )
        
        if (modulation.isSignificant()) {
            aapsLogger.info(LTag.AIMI, "TrajectoryGuard: Modulation active - ${modulation.reason}")
        }
        
        warnings.forEach { warning ->
            when (warning.severity) {
                WarningSeverity.CRITICAL -> aapsLogger.error(LTag.AIMI, "TrajectoryGuard CRITICAL: ${warning.message}")
                WarningSeverity.HIGH -> aapsLogger.warn(LTag.AIMI, "TrajectoryGuard: ${warning.message}")
                WarningSeverity.MEDIUM -> aapsLogger.info(LTag.AIMI, "TrajectoryGuard: ${warning.message}")
                WarningSeverity.LOW -> aapsLogger.debug(LTag.AIMI, "TrajectoryGuard: ${warning.message}")
            }
        }
        
        return analysis
    }
    
    /**
     * Classify trajectory into geometric type
     * 
     * Uses "Velocity Split" logic to ensure continuous coverage
     */
    private fun classifyTrajectory(
        metrics: TrajectoryMetrics,
        history: List<PhaseSpaceState>,
        stableOrbit: StableOrbit
    ): TrajectoryType {
        
        // Priority 1: Tight spiral (High Risk)
        // High curvature AND significant energy accumulation
        if ((metrics.curvature > 0.4 && metrics.energyBalance > 1.0) || 
            metrics.energyBalance > 3.0) {
            return TrajectoryType.TIGHT_SPIRAL
        }
        
        val velocity = metrics.convergenceVelocity
        
        return when {
            // Case 2: Diverging (Moving AWAY from target)
            velocity < -0.2 -> {
                if (metrics.openness > 0.6 || metrics.coherence < 0.3) {
                    TrajectoryType.OPEN_DIVERGING
                } else {
                    TrajectoryType.SLOW_DRIFT
                }
            }
            
            // Case 3: Converging (Moving TOWARDS target)
            velocity > 0.1 -> {
                TrajectoryType.CLOSING_CONVERGING
            }
            
            // Case 4: Stable / Stationary (Velocity near zero)
            else -> {
                if (stableOrbit.contains(history.last())) {
                    TrajectoryType.STABLE_ORBIT
                } else {
                    TrajectoryType.HOVERING // Stable but off-target
                }
            }
        }
    }
    
    /**
     * Compute modulation factors based on trajectory classification
     * 
     * These are SOFT adjustments - not hard blocks!
     */
    private fun computeModulation(
        classification: TrajectoryType,
        metrics: TrajectoryMetrics,
        history: List<PhaseSpaceState>
    ): TrajectoryModulation {
        
        return when (classification) {
            
            TrajectoryType.OPEN_DIVERGING -> {
                // Trajectory not closing despite insulin → permit stronger action
                val dampingBoost = when {
                    metrics.coherence < COHERENCE_LOW -> 1.4  // Very poor response, likely resistance
                    metrics.openness > 0.85 -> 1.3            // Extremely open
                    else -> 1.25                              // Moderately open
                }
                
                // Below target and still falling: "diverging" then means the glucose is running
                // away downward, and a stronger bolus is the opposite of what that asks for.
                // See TrajectoryMetrics.isDivergingDownward.
                if (metrics.isDivergingDownward) {
                    TrajectoryModulation(
                        smbDamping = 1.0,
                        intervalStretch = 1.0,
                        basalPreference = BASAL_PREFERENCE_NEUTRAL,
                        safetyMarginExpand = 1.0,
                        relevanceScore = 1.0,
                        reason = "Diverging DOWNWARD (${aimiFmt0(metrics.targetDeviation)} mg/dL under target) - no boost"
                    )
                } else TrajectoryModulation(
                    smbDamping = dampingBoost,
                    intervalStretch = 1.0,          // No delay needed
                    basalPreference = 0.2,          // Prefer bolus for acute action
                    safetyMarginExpand = 0.95,      // Slightly tighter margins OK
                    relevanceScore = 1.0,           // High relevance for diverging
                    reason = "Diverging, need stronger action (coherence=${aimiFmt2(metrics.coherence)})"
                )
            }
            
            TrajectoryType.SLOW_DRIFT -> {
                // Drifting away slowly - gentle correction needed, but only when the drift is
                // upward. Drifting away below target is a fall, not a case for +15 % of bolus.
                TrajectoryModulation(
                    smbDamping = if (metrics.isDivergingDownward) 1.0 else 1.15,
                    intervalStretch = 1.1,           // Slight wait to observe effect
                    basalPreference = 0.4,           // Slight preference for SMB
                    safetyMarginExpand = 1.0,
                    relevanceScore = 0.8,            // Moderate relevance
                    reason = "Slow drift - gentle boost applied"
                )
            }
            
            TrajectoryType.TIGHT_SPIRAL -> {
                // High curvature + energy accumulation → HIGH RISK
                val dampingStrength = when {
                    metrics.energyBalance > 3.5 -> 0.3   // SEVERE stacking
                    metrics.energyBalance > 2.5 -> 0.5   // Strong stacking
                    else -> 0.7                          // Moderate correction risk
                }
                
                TrajectoryModulation(
                    smbDamping = dampingStrength,
                    intervalStretch = 1.8,           // Wait much longer
                    basalPreference = 0.85,          // Strongly prefer temp basal
                    safetyMarginExpand = 0.7,        // REFINEMENT: Contract maxIOB to 70% to prevent over-stacking
                    relevanceScore = 1.0,            // High relevance for spiral
                    reason = "Trajectory compressed - over-correction risk (E=${aimiFmt2(metrics.energyBalance)}U, κ=${fmt3(metrics.curvature)})"
                )
            }
            
            TrajectoryType.CLOSING_CONVERGING -> {
                // System returning to target - gentle damping, let it converge
                val dampingLevel = when {
                    metrics.convergenceVelocity > 1.0 -> 0.7  // Fast convergence, be cautious
                    metrics.convergenceVelocity > 0.5 -> 0.85 // Moderate convergence
                    else -> 0.9                               // Slow but steady
                }
                
                TrajectoryModulation(
                    smbDamping = dampingLevel,
                    intervalStretch = 1.3,           // Slightly longer wait
                    basalPreference = 0.5,           // Neutral
                    safetyMarginExpand = 1.1,        // Slight caution
                    relevanceScore = 0.7,            // Moderate relevance for closure
                    reason = "Closing naturally (v=${signedFmt2(metrics.convergenceVelocity)})"
                )
            }
            
            TrajectoryType.STABLE_ORBIT -> {
                // Perfect! Minimal intervention
                TrajectoryModulation(
                    smbDamping = 1.0,
                    intervalStretch = 1.0,
                    basalPreference = 0.5,
                    safetyMarginExpand = 1.0,
                    relevanceScore = 0.0,            // Low relevance (baseline)
                    reason = "Stable orbit - maintain"
                )
            }
            
            TrajectoryType.HOVERING -> {
                // Stable but off-target. Stuck HIGH is the case this answer was written for: a
                // small boost and a preference for the basal. Stuck LOW asks for the opposite, and
                // the old comment said "assuming safety checks handle lows" - they do, but that is
                // no reason for this guard to push the wrong way while they work.
                val stuckLow = metrics.targetDeviation < 0.0
                TrajectoryModulation(
                    smbDamping = if (stuckLow) 1.0 else 1.05,
                    intervalStretch = 1.0,
                    basalPreference = if (stuckLow) BASAL_PREFERENCE_NEUTRAL else 0.8,
                    safetyMarginExpand = 1.0,
                    relevanceScore = 0.1,            // Low relevance
                    reason = if (stuckLow) {
                        "Hovering ${aimiFmt0(-metrics.targetDeviation)} mg/dL under target - no boost"
                    } else {
                        "Hovering off-target - prefer basal"
                    }
                )
            }
            
            TrajectoryType.UNCERTAIN -> {
                // Should be rare now
                TrajectoryModulation.NEUTRAL
            }
        }
    }
    
    /**
     * Generate warnings based on trajectory analysis
     */
    private fun generateWarnings(
        metrics: TrajectoryMetrics,
        classification: TrajectoryType,
        history: List<PhaseSpaceState>
    ): List<TrajectoryWarning> {
        
        val warnings = mutableListOf<TrajectoryWarning>()
        
        // Warning 1: Insulin stacking detected
        if (metrics.energyBalance > ENERGY_STACKING && metrics.curvature > 0.2) {
            val severity = when {
                metrics.energyBalance > 4.0 -> WarningSeverity.CRITICAL
                metrics.energyBalance > 3.0 -> WarningSeverity.HIGH
                else -> WarningSeverity.MEDIUM
            }
            
            warnings.add(TrajectoryWarning(
                severity = severity,
                type = "INSULIN_STACKING",
                message = "Multiple corrections accumulating (E=${aimiFmt2(metrics.energyBalance)}U) - hypo risk in 60-90 min",
                suggestedAction = "Reduce SMB, prefer temp basal, monitor closely"
            ))
        }
        
        // Warning 2: Poor insulin-glucose coherence (resistance suspected)
        if (metrics.coherence < COHERENCE_LOW && history.last().iob > 2.0) {
            warnings.add(TrajectoryWarning(
                severity = WarningSeverity.HIGH,
                type = "LOW_COHERENCE",
                message = "IOB ${aimiFmt2(history.last().iob)}U present but BG not responding (ρ=${aimiFmt2(metrics.coherence)})",
                suggestedAction = "Possible insulin resistance, site failure, or illness - check pump site and insulin quality"
            ))
        }
        
        // Warning 3: Persistent divergence (slow drift)
        if (metrics.openness > 0.75 && 
            metrics.convergenceVelocity < -0.3 &&
            history.last().bg > 140.0) {
            warnings.add(TrajectoryWarning(
                severity = WarningSeverity.MEDIUM,
                type = "PERSISTENT_DIVERGENCE",
                message = "BG drifting upward (${history.last().bg.toInt()} mg/dL) despite IOB - trajectory not closing (Θ=${aimiFmt2(metrics.openness)})",
                suggestedAction = "Consider additional correction if safe, or increase basal rate"
            ))
        }
        
        // Warning 4: PRE_ONSET stacking risk
        if (history.last().pkpdStage == ActivityStage.RISING &&
            history.last().iob > 1.5 &&
            metrics.curvature > 0.15) {
            warnings.add(TrajectoryWarning(
                severity = WarningSeverity.LOW,
                type = "PRE_ONSET_COMPRESSION",
                message = "Fresh IOB (${aimiFmt2(history.last().iob)}U) in PRE_ONSET but trajectory already tightening (κ=${fmt3(metrics.curvature)})",
                suggestedAction = "Caution: avoid additional bolus, trajectory will tighten further as insulin activates"
            ))
        }
        
        // Warning 5: Paradoxical response (BG rising despite high insulin activity)
        if (metrics.coherence < -0.3 && history.last().insulinActivity > 1.5) {
            warnings.add(TrajectoryWarning(
                severity = WarningSeverity.HIGH,
                type = "PARADOXICAL_RESPONSE",
                message = "BG rising despite high insulin activity (${aimiFmt2(history.last().insulinActivity)} U/hr) - negative coherence (ρ=${aimiFmt2(metrics.coherence)})",
                suggestedAction = "Check for illness, stress, or pump failure - consider testing ketones"
            ))
        }
        
        // Warning 6: Excellent control achieved
        if (classification == TrajectoryType.STABLE_ORBIT && metrics.healthScore > 0.85) {
            warnings.add(TrajectoryWarning(
                severity = WarningSeverity.LOW,
                type = "STABLE_ORBIT_ACHIEVED",
                message = "Excellent glycemic control - stable orbit maintained (health=${aimiFmt0(metrics.healthScore * 100)}%)",
                suggestedAction = "Continue current strategy"
            ))
        }
        
        return warnings
    }

    private fun fmt3(value: Double): String =
        NumberFormat(minFractionDigits = 3).format(value, NumberFormatPlatform.SEPARATOR_DOT)

    private fun signedFmt2(value: Double): String {
        val body = aimiFmt2(abs(value))
        return if (value >= 0.0) "+$body" else "-$body"
    }
}
