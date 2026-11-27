package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import kotlin.math.exp

/**
 * The arguments of one `determine_basal` call of a scenario. The rig gives a fresh copy of the
 * profile and of the meal data to each tick, because the tick changes them in place.
 */
internal class AimiReplayScenarioTick(
    val timeMs: Long,
    val glucoseStatus: GlucoseStatusAIMI,
    val currentTemp: CurrentTemp,
    val iobArray: Array<IobTotal>,
    val pkpdIobArray: Array<IobTotal>?,
    val profile: OapsProfileAimi,
    val autosens: AutosensResult,
    val mealData: MealData,
    val microBolusAllowed: Boolean,
    val flatBGsDetected: Boolean,
    val dynIsfMode: Boolean,
    val effectiveDiaHours: Double,
    val effectivePeakMinutes: Double,
    val extraDebug: String,
)

/**
 * A made-up session for the replay rig: the ticks, and what the database and the statistics
 * answer while they run. No value here comes from a real person.
 *
 * @property zoneId the time zone the session is recorded in.
 * @property glucose every glucose reading of the session. The database fake only shows the
 * readings up to the time of the tick that is running.
 * @property boluses every bolus of the session, shown the same way.
 * @property therapyEvents every therapy event of the session, shown the same way.
 * @property dailyDoseU the total daily dose the statistics fake answers, in units.
 */
internal class AimiReplayScenario(
    val name: String,
    val zoneId: String,
    val ticks: List<AimiReplayScenarioTick>,
    val glucose: List<GV>,
    val boluses: List<BS>,
    val therapyEvents: List<TE>,
    val dailyDoseU: Double,
)

/** The synthetic scenarios of gate G1. */
internal object AimiReplayScenarios {

    /** 2026-03-10 09:00 UTC, a Tuesday. */
    private const val START_MS = 1_773_133_200_000L
    private const val FIVE_MINUTES_MS = 300_000L
    private const val HOUR_MS = 3_600_000L
    private const val HISTORY_HOURS = 3

    private val rapidInsulin = ICfg(insulinLabel = "rapid", insulinEndTime = 6 * HOUR_MS, insulinPeakTime = 75 * 60_000L, concentration = 1.0)

    /** Flat glucose at the target of 100 mg/dL, 6 ticks, with every argument field filled in. */
    val flatAtTarget: AimiReplayScenario = scenario(
        name = "flat at target",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { 100.0 },
        iobAtStart = 0.3,
        boluses = emptyList(),
        // The stable band, the sensor and the running time of the temp are not in the version 1 arguments.
        fullArguments = true,
    )

    /** A steady rise from 120 to 220 mg/dL, 8 ticks, with insulin on board from two small boluses. */
    val steadyRise: AimiReplayScenario = scenario(
        name = "steady rise",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 120.0 else 120.0 + 100.0 * minutes / 35.0 },
        iobAtStart = 1.4,
        boluses = listOf(
            BS(timestamp = START_MS - 50 * 60_000L, utcOffset = 0L, amount = 0.8, type = BS.Type.SMB, iCfg = rapidInsulin),
            BS(timestamp = START_MS - 20 * 60_000L, utcOffset = 0L, amount = 0.9, type = BS.Type.SMB, iCfg = rapidInsulin),
        ),
        fullArguments = false,
    )

    /** A fall from 130 toward 70 mg/dL, 6 ticks, in another time zone. */
    val fallTowardLow: AimiReplayScenario = scenario(
        name = "fall toward low",
        zoneId = "America/New_York",
        tickCount = 6,
        glucoseAt = { minutes -> if (minutes <= 0) 130.0 else 130.0 - 60.0 * minutes / 25.0 },
        iobAtStart = 2.2,
        boluses = listOf(
            BS(timestamp = START_MS - 40 * 60_000L, utcOffset = 0L, amount = 2.5, type = BS.Type.NORMAL, iCfg = rapidInsulin),
        ),
        fullArguments = false,
    )

    val all: List<AimiReplayScenario> = listOf(flatAtTarget, steadyRise, fallTowardLow)

    /**
     * @param glucoseAt glucose in mg/dL at a number of minutes from the first tick. Negative
     * minutes are the history before the session.
     * @param fullArguments true to fill in the argument fields that the version 1 capture does
     * not hold (the stable band, the sensor, the running time of the temp).
     */
    private fun scenario(
        name: String,
        zoneId: String,
        tickCount: Int,
        glucoseAt: (minutes: Int) -> Double,
        iobAtStart: Double,
        boluses: List<BS>,
        fullArguments: Boolean,
    ): AimiReplayScenario {
        val lastMinute = (tickCount - 1) * 5
        val glucose = (-HISTORY_HOURS * 60..lastMinute step 5).map { minutes ->
            GV(
                timestamp = START_MS + minutes * 60_000L,
                utcOffset = 0L,
                raw = glucoseAt(minutes),
                value = glucoseAt(minutes),
                trendArrow = TrendArrow.FLAT,
                noise = null,
                sourceSensor = SourceSensor.UNKNOWN,
            )
        }
        val ticks = (0 until tickCount).map { index ->
            val minutes = index * 5
            val now = START_MS + index * FIVE_MINUTES_MS
            val bg = glucoseAt(minutes)
            val delta = bg - glucoseAt(minutes - 5)
            val shortAvgDelta = (bg - glucoseAt(minutes - 15)) / 3.0
            val longAvgDelta = (bg - glucoseAt(minutes - 40)) / 8.0
            // Insulin on board goes down by about 4 % per 5 minutes.
            val iobNow = iobAtStart * exp(-0.04 * index)
            AimiReplayScenarioTick(
                timeMs = now,
                glucoseStatus = GlucoseStatusAIMI(
                    glucose = bg,
                    noise = 0.0,
                    delta = delta,
                    shortAvgDelta = shortAvgDelta,
                    longAvgDelta = longAvgDelta,
                    date = now,
                    duraISFminutes = if (fullArguments) 45.0 + minutes else 0.0,
                    duraISFaverage = if (fullArguments) bg else 0.0,
                    combinedDelta = if (fullArguments) (delta + shortAvgDelta) / 2.0 else 0.0,
                    sourceSensor = if (fullArguments) SourceSensor.UNKNOWN else null,
                ),
                currentTemp = CurrentTemp(duration = 0, rate = 0.0, minutesrunning = if (fullArguments) 0 else null),
                iobArray = iobCurve(now, iobNow),
                pkpdIobArray = null,
                profile = adultProfile(),
                autosens = AutosensResult(ratio = 1.0),
                mealData = MealData(lastBolusTime = boluses.maxOfOrNull { it.timestamp } ?: 0L),
                microBolusAllowed = true,
                flatBGsDetected = false,
                dynIsfMode = true,
                effectiveDiaHours = 6.0,
                effectivePeakMinutes = 75.0,
                extraDebug = "",
            )
        }
        return AimiReplayScenario(
            name = name,
            zoneId = zoneId,
            ticks = ticks,
            glucose = glucose,
            boluses = boluses,
            therapyEvents = listOf(
                TE(timestamp = START_MS - 30 * HOUR_MS, utcOffset = 0L, type = TE.Type.CANNULA_CHANGE, glucoseUnit = GlucoseUnit.MGDL),
                TE(timestamp = START_MS - 100 * HOUR_MS, utcOffset = 0L, type = TE.Type.SENSOR_CHANGE, glucoseUnit = GlucoseUnit.MGDL),
            ),
            dailyDoseU = 42.0,
        )
    }

    /**
     * The IOB array the plugin gives to the tick: 48 points, 5 minutes apart, from now on. Each
     * point also holds the IOB there would be with a zero temp from now.
     */
    private fun iobCurve(nowMs: Long, iobNow: Double): Array<IobTotal> =
        Array(48) { step ->
            val decay = exp(-0.04 * step)
            val iob = iobNow * decay
            IobTotal(
                time = nowMs + step * FIVE_MINUTES_MS,
                iob = iob,
                activity = iob * 0.008,
                basaliob = iob * 0.2,
                iobWithZeroTemp = IobTotal(
                    time = nowMs + step * FIVE_MINUTES_MS,
                    iob = iob - 0.075 * step * decay,
                    activity = iob * 0.0075,
                    basaliob = iob * 0.2 - 0.075 * step * decay,
                ),
            )
        }

    /** An adult profile: 0.9 U/h basal, 45 mg/dL per unit, 9 g per unit, target 100 mg/dL. */
    private fun adultProfile(): OapsProfileAimi = OapsProfileAimi(
        dia = 6.0,
        min_5m_carbimpact = 8.0,
        max_iob = 8.0,
        max_daily_basal = 1.1,
        max_basal = 4.0,
        min_bg = 100.0,
        max_bg = 100.0,
        target_bg = 100.0,
        carb_ratio = 9.0,
        sens = 45.0,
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
        enableSMB_with_COB = true,
        enableSMB_with_temptarget = true,
        allowSMB_with_high_temptarget = false,
        enableSMB_always = true,
        enableSMB_after_carbs = true,
        maxSMBBasalMinutes = 30,
        maxUAMSMBBasalMinutes = 30,
        bolus_increment = 0.05,
        carbsReqThreshold = 1,
        current_basal = 0.9,
        temptargetSet = false,
        autosens_max = 1.2,
        out_units = "mg/dl",
        lgsThreshold = 70,
        variable_sens = 45.0,
        insulinDivisor = 75,
        TDD = 42.0,
        peakTime = 75.0,
        futureActivity = 0.0,
        sensorLagActivity = 0.0,
        historicActivity = 0.0,
        currentActivity = 0.0,
    )

    /** A total daily dose record for the statistics fake. */
    fun dailyDose(timestampMs: Long, totalU: Double): TDD =
        TDD(timestamp = timestampMs, utcOffset = 0L, basalAmount = totalU * 0.5, bolusAmount = totalU * 0.5, totalAmount = totalU)
}
