package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.ComposedKey
import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.LongPreferenceKey
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.UnitDoublePreferenceKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.todayIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Clock

/**
 * The value of every preference at one moment, as a real read gives it. Taken at the start and at
 * the end of a loop tick, so that the tick can be run again later from the record alone.
 *
 * The map key is the stored name of the preference (`key.key`). A value is what
 * [Preferences] `get` returned, so simple mode, hard limits and unit conversion are already applied.
 *
 * Unit doubles (glucose values) are in [doubles]. They are stored in mg/dl, but `get` returns them
 * in the unit the user chose, and that converted value is what is kept here. The chosen unit is the
 * string under the key `units` in [strings] (`mg/dl` or `mmol`).
 *
 * This is health data. It holds no password, token, URL or phone number, see
 * [AIMI_DUMPED_STRING_KEYS], but it must still be treated as private.
 *
 * Two string preferences are not copied as they are stored:
 * - the stored context list (`StringKey.OApsAIMIContextStorage`) is in [strings] with every
 *   free text emptied, see [contextStorageWithoutFreeText];
 * - the pregnancy due date (`AimiStringKey.PregnancyDueDateString`) is not in [strings], but for
 *   an empty text. Only the number of days from the day of the dump to the due date is kept, in
 *   [ints] under [AIMI_PREGNANCY_DAYS_TO_DUE_KEY]. The recorder of a tick gives the local date of
 *   the tick as the day of the dump, so a replay gets the due date back as that date plus the days.
 *
 * @property unset keys that have no stored value, so `getIfExists` gives null. Their default value
 * is still in the value map. Only key types that have a `getIfExists` call can be here.
 * @property failed keys that could not be read: the read threw, or the key type is not known to
 * the dump. They have no value in the maps.
 */
@Serializable
data class AimiPreferenceDump(
    val booleans: Map<String, Boolean>,
    val ints: Map<String, Int>,
    val longs: Map<String, Long>,
    val doubles: Map<String, Double>,
    val strings: Map<String, String>,
    val unset: Set<String>,
    val failed: Set<String> = emptySet()
)

/**
 * The only string preferences a dump may hold. Every other string key is skipped, because many
 * string preferences hold passwords, API keys, tokens, URLs or phone numbers.
 *
 * A key is here when AIMI code reads it and its value is a fixed choice or a time of day, never
 * free text. `units` is here because the unit doubles in the dump cannot be read without it.
 */
val AIMI_DUMPED_STRING_KEYS: Set<String> = setOf(
    StringKey.GeneralUnits.key,
    StringKey.OApsAIMINightGrowthStart.key,
    StringKey.OApsAIMINightGrowthEnd.key,
    StringKey.ContextMode.key,
    StringKey.AimiTuningContextSelection.key,
    StringKey.AimiAdvisorProvider.key,
    StringKey.AimiAuditorMode.key,
    StringKey.OApsAIMIWCycleTrackingMode.key,
    StringKey.OApsAIMIWCycleContraceptive.key,
    StringKey.OApsAIMIWCycleThyroid.key,
    StringKey.OApsAIMIWCycleVerneuil.key,
    StringKey.OApsAIMIThyroidMode.key,
    StringKey.OApsAIMIThyroidManualStatus.key,
    StringKey.OApsAIMIThyroidTreatmentPhase.key,
    StringKey.OApsAIMIThyroidGuardLevel.key,
    AimiStringKey.AimiAdvisorClaudeModel.key,
    AimiStringKey.ActivitySourceMode.key
)

/**
 * Name of the [AimiPreferenceDump.ints] entry that stands in for the pregnancy due date: the
 * number of days from the day of the dump to the due date. Negative when the due date is past.
 * It is not the name of a real preference. The entry is missing when no due date is stored or the
 * stored text is not a date.
 */
const val AIMI_PREGNANCY_DAYS_TO_DUE_KEY: String = "aimi_pregnancy_days_to_due"

/**
 * The fields of a stored context that hold a fixed word: an id made by the app, or the name of a
 * choice. Every other text field of the stored context list is emptied in a dump.
 */
private val CONTEXT_STORAGE_WORD_FIELDS: Set<String> =
    setOf("id", "type", "intensity", "activityType", "symptomType", "stressType", "phase")

/** A fixed word is short and has only ASCII letters, digits and `_`. A sentence never passes. */
private const val CONTEXT_STORAGE_WORD_MAX_LENGTH: Int = 64

/**
 * The stored context list (`StringKey.OApsAIMIContextStorage`, written by `ContextManager`) with
 * every free text set to `""`. The shape, the times, the numbers and the fixed words stay.
 *
 * A text stays only when its field is one of the fixed-word fields and the text looks like one
 * word. So the description and the strategy of a custom context are emptied, and so is the text
 * of any field that is added later and is not known here.
 *
 * Returns `""` for a blank text, and null when [stored] is not a JSON list. A null must not be
 * put in a dump.
 */
internal fun contextStorageWithoutFreeText(stored: String): String? {
    if (stored.isBlank()) return ""
    val parsed = try {
        Json.parseToJsonElement(stored)
    } catch (_: Exception) {
        return null
    }
    if (parsed !is JsonArray) return null
    return withoutFreeText(parsed, fieldName = null).toString()
}

private fun withoutFreeText(element: JsonElement, fieldName: String?): JsonElement =
    when (element) {
        is JsonObject    -> JsonObject(element.mapValues { (name, value) -> withoutFreeText(value, name) })
        is JsonArray     -> JsonArray(element.map { withoutFreeText(it, fieldName = null) })
        is JsonPrimitive -> if (element.isString && !isFixedWord(fieldName, element.content)) JsonPrimitive("") else element
    }

private fun isFixedWord(fieldName: String?, text: String): Boolean =
    fieldName in CONTEXT_STORAGE_WORD_FIELDS &&
        text.length <= CONTEXT_STORAGE_WORD_MAX_LENGTH &&
        text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }

/** The date of today in the time zone of the phone, as the pregnancy code of the dose path reads it. */
private fun systemToday(): LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault())

/**
 * Reads every registered preference into an [AimiPreferenceDump]. Never throws.
 *
 * If the list of keys itself cannot be read, the dump is empty and `failed` holds `getAllKeys`.
 *
 * @param today the day the dump is made, for [AIMI_PREGNANCY_DAYS_TO_DUE_KEY].
 */
fun dumpAimiPreferences(preferences: Preferences, today: LocalDate = systemToday()): AimiPreferenceDump {
    val keys = try {
        preferences.getAllKeys()
    } catch (_: Exception) {
        return AimiPreferenceDump(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet(), setOf("getAllKeys"))
    }
    return dumpAimiPreferences(preferences, keys, today)
}

/**
 * Reads the given [keys] into an [AimiPreferenceDump]. Never throws: a key whose read fails goes
 * to `failed` and has no value.
 *
 * Each value is read with the same `get` call the dose path uses for that key type.
 *
 * Not in the dump:
 * - Keys that take an argument ("composed" keys). Only the first part of their name is known, so
 *   they cannot be listed.
 * - Intent keys. They are actions and have no value.
 * - String keys that are not in [AIMI_DUMPED_STRING_KEYS], and any string key marked as a
 *   password or a PIN. Two string keys have their own rule, see [AimiPreferenceDump].
 *
 * @param today the day the dump is made, for [AIMI_PREGNANCY_DAYS_TO_DUE_KEY].
 */
fun dumpAimiPreferences(preferences: Preferences, keys: List<NonPreferenceKey>, today: LocalDate = systemToday()): AimiPreferenceDump {
    val reader = PreferenceDumpReader(preferences, today)
    for (key in keys) {
        try {
            reader.read(key)
        } catch (_: Exception) {
            reader.failed += key.key
        }
    }
    return AimiPreferenceDump(reader.booleans, reader.ints, reader.longs, reader.doubles, reader.strings, reader.unset, reader.failed)
}

/** Collects the values of one dump. [read] may throw; the caller turns that into a `failed` entry. */
private class PreferenceDumpReader(private val preferences: Preferences, private val today: LocalDate) {

    val booleans = mutableMapOf<String, Boolean>()
    val ints = mutableMapOf<String, Int>()
    val longs = mutableMapOf<String, Long>()
    val doubles = mutableMapOf<String, Double>()
    val strings = mutableMapOf<String, String>()
    val unset = mutableSetOf<String>()
    val failed = mutableSetOf<String>()

    /**
     * Both reads are done by the caller before this runs, so a key whose `getIfExists` throws
     * leaves no half record behind.
     */
    private fun <T> keep(into: MutableMap<String, T>, name: String, value: T, stored: Boolean) {
        into[name] = value
        if (!stored) unset += name
    }

    /**
     * Keeps the number of days from [today] to the due date and never the date text. The text is
     * parsed with the same call as in the dose path (`applyGestationalAutopilot`), and the days
     * are counted as `GestationalAutopilot.calculateState` counts them.
     *
     * An empty text is kept as it is, in [strings]: it tells no date, and the dose path has its own
     * branch for it ("no due date"), so a replay must be able to tell it from a text that is not a
     * date. Keeps nothing when the text is not empty and not a date.
     */
    private fun keepDueDate(key: StringPreferenceKey) {
        val dueDateText = preferences.get(key)
        if (dueDateText.isEmpty()) {
            keep(strings, key.key, dueDateText, preferences.getIfExists(key) != null)
            return
        }
        val dueDate = try {
            LocalDate.parse(dueDateText)
        } catch (_: Exception) {
            return
        }
        ints[AIMI_PREGNANCY_DAYS_TO_DUE_KEY] = today.daysUntil(dueDate)
    }

    /** Keeps the stored context list without its free text, or nothing when it cannot be read as a list. */
    private fun keepContextStorage(key: StringPreferenceKey) {
        val cleaned = contextStorageWithoutFreeText(preferences.get(key)) ?: return
        keep(strings, key.key, cleaned, preferences.getIfExists(key) != null)
    }

    /** The order matters: a preference key is also a non-preference key, and has its own `get`. */
    fun read(key: NonPreferenceKey) {
        val name = key.key
        when (key) {
            is ComposedKey             -> return
            is IntentPreferenceKey     -> return
            is BooleanPreferenceKey    -> keep(booleans, name, preferences.get(key), preferences.getIfExists(key) != null)
            is BooleanNonPreferenceKey -> keep(booleans, name, preferences.get(key), preferences.getIfExists(key) != null)
            is IntPreferenceKey        -> keep(ints, name, preferences.get(key), preferences.getIfExists(key) != null)
            is IntNonPreferenceKey     -> keep(ints, name, preferences.get(key), preferences.getIfExists(key) != null)
            is LongPreferenceKey       -> keep(longs, name, preferences.get(key), preferences.getIfExists(key) != null)
            is LongNonPreferenceKey    -> keep(longs, name, preferences.get(key), preferences.getIfExists(key) != null)
            is UnitDoublePreferenceKey -> keep(doubles, name, preferences.get(key), preferences.getIfExists(key) != null)
            is DoublePreferenceKey     -> keep(doubles, name, preferences.get(key), preferences.getIfExists(key) != null)
            // There is no `getIfExists` for a double that is not a preference.
            is DoubleNonPreferenceKey  -> keep(doubles, name, preferences.get(key), stored = true)

            is StringPreferenceKey     -> when {
                name == AimiStringKey.PregnancyDueDateString.key                -> keepDueDate(key)
                name == StringKey.OApsAIMIContextStorage.key                    -> keepContextStorage(key)
                name !in AIMI_DUMPED_STRING_KEYS || key.isPassword || key.isPin -> return
                else                                                            -> keep(strings, name, preferences.get(key), preferences.getIfExists(key) != null)
            }

            is StringNonPreferenceKey  -> {
                if (name !in AIMI_DUMPED_STRING_KEYS) return
                keep(strings, name, preferences.get(key), preferences.getIfExists(key) != null)
            }

            else                       -> failed += name
        }
    }
}

/**
 * What a tick changed: only the keys that differ between [before] and [after].
 *
 * - A value map holds a key when its value in [after] is new or different, or when the key had no
 *   stored value before and has one now. The value is the one in [after].
 * - `unset` holds the keys that had a stored value before and have none now.
 * - `failed` holds the keys that could be read before and not after.
 *
 * Doubles are compared as stored numbers, not by IEEE rules: NaN is equal to NaN, and 0.0 is not
 * equal to -0.0. So a NaN that stays NaN is not reported as a change.
 */
fun preferenceEffects(before: AimiPreferenceDump, after: AimiPreferenceDump): AimiPreferenceDump {
    val newlyStored = before.unset - after.unset
    return AimiPreferenceDump(
        booleans = changedValues(before.booleans, after.booleans, newlyStored),
        ints = changedValues(before.ints, after.ints, newlyStored),
        longs = changedValues(before.longs, after.longs, newlyStored),
        doubles = changedValues(before.doubles, after.doubles, newlyStored),
        strings = changedValues(before.strings, after.strings, newlyStored),
        unset = after.unset - before.unset,
        failed = after.failed - before.failed
    )
}

/** [T] is generic on purpose: `!=` then uses `equals`, which treats NaN as equal to NaN. */
private fun <T> changedValues(before: Map<String, T>, after: Map<String, T>, newlyStored: Set<String>): Map<String, T> =
    after.filter { (name, value) -> name !in before || before[name] != value || name in newlyStored }
