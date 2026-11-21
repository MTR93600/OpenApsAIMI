// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.ExtendedBolusEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import app.aaps.plugins.aimilearning.history.RunningModeEntry
import app.aaps.plugins.aimilearning.history.TempBasalEntry
import app.aaps.plugins.aimilearning.history.TempTargetEntry
import app.aaps.plugins.aimilearning.history.TherapyEventEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory

/** Shared test data: a clean tick at noon UTC with CGM readings every 5 min and a flat profile. */
internal object EnrichFixtures {

    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR

    /** 2026-11-21 00:00 UTC, a Saturday. */
    const val MIDNIGHT = 1_795_219_200_000L

    /** 2026-11-21 12:00 UTC. */
    const val TICK = MIDNIGHT + 12 * HOUR

    fun flatProfile(rateUPerH: Double = 1.0, from: Long = TICK - 30 * DAY, durationMs: Long = 0L) =
        ProfileEntry(timestamp = from, durationMs = durationMs, basalBlocks = listOf(BasalBlock(DAY, rateUPerH)))

    /** One reading every 5 min, from 6 h before to 45 min after the tick. */
    fun readings(valueMgdl: Double = 120.0): List<GlucoseEntry> =
        (-72..9).map { GlucoseEntry(TICK + it * 5 * MINUTE, valueMgdl) }

    fun facts(
        timestampMs: Long = TICK,
        localHour: Int = 12,
        bgMgdl: Double = 120.0,
        deltaMgdl5m: Double? = 1.0,
        shortAvgDeltaMgdl5m: Double? = 1.0,
        longAvgDeltaMgdl5m: Double? = 1.0,
        iobU: Double? = 1.0,
        cobG: Double? = 0.0,
        maxIobU: Double? = 6.0,
        smbIntervalMin: Int? = 3,
        baselineSmbU: Double? = 0.4,
        adjustmentCapU: Double? = 0.05,
        labelSmbU: Double? = 0.4,
        outcomeBg30Mgdl: Double? = 125.0,
        predBg30Mgdl: Double? = 130.0,
        sensUsedMgdlPerU: Double? = 45.0,
        fromTreatmentsOnly: Boolean = false,
        valueHead: Boolean = false,
    ) = SampleFacts(
        timestampMs = timestampMs, localHour = localHour, bgMgdl = bgMgdl, deltaMgdl5m = deltaMgdl5m,
        shortAvgDeltaMgdl5m = shortAvgDeltaMgdl5m, longAvgDeltaMgdl5m = longAvgDeltaMgdl5m, iobU = iobU, cobG = cobG,
        maxIobU = maxIobU, smbIntervalMin = smbIntervalMin, baselineSmbU = baselineSmbU, adjustmentCapU = adjustmentCapU,
        labelSmbU = labelSmbU, outcomeBg30Mgdl = outcomeBg30Mgdl, predBg30Mgdl = predBg30Mgdl,
        sensUsedMgdlPerU = sensUsedMgdlPerU, fromTreatmentsOnly = fromTreatmentsOnly, valueHead = valueHead,
    )

    fun history(
        boluses: List<BolusEntry> = emptyList(),
        extendedBoluses: List<ExtendedBolusEntry> = emptyList(),
        tempBasals: List<TempBasalEntry> = emptyList(),
        profiles: List<ProfileEntry> = listOf(flatProfile()),
        carbs: List<CarbsEntry> = emptyList(),
        glucose: List<GlucoseEntry> = readings(),
        therapyEvents: List<TherapyEventEntry> = emptyList(),
        tempTargets: List<TempTargetEntry> = emptyList(),
        runningModes: List<RunningModeEntry> = emptyList(),
        pumpDailyTotals: List<PumpDailyTotal> = emptyList(),
    ) = TreatmentHistory(
        boluses = boluses, extendedBoluses = extendedBoluses, tempBasals = tempBasals, profiles = profiles, carbs = carbs,
        glucose = glucose, therapyEvents = therapyEvents, tempTargets = tempTargets, runningModes = runningModes,
        pumpDailyTotals = pumpDailyTotals,
    )
}
