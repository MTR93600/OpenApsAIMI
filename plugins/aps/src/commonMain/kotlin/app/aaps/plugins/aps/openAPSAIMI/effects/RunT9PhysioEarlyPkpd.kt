package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt3
import app.aaps.plugins.aps.openAPSAIMI.inflammatory.InflammationAdjuster
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdRuntime
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkpdTickTelemetry

/** `activePlugin.activeBgSource` class name. Throws on failure; the caller logs and treats it as not G6. */
internal fun interface AimiT9G6Source {
    fun isDexcomG6(): Boolean
}

internal fun interface AimiT9G6Lead {
    fun compensate(rawVelocityMgdlMin: Double, isG6: Boolean): Double
}

/** The physiology multipliers of the tick, from its physiology input. The body keeps its logger and returns neutral on failure. */
internal fun interface AimiT9PhysioMultipliers {
    fun multipliers(bg: Double, delta: Double): PhysioMultipliersMTR
}

/** Detailed physio log. The Android body keeps the consoleError line on failure. */
internal fun interface AimiT9PhysioDetail {
    fun log()
}

/** Early PKPD runtime. Throws; the caller keeps the null fallback and the existing consoleError line. */
internal fun interface AimiT9EarlyRuntime {
    fun compute(earlySens: Double, iobTotal: Double, allowLearning: Boolean): PkPdRuntime?
}

internal fun interface AimiT9Predictions {
    fun eventual(earlySens: Double, runtime: PkPdRuntime?): Double
}

internal fun interface AimiT9Inflammation {
    fun adjustments(): InflammationAdjuster.InflammationResult
}

internal fun interface AimiT9PumpAge {
    fun days(): Float
}

internal fun interface AimiT9ConsoleError {
    fun add(line: String)
}

internal interface AimiT9State {
    fun setBaseMultipliers(value: PhysioMultipliersMTR)
    fun setPkpdRuntime(value: PkPdRuntime?)
    fun pkpdRuntime(): PkPdRuntime?
    fun setEventualBg(value: Double)
    fun setPredictedBg(value: Float)
    fun maxSmb(): Double
    fun setMaxSmb(value: Double)
    fun maxSmbHb(): Double
    fun setMaxSmbHb(value: Double)
    fun setInflammation(result: InflammationAdjuster.InflammationResult)
}

internal data class AimiT9PhysioPkpdTubeBootstrap(
    val pumpAgeDays: Float,
    val physioMultipliers: PhysioMultipliersMTR,
)

/**
 * `runT9PhysioEarlyPkpdAndTubeBootstrap`.
 *
 * The G6 class-name lookup used to swallow [Exception] and return false with no line.
 * It still returns false. The failure is `RBT g6Sensor failed …`.
 */
internal fun decideT9PhysioEarlyPkpd(
    profile: OapsProfileAimi,
    glucoseStatus: GlucoseStatusAIMI,
    rT: RT,
    iobTotal: Double,
    preferences: Preferences,
    consoleLog: MutableList<String>,
    consoleError: AimiT9ConsoleError,
    state: AimiT9State,
    g6: AimiT9G6Source,
    lead: AimiT9G6Lead,
    physioMultipliers: AimiT9PhysioMultipliers,
    physioDetail: AimiT9PhysioDetail,
    runtime: AimiT9EarlyRuntime,
    predictions: AimiT9Predictions,
    inflammation: AimiT9Inflammation,
    pumpAge: AimiT9PumpAge,
): AimiT9PhysioPkpdTubeBootstrap {
    val isG6Sensor = readRbtOptional(
        source = "g6Sensor",
        consoleLog = consoleLog,
    ) { g6.isDexcomG6() }.valueOrNull() ?: false
    val rawVelocityMgdlMin = glucoseStatus.delta / 5.0
    val correctedVelocityMgdlMin = lead.compensate(rawVelocityMgdlMin, isG6Sensor)
    val correctedDelta = correctedVelocityMgdlMin * 5.0
    if (isG6Sensor && correctedDelta != glucoseStatus.delta.toDouble()) {
        consoleLog.add(
            "🌐 T9 G6-Lead: delta_raw=${aimiFmt1(glucoseStatus.delta)} → delta_corr=${aimiFmt1(correctedDelta)} mg/dL/5min",
        )
    }
    val multipliers = if (preferences.get(BooleanKey.AimiPhysioAssistantEnable)) {
        physioMultipliers.multipliers(glucoseStatus.glucose, glucoseStatus.delta)
    } else {
        PhysioMultipliersMTR.NEUTRAL
    }
    state.setBaseMultipliers(multipliers)
    if (!multipliers.isNeutral()) {
        consoleLog.add(
            "🏥 PHYSIO: ISF×${aimiFmt3(multipliers.isfFactor)} " +
                "Basal×${aimiFmt3(multipliers.basalFactor)} " +
                "SMB×${aimiFmt3(multipliers.smbFactor)} " +
                "Conf=${(multipliers.confidence * 100).toInt()}%",
        )
    }
    physioDetail.log()
    val earlySens = profile.sens / 1.0
    val pkpdRuntime = try {
        // Read-only: only the signal preparation learns (one learning path per tick). This early call uses a
        // substitute TDD (max basal x 24), so letting it learn would pollute the shared learned
        // state. Same as dev_OAPSAIMI.
        runtime.compute(earlySens, iobTotal, allowLearning = false)
    } catch (e: Exception) {
        consoleError.add("❌ Early PKPD Runtime init failed: ${e.message}")
        null
    }
    state.setPkpdRuntime(pkpdRuntime)
    val eventual = predictions.eventual(earlySens, state.pkpdRuntime())
    state.setEventualBg(eventual)
    state.setPredictedBg(eventual.toFloat())
    rT.eventualBG = eventual
    if (!multipliers.isNeutral()) {
        // No sensitivity is written here. `runTddRatesAndIsfFusionAfterContext` assigns the working
        // sensitivity from `min(fusedIsf, variable_sens)` a few stages later without reading what is
        // there, so a value written now is overwritten and never read. The physiology factor is not
        // lost by that: `applyIsfBoundsAndPhysioMultipliersAfterEndoActivity` applies the **same**
        // `multipliers.isfFactor` after the fusion, through `WorkingIsf.finalize`. Measured on 39
        // traced ticks of 2026-12-20, the two factors matched to four decimals on 39 of 39.
        //
        // The basal and SMB lines below are a different matter: nothing overwrites them, so they do
        // reach the dose. Writing the sensitivity next to them read as though all three counted.
        profile.max_daily_basal = profile.max_daily_basal * multipliers.basalFactor
        state.setMaxSmb((state.maxSmb() * multipliers.smbFactor).coerceAtLeast(0.1))
        consoleLog.add("🏥 PHYSIO APPLIED: MaxSMB=${aimiFmt2(state.maxSmb())} MaxBasal=${aimiFmt2(profile.max_daily_basal)}")
    }
    val inflamResult = inflammation.adjustments()
    state.setInflammation(inflamResult)
    if (inflamResult.basalMultiplier != 1.0 || inflamResult.smbMultiplier != 1.0) {
        profile.current_basal = profile.current_basal * inflamResult.basalMultiplier
        profile.max_daily_basal = profile.max_daily_basal * inflamResult.basalMultiplier
        val prevMaxSMB = state.maxSmb()
        state.setMaxSmb((state.maxSmb() * inflamResult.smbMultiplier).coerceAtLeast(0.1))
        state.setMaxSmbHb((state.maxSmbHb() * inflamResult.smbMultiplier).coerceAtLeast(0.1))
        consoleLog.add(
            "${inflamResult.reason} -> Basal×${aimiFmt2(inflamResult.basalMultiplier)} SMB: ${aimiFmt2(prevMaxSMB)}->${aimiFmt2(state.maxSmb())}U",
        )
    }
    val pumpAgeDays = pumpAge.days()
    PkpdTickTelemetry.peakGovConsole.lineToEcho()?.let { peakGovLine ->
        val clipped = if (peakGovLine.length > 220) peakGovLine.substring(0, 220) + "..." else peakGovLine
        consoleLog.add(clipped)
    }
    return AimiT9PhysioPkpdTubeBootstrap(pumpAgeDays, multipliers)
}
