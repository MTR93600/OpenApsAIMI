package app.aaps.database

import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.entities.TherapyEvent
import app.aaps.database.entities.data.GlucoseUnit
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * [AppRepository.deleteLastEventMatchingKeyword] against a real database file: it deletes the newest
 * note with the key word and no therapy event of another type.
 *
 * AIMI calls it when a "stop" note ends a meal mode. Before, the query looked at every therapy event,
 * so a cannula change whose note held the key word could be deleted in place of the mode note.
 */
class DeleteLastNoteMatchingKeywordTest {

    private val directory = createTempDirectory("aaps-delete-note-test")
    private val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
    private val repository = AppRepository { database }

    @AfterTest
    fun tearDown() {
        repository.close()
        database.close()
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `only the newest note with the key word is deleted`() = runTest {
        val dao = database.therapyEventDao
        val olderNote = dao.insert(event(T0 + 2 * MIN, TherapyEvent.Type.NOTE, "lunch"))
        val newestNote = dao.insert(event(T0 + 32 * MIN, TherapyEvent.Type.NOTE, "Lunch at work"))
        // Newer than both notes: the query with no type would have deleted this row.
        val cannulaChange = dao.insert(event(T0 + 47 * MIN, TherapyEvent.Type.CANNULA_CHANGE, "changed before lunch"))
        val otherNote = dao.insert(event(T0 + 52 * MIN, TherapyEvent.Type.NOTE, "dinner"))

        repository.deleteLastEventMatchingKeyword("lunch")

        // The row is removed from the table, not marked as invalid: the same as the query did before.
        assertThat(dao.findById(newestNote)).isNull()
        assertThat(dao.findById(olderNote)?.isValid).isTrue()
        assertThat(dao.findById(cannulaChange)?.isValid).isTrue()
        assertThat(dao.findById(otherNote)?.isValid).isTrue()

        // A second call deletes the next note, and still not the cannula change.
        repository.deleteLastEventMatchingKeyword("lunch")

        assertThat(dao.findById(olderNote)).isNull()
        assertThat(dao.findById(cannulaChange)?.isValid).isTrue()

        // No note with the key word is left: nothing is deleted.
        repository.deleteLastEventMatchingKeyword("lunch")

        assertThat(dao.findById(cannulaChange)?.isValid).isTrue()
        assertThat(dao.findById(otherNote)?.isValid).isTrue()
    }

    @Test
    fun `the query deletes only a row of the type it is given`() = runTest {
        val dao = database.therapyEventDao
        val note = dao.insert(event(T0 + 2 * MIN, TherapyEvent.Type.NOTE, "lunch"))
        val cannulaChange = dao.insert(event(T0 + 7 * MIN, TherapyEvent.Type.CANNULA_CHANGE, "lunch"))
        val cannulaChangeWithoutNote = dao.insert(event(T0 + 12 * MIN, TherapyEvent.Type.CANNULA_CHANGE, null))

        dao.deleteLastEventOfTypeMatchingKeyword(TherapyEvent.Type.CANNULA_CHANGE, "lunch")

        assertThat(dao.findById(cannulaChange)).isNull()
        assertThat(dao.findById(note)).isNotNull()
        assertThat(dao.findById(cannulaChangeWithoutNote)).isNotNull()
    }

    private fun event(timestamp: Long, type: TherapyEvent.Type, note: String?) =
        TherapyEvent(timestamp = timestamp, utcOffset = 0L, type = type, note = note, glucoseUnit = GlucoseUnit.MGDL)

    private companion object {

        const val MIN = 60_000L

        // 2026-11-21 00:02 UTC.
        const val T0 = 1_795_219_320_000L
    }
}
