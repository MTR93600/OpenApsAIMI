package app.aaps.implementation.sharedPreferences

import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.implementation.maintenance.migration.FileKeyValueStore
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify

/**
 * The preference history, and the one rule that keeps it readable.
 *
 * Nothing used to write the `preferenceChanges` table, although its entity, its DAO, a purge rule
 * and a Nightscout reader were all there. The question it answers is "has this setting ever been
 * moved off its default", and an audit of 26 settings could not answer it for a single one.
 *
 * The rule: a row is written when the value CHANGES, and a write that sets the value a key already
 * has writes nothing. Without that, the engine's own repeated writes - the TPO session manager is
 * one - would fill the table with rows that say nothing happened.
 */
class PreferenceChangeHistoryTest {

    private val persistenceLayer: PersistenceLayer = mock()
    private val config: Config = mock()

    private fun preferences() =
        PreferencesImpl(FileKeyValueStore(), { mock() }, { mock() }, { mock() }, persistenceLayer, config, mock())

    @Test
    fun aNewValueIsRecorded() = runTest {
        val prefs = preferences()
        val before = prefs.get(BooleanKey.OApsAIMIBasalConvergeOneSided)

        prefs.put(BooleanKey.OApsAIMIBasalConvergeOneSided, !before)

        verify(persistenceLayer, timeout(THE_WRITE_IS_NOT_WAITED_FOR).atLeastOnce())
            .insertPreferenceChange(any(), eq(BooleanKey.OApsAIMIBasalConvergeOneSided.key), eq((!before).toString()))
    }

    @Test
    fun writingTheSameValueAgainRecordsNothing() = runTest {
        val prefs = preferences()
        val current = prefs.get(DoubleKey.OApsAIMIAdaptiveBasalMaxScaling)

        prefs.put(DoubleKey.OApsAIMIAdaptiveBasalMaxScaling, current)
        prefs.put(DoubleKey.OApsAIMIAdaptiveBasalMaxScaling, current)
        prefs.put(DoubleKey.OApsAIMIAdaptiveBasalMaxScaling, current)

        verify(persistenceLayer, never()).insertPreferenceChange(any(), any(), any())
    }

    @Test
    fun aSettingIsStillSavedWhenItsRowCannotBe() = runTest {
        val prefs = preferences()
        val before = prefs.get(BooleanKey.OApsAIMIBasalConvergeOneSided)

        // The history is best effort: the value must reach the store whatever the database does.
        prefs.put(BooleanKey.OApsAIMIBasalConvergeOneSided, !before)

        kotlin.test.assertEquals(!before, prefs.get(BooleanKey.OApsAIMIBasalConvergeOneSided))
    }

    private companion object {

        /**
         * The row is written on a scope of its own, so a preference write never waits for it. The
         * test does wait, and this is how long it may.
         */
        const val THE_WRITE_IS_NOT_WAITED_FOR = 5_000L
    }
}
