package app.aaps.pump.omnipod.o5ctl.store

import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData.O5RegistrationSource
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [O5RegistrationStore], the port of milos/o5 `SecureO5RegistrationStorage`, with a vault in memory
 * ([FakeVault]): the round trip through an app restart, replace and remove, the failure rules.
 * Upstream has no test for this class (its cipher needs a device); the rules are read from its code.
 */
class O5RegistrationStoreTest {

    private val vault = FakeVault()
    private val store = O5RegistrationStore(NoLogger, vault)

    @BeforeTest
    @AfterTest
    fun clearRegistry() {
        O5RegistrationData.allValues.forEach { O5RegistrationData.remove(it.controllerId) }
    }

    private fun data(controllerId: Long) = O5RegistrationData(
        controllerId = controllerId,
        privateKeyHex = "0102",
        publicKeyHex = "0304",
        intermediateCABase64 = "AQI=",
        tlsCertificateBase64 = "AwQ="
    )

    /** What the next app start sees: the registry is empty and only the vault is left. */
    private fun restart(): O5RegistrationStore {
        clearRegistry()
        return O5RegistrationStore(NoLogger, vault)
    }

    @Test
    fun anImportedEntrySurvivesARestartWithItsSource() {
        store.persistEntry(data(0x0A0B0C01L), O5RegistrationSource.IMPORTED)

        restart().loadAndInstallAll()

        assertEquals(data(0x0A0B0C01L), O5RegistrationData.get(0x0A0B0C01L))
        assertEquals(O5RegistrationSource.IMPORTED, O5RegistrationData.source(0x0A0B0C01L))
    }

    @Test
    fun theSameControllerIsReplacedAndOthersStay() {
        store.persistEntry(data(1L), O5RegistrationSource.IMPORTED)
        store.persistEntry(data(2L), O5RegistrationSource.DOWNLOADED)
        store.persistEntry(data(1L).copy(privateKeyHex = "ffff"), O5RegistrationSource.IMPORTED)

        val entries = O5RegistrationStore.decode(vault.stored!!)

        assertEquals(listOf(2L, 1L), entries.map { it.controllerId })
        assertEquals("ffff", entries.last().privateKeyHex)
        restart().loadAndInstallAll()
        assertEquals(O5RegistrationSource.DOWNLOADED, O5RegistrationData.source(2L))
    }

    @Test
    fun aRemovedEntryIsGoneAfterARestartButTheRegistryIsNotTouched() {
        store.persistEntry(data(1L), O5RegistrationSource.IMPORTED)
        store.persistEntry(data(2L), O5RegistrationSource.IMPORTED)
        O5RegistrationData.install(data(1L), O5RegistrationSource.IMPORTED)

        assertTrue(store.removeEntry(1L))

        assertTrue(O5RegistrationData.contains(1L), "the caller removes it from the registry")
        restart().loadAndInstallAll()
        assertNull(O5RegistrationData.get(1L))
        assertTrue(O5RegistrationData.contains(2L))
    }

    @Test
    fun nothingStoredInstallsNothing() {
        store.loadAndInstallAll()

        assertTrue(O5RegistrationData.isEmpty)
        assertEquals(emptyList(), vault.writes)
    }

    @Test
    fun anUnknownSourceNameIsReadAsImported() {
        vault.stored = """[{"controllerId":7,"privateKeyHex":"01","publicKeyHex":"02","intermediateCABase64":"","tlsCertificateBase64":"","sourceName":"SOMETHING_NEW"}]"""

        store.loadAndInstallAll()

        assertEquals(O5RegistrationSource.IMPORTED, O5RegistrationData.source(7L))
    }

    @Test
    fun aBrokenStoredTextIsSkippedAndNeverThrows() {
        vault.stored = "not json"

        store.loadAndInstallAll()

        assertTrue(O5RegistrationData.isEmpty)
    }

    /** Upstream: a stored text that cannot be decrypted or parsed counts as an empty list before a save. */
    @Test
    fun aBrokenStoredTextIsReplacedByTheNextImport() {
        vault.stored = "not json"

        assertTrue(store.persistEntry(data(3L), O5RegistrationSource.IMPORTED))

        assertEquals(listOf(3L), O5RegistrationStore.decode(vault.stored!!).map { it.controllerId })
    }

    /** Deliberate difference from upstream: a text that cannot be read NOW is never written over. */
    @Test
    fun aStoredTextThatCannotBeReadNowIsNeverWrittenOver() {
        store.persistEntry(data(1L), O5RegistrationSource.IMPORTED)
        val before = vault.stored
        vault.unreadable = true

        assertFalse(store.persistEntry(data(2L), O5RegistrationSource.IMPORTED))
        assertFalse(store.removeEntry(1L))
        store.loadAndInstallAll()

        assertEquals(before, vault.stored)
        assertEquals(1, vault.writes.size)
    }

    @Test
    fun aRefusedWriteIsReported() {
        vault.refuseWrites = true

        assertFalse(store.persistEntry(data(1L), O5RegistrationSource.IMPORTED))
    }

    /** The stored text uses the field names of upstream `PersistedEntry`. */
    @Test
    fun theStoredTextHasTheUpstreamFieldNames() {
        val text = O5RegistrationStore.encode(
            listOf(O5RegistrationStore.PersistedEntry(4294967295L, "aa", "bb", "Y2E=", "dGxz", "IMPORTED"))
        )

        assertEquals(
            """[{"controllerId":4294967295,"privateKeyHex":"aa","publicKeyHex":"bb","intermediateCABase64":"Y2E=","tlsCertificateBase64":"dGxz","sourceName":"IMPORTED"}]""",
            text
        )
        assertEquals(4294967295L, O5RegistrationStore.decode(text).single().controllerId)
    }
}
