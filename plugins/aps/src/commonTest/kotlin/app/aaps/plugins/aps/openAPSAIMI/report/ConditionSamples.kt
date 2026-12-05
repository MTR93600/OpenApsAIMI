package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/** Synthetic days for the cycle and condition tests. No real person's data. */
internal object ConditionSamples {

    val zone: TimeZone = TimeZone.UTC

    private const val STEP_MS = 5L * 60_000L
    private const val HOUR_MS = 60L * 60_000L

    /**
     * A day with 288 CGM readings at [mgdl], a full day of basal at 1 U/h (24 U) and one SMB of [smb] U.
     *
     * @param steps steps of the day, or null for no step data
     * @param sleepMinutes minutes asleep the night before, or null
     * @param illnessMinutes declared illness minutes, or null when the contexts were not read
     */
    fun day(
        date: LocalDate,
        mgdl: Double,
        hormonal: DayHormonal?,
        smb: Double = 2.0,
        steps: Int? = null,
        sleepMinutes: Int? = null,
        illnessMinutes: Int? = null,
        readings: Int = 288
    ): DayAggregate {
        val bounds = DayAggregator.dayBounds(date, zone)
        val glucose = List(readings) { ReportGlucose(bounds.startMs + it * STEP_MS, mgdl) }
        val basal = List(288) { ReportInsulinStep(bounds.startMs + it * STEP_MS, 1.0, 1.0) }
        val aggregate = DayAggregator.aggregate(
            date, zone, glucose, listOf(ReportBolus(bounds.startMs + HOUR_MS, smb, ReportBolus.Kind.SMB)), basal, emptyList(), emptyList(),
            announcementsComplete = true, journal = DayJournal.NONE, nowMs = bounds.endMs + DayAggregate.SETTLE_AFTER_MS
        )
        val hasBody = steps != null || sleepMinutes != null || illnessMinutes != null
        val body = if (!hasBody) null else DayBody(
            hours = listOf(DayBodyHour(bounds.startMs, bounds.endMs, 0, steps, null, 0.0, 0.0, emptyMap())),
            restingHeartRate = null,
            hrvMs = null,
            hrvMetric = null,
            night = sleepMinutes?.let { ReportNight(bounds.startMs - 8 * HOUR_MS, bounds.startMs, it) },
            contextMinutes = illnessMinutes?.let { minutes -> if (minutes > 0) mapOf(ReportContextKind.ILLNESS to minutes) else emptyMap() }
        )
        return aggregate.copy(hormonal = hormonal, body = body)
    }

    /** A covered day (288 slots) where every tick has [phase] and [inflammation]. */
    fun hormonal(
        phase: CyclePhase? = null,
        inflammation: VerneuilStatus? = null,
        thyroid: ThyroidModuleStatus? = null,
        isf: Double? = 1.0,
        basal: Double? = 1.0,
        slots: Int = 288,
        adjustedTicks: Int = 0
    ): DayHormonal = DayHormonal(
        tickSlots = slots,
        ticks = slots,
        phaseTicks = phase?.let { mapOf(it to slots) } ?: emptyMap(),
        maxCycleDay = null,
        trackingMode = null,
        isfMultMedian = isf,
        basalMultMedian = basal,
        smbMultMedian = null,
        multTicks = slots,
        adjustedTicks = adjustedTicks,
        inflammationTicks = inflammation?.let { mapOf(it to slots) } ?: emptyMap(),
        thyroidTicks = thyroid?.let { mapOf(it to slots) } ?: emptyMap()
    )

    /** The phases of one cycle of [length] days, as WCycle splits a cycle: 5 days of menstruation, then the others. */
    fun cyclePhases(length: Int): List<CyclePhase> = (0 until length).map { day ->
        when {
            day < 5                          -> CyclePhase.MENSTRUATION
            day < (length * 0.46).toInt()    -> CyclePhase.FOLLICULAR
            day <= (length * 0.54).toInt()   -> CyclePhase.OVULATION
            else                             -> CyclePhase.LUTEAL
        }
    }

    /**
     * Days from [first], one per phase of [phases]. Luteal days are at 200 mg/dL with 10 U of SMB, the other days at
     * 120 mg/dL with 2 U.
     */
    fun cycleDays(first: LocalDate, phases: List<CyclePhase>): List<DayAggregate> = phases.mapIndexed { i, phase ->
        val luteal = phase == CyclePhase.LUTEAL
        day(first.plus(DatePeriod(days = i)), if (luteal) 200.0 else 120.0, hormonal(phase, isf = if (luteal) 0.85 else 1.08), smb = if (luteal) 10.0 else 2.0)
    }
}
