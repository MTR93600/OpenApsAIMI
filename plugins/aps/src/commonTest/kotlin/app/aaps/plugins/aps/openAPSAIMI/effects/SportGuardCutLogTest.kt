package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorState
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdRuntime
import app.aaps.plugins.aps.openAPSAIMI.safety.AimiHypoSmbSafety
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleBelief
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sport guard writes how much insulin it took away, so the cost of the rule can be counted.
 *
 * The branch that matters for the open question is the one with no manual Boost: there the rule
 * gives the factor 0 whether the person is moving now or only walked up to three hours ago. Without
 * this line the log said the guard fired but never how much it removed, so "how expensive is past
 * activity" could not be answered. The line changes no dose.
 */
class SportGuardCutLogTest {

    @Test
    fun pastActivityAloneZeroesTheSmbAndTheAmountIsWrittenDown() {
        val log = mutableListOf<String>()
        val out = run(
            smbIn = 1.25f,
            kind = AimiHypoSmbSafety.SportGuardKind.PAST_ACTIVITY_ONLY,
            consoleLog = log,
        )

        assertEquals(0f, out)
        assertTrue(
            log.any { it == "SPORT_GUARD_CUT PAST_ACTIVITY_ONLY 1.25 -> 0.00 U (zero)" },
            "the withheld units must be in the log, was $log",
        )
    }

    @Test
    fun activityNowIsWrittenWithItsOwnKindSoTheTwoCanBeToldApart() {
        val log = mutableListOf<String>()
        run(smbIn = 0.80f, kind = AimiHypoSmbSafety.SportGuardKind.ACTIVITY_NOW, consoleLog = log)

        assertTrue(
            log.any { it == "SPORT_GUARD_CUT ACTIVITY_NOW 0.80 -> 0.00 U (zero)" },
            "was $log",
        )
    }

    @Test
    fun nothingIsWrittenWhenTheGuardDoesNotFire() {
        val log = mutableListOf<String>()
        run(smbIn = 0.80f, kind = AimiHypoSmbSafety.SportGuardKind.NONE, consoleLog = log)

        assertTrue(log.none { it.startsWith("SPORT_GUARD_CUT") }, "was $log")
    }

    @Test
    fun nothingIsWrittenWhenThereWasNoSmbToTakeAway() {
        val log = mutableListOf<String>()
        run(
            smbIn = 0f,
            kind = AimiHypoSmbSafety.SportGuardKind.PAST_ACTIVITY_ONLY,
            consoleLog = log,
        )

        assertTrue(log.none { it.startsWith("SPORT_GUARD_CUT") }, "a zero cut is not worth a line, was $log")
    }

    private fun run(
        smbIn: Float,
        kind: AimiHypoSmbSafety.SportGuardKind,
        consoleLog: MutableList<String>,
    ): Float = decideSafetyPrecautions(
        mealData = MealData(mealCOB = 0.0),
        smbToGiveParam = smbIn,
        hypoThreshold = 70.0,
        reason = null,
        pkpdRuntime = null,
        isConfirmedHighRise = false,
        ignoreSafetyConditions = false,
        mealAdvisor = AimiMealAdvisorState(
            AimiMealAdvisorInput(triggerPending = false, commandId = 0L, estimatedCarbsG = 0.0, estimatedAtMs = 0L)
        ),
        texts = NoTexts,
        consoleLog = consoleLog,
        calls = Calls(kind),
    )

    private object NoTexts : TextResolver {
        override fun gs(ref: TextRef): String = ""
        override fun gs(ref: TextRef, vararg args: Any?): String = ""
        override fun gsNotLocalised(ref: TextRef): String = ""
    }

    /**
     * Only the calls before the sport branch are answered. The branch returns at once, so every
     * other member would be a lie if it pretended to have an answer.
     */
    private class Calls(private val kind: AimiHypoSmbSafety.SportGuardKind) : AimiSafetyPrecautionsCalls {

        override fun mealWeights(mealData: MealData, hypoThreshold: Double) =
            AimiHypoSmbSafety.MealAggressionWeights(
                active = false,
                boostFactor = 1.0,
                guardScale = 0.0,
                bypassTail = false,
                predictedOvershoot = 0.0,
            )

        override fun critical(mealData: MealData, hypoThreshold: Double): Pair<Boolean, String> = false to ""
        override fun markCriticalSafetyZeroed() = Unit
        override fun sportGuard() = AimiHypoSmbSafety.SportGuard(kind, "signals")
        override fun manualBoostActive() = false
        override fun markSportHalvedForBoost() = Unit

        override fun ensureWCycleInfo(): WCycleInfo? = null
        override fun wCycleBelief(): WCycleBelief? = null
        override fun updateWCycleLearner(needSmbScale: Double?) = Unit
        override fun logEndocrineSmb(need: Double?, endocrineSmbAmp: Double) = Unit
        override fun specificAdjustments(smbAmount: Float, ignoreSafetyRestrictions: Boolean) = smbAmount
        override fun mealTime() = false
        override fun bfastTime() = false
        override fun lunchTime() = false
        override fun dinnerTime() = false
        override fun highCarbTime() = false
        override fun snackTime() = false
        override fun confirmedHighRiseThisTick() = false
        override fun mealAdvisorOneShotThisTick() = false
        override fun windowSinceLastPkpdDoseMin() = 120.0
        override fun applyPkpdGuard(
            smbIn: Float,
            pkpdRuntime: PkPdRuntime?,
            windowSinceLastDoseMin: Double,
            anyMealModeForGuard: Boolean,
            isConfirmedHighRise: Boolean,
            mealAdvisorOneShot: Boolean,
            reason: StringBuilder?,
        ) = AimiSafetyGuardApply(smbOut = smbIn, skippedDuplicate = false)

        override fun finalizeSmb(smbToGive: Float) = smbToGive
        override fun maxSMB() = 2.0
        override fun maxIob() = 20.0
        override fun iob() = 0f
    }
}
