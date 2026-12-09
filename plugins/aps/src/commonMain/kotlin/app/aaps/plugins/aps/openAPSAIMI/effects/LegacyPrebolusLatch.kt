package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import kotlin.math.max

/** Glycémie (mg/dL) under which a declared meal still refuses its prebolus. */
internal const val SEVERE_HYPO_MEAL_OVERRIDE_MGDL: Double = 54.0

/**
 * The prebolus latch of one engine: what the legacy meal modes remember from one tick to the next.
 * It is a part of the state the engine carries (`AimiCausalState.prebolusLatch`). There is one
 * engine in a process, so this is the same memory as the static object it was before.
 *
 * [firedAt], [missAlertedAt] and [lastCarryRetryFireMillis] live only here: a new engine (a restart
 * of the app) starts with them empty. The four other fields are the memory side of a preference.
 * Preference reads and writes happen in the getters and setters, at the call.
 *
 * An entry of [firedAt] can come back after a restart: the one of a first prebolus, see
 * [restoreFirstPrebolusFromStore], and the one of a second prebolus, see
 * [restoreSecondPrebolusFromStore]. Each has its own stored time.
 */
internal class LegacyPrebolusLatch {
    var lastSmbTimestampMem: Long = 0L

    /** Per prebolus tag (`LUNCH_P1`, ...): the tick time at which the prebolus was asked for. */
    val firedAt: HashMap<String, Long> = HashMap()

    /** Per prebolus tag: the tick time at which the "not delivered" alert was given. */
    val missAlertedAt: HashMap<String, Long> = HashMap()
    var lastLegacyPrebolusTimestampMem: Long = 0L
    var lastCarryRetryFireMillis: Long = 0L
    var pendingUnitMem: Float = 0.0f
    var pendingExpiryMem: Long = 0L

    /** A latch with the same values, which shares nothing with this one. */
    fun copy(): LegacyPrebolusLatch {
        val copy = LegacyPrebolusLatch()
        copy.lastSmbTimestampMem = lastSmbTimestampMem
        copy.firedAt.putAll(firedAt)
        copy.missAlertedAt.putAll(missAlertedAt)
        copy.lastLegacyPrebolusTimestampMem = lastLegacyPrebolusTimestampMem
        copy.lastCarryRetryFireMillis = lastCarryRetryFireMillis
        copy.pendingUnitMem = pendingUnitMem
        copy.pendingExpiryMem = pendingExpiryMem
        return copy
    }

    companion object {

        /** Delay after a fire before a missing delivery can be concluded. */
        const val CONFIRM_DELAY_MS = 1_500_000L

        /** How long a requested prebolus stays "in flight". */
        const val DELIVERY_TTL_MS = 30 * 60 * 1000L

        /** Carry-forward retry cooldown. Shorter than a normal loop tick. */
        const val CARRY_RETRY_COOLDOWN_MS = 90 * 1000L

        /** The end of the tag of a first prebolus (`LUNCH_P1`, `FCL_P1`, ...). */
        const val FIRST_PREBOLUS_TAG_END = "_P1"

        /** The end of the tag of a second prebolus (`LUNCH_P2`, `BF_P2`, ...). */
        const val SECOND_PREBOLUS_TAG_END = "_P2"
    }

    /**
     * After a restart of the app, puts back the [firedAt] entry of a first prebolus from the time
     * the preferences hold (`AimiLongKey.LastLegacyPrebolusTime`). Without it, a new engine inside
     * the 0..7 min window of a meal mode gives the first prebolus a second time.
     *
     * It does something only when all of these are true:
     * - [tag] is the tag of a first prebolus. This stored time is written by every prebolus, and a
     *   second prebolus comes after the first one of the same mode, so the time of a first prebolus
     *   would wrongly block the second one. A second prebolus has its own stored time, see
     *   [restoreSecondPrebolusFromStore];
     * - [firedAt] has no entry for [tag];
     * - this engine has not asked for a prebolus itself ([lastLegacyPrebolusTimestampMem] is zero).
     *   So with an engine that did not restart, nothing changes: the stored time is then its own,
     *   and it is already in [firedAt] under the tag that asked for it;
     * - the stored time is not after [nowMs] (a clock that was set back);
     * - the stored time is inside this activation of the mode: [legacyPrebolusLatchBlocks] says so,
     *   with the same rule as for a live entry.
     *
     * @param nowMs the time of the tick.
     * @param runtimeMin the minutes since the note that started the mode.
     * @return the stored time that was put back, or null when nothing was put back.
     */
    fun restoreFirstPrebolusFromStore(tag: String, preferences: Preferences, nowMs: Long, runtimeMin: Long): Long? {
        if (!tag.endsWith(FIRST_PREBOLUS_TAG_END)) return null
        if (firedAt.containsKey(tag)) return null
        if (lastLegacyPrebolusTimestampMem != 0L) return null
        val stored = preferences.get(AimiLongKey.LastLegacyPrebolusTime)
        if (stored <= 0L || stored > nowMs) return null
        if (!legacyPrebolusLatchBlocks(stored, nowMs, runtimeMin)) return null
        firedAt[tag] = stored
        return stored
    }

    /**
     * The same as [restoreFirstPrebolusFromStore], for a second prebolus (`LUNCH_P2`, ...). It reads
     * its own stored time (`AimiLongKey.LastLegacySecondPrebolusTime`), which only a second prebolus
     * writes, so the time of a first prebolus can never block a second one. Without it, a new engine
     * inside the window of a second prebolus gives it a second time.
     *
     * It does something only when all of these are true:
     * - [tag] is the tag of a second prebolus;
     * - [firedAt] has no entry for [tag];
     * - this engine holds no second prebolus at all in [firedAt]. So with an engine that did not
     *   restart, nothing changes: the stored time is then its own, and it is already in [firedAt]
     *   under the tag that asked for it;
     * - the stored time is not after [nowMs] (a clock that was set back);
     * - the stored time is inside this activation of the mode ([legacyPrebolusLatchBlocks]).
     *
     * A phone that was updated inside the window of a second prebolus has no stored time yet: nothing
     * is put back, as before.
     *
     * @param nowMs the time of the tick.
     * @param runtimeMin the minutes since the note that started the mode.
     * @return the stored time that was put back, or null when nothing was put back.
     */
    fun restoreSecondPrebolusFromStore(tag: String, preferences: Preferences, nowMs: Long, runtimeMin: Long): Long? {
        if (!tag.endsWith(SECOND_PREBOLUS_TAG_END)) return null
        if (firedAt.containsKey(tag)) return null
        if (firedAt.keys.any { it.endsWith(SECOND_PREBOLUS_TAG_END) }) return null
        val stored = preferences.get(AimiLongKey.LastLegacySecondPrebolusTime)
        if (stored <= 0L || stored > nowMs) return null
        if (!legacyPrebolusLatchBlocks(stored, nowMs, runtimeMin)) return null
        firedAt[tag] = stored
        return stored
    }

    /** Keeps the time a second prebolus was asked for, for [restoreSecondPrebolusFromStore]. */
    fun storeSecondPrebolusMillis(preferences: Preferences, value: Long) {
        preferences.put(AimiLongKey.LastLegacySecondPrebolusTime, value)
    }

    fun lastSmbMillis(preferences: Preferences): Long =
        max(lastSmbTimestampMem, preferences.get(AimiLongKey.LastPrebolusTime))

    fun setLastSmbMillis(preferences: Preferences, value: Long) {
        lastSmbTimestampMem = value
        preferences.put(AimiLongKey.LastPrebolusTime, value)
    }

    fun lastLegacyPrebolusMillis(preferences: Preferences, nowMs: Long): Long {
        val stored = preferences.get(AimiLongKey.LastLegacyPrebolusTime)
        val validStored = if (stored > 0L && (nowMs - stored) < 24 * 3_600_000L) stored else 0L
        return max(lastLegacyPrebolusTimestampMem, validStored)
    }

    fun setLastLegacyPrebolusMillis(preferences: Preferences, value: Long) {
        lastLegacyPrebolusTimestampMem = value
        preferences.put(AimiLongKey.LastLegacyPrebolusTime, value)
    }

    /** 0 when nothing is in flight. A positive memory wins; otherwise the milli-unit preference is read. */
    fun pendingUnit(preferences: Preferences): Float {
        if (pendingUnitMem > 0.0f) return pendingUnitMem
        return preferences.get(AimiLongKey.PendingLegacyPrebolusUnitMilli) / 1000.0f
    }

    fun setPendingUnit(preferences: Preferences, value: Float) {
        pendingUnitMem = value
        preferences.put(AimiLongKey.PendingLegacyPrebolusUnitMilli, (value * 1000).toLong())
    }

    fun pendingExpiry(preferences: Preferences): Long {
        if (pendingExpiryMem > 0L) return pendingExpiryMem
        return preferences.get(AimiLongKey.PendingLegacyPrebolusExpiry)
    }

    fun setPendingExpiry(preferences: Preferences, value: Long) {
        pendingExpiryMem = value
        preferences.put(AimiLongKey.PendingLegacyPrebolusExpiry, value)
    }
}

internal fun legacyPrebolusLatchBlocks(firedAtMs: Long?, nowMs: Long, runtimeMin: Long): Boolean {
    if (firedAtMs == null) return false
    val activationWindowMs = runtimeMin.coerceAtLeast(0) * 60_000L + 90_000L
    return (nowMs - firedAtMs) < activationWindowMs
}

internal fun legacyPrebolusMissedDelivery(
    firedAtMs: Long?,
    lastSmbConfirmedMs: Long?,
    nowMs: Long,
    runtimeMin: Long,
): Boolean {
    if (firedAtMs == null) return false
    if (!legacyPrebolusLatchBlocks(firedAtMs, nowMs, runtimeMin)) return false
    if (nowMs - firedAtMs < LegacyPrebolusLatch.CONFIRM_DELAY_MS) return false
    return lastSmbConfirmedMs == null || lastSmbConfirmedMs < firedAtMs
}
