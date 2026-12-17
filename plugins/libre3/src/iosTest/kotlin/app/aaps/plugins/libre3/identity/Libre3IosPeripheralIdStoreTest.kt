package app.aaps.plugins.libre3.identity

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The peripheral-id record on a real Keychain slot.
 *
 * An identifier already stored for one sensor address must not be written under another.
 * The slot moved from `NSUserDefaults` to the Keychain, so each test first asks whether SecItem
 * answers here: a simulator or a host without a usable Keychain must not fail the suite.
 * No test name contains a comma.
 */
class Libre3IosPeripheralIdStoreTest {

    private val prefs = Libre3SensorPrefsIos(SUITE)
    private val store = Libre3IosPeripheralIdStore(prefs)

    @BeforeTest
    fun clean() {
        if (!keychainAnswers()) return
        prefs.editAndWait { clear() }
    }

    @AfterTest
    fun cleanAfter() {
        if (!keychainAnswers()) return
        prefs.editAndWait { clear() }
    }

    @Test
    fun anIdHeldByAnotherAddressIsRefused() {
        if (!keychainAnswers()) return
        val first = "AA:BB:CC:DD:EE:01"
        val second = "AA:BB:CC:DD:EE:02"
        val id = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"

        assertTrue(store.saveAndWait(first, id))
        assertFalse(store.saveAndWait(second, id.lowercase()))
        assertEquals(id, store.load(first))
        assertNull(store.load(second))
        assertFalse(store.isBoundToOther(first, id))
        assertTrue(store.isBoundToOther(second, id.lowercase()))
    }

    /** True when SecItem is usable here, so the slot can really be written and read back. */
    private fun keychainAnswers(): Boolean {
        val status = Libre3KeychainVault(SUITE).probeStatus()
        return status == ERR_SEC_SUCCESS || status == ERR_SEC_ITEM_NOT_FOUND
    }

    private companion object {
        const val SUITE = "libre3_ios_peripherals_test"

        /** `errSecSuccess`. */
        const val ERR_SEC_SUCCESS = 0

        /** `errSecItemNotFound`. */
        const val ERR_SEC_ITEM_NOT_FOUND = -25300
    }
}
