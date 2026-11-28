package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SC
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
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import kotlin.math.exp
import kotlin.math.sin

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
 * The health data of a scenario that sets it, for the physiology input of a tick: the health snapshot and the
 * steps and heart rate of "right now".
 */
internal class AimiReplayScenarioHealth(
    val snapshot: HealthContextSnapshot,
    val stepsToday: Int,
    val heartRate: Int,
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
 * @property steps every step count row of the session, shown the same way as the glucose.
 * @property heartRates every heart rate row of the session, shown the same way.
 * @property healthAt the health data of the physiology input at the time of a tick, or null for the
 * fixed answers of the rig (resting, no steps).
 * @property preferences sets the preferences of the session before the first tick. Every key it
 * does not set keeps its default value.
 */
internal class AimiReplayScenario(
    val name: String,
    val zoneId: String,
    val ticks: List<AimiReplayScenarioTick>,
    val glucose: List<GV>,
    val boluses: List<BS>,
    val therapyEvents: List<TE>,
    val dailyDoseU: Double,
    val steps: List<SC>,
    val heartRates: List<HR>,
    val healthAt: ((tickTimeMs: Long) -> AimiReplayScenarioHealth)?,
    val preferences: (Preferences) -> Unit,
)

/**
 * The synthetic scenarios of gate G1 and of the dose lock (`AimiDoseLockTest`).
 *
 * Every number is invented. Each scenario says in its comment what part of the dose path it is
 * meant to reach. `AimiScenarioCoverageTest` checks that it really gets there.
 */
internal object AimiReplayScenarios {

    /** 2026-03-10 09:00 UTC, a Tuesday. 10:00 in Paris. */
    private const val START_MS = 1_773_133_200_000L

    /** 2026-03-10 01:30 UTC. 02:30 in Paris, so the local hour is a night hour. */
    private const val NIGHT_START_MS = START_MS - 450 * 60_000L
    private const val MINUTE_MS = 60_000L
    private const val FIVE_MINUTES_MS = 300_000L
    private const val HOUR_MS = 3_600_000L
    private const val HISTORY_HOURS = 3

    private val rapidInsulin = ICfg(insulinLabel = "rapid", insulinEndTime = 6 * HOUR_MS, insulinPeakTime = 75 * 60_000L, concentration = 1.0)

    private fun bolus(startMs: Long, minutes: Int, units: Double, type: BS.Type): BS =
        BS(timestamp = startMs + minutes * MINUTE_MS, utcOffset = 0L, amount = units, type = type, iCfg = rapidInsulin)

    private fun note(minutes: Int, text: String, durationMinutes: Int): TE = TE(
        timestamp = START_MS + minutes * MINUTE_MS,
        utcOffset = 0L,
        duration = durationMinutes * MINUTE_MS,
        type = TE.Type.NOTE,
        note = text,
        glucoseUnit = GlucoseUnit.MGDL,
    )

    private val steadyRiseGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 120.0 else 120.0 + 100.0 * minutes / 35.0 }

    private val fastRiseGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 105.0 else 105.0 + 1.6 * minutes + 0.02 * minutes * minutes }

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

    /** A steady rise from 120 to 220 mg/dL, 8 ticks, in the morning, with insulin on board from two small boluses. */
    val steadyRise: AimiReplayScenario = scenario(
        name = "steady rise",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(START_MS, -50, 0.8, BS.Type.SMB), bolus(START_MS, -20, 0.9, BS.Type.SMB)),
        fullArguments = false,
    )

    /** A fall from 130 toward 70 mg/dL, 6 ticks, in another time zone. */
    val fallTowardLow: AimiReplayScenario = scenario(
        name = "fall toward low",
        zoneId = "America/New_York",
        tickCount = 6,
        glucoseAt = { minutes -> if (minutes <= 0) 130.0 else 130.0 - 60.0 * minutes / 25.0 },
        iobAtStart = 2.2,
        boluses = listOf(bolus(START_MS, -40, 2.5, BS.Type.NORMAL)),
        fullArguments = false,
    )

    /**
     * A declared meal: 50 g of carbs entered 10 minutes before the first tick with a 3 U bolus,
     * then a rise from 110 to 190 mg/dL. Meant to reach the carbs-on-board side of the tick: SMB
     * allowed because of COB, the COB prediction curve, the meal stages.
     */
    val declaredMeal: AimiReplayScenario = scenario(
        name = "declared meal with carbs on board",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = { minutes -> if (minutes <= 0) 110.0 else 110.0 + 80.0 * minutes / 45.0 },
        iobAtStart = 2.8,
        boluses = listOf(bolus(START_MS, -10, 3.0, BS.Type.NORMAL)),
        fullArguments = true,
        mealAt = { minutes ->
            MealData(carbs = 50.0, mealCOB = 46.0 - 0.4 * minutes, lastBolusTime = START_MS - 10 * MINUTE_MS, lastCarbTime = START_MS - 10 * MINUTE_MS)
        },
    )

    /**
     * A fast rise with no carbs entered and almost no insulin on board: 105 to about 215 mg/dL,
     * faster at each tick. Meant to reach the undeclared-meal side: UAM, Autodrive and its SMBs.
     */
    val undeclaredFastRise: AimiReplayScenario = scenario(
        name = "undeclared fast rise",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = fastRiseGlucose,
        iobAtStart = 0.2,
        boluses = emptyList(),
        fullArguments = true,
    )

    /**
     * A high plateau around 250 mg/dL after a rise in the hour before, with 3.5 U on board from
     * two boluses. Meant to reach the long-high side: correction with insulin already on board,
     * the IOB limits, the high-glucose guards.
     */
    val highPlateau: AimiReplayScenario = scenario(
        name = "high plateau with insulin on board",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes ->
            when {
                minutes <= -60 -> 180.0
                minutes <= 0   -> 250.0 + 70.0 * minutes / 60.0
                else           -> 250.0 + 3.0 * sin(minutes / 10.0)
            }
        },
        iobAtStart = 3.5,
        boluses = listOf(bolus(START_MS, -60, 2.0, BS.Type.SMB), bolus(START_MS, -30, 1.5, BS.Type.SMB)),
        fullArguments = true,
    )

    /**
     * A fast fall from 170 to 66 mg/dL with 4 U on board and a temp basal running. Meant to
     * reach the low-glucose suspend: a zero temp, no SMB.
     */
    val fastFall: AimiReplayScenario = scenario(
        name = "fast fall with insulin on board",
        zoneId = "Europe/Paris",
        tickCount = 9,
        glucoseAt = { minutes -> if (minutes <= 0) 170.0 else 170.0 - 2.6 * minutes },
        iobAtStart = 4.0,
        boluses = listOf(bolus(START_MS, -35, 4.5, BS.Type.NORMAL)),
        fullArguments = true,
        currentTempAt = { index -> CurrentTemp(duration = maxOf(0, 20 - 5 * index), rate = if (index < 4) 1.5 else 0.0, minutesrunning = 10 + 5 * index) },
    )

    /**
     * A real low and a rebound: a fall to 58 mg/dL in the first 15 minutes, then a rise to about
     * 120 mg/dL. Meant to reach the hypo guards first and the post-hypo path after.
     */
    val lowThenRebound: AimiReplayScenario = scenario(
        name = "low then rebound",
        zoneId = "Europe/Paris",
        tickCount = 12,
        glucoseAt = { minutes ->
            when {
                minutes <= -30 -> 110.0
                minutes <= 0   -> 72.0 - 38.0 * minutes / 30.0
                minutes <= 15  -> 72.0 - 14.0 * minutes / 15.0
                else           -> 58.0 + 1.6 * (minutes - 15)
            }
        },
        iobAtStart = 0.8,
        boluses = listOf(bolus(START_MS, -70, 1.2, BS.Type.SMB)),
        fullArguments = true,
    )

    /**
     * The same session as [steadyRise], but at 02:30 local time. The tick uses the local hour, so
     * what differs between the two is what the night changes.
     */
    val steadyRiseAtNight: AimiReplayScenario = scenario(
        name = "steady rise at night",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(NIGHT_START_MS, -50, 0.8, BS.Type.SMB), bolus(NIGHT_START_MS, -20, 0.9, BS.Type.SMB)),
        fullArguments = false,
        startMs = NIGHT_START_MS,
    )

    /**
     * A temporary target raised to 140 mg/dL, as before exercise, with a slow rise from 135 to
     * 156 mg/dL. Meant to reach the high-target side: no SMB with a high temp target.
     */
    val raisedTempTarget: AimiReplayScenario = scenario(
        name = "raised temp target",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 135.0 else 135.0 + 0.6 * minutes },
        iobAtStart = 0.5,
        boluses = emptyList(),
        fullArguments = true,
        profile = { adultProfile().copy(min_bg = 140.0, max_bg = 140.0, target_bg = 140.0, temptargetSet = true, high_temptarget_raises_sensitivity = true) },
    )

    /**
     * A temporary target lowered to 80 mg/dL with a slow rise from 115 to 143 mg/dL. Meant to
     * reach the low-target side: a target of 80 mg/dL in the tick, and a temp basal above the
     * profile rate at a glucose where the default target asks for little.
     */
    val loweredTempTarget: AimiReplayScenario = scenario(
        name = "lowered temp target",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 115.0 else 115.0 + 0.8 * minutes },
        iobAtStart = 0.6,
        boluses = emptyList(),
        fullArguments = true,
        profile = {
            adultProfile().copy(
                min_bg = 80.0,
                max_bg = 80.0,
                target_bg = 80.0,
                temptargetSet = true,
                low_temptarget_lowers_sensitivity = true,
                enableSMB_always = false,
            )
        },
    )

    /**
     * The fast rise of [undeclaredFastRise] with "Enable SMB" switched off in the preferences. The
     * plugin then passes `microBolusAllowed = false` and a profile with every SMB flag off. Meant
     * to reach the SMB switch gate of every SMB writer: no SMB on any tick, temp basal only.
     */
    val smbOffByPreference: AimiReplayScenario = scenario(
        name = "SMB off by preference",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = fastRiseGlucose,
        iobAtStart = 0.2,
        boluses = emptyList(),
        fullArguments = true,
        profile = {
            adultProfile().copy(
                enableSMB_with_COB = false,
                enableSMB_with_temptarget = false,
                allowSMB_with_high_temptarget = false,
                enableSMB_always = false,
                enableSMB_after_carbs = false,
            )
        },
        microBolusAllowed = false,
        preferences = { it.put(BooleanKey.ApsUseSmb, false) },
    )

    /**
     * A rise from 200 to 240 mg/dL with insulin on board, where the SMB switch of the preferences
     * is on but the loop does not allow a micro bolus (`microBolusAllowed = false`, as a
     * constraint of the pump or of the objectives gives). Meant to reach the same gate from the
     * argument alone, at a glucose where the tick wants much insulin.
     */
    val microBolusNotAllowed: AimiReplayScenario = scenario(
        name = "micro bolus not allowed",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 200.0 + 0.5 * minutes else 200.0 + 40.0 * minutes / 35.0 },
        iobAtStart = 1.0,
        boluses = listOf(bolus(START_MS, -90, 1.5, BS.Type.NORMAL)),
        fullArguments = true,
        microBolusAllowed = false,
    )

    /**
     * An AIMI meal mode started by a note: the note "lunch" is written one minute before the first
     * tick and lasts 60 minutes. Glucose is flat at 115 mg/dL for 10 minutes and then rises by
     * 10 mg/dL per 5 minutes. Meant to reach the manual meal modes: the prebolus and the meal basal.
     */
    val lunchModeByNote: AimiReplayScenario = scenario(
        name = "lunch mode by note",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = { minutes -> if (minutes <= 10) 115.0 else 115.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = emptyList(),
        fullArguments = true,
        notes = listOf(note(minutes = -1, text = "lunch", durationMinutes = 60)),
    )

    /**
     * A sport note that lasts 60 minutes, with glucose near 140 mg/dL. Meant to reach the
     * exercise gate that the therapy notes close.
     */
    val sportModeByNote: AimiReplayScenario = scenario(
        name = "sport mode by note",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { minutes -> 140.0 + 4.0 * sin(minutes / 12.0) },
        iobAtStart = 0.9,
        boluses = listOf(bolus(START_MS, -80, 1.0, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -5, text = "sport", durationMinutes = 60)),
    )

    /**
     * A "stop" note that ends a meal mode: the note "dinner" is written 20 minutes before the
     * first tick, and the note "stop" 12 minutes after it, while glucose rises from 125 mg/dL.
     * Meant to reach the database writes of the tick: with a stop note, the tick asks the database
     * to delete the note of every mode.
     */
    val stopNoteEndsMealMode: AimiReplayScenario = scenario(
        name = "stop note ends a meal mode",
        zoneId = "Europe/Paris",
        tickCount = 7,
        glucoseAt = { minutes -> if (minutes <= 0) 125.0 else 125.0 + 1.4 * minutes },
        iobAtStart = 1.6,
        boluses = listOf(bolus(START_MS, -18, 1.8, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -20, text = "dinner", durationMinutes = 60), note(minutes = 12, text = "stop", durationMinutes = 30)),
    )

    /**
     * A walk: 550 steps per 5 minutes and a heart rate of 128 against 58 at rest, for the 30
     * minutes before the session and during it, with glucose going down slowly from 150 mg/dL.
     * The steps and heart rates come from the database fake and from the physiology input of the tick.
     * Meant to reach the activity side: the heart rate and steps stage, the effort belief, the
     * activity guards.
     */
    val walkWithRaisedHeartRate: AimiReplayScenario = scenario(
        name = "walk with raised heart rate",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 150.0 else 150.0 - 0.6 * minutes },
        iobAtStart = 1.2,
        boluses = listOf(bolus(START_MS, -45, 1.4, BS.Type.SMB)),
        fullArguments = true,
        steps = (-30..35 step 5).map { minutes ->
            val walked = minutes + 35
            SC(
                duration = FIVE_MINUTES_MS,
                timestamp = START_MS + minutes * MINUTE_MS,
                steps5min = 550,
                steps10min = minOf(walked, 10) * 110,
                steps15min = minOf(walked, 15) * 110,
                steps30min = minOf(walked, 30) * 110,
                steps60min = minOf(walked, 60) * 110,
                steps180min = walked * 110,
                device = "rig",
                utcOffset = 0L,
            )
        },
        heartRates = (-180..35 step 5).map { minutes ->
            HR(duration = MINUTE_MS, timestamp = START_MS + minutes * MINUTE_MS, beatsPerMinute = if (minutes < -30) 62.0 else 128.0, device = "rig", utcOffset = 0L)
        },
        healthAt = { tickTimeMs ->
            AimiReplayScenarioHealth(
                snapshot = HealthContextSnapshot(
                    stepsLast5m = 550,
                    stepsLast15m = 1650,
                    stepsLast60m = 3300 + ((tickTimeMs - START_MS) / MINUTE_MS).toInt() * 110,
                    activityState = "WALKING",
                    hrNow = 128,
                    hrAvg15m = 127,
                    hrMeasuredAtMs = tickTimeMs,
                    rhrResting = 58,
                    timestamp = tickTimeMs,
                    confidence = 0.8,
                    source = "rig",
                    isValid = true,
                ),
                stepsToday = 6200 + ((tickTimeMs - START_MS) / MINUTE_MS).toInt() * 110,
                heartRate = 128,
            )
        },
    )

    /**
     * The rise of [steadyRise] for a small child: 0.25 U/h basal, 180 mg/dL per unit, 9 U per
     * day. Meant to reach the limits that scale with the daily dose and the basal, at their small end.
     */
    val smallChild: AimiReplayScenario = scenario(
        name = "small child profile",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 0.3,
        boluses = listOf(bolus(START_MS, -50, 0.2, BS.Type.SMB), bolus(START_MS, -20, 0.15, BS.Type.SMB)),
        fullArguments = true,
        profile = {
            adultProfile().copy(
                max_iob = 2.0,
                max_daily_basal = 0.35,
                max_basal = 1.0,
                carb_ratio = 28.0,
                sens = 180.0,
                current_basal = 0.25,
                variable_sens = 180.0,
                TDD = 9.0,
            )
        },
        dailyDoseU = 9.0,
    )

    /**
     * The rise of [steadyRise] for a large adult with high needs: 2.4 U/h basal, 16 mg/dL per
     * unit, 115 U per day. Meant to reach the same limits at their large end.
     */
    val largeAdult: AimiReplayScenario = scenario(
        name = "large adult profile",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 6.0,
        boluses = listOf(bolus(START_MS, -50, 4.0, BS.Type.SMB), bolus(START_MS, -20, 3.0, BS.Type.SMB)),
        fullArguments = true,
        profile = {
            adultProfile().copy(
                max_iob = 25.0,
                max_daily_basal = 2.8,
                max_basal = 10.0,
                carb_ratio = 4.0,
                sens = 16.0,
                current_basal = 2.4,
                variable_sens = 16.0,
                TDD = 115.0,
            )
        },
        dailyDoseU = 115.0,
    )

    val all: List<AimiReplayScenario> = listOf(
        flatAtTarget,
        steadyRise,
        fallTowardLow,
        declaredMeal,
        undeclaredFastRise,
        highPlateau,
        fastFall,
        lowThenRebound,
        steadyRiseAtNight,
        raisedTempTarget,
        loweredTempTarget,
        smbOffByPreference,
        microBolusNotAllowed,
        lunchModeByNote,
        sportModeByNote,
        stopNoteEndsMealMode,
        walkWithRaisedHeartRate,
        smallChild,
        largeAdult,
    )

    /**
     * @param glucoseAt glucose in mg/dL at a number of minutes from the first tick. Negative
     * minutes are the history before the session.
     * @param fullArguments true to fill in the argument fields that the version 1 capture does
     * not hold (the stable band, the sensor, the running time of the temp).
     * @param startMs the time of the first tick.
     * @param profile makes the profile of a tick.
     * @param mealAt the meal data at a number of minutes from the first tick, or null for no carbs.
     * @param currentTempAt the running temp basal at a tick, or null for none.
     * @param notes therapy notes, added to the cannula and sensor changes every scenario has.
     */
    private fun scenario(
        name: String,
        zoneId: String,
        tickCount: Int,
        glucoseAt: (minutes: Int) -> Double,
        iobAtStart: Double,
        boluses: List<BS>,
        fullArguments: Boolean,
        startMs: Long = START_MS,
        profile: () -> OapsProfileAimi = ::adultProfile,
        dailyDoseU: Double = 42.0,
        mealAt: ((minutes: Int) -> MealData)? = null,
        currentTempAt: ((index: Int) -> CurrentTemp)? = null,
        microBolusAllowed: Boolean = true,
        notes: List<TE> = emptyList(),
        steps: List<SC> = emptyList(),
        heartRates: List<HR> = emptyList(),
        healthAt: ((tickTimeMs: Long) -> AimiReplayScenarioHealth)? = null,
        preferences: (Preferences) -> Unit = {},
    ): AimiReplayScenario {
        val lastMinute = (tickCount - 1) * 5
        val glucose = (-HISTORY_HOURS * 60..lastMinute step 5).map { minutes ->
            GV(
                timestamp = startMs + minutes * MINUTE_MS,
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
            val now = startMs + index * FIVE_MINUTES_MS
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
                currentTemp = currentTempAt?.invoke(index) ?: CurrentTemp(duration = 0, rate = 0.0, minutesrunning = if (fullArguments) 0 else null),
                iobArray = iobCurve(now, iobNow),
                pkpdIobArray = null,
                profile = profile(),
                autosens = AutosensResult(ratio = 1.0),
                mealData = mealAt?.invoke(minutes) ?: MealData(lastBolusTime = boluses.maxOfOrNull { it.timestamp } ?: 0L),
                microBolusAllowed = microBolusAllowed,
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
                TE(timestamp = startMs - 30 * HOUR_MS, utcOffset = 0L, type = TE.Type.CANNULA_CHANGE, glucoseUnit = GlucoseUnit.MGDL),
                TE(timestamp = startMs - 100 * HOUR_MS, utcOffset = 0L, type = TE.Type.SENSOR_CHANGE, glucoseUnit = GlucoseUnit.MGDL),
            ) + notes,
            dailyDoseU = dailyDoseU,
            steps = steps,
            heartRates = heartRates,
            healthAt = healthAt,
            preferences = preferences,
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
