// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Reads and writes `model_registry.json` (spec 4 section 2.1 and 2.2) as a plain JSON tree.
 *
 * The module has the kotlinx JSON library but not the serialization compiler plugin, so the tree is
 * built by hand: no build change is needed.
 *
 * Reading is strict: a missing required field, a wrong type, an unknown enum name, a format version
 * other than [FORMAT_VERSION], or a registry that breaks a rule ([ModelRegistry.problems]) gives
 * null. A null registry means no model of the host is served, and the host keeps its fallback
 * (TFLite for AIMI). Unknown extra fields are ignored. Never throws.
 */
object ModelRegistryJson {

    /** Spec 4 section 2.1: `registryFormatVersion = 1`. */
    const val FORMAT_VERSION = 1

    private val json = Json { prettyPrint = true }

    fun encode(registry: ModelRegistry): String = json.encodeToString(JsonElement.serializer(), toTree(registry))

    fun decode(text: String?): ModelRegistry? {
        if (text.isNullOrBlank()) return null
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            fromTree(root)?.takeIf { it.problems().isEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun toTree(r: ModelRegistry): JsonObject = buildJsonObject {
        put("registryFormatVersion", FORMAT_VERSION)
        put("hostId", r.hostId)
        put("headMode", r.headMode.name)
        put("models", buildJsonArray { r.models.forEach { add(entryTree(it)) } })
    }

    private fun entryTree(m: ModelEntry): JsonObject = buildJsonObject {
        put("modelId", m.modelId)
        put("hostId", m.hostId)
        put("headMode", m.headMode.name)
        put("schemaId", m.schemaId)
        put("modelVersion", m.modelVersion)
        put("formatVersion", m.formatVersion)
        put("trainingRunId", m.trainingRunId)
        put("datasetFingerprint", m.datasetFingerprint)
        put("artifactFileName", m.artifactFileName)
        put("artifactSha256", m.artifactSha256)
        put("artifactSizeBytes", m.artifactSizeBytes)
        put("blockMask", m.blockMask)
        put("stepsMissingPermille", m.stepsMissingPermille)
        put("parentModelId", m.parentModelId)
        put("state", m.state.name)
        put("decisionCode", m.decisionCode.name)
        put("decisionBy", m.decisionBy.name)
        put("decisionDetail", m.decisionDetail)
        put("createdAtMs", m.createdAtMs)
        put("shadowStartedAtMs", m.shadowStartedAtMs)
        put("readyAtMs", m.readyAtMs)
        put("activatedAtMs", m.activatedAtMs)
        put("retiredAtMs", m.retiredAtMs)
        put("artifactDeletedAtMs", m.artifactDeletedAtMs)
        put("inRing", m.inRing)
        put("liveVetoEvents", m.liveVetoEvents)
        put("author", m.author)
        put("firstUserActivationMs", m.firstUserActivationMs)
        put("safetyStoppedAtMs", m.safetyStoppedAtMs)
        put("shadowEvidence", m.shadowEvidence?.let { evidenceTree(it) } ?: JsonNull)
    }

    private fun evidenceTree(e: ShadowEvidence): JsonObject = buildJsonObject {
        put("fromMs", e.fromMs)
        put("toMs", e.toMs)
        put("predictions", e.predictions)
        put("modelMaeU", e.modelMaeU)
        put("tfliteMaeU", e.tfliteMaeU)
        put("recordedAtMs", e.recordedAtMs)
        put("hypoSetTicks", e.hypo.hypoSetTicks)
        put("vetoEvents", e.hypo.vetoEvents)
        put("maxExcessU", e.hypo.maxExcessU?.takeIf { it.isFinite() })
        put("worstTickMs", e.hypo.worstTickMs)
    }

    private fun fromTree(root: JsonObject): ModelRegistry? {
        if (root.reqInt("registryFormatVersion") != FORMAT_VERSION) return null
        val hostId = root.reqString("hostId") ?: return null
        val headMode = root.reqEnum<HeadMode>("headMode") ?: return null
        val array = root["models"] as? JsonArray ?: return null
        val models = array.map { (it as? JsonObject)?.let(::entryFromTree) ?: return null }
        return ModelRegistry(hostId = hostId, headMode = headMode, models = models)
    }

    private fun entryFromTree(o: JsonObject): ModelEntry? {
        val evidenceElement = o["shadowEvidence"]
        val evidence = when (evidenceElement) {
            null, is JsonNull -> null
            is JsonObject -> evidenceFromTree(evidenceElement) ?: return null
            else -> return null
        }
        return ModelEntry(
            modelId = o.reqString("modelId") ?: return null,
            hostId = o.reqString("hostId") ?: return null,
            headMode = o.reqEnum<HeadMode>("headMode") ?: return null,
            schemaId = o.reqString("schemaId") ?: return null,
            modelVersion = o.reqLong("modelVersion") ?: return null,
            formatVersion = o.reqInt("formatVersion") ?: return null,
            trainingRunId = o.reqString("trainingRunId") ?: return null,
            datasetFingerprint = o.reqString("datasetFingerprint") ?: return null,
            artifactFileName = o.reqString("artifactFileName") ?: return null,
            artifactSha256 = o.reqString("artifactSha256") ?: return null,
            artifactSizeBytes = o.reqLong("artifactSizeBytes") ?: return null,
            blockMask = o.reqInt("blockMask") ?: return null,
            stepsMissingPermille = o.reqInt("stepsMissingPermille") ?: return null,
            parentModelId = (o.optString("parentModelId") ?: return null).value,
            state = o.reqEnum<ModelState>("state") ?: return null,
            decisionCode = o.reqEnum<DecisionCode>("decisionCode") ?: return null,
            decisionBy = o.reqEnum<DecisionBy>("decisionBy") ?: return null,
            decisionDetail = (o.optString("decisionDetail") ?: return null).value,
            createdAtMs = o.reqLong("createdAtMs") ?: return null,
            shadowStartedAtMs = (o.optLong("shadowStartedAtMs") ?: return null).value,
            readyAtMs = (o.optLong("readyAtMs") ?: return null).value,
            activatedAtMs = (o.optLong("activatedAtMs") ?: return null).value,
            retiredAtMs = (o.optLong("retiredAtMs") ?: return null).value,
            artifactDeletedAtMs = (o.optLong("artifactDeletedAtMs") ?: return null).value,
            inRing = o.reqBoolean("inRing") ?: return null,
            shadowEvidence = evidence,
            liveVetoEvents = o.reqInt("liveVetoEvents") ?: return null,
            author = o.reqString("author") ?: return null,
            firstUserActivationMs = (o.optLong("firstUserActivationMs") ?: return null).value,
            safetyStoppedAtMs = (o.optLong("safetyStoppedAtMs") ?: return null).value,
        )
    }

    private fun evidenceFromTree(o: JsonObject): ShadowEvidence? = ShadowEvidence(
        fromMs = o.reqLong("fromMs") ?: return null,
        toMs = o.reqLong("toMs") ?: return null,
        predictions = o.reqInt("predictions") ?: return null,
        modelMaeU = o.reqDouble("modelMaeU") ?: return null,
        tfliteMaeU = o.reqDouble("tfliteMaeU") ?: return null,
        hypo = HypoVetoSummary(
            hypoSetTicks = o.reqInt("hypoSetTicks") ?: return null,
            vetoEvents = o.reqInt("vetoEvents") ?: return null,
            maxExcessU = (o.optDouble("maxExcessU") ?: return null).value,
            worstTickMs = (o.optLong("worstTickMs") ?: return null).value,
        ),
        recordedAtMs = o.reqLong("recordedAtMs") ?: return null,
    )

    // A present, non-null, non-string primitive.
    private fun JsonObject.number(key: String): JsonPrimitive? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }

    private fun JsonObject.reqString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    private fun JsonObject.reqLong(key: String): Long? = number(key)?.longOrNull

    private fun JsonObject.reqInt(key: String): Int? = number(key)?.intOrNull

    private fun JsonObject.reqDouble(key: String): Double? = number(key)?.doubleOrNull

    private fun JsonObject.reqBoolean(key: String): Boolean? = number(key)?.booleanOrNull

    private inline fun <reified T : Enum<T>> JsonObject.reqEnum(key: String): T? {
        val name = reqString(key) ?: return null
        return enumValues<T>().firstOrNull { it.name == name }
    }

    /**
     * An optional field. The outer null means "broken" (wrong type), the inner value is the field.
     * A missing field or JSON null gives `Optional(null)`.
     */
    private fun JsonObject.optString(key: String): Optional<String>? = when (val e = this[key]) {
        null, is JsonNull -> Optional(null)
        is JsonPrimitive -> if (e.isString) Optional(e.content) else null
        else -> null
    }

    private fun JsonObject.optLong(key: String): Optional<Long>? = when (val e = this[key]) {
        null, is JsonNull -> Optional(null)
        is JsonPrimitive -> if (!e.isString) e.longOrNull?.let { Optional(it) } else null
        else -> null
    }

    private fun JsonObject.optDouble(key: String): Optional<Double>? = when (val e = this[key]) {
        null, is JsonNull -> Optional(null)
        is JsonPrimitive -> if (!e.isString) e.doubleOrNull?.let { Optional(it) } else null
        else -> null
    }

    private class Optional<T>(val value: T?)
}
