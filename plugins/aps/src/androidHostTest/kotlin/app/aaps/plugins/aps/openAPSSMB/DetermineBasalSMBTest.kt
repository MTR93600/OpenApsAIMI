package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.data.configuration.Constants
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Guards against non-finite values escaping the algorithm.
 *
 * These are the first tests that run `determine_basal` itself - the plugin tests mock this class out,
 * and every replay fixture in `app/src/androidTest/assets/results/` has both carbs and mealCOB at 0,
 * so the whole COB prediction path had no coverage at all.
 */
class DetermineBasalSMBTest : TestBaseWithProfile() {

    private lateinit var sut: DetermineBasalSMB

    private val currentTime = 1656358822000L

    @BeforeEach
    fun setup() {
        sut = DetermineBasalSMB(profileUtil, fabricPrivacy)
    }

    // BG well above target and steady, timestamped now so the bad-CGM guard does not return early.
    private fun glucoseStatus() = GlucoseStatusSMB(
        glucose = 150.0,
        noise = 0.0,
        delta = 5.0,
        shortAvgDelta = 5.0,
        longAvgDelta = 5.0,
        date = currentTime
    )

    // 48 ticks is what IobCobCalculatorPlugin.calculateIobArrayForSMB produces. The COB prediction
    // only lowers minCOBPredBG after 18 ticks and UAM after 12, so a shorter array would silently
    // skip the blend this test is about. Every tick needs iobWithZeroTemp or determine_basal throws.
    private fun iobArray() = Array(48) { i ->
        val time = currentTime + i * 5 * 60000L
        IobTotal(
            time = time,
            iob = 1.0,
            activity = 0.0,
            lastBolusTime = currentTime - 3600000L,
            iobWithZeroTemp = IobTotal(time = time, iob = 1.0, activity = 0.0)
        )
    }

    private fun profile() = OapsProfile(
        dia = 0.0,
        min_5m_carbimpact = 0.0,
        max_iob = 7.0,
        max_daily_basal = 1.0,
        max_basal = 4.0,
        min_bg = 100.0,
        max_bg = 100.0,
        target_bg = 100.0,
        carb_ratio = 10.0,
        sens = 50.0,
        autosens_adjust_targets = false,
        max_daily_safety_multiplier = 3.0,
        current_basal_safety_multiplier = 4.0,
        high_temptarget_raises_sensitivity = false,
        low_temptarget_lowers_sensitivity = false,
        sensitivity_raises_target = false,
        resistance_lowers_target = false,
        adv_target_adjustments = false,
        exercise_mode = false,
        half_basal_exercise_target = 160,
        maxCOB = 120,
        skip_neutral_temps = false,
        remainingCarbsCap = 90,
        enableUAM = true,
        A52_risk_enable = false,
        SMBInterval = 3,
        enableSMB_with_COB = false,
        enableSMB_with_temptarget = false,
        allowSMB_with_high_temptarget = false,
        enableSMB_always = false,
        enableSMB_after_carbs = false,
        maxSMBBasalMinutes = 30,
        maxUAMSMBBasalMinutes = 30,
        bolus_increment = 0.1,
        carbsReqThreshold = 1,
        current_basal = 1.0,
        temptargetSet = false,
        autosens_max = 1.2,
        out_units = "mg/dl",
        lgsThreshold = null,
        variable_sens = 50.0,
        insulinDivisor = 75,
        TDD = 40.0
    )

    private fun run(mealData: MealData, currentTemp: CurrentTemp = CurrentTemp(0, 0.0, null), flatBGsDetected: Boolean = false): RT =
        sut.determine_basal(
            glucose_status = glucoseStatus(),
            currenttemp = currentTemp,
            iob_data_array = iobArray(),
            profile = profile(),
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = mealData,
            microBolusAllowed = false,
            currentTime = currentTime,
            flatBGsDetected = flatBGsDetected,
            dynIsfMode = false
        )

    private fun runAt(bg: Double, delta: Double, profile: OapsProfile = profile(), iob: Array<IobTotal> = iobArray()): RT =
        sut.determine_basal(
            glucose_status = GlucoseStatusSMB(glucose = bg, noise = 0.0, delta = delta, shortAvgDelta = delta, longAvgDelta = delta, date = currentTime),
            currenttemp = CurrentTemp(0, 0.0, null),
            iob_data_array = iob,
            profile = profile,
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = MealData(
                carbs = 0.0,
                mealCOB = 0.0,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = currentTime - 3600000L,
                lastCarbTime = currentTime - 4 * 3600000L
            ),
            microBolusAllowed = false,
            currentTime = currentTime,
            flatBGsDetected = false,
            dynIsfMode = false
        )

    /** Dividing by the basal gave Infinity, and every such loop run was reported as a non-finite value. */
    @Test
    fun `a basal of 0 is not reported as a non-finite value and still gives a zero temp`() {
        listOf(100.0 to 0.0, 100.0 to -5.0, 60.0 to -5.0).forEach { (bg, delta) ->
            val rT = runAt(bg, delta, profile().copy(current_basal = 0.0))

            assertThat(rT.toString()).doesNotContain("roundNonFinite")
            assertThat(rT.rate).isEqualTo(0.0)
            assertThat(rT.duration).isEqualTo(30)
        }
    }

    /** `round()` is called from many places. A report must say which value broke, or it cannot find the bug. */
    @Test
    fun `a non-finite value is reported with the name of the value`() {
        val badActivity = iobArray().also { ticks -> ticks.forEach { it.activity = Double.NaN } }

        assertThat(runAt(150.0, 5.0, iob = badActivity).toString()).contains("roundNonFinite_deviation=NaN")
    }

    /** SMB logs the two min*PredBG lines to consoleLog, AutoISF to consoleError - join both. */
    private fun RT.console(): String = (consoleLog.orEmpty() + consoleError.orEmpty()).joinToString(" ")

    /**
     * `DetermineBasalResult.stoppedEarly` takes a result without eventual BG for the return of the CGM data
     * checks, and such a result is not stored (#5413). That return has none, a full run has one.
     */
    @Test
    fun `only the return of the CGM data checks has no eventual BG`() {
        val noMeal = MealData(
            carbs = 0.0,
            mealCOB = 0.0,
            slopeFromMaxDeviation = 0.0,
            slopeFromMinDeviation = 0.0,
            lastBolusTime = currentTime - 3600000L,
            lastCarbTime = currentTime - 4 * 3600000L
        )

        val flat = run(noMeal, flatBGsDetected = true)
        assertThat(flat.reason.toString()).contains("CGM data is unchanged")
        assertThat(flat.eventualBG).isNull()
        assertThat(run(noMeal).eventualBG).isNotNull()
    }

    @Test
    fun `COB left after carbs aged out does not poison the prediction blend`() {
        // carbs is summed over a window measured from now, mealCOB comes from the last autosens
        // bucket, so carbs can reach 0 while COB is still on board. mealCOB / 0 used to be Infinity,
        // and (1 - Infinity) * UAMpredBG + Infinity * COBpredBG is NaN.
        val rT = run(
            MealData(
                carbs = 0.0,
                mealCOB = 20.0,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = currentTime - 3600000L,
                lastCarbTime = currentTime - 4 * 3600000L
            )
        )

        // Fail loudly if the fixture stopped reaching the blend, otherwise this test would pass for
        // the wrong reason.
        assertThat(rT.console()).contains("minCOBPredBG")
        assertThat(rT.console()).contains("minUAMPredBG")

        assertThat(rT.console()).doesNotContain("avgPredBG: NaN")
        assertThat(rT.insulinReq).isNotNull()
        assertThat(rT.insulinReq!!.isFinite()).isTrue()
    }

    @Test
    fun `non-finite COB aborts the run instead of dosing`() {
        // An infinite mealCOB poisons the carb absorption math and then the minGuardBG blend. The
        // assertion is deliberately not tied to one guard - whichever fires first is fine, the point is
        // that the run stops. Without the aborts, NaN makes every "<" comparison false, so the SMB
        // suppression and the predictive low glucose suspend would be skipped in silence.
        val rT = run(
            MealData(
                carbs = 20.0,
                mealCOB = Double.POSITIVE_INFINITY,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = currentTime - 3600000L,
                lastCarbTime = currentTime - 3600000L
            )
        )

        assertThat(rT.reason.toString()).contains("Aborting run:")
        // No temp is running, so the abort must leave the pump alone rather than invent a dose.
        assertThat(rT.rate).isNull()
        assertThat(rT.duration).isNull()
        assertThat(rT.units).isNull()
    }

    @Test
    fun `non-finite COB replaces a running high temp with a neutral temp`() {
        val rT = run(
            MealData(
                carbs = 20.0,
                mealCOB = Double.POSITIVE_INFINITY,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = currentTime - 3600000L,
                lastCarbTime = currentTime - 3600000L
            ),
            currentTemp = CurrentTemp(duration = 30, rate = 3.0, minutesrunning = 5)
        )

        assertThat(rT.reason.toString()).contains("Aborting run:")
        assertThat(rT.rate).isEqualTo(1.0) // profile basal, not a zero temp
        assertThat(rT.duration).isEqualTo(30)
    }

    @Test
    fun `setTempBasal falls back to profile basal for a non-finite rate`() {
        // A NaN rate passes both clamps untouched, because every comparison with NaN is false, and
        // DetermineBasalResult turns rT.rate into a real pump command. Zero would be worse than the
        // fallback: it withholds basal for the whole duration.
        val rT = RT(algorithm = APSResult.Algorithm.SMB, runningDynamicIsf = false)

        val result = sut.setTempBasal(Double.NaN, 30, profile(), rT, CurrentTemp(0, 0.0, null))

        assertThat(result.rate).isEqualTo(1.0)
        assertThat(result.rate).isNotEqualTo(0.0)
        assertThat(result.duration).isEqualTo(30)
        assertThat(result.reason.toString()).contains("Setting neutral temp basal")
    }

    /**
     * A zero temp shorter than 30 minutes becomes a 30 minute temp, and the rate has to be the basal
     * that was NOT withheld - issue #5082.
     *
     * The pump is given 30 minutes because a shorter zero temp is not worth setting, so to hold back
     * `durationReq` minutes of basal the rate must deliver the other `30 - durationReq` minutes spread
     * over the whole half hour. oref computes `basal * durationReq / 30`, which is the complement of
     * that, so asking to hold back nearly the whole 30 minutes delivered nearly the whole basal
     * instead - in the one case where the algorithm has just decided a low is coming.
     *
     * The fixture puts the worst case far enough below target to want 29 of the 30 minutes held back,
     * so the correct rate is 1/30 of a 1.0 U/h basal. The inverted form returns 0.97 here.
     */
    @Test
    fun `a zero temp shorter than 30 minutes keeps only the basal that was not withheld`() {
        val rT = runWithSmb()

        // Fail loudly if the fixture stopped reaching the branch, otherwise this test passes for the
        // wrong reason - the >= 30 branch also reports a "30m low temp", but always at 0 U/h.
        assertThat(rT.reason.toString()).contains("30m low temp")

        assertThat(rT.rate).isEqualTo(0.03)
        assertThat(rT.duration).isEqualTo(30)
    }

    /**
     * The SMB path with a worst case below target: BG high and rising, so a bolus is wanted, while
     * enough insulin is already acting that the naive and minIOB predictions land under target and a
     * zero temp is wanted too. That combination is what reaches the low temp branch above; the plain
     * [run] fixture cannot, because it disallows microboluses.
     */
    private fun runWithSmb(): RT {
        val iobs = Array(48) { i ->
            val time = currentTime + i * 5 * 60000L
            IobTotal(
                time = time,
                iob = 1.3,
                activity = 0.0105,
                lastBolusTime = currentTime - 3600000L,
                iobWithZeroTemp = IobTotal(time = time, iob = 1.3, activity = 0.0105)
            )
        }
        return sut.determine_basal(
            glucose_status = glucoseStatus(),
            currenttemp = CurrentTemp(0, 0.0, null),
            iob_data_array = iobs,
            profile = profile().copy(enableSMB_always = true),
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = MealData(
                carbs = 0.0,
                mealCOB = 0.0,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = currentTime - 3600000L,
                lastCarbTime = currentTime - 4 * 3600000L
            ),
            microBolusAllowed = true,
            currentTime = currentTime,
            flatBGsDetected = false,
            dynIsfMode = false
        )
    }

    // --- enable_smb and the temp target thresholds ---------------------------------------------

    private fun noMeal() = MealData(
        carbs = 0.0,
        mealCOB = 0.0,
        slopeFromMaxDeviation = 0.0,
        slopeFromMinDeviation = 0.0,
        lastBolusTime = currentTime - 3600000L,
        lastCarbTime = currentTime - 4 * 3600000L
    )

    /** "Enable SMB with temp targets" on, "with high temp targets" off: the common setup for an eating soon target. */
    private fun enableSmbWithTempTarget(targetMgdl: Double): Boolean =
        sut.enable_smb(
            profile = profile().copy(temptargetSet = true, enableSMB_with_temptarget = true, allowSMB_with_high_temptarget = false),
            microBolusAllowed = true,
            meal_data = noMeal(),
            target_bg = targetMgdl
        )

    /**
     * 5.5 mmol/L is 99.09 mg/dL with the 18.01559 factor. It is the normal target, not a high one, and
     * it was 99.0 with the old factor, so it enabled SMB. 5.6 mmol/L is above the normal target and
     * disables SMB, as before.
     */
    @Test
    fun `a 5_5 mmol temp target keeps SMB and 5_6 disables it`() {
        assertThat(enableSmbWithTempTarget(5.5 * Constants.MMOLL_TO_MGDL)).isTrue()
        assertThat(enableSmbWithTempTarget(5.6 * Constants.MMOLL_TO_MGDL)).isFalse()
    }

    /** A 5.5 mmol/L row stored by 3.4, with the 18.0 factor, reads 99.0 and must behave the same. */
    @Test
    fun `a temp target stored with the old factor behaves like the new one`() {
        assertThat(enableSmbWithTempTarget(5.5 * 18.0)).isTrue()
        assertThat(enableSmbWithTempTarget(5.6 * 18.0)).isFalse()
    }

    @Test
    fun `99 mg_dL keeps SMB and 100 disables it`() {
        assertThat(enableSmbWithTempTarget(99.0)).isTrue()
        assertThat(enableSmbWithTempTarget(100.0)).isFalse()
    }

    // --- AIMI ML plugin host contract (spec 6, section 3, rules A1 to A12) -------------------------

    /** Records every call. Answers [answer] to each `adjust`, or throws when [fail] is set. */
    private class FakeMlSmbAdjuster(
        private val answer: MlSmbAdjustment? = null,
        private val fail: Boolean = false
    ) : MlSmbAdjuster {

        val requests = mutableListOf<MlSmbRequest>()
        val finals = mutableListOf<Triple<String, Long, Double?>>()

        /** Calls of the VALUE mode. This host is RESIDUAL only (spec 7, D7-5), so it must stay 0. */
        var valueCalls = 0

        override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
            requests.add(request)
            if (fail) throw IllegalStateException("test failure")
            return answer
        }

        override fun predictValue(request: MlSmbRequest): MlSmbValue? {
            valueCalls++
            return null
        }

        override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
            finals.add(Triple(hostId, timestamp, finalSmbU))
        }
    }

    /**
     * BG 150 and rising 5 mg/dL per 5 min, 1 U on board, no carbs, SMB always on. The run reaches the
     * SMB calculation with insulinReq 1.98 U, so the baseline insulinReq / 2 is 0.99 U.
     * With the default 30 minutes of basal, maxBolus is 0.5 U and caps it; with 120 minutes it is 2.0 U.
     */
    private fun runSmbWithMl(
        adjuster: FakeMlSmbAdjuster?,
        profile: OapsProfile = profile().copy(enableSMB_always = true),
        mealData: MealData = noMeal(),
        glucoseStatus: GlucoseStatusSMB = glucoseStatus(),
        flatBGsDetected: Boolean = false
    ): RT =
        sut.determine_basal(
            glucose_status = glucoseStatus,
            currenttemp = CurrentTemp(0, 0.0, null),
            iob_data_array = iobArray(),
            profile = profile,
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = mealData,
            microBolusAllowed = true,
            currentTime = currentTime,
            flatBGsDetected = flatBGsDetected,
            dynIsfMode = false,
            mlTick = adjuster?.let { SmbMlTick(it, insulinEndHours = 5.0) }
        )

    private fun bigMaxBolus() = profile().copy(enableSMB_always = true, maxUAMSMBBasalMinutes = 120, maxSMBBasalMinutes = 120)

    private fun adjustment(adjustmentU: Double, capU: Double) = MlSmbAdjustment(adjustmentU = adjustmentU, capU = capU, modelId = "test")

    @Test
    fun `a run that reaches the SMB calculation calls the plugin once with insulinReq over 2 before maxBolus`() {
        val adjuster = FakeMlSmbAdjuster()

        val rT = runSmbWithMl(adjuster)

        val request = adjuster.requests.single()
        assertThat(request.hostId).isEqualTo("OPENAPS_SMB")
        assertThat(request.hostBaselineVersion).isEqualTo(1)
        assertThat(request.timestamp).isEqualTo(currentTime)
        assertThat(request.baselineSmbU).isEqualTo(rT.insulinReq!! / 2)
        // The baseline is taken before maxBolus: it is above the SMB that maxBolus let through.
        assertThat(rT.units).isEqualTo(0.5)
        assertThat(request.baselineSmbU).isGreaterThan(rT.units!!)
    }

    @Test
    fun `the request carries what the run used`() {
        val adjuster = FakeMlSmbAdjuster()

        val rT = runSmbWithMl(adjuster)

        val request = adjuster.requests.single()
        assertThat(request.bgMgdl).isEqualTo(150.0)
        assertThat(request.bgTimestamp).isEqualTo(currentTime)
        assertThat(request.deltaMgdl5m).isEqualTo(5.0)
        assertThat(request.shortAvgDeltaMgdl5m).isEqualTo(5.0)
        assertThat(request.longAvgDeltaMgdl5m).isEqualTo(5.0)
        assertThat(request.iobU).isEqualTo(1.0)
        assertThat(request.cobG).isEqualTo(0.0)
        assertThat(request.targetBgMgdl).isEqualTo(rT.targetBG)
        assertThat(request.sensUsedMgdlPerU).isEqualTo(50.0)
        assertThat(request.sensitivityRatio).isEqualTo(1.0)
        assertThat(request.profileIsfMgdlPerU).isEqualTo(50.0)
        assertThat(request.profileIcGPerU).isEqualTo(10.0)
        assertThat(request.profileBasalUPerH).isEqualTo(1.0)
        assertThat(request.insulinEndHours).isEqualTo(5.0)
        assertThat(request.eventualBgMgdl).isEqualTo(rT.eventualBG)
        assertThat(request.maxIobU).isEqualTo(7.0)
        assertThat(request.smbIntervalMin).isEqualTo(3)
    }

    @Test
    fun `the host asks for the residual mode and never calls the value mode`() {
        val adjuster = FakeMlSmbAdjuster()

        runSmbWithMl(adjuster)

        val request = adjuster.requests.single()
        assertThat(request.headMode).isEqualTo(MlHeadMode.RESIDUAL)
        assertThat(request.stepsAvailable).isFalse()
        assertThat(request.steps5m).isNull()
        assertThat(adjuster.valueCalls).isEqualTo(0)
    }

    @Test
    fun `carbs older than 120 minutes are no meal signal, and the age says so`() {
        val adjuster = FakeMlSmbAdjuster()

        // noMeal(): the last carbs are 4 hours old.
        runSmbWithMl(adjuster)

        val request = adjuster.requests.single()
        assertThat(request.mealSignal).isNull()
        assertThat(request.mealSignalTag).isNull()
        assertThat(request.mealSignalAgeMin).isEqualTo(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN)
    }

    @Test
    fun `recent carbs are a CARBS meal signal with their age`() {
        val adjuster = FakeMlSmbAdjuster()

        runSmbWithMl(adjuster, mealData = noMeal().copy(carbs = 20.0, lastCarbTime = currentTime - 45 * 60_000L - 30_000L))

        val request = adjuster.requests.single()
        assertThat(request.mealSignal).isEqualTo(MlMealSignal.CARBS)
        assertThat(request.mealSignalTag).isNull()
        assertThat(request.mealSignalAgeMin).isEqualTo(45)
    }

    @Test
    fun `the meal signal does not change the dose`() {
        val meal = noMeal().copy(carbs = 20.0, lastCarbTime = currentTime - 45 * 60_000L)

        val withPlugin = runSmbWithMl(FakeMlSmbAdjuster(), mealData = meal)
        val withoutPlugin = runSmbWithMl(null, mealData = meal)

        assertThat(withPlugin.units).isEqualTo(withoutPlugin.units)
        assertThat(withPlugin.rate).isEqualTo(withoutPlugin.rate)
    }

    @Test
    fun `a non-finite input is sent as null`() {
        val adjuster = FakeMlSmbAdjuster()

        runSmbWithMl(adjuster, flatBGsDetected = true, glucoseStatus = glucoseStatus().copy(longAvgDelta = Double.NaN))

        assertThat(adjuster.requests.single().longAvgDeltaMgdl5m).isNull()
    }

    @Test
    fun `a run that returns on bad CGM data still calls the plugin once with a baseline of 0`() {
        val adjuster = FakeMlSmbAdjuster(answer = adjustment(0.05, 0.05))

        val rT = runSmbWithMl(adjuster, flatBGsDetected = true)

        assertThat(rT.reason.toString()).contains("CGM data is unchanged")
        val request = adjuster.requests.single()
        assertThat(request.baselineSmbU).isEqualTo(0.0)
        assertThat(request.eventualBgMgdl).isNull()
        assertThat(request.predCurve).isNull()
        assertThat(request.predBg30Mgdl).isNull()
        assertThat(rT.units).isNull()
        assertThat(adjuster.finals.single()).isEqualTo(Triple("OPENAPS_SMB", currentTime, 0.0))
    }

    @Test
    fun `a low glucose suspend run still calls the plugin once with a baseline of 0`() {
        val adjuster = FakeMlSmbAdjuster(answer = adjustment(0.05, 0.05))

        val rT = runSmbWithMl(adjuster, glucoseStatus = glucoseStatus().copy(glucose = 60.0, delta = -5.0, shortAvgDelta = -5.0, longAvgDelta = -5.0))

        assertThat(rT.rate).isEqualTo(0.0)
        val request = adjuster.requests.single()
        assertThat(request.baselineSmbU).isEqualTo(0.0)
        assertThat(request.predCurve).isNotNull()
        assertThat(rT.units).isNull()
        assertThat(adjuster.finals.single().third).isEqualTo(0.0)
    }

    @Test
    fun `a run with SMB disabled still calls the plugin once with a baseline of 0`() {
        val adjuster = FakeMlSmbAdjuster()

        runSmbWithMl(adjuster, profile = profile())

        assertThat(adjuster.requests.single().baselineSmbU).isEqualTo(0.0)
        assertThat(adjuster.finals).hasSize(1)
    }

    @Test
    fun `a null answer gives exactly the result of a run without the plugin`() {
        val withoutPlugin = runSmbWithMl(null, profile = bigMaxBolus())
        val withNullAnswer = runSmbWithMl(FakeMlSmbAdjuster(), profile = bigMaxBolus())

        assertThat(withNullAnswer.serialize()).isEqualTo(withoutPlugin.serialize())
        assertThat(withNullAnswer.consoleError).isEqualTo(withoutPlugin.consoleError)
        assertThat(withNullAnswer.consoleLog).isEqualTo(withoutPlugin.consoleLog)
        assertThat(withNullAnswer.units).isEqualTo(0.9)
    }

    @Test
    fun `a valid adjustment is added before maxBolus and the rounding`() {
        // 0.99 + 0.05 = 1.04, rounded down to the 0.1 step: 1.0 instead of 0.9.
        assertThat(runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.05, 0.05)), profile = bigMaxBolus()).units).isEqualTo(1.0)
        // 0.99 - 0.10 = 0.89, rounded down: 0.8.
        assertThat(runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(-0.10, 0.15)), profile = bigMaxBolus()).units).isEqualTo(0.8)
    }

    @Test
    fun `maxBolus still caps an adjusted SMB`() {
        // 0.99 + 0.05 = 1.04, but maxBolus is 0.5.
        assertThat(runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.05, 0.05))).units).isEqualTo(0.5)
    }

    @Test
    fun `a cap above 0_15 is ignored and logged, the rise extension is not accepted`() {
        val rT = runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.30, 0.30)), profile = bigMaxBolus())

        assertThat(rT.units).isEqualTo(0.9)
        assertThat(rT.consoleError!!.joinToString(" ")).contains("above 0.15 U")
    }

    @Test
    fun `an adjustment above half the baseline is ignored`() {
        // Small max IOB headroom: insulinReq is cut to 1.05 - 1.0 = 0.05 U, so the baseline is 0.025 U.
        val adjuster = FakeMlSmbAdjuster(answer = adjustment(0.02, 0.15))

        val rT = runSmbWithMl(adjuster, profile = smallIobHeadroom())

        assertThat(adjuster.requests.single().baselineSmbU).isWithin(1e-9).of(0.025)
        assertThat(rT.units).isEqualTo(runSmbWithMl(null, profile = smallIobHeadroom()).units)
        assertThat(rT.consoleError!!.joinToString(" ")).contains("of the baseline")
    }

    /** max_iob 1.05 with 1 U on board: headroom 0.05 U, baseline 0.025 U. Bolus step 0.01 so small SMBs are not rounded to 0. */
    private fun smallIobHeadroom() = profile().copy(enableSMB_always = true, max_iob = 1.05, bolus_increment = 0.01)

    @Test
    fun `an answer that would take IOB above max_iob gives no SMB above the headroom`() {
        // The documented case (iob 2.95, max_iob 3.0) with the same headroom: baseline 0.025 U, answer
        // +0.15 U cap 0.15. Before the fix this sent 0.17 U while only 0.05 U fit under max_iob.
        val rT = runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.15, 0.15)), profile = smallIobHeadroom())

        assertThat(rT.units ?: 0.0).isAtMost(1.05 - 1.0)
        assertThat(rT.units).isEqualTo(runSmbWithMl(null, profile = smallIobHeadroom()).units)
    }

    @Test
    fun `a near-zero baseline with a 0_50 answer is ignored`() {
        val rT = runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.50, 0.50)), profile = smallIobHeadroom())

        assertThat(rT.units).isEqualTo(runSmbWithMl(null, profile = smallIobHeadroom()).units)
        assertThat(rT.consoleError!!.joinToString(" ")).contains("ignored")
    }

    @Test
    fun `a valid answer on a small headroom stays under max_iob`() {
        // 0.025 + 0.01 = 0.035 U, rounded down to 0.03 U: inside A7 and inside the 0.05 U headroom.
        val rT = runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.01, 0.15)), profile = smallIobHeadroom())

        assertThat(rT.units).isEqualTo(0.03)
        assertThat(rT.units!!).isAtMost(1.05 - 1.0)
    }

    @Test
    fun `bgTimestamp is the time of the glucose reading, not of the run`() {
        val adjuster = FakeMlSmbAdjuster()
        val readingTime = currentTime - 4 * 60_000L

        runSmbWithMl(adjuster, glucoseStatus = glucoseStatus().copy(date = readingTime))

        assertThat(adjuster.requests.single().bgTimestamp).isEqualTo(readingTime)
        assertThat(adjuster.requests.single().timestamp).isEqualTo(currentTime)
    }

    @Test
    fun `a glucose status without a time gives the run time as bgTimestamp`() {
        val adjuster = FakeMlSmbAdjuster()

        runSmbWithMl(adjuster, glucoseStatus = glucoseStatus().copy(date = 0L))

        assertThat(adjuster.requests.single().bgTimestamp).isEqualTo(currentTime)
    }

    @Test
    fun `an adjustment above its cap is ignored and logged`() {
        val rT = runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.10, 0.05)), profile = bigMaxBolus())

        assertThat(rT.units).isEqualTo(0.9)
        assertThat(rT.consoleError!!.joinToString(" ")).contains("ignored")
    }

    @Test
    fun `a cap above 0_50 is ignored`() {
        assertThat(runSmbWithMl(FakeMlSmbAdjuster(answer = adjustment(0.10, 0.60)), profile = bigMaxBolus()).units).isEqualTo(0.9)
    }

    @Test
    fun `a plugin that throws does not lose the run`() {
        val adjuster = FakeMlSmbAdjuster(fail = true)

        val rT = runSmbWithMl(adjuster, profile = bigMaxBolus())

        assertThat(rT.units).isEqualTo(0.9)
        assertThat(adjuster.requests).hasSize(1)
        assertThat(adjuster.finals.single().third).isEqualTo(0.9)
    }

    @Test
    fun `the final SMB after all caps is reported once`() {
        val adjuster = FakeMlSmbAdjuster()

        val rT = runSmbWithMl(adjuster)

        assertThat(adjuster.finals.single()).isEqualTo(Triple("OPENAPS_SMB", currentTime, rT.units))
        assertThat(rT.units).isEqualTo(0.5)
    }

    @Test
    fun `UAM curve is sent when its end gave eventualBG`() {
        val adjuster = FakeMlSmbAdjuster()

        val rT = runSmbWithMl(adjuster)

        val request = adjuster.requests.single()
        assertThat(request.predCurve).isEqualTo(MlPredCurve.UAM)
        assertThat(rT.eventualBG).isEqualTo(rT.predBGs!!.UAM!!.last().toDouble())
        assertThat(request.predBg30Mgdl).isEqualTo(rT.predBGs!!.UAM!![6].toDouble())
    }

    @Test
    fun `IOB curve is sent when no carb or UAM curve raised eventualBG`() {
        val adjuster = FakeMlSmbAdjuster()

        val rT = runSmbWithMl(adjuster, profile = profile().copy(enableSMB_always = true, enableUAM = false))

        val request = adjuster.requests.single()
        assertThat(request.predCurve).isEqualTo(MlPredCurve.IOB)
        assertThat(rT.predBGs!!.COB).isNull()
        assertThat(rT.predBGs!!.UAM).isNull()
        assertThat(request.predBg30Mgdl).isEqualTo(rT.predBGs!!.IOB!![6].toDouble())
    }

    @Test
    fun `COB curve is sent when its end gave eventualBG`() {
        val adjuster = FakeMlSmbAdjuster()
        val meal = MealData(
            carbs = 40.0,
            mealCOB = 40.0,
            slopeFromMaxDeviation = 0.0,
            slopeFromMinDeviation = 0.0,
            lastBolusTime = currentTime - 3600000L,
            lastCarbTime = currentTime - 30 * 60000L
        )

        val rT = runSmbWithMl(adjuster, profile = profile().copy(enableSMB_always = true, enableUAM = false), mealData = meal)

        val request = adjuster.requests.single()
        assertThat(request.predCurve).isEqualTo(MlPredCurve.COB)
        assertThat(rT.eventualBG).isEqualTo(rT.predBGs!!.COB!!.last().toDouble())
        assertThat(request.predBg30Mgdl).isEqualTo(rT.predBGs!!.COB!![6].toDouble())
        assertThat(request.cobG).isEqualTo(40.0)
    }
}
