// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Reads the stored JSON as a plain tree. A field that is missing is "absent", never an error, so an
 * old row written by an older build can still be read (spec 1 section 7, H2). Broken JSON gives null.
 *
 * The production writer may store `NaN` and `Infinity` (`allowSpecialFloatingPointValues`); they are
 * read here and then treated as absent by [finiteDouble].
 */
internal object ApsJson {

    // Lenient: the unquoted NaN and Infinity of old rows must not fail the whole row.
    private val json = Json { isLenient = true }

    /** The JSON object of [text], or null when [text] is null, blank, not JSON or not an object. */
    fun objectOf(text: String?): JsonObject? {
        if (text.isNullOrBlank()) return null
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    /** The JSON array of [text], or null. */
    fun arrayOf(text: String?): JsonArray? {
        if (text.isNullOrBlank()) return null
        return try {
            json.parseToJsonElement(text) as? JsonArray
        } catch (_: Exception) {
            null
        }
    }
}

/** True when the field exists and is not JSON null. */
internal fun JsonObject.has(key: String): Boolean = this[key].let { it != null && it !is JsonNull }

/** The number of [key], or null when it is missing, not a number, NaN or infinite. */
internal fun JsonObject.finiteDouble(key: String): Double? = this[key].finiteDouble()

/** Same as [finiteDouble], but a NaN or an infinite value is returned as it is (for filter F9). */
internal fun JsonObject.rawDouble(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

internal fun JsonElement?.finiteDouble(): Double? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

internal fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** A list of numbers (a prediction curve). Null when missing. A point that is not a finite number is null in the list. */
internal fun JsonObject.numberList(key: String): List<Double?>? = (this[key] as? JsonArray)?.map { it.finiteDouble() }

/** A list of texts (a log). Null when missing. */
internal fun JsonObject.textList(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
