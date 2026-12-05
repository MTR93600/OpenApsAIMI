// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.tdd.TddFeatures
import app.aaps.plugins.aimilearning.tdd.TreatmentTdd
import kotlinx.datetime.TimeZone

/** Everything the plugin adds to a native sample before it is written. */
data class SampleEnrichment(
    /** F10 to F13, all four or none. */
    val tdd: TddFeatures?,
    /** F16. */
    val lastCarbAgeMin: Int?,
    val context: SampleContext?,
    /** The label after F9 (null when it was aberrant). */
    val labelSmbU: Double?,
    val regimeFlags: Int,
    val exclusionFlags: Int,
    val inResidualCorpus: Boolean,
)

/**
 * Computes the fields the host does not send (spec 6 section 2.2): TDD features, last carb age,
 * context, regime and exclusion flags, corpus flag. Pure: [history] must hold the records of
 * `HistoryWindow.forTicks` around the tick.
 */
object NativeSampleEnricher {

    /**
     * Known limit of F5 (a): only the full local days that overlap [tick - 7 d, start of the
     * tick's local day) are compared with the pump totals. The day of the tick is not over when
     * the row is written, so a pump total for it cannot exist yet and that day is never checked.
     */
    fun enrich(facts: SampleFacts, history: TreatmentHistory, timeZone: TimeZone): SampleEnrichment {
        val tick = facts.timestampMs
        val tdd = TreatmentTdd.features(history, tick, timeZone)
        // F5 (a) on a native tick: every full local day that overlaps the 7 day TDD window. The day
        // of the tick is not over when the sample is written, so it is not checked (known limit).
        val divergent = TreatmentTdd.isTddWindowDivergent(history, tick, timeZone)
        val filters = SampleFilters.apply(facts, history, tddUncomputable = tdd == null, tddDivergent = divergent)
        return SampleEnrichment(
            tdd = tdd,
            lastCarbAgeMin = LastCarbAge.minutes(history, tick),
            context = ContextClassifier.classify(history, tick, facts.bgMgdl, facts.shortAvgDeltaMgdl5m, facts.cobG, facts.localHour),
            labelSmbU = filters.labelSmbU,
            regimeFlags = filters.regimeFlags,
            exclusionFlags = filters.exclusionFlags,
            inResidualCorpus = ResidualCorpus.contains(facts, filters.labelSmbU, filters.exclusionFlags),
        )
    }
}
