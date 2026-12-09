package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.iob.InMemoryGlucoseValue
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
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoBoostPlan
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import kotlin.math.exp
import kotlin.math.roundToLong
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
 * @property statusFromTable true when the rig, as the shell, makes the glucose status of each tick
 * from the bucketed table with the real glucose calculator, the way `OpenAPSAIMIPlugin.invoke` does.
 * The `glucoseStatus` of the ticks is then not used. False for a status written by hand.
 * @property bucketedRows every row of the bucketed glucose table of the session, or null for one row
 * per reading of [glucose]. The table fake only shows the rows up to the time of the tick that is
 * running. A scenario sets it to put rows in the table that are no readings (filled gaps), or to
 * hold fewer rows than readings (a sensor with one reading per minute).
 * @property seed what happened before the first tick and is not a preference, or null for nothing.
 * @property unwritableFiles the names of the AIMI files that cannot be written in this session: the
 * storage answers `false` for every write to them, as a full disk or a denied permission does. The
 * tick writes no file and gets no answer of a write, so a capture does not hold this and does not
 * need it. Only the shell sees it: a replay of such a scenario gives the same names to
 * `AimiReplayRig.replay`, for the storage of its shell.
 * @property failedInputTicks the ticks, by their number in the session, whose physiology input the
 * shell could not prepare. Such a tick ends in the safe hold of the tick. A capture holds the failed
 * input, so the scenario can be replayed.
 * @property restartBeforeTicks the ticks, by their number in the session, before which the app is
 * started again: the tick runs on a new engine, and everything that lives only in memory is gone.
 * The preferences, the database and the files are kept, as a restart of the process keeps them.
 * @property screenWritesDuringTick what a screen writes to the preferences while a tick runs, by the
 * number of the tick in the session. The rig makes the writes after it, as the shell, read the
 * inputs of that tick, so the tick does not see them. A replay does not make them: the capture holds
 * the inputs of the tick.
 * @property loopSmbIntervalMinutes the "Max SMB frequency" of the loop in minutes, or null. With a
 * value, the rig makes the shell step that holds an SMB coming too soon after the last bolus
 * (`AimiLoopIntervalHold`), as `OpenAPSAIMIPlugin.invoke` does. With null the rig leaves this step
 * out. The hold changes the result after the tick, so such a scenario is not in
 * [AimiReplayScenarios.all]: a replay of the tick alone would not give the held result.
 * @property profileStaticIsfMgdl the ISF of the profile of the person in mg/dL per unit, which the
 * shell notes before each tick (`IsfSourceTelemetry.recordProfileStatic`, as in
 * `OpenAPSAIMIPlugin.invoke`), or null for a shell that does not note it. The tick reads it from
 * there. A capture holds it (`AimiReplayArguments.profileStaticIsfMgdl`), and a replay notes it again.
 * @property uamConfidence the UAM confidence, from 0 to 1, that the rig, as the shell, gives to every
 * tick of the session (the `uamConfidence` argument of `determine_basal`). The shell of the app reads
 * it from `AimiUamHandler.confidenceOrZero` before each tick. A capture holds it
 * (`AimiReplayArguments.uamConfidence`).
 * @property uamModel true, the default, when the shell of the session has the UAM model the app ships,
 * as a phone has: the rig passes the model as a pure function (`UamPurePredictor`) to every tick, and
 * the `uamModelPresent` argument is true. False for a phone whose model file is missing: the tick
 * gets no model, its model SMB is 0, and `uamModelPresent` is false. A capture holds each call of the
 * tick to the model and its answer (`AimiReplayCapture.uamCalls`), so a replay runs no model.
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
    val statusFromTable: Boolean,
    val bucketedRows: List<InMemoryGlucoseValue>?,
    val seed: AimiReplayScenarioSeed? = null,
    val unwritableFiles: Set<String> = emptySet(),
    val failedInputTicks: Set<Int> = emptySet(),
    val restartBeforeTicks: Set<Int> = emptySet(),
    val screenWritesDuringTick: Map<Int, (Preferences) -> Unit> = emptyMap(),
    val loopSmbIntervalMinutes: Int? = null,
    val profileStaticIsfMgdl: Double? = null,
    val uamConfidence: Double = RIG_UAM_CONFIDENCE,
    val uamModel: Boolean = true,
) {

    /** This scenario under the name [name], with one more file that cannot be written, see [unwritableFiles]. */
    fun withUnwritableFile(name: String, file: String): AimiReplayScenario = AimiReplayScenario(
        name = name,
        zoneId = zoneId,
        ticks = ticks,
        glucose = glucose,
        boluses = boluses,
        therapyEvents = therapyEvents,
        dailyDoseU = dailyDoseU,
        steps = steps,
        heartRates = heartRates,
        healthAt = healthAt,
        preferences = preferences,
        statusFromTable = statusFromTable,
        bucketedRows = bucketedRows,
        seed = seed,
        unwritableFiles = unwritableFiles + file,
        failedInputTicks = failedInputTicks,
        restartBeforeTicks = restartBeforeTicks,
        screenWritesDuringTick = screenWritesDuringTick,
        loopSmbIntervalMinutes = loopSmbIntervalMinutes,
        profileStaticIsfMgdl = profileStaticIsfMgdl,
        uamConfidence = uamConfidence,
        uamModel = uamModel,
    )

    /** This scenario under the name [name], with another UAM confidence for every tick, see [uamConfidence]. */
    fun withUamConfidence(name: String, uamConfidence: Double): AimiReplayScenario = AimiReplayScenario(
        name = name,
        zoneId = zoneId,
        ticks = ticks,
        glucose = glucose,
        boluses = boluses,
        therapyEvents = therapyEvents,
        dailyDoseU = dailyDoseU,
        steps = steps,
        heartRates = heartRates,
        healthAt = healthAt,
        preferences = preferences,
        statusFromTable = statusFromTable,
        bucketedRows = bucketedRows,
        seed = seed,
        unwritableFiles = unwritableFiles,
        failedInputTicks = failedInputTicks,
        restartBeforeTicks = restartBeforeTicks,
        screenWritesDuringTick = screenWritesDuringTick,
        loopSmbIntervalMinutes = loopSmbIntervalMinutes,
        profileStaticIsfMgdl = profileStaticIsfMgdl,
        uamConfidence = uamConfidence,
        uamModel = uamModel,
    )

    /** This scenario under the name [name], on a phone with no UAM model, see [uamModel]. */
    fun withoutUamModel(name: String): AimiReplayScenario = AimiReplayScenario(
        name = name,
        zoneId = zoneId,
        ticks = ticks,
        glucose = glucose,
        boluses = boluses,
        therapyEvents = therapyEvents,
        dailyDoseU = dailyDoseU,
        steps = steps,
        heartRates = heartRates,
        healthAt = healthAt,
        preferences = preferences,
        statusFromTable = statusFromTable,
        bucketedRows = bucketedRows,
        seed = seed,
        unwritableFiles = unwritableFiles,
        failedInputTicks = failedInputTicks,
        restartBeforeTicks = restartBeforeTicks,
        screenWritesDuringTick = screenWritesDuringTick,
        loopSmbIntervalMinutes = loopSmbIntervalMinutes,
        profileStaticIsfMgdl = profileStaticIsfMgdl,
        uamConfidence = uamConfidence,
        uamModel = false,
    )

    companion object {

        /**
         * The UAM confidence of a scenario that sets none: the default of the setting
         * `DoubleKey.AimiUamConfidence`, which is what the tick of a phone gets when the person did
         * not change the setting. Until 2026-12-09 the tick of the rig got 0.0 here, because the rig
         * installed no supplier in `AimiUamHandler`.
         */
        val RIG_UAM_CONFIDENCE: Double = DoubleKey.AimiUamConfidence.defaultValue
    }
}

/**
 * Something that happened before the first tick of a scenario, like a manual Boost a person started
 * from a screen.
 *
 * @property timeMs the time the clock of the rig shows while [run] runs.
 * @property run does it, on the engine of the session. It runs one time, after the engine is built
 * and before the first tick. A replay does not run it: what it leaves must be in the captures.
 */
internal class AimiReplayScenarioSeed(val timeMs: Long, val run: (AimiRigSeedTarget) -> Unit)

/**
 * What a seed can reach.
 *
 * @property tpo the real TPO of the engine.
 * @property preferences the preferences of the session.
 */
internal class AimiRigSeedTarget(val tpo: TpoOrchestrator, val preferences: Preferences)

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

    /** The name of the file the cycle module writes one row to on every tick. */
    private const val CYCLE_LOG_FILE = "oapsaimi_wcycle.csv"

    /** How long before its slot a reading of a table scenario is stamped: 2 minutes and 20 seconds. */
    private const val READING_LEAD_MS = 140_000L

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

    /**
     * What the meal advisor screen writes when the person confirms an estimate
     * (`AimiMealAdvisorScreen.confirmInjection`), in the same order: the carbs, the time, and the
     * trigger last.
     */
    private fun screenConfirmsEstimate(preferences: Preferences, carbsG: Double, atMs: Long) {
        preferences.put(DoubleKey.OApsAIMILastEstimatedCarbs, carbsG)
        preferences.put(DoubleKey.OApsAIMILastEstimatedCarbTime, atMs.toDouble())
        preferences.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
    }

    /**
     * For a scenario in which TPO starts a session: the confirmation by the LLM is off, so the session
     * starts inside the tick. With the confirmation on (the default of a phone) the session starts on
     * another thread, some time after the tick, and the rig could not give the same result twice.
     * The rig stops a session that takes the way of the LLM, see `RigTpo.checkNoLlmPath`.
     */
    private val tpoStartsWithoutLlm: (Preferences) -> Unit = { it.put(BooleanKey.OApsAIMITpoLlmConfirmEnabled, false) }

    private val highPlateauGlucose: (Int) -> Double = { minutes ->
        when {
            minutes <= -60 -> 180.0
            minutes <= 0   -> 250.0 + 70.0 * minutes / 60.0
            else           -> 250.0 + 3.0 * sin(minutes / 10.0)
        }
    }

    private val lowThenReboundGlucose: (Int) -> Double = { minutes ->
        when {
            minutes <= -30 -> 110.0
            minutes <= 0   -> 72.0 - 38.0 * minutes / 30.0
            minutes <= 15  -> 72.0 - 14.0 * minutes / 15.0
            else           -> 58.0 + 1.6 * (minutes - 15)
        }
    }

    /** The hard limit of the max basal of an adult, in U/h. The manual Boost stays under it. */
    private const val ADULT_HARD_MAX_BASAL = 10.0

    /** When the manual Boost of [tpoManualBoostRunsOut] was started: 38 minutes before the first tick. */
    private const val BOOST_START_MS = START_MS - 38 * MINUTE_MS

    private val steadyRiseGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 120.0 else 120.0 + 100.0 * minutes / 35.0 }

    private val fastRiseGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 105.0 else 105.0 + 1.6 * minutes + 0.02 * minutes * minutes }

    private val declaredMealGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 110.0 else 110.0 + 80.0 * minutes / 45.0 }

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
        glucoseAt = declaredMealGlucose,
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
     *
     * The second bolus is 32 minutes before the first tick, not 30: it is 57 minutes old on tick 5
     * and 62 minutes old on tick 6, so it leaves a one-hour window between these two ticks and not
     * on the millisecond of tick 6. For the same reason the first bolus is 62 minutes before the
     * first tick, not 60: it is out of the one-hour window on every tick.
     */
    val highPlateau: AimiReplayScenario = scenario(
        name = "high plateau with insulin on board",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = highPlateauGlucose,
        iobAtStart = 3.5,
        boluses = listOf(bolus(START_MS, -62, 2.0, BS.Type.SMB), bolus(START_MS, -32, 1.5, BS.Type.SMB)),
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
     *
     * TPO is switched off here, so this scenario holds the post-hypo path of the tick alone. With
     * TPO on, it starts a post-hypo session on this glucose: [tpoPostHypoSessionStarts] holds that.
     */
    val lowThenRebound: AimiReplayScenario = lowThenReboundSession("low then rebound", restartBeforeTicks = emptySet())

    private fun lowThenReboundSession(name: String, restartBeforeTicks: Set<Int>): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 12,
        glucoseAt = lowThenReboundGlucose,
        iobAtStart = 0.8,
        boluses = listOf(bolus(START_MS, -70, 1.2, BS.Type.SMB)),
        fullArguments = true,
        preferences = { it.put(BooleanKey.OApsAIMITpoEnabled, false) },
        restartBeforeTicks = restartBeforeTicks,
    )

    /**
     * The session of [lowThenRebound], and the app is started again between tick 7 and tick 8. The
     * ticks of the low (1 to 4) end before the basal learner runs. Tick 5 is the first one after the
     * low that runs it: the learner counts the low and lowers its short-term multiplier to 0.900, and
     * tick 7 makes the first short-term update (0.931). So the state file of the learner holds values
     * that are not the start values. Meant to pin what the basal learner does after a restart: it
     * loads the multipliers and the update times the tick before left in its file; its samples and the
     * time of the last low live only in memory and are gone. [lowThenRebound] is the twin with no restart.
     */
    val restartAfterLowChangedBasalLearner: AimiReplayScenario =
        lowThenReboundSession("restart after a low changed the basal learner", restartBeforeTicks = setOf(8))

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
     * The lunch mode with its prebolus delivered, see [restartInsidePrebolusWindow] and
     * [noRestartInsidePrebolusWindow]: the note "lunch" is written 2 minutes before the first tick
     * and lasts 60 minutes, and the lunch prebolus is 2.5 U. The first tick asks for it. The pump
     * gives it: an SMB of 2.5 U is in the database 2 minutes after the first tick, so the second
     * tick sees it, and the insulin on board holds it from the second tick on.
     */
    private fun lunchPrebolusDelivered(name: String, restartBeforeTicks: Set<Int>): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 4,
        glucoseAt = { minutes -> if (minutes <= 10) 115.0 else 115.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = listOf(bolus(START_MS, 2, 2.5, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -2, text = "lunch", durationMinutes = 60)),
        mealAt = { minutes -> MealData(lastBolusTime = if (minutes >= 5) START_MS + 2 * MINUTE_MS else 0L) },
        preferences = { it.put(DoubleKey.OApsAIMILunchPrebolus, 2.5) },
        restartBeforeTicks = restartBeforeTicks,
        iobAtTick = { index -> 0.4 * exp(-0.04 * index) + if (index >= 1) 2.5 * exp(-0.04 * (index - 1)) else 0.0 },
    )

    /**
     * The app is started again between the first and the second tick of a lunch mode whose prebolus
     * was delivered, see [lunchPrebolusDelivered]. The second tick is still inside the prebolus
     * window of the mode (7 minutes after the note). Meant to pin what the prebolus latch does after
     * a restart: the part of it that lives only in memory is gone, the part in the preferences is kept.
     */
    val restartInsidePrebolusWindow: AimiReplayScenario = lunchPrebolusDelivered("restart inside the prebolus window", restartBeforeTicks = setOf(1))

    /** The twin of [restartInsidePrebolusWindow] with the same data and no restart. */
    val noRestartInsidePrebolusWindow: AimiReplayScenario = lunchPrebolusDelivered("no restart inside the prebolus window", restartBeforeTicks = emptySet())

    /**
     * As [restartInsidePrebolusWindow], but the pump never gives the prebolus: there is no bolus in
     * the database. The first tick asks for 2.5 U and keeps it as pending in the preferences. The app
     * is started again before the second tick. Meant to show that the pending prebolus is still
     * asked for again after a restart, when the first one is not in the database.
     */
    val restartWithPrebolusNotDelivered: AimiReplayScenario = scenario(
        name = "restart inside the prebolus window, prebolus not delivered",
        zoneId = "Europe/Paris",
        tickCount = 4,
        glucoseAt = { minutes -> if (minutes <= 10) 115.0 else 115.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = emptyList(),
        fullArguments = true,
        notes = listOf(note(minutes = -2, text = "lunch", durationMinutes = 60)),
        preferences = { it.put(DoubleKey.OApsAIMILunchPrebolus, 2.5) },
        restartBeforeTicks = setOf(1),
    )

    /**
     * The lunch mode with both of its preboluses delivered, see [restartAfterSecondPrebolus] and
     * [noRestartAfterSecondPrebolus]. It is [lunchPrebolusDelivered] with one tick more: the fourth
     * tick, 17 minutes after the note, asks for the second prebolus of 2.0 U. The pump gives it: an
     * SMB of 2.0 U is in the database 2 minutes after that tick. The fifth tick, 22 minutes after the
     * note, is still inside the window of the second prebolus (15 to 24 minutes). The max IOB is
     * 8 U, above the insulin on board of every tick.
     */
    private fun lunchSecondPrebolusDelivered(name: String, restartBeforeTicks: Set<Int>): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 5,
        glucoseAt = { minutes -> if (minutes <= 10) 115.0 else 115.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = listOf(bolus(START_MS, 2, 2.5, BS.Type.SMB), bolus(START_MS, 17, 2.0, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -2, text = "lunch", durationMinutes = 60)),
        mealAt = { minutes ->
            MealData(
                lastBolusTime = when {
                    minutes >= 20 -> START_MS + 17 * MINUTE_MS
                    minutes >= 5  -> START_MS + 2 * MINUTE_MS
                    else          -> 0L
                },
            )
        },
        preferences = {
            it.put(DoubleKey.OApsAIMILunchPrebolus, 2.5)
            // Above the insulin on board of the fifth tick (4.56 U), so that the max IOB guard of
            // the prebolus does not hide what the latch does.
            it.put(DoubleKey.ApsSmbMaxIob, 8.0)
        },
        restartBeforeTicks = restartBeforeTicks,
        iobAtTick = { index ->
            0.4 * exp(-0.04 * index) +
                (if (index >= 1) 2.5 * exp(-0.04 * (index - 1)) else 0.0) +
                (if (index >= 4) 2.0 * exp(-0.04 * (index - 4)) else 0.0)
        },
    )

    /**
     * The app is started again between the fourth and the fifth tick of a lunch mode whose second
     * prebolus was delivered, see [lunchSecondPrebolusDelivered]. Meant to pin what the second
     * prebolus does after a restart inside its window.
     */
    val restartAfterSecondPrebolus: AimiReplayScenario = lunchSecondPrebolusDelivered("restart after the second prebolus", restartBeforeTicks = setOf(4))

    /** The twin of [restartAfterSecondPrebolus] with the same data and no restart. */
    val noRestartAfterSecondPrebolus: AimiReplayScenario = lunchSecondPrebolusDelivered("no restart after the second prebolus", restartBeforeTicks = emptySet())

    /**
     * As [restartAfterSecondPrebolus], but the pump never gives the second prebolus: only the first
     * one (2.5 U) is in the database. The fourth tick asks for 2.0 U and keeps it as pending in the
     * preferences. The app is started again before the fifth tick. Meant to show that the pending
     * second prebolus is still asked for again after a restart, when it is not in the database: the
     * stored time of the second prebolus must not take this insulin away.
     */
    val restartWithSecondPrebolusNotDelivered: AimiReplayScenario = scenario(
        name = "restart after the second prebolus, second prebolus not delivered",
        zoneId = "Europe/Paris",
        tickCount = 5,
        glucoseAt = { minutes -> if (minutes <= 10) 115.0 else 115.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = listOf(bolus(START_MS, 2, 2.5, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -2, text = "lunch", durationMinutes = 60)),
        mealAt = { minutes -> MealData(lastBolusTime = if (minutes >= 5) START_MS + 2 * MINUTE_MS else 0L) },
        preferences = {
            it.put(DoubleKey.OApsAIMILunchPrebolus, 2.5)
            it.put(DoubleKey.ApsSmbMaxIob, 8.0)
        },
        restartBeforeTicks = setOf(4),
        iobAtTick = { index -> 0.4 * exp(-0.04 * index) + if (index >= 1) 2.5 * exp(-0.04 * (index - 1)) else 0.0 },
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
     * A "stop" note next to a row that is no mode note: a cannula change 122 minutes before the
     * first tick whose note is "left side, before sport", a note "lunch" 18 minutes before the first
     * tick, and a note "stop" 7 minutes after it. The text of the cannula change holds the key word
     * "sport". Meant to pin what the stop note may delete: the lunch note goes, the cannula change stays.
     */
    val stopNoteKeepsCannulaChange: AimiReplayScenario = scenario(
        name = "stop note does not delete a cannula change",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { minutes -> if (minutes <= 0) 125.0 else 125.0 + 1.4 * minutes },
        iobAtStart = 1.6,
        boluses = listOf(bolus(START_MS, -18, 1.8, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(
            TE(
                timestamp = START_MS - 122 * MINUTE_MS,
                utcOffset = 0L,
                type = TE.Type.CANNULA_CHANGE,
                note = "left side, before sport",
                glucoseUnit = GlucoseUnit.MGDL,
            ),
            note(minutes = -18, text = "lunch", durationMinutes = 60),
            note(minutes = 7, text = "stop", durationMinutes = 30),
        ),
    )

    /**
     * A "stop" note that ends while the session runs: the note "dinner" is written 18 minutes
     * before the first tick and lasts 2 hours, and the note "stop" is written 7 minutes after the
     * first tick and lasts 10 minutes. The stop note is on at ticks 2 and 3 and over from tick 4.
     * Meant to show that the mode does not come back when the stop note is over: the dinner note
     * was deleted while the stop note was on.
     */
    val stopNoteExpiresInsideSession: AimiReplayScenario = scenario(
        name = "stop note expires inside the session",
        zoneId = "Europe/Paris",
        tickCount = 7,
        glucoseAt = { minutes -> if (minutes <= 0) 125.0 else 125.0 + 1.4 * minutes },
        iobAtStart = 1.6,
        boluses = listOf(bolus(START_MS, -18, 1.8, BS.Type.SMB)),
        fullArguments = true,
        notes = listOf(note(minutes = -18, text = "dinner", durationMinutes = 120), note(minutes = 7, text = "stop", durationMinutes = 10)),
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

    // Every scenario below was added for step C2.c. Each one runs a part of the dose path where an
    // age is compared with a limit, and the age passes the limit between two ticks. Every stamp a
    // scenario sets itself is 2 to 3 minutes away from the 5 minute grid of the ticks, so that no
    // limit is decided by a millisecond.

    /** The context list as `ContextManager` stores it in the preferences, with one intent. */
    private fun contextStorage(type: String, startMinutes: Int, durationMinutes: Int, typeField: String): String =
        "[{\"id\":\"CTX_rig_1\",\"type\":\"$type\",\"start\":${START_MS + startMinutes * MINUTE_MS},\"duration\":${durationMinutes * MINUTE_MS}," +
            "\"intensity\":\"MEDIUM\",\"confidence\":1.0,$typeField}]"

    /**
     * A meal advisor estimate of 45 g, made 7 minutes before the first tick, with no explicit run.
     * Glucose is flat at 118 mg/dL for 10 minutes and then rises by 10 mg/dL per 5 minutes. The age
     * of the estimate is 7, 12, 17, ... 62 minutes: it passes 10, 20, 45 and 60 minutes. Meant to
     * reach the automatic run of the meal advisor while the estimate is at most 20 minutes old, and
     * the readers of a "recent estimate" after it.
     *
     * No bolus comes back in the rig, so the automatic run is not stopped by its own bolus.
     */
    val mealAdvisorAutoWindow: AimiReplayScenario = scenario(
        name = "meal advisor automatic window",
        zoneId = "Europe/Paris",
        tickCount = 12,
        glucoseAt = { minutes -> if (minutes <= 10) 118.0 else 118.0 + 2.0 * (minutes - 10) },
        iobAtStart = 0.4,
        boluses = emptyList(),
        fullArguments = true,
        preferences = {
            it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 45.0)
            it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS - 7 * MINUTE_MS).toDouble())
        },
    )

    /**
     * A meal advisor estimate of 60 g, made 3 minutes before the first tick, with the explicit run
     * asked for, and a 1 U bolus 32 minutes before the first tick. Glucose rises slowly from
     * 112 mg/dL. Meant to reach the explicit run on the first tick (a bolus in the last 45 minutes
     * does not stop it), then the automatic run that the same bolus stops while it is less than 45
     * minutes old (37 and 42 minutes on ticks 1 and 2), then the automatic run on tick 3 (bolus 47
     * minutes old, estimate 18 minutes old), and no run from tick 4 (estimate 23 minutes old).
     *
     * No bolus comes back in the rig: on a phone the bolus of the first tick would stop tick 3.
     */
    val mealAdvisorExplicitThenRefractory: AimiReplayScenario = scenario(
        name = "meal advisor explicit run then refractory",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = { minutes -> if (minutes <= 0) 112.0 else 112.0 + 0.8 * minutes },
        iobAtStart = 0.9,
        boluses = listOf(bolus(START_MS, -32, 1.0, BS.Type.NORMAL)),
        fullArguments = true,
        preferences = {
            it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 60.0)
            it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS - 3 * MINUTE_MS).toDouble())
            it.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
        },
    )

    /**
     * A meal advisor estimate of 45 g that is 12 minutes less than 24 hours old at the first tick,
     * with glucose flat at 110 mg/dL. The estimate is more than 24 hours old from tick 3 on. Meant
     * to reach the clearing of a stale estimate: the tick writes both preferences back to zero.
     */
    val mealAdvisorStaleEstimate: AimiReplayScenario = scenario(
        name = "meal advisor stale estimate",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { 110.0 },
        iobAtStart = 0.3,
        boluses = emptyList(),
        fullArguments = true,
        preferences = {
            it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 45.0)
            it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS - 24 * HOUR_MS + 12 * MINUTE_MS).toDouble())
        },
    )

    /**
     * The explicit run asked for with an estimate of 45 g that is 24 hours and 3 minutes old, while
     * glucose rises slowly from 112 mg/dL. Meant to reach both clears in one tick, and to pin their
     * order: the stale estimate first (carbs to 0, then time to 0), then the trigger (to false).
     * No bolus of the meal advisor comes: there is no estimate left to dose for.
     */
    val mealAdvisorTriggerWithStaleEstimate: AimiReplayScenario = scenario(
        name = "meal advisor trigger with a stale estimate",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { minutes -> if (minutes <= 0) 112.0 else 112.0 + 0.8 * minutes },
        iobAtStart = 0.9,
        boluses = emptyList(),
        fullArguments = true,
        preferences = {
            it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 45.0)
            it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS - 24 * HOUR_MS - 3 * MINUTE_MS).toDouble())
            it.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
        },
    )

    /**
     * Two commands of the meal advisor screen, each written while a tick runs, with no command and
     * no estimate before the first tick. The screen writes the carbs, then the time, then the trigger.
     *
     * - While tick 0 runs, the screen confirms 60 g (stamped 2 minutes after tick 0). Tick 0 must not
     *   see it: its result is the result of a tick with no command.
     * - Tick 1 gives the explicit bolus for 60 g. While it runs, the screen confirms 40 g (stamped 2
     *   minutes after tick 1). The Ack of tick 1 names the first command, so the shell must not
     *   clear the trigger of the second one.
     * - Tick 2 gives the explicit bolus for 40 g and its Ack clears the trigger. The ticks after it have no command.
     *
     * No bolus comes back in the rig, so the insulin on board does not hold the first bolus.
     */
    val mealAdvisorCommandsDuringTicks: AimiReplayScenario = scenario(
        name = "meal advisor commands written during ticks",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = { minutes -> if (minutes <= 0) 112.0 else 112.0 + 0.8 * minutes },
        iobAtStart = 0.9,
        boluses = emptyList(),
        fullArguments = true,
        screenWritesDuringTick = mapOf(
            0 to { preferences -> screenConfirmsEstimate(preferences, carbsG = 60.0, atMs = START_MS + 2 * MINUTE_MS) },
            1 to { preferences -> screenConfirmsEstimate(preferences, carbsG = 40.0, atMs = START_MS + 7 * MINUTE_MS) },
        ),
    )

    /**
     * The explicit run of the meal advisor on a tick whose SMB the shell holds: an estimate of 60 g
     * made 3 minutes before the first tick, with the explicit run asked for, and an SMB of 0.5 U in
     * the database 2 minutes before the first tick. The "Max SMB frequency" of the loop is 3 minutes.
     * Glucose rises slowly from 112 mg/dL. The SMB is above 0.3 U, so it counts as a recent bolus
     * for the automatic run of the advisor; a smaller one would not stop the automatic run.
     *
     * - Tick 0 is 2 minutes after the SMB: the tick gives the advisor bolus and uses up the command,
     *   and the shell holds the bolus. The command must stay stored.
     * - Tick 1 is 7 minutes after the SMB, outside the interval: the tick runs the command again and
     *   the bolus is given. The command is cleared.
     * - Ticks 2 and 3 have no command. The automatic run of the advisor is stopped by the SMB, which
     *   is less than 45 minutes old.
     *
     * Not in [all], see [AimiReplayScenario.loopSmbIntervalMinutes]. `AimiMealAdvisorLoopHoldTest` runs it.
     */
    val mealAdvisorRunHeldByLoopInterval: AimiReplayScenario = scenario(
        name = "meal advisor explicit run held inside the SMB interval of the loop",
        zoneId = "Europe/Paris",
        tickCount = 4,
        glucoseAt = { minutes -> if (minutes <= 0) 112.0 else 112.0 + 0.8 * minutes },
        iobAtStart = 0.9,
        boluses = listOf(bolus(START_MS, -2, 0.5, BS.Type.SMB)),
        fullArguments = true,
        preferences = {
            it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 60.0)
            it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS - 3 * MINUTE_MS).toDouble())
            it.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
        },
        loopSmbIntervalMinutes = 3,
    )

    /**
     * The fast rise of [undeclaredFastRise] with a small meal advisor estimate: while tick 4 runs,
     * the screen confirms 8 g (stamped 22 minutes after the first tick). The advisor bolus needs more
     * than 10 g, so no tick makes an advisor bolus. An SMB of 0.5 U is in the database 23 minutes
     * after the first tick, 2 minutes before tick 5.
     *
     * With the explicit run asked for, tick 5 uses up the command where it raises the SMB limits of
     * this one tick to 30 U, and the normal SMB logic gives the SMB of the tick.
     *
     * No bolus comes back in the rig: the insulin on board does not hold the SMB of 0.5 U.
     *
     * @param explicitRun false for the twin with no command: the screen writes the estimate only.
     * @param loopSmbIntervalMinutes 3 to make the shell hold the SMB of tick 5, null for no hold step.
     */
    private fun smallEstimateDuringFastRise(name: String, explicitRun: Boolean, loopSmbIntervalMinutes: Int?): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = fastRiseGlucose,
        iobAtStart = 0.2,
        boluses = listOf(bolus(START_MS, 23, 0.5, BS.Type.SMB)),
        fullArguments = true,
        screenWritesDuringTick = mapOf(
            4 to { preferences ->
                preferences.put(DoubleKey.OApsAIMILastEstimatedCarbs, 8.0)
                preferences.put(DoubleKey.OApsAIMILastEstimatedCarbTime, (START_MS + 22 * MINUTE_MS).toDouble())
                if (explicitRun) preferences.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
            },
        ),
        loopSmbIntervalMinutes = loopSmbIntervalMinutes,
    )

    /**
     * The explicit run of the meal advisor with an estimate too small for an advisor bolus, see
     * [smallEstimateDuringFastRise]. Meant to pin the tick that takes the command without an advisor
     * bolus: tick 5 raises the SMB limits and gives its SMB, the command is cleared, and tick 6 is a
     * tick with no command again.
     */
    val mealAdvisorLimitLift: AimiReplayScenario =
        smallEstimateDuringFastRise("meal advisor command with a small estimate", explicitRun = true, loopSmbIntervalMinutes = null)

    /**
     * [mealAdvisorLimitLift] with the hold step of the shell: the SMB of tick 5 is 2 minutes after
     * the SMB in the database, inside the "Max SMB frequency" of 3 minutes. The held SMB is not an
     * advisor bolus, so the command must be cleared on tick 5 all the same, and the raised limits
     * must not come back on a later tick.
     *
     * Not in [all], see [AimiReplayScenario.loopSmbIntervalMinutes]. `AimiMealAdvisorLoopHoldTest` runs it.
     */
    val mealAdvisorLimitLiftHeldByLoopInterval: AimiReplayScenario =
        smallEstimateDuringFastRise("meal advisor command with a small estimate, SMB held inside the SMB interval of the loop", explicitRun = true, loopSmbIntervalMinutes = 3)

    /** The twin of [mealAdvisorLimitLift] with no command. Not in [all]: `AimiMealAdvisorLoopHoldTest` runs it to compare the SMB of tick 5. */
    val smallEstimateWithoutCommand: AimiReplayScenario =
        smallEstimateDuringFastRise("small meal advisor estimate with no command", explicitRun = false, loopSmbIntervalMinutes = null)

    /**
     * The rise of [steadyRise] with a context intent "cardio activity" that started 38 minutes
     * before the first tick and lasts 60 minutes, so it ends 22 minutes after the first tick: active
     * on ticks 0 to 4, over from tick 5. Meant to reach the context module, and the tick that sees
     * the intent end and writes the context list back to the preferences.
     *
     * The LLM of the context module is a fake in the rig. This scenario does not call it.
     */
    val contextActivityEnds: AimiReplayScenario = scenario(
        name = "context activity ends",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(START_MS, -52, 0.8, BS.Type.SMB), bolus(START_MS, -22, 0.9, BS.Type.SMB)),
        fullArguments = true,
        preferences = {
            it.put(BooleanKey.OApsAIMIContextEnabled, true)
            it.put(StringKey.OApsAIMIContextStorage, contextStorage("Activity", startMinutes = -38, durationMinutes = 60, typeField = "\"activityType\":\"CARDIO\""))
        },
    )

    /**
     * The meal of [declaredMeal], entered 12 minutes before the first tick, with a context intent
     * "slow carb meal" that started 13 minutes before the first tick and has an absorption delay of
     * 30 minutes: the delay is not over on ticks 0 to 3 (13 to 28 minutes) and is over from tick 4
     * (33 minutes). Meant to reach the slow carb side of the context module and its SMB limit.
     *
     * The LLM of the context module is a fake in the rig. This scenario does not call it.
     */
    val contextSlowCarbPassesDelay: AimiReplayScenario = scenario(
        name = "context slow carb meal passes its delay",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = declaredMealGlucose,
        iobAtStart = 2.8,
        boluses = listOf(bolus(START_MS, -12, 3.0, BS.Type.NORMAL)),
        fullArguments = true,
        mealAt = { minutes ->
            MealData(carbs = 50.0, mealCOB = 46.0 - 0.4 * minutes, lastBolusTime = START_MS - 12 * MINUTE_MS, lastCarbTime = START_MS - 12 * MINUTE_MS)
        },
        preferences = {
            it.put(BooleanKey.OApsAIMIContextEnabled, true)
            it.put(StringKey.OApsAIMIContextStorage, contextStorage("SlowCarbMeal", startMinutes = -13, durationMinutes = 180, typeField = "\"absorptionDelay\":30"))
        },
    )

    private val t3cRiseGlucose: (Int) -> Double = { minutes -> if (minutes <= 0) 148.0 else 148.0 + 1.3 * minutes }

    /**
     * The T3C brittle mode on its legacy way (the recursive belief authority is off): a rise from
     * 148 to 206 mg/dL with two small boluses 7 and 2 minutes before the first tick. Meant to reach
     * the bypass that ends the tick with a basal only, its count of the boluses of the last 20
     * minutes (two on ticks 1 and 2, one on tick 3, none from tick 4), and the hyper floor once
     * glucose has been at 160 mg/dL or more for 20 minutes.
     *
     * The first tick counts no bolus: the bolus cache of a new engine is still empty then.
     */
    val t3cLegacyRiseToHyperFloor: AimiReplayScenario = scenario(
        name = "T3C legacy way, rise to the hyper floor",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = t3cRiseGlucose,
        iobAtStart = 0.6,
        boluses = listOf(bolus(START_MS, -7, 0.3, BS.Type.SMB), bolus(START_MS, -2, 0.3, BS.Type.SMB)),
        fullArguments = true,
        preferences = {
            it.put(BooleanKey.OApsAIMIT3cBrittleMode, true)
            it.put(BooleanKey.OApsAIMIRecursiveBeliefAuthority, false)
        },
    )

    /**
     * The start of [t3cLegacyRiseToHyperFloor] with the basal authority of Autodrive off. Meant to
     * reach the shadow tick of Autodrive that the legacy way of T3C then runs.
     */
    val t3cLegacyShadowAutodrive: AimiReplayScenario = scenario(
        name = "T3C legacy way, Autodrive in shadow",
        zoneId = "Europe/Paris",
        tickCount = 6,
        glucoseAt = t3cRiseGlucose,
        iobAtStart = 0.6,
        boluses = listOf(bolus(START_MS, -7, 0.3, BS.Type.SMB), bolus(START_MS, -2, 0.3, BS.Type.SMB)),
        fullArguments = true,
        preferences = {
            it.put(BooleanKey.OApsAIMIT3cBrittleMode, true)
            it.put(BooleanKey.OApsAIMIRecursiveBeliefAuthority, false)
            it.put(BooleanKey.OApsAIMIT3cAutodriveBasalAuthority, false)
        },
    )

    /**
     * The rise of [steadyRise] with endometriosis on and a pain flare that started 22 minutes less
     * than 4 hours before the first tick. The flare lasts 4 hours: active on ticks 0 to 4, over from
     * tick 5. Meant to reach the flare factors and their end.
     */
    val endoPainFlareEnds: AimiReplayScenario = scenario(
        name = "endometriosis pain flare ends",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(START_MS, -52, 0.8, BS.Type.SMB), bolus(START_MS, -22, 0.9, BS.Type.SMB)),
        fullArguments = true,
        preferences = {
            it.put(BooleanKey.AimiEndometriosisEnable, true)
            it.put(BooleanKey.AimiEndometriosisPainFlare, true)
            it.put(IntKey.AimiEndometriosisFlareDuration, 4)
            it.put(AimiLongKey.EndometriosisFlareStartedAt, START_MS - 4 * HOUR_MS + 22 * MINUTE_MS)
        },
    )

    /**
     * The rise of [steadyRise] where the IOB array holds the time of the last bolus, 22 minutes
     * before the first tick, as it does on a phone after any bolus. Every other scenario leaves this
     * time at zero. Meant to reach the readers of "minutes since the last bolus".
     */
    val iobWithLastBolusTime: AimiReplayScenario = scenario(
        name = "IOB with a last bolus time",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(START_MS, -52, 0.8, BS.Type.SMB), bolus(START_MS, -22, 0.9, BS.Type.SMB)),
        fullArguments = true,
        iobLastBolusTimeMs = START_MS - 22 * MINUTE_MS,
    )

    /**
     * The session of the cycle and pregnancy scenarios: the rise of [steadyRise] with both boluses
     * 2 minutes off the 5 minute grid of the ticks.
     */
    private fun riseSession(
        name: String,
        startMs: Long = START_MS,
        unwritableFiles: Set<String> = emptySet(),
        restartBeforeTicks: Set<Int> = emptySet(),
        preferences: (Preferences) -> Unit = {},
    ): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(startMs, -52, 0.8, BS.Type.SMB), bolus(startMs, -22, 0.9, BS.Type.SMB)),
        fullArguments = true,
        startMs = startMs,
        preferences = preferences,
        unwritableFiles = unwritableFiles,
        restartBeforeTicks = restartBeforeTicks,
    )

    /**
     * The twin of the cycle and pregnancy scenarios of the morning: the same session with both
     * features off. Not in [all]: `AimiScenarioCoverageTest` runs it to show what the features change.
     */
    val riseWithoutCycleOrPregnancy: AimiReplayScenario = riseSession(name = "twin: rise without cycle or pregnancy")

    /** The cycle module on, in the tracking mode for a person with no bleeding (`NO_MENSES_LARC`), applied. */
    private val cycleWithNoBleeding: (Preferences) -> Unit = {
        it.put(BooleanKey.OApsAIMIwcycle, true)
        it.put(StringKey.OApsAIMIWCycleTrackingMode, "NO_MENSES_LARC")
        it.put(BooleanKey.OApsAIMIWCycleShadow, false)
        it.put(BooleanKey.OApsAIMIWCycleRequireConfirm, false)
    }

    /**
     * The cycle module on, in the tracking mode for a person with no bleeding (`NO_MENSES_LARC`).
     * The phase is then LUTEAL on every day, so the result does not depend on the date. Meant to
     * reach the cycle multipliers of the dose path.
     */
    val cycleNoBleedMode: AimiReplayScenario = riseSession(name = "cycle, mode with no bleeding", preferences = cycleWithNoBleeding)

    /**
     * The session of [cycleNoBleedMode], and the app is started again between tick 3 and tick 4. The
     * cycle learner has learned in ticks 0 to 3, so its state file holds values that are not the
     * start values. Meant to pin what the cycle learner does after a restart: the first tick after it
     * loads the state the tick before left in the file. [cycleNoBleedMode] is the twin with no restart.
     */
    val restartWithLearnedCycleState: AimiReplayScenario =
        riseSession(name = "restart with a learned cycle state", restartBeforeTicks = setOf(4), preferences = cycleWithNoBleeding)

    private fun quietFall(name: String, restartBeforeTicks: Set<Int>): AimiReplayScenario = scenario(
        name = name,
        zoneId = "Europe/Paris",
        tickCount = 11,
        glucoseAt = { minutes -> if (minutes <= 0) 190.0 else 190.0 - 0.7 * minutes },
        iobAtStart = 3.0,
        boluses = emptyList(),
        fullArguments = true,
        microBolusAllowed = false,
        restartBeforeTicks = restartBeforeTicks,
        profileStaticIsfMgdl = 45.0,
    )

    /**
     * A slow fall from 190 mg/dL with 3 U of insulin on board, no carbs, no bolus in the database and
     * no SMB (micro boluses are not allowed), for 50 minutes. The shell notes the ISF of the profile
     * before each tick: without it the estimator takes no sample. Meant to reach a fold of
     * `SensitivityRatioEstimator`: tick 8 closes a window of 40 minutes in which only insulin can
     * explain the fall, and the estimator saves its state.
     */
    val quietFallFoldsSensitivityRatio: AimiReplayScenario = quietFall("quiet fall that folds the sensitivity ratio", restartBeforeTicks = emptySet())

    /**
     * The session of [quietFallFoldsSensitivityRatio], and the app is started again between tick 8
     * and tick 9, right after the fold. Not in [all]: `AimiLearnerStateRestartTest` runs it to show
     * that the estimator loads its saved state after a restart.
     */
    val restartAfterSensitivityRatioFold: AimiReplayScenario = quietFall("restart after a fold of the sensitivity ratio", restartBeforeTicks = setOf(9))

    /**
     * The pregnancy switch on with no due date. No factor of the week of pregnancy is applied, so
     * the result does not depend on the date. Meant to reach what the switch alone changes.
     */
    val pregnancySwitchNoDueDate: AimiReplayScenario = riseSession(
        name = "pregnancy switch with no due date",
        preferences = {
            it.put(BooleanKey.OApsAIMIpregnancy, true)
            it.put(AimiStringKey.PregnancyDueDateString, "")
        },
    )

    /**
     * The pregnancy switch on with the due date 14 days before the day of the session (2026-03-10).
     * That is 42 weeks, the upper limit, and the last day the mode is still applied: one day later it
     * stops by itself. Meant to reach the profile factors of the pregnancy at their highest.
     */
    val pregnancyAtTermClamp: AimiReplayScenario = riseSession(
        name = "pregnancy at the upper limit of the weeks",
        preferences = {
            it.put(BooleanKey.OApsAIMIpregnancy, true)
            it.put(AimiStringKey.PregnancyDueDateString, "2026-02-24")
        },
    )

    /**
     * 2026-03-10 22:42 UTC: 23:42 in Paris. With one tick every 5 minutes, tick 3 is at 23:57 and
     * tick 4 at 00:02 of 2026-03-11, so the local date changes between two ticks and on none.
     */
    private const val BEFORE_MIDNIGHT_START_MS = START_MS + 13 * HOUR_MS + 42 * MINUTE_MS

    /**
     * The twin of the two scenarios that cross midnight: the same session with both features off.
     * Not in [all], as [riseWithoutCycleOrPregnancy].
     */
    val riseAcrossMidnightWithoutCycleOrPregnancy: AimiReplayScenario =
        riseSession(name = "twin: rise across midnight without cycle or pregnancy", startMs = BEFORE_MIDNIGHT_START_MS)

    /**
     * The cycle module on with a cycle of 28 days that starts on day 11 of the month (a made-up
     * day). The session crosses local midnight from 2026-03-10 to 2026-03-11: ticks 0 to 3 are on
     * the last day of a cycle (day 28, LUTEAL), ticks 4 to 7 on the first day of the next one
     * (day 1, MENSTRUATION). Meant to reach the date of the tick in the cycle module.
     */
    val cycleDayChangesAtMidnight: AimiReplayScenario = riseSession(
        name = "cycle day changes at midnight",
        startMs = BEFORE_MIDNIGHT_START_MS,
        preferences = {
            it.put(BooleanKey.OApsAIMIwcycle, true)
            it.put(StringKey.OApsAIMIWCycleTrackingMode, "FIXED_28")
            it.put(DoubleKey.OApsAIMIwcycledateday, 11.0)
            it.put(BooleanKey.OApsAIMIWCycleShadow, false)
            it.put(BooleanKey.OApsAIMIWCycleRequireConfirm, false)
        },
    )

    /**
     * The pregnancy switch on with a due date of 2026-10-21 (a made-up date). The session crosses
     * local midnight from 2026-03-10 to 2026-03-11: ticks 0 to 3 are 55 days into the pregnancy
     * (week 7, factor 0.95), ticks 4 to 7 are 56 days into it (week 8.0, factor 0.85). Meant to
     * reach the date of the tick in the pregnancy module.
     */
    val pregnancyWeek8AtMidnight: AimiReplayScenario = riseSession(
        name = "pregnancy reaches week 8 at midnight",
        startMs = BEFORE_MIDNIGHT_START_MS,
        preferences = {
            it.put(BooleanKey.OApsAIMIpregnancy, true)
            it.put(AimiStringKey.PregnancyDueDateString, "2026-10-21")
        },
    )

    /** The cycle module on with a cycle of 28 days that starts on day 23 of the month (a made-up day), applied. */
    private val cycleFromDay23: (Preferences) -> Unit = {
        it.put(BooleanKey.OApsAIMIwcycle, true)
        it.put(StringKey.OApsAIMIWCycleTrackingMode, "FIXED_28")
        it.put(DoubleKey.OApsAIMIwcycledateday, 23.0)
        it.put(BooleanKey.OApsAIMIWCycleShadow, false)
        it.put(BooleanKey.OApsAIMIWCycleRequireConfirm, false)
    }

    /**
     * The cycle goes from ovulation to the luteal phase. The session crosses local midnight from
     * 2026-03-10 to 2026-03-11, with the cycle of [cycleFromDay23]: ticks 0 to 3 are on day 16
     * (OVULATION, the last day of that phase), ticks 4 to 7 on day 17 (LUTEAL). Meant to reach: the
     * neutral basal, SMB and carb ratio multipliers of ovulation with the ISF of the phase alone, and
     * then the multipliers and the lower ISF of the luteal phase.
     */
    val cycleOvulationToLutealAtMidnight: AimiReplayScenario = riseSession(
        name = "cycle, ovulation to luteal at midnight",
        startMs = BEFORE_MIDNIGHT_START_MS,
        preferences = cycleFromDay23,
    )

    /**
     * The same session as [cycleOvulationToLutealAtMidnight] with a cycle log that cannot be written.
     * The tick gives the row of the log back as a record and never learns that the shell could not
     * write it. `AimiScenarioCoverageTest` uses the session to show that the result of every tick is
     * the same as with a log that works, and that the shell counts the failed writes in the report
     * journal.
     */
    val cycleLogCannotBeWritten: AimiReplayScenario = riseSession(
        name = "twin: cycle, ovulation to luteal with a cycle log that cannot be written",
        startMs = BEFORE_MIDNIGHT_START_MS,
        unwritableFiles = setOf(CYCLE_LOG_FILE),
        preferences = cycleFromDay23,
    )

    // Every scenario below was added for step C2.d. The glucose status of each tick is not written
    // by hand: the rig makes it from the bucketed table with the real glucose calculator, as the
    // shell does (`statusFromTable`). So the quadratic fit, the stable band and the deltas of the
    // calculator reach the tick. Every reading is stamped 2 minutes and 20 seconds before a point of
    // the 5 minute grid of the ticks.

    /** A fixed pattern of at most 5 mg/dL up or down, one value per 5 minutes. No random source. */
    private val noisePattern = listOf(5.0, -5.0, 3.0, -4.0, 5.0, -2.0, -5.0, 4.0, -3.0, 5.0, -5.0, 2.0)

    /**
     * A slow rise of 0.2 mg/dL per minute around 135 mg/dL with [noisePattern] on top. Meant to
     * reach the fit on a noisy trace: a low R², and an acceleration that changes its sign from tick
     * to tick.
     */
    val tableNoisyTrace: AimiReplayScenario = tableScenario(
        name = "table status, noisy trace",
        tickMinutes = (0..35 step 5).toList(),
        glucoseAt = { minutes -> 135.0 + 0.2 * minutes + noisePattern[Math.floorMod(minutes / 5, noisePattern.size)] },
        iobAtStart = 0.8,
    )

    /**
     * The start of a rise: glucose bends down a little from 98 to 100 mg/dL in the 50 minutes before
     * the first tick, then rises faster at every reading (100 + 0.05 k³ mg/dL at the reading number
     * k). Meant to reach the tick with an acceleration that starts below 0 and passes 0.2, 0.4 and
     * 1.0 mg/dL per 5 minutes squared.
     */
    val tableRiseOnset: AimiReplayScenario = tableScenario(
        name = "table status, rise onset",
        tickMinutes = (0..45 step 5).toList(),
        glucoseAt = { minutes ->
            val k = minutes / 5.0
            when {
                k <= -10.0 -> 98.0
                k <= 0.0   -> 100.0 - 0.02 * k * k
                else       -> 100.0 + 0.05 * k * k * k
            }
        },
        iobAtStart = 0.2,
    )

    /**
     * A rise that slows down, a peak near 190 mg/dL about 34 minutes after the first tick, and the
     * fall after it. Meant to reach the tick with an acceleration that changes from above 0 to
     * below 0 before the peak, and a delta that changes its sign at the peak.
     */
    val tablePeakTurnAround: AimiReplayScenario = tableScenario(
        name = "table status, peak turn-around",
        tickMinutes = (0..55 step 5).toList(),
        glucoseAt = { minutes -> if (minutes <= -14) 110.0 else 150.0 + 40.0 * sin((minutes - 10) / 15.0) },
        iobAtStart = 1.5,
    )

    /**
     * A sensor gap: no reading for 35 minutes, from the reading after the second tick. A phone does
     * not run the loop without a fresh reading, so there is no tick in the gap. When the readings
     * come back the table holds 6 filled rows for the gap. Meant to reach the ticks after a gap: no
     * fit until 4 readings in a row are back (ticks 2 to 4), then a fit again (from tick 5).
     */
    val tableSensorGap: AimiReplayScenario = tableScenario(
        name = "table status, sensor gap of 35 minutes",
        tickMinutes = listOf(0, 5, 40, 45, 50, 55, 60, 65),
        glucoseAt = { minutes -> if (minutes < 40) 120.0 + 0.4 * minutes else 136.0 + 0.4 * (minutes - 40) + 0.02 * (minutes - 40) * (minutes - 40) },
        iobAtStart = 0.7,
        isMissing = { minutes -> minutes in 10..35 },
    )

    /**
     * A compression low: glucose near 112 mg/dL, four readings that drop to 74 mg/dL and come back,
     * as when a person lies on the sensor. Meant to reach the tick with the strong negative and then
     * the strong positive acceleration of such a false low.
     *
     * TPO starts a post-hypo session here, see [tpoStartsWithoutLlm].
     */
    val tableCompressionLow: AimiReplayScenario = tableScenario(
        name = "table status, compression low",
        tickMinutes = (0..45 step 5).toList(),
        glucoseAt = { minutes ->
            when (minutes) {
                10   -> 96.0
                15   -> 78.0
                20   -> 74.0
                25   -> 92.0
                30   -> 108.0
                else -> if (minutes < 0) 112.0 else 112.0 + 0.02 * minutes
            }
        },
        iobAtStart = 0.6,
        preferences = tpoStartsWithoutLlm,
    )

    /**
     * A new sensor: the first reading comes just before the first tick, so the table has 1 row on
     * tick 0, 2 on tick 1 and so on. Meant to reach the tick with fewer than 4 rows (no fit, ticks 0
     * to 2) and the first fits after that.
     */
    val tableNewSensor: AimiReplayScenario = tableScenario(
        name = "table status, new sensor with few rows",
        tickMinutes = (0..35 step 5).toList(),
        glucoseAt = { minutes -> 125.0 + 0.6 * minutes + 0.01 * minutes * minutes },
        iobAtStart = 0.5,
        historyMinutes = 0,
    )

    /** The readings of [tableLowReadings] from the first tick on, one per 5 minutes. */
    private val lowReadings = listOf(62.0, 52.0, 44.0, 39.0, 38.0, 39.0, 46.0, 56.0, 66.0, 74.0)

    /**
     * A fall to the floor of the sensor: three readings of 39 mg/dL or below on ticks 3 to 5, then a
     * rise. Meant to reach the tick with a newest row at the floor, and with rows the fit leaves out.
     *
     * TPO starts a post-hypo session here, see [tpoStartsWithoutLlm].
     */
    val tableLowReadings: AimiReplayScenario = tableScenario(
        name = "table status, values of 39 or below",
        tickMinutes = (0..45 step 5).toList(),
        glucoseAt = { minutes -> if (minutes < 0) minOf(110.0, 62.0 - 1.6 * minutes) else lowReadings[minutes / 5] },
        iobAtStart = 1.0,
        preferences = tpoStartsWithoutLlm,
    )

    /**
     * A sensor with one reading per minute and a loop run per minute, 12 ticks, on a rise that gets
     * faster. The table is written by hand in the form the bucketing gives for such a sensor: one
     * row per 5 minutes, each of them a reading. So the newest row is up to 4 minutes older than the
     * newest reading, and 5 ticks in a row see the same table. It was written to reach the tick with
     * the same table and an acceleration filter that moved since the tick before. The filter keeps no
     * state between calls any more, so those 5 ticks now get the same status.
     *
     * The real bucketing code is in another module and does not run here.
     */
    val tableOneMinuteSource: AimiReplayScenario = tableScenario(
        name = "table status, one reading per minute",
        tickMinutes = (0..11).toList(),
        glucoseAt = { minutes -> if (minutes <= 0) maxOf(100.0, 140.0 + 1.2 * minutes) else 140.0 + 1.2 * minutes + 0.03 * minutes * minutes },
        iobAtStart = 0.4,
        readingStepMinutes = 1,
    )

    /**
     * A manual Boost runs out. A person started it 38 minutes before the first tick, on the glucose
     * of [highPlateau]. A Boost lasts 60 minutes, so it ends 22 minutes after the first tick, between
     * ticks 4 and 5. Meant to reach: the target of 80 mg/dL while the Boost runs, then the tick that
     * sees its end and gives the three raised ceilings back to the preferences.
     */
    val tpoManualBoostRunsOut: AimiReplayScenario = scenario(
        name = "TPO, manual Boost runs out",
        zoneId = "Europe/Paris",
        tickCount = 10,
        glucoseAt = highPlateauGlucose,
        iobAtStart = 3.5,
        boluses = listOf(bolus(START_MS, -62, 2.0, BS.Type.SMB), bolus(START_MS, -32, 1.5, BS.Type.SMB)),
        fullArguments = true,
        seed = AimiReplayScenarioSeed(timeMs = BOOST_START_MS) { target ->
            val boost = target.tpo.startManualBoost(BOOST_START_MS) { TpoBoostPlan.build(target.preferences, hardMaxBasal = ADULT_HARD_MAX_BASAL) }
            checkNotNull(boost) { "the manual Boost of the scenario did not start" }
        },
    )

    /**
     * TPO starts a post-hypo session and the session runs out, on the glucose of [lowThenRebound].
     * The ticks are the same as there, but the last one: it is 57 minutes after the first tick, not
     * 55. A session lasts 45 minutes, so the session that starts on tick 2 (10 minutes) is over
     * 2 minutes before the last tick. Meant to reach: the tick that starts the session and writes the
     * lower ceilings, and the tick that sees its end and writes the values of the person back.
     */
    val tpoPostHypoSessionStarts: AimiReplayScenario = scenario(
        name = "TPO, post-hypo session starts and runs out",
        zoneId = "Europe/Paris",
        tickCount = 12,
        glucoseAt = lowThenReboundGlucose,
        iobAtStart = 0.8,
        boluses = listOf(bolus(START_MS, -70, 1.2, BS.Type.SMB)),
        fullArguments = true,
        tickMinutes = (0..50 step 5).toList() + 57,
        preferences = tpoStartsWithoutLlm,
    )

    /** The same session as [tpoPostHypoSessionStarts] with TPO switched off. Not in [all]: `AimiScenarioCoverageTest` uses it to show what TPO does. */
    val postHypoWithoutTpo: AimiReplayScenario = scenario(
        name = "twin: low then rebound with TPO off",
        zoneId = "Europe/Paris",
        tickCount = 12,
        glucoseAt = lowThenReboundGlucose,
        iobAtStart = 0.8,
        boluses = listOf(bolus(START_MS, -70, 1.2, BS.Type.SMB)),
        fullArguments = true,
        tickMinutes = (0..50 step 5).toList() + 57,
        preferences = { it.put(BooleanKey.OApsAIMITpoEnabled, false) },
    )

    /** The scenarios whose glucose status the rig makes from the table. */
    /**
     * The cycle module on with a cycle of 28 days that starts on day 11 of the month (a made-up
     * day) and an average length of 24 days. The session is on 2026-03-10, day 28 of the cycle,
     * which is later than the average length. Meant to reach the "late day of the cycle"
     * notification, which is given one time per day of the cycle.
     */
    val cycleDayIsLate: AimiReplayScenario = riseSession(
        name = "cycle day is later than the average length",
        preferences = {
            it.put(BooleanKey.OApsAIMIwcycle, true)
            it.put(StringKey.OApsAIMIWCycleTrackingMode, "FIXED_28")
            it.put(DoubleKey.OApsAIMIwcycledateday, 11.0)
            it.put(IntKey.OApsAIMIWCycleAvgLength, 24)
            it.put(BooleanKey.OApsAIMIWCycleShadow, false)
            it.put(BooleanKey.OApsAIMIWCycleRequireConfirm, false)
        },
    )

    /**
     * The rise of [steadyRise] with boluses 3 minutes off the grid, in which the shell cannot
     * prepare the physiology input of ticks 1 to 6. Each of these ticks ends in the safe hold.
     * Meant to reach the safe hold notifications: the notice at the third hold in a row (tick 3),
     * the alarm at the sixth (tick 6), and both taken away by the first normal tick (tick 7).
     *
     * Not in [all]: the result of a safe hold holds the stack of the error, with the line numbers
     * of the source files, so a lock on its texts would break with every edit of these files.
     * `AimiFailedInputSafeHoldTest` runs it.
     */
    val safeHoldsThenNormalTick: AimiReplayScenario = scenario(
        name = "six safe holds, then a normal tick",
        zoneId = "Europe/Paris",
        tickCount = 8,
        glucoseAt = steadyRiseGlucose,
        iobAtStart = 1.4,
        boluses = listOf(bolus(START_MS, -53, 0.8, BS.Type.SMB), bolus(START_MS, -23, 0.9, BS.Type.SMB)),
        fullArguments = true,
        failedInputTicks = (1..6).toSet(),
    )

    /**
     * [tableNoisyTrace] with a UAM confidence of 0.0, the value every scenario had until 2026-12-09,
     * when the rig gave the tick no confidence. Of the 60 scenarios of that day, this is the one
     * whose dose moves between 0.0 and the default of the setting: at 0.0 Autodrive does not take
     * the first tick and the tick gives no temp basal, at 0.5 Autodrive asks for a temp basal of
     * about 3 U/h. The twin keeps the old value in the dose lock, next to the new one.
     */
    val tableNoisyTraceUamConfidenceZero: AimiReplayScenario =
        tableNoisyTrace.withUamConfidence(name = "twin: table status, noisy trace with a UAM confidence of 0.0", uamConfidence = 0.0)

    /** [tableNoisyTrace] with the highest UAM confidence the setting `DoubleKey.AimiUamConfidence` takes. */
    val tableNoisyTraceUamConfidenceMax: AimiReplayScenario = tableNoisyTrace.withUamConfidence(
        name = "twin: table status, noisy trace with the highest UAM confidence",
        uamConfidence = DoubleKey.AimiUamConfidence.max,
    )

    val withStatusFromTable: List<AimiReplayScenario> = listOf(
        tableNoisyTrace,
        tableRiseOnset,
        tablePeakTurnAround,
        tableSensorGap,
        tableCompressionLow,
        tableNewSensor,
        tableLowReadings,
        tableOneMinuteSource,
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
        stopNoteKeepsCannulaChange,
        stopNoteExpiresInsideSession,
        walkWithRaisedHeartRate,
        smallChild,
        largeAdult,
        mealAdvisorAutoWindow,
        mealAdvisorExplicitThenRefractory,
        mealAdvisorStaleEstimate,
        mealAdvisorTriggerWithStaleEstimate,
        mealAdvisorCommandsDuringTicks,
        contextActivityEnds,
        contextSlowCarbPassesDelay,
        t3cLegacyRiseToHyperFloor,
        t3cLegacyShadowAutodrive,
        endoPainFlareEnds,
        iobWithLastBolusTime,
        cycleNoBleedMode,
        pregnancySwitchNoDueDate,
        pregnancyAtTermClamp,
        cycleDayChangesAtMidnight,
        pregnancyWeek8AtMidnight,
        cycleOvulationToLutealAtMidnight,
        cycleLogCannotBeWritten,
        tpoManualBoostRunsOut,
        tpoPostHypoSessionStarts,
        cycleDayIsLate,
    ) + withStatusFromTable + listOf(
        restartInsidePrebolusWindow,
        noRestartInsidePrebolusWindow,
        restartWithPrebolusNotDelivered,
        restartAfterSecondPrebolus,
        noRestartAfterSecondPrebolus,
        restartWithSecondPrebolusNotDelivered,
        mealAdvisorLimitLift,
        restartAfterLowChangedBasalLearner,
        restartWithLearnedCycleState,
        quietFallFoldsSensitivityRatio,
        tableNoisyTraceUamConfidenceZero,
        tableNoisyTraceUamConfidenceMax,
    )

    /** The start of the name of a scenario of [withoutUamModel]; the name of its scenario of [all] follows. */
    const val NO_UAM_MODEL_TWIN = "twin, no UAM model: "

    /**
     * Every scenario of [all] again, on a phone with no UAM model (`AimiReplayScenario.uamModel` false):
     * the model file is missing, the tick gets no model and its model SMB is 0. Until 2026-12-09 every
     * scenario ran this way, because the rig passed no model. A phone has the shipped model, so the
     * scenarios of [all] run it now, and these twins keep what was locked before: the path with no
     * model is still in the code.
     */
    val withoutUamModel: List<AimiReplayScenario> = all.map { it.withoutUamModel(NO_UAM_MODEL_TWIN + it.name) }

    /** [all], then [withoutUamModel]: what the dose lock and the replay gate run. */
    val allWithNoModelTwins: List<AimiReplayScenario> = all + withoutUamModel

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
     * @param iobLastBolusTimeMs the time of the last bolus that every point of the IOB array holds,
     * or zero for none.
     * @param tickMinutes the time of each tick in minutes from the first tick, or null for one tick
     * every 5 minutes. With it, [tickCount] is not used.
     * @param seed see [AimiReplayScenario.seed].
     * @param unwritableFiles see [AimiReplayScenario.unwritableFiles].
     * @param failedInputTicks see [AimiReplayScenario.failedInputTicks].
     * @param restartBeforeTicks see [AimiReplayScenario.restartBeforeTicks].
     * @param iobAtTick the insulin on board at a tick, by its number, or null for [iobAtStart] going
     * down by about 4 % per 5 minutes.
     * @param screenWritesDuringTick see [AimiReplayScenario.screenWritesDuringTick].
     * @param loopSmbIntervalMinutes see [AimiReplayScenario.loopSmbIntervalMinutes].
     * @param profileStaticIsfMgdl see [AimiReplayScenario.profileStaticIsfMgdl].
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
        iobLastBolusTimeMs: Long = 0L,
        tickMinutes: List<Int>? = null,
        preferences: (Preferences) -> Unit = {},
        seed: AimiReplayScenarioSeed? = null,
        unwritableFiles: Set<String> = emptySet(),
        failedInputTicks: Set<Int> = emptySet(),
        restartBeforeTicks: Set<Int> = emptySet(),
        iobAtTick: ((index: Int) -> Double)? = null,
        screenWritesDuringTick: Map<Int, (Preferences) -> Unit> = emptyMap(),
        loopSmbIntervalMinutes: Int? = null,
        profileStaticIsfMgdl: Double? = null,
    ): AimiReplayScenario {
        val minutesOfTicks = tickMinutes ?: (0 until tickCount).map { it * 5 }
        val lastMinute = minutesOfTicks.last()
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
        val ticks = minutesOfTicks.mapIndexed { index, minutes ->
            val now = startMs + minutes * MINUTE_MS
            val bg = glucoseAt(minutes)
            val delta = bg - glucoseAt(minutes - 5)
            val shortAvgDelta = (bg - glucoseAt(minutes - 15)) / 3.0
            val longAvgDelta = (bg - glucoseAt(minutes - 40)) / 8.0
            // Insulin on board goes down by about 4 % per 5 minutes.
            val iobNow = iobAtTick?.invoke(index) ?: (iobAtStart * exp(-0.04 * index))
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
                iobArray = iobCurve(now, iobNow, iobLastBolusTimeMs),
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
            statusFromTable = false,
            bucketedRows = null,
            seed = seed,
            unwritableFiles = unwritableFiles,
            failedInputTicks = failedInputTicks,
            restartBeforeTicks = restartBeforeTicks,
            screenWritesDuringTick = screenWritesDuringTick,
            loopSmbIntervalMinutes = loopSmbIntervalMinutes,
            profileStaticIsfMgdl = profileStaticIsfMgdl,
        )
    }

    /**
     * A scenario whose glucose status comes from the bucketed table (`statusFromTable`), with no
     * bolus, no carbs and the adult profile.
     *
     * There is one reading slot every [readingStepMinutes] minutes, from [historyMinutes] before the
     * first tick on. The reading of the slot at `minutes` is stamped [READING_LEAD_MS] before that
     * time. The table holds one row for each slot on the 5 minute grid.
     *
     * @param glucoseAt glucose in mg/dL of the slot at a number of minutes from the first tick.
     * @param isMissing true for a slot with no reading. The table then holds a filled row there, with
     * the value of [glucoseAt] rounded to a whole number, as the bucketing writes it. The trace
     * should be a straight line over the gap.
     */
    private fun tableScenario(
        name: String,
        tickMinutes: List<Int>,
        glucoseAt: (minutes: Int) -> Double,
        iobAtStart: Double,
        historyMinutes: Int = HISTORY_HOURS * 60,
        readingStepMinutes: Int = 5,
        isMissing: (minutes: Int) -> Boolean = { false },
        preferences: (Preferences) -> Unit = {},
    ): AimiReplayScenario {
        val base = scenario(
            name = name,
            zoneId = "Europe/Paris",
            tickCount = tickMinutes.size,
            glucoseAt = glucoseAt,
            iobAtStart = iobAtStart,
            boluses = emptyList(),
            fullArguments = true,
            tickMinutes = tickMinutes,
            preferences = preferences,
        )
        val slots = (-historyMinutes..tickMinutes.last() + 2 step readingStepMinutes).toList()
        fun timeOf(minutes: Int): Long = START_MS + minutes * MINUTE_MS - READING_LEAD_MS
        val readings = slots.filterNot(isMissing).map { minutes ->
            GV(
                timestamp = timeOf(minutes),
                utcOffset = 0L,
                raw = glucoseAt(minutes),
                value = glucoseAt(minutes),
                trendArrow = TrendArrow.FLAT,
                noise = null,
                sourceSensor = SourceSensor.UNKNOWN,
            )
        }
        val rows = slots.filter { it % 5 == 0 }.map { minutes ->
            val filled = isMissing(minutes)
            InMemoryGlucoseValue(
                timestamp = timeOf(minutes),
                value = if (filled) glucoseAt(minutes).roundToLong().toDouble() else glucoseAt(minutes),
                trendArrow = TrendArrow.FLAT,
                filledGap = filled,
                sourceSensor = SourceSensor.UNKNOWN,
            )
        }
        return AimiReplayScenario(
            name = base.name,
            zoneId = base.zoneId,
            ticks = base.ticks,
            glucose = readings,
            boluses = base.boluses,
            therapyEvents = base.therapyEvents,
            dailyDoseU = base.dailyDoseU,
            steps = base.steps,
            heartRates = base.heartRates,
            healthAt = base.healthAt,
            preferences = base.preferences,
            statusFromTable = true,
            bucketedRows = rows,
        )
    }

    /**
     * The IOB array the plugin gives to the tick: 48 points, 5 minutes apart, from now on. Each
     * point also holds the IOB there would be with a zero temp from now.
     */
    private fun iobCurve(nowMs: Long, iobNow: Double, lastBolusTimeMs: Long): Array<IobTotal> =
        Array(48) { step ->
            val decay = exp(-0.04 * step)
            val iob = iobNow * decay
            IobTotal(
                time = nowMs + step * FIVE_MINUTES_MS,
                iob = iob,
                activity = iob * 0.008,
                basaliob = iob * 0.2,
                lastBolusTime = lastBolusTimeMs,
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
