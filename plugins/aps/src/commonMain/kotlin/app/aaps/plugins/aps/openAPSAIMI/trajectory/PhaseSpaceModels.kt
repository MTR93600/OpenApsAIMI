package app.aaps.plugins.aps.openAPSAIMI.trajectory

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.format.NumberFormatPlatform
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import kotlin.math.abs
import app.aaps.core.data.math.acos
import app.aaps.core.data.math.pow
import kotlin.math.sqrt

/**
 * Phase-Space Trajectory Models for PKPD Control
 * 
 * This package implements trajectory-based control theory for insulin delivery,
 * moving from temporal PKPD modeling to geometric phase-space analysis.
 * 
 * Key insight: The quality of an insulin decision is measured by its ability
 * to guide the system back to a stable orbit, not by instantaneous optimality.
 * 
 * @see docs/research/PKPD_TRAJECTORY_CONTROLLER.md
 * @see docs/research/TRAJECTORY_SIGNATURE_CLASSIFICATION.md
 */

/**
 * Represents a single point in phase space at a given moment
 * 
 * Phase space coordinates: Ψ = (BG, dBG/dt, InsulinActivity, PKPD_Stage, Time)
 */
data class PhaseSpaceState(
    val timestamp: Long,                    // milliseconds (epoch)
    val bg: Double,                         // mg/dL
    val bgDelta: Double,                    // mg/dL/5min (first derivative)
    val bgAccel: Double,                    // mg/dL/5min² (second derivative)
    val insulinActivity: Double,            // U/hr equivalent 
    val iob: Double,                        // U (total active insulin)
    val pkpdStage: ActivityStage,          // PKPD temporal stage
    val timeSinceLastBolus: Int,           // minutes
    val cob: Double = 0.0,                  // g (optional, for meal context)
    val tissueDelay: Double = 0.0           // estimated insulin-tissue lag (0-1)
) {
    /**
     * Calculate Euclidean distance to another state in phase space
     * Uses weighted dimensions to normalize different units
     */
    fun distanceTo(other: PhaseSpaceState, weights: PhaseSpaceWeights = PhaseSpaceWeights.DEFAULT): Double {
        val bgDiff = (bg - other.bg) / weights.bgNorm
        val deltaDiff = (bgDelta - other.bgDelta) / weights.deltaNorm
        val activityDiff = (insulinActivity - other.insulinActivity) / weights.activityNorm
        
        return sqrt(bgDiff.pow(2) + deltaDiff.pow(2) + activityDiff.pow(2))
    }
    
    /**
     * Project this state onto 2D (BG, delta) plane for visualization
     */
    fun to2DPoint(): Point2D = Point2D(bg, bgDelta)
}

/**
 * Normalization weights for phase-space distance calculations
 */
data class PhaseSpaceWeights(
    val bgNorm: Double,         // Typical BG scale (~40 mg/dL = 1σ)
    val deltaNorm: Double,      // Typical delta scale (~5 mg/dL/5min = 1σ)
    val activityNorm: Double    // Typical activity scale (~2 U/hr = 1σ)
) {
    companion object {
        val DEFAULT = PhaseSpaceWeights(
            bgNorm = 40.0,
            deltaNorm = 5.0,
            activityNorm = 2.0
        )
    }
}

/**
 * 2D point for geometric calculations
 */
data class Point2D(val x: Double, val y: Double) {
    fun distanceTo(other: Point2D): Double {
        val dx = x - other.x
        val dy = y - other.y
        return sqrt(dx * dx + dy * dy)
    }
}

/**
 * 2D vector for trajectory analysis
 */
data class Vector2D(val dx: Double, val dy: Double) {
    val magnitude: Double get() = sqrt(dx * dx + dy * dy)
    
    fun normalized(): Vector2D {
        val mag = magnitude
        return if (mag > 1e-9) Vector2D(dx / mag, dy / mag) else Vector2D(0.0, 0.0)
    }
    
    /**
     * Dot product with another vector
     */
    fun dot(other: Vector2D): Double = dx * other.dx + dy * other.dy
    
    /**
     * Angle between this vector and another (radians)
     */
    fun angleTo(other: Vector2D): Double {
        val mag1 = magnitude
        val mag2 = other.magnitude
        if (mag1 < 1e-9 || mag2 < 1e-9) return 0.0
        
        val cosAngle = (dot(other) / (mag1 * mag2)).coerceIn(-1.0, 1.0)
        return acos(cosAngle)
    }
    
    companion object {
        fun between(from: Point2D, to: Point2D) = Vector2D(to.x - from.x, to.y - from.y)
    }
}

/**
 * Quantitative trajectory metrics computed from phase-space history
 */
data class TrajectoryMetrics(
    val curvature: Double,              // κ: How sharply the trajectory is turning (0=straight, >0.3=tight spiral)
    val convergenceVelocity: Double,    // v_conv: Rate of approach to stable orbit (>0=converging, <0=diverging)
    val coherence: Double,              // ρ: Insulin-glucose response correlation (-1 to 1, >0.6=good)
    val energyBalance: Double,          // E: Insulin injected vs BG corrected (>0=accumulating, <0=under-acting)
    val openness: Double,               // Θ: How open the trajectory is (0=closed loop, 1=wide open)

    /**
     * Where the glucose sits relative to the target, in mg/dL: positive above, negative below.
     *
     * [convergenceVelocity] is built from an UNSIGNED distance in phase space, so moving away from
     * the target upward and moving away from it downward give the same number. Every "diverging,
     * act harder" answer in the catalogue assumes the first case. Measured on one phone on
     * 2026-12-21 between 17:09 and 17:34, glucose fell from 114 to 81 mg/dL with a target near 100
     * and the guard asked for a 1.40x bolus on 4 of those 5 ticks. This field is what makes the
     * direction readable; see [isDivergingDownward].
     *
     * It defaults to 0.0 so an older caller keeps the previous behaviour: no direction known means
     * no direction-based decision.
     */
    val targetDeviation: Double = 0.0,

    // Derived indicators
    val isConverging: Boolean = convergenceVelocity > 0,
    val isDiverging: Boolean = convergenceVelocity < -0.3,
    val isTightSpiral: Boolean = curvature > 0.3 && energyBalance > 2.0,
    val hasLowCoherence: Boolean = coherence < 0.3,
    val isStable: Boolean = openness < 0.3 && abs(convergenceVelocity) < 0.2
) {

    /**
     * The trajectory is moving away from the target, downward: glucose is below target and still
     * getting further from it.
     *
     * Every catalogue answer that RAISES insulin - `OPEN_DIVERGING` 1.25 to 1.40, `SLOW_DRIFT`
     * 1.15, `HOVERING` 1.05 - is written for the upward case. When this is true that reading is
     * the wrong way round, so the raise must not be applied. See [targetDeviation].
     *
     * The threshold matches the one the classifier uses for "diverging" (-0.2), so this is true on
     * exactly the diverging ticks that are below target, and never on a tick the classifier calls
     * converging or stable.
     */
    val isDivergingDownward: Boolean
        get() = convergenceVelocity < -0.2 && targetDeviation < 0.0

    /**
     * Overall trajectory health score (0-1, 1=excellent)
     */
    val healthScore: Double
        get() {
            val convergenceFactor = (convergenceVelocity + 0.5).coerceIn(0.0, 1.0)
            val coherenceFactor = (coherence + 1.0) / 2.0  // Map [-1,1] to [0,1]
            val opennessFactor = 1.0 - openness.coerceIn(0.0, 1.0)
            val energyFactor = (1.0 - (energyBalance / 5.0)).coerceIn(0.0, 1.0)
            
            return (convergenceFactor * 0.3 + coherenceFactor * 0.3 + opennessFactor * 0.2 + energyFactor * 0.2)
                .coerceIn(0.0, 1.0)
        }
}

/**
 * Classification of trajectory geometric type
 */
enum class TrajectoryType {
    OPEN_DIVERGING,        // ↗️ System escaping, insufficient insulin
    SLOW_DRIFT,            // ↗️ Slow divergence, needs gentle correction
    CLOSING_CONVERGING,    // ↗️→↘️ Returning to target
    TIGHT_SPIRAL,          // 🌀 Over-correction risk
    STABLE_ORBIT,          // ⭕ Optimal control achieved
    HOVERING,              // ➖ Stable but off-target
    UNCERTAIN;             // ? Insufficient data or ambiguous
    
    /**
     * User-friendly description
     */
    fun description(): String = when (this) {
        OPEN_DIVERGING -> "Trajectory diverging - BG not controlled"
        SLOW_DRIFT -> "Slow drift away from target"
        CLOSING_CONVERGING -> "Trajectory closing - returning to target"
        TIGHT_SPIRAL -> "Trajectory compressed - over-correction risk"
        STABLE_ORBIT -> "Stable orbit maintained"
        HOVERING -> "Hovering stable but off-target"
        UNCERTAIN -> "Trajectory unclear - need more data"
    }
    
    /**
     * Emoji representation for logs
     */
    fun emoji(): String = when (this) {
        OPEN_DIVERGING -> "↗️"
        SLOW_DRIFT -> "🐌"
        CLOSING_CONVERGING -> "🔄"
        TIGHT_SPIRAL -> "🌀"
        STABLE_ORBIT -> "⭕"
        HOVERING -> "➖"
        UNCERTAIN -> "❓"
    }
    
    /**
     * Compact ASCII art representation for visual identification
     */
    fun asciiArt(): String = when (this) {
        OPEN_DIVERGING -> "●→●→●→  (diverging)"
        SLOW_DRIFT -> " ● ● ● (drift)"
        CLOSING_CONVERGING -> "●→●→●  (closing)"
        TIGHT_SPIRAL -> " ●●●   (spiral)\n      ╱ ╲╱ ╲\n     ● ○ ●"
        STABLE_ORBIT -> "  ●●●\n ●   ●  (orbit)\n  ●●●"
        HOVERING -> " —●—●— (hovering)"
        UNCERTAIN -> "● ? ●  (unclear)"
    }
}

/**
 * Modulation factors to apply to SMB/basal decisions based on trajectory
 * 
 * These are soft adjustments, not hard blocks.
 * Multiply existing thresholds/decisions by these factors.
 */
data class TrajectoryModulation(
    val smbDamping: Double,        // Multiply SMB by this (0.5-1.5)
    val intervalStretch: Double,    // Multiply interval by this (1.0-2.0)
    val basalPreference: Double,    // 0=prefer SMB, 1=prefer temp basal
    val safetyMarginExpand: Double, // Multiply safety margins (0.9-1.3)
    val relevanceScore: Double,     // 🌀 Cosine Similarity relevance (0.0 - 1.0)
    val reason: String              // Human-readable explanation
) {
    companion object {
        /**
         * Neutral modulation - no changes
         */
        val NEUTRAL = TrajectoryModulation(
            smbDamping = 1.0,
            intervalStretch = 1.0,
            basalPreference = 0.5,
            safetyMarginExpand = 1.0,
            relevanceScore = 0.0,
            reason = "No trajectory modulation applied"
        )
    }
    
    /**
     * Check if this modulation is significant (deviates from neutral)
     * 
     * Thresholds reduced for higher sensitivity:
     * - SMB damping: ±2% (was ±5%)
     * - Interval stretch: ±2% (was ±5%)
     * - Basal preference: ±5% (was ±10%)
     * - Safety margin: ±2% (was ±5%)
     */
    fun isSignificant(): Boolean {
        return abs(smbDamping - 1.0) > 0.02 ||           // ±2% SMB modulation
               abs(intervalStretch - 1.0) > 0.02 ||       // ±2% interval modulation
               abs(basalPreference - 0.5) > 0.05 ||       // ±5% basal preference shift
               abs(safetyMarginExpand - 1.0) > 0.02       // ±2% safety margin adjustment
    }
}

/**
 * Warning generated by trajectory analysis
 */
data class TrajectoryWarning(
    val severity: WarningSeverity,
    val type: String,
    val message: String,
    val suggestedAction: String,
    val timestamp: Long = aimiWallClockMs()
)

/**
 * Severity levels for trajectory warnings
 */
enum class WarningSeverity {
    LOW,        // Informational, no action required
    MEDIUM,     // Monitor closely
    HIGH,       // User intervention suggested
    CRITICAL;   // Immediate action required
    
    fun emoji(): String = when (this) {
        LOW -> "ℹ️"
        MEDIUM -> "⚠️"
        HIGH -> "🚨"
        CRITICAL -> "🔴"
    }
}

/**
 * Complete trajectory analysis result
 */
data class TrajectoryAnalysis(
    val classification: TrajectoryType,
    val metrics: TrajectoryMetrics,
    val modulation: TrajectoryModulation,
    val warnings: List<TrajectoryWarning>,
    val stableOrbitDistance: Double,       // Distance to target stable orbit
    val predictedConvergenceTime: Int?,    // Minutes until expected convergence (null if diverging)
    val timestamp: Long = aimiWallClockMs()
) {
    /**
     * Format for console logging (compact, info-rich)
     */
    fun toConsoleLog(): List<String> {
        val fmt3 = NumberFormat(minFractionDigits = 3)
        fun f3(value: Double): String = fmt3.format(value, NumberFormatPlatform.SEPARATOR_DOT)
        fun signedF3(value: Double): String {
            val body = fmt3.format(abs(value), NumberFormatPlatform.SEPARATOR_DOT)
            return if (value >= 0.0) "+$body" else "-$body"
        }
        fun signedF2(value: Double): String {
            val body = aimiFmt2(abs(value))
            return if (value >= 0.0) "+$body" else "-$body"
        }
        val log = mutableListOf<String>()
        log.add("🌀 TRAJECTORY ANALYSIS")
        log.add("  Type: ${classification.emoji()} ${classification.description()}")
        log.add("  Metrics:")
        log.add("    Curvature: ${f3(metrics.curvature)} ${if (metrics.isTightSpiral) "⚠️ HIGH" else ""}")
        log.add("    Convergence: ${signedF3(metrics.convergenceVelocity)} mg/dL/min ${
            when {
                metrics.isConverging -> "✓"
                metrics.isDiverging -> "⚠️"
                else -> ""
            }
        }")
        log.add("    Coherence: ${aimiFmt2(metrics.coherence)} ${if (metrics.hasLowCoherence) "⚠️ LOW" else ""}")
        log.add("    Energy: ${signedF2(metrics.energyBalance)}U ${if (metrics.energyBalance > 2.5) "⚠️" else ""}")
        log.add("    Openness: ${aimiFmt2(metrics.openness)} ${if (metrics.openness > 0.7) "⚠️ WIDE" else ""}")
        log.add("    Health: ${aimiFmt1(metrics.healthScore * 100)}%")
        
        if (modulation.isSignificant()) {
            log.add("  Modulation:")
            log.add("    SMB damping: ${aimiFmt2(modulation.smbDamping)}x")
            log.add("    Interval: ${aimiFmt2(modulation.intervalStretch)}x")
            log.add("    Basal pref: ${aimiFmt0(modulation.basalPreference * 100)}%")
            log.add("    Safety margin: ${aimiFmt2(modulation.safetyMarginExpand)}x")
            log.add("    → ${modulation.reason}")
        }
        
        if (warnings.isNotEmpty()) {
            log.add("  Warnings:")
            warnings.forEach { warning ->
                log.add("    ${warning.severity.emoji()} [${warning.type}] ${warning.message}")
                log.add("      → ${warning.suggestedAction}")
            }
        }
        
        predictedConvergenceTime?.let {
            log.add("  Expected convergence: ${it}min")
        }
        
        return log
    }
}

/**
 * Stable orbit definition for a T1D patient
 * 
 * This represents the "attractor" in phase space that the system
 * should naturally return to in steady-state.
 */
data class StableOrbit(
    val targetBg: Double,           // mg/dL (typical: 90-110)
    val targetDelta: Double = 0.0,  // mg/dL/5min (ideal: 0)
    val targetActivity: Double,     // U/hr (typically basal rate)
    val toleranceBg: Double = 20.0, // mg/dL (±20 is "in orbit")
    val toleranceDelta: Double = 2.0 // mg/dL/5min (±2 is stable)
) {
    /**
     * Convert to a PhaseSpaceState for distance calculations
     */
    fun toPhaseSpaceState(): PhaseSpaceState = PhaseSpaceState(
        timestamp = 0L,
        bg = targetBg,
        bgDelta = targetDelta,
        bgAccel = 0.0,
        insulinActivity = targetActivity,
        iob = 0.0,
        pkpdStage = ActivityStage.TAIL,
        timeSinceLastBolus = 240
    )
    
    /**
     * Check if a state is within the stable orbit boundaries
     */
    fun contains(state: PhaseSpaceState): Boolean {
        return abs(state.bg - targetBg) <= toleranceBg &&
               abs(state.bgDelta - targetDelta) <= toleranceDelta
    }
    
    companion object {
        /**
         * Create a stable orbit from profile settings
         */
        fun fromProfile(targetBg: Double, basalRate: Double): StableOrbit = StableOrbit(
            targetBg = targetBg,
            targetActivity = basalRate,
            toleranceBg = 20.0,
            toleranceDelta = 2.0
        )
    }
}
