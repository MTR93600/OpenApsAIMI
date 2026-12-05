// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.ml.keys.MlStringKey

/**
 * One event of the training on this phone.
 *
 * @property atMs when it happened, epoch ms
 * @property host `AIMI` or `OPENAPS_SMB`
 * @property text what happened, in English, with the raw codes (for support, not translated)
 */
data class MlTrainingLogEntry(val atMs: Long, val host: String, val text: String)

/** Where the training events go. [MlTrainingLog] in the app, a list in the tests. */
fun interface MlTrainingEvents {

    fun add(host: String, text: String)
}

/**
 * The last [MAX_ENTRIES] training events of both hosts, kept between app restarts in
 * [MlStringKey.TrainingLog], one per line: `<atMs>\t<host>\t<text>`. The status screen shows them,
 * newest first, so the reason of a missing model can be read on the phone.
 *
 * A check that does not start a run is written only when its reason changes (see
 * `MlTrainingWorker`), so a check every 5 minutes does not fill the list. Never throws: a setting that
 * cannot be read or written only loses the events.
 */
class MlTrainingLog internal constructor(
    private val load: () -> String,
    private val save: (String) -> Unit,
    private val now: () -> Long,
) : MlTrainingEvents {

    constructor(preferences: Preferences, now: () -> Long) : this(
        load = { preferences.get(MlStringKey.TrainingLog) },
        save = { preferences.put(MlStringKey.TrainingLog, it) },
        now = now,
    )

    private val lock = AapsLock()

    override fun add(host: String, text: String) {
        lock.withLock {
            val kept = read().takeLast(MAX_ENTRIES - 1) + MlTrainingLogEntry(now(), clean(host), clean(text).take(MAX_TEXT))
            runCatching { save(kept.joinToString(LINE.toString()) { "${it.atMs}$FIELD${it.host}$FIELD${it.text}" }) }
        }
    }

    /** The events, newest first. */
    fun entries(): List<MlTrainingLogEntry> = lock.withLock { read() }.asReversed()

    /** Oldest first. A line that cannot be read is skipped. */
    private fun read(): List<MlTrainingLogEntry> {
        val stored = runCatching { load() }.getOrDefault("")
        if (stored.isEmpty()) return emptyList()
        return stored.split(LINE).mapNotNull { line ->
            val parts = line.split(FIELD, limit = 3)
            val atMs = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            if (parts.size != 3) return@mapNotNull null
            MlTrainingLogEntry(atMs, parts[1], parts[2])
        }
    }

    private fun clean(text: String): String = text.replace(LINE, ' ').replace('\r', ' ').replace(FIELD, ' ')

    companion object {

        /** About 60 lines of at most [MAX_TEXT] characters: under 30 kB in the settings. */
        const val MAX_ENTRIES = 60
        const val MAX_TEXT = 400

        private const val LINE = '\n'
        private const val FIELD = '\t'
    }
}
