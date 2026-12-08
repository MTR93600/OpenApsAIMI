package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoPreferenceKeys
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What one tick of a scenario did, read from its result alone.
 *
 * @property markers the tags in the reason and in the console log: every word in capital letters
 * with an underscore in it, like `PHYSIO_RT` or `SMB_SWITCH_OFF`. The stages, guards and decisions
 * of the tick write such tags, so this is the list of what the tick went through.
 */
internal class AimiTickEvidence(result: JsonElement) {

    private val fields = result as JsonObject

    private fun number(name: String): Double? = (fields[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull

    val units: Double? = number("units")
    val rate: Double? = number("rate")
    val duration: Int? = (fields["duration"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull
    val eventualBg: Double? = number("eventualBG")
    val targetBg: Double? = number("targetBG")
    val cob: Double? = number("COB")
    val sensitivity: Double? = number("variable_sens")
    val reason: String = (fields["reason"] as? JsonPrimitive)?.content ?: ""
    val consoleLog: List<String> = (fields["consoleLog"] as? JsonArray)?.map { (it as JsonPrimitive).content } ?: emptyList()
    val markers: Set<String> = (consoleLog + reason).flatMap { line -> MARKER.findAll(line).map { it.value } }.toSortedSet()

    /** True when the tick asked for a micro bolus. */
    val smb: Boolean
        get() = (units ?: 0.0) > 0.0

    /** True when the tick asked for a temp basal, of any rate. */
    val tempBasal: Boolean
        get() = rate != null && (duration ?: 0) > 0

    /** True when the tick asked for a temp basal of zero. */
    val zeroTemp: Boolean
        get() = tempBasal && rate == 0.0

    /** True when the reason or one line of the console log holds [text]. */
    fun says(text: String): Boolean = reason.contains(text) || consoleLog.any { it.contains(text) }

    private companion object {

        val MARKER = Regex("\\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\\b")
    }
}

/** What every tick of one scenario did. See [AimiTickEvidence]. */
internal class AimiScenarioEvidence(val scenario: AimiReplayScenario, session: AimiRigSession) {

    val ticks: List<AimiTickEvidence> = session.results.map { AimiTickEvidence(it) }

    /** Per tick, the full result as JSON. */
    val results: List<JsonElement> = session.results

    /** Per tick, the glucose status the tick got: the one of the scenario, or the one the rig made from the table. */
    val statuses: List<GlucoseStatusAIMI> = session.glucoseStatuses

    /** Per tick, the preference writes the tick thread made, each as the key and the value. */
    val preferenceWrites: List<List<Pair<String, Any?>>> = session.preferenceWrites.map { it.ofTick }

    /** Per tick, the session TPO holds after the tick, as one line of text. */
    val tpoSessions: List<String> = session.tpoSessions

    /** Per tick, the calls to notifications, alarms and reports, then the lines the tick gave to the report journal. */
    val sideEffects: List<List<String>> = session.sideEffects

    /** Per tick, the file writes the tick thread made through the storage, in order, see [RigRecordingStorage]. The shell step after the tick is in it. */
    val fileWrites: List<List<String>> = session.fileWrites.map { it.ofTick }

    /** Per tick, the writes the database got from the tick and from the shell that applied its effects, see [AimiRigSession.databaseWrites]. */
    val databaseWrites: List<List<String>> = session.databaseWrites

    /** Per tick, the therapy events those writes really took away, each as its type and its note. */
    val deletedTherapyEvents: List<List<String>> = session.deletedTherapyEvents

    /**
     * What TPO did, as text for a person: per tick the session after the tick, the notifications of
     * TPO, and the writes to the preferences TPO may write. Such a write can also come from another
     * part of the tick.
     */
    fun tpoReport(): String = buildString {
        appendLine("== ${scenario.name} ==")
        ticks.indices.forEach { index ->
            val writes = preferenceWrites[index].filter { (key, _) -> TpoPreferenceKeys.isWhitelisted(key) }
            val calls = sideEffects[index].filter { it.startsWith("TpoNotifications.") }
            appendLine("tick $index: bg=${statuses[index].glucose} delta=${statuses[index].delta} | ${tpoSessions[index]}")
            if (writes.isNotEmpty()) appendLine("    writes: " + writes.joinToString(", ") { (key, value) -> "$key <- $value" })
            if (calls.isNotEmpty()) appendLine("    notifications: " + calls.joinToString(", "))
        }
    }

    /** The markers of all ticks together. */
    val markers: Set<String> = ticks.flatMap { it.markers }.toSortedSet()

    private fun text(value: Double?): String = value?.toString() ?: "-"

    /** The evidence as text for a person: one line per tick, then the markers. */
    fun report(markersOfOtherScenarios: Set<String>): String = buildString {
        appendLine("== ${scenario.name} ==")
        ticks.forEachIndexed { index, tick ->
            val arguments = scenario.ticks[index]
            val status = statuses[index]
            val fit = if (scenario.statusFromTable) " accel=${status.bgAcceleration} deltaPl=${status.deltaPl} deltaPn=${status.deltaPn} r2=${status.corrSqu} band=${status.duraISFminutes}" else ""
            appendLine(
                "tick $index: bg=${status.glucose} delta=${status.delta}$fit mealCOB=${arguments.mealData.mealCOB}" +
                    " | units=${text(tick.units)} rate=${text(tick.rate)} duration=${tick.duration ?: "-"}" +
                    " eventualBG=${text(tick.eventualBg)} targetBG=${text(tick.targetBg)} COB=${text(tick.cob)} variable_sens=${text(tick.sensitivity)}" +
                    " | smb=${tick.smb} tempBasal=${tick.tempBasal} zeroTemp=${tick.zeroTemp}"
            )
            appendLine("    reason: ${tick.reason.replace('\n', ' ').take(REASON_CHARS)}")
        }
        appendLine("SMB on ticks: ${ticks.indices.filter { ticks[it].smb }}, temp basal on ticks: ${ticks.indices.filter { ticks[it].tempBasal }}, zero temp on ticks: ${ticks.indices.filter { ticks[it].zeroTemp }}")
        appendLine("markers only this scenario has: ${(markers - markersOfOtherScenarios).joinToString(" ")}")
        appendLine("all markers (${markers.size}): ${markers.joinToString(" ")}")
    }

    private companion object {

        const val REASON_CHARS = 400
    }
}
