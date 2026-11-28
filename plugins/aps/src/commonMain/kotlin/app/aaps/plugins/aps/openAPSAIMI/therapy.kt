package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.model.TE
import app.aaps.core.data.time.T
import app.aaps.plugins.aps.openAPSAIMI.basal.CoffeeRiseMode
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiCorpusPruner

/**
 * The modes the person set with therapy notes (meal, sport, sleep, stop and the others), and how
 * long each has been running.
 *
 * This is a pure computation: it only uses [notes] and [nowMs]. It reads no database and no clock
 * and keeps nothing between two ticks. The shell reads [notes] before the tick, see
 * [AimiTherapyNotesReader].
 *
 * A note switches its mode on while [nowMs] is not after the end of the note (its time plus its
 * duration). While a "stop" note is on, every other mode is off.
 *
 * @param notes the therapy events of the last day.
 * @param nowMs the time of the tick, in milliseconds.
 */
class Therapy(private val notes: AimiTherapyNotes, private val nowMs: Long) {

    private val noteEvents: List<AimiTherapyNote> = notes.events.filter { it.type == TE.Type.NOTE }

    /** True when the events come from a failed read, see [AimiTherapyNotes.readFailed]. */
    val readFailed: Boolean
        get() = notes.readFailed

    /** True while a "stop" note is on. Every other mode is then off. */
    val stopTime: Boolean = noteOn { it.contains("stop", ignoreCase = true) }

    val sleepTime: Boolean = !stopTime && noteOn { it.contains("sleep", ignoreCase = true) }

    /** A "sport" note, but not a walk ("marche", "walk"). */
    val sportTime: Boolean = !stopTime && noteOn { text ->
        val note = text.lowercase()
        note.contains("sport", ignoreCase = true) && !(note.contains("marche", ignoreCase = true) || note.contains("walk", ignoreCase = true))
    }
    val snackTime: Boolean = !stopTime && noteOn { it.contains("snack", ignoreCase = true) }
    val lowCarbTime: Boolean = !stopTime && noteOn { it.contains("lowcarb", ignoreCase = true) }
    val highCarbTime: Boolean = !stopTime && noteOn { it.contains("highcarb", ignoreCase = true) || it.contains("high carb", ignoreCase = true) }
    val mealTime: Boolean = !stopTime && noteOn { it.contains("meal", ignoreCase = true) }

    /**
     * A meal the person has declared before it shows on the sensor. Unlike [mealTime] it carries no
     * prebolus: it only tells the loop the meal is a fact, so a bounded anticipation can be spent
     * without waiting for the rise to confirm anything. Keyword "anticip", window carried by the
     * note's own duration.
     *
     * The keyword is deliberately not a word containing "meal": [mealTime] matches any note holding
     * "meal", so "premeal" would switch the meal mode on as well and fire its prebolus, which is
     * the one thing this mode exists to avoid.
     */
    val anticipTime: Boolean = !stopTime && noteOn { it.contains("anticip", ignoreCase = true) }

    /**
     * The FCL mode: a declared meal that forces the meal basal ceiling for as long as a low temp
     * target is set, and sends no prebolus. Keyword "fcl". Unlike every other keyword the window is
     * at least [FCL_MIN_WINDOW_MS]: a scenario that posts the note next to a temp target normally
     * gives it no duration, and with the plain duration test such a note would arm nothing. What
     * really ends the mode is the temp target, checked by
     * `app.aaps.plugins.aps.openAPSAIMI.basal.FclMealBasal`, so the note only has to be recent.
     */
    val fclTime: Boolean = !stopTime && noteEvents.any { event ->
        event.note?.contains("fcl", ignoreCase = true) == true &&
            nowMs <= (event.timestamp + maxOf(event.duration, FCL_MIN_WINDOW_MS))
    }
    val bfastTime: Boolean = !stopTime && noteOn { it.contains("bfast", ignoreCase = true) || it.contains("breakfast", ignoreCase = true) }
    val lunchTime: Boolean = !stopTime && noteOn { it.contains("lunch", ignoreCase = true) }
    val dinnerTime: Boolean = !stopTime && noteOn { it.contains("dinner", ignoreCase = true) }
    val fastingTime: Boolean = !stopTime && noteOn { it.contains("fasting", ignoreCase = true) }

    /** True when a finger stick value of the last 15 minutes is still inside its duration. */
    val calibrationTime: Boolean = !stopTime && run {
        val cutoff = nowMs - T.mins(15).msecs()
        notes.events.any { it.type == TE.Type.FINGER_STICK_BG_VALUE && it.timestamp >= cutoff && nowMs <= (it.timestamp + it.duration) }
    }

    /**
     * The newest active note that asks to remove rows from the training corpus, or `null`.
     *
     * The note must START with "delete" (any case, see [AimiCorpusPruner.isDeleteNote]) and still be
     * inside its duration. "delete" alone means yesterday; "delete 25/10/2026" names the day
     * (see [AimiCorpusPruner.deleteNoteDay]). The caller acts once per note, keyed on
     * [CorpusDeleteNote.timestamp]; this class only reports the note.
     */
    val deleteNote: CorpusDeleteNote? = if (stopTime) null else noteEvents
        .filter { event -> AimiCorpusPruner.isDeleteNote(event.note) && nowMs <= (event.timestamp + event.duration) }
        .maxByOrNull { it.timestamp }
        ?.let { event -> CorpusDeleteNote(timestamp = event.timestamp, note = event.note.orEmpty().trim()) }

    /** True while a corpus delete note is active. See [deleteNote]. */
    val deleteTime: Boolean
        get() = deleteNote != null

    /** True when a note whose text passes [matches] is still inside its duration at [nowMs]. A note with no text never matches. */
    private inline fun noteOn(matches: (String) -> Boolean): Boolean =
        noteEvents.any { event ->
            val note = event.note
            note != null && matches(note) && nowMs <= (event.timestamp + event.duration)
        }

    /**
     * Minutes since the newest note of the last 60 minutes that holds [keyword], or -1 when there
     * is none. The time is the time of the tick. A "stop" note does not change this.
     */
    fun getTimeElapsedSinceLastEvent(keyword: String): Long {
        val fromTime = nowMs - T.mins(60).msecs()
        val lastEvent = noteEvents
            .asSequence()
            .filter { it.timestamp >= fromTime && it.note?.contains(keyword, ignoreCase = true) == true }
            .maxByOrNull { it.timestamp }
        return lastEvent?.let { (nowMs - it.timestamp) / 60000 } ?: -1L
    }

    /** A live "coffee" note: its age and its window, both in minutes. See [CoffeeRiseMode]. */
    data class CoffeeNote(val ageMin: Long, val windowMin: Long)

    /**
     * The most recent coffee note whose window is still open, or `null`. The window is the note's own
     * duration, 90 min without one, never more than 150 min ([CoffeeRiseMode.windowMin]). A stop note
     * clears it like the other modes.
     */
    fun activeCoffee(nowMs: Long): CoffeeNote? {
        if (stopTime) return null
        val event = noteEvents
            .asSequence()
            .filter { it.timestamp <= nowMs && CoffeeRiseMode.isCoffeeNote(it.note) }
            .maxByOrNull { it.timestamp }
            ?: return null
        val windowMin = CoffeeRiseMode.windowMin(event.duration / 60_000L)
        val ageMin = (nowMs - event.timestamp) / 60_000L
        return if (ageMin < windowMin) CoffeeNote(ageMin, windowMin) else null
    }

    /**
     * The last declared meal: how long ago, whether it was a high-carb one, and the keyword that matched
     * (the first one of [DECLARED_MEAL_KEYWORDS] found in the note).
     */
    data class DeclaredMeal(val ageMin: Long, val highCarb: Boolean, val keyword: String)

    /**
     * The most recent declared-meal note within [lookbackMin], or `null`.
     *
     * [getTimeElapsedSinceLastEvent] only looks back 60 min, which is too short for the PK/PD learning
     * gate: a meal still acts on glucose 3 h later. The notes are kept for 24 h, so a wider lookback
     * costs nothing. Every meal keyword counts, "anticip" too: it is a meal the person declared.
     */
    fun lastDeclaredMeal(nowMs: Long, lookbackMin: Long = DECLARED_MEAL_LOOKBACK_MIN): DeclaredMeal? {
        val fromTime = nowMs - T.mins(lookbackMin).msecs()
        val event = noteEvents
            .asSequence()
            .filter { it.timestamp in fromTime..nowMs }
            .filter { event -> DECLARED_MEAL_KEYWORDS.any { event.note?.contains(it, ignoreCase = true) == true } }
            .maxByOrNull { it.timestamp }
            ?: return null
        val note = event.note.orEmpty()
        return DeclaredMeal(
            ageMin = (nowMs - event.timestamp) / 60_000L,
            highCarb = note.contains("highcarb", ignoreCase = true),
            keyword = DECLARED_MEAL_KEYWORDS.first { note.contains(it, ignoreCase = true) },
        )
    }

    companion object {

        /**
         * Shortest time an "fcl" note stays live, whatever duration it carries.
         *
         * One hour, the same lookback [getTimeElapsedSinceLastEvent] already uses, so a note cannot
         * arm the mode on the far side of the day. The temp target is the real leash and it is
         * normally much shorter than this.
         */
        const val FCL_MIN_WINDOW_MS = 60 * 60_000L

        /** Note keywords that mean "the person declared a meal". */
        val DECLARED_MEAL_KEYWORDS = listOf("fcl", "meal", "bfast", "lunch", "dinner", "highcarb", "snack", "anticip")

        /** How far [lastDeclaredMeal] looks back by default: longer than the longest learning block. */
        const val DECLARED_MEAL_LOOKBACK_MIN = 300L

        /**
         * The key words whose last note the loop deletes while a "stop" note is on, in the order
         * of the deletes. The "stop" note itself is not in the list: it ends with its own duration.
         */
        val KEYWORDS_DELETED_ON_STOP: List<String> =
            listOf("sleep", "sport", "snack", "lowcarb", "highcarb", "meal", "anticip", "fcl", "bfast", "lunch", "dinner", "fasting", "delete") +
                CoffeeRiseMode.KEYWORDS
    }
}

/**
 * A therapy note that asks to remove rows from the training corpus.
 *
 * @property timestamp when the note was written. It is the key that makes the removal happen
 *   once per note.
 * @property note the note text, trimmed, for example "delete" or "delete 25/10/2026".
 */
data class CorpusDeleteNote(val timestamp: Long, val note: String)
