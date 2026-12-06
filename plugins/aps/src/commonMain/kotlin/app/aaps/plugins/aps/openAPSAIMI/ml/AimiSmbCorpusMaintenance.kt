package app.aaps.plugins.aps.openAPSAIMI.ml

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.aimiLocalMiddayEpochMs
import app.aaps.plugins.aps.openAPSAIMI.aimiYesterdayMiddayEpochMs
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The upkeep of the SMB training corpus (`oapsaimiML2_records.csv`): the one-time archive of the
 * old corpus, the nightly removal of a bad day, and the "delete" note of the user.
 *
 * This is shell work. The tick only asks for it (`AimiTickRequests`) and gives its own time and
 * time zone; the shell runs it after the tick. Nothing here reads a clock, and nothing here can
 * change a dose: it is training data only.
 *
 * What was done is written to the log, with the texts the tick used to add to its console lines
 * when it did this work itself. The tick cannot show them any more: it does not know the outcome.
 */
internal class AimiSmbCorpusMaintenance(
    private val storage: AimiStorage,
    private val aapsLogger: AAPSLogger,
    private val dateUtil: DateUtil,
    private val texts: TextResolver,
) {

    private val corpus: AimiPath by lazy { storage.file(TRAINING_CORPUS_FILE) }

    /** Remembers the newest delete note already done, so a restart does not do it again. */
    private val deleteNoteDoneFile: AimiPath by lazy { storage.fallbackFile(DELETE_NOTE_DONE_FILE) }

    /**
     * Moves the pre-fix training corpus aside, once, and lets collection restart on a clean file.
     *
     * Every row collected before this build is unusable as a label set: the only writer of the file
     * was skipped on exactly the ticks that delivered a bolus, so the corpus holds almost nothing but
     * ticks where nothing was given, and the few labels it does hold were read before capping. A
     * model trained on it learns to ask for zero.
     *
     * The old file is MOVED to a new name, never deleted: it is still a valid feature history, and it
     * is the evidence for the defect. The storage port has no rename, so the move is a copy followed
     * by a delete, and the delete only runs when the copy worked. A marker file next to it makes this
     * a one-time move: once the marker exists, this returns immediately.
     *
     * @param tickTimeMs the time of the tick that asked. It is a part of the name of the archive.
     */
    fun archiveCensoredCorpusOnce(tickTimeMs: Long) {
        runCatching {
            val marker = storage.file(RESTART_MARKER)
            if (storage.exists(marker)) return@runCatching
            val archiveName = "oapsaimiML2_records_archive_$tickTimeMs.csv"
            // Both files, not just the primary: when shared storage is denied the rows go to the
            // app-scoped fallback instead, and that copy carries the same censored history.
            listOf(corpus, storage.fallbackFile(TRAINING_CORPUS_FILE)).distinct().forEach { old ->
                if (!storage.exists(old) || storage.sizeBytes(old) <= 0L) return@forEach
                val archived = if (old == corpus) storage.file(archiveName) else storage.fallbackFile(archiveName)
                if (storage.copy(old, archived) && storage.delete(old)) {
                    aapsLogger.info(LTag.APS, "SMB training corpus archived to $archiveName")
                }
            }
            storage.writeText(marker, RESTART_MARKER)
        }.onFailure { e ->
            aapsLogger.error(LTag.APS, "SMB training corpus archive failed", e)
        }
    }

    /**
     * Moves YESTERDAY's rows out of the training corpus. The tick asks for it once a night, on each
     * of its ticks between 00:05 and 00:10, when yesterday was a bad day (`AimiCorpusPruner.isBadDay`).
     *
     * Only the first call of a night does work: after it, the rows of yesterday are no longer in the
     * corpus, so the next calls find nothing, write nothing and make no backup.
     *
     * @param tickTimeMs the time of the tick that asked
     * @param zone the time zone of that tick. Yesterday is the day before the day of the tick in this zone.
     */
    fun removeBadDay(tickTimeMs: Long, zone: TimeZone) {
        // Midday is used rather than midnight because in a few time zones a day starts without a
        // midnight when the clocks change. The text is the very text the row writer put in column 0.
        val dayText = dateUtil.dateString(aimiYesterdayMiddayEpochMs(tickTimeMs, zone))
        val results = moveDayOutOfCorpus(dayText, tickTimeMs, zone)
        if (results.any { it.outcome == AimiCorpusPruner.Outcome.REMOVED }) {
            aapsLogger.info(LTag.APS, texts.gs(ApsStrings.reason_data_removed, dayText))
        }
    }

    /**
     * Handles a "delete" therapy note ONCE: it moves the rows of the day the note names (yesterday
     * when it names none) out of the training corpus.
     *
     * The note is keyed on its timestamp, stored in a small file, so the same note is not done again
     * on the next tick or after a restart. When the work could not finish (backup or write failed)
     * the note is not marked done, and the next tick asks again; that is safe because
     * [AimiCorpusPruner.moveDay] never removes a row twice. A note whose day cannot be read removes
     * nothing.
     *
     * @param noteTimestamp the time of the note
     * @param noteText the text of the note
     * @param tickTimeMs the time of the tick that asked
     * @param zone the time zone of that tick
     */
    fun handleDeleteNote(noteTimestamp: Long, noteText: String, tickTimeMs: Long, zone: TimeZone) {
        if (noteTimestamp <= lastDoneDeleteNoteTimestamp()) return
        val dayMiddayMs = when (val asked = AimiCorpusPruner.deleteNoteDay(noteText)) {
            AimiCorpusPruner.DeleteNoteDay.Yesterday  -> aimiYesterdayMiddayEpochMs(tickTimeMs, zone)
            is AimiCorpusPruner.DeleteNoteDay.OnDate  -> aimiLocalMiddayEpochMs(asked.date, zone)
            AimiCorpusPruner.DeleteNoteDay.Unreadable -> null
        }
        if (dayMiddayMs == null) {
            aapsLogger.info(LTag.APS, texts.gs(ApsStrings.reason_delete_note_unreadable, noteText))
            markDeleteNoteDone(noteTimestamp)
            return
        }
        val dayText = dateUtil.dateString(dayMiddayMs)
        val results = moveDayOutOfCorpus(dayText, tickTimeMs, zone)
        val removed = results.sumOf { it.removedRows }
        val allFinal = results.all { it.isFinal }
        if (removed > 0) {
            aapsLogger.info(LTag.APS, texts.gs(ApsStrings.reason_delete_note_done, dayText, removed))
        } else if (allFinal) {
            aapsLogger.info(LTag.APS, texts.gs(ApsStrings.reason_delete_note_nothing, dayText))
        }
        if (allFinal) markDeleteNoteDone(noteTimestamp)
    }

    private fun lastDoneDeleteNoteTimestamp(): Long =
        runCatching { storage.readText(deleteNoteDoneFile)?.trim()?.toLongOrNull() }.getOrNull() ?: 0L

    private fun markDeleteNoteDone(timestamp: Long) {
        val stored = runCatching {
            storage.createParentDirectories(deleteNoteDoneFile)
            storage.writeText(deleteNoteDoneFile, timestamp.toString())
        }.getOrElse { false }
        if (!stored) aapsLogger.warn(LTag.APS, "Could not store the done delete note")
    }

    /**
     * The training corpus files that exist: the shared one and, when shared storage was denied, the
     * app-scoped copy the row writer falls back to.
     */
    private fun existingCorpusFiles(): List<AimiPath> =
        listOf(corpus, storage.fallbackFile(TRAINING_CORPUS_FILE))
            .distinct()
            .filter { storage.exists(it) }

    /**
     * Moves the rows of one day out of every training corpus file, into
     * [AimiCorpusPruner.SET_ASIDE_FILE_NAME] next to it. See [AimiCorpusPruner.moveDay].
     *
     * [dayText] is the day written with `DateUtil.dateString`, the same function the row writer uses
     * for column 0, so it only matches rows of that day. A row whose date cannot be read, or that was
     * written while the phone was set to another language, does not match and is kept.
     *
     * @return one result per corpus file. Empty when no corpus file exists.
     */
    private fun moveDayOutOfCorpus(dayText: String, tickTimeMs: Long, zone: TimeZone): List<AimiCorpusPruner.Result> =
        existingCorpusFiles().map { file ->
            // The backup and the set-aside file go next to the corpus they come from.
            val inShared = file == corpus
            val backupName = backupFileName(tickTimeMs, zone)
            val result = runCatching {
                AimiCorpusPruner.moveDay(
                    storage = storage,
                    csv = file,
                    backup = if (inShared) storage.file(backupName) else storage.fallbackFile(backupName),
                    setAside = if (inShared) {
                        storage.file(AimiCorpusPruner.SET_ASIDE_FILE_NAME)
                    } else {
                        storage.fallbackFile(AimiCorpusPruner.SET_ASIDE_FILE_NAME)
                    },
                    dayText = dayText,
                )
            }.getOrElse { error ->
                aapsLogger.error(LTag.APS, "AIMI training CSV clean up failed for ${storage.displayPath(file)}", error)
                AimiCorpusPruner.Result(AimiCorpusPruner.Outcome.WRITE_FAILED, removedRows = 0, keptRows = 0)
            }
            aapsLogger.info(
                LTag.APS,
                "AIMI training CSV clean up for $dayText in ${storage.displayPath(file)}: ${result.outcome}, " +
                    "removed ${result.removedRows} rows, kept ${result.keptRows}",
            )
            result
        }

    /**
     * The name of the copy of the training CSV, taken before the file is rewritten.
     *
     * `backup_yyyyMMdd_HHmmss.csv`, which is the name `AimiRetentionPolicy.DROP_GLOBS` already looks
     * for when it tidies old backups up. The caller puts it next to the CSV it copies. The year is
     * always the Gregorian one.
     */
    private fun backupFileName(tickTimeMs: Long, zone: TimeZone): String {
        val now = Instant.fromEpochMilliseconds(tickTimeMs).toLocalDateTime(zone)
        val timestamp = buildString {
            append(now.year)
            append(now.monthNumber.toString().padStart(2, '0'))
            append(now.dayOfMonth.toString().padStart(2, '0'))
            append('_')
            append(now.hour.toString().padStart(2, '0'))
            append(now.minute.toString().padStart(2, '0'))
            append(now.second.toString().padStart(2, '0'))
        }
        return "backup_$timestamp.csv"
    }

    private companion object {

        const val TRAINING_CORPUS_FILE = "oapsaimiML2_records.csv"
        const val RESTART_MARKER = "oapsaimiML2_corpus_restart_v1"

        /** Holds the timestamp of the newest "delete" note already handled. See [handleDeleteNote]. */
        const val DELETE_NOTE_DONE_FILE = "oapsaimiML2_delete_note_done.txt"
    }
}
