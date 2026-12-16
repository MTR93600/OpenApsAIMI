package app.aaps.plugins.libre3.identity

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The peripheral-id file on a real `NSUserDefaults` suite.
 *
 * An identifier already stored for one sensor address must not be written under another.
 * No test name contains a comma.
 */
class Libre3IosPeripheralIdStoreTest {

    private val prefs = Libre3SensorPrefsIos(SUITE)
    private val store = Libre3IosPeripheralIdStore(prefs)

    @BeforeTest
    fun clean() {
        prefs.editAndWait { clear() }
    }

    @AfterTest
    fun cleanAfter() {
        prefs.editAndWait { clear() }
    }

    @Test
    fun anIdHeldByAnotherAddressIsRefused() {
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

    private companion object {
        const val SUITE = "libre3_ios_peripherals_test"
    }
}
