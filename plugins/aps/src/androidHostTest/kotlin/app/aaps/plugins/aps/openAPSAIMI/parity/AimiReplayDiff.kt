package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What differs between one recorded tick and its replay.
 *
 * @property safeHold the reason text of the replayed result when the replayed tick ended in a
 * safe hold and the recorded tick did not, else null. A safe hold means the tick threw.
 * @property resultDifferences the fields of the result that differ, numbers and flags. Each
 * entry is `field: recorded | replayed`.
 * @property textDifferences the same for the text fields of the result ([AimiReplayDiff.TEXT_FIELDS]).
 * This is a lower class of difference: the dose is the same when only a text differs.
 * @property preferenceEffectDifferences preference writes that differ, `key: recorded | replayed`.
 * @property persistenceEffectDifferences what differs between the two lists of database writes.
 * @property tickEffectDifferences what differs between the effects the recorded tick gave back
 * (`AimiReplayCapture.tickEffects`) and the effects the replayed tick gave back: their kinds, their
 * order and their content, see [AimiReplayDiff.tickEffectDifferences].
 * @property uamCallDifferences what differs between the calls the recorded tick made to the UAM model
 * and the calls of the replayed tick: the features it asked with, and the number of calls. The
 * replayed tick gets the recorded answers, so a difference here says the tick asked another question.
 * @property sideEffectDifferences what differs between the two lists of calls to notifications,
 * alarms and reports. The capture does not hold these: the rig notes them on both sides.
 * @property unrecordedPreferenceReads names the preferences had no recorded answer for.
 * @property unrecordedReads database and calculator reads the capture had no answer for.
 * @property unusedReads the recorded database and calculator reads the replay did not ask for, each as `seam.method`.
 * @property clockReadsRecorded number of wall-clock reads in the capture.
 * @property clockReadsReplayed number of wall-clock reads of the replayed tick, on the tick thread.
 * @property extraClockReads wall-clock reads the replayed tick made after the recorded list ran out.
 * @property otherThreadClockReads wall-clock reads other threads made during the replayed tick. They
 * get the system clock, not a recorded value.
 * @property dateUtilReadsRecorded number of `DateUtil.now()` values in the capture: the reads the
 * recorded tick made through the `dateUtil` of the engine.
 * @property dateUtilReadsReplayed number of such reads of the replayed tick, on the tick thread.
 * @property extraDateUtilReads such reads the replayed tick made after the recorded list ran out.
 * @property otherThreadDateUtilReads reads other threads made through the `dateUtil` of the engine
 * during the replayed tick. They get the time of the tick, not a recorded value.
 * @property dateUtilNowReads how often the collaborators of the engine asked their own
 * `DateUtil.now()` during the replayed tick. These reads are not recorded. The rig answers them
 * with the time of the tick.
 * @property notes what the rig could not give back as it was recorded (caches, arguments).
 */
internal class AimiTickDiff(
    val tickIndex: Int,
    val safeHold: String?,
    val resultDifferences: List<String>,
    val textDifferences: List<String>,
    val preferenceEffectDifferences: List<String>,
    val persistenceEffectDifferences: List<String>,
    val tickEffectDifferences: List<String>,
    val uamCallDifferences: List<String>,
    val sideEffectDifferences: List<String>,
    val unrecordedPreferenceReads: List<String>,
    val unrecordedReads: List<AimiUnrecordedRead>,
    val unusedReads: List<String>,
    val clockReadsRecorded: Int,
    val clockReadsReplayed: Int,
    val extraClockReads: Int,
    val otherThreadClockReads: Int,
    val dateUtilReadsRecorded: Int,
    val dateUtilReadsReplayed: Int,
    val extraDateUtilReads: Int,
    val otherThreadDateUtilReads: Int,
    val dateUtilNowReads: Int,
    val notes: List<String>,
) {

    /** True when the replayed tick gave the same result, the same effects and the same writes, asked the UAM model the same questions, and asked for nothing that was not recorded. */
    val exact: Boolean
        get() = resultDifferences.isEmpty() && textDifferences.isEmpty() && preferenceEffectDifferences.isEmpty() &&
            persistenceEffectDifferences.isEmpty() && tickEffectDifferences.isEmpty() && uamCallDifferences.isEmpty() && sideEffectDifferences.isEmpty() && unrecordedPreferenceReads.isEmpty() &&
            unrecordedReads.isEmpty() && clockReadsRecorded == clockReadsReplayed && dateUtilReadsRecorded == dateUtilReadsReplayed

    /** The name of the first result field that differs: a number field when there is one, else a text field. Null when none differs. */
    val firstDifferentField: String?
        get() = (resultDifferences.firstOrNull() ?: textDifferences.firstOrNull())?.substringBefore(':')
}

/** Compares a recorded tick with its replay. See [compare]. */
internal object AimiReplayDiff {

    /** The fields of the result that hold text for a person. They are compared apart from the numbers. */
    val TEXT_FIELDS: Set<String> = setOf("reason", "consoleLog", "consoleError", "aimilog")

    private const val SAFE_HOLD_PREFIX = "AIMI safe hold"

    private val EFFECT_KIND_NAMES: Map<Int, String> = mapOf(
        AimiTickEffect.KIND_RECORD to "Record",
        AimiTickEffect.KIND_NOTIFY to "Notify",
        AimiTickEffect.KIND_DISMISS to "Dismiss",
        AimiTickEffect.KIND_DB_COMMAND to "DbCommand",
        AimiTickEffect.KIND_ACK to "Ack",
        AimiTickEffect.KIND_SETTINGS_OVERLAY to "SettingsOverlay",
        AimiTickEffect.KIND_REQUEST to "Request",
        AimiTickEffect.KIND_PUBLISH to "Publish",
    )

    /** The fields of the content of an effect that name it, see `AimiTickEffect`. An effect has one of them. */
    private val EFFECT_NAME_FIELDS: List<String> = listOf("stream", "id", "command", "key", "name", "topic")

    /** The result as JSON of the replay format. */
    fun resultJson(result: RT): JsonElement = replayJsonElement(RT.serializer(), result)

    private fun leafText(element: JsonElement?): String =
        when (element) {
            null             -> "(absent)"
            is JsonPrimitive -> if (element.isString) "\"${element.content}\"" else element.content
            else             -> element.toString()
        }

    /**
     * Adds one line to [into] for every leaf that differs under [path].
     *
     * Two numbers are the same when their JSON texts are the same. Both sides are written by the
     * same code, which writes a `Double` as the shortest text that reads back to the same bits. So
     * this is a comparison of the raw bits, with two wanted exceptions: every NaN is the same as
     * every other NaN, because all are written as `NaN`, and `0.0` is not the same as `-0.0`.
     */
    private fun leafDifferences(path: String, recorded: JsonElement?, replayed: JsonElement?, into: MutableList<String>) {
        when {
            recorded is JsonObject && replayed is JsonObject -> {
                for (key in recorded.keys + replayed.keys) leafDifferences(if (path.isEmpty()) key else "$path.$key", recorded[key], replayed[key], into)
            }

            recorded is JsonArray && replayed is JsonArray   -> {
                for (index in 0 until maxOf(recorded.size, replayed.size)) {
                    leafDifferences("$path[$index]", recorded.getOrNull(index), replayed.getOrNull(index), into)
                }
            }

            recorded != replayed                             -> into += "$path: ${leafText(recorded)} | ${leafText(replayed)}"
        }
    }

    /**
     * The differences between two results, as a pair: first the number and flag fields, then the
     * text fields. Each entry is `field: first | second`.
     */
    fun resultDifferences(recorded: JsonElement, replayed: JsonElement): Pair<List<String>, List<String>> {
        val all = mutableListOf<String>()
        leafDifferences("", recorded, replayed, all)
        return all.partition { line -> line.substringBefore(':').substringBefore('.').substringBefore('[') !in TEXT_FIELDS }
    }

    private fun reasonOf(result: JsonElement): String = ((result as? JsonObject)?.get("reason") as? JsonPrimitive)?.content ?: ""

    /** The preference values a recorded tick changed, as text, by the name of the key. */
    private fun recordedPreferenceEffects(capture: AimiReplayCapture): Map<String, String> {
        val effects = preferenceEffects(capture.preferencesBefore, capture.preferencesAfter)
        return (effects.booleans + effects.ints + effects.longs + effects.doubles + effects.strings).mapValues { (_, value) -> value.toString() }
    }

    /**
     * The preference values a replayed tick changed: for each key its last write, left out when
     * the write gave the key the value it had before the tick, as `preferenceEffects` leaves it out.
     */
    private fun replayedPreferenceEffects(capture: AimiReplayCapture, preferences: ReplayPreferences): Map<String, String> {
        val before = capture.preferencesBefore
        val valuesBefore: Map<String, Any> = before.booleans + before.ints + before.longs + before.doubles + before.strings
        val lastWrites = linkedMapOf<String, Any>()
        for (write in preferences.writes) {
            lastWrites[write.key] = when (write) {
                is ReplayWrite.OfBoolean -> write.value
                is ReplayWrite.OfInt     -> write.value
                is ReplayWrite.OfLong    -> write.value
                is ReplayWrite.OfDouble  -> write.value
                is ReplayWrite.OfString  -> write.value
            }
        }
        return lastWrites.filter { (name, value) -> name in before.unset || valuesBefore[name] != value }.mapValues { (_, value) -> value.toString() }
    }

    private fun mapDifferences(recorded: Map<String, String>, replayed: Map<String, String>): List<String> =
        (recorded.keys + replayed.keys).sorted().filter { recorded[it] != replayed[it] }
            .map { name -> "$name: ${recorded[name] ?: "(no write)"} | ${replayed[name] ?: "(no write)"}" }

    private fun <T> listDifferences(what: String, recorded: List<T>, replayed: List<T>): List<String> {
        if (recorded == replayed) return emptyList()
        val position = recorded.zip(replayed).indexOfFirst { (first, second) -> first != second }
        val detail = if (position >= 0) "first difference at position $position: ${recorded[position]} | ${replayed[position]}" else "one list is the start of the other"
        return listOf("$what: ${recorded.size} recorded, ${replayed.size} replayed, $detail")
    }

    /** The kind of [effect] and the name inside it (its stream, id, command, key, name or topic), for example `Record report.tick`. */
    private fun effectLabel(effect: AimiTickEffectWire): String {
        val kind = EFFECT_KIND_NAMES[effect.kind] ?: "kind ${effect.kind}"
        val name = EFFECT_NAME_FIELDS.firstNotNullOfOrNull { field -> (effect.body[field] as? JsonPrimitive)?.content }
        return if (name == null) kind else "$kind $name"
    }

    /**
     * What differs between two lists of effects of a tick. Empty when the lists are the same: the
     * same effects with the same content, in the same order.
     *
     * The effects are put together by their label ([effectLabel]). A label with another number of
     * effects on the two sides gives one line with both numbers. A label with the same number gives
     * one line for every value that differs, each as `label#position.field: recorded | replayed`.
     * When only the order differs, one line says so.
     */
    fun tickEffectDifferences(recorded: List<AimiTickEffectWire>, replayed: List<AimiTickEffectWire>): List<String> {
        if (recorded == replayed) return emptyList()
        val recordedByLabel = recorded.groupBy { effectLabel(it) }
        val replayedByLabel = replayed.groupBy { effectLabel(it) }
        val lines = mutableListOf<String>()
        for (label in recordedByLabel.keys + replayedByLabel.keys) {
            val first = recordedByLabel[label].orEmpty()
            val second = replayedByLabel[label].orEmpty()
            if (first.size != second.size) {
                lines += "$label: ${first.size} recorded | ${second.size} replayed"
                continue
            }
            for (position in first.indices) {
                if (first[position].version != second[position].version) lines += "$label#$position.version: ${first[position].version} | ${second[position].version}"
                leafDifferences("$label#$position", first[position].body, second[position].body, lines)
            }
        }
        if (lines.isEmpty()) lines += "the order of the effects differs"
        return lines
    }

    /**
     * Compares the recorded tick [capture] with its replay [replayed].
     *
     * @param recordedSideEffects the calls to notifications, alarms and reports the rig noted
     * while it recorded the tick.
     */
    fun compare(capture: AimiReplayCapture, replayed: AimiReplayedTick, recordedSideEffects: List<String>): AimiTickDiff {
        val recordedResult = resultJson(capture.result)
        val (numbers, texts) = resultDifferences(recordedResult, replayed.result)
        val replayedReason = reasonOf(replayed.result)
        val safeHold = replayedReason.takeIf { it.startsWith(SAFE_HOLD_PREFIX) && !reasonOf(recordedResult).startsWith(SAFE_HOLD_PREFIX) }
        return AimiTickDiff(
            tickIndex = capture.tickIndex,
            safeHold = safeHold,
            resultDifferences = numbers,
            textDifferences = texts,
            preferenceEffectDifferences = mapDifferences(recordedPreferenceEffects(capture), replayedPreferenceEffects(capture, replayed.preferences)),
            persistenceEffectDifferences = listDifferences("database writes", capture.effects, replayed.effects),
            tickEffectDifferences = tickEffectDifferences(capture.tickEffects, replayed.tickEffects),
            uamCallDifferences = replayed.uamCallDifferences,
            sideEffectDifferences = listDifferences("side effects", recordedSideEffects, replayed.sideEffects),
            unrecordedPreferenceReads = replayed.preferences.unrecorded.distinct().sorted(),
            unrecordedReads = replayed.unrecordedReads,
            unusedReads = replayed.unusedReads,
            clockReadsRecorded = capture.clockReads.size,
            clockReadsReplayed = replayed.clockReads,
            extraClockReads = replayed.extraClockReads,
            otherThreadClockReads = replayed.otherThreadClockReads,
            dateUtilReadsRecorded = capture.dateUtilReads.size,
            dateUtilReadsReplayed = replayed.dateUtilReads,
            extraDateUtilReads = replayed.extraDateUtilReads,
            otherThreadDateUtilReads = replayed.otherThreadDateUtilReads,
            dateUtilNowReads = replayed.dateUtilNowReads,
            notes = replayed.argumentNotes + replayed.cacheNotes,
        )
    }

}
