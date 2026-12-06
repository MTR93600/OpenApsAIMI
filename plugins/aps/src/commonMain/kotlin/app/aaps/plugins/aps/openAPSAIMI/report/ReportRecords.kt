package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The records the tick gives back for the report journal. This is the tick side: pure functions that make a record
 * from values of the tick. They write nothing and read no clock. The shell gives each record to [ReportJournal.record].
 *
 * There are three streams:
 * - [BOLUS_INTENT] and [MEAL_MODE_START]: the payload is the line of the journal file, field for field.
 * - [HEALTH]: the payload is one count of a technical problem, with the time and the time zone of the tick. The
 *   journal adds the counts up per day and writes the sums.
 */
internal object ReportRecords {

    const val BOLUS_INTENT = "ReportBolusIntent"
    const val MEAL_MODE_START = "ReportMealModeStart"
    const val HEALTH = "ReportHealth"

    /** Every stream of the report journal. */
    val STREAMS: Set<String> = setOf(BOLUS_INTENT, MEAL_MODE_START, HEALTH)

    const val HEALTH_KIND = "kind"
    const val HEALTH_TIME = "t"
    const val HEALTH_ZONE = "zone"

    /**
     * The dose this tick decided and which channel owned it. Asked once per tick, after every cap.
     *
     * @param originOwner the channel that started the dose (`LegacyMealModes`, `MealAdvisor`, `GlobalAIMI`, ...)
     * @param finalOwner the channel that set its final amount
     * @return null when the tick decided no dose: nothing is written then
     */
    fun bolusIntent(timeMs: Long, originOwner: String, finalOwner: String, units: Double): AimiTickEffect.Record? {
        if (!units.isFinite() || units <= 0.0) return null
        return AimiTickEffect.Record(BOLUS_INTENT, buildJsonObject {
            put("t", timeMs); put("owner", originOwner); put("final", finalOwner); put("u", units)
        })
    }

    /**
     * Finds the meal modes that start on a tick: active now and not on the tick before.
     *
     * So a start is "seen active at a tick": a mode that starts and stops between two ticks, or while the loop does
     * not run, is not seen, and a second note of the same kind while the first is still active is not a new start.
     *
     * @param active keyword to minutes since its note, `-1` when unknown
     * @param previous the keywords that were active on the tick before
     * @return keyword to start time in ms, for the modes that were not active before. The start is the time of the
     * note when it is known, so a mode is placed at the minute the user set it, not at the next tick.
     */
    fun startsNow(nowMs: Long, active: Map<String, Long>, previous: Collection<String>): List<Pair<String, Long>> =
        active.filterKeys { it !in previous }.map { (kind, minutes) ->
            kind to if (minutes >= 0) nowMs - minutes * 60_000L else nowMs
        }

    /** One record for each meal mode that starts on this tick, see [startsNow]. */
    fun mealModeStarts(nowMs: Long, active: Map<String, Long>, previous: Collection<String>): List<AimiTickEffect.Record> =
        startsNow(nowMs, active, previous).map { (kind, startMs) ->
            AimiTickEffect.Record(MEAL_MODE_START, buildJsonObject { put("t", startMs); put("kind", kind); put("seen", nowMs) })
        }

    /**
     * One count of the problem [kind].
     *
     * @param nowMs the time of the count: the time of the tick
     * @param zoneId the id of the time zone of the tick. The journal sorts the count into a day with it.
     */
    fun health(kind: ReportHealthKind, nowMs: Long, zoneId: String): AimiTickEffect.Record =
        AimiTickEffect.Record(HEALTH, buildJsonObject { put(HEALTH_KIND, kind.name); put(HEALTH_TIME, nowMs); put(HEALTH_ZONE, zoneId) })
}
