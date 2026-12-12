// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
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
 * (the UAM model for AIMI). Unknown extra fields are ignored. Never throws.
 *
 * The RESIDUAL fields `trainingReference` and `residualEvidence` came later: a file without them is
 * still read (both null), and they are written only when they have a value. The `shadowEvidence`
 * field of the VALUE models (before spec 7 D7-18) is no longer written; an old file that has it
 * (always `null` for a RESIDUAL model) is still read, the field is ignored.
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

    /**
     * The registry to use in place of an obsolete file of [hostId], or null when [text] is not one.
     *
     * A file is obsolete when it is a registry of [hostId] in format [FORMAT_VERSION] whose head mode
     * is not the head mode the host takes now ([HostModelKind.headModeOf]). This is the AIMI
     * registry written for VALUE models before decision D7-18 of spec 7. Such a file can never pass
     * [ModelRegistry.problems] again, so [decode] gives null for it, and a null registry would block
     * the training of the host for ever (nothing can be written over a file that is not read).
     *
     * The answer is the empty registry of the host ([ModelRegistry.empty]): the old records are
     * dropped and none of their models is ever served. Their files stay in the folder as orphan
     * files ([RegistryFiles.orphanFiles]), never loaded. The first write replaces the old file. Only
     * the head mode makes a file obsolete: a file that is broken in any other way stays unread.
     */
    fun decodeObsolete(text: String?, hostId: String): ModelRegistry? {
        if (text.isNullOrBlank()) return null
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            if (root.reqInt("registryFormatVersion") != FORMAT_VERSION) return null
            if (root.reqString("hostId") != hostId) return null
            val fileMode = root.reqEnum<HeadMode>("headMode") ?: return null
            val hostMode = HostModelKind.headModeOf(hostId) ?: return null
            if (fileMode == hostMode) null else ModelRegistry.empty(hostId)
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
        m.trainingReference?.let { put("trainingReference", referenceTree(it)) }
        m.residualEvidence?.let { put("residualEvidence", residualEvidenceTree(it)) }
    }

    private fun referenceTree(r: ResidualTrainingReference): JsonObject = buildJsonObject {
        put("medianLabelU", r.medianLabelU)
        put("meanLabelU", r.meanLabelU)
    }

    private fun residualEvidenceTree(e: ResidualShadowEvidence): JsonObject = buildJsonObject {
        put("fromMs", e.fromMs)
        put("toMs", e.toMs)
        put("predictions", e.predictions)
        put("modelMaeU", e.modelMaeU)
        put("constantMaeU", e.constantMaeU)
        put("modelRmseU", e.modelRmseU)
        put("constantRmseU", e.constantRmseU)
        put("recordedAtMs", e.recordedAtMs)
        hypoFields(e.hypo)
    }

    private fun JsonObjectBuilder.hypoFields(h: HypoVetoSummary) {
        put("hypoSetTicks", h.hypoSetTicks)
        put("vetoEvents", h.vetoEvents)
        put("maxExcessU", h.maxExcessU?.takeIf { it.isFinite() })
        put("worstTickMs", h.worstTickMs)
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
        val reference = (o.optObject("trainingReference") ?: return null).value?.let { referenceFromTree(it) ?: return null }
        val residualEvidence = (o.optObject("residualEvidence") ?: return null).value?.let { residualEvidenceFromTree(it) ?: return null }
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
            liveVetoEvents = o.reqInt("liveVetoEvents") ?: return null,
            author = o.reqString("author") ?: return null,
            firstUserActivationMs = (o.optLong("firstUserActivationMs") ?: return null).value,
            safetyStoppedAtMs = (o.optLong("safetyStoppedAtMs") ?: return null).value,
            trainingReference = reference,
            residualEvidence = residualEvidence,
        )
    }

    private fun referenceFromTree(o: JsonObject): ResidualTrainingReference? = ResidualTrainingReference(
        medianLabelU = o.reqDouble("medianLabelU") ?: return null,
        meanLabelU = o.reqDouble("meanLabelU") ?: return null,
    )

    private fun residualEvidenceFromTree(o: JsonObject): ResidualShadowEvidence? = ResidualShadowEvidence(
        fromMs = o.reqLong("fromMs") ?: return null,
        toMs = o.reqLong("toMs") ?: return null,
        predictions = o.reqInt("predictions") ?: return null,
        modelMaeU = o.reqDouble("modelMaeU") ?: return null,
        constantMaeU = o.reqDouble("constantMaeU") ?: return null,
        modelRmseU = o.reqDouble("modelRmseU") ?: return null,
        constantRmseU = o.reqDouble("constantRmseU") ?: return null,
        hypo = hypoFromTree(o) ?: return null,
        recordedAtMs = o.reqLong("recordedAtMs") ?: return null,
    )

    private fun hypoFromTree(o: JsonObject): HypoVetoSummary? = HypoVetoSummary(
        hypoSetTicks = o.reqInt("hypoSetTicks") ?: return null,
        vetoEvents = o.reqInt("vetoEvents") ?: return null,
        maxExcessU = (o.optDouble("maxExcessU") ?: return null).value,
        worstTickMs = (o.optLong("worstTickMs") ?: return null).value,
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

    private fun JsonObject.optObject(key: String): Optional<JsonObject>? = when (val e = this[key]) {
        null, is JsonNull -> Optional(null)
        is JsonObject -> Optional(e)
        else -> null
    }

    private class Optional<T>(val value: T?)
}
