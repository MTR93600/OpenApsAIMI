package app.aaps.plugins.source.libre3.identity

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.libre3.Libre3Log
import app.aaps.plugins.source.libre3.Libre3LogMarkers
import app.aaps.plugins.source.libre3.keys.Libre3RuntimeKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * [Libre3SensorPrefs] as one JSON object in a registered AAPS preference ([Libre3RuntimeKey.SensorState]), as the
 * Eversense driver keeps its state. The preference is in the settings export, so the sensor moves to another phone with
 * an import.
 *
 * The store of the earlier version ([Libre3LegacyStore]) is imported once, when the preference does not exist yet, and
 * deleted at a later start: by then the import is saved, so a crash right after the import cannot lose the pairing.
 *
 * The driver writes from its own coroutine and the NFC scan from another; a write is a read, a change and a write of
 * the whole object, so the store lets one through at a time.
 */
class Libre3PreferenceSensorPrefs(
    legacy: Libre3LegacyStore,
    private val preferences: Preferences,
    private val key: Libre3RuntimeKey = Libre3RuntimeKey.SensorState,
    /** The file of the earlier version that this preference takes over. */
    legacyFileName: String = Libre3SensorStore.prefsFileName()
) : Libre3SensorPrefs {

    private val lock = AapsLock()

    init {
        preferences.registerPreferences(Libre3RuntimeKey.entries)
        if (preferences.getIfExists(key) == null) {
            val imported = legacy.read(legacyFileName).mapValues { (_, value) ->
                when (value) {
                    is String  -> JsonPrimitive(value)
                    is Number  -> JsonPrimitive(value)
                    is Boolean -> JsonPrimitive(value)
                    else       -> JsonNull
                }
            }.filterValues { it != JsonNull }
            preferences.put(key, JsonObject(imported).toString())
            Libre3Log.i("${Libre3LogMarkers.SESSION}: ${key.key} in the preferences, ${imported.size} values from the earlier store")
        }
        // Imported at an earlier start: the old copy of the PIN and the pairing key goes
        else legacy.delete(legacyFileName)
    }

    private fun read(): JsonObject = runCatching { Json.parseToJsonElement(preferences.get(key)).jsonObject }
        .getOrElse { JsonObject(emptyMap()) }

    private fun value(key: String): JsonPrimitive? = lock.withLock { read()[key] as? JsonPrimitive }

    override fun getString(key: String): String? = value(key)?.contentOrNull
    override fun getInt(key: String, defaultValue: Int): Int = value(key)?.intOrNull ?: defaultValue
    override fun getLong(key: String, defaultValue: Long): Long = value(key)?.longOrNull ?: defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = value(key)?.booleanOrNull ?: defaultValue

    /** The preference is written at once; a later read sees it. */
    override fun editAndWait(block: Libre3SensorPrefs.Editor.() -> Unit): Boolean {
        val editor = Editor().apply(block)
        lock.withLock {
            val updated = if (editor.clearAll) mutableMapOf() else read().toMutableMap()
            editor.changes.forEach { (key, value) -> if (value == null) updated.remove(key) else updated[key] = value }
            preferences.put(key, JsonObject(updated).toString())
        }
        return true
    }

    override fun edit(block: Libre3SensorPrefs.Editor.() -> Unit) {
        editAndWait(block)
    }

    private class Editor : Libre3SensorPrefs.Editor {

        val changes = mutableMapOf<String, JsonElement?>()
        var clearAll = false

        override fun putString(key: String, value: String?) {
            changes[key] = value?.let { JsonPrimitive(it) }
        }

        override fun putInt(key: String, value: Int) {
            changes[key] = JsonPrimitive(value)
        }

        override fun putLong(key: String, value: Long) {
            changes[key] = JsonPrimitive(value)
        }

        override fun putBoolean(key: String, value: Boolean) {
            changes[key] = JsonPrimitive(value)
        }

        override fun remove(key: String) {
            changes[key] = null
        }

        override fun clear() {
            clearAll = true
            changes.clear()
        }
    }
}
