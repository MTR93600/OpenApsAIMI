package app.aaps.plugins.aps.openAPSAIMI.ISF

import app.aaps.plugins.aps.openAPSAIMI.utils.JsonArr
import app.aaps.plugins.aps.openAPSAIMI.utils.JsonObj
import kotlinx.serialization.json.JsonObject

/**
 * Records every step that moves the dose-facing sensitivity inside one tick.
 *
 * ## Why this exists
 *
 * The sensitivity the dose really reads (`variableSensitivity`) is not the profile ISF and not the
 * commanded ISF. It is built by a chain of steps - a slow socle fused from the profile and the
 * total daily dose, two fast estimators, a blender, then a run of multipliers for the dynamic
 * factor, the trajectory, the heart rate trend, the endocrine and activity state, the physiology
 * gate and the auditor. Each step is small. Their product is not, and **no step can see what the
 * steps before it already took**.
 *
 * Measured on one person over 2026-11-11 to 2026-12-20, 11143 ticks: the profile ISF divided by the
 * sensitivity that doses has a median of **1.47**, a p90 of 2.49 and a p99 of 3.69. On the night of
 * 2026-12-20 at 01:49 the profile said 64.7 mg/dL per unit and the dose was computed with 14.5 - a
 * factor of 4.5, on the tick that followed a rescue carb. Neither the console nor the export could
 * say which step did it, because only the two ends were recorded.
 *
 * This records the middle. It changes no value: [note] only watches writes that happen anyway.
 *
 * ## How to read it
 *
 * Each [Step] is one write to the sensitivity, with the value before and after. `factor` is
 * `before / after`, so a factor above 1 means **the step made insulin stronger and the dose
 * larger**, which is the direction worth watching. The steps are in the order they ran.
 *
 * A write that no caller named arrives as [STAGE_UNNAMED]. That is a finding, not a defect of this
 * class: it means a writer exists that this map does not know about.
 */
internal class IsfCascadeTrace {

    /**
     * One write to the dose-facing sensitivity.
     *
     * @property stage the name the writer gave, or [STAGE_UNNAMED].
     * @property beforeMgdlPerU the sensitivity before the write, mg/dL per unit.
     * @property afterMgdlPerU the sensitivity after the write.
     */
    data class Step(val stage: String, val beforeMgdlPerU: Double, val afterMgdlPerU: Double) {

        /**
         * How much this step multiplied the dose for the same glucose gap.
         *
         * Above 1 the step made insulin stronger. `NaN` when the value before was not usable, which
         * is the normal case for the first write of a tick.
         */
        val doseFactor: Double
            get() = if (beforeMgdlPerU > 0.0 && afterMgdlPerU > 0.0) beforeMgdlPerU / afterMgdlPerU else Double.NaN
    }

    private val recorded = mutableListOf<Step>()
    private var pendingStage: String = STAGE_UNNAMED

    /** The profile ISF of this tick, for the ratio at the end. */
    var profileIsfMgdlPerU: Double = Double.NaN
        private set

    /** The first sensitivity this tick set, before any step moved it. */
    var initialMgdlPerU: Double = Double.NaN
        private set

    /** Steps of this tick, in order. */
    val steps: List<Step> get() = recorded

    /** Clears the tick. Called where the other per-tick scratch is cleared. */
    fun reset(profileIsfMgdlPerU: Double) {
        recorded.clear()
        pendingStage = STAGE_UNNAMED
        initialMgdlPerU = Double.NaN
        this.profileIsfMgdlPerU = profileIsfMgdlPerU
    }

    /**
     * Names the step that is about to write. The name is used once and then forgotten, so a writer
     * that does not name itself cannot borrow the name of the one before it.
     */
    fun stage(name: String) {
        pendingStage = name
    }

    /**
     * Records one write.
     *
     * Two kinds of write are not steps and are left out:
     *
     * - the **first** write of a tick, which lands on a sensitivity that is still 0. It sets the
     *   starting value ([initialMgdlPerU]) rather than moving one, and its factor would be
     *   undefined. Recording it also put a line into frozen console traces that said nothing.
     * - a write that leaves the value where it was, so the trace holds the steps that acted and
     *   not the ones that passed the value through.
     */
    fun note(beforeMgdlPerU: Float, afterMgdlPerU: Float) {
        val name = pendingStage
        pendingStage = STAGE_UNNAMED
        val before = beforeMgdlPerU.toDouble()
        val after = afterMgdlPerU.toDouble()
        if (!after.isFinite()) return
        if (!before.isFinite() || before <= 0.0) {
            if (!initialMgdlPerU.isFinite()) initialMgdlPerU = after
            return
        }
        if (before == after) return
        if (recorded.size >= MAX_STEPS) return
        recorded += Step(name, before, after)
    }

    /**
     * The profile ISF divided by the sensitivity the tick ended on.
     *
     * This is the number the measurement above reports: above 1 the tick dosed as if insulin were
     * stronger than the profile says.
     */
    fun totalDoseFactor(): Double {
        val last = recorded.lastOrNull()?.afterMgdlPerU ?: return Double.NaN
        if (!profileIsfMgdlPerU.isFinite() || profileIsfMgdlPerU <= 0.0 || last <= 0.0) return Double.NaN
        return profileIsfMgdlPerU / last
    }

    /** The step with the largest [Step.doseFactor], or null when no step made insulin stronger. */
    fun strongestStep(): Step? = recorded.filter { it.doseFactor > 1.0 }.maxByOrNull { it.doseFactor }

    /** One line per step, for the console. */
    fun consoleLines(): List<String> = recorded.map { step ->
        val factor = step.doseFactor
        val arrow = if (factor.isFinite()) " x${fmt2(factor)} dose" else ""
        "🧮 ISF_CASCADE ${step.stage}: ${fmt1(step.beforeMgdlPerU)} -> ${fmt1(step.afterMgdlPerU)} mg/dL/U$arrow"
    }

    /**
     * The block that goes into the decision export, or null when the tick recorded nothing.
     *
     * A factor that is not a usable number is left out rather than written: [JsonObj] refuses a
     * non-finite `Double`, as `org.json` does.
     */
    fun toJsonObject(): JsonObject? {
        if (recorded.isEmpty()) return null
        val out = JsonObj()
        if (profileIsfMgdlPerU.isFinite()) out.put("profile_isf_mgdl_per_u", profileIsfMgdlPerU)
        if (initialMgdlPerU.isFinite()) out.put("initial_isf_mgdl_per_u", initialMgdlPerU)
        out.put("final_isf_mgdl_per_u", recorded.last().afterMgdlPerU)
        totalDoseFactor().takeIf { it.isFinite() }?.let { out.put("total_dose_factor", it) }
        strongestStep()?.let { out.put("strongest_stage", it.stage) }
        out.put("unnamed_writes", recorded.count { it.stage == STAGE_UNNAMED })
        val arr = JsonArr()
        recorded.forEach { step ->
            val o = JsonObj()
            o.put("stage", step.stage)
            o.put("before_mgdl_per_u", step.beforeMgdlPerU)
            o.put("after_mgdl_per_u", step.afterMgdlPerU)
            step.doseFactor.takeIf { it.isFinite() }?.let { o.put("dose_factor", it) }
            arr.put(o.build())
        }
        out.put("steps", arr.build())
        return out.build()
    }

    private fun fmt1(v: Double) = ((v * 10).toLong() / 10.0).toString()
    private fun fmt2(v: Double) = ((v * 100).toLong() / 100.0).toString()

    internal companion object {

        /** A write whose caller gave no name. Seeing this in the export means a writer is missing here. */
        const val STAGE_UNNAMED: String = "UNNAMED"

        /** The socle fused from the profile, the TDD and the two fast estimators, taken from the plugin. */
        const val STAGE_FUSION: String = "FUSION_AND_DYN"

        /** `WorkingIsf.finalize`: the physiology factor and the stress floor. */
        const val STAGE_PHYSIO_AND_STRESS_FLOOR: String = "PHYSIO_AND_STRESS_FLOOR"

        /** The auditor's ISF factor, when its key is on. */
        const val STAGE_AUDITOR: String = "AUDITOR"

        /**
         * `HeartRateTrendIsf`, which scales the working sensitivity by a factor.
         *
         * It is the step the KDoc of `applyIsfBoundsAndPhysioMultipliersAfterEndoActivity` calls
         * "the trend", between the fusion and the physiology factors. It had no name here and
         * showed up as [STAGE_UNNAMED] on 30 of the first 48 traced ticks, which is what the
         * unnamed counter is for.
         */
        const val STAGE_HEART_RATE_TREND: String = "HEART_RATE_TREND"

        /** The basal decision stage. */
        const val STAGE_BASAL_DECISION: String = "BASAL_DECISION"

        /** A tick cannot hold more steps than this. A longer list means a loop, not a cascade. */
        const val MAX_STEPS: Int = 32
    }
}
