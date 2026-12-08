package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.plugins.aps.openAPSAIMI.activity.EffortActivityBelief
import app.aaps.plugins.aps.openAPSAIMI.effects.LegacyPrebolusLatch
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioLatentState
import app.aaps.plugins.aps.openAPSAIMI.physio.UamHypothesisState
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleBelief
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Causal state for one `DetermineBasalAIMI2` instance.
 *
 * These fields persist between ticks: hysteresis flags, hold/dwell timers,
 * memories and learner state. They are the "engine state" from the annex-8
 * contract: what tick N+1 needs to know about tick N.
 *
 * Fields moved here from `DetermineBasalAIMI2` are pure in-memory causal state.
 * The prebolus latch ([prebolusLatch]) is held here: its memory is engine state.
 * The four properties on top of it (`internalLastSmbMillis`,
 * `internalLastLegacyPrebolusMillis`, `pendingLegacyPrebolusUnit`,
 * `pendingLegacyPrebolusExpiry`) stay in the owning class: their custom
 * getters/setters read/write `preferences`, which is a shell concern, not
 * engine state. The mirror fields below (`lastSmbMillis`,
 * `lastLegacyPrebolusMillis`, `pendingLegacyPrebolusUnit`,
 * `pendingLegacyPrebolusExpiry`) are the transitional copy: the tick copies the
 * current values in via [syncFromLegacyPrebolus] so the replay harness can
 * observe and compare them. CACHE, EFFECT and tick-local WORKING fields also
 * stay out.
 *
 * See `_docs/kmp/annex-8-state-replay-and-extraction-contract.md`, lot E3.
 */
internal class AimiCausalState {
    // Hysteresis flags.
    var lateFatRiseFlag: Boolean = false
    var highBgOverrideUsed = false

    // Hypo hold/dwell timers (epoch ms).
    var lastHypoBlockAt: Long = 0L
    var hypoClearCandidateSince: Long? = null
    var lastHypoBelow70At: Long = 0L
    var lastBgRiseFastNightMs: Long = 0L

    // Hyper dwell timer (epoch ms).
    var hyperDwellAboveHighBgSinceMs: Long = 0L

    // Cycle belief memory.
    var lastWCycleBelief: WCycleBelief? = null

    // Rise-floor budget.
    var riseFloorSpentU: Double = 0.0
    var lastRiseFloorContributionMs: Long = 0L

    // Effort / physio / UAM memories.
    var lastEffortMemory = EffortActivityBelief.Memory()
    var lastPhysioLatentState: PhysioLatentState? = null
    var lastUamHypothesisState: UamHypothesisState? = null

    // Slow-carb budget.
    var slowCarbBudgetWindowMs: Long = 0L
    var slowCarbBudgetDeliveredU: Double = 0.0

    // Post-hypo / autodrive ordinal state.
    var lastPostHypoOrdinal: Int = 0
    var lastAutodriveState: AutodriveState = AutodriveState.IDLE

    // Zero-basal accumulator.
    var zeroBasalAccumulatedMinutes: Int = 0

    // Learner state: grouped here, logic unchanged.
    var adaptiveMult: Double = 1.0

    /**
     * The prebolus latch of the legacy meal modes. A new engine starts with an empty one, so a
     * restart of the app loses what the latch holds only in memory (the fired-at stamps).
     */
    var prebolusLatch: LegacyPrebolusLatch = LegacyPrebolusLatch()

    // Legacy prebolus values as the tick sees them at its start (memory and preference together),
    // copied from the properties on the owning class (transitional, see [syncFromLegacyPrebolus]).
    // Key mapping: `AimiLongKey.LastPrebolusTime`,
    // `AimiLongKey.LastLegacyPrebolusTime`, `AimiLongKey.PendingLegacyPrebolusUnitMilli`
    // (stored as milli-units, mirrored here as units), `AimiLongKey.PendingLegacyPrebolusExpiry`.
    var lastSmbMillis: Long = 0L
    var lastLegacyPrebolusMillis: Long = 0L
    var pendingLegacyPrebolusUnit: Float = 0.0f
    var pendingLegacyPrebolusExpiry: Long = 0L

    // Meal advisor estimate, mirrored from preferences (transitional).
    // Key mapping: `BooleanKey.OApsAIMIMealAdvisorTrigger`,
    // `DoubleKey.OApsAIMILastEstimatedCarbTime` (epoch ms),
    // `DoubleKey.OApsAIMILastEstimatedCarbs` (grams).
    var mealAdvisorTrigger: Boolean = false
    var lastEstimatedCarbTimeMs: Long = 0L
    var lastEstimatedCarbsG: Double = 0.0

    /**
     * The keywords of the meal modes that were active on the last tick that looked at them, sorted.
     * For the report journal only: a mode that is active now and is not in this list starts now,
     * see `ReportRecords.mealModeStarts`. No dose reads it.
     */
    var reportMealModesActive: List<String> = emptyList()

    /**
     * Transitional copy of the prebolus values the tick sees through [prebolusLatch] and the preferences.
     *
     * The owning class keeps the custom getters/setters that read/write
     * `preferences` (shell concern). The tick calls this at the start with the
     * values read from those properties, so the replay harness can observe the
     * causal state without touching preferences. Once the shell feeds these
     * values through the snapshot, this method goes away.
     */
    fun syncFromLegacyPrebolus(
        lastSmbMillis: Long,
        lastLegacyPrebolusMillis: Long,
        pendingUnit: Float,
        pendingExpiry: Long,
    ) {
        this.lastSmbMillis = lastSmbMillis
        this.lastLegacyPrebolusMillis = lastLegacyPrebolusMillis
        this.pendingLegacyPrebolusUnit = pendingUnit
        this.pendingLegacyPrebolusExpiry = pendingExpiry
    }

    /**
     * Snapshot of the causal state after a tick.
     *
     * Returns a copy so the replay harness can compare `stateAfter`
     * without holding a reference to the live mutable state.
     */
    fun snapshot(): AimiCausalState {
        val copy = AimiCausalState()
        copy.lateFatRiseFlag = lateFatRiseFlag
        copy.highBgOverrideUsed = highBgOverrideUsed
        copy.lastHypoBlockAt = lastHypoBlockAt
        copy.hypoClearCandidateSince = hypoClearCandidateSince
        copy.lastHypoBelow70At = lastHypoBelow70At
        copy.lastBgRiseFastNightMs = lastBgRiseFastNightMs
        copy.hyperDwellAboveHighBgSinceMs = hyperDwellAboveHighBgSinceMs
        copy.lastWCycleBelief = lastWCycleBelief
        copy.riseFloorSpentU = riseFloorSpentU
        copy.lastRiseFloorContributionMs = lastRiseFloorContributionMs
        copy.lastEffortMemory = lastEffortMemory
        copy.lastPhysioLatentState = lastPhysioLatentState
        copy.lastUamHypothesisState = lastUamHypothesisState
        copy.slowCarbBudgetWindowMs = slowCarbBudgetWindowMs
        copy.slowCarbBudgetDeliveredU = slowCarbBudgetDeliveredU
        copy.lastPostHypoOrdinal = lastPostHypoOrdinal
        copy.lastAutodriveState = lastAutodriveState
        copy.zeroBasalAccumulatedMinutes = zeroBasalAccumulatedMinutes
        copy.adaptiveMult = adaptiveMult
        copy.prebolusLatch = prebolusLatch.copy()
        copy.lastSmbMillis = lastSmbMillis
        copy.lastLegacyPrebolusMillis = lastLegacyPrebolusMillis
        copy.pendingLegacyPrebolusUnit = pendingLegacyPrebolusUnit
        copy.pendingLegacyPrebolusExpiry = pendingLegacyPrebolusExpiry
        copy.mealAdvisorTrigger = mealAdvisorTrigger
        copy.lastEstimatedCarbTimeMs = lastEstimatedCarbTimeMs
        copy.lastEstimatedCarbsG = lastEstimatedCarbsG
        copy.reportMealModesActive = reportMealModesActive
        return copy
    }

    /**
     * The causal state as plain named values that can be written to JSON and compared.
     *
     * It holds every field [snapshot] copies, in the same order. The five fields that are objects
     * are written out value by value under `field.value` names, for example `lastWCycleBelief.phase`.
     * An object field that can be null has its own entry first: null when the object is missing and
     * [AimiExactFields.PRESENT] when it is there. The prebolus latch is never null and is written
     * out value by value too; its two maps are written with their entries sorted by tag, for example
     * `prebolusLatch.firedAt[LUNCH_P1]`.
     */
    fun exactSnapshot(): AimiCausalStateSnapshot {
        val fields = AimiExactFields.Builder()
        fields.flag("lateFatRiseFlag", lateFatRiseFlag)
        fields.flag("highBgOverrideUsed", highBgOverrideUsed)
        fields.whole("lastHypoBlockAt", lastHypoBlockAt)
        fields.whole("hypoClearCandidateSince", hypoClearCandidateSince)
        fields.whole("lastHypoBelow70At", lastHypoBelow70At)
        fields.whole("lastBgRiseFastNightMs", lastBgRiseFastNightMs)
        fields.whole("hyperDwellAboveHighBgSinceMs", hyperDwellAboveHighBgSinceMs)
        fields.cycleBelief("lastWCycleBelief", lastWCycleBelief)
        fields.exact("riseFloorSpentU", riseFloorSpentU)
        fields.whole("lastRiseFloorContributionMs", lastRiseFloorContributionMs)
        fields.whole("lastEffortMemory.lastEffortMs", lastEffortMemory.lastEffortMs)
        fields.exact("lastEffortMemory.peakStepsPerMin", lastEffortMemory.peakStepsPerMin)
        fields.exact("lastEffortMemory.effortMinutes", lastEffortMemory.effortMinutes)
        fields.latentState("lastPhysioLatentState", lastPhysioLatentState)
        fields.uamHypothesis("lastUamHypothesisState", lastUamHypothesisState)
        fields.whole("slowCarbBudgetWindowMs", slowCarbBudgetWindowMs)
        fields.exact("slowCarbBudgetDeliveredU", slowCarbBudgetDeliveredU)
        fields.whole("lastPostHypoOrdinal", lastPostHypoOrdinal.toLong())
        fields.text("lastAutodriveState", lastAutodriveState.name)
        fields.whole("zeroBasalAccumulatedMinutes", zeroBasalAccumulatedMinutes.toLong())
        fields.exact("adaptiveMult", adaptiveMult)
        fields.prebolusLatch("prebolusLatch", prebolusLatch)
        fields.whole("lastSmbMillis", lastSmbMillis)
        fields.whole("lastLegacyPrebolusMillis", lastLegacyPrebolusMillis)
        fields.exact("pendingLegacyPrebolusUnit", pendingLegacyPrebolusUnit)
        fields.whole("pendingLegacyPrebolusExpiry", pendingLegacyPrebolusExpiry)
        fields.flag("mealAdvisorTrigger", mealAdvisorTrigger)
        fields.whole("lastEstimatedCarbTimeMs", lastEstimatedCarbTimeMs)
        fields.exact("lastEstimatedCarbsG", lastEstimatedCarbsG)
        fields.texts("reportMealModesActive", reportMealModesActive)
        return AimiCausalStateSnapshot(fields.build())
    }
}

private fun AimiExactFields.Builder.cycleBelief(name: String, belief: WCycleBelief?) {
    present(name, belief != null)
    if (belief == null) return
    flag("$name.enabled", belief.enabled)
    text("$name.phase", belief.phase.name)
    whole("$name.dayInCycle", belief.dayInCycle.toLong())
    text("$name.trackingMode", belief.trackingMode.name)
    text("$name.contraceptive", belief.contraceptive.name)
    text("$name.thyroid", belief.thyroid.name)
    text("$name.verneuil", belief.verneuil.name)
    text("$name.applicationMode", belief.applicationMode.name)
    exact("$name.ampContraceptive", belief.ampContraceptive)
    exact("$name.ampTrackingMode", belief.ampTrackingMode)
    exact("$name.ampCombined", belief.ampCombined)
    exact("$name.dawnBias", belief.dawnBias)
    exact("$name.intendedBasalAmp", belief.intendedBasalAmp)
    exact("$name.intendedSmbAmp", belief.intendedSmbAmp)
    exact("$name.intendedIcAmp", belief.intendedIcAmp)
    exact("$name.hypoLoad", belief.hypoLoad)
    exact("$name.hypoLoadDampen", belief.hypoLoadDampen)
    flag("$name.hypoGuardActive", belief.hypoGuardActive)
    exact("$name.inflamSharedBudgetHint", belief.inflamSharedBudgetHint)
    exact("$name.effectiveBasalAmp", belief.effectiveBasalAmp)
    exact("$name.effectiveSmbAmp", belief.effectiveSmbAmp)
    exact("$name.effectiveIcAmp", belief.effectiveIcAmp)
    exact("$name.legacyDoseBasalAmp", belief.legacyDoseBasalAmp)
    exact("$name.legacyDoseSmbAmp", belief.legacyDoseSmbAmp)
    exact("$name.legacyDoseIcAmp", belief.legacyDoseIcAmp)
    text("$name.dosePathOwner", belief.dosePathOwner.name)
    exact("$name.confidence", belief.confidence)
    texts("$name.reasons", belief.reasons)
    exact("$name.intendedIsfAmp", belief.intendedIsfAmp)
    exact("$name.effectiveIsfAmp", belief.effectiveIsfAmp)
    exact("$name.legacyDoseIsfAmp", belief.legacyDoseIsfAmp)
}

/** The latch is never null, so it has no entry of its own: only its values, under `name.value` names. */
private fun AimiExactFields.Builder.prebolusLatch(name: String, latch: LegacyPrebolusLatch) {
    whole("$name.lastSmbTimestampMem", latch.lastSmbTimestampMem)
    times("$name.firedAt", latch.firedAt)
    times("$name.missAlertedAt", latch.missAlertedAt)
    whole("$name.lastLegacyPrebolusTimestampMem", latch.lastLegacyPrebolusTimestampMem)
    whole("$name.lastCarryRetryFireMillis", latch.lastCarryRetryFireMillis)
    exact("$name.pendingUnitMem", latch.pendingUnitMem)
    whole("$name.pendingExpiryMem", latch.pendingExpiryMem)
}

private fun AimiExactFields.Builder.latentState(name: String, state: PhysioLatentState?) {
    present(name, state != null)
    if (state == null) return
    exact("$name.mealProb", state.mealProb)
    exact("$name.endogenousGlucoseDrive", state.endogenousGlucoseDrive)
    exact("$name.circadianSiFactor", state.circadianSiFactor)
    exact("$name.transientResistanceProb", state.transientResistanceProb)
    exact("$name.sleepDebtScore", state.sleepDebtScore)
    exact("$name.sensorConfidence", state.sensorConfidence)
    exact("$name.autonomicStress", state.autonomicStress)
    exact("$name.inflammationRecovery", state.inflammationRecovery)
    exact("$name.hormonalCircadian", state.hormonalCircadian)
    exact("$name.postHypoReboundProb", state.postHypoReboundProb)
    flag("$name.falseMealSuppression", state.falseMealSuppression)
    text("$name.source", state.source)
}

private fun AimiExactFields.Builder.uamHypothesis(name: String, state: UamHypothesisState?) {
    present(name, state != null)
    if (state == null) return
    exact("$name.mealProb", state.mealProb)
    exact("$name.dawnEndogenousProb", state.dawnEndogenousProb)
    exact("$name.stressProb", state.stressProb)
    exact("$name.postHypoProb", state.postHypoProb)
    exact("$name.lateFatProb", state.lateFatProb)
    text("$name.dominant", state.dominant.name)
    exact("$name.dominantConfidence", state.dominantConfidence)
    flag("$name.suppressMealInterpretation", state.suppressMealInterpretation)
    text("$name.source", state.source)
}

/**
 * The serializable form of [AimiCausalState], built by [AimiCausalState.exactSnapshot].
 *
 * `:plugins:aps` does not apply the kotlinx serialization compiler plugin, so this is not a
 * `@Serializable` class: it is written and read through the [JsonObject] element API.
 */
internal data class AimiCausalStateSnapshot(val fields: AimiExactFields) {

    /** Name of the first field whose value is not the same in [other], or null when all are the same. */
    fun firstDifference(other: AimiCausalStateSnapshot): String? = fields.firstDifference(other.fields)

    fun toJson(): JsonObject = fields.toJson()

    companion object {

        fun fromJson(json: JsonObject): AimiCausalStateSnapshot = AimiCausalStateSnapshot(AimiExactFields.fromJson(json))
    }
}

/**
 * Named values in an exact text form, kept in the order they were added.
 *
 * This is what the state snapshots of a replayable tick are made of. Every value is text, so two
 * snapshots compare the same way on every platform and after a JSON round trip:
 * - a boolean is `true` or `false`
 * - a whole number is its decimal digits
 * - a `Double` is `f64:` and the 16 hex digits of its raw bits, a `Float` is `f32:` and 8 hex digits.
 *   The bits are used and not the decimal text, because the decimal text of the same number is not
 *   the same on every platform, and a NaN or a negative zero must stay what it is
 * - an enum is its constant name, a string is itself
 * - a missing value is null
 */
internal data class AimiExactFields(val values: Map<String, String?>) {

    /**
     * Name of the first field whose value is not the same in [other], or null when all are the same.
     * A field that only one side has counts as different. The fields of this object are checked
     * first, in their order, then the fields only [other] has.
     */
    fun firstDifference(other: AimiExactFields): String? {
        for ((name, value) in values) {
            if (!other.values.containsKey(name) || other.values[name] != value) return name
        }
        return other.values.keys.firstOrNull { !values.containsKey(it) }
    }

    /** One JSON object: each field is a string, or null for a missing value. */
    fun toJson(): JsonObject = buildJsonObject {
        for ((name, value) in values) put(name, value)
    }

    /** Collects the fields in the order of the calls. */
    class Builder {

        private val values = LinkedHashMap<String, String?>()

        fun flag(name: String, value: Boolean) {
            values[name] = value.toString()
        }

        fun whole(name: String, value: Long?) {
            values[name] = value?.toString()
        }

        fun exact(name: String, value: Double?) {
            values[name] = value?.let { "f64:" + it.toRawBits().toULong().toString(16).padStart(16, '0') }
        }

        fun exact(name: String, value: Float) {
            values[name] = "f32:" + value.toRawBits().toUInt().toString(16).padStart(8, '0')
        }

        fun text(name: String, value: String?) {
            values[name] = value
        }

        /** A list of strings: its size under `name.size`, then each item under `name[index]`. */
        fun texts(name: String, items: List<String>) {
            whole("$name.size", items.size.toLong())
            items.forEachIndexed { index, item -> text("$name[$index]", item) }
        }

        /** A map from a text to a whole number: its size under `name.size`, then each value under `name[key]`, sorted by key. */
        fun times(name: String, entries: Map<String, Long>) {
            whole("$name.size", entries.size.toLong())
            entries.keys.sorted().forEach { key -> whole("$name[$key]", entries.getValue(key)) }
        }

        /** The entry of an object field that can be null: null when missing, [PRESENT] when there. */
        fun present(name: String, isPresent: Boolean) {
            values[name] = if (isPresent) PRESENT else null
        }

        fun build(): AimiExactFields = AimiExactFields(values.toMap())
    }

    companion object {

        /** Value of the entry of an object field that is not null. Its values follow under `field.value` names. */
        const val PRESENT = "present"

        fun fromJson(json: JsonObject): AimiExactFields =
            AimiExactFields(json.mapValues { (_, value) -> if (value is JsonNull) null else value.jsonPrimitive.content })
    }
}
