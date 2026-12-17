package app.aaps.plugins.libre3.identity

import platform.Foundation.NSUserDefaults
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone slot store against a real `NSUserDefaults` suite and the real Keychain query.
 *
 * A test host has no Keychain, so a round trip is not asserted here. [aDeviceKeychainRoundTripReadsBackTheWrite]
 * and [aSecondWriterKeepsTheFirstWritersKeys] return immediately unless SecItem can see this slot.
 * Those two run on a simulator or a device.
 *
 * No test name contains a comma.
 */
class Libre3SensorPrefsIosTest {

    @BeforeTest
    fun clean() {
        dropKeychain()
    }

    @AfterTest
    fun cleanAfter() {
        dropKeychain()
    }

    @Test
    fun aSuiteLeftBehindIsRemovedAndNotRead() {
        val defaults = NSUserDefaults(suiteName = SUITE)
        defaults.setObject(PIN, forKey = "ble_pin")
        defaults.setObject("AA:BB:CC:DD:EE:FF", forKey = "ble_mac")

        val prefs = Libre3SensorPrefsIos(SUITE)

        assertNull(defaults.stringForKey("ble_pin"))
        assertNull(defaults.stringForKey("ble_mac"))
        assertNull(prefs.getString("ble_pin"))
        assertNull(prefs.getString("ble_mac"))
        assertNull(prefs.stringEntries()["ble_pin"])
    }

    @Test
    fun discardingOneSuiteLeavesTheOther() {
        val kept = NSUserDefaults(suiteName = OTHER_SUITE)
        val dropped = NSUserDefaults(suiteName = SUITE)
        kept.setObject(PIN, forKey = "ble_pin")
        dropped.setObject("other-pin", forKey = "ble_pin")

        Libre3SensorPrefsIos(SUITE)

        assertEquals(PIN, kept.stringForKey("ble_pin"))
        assertNull(dropped.stringForKey("ble_pin"))
    }

    @Test
    fun aWriteDoesNotReturnThePinToTheOldSuite() {
        val defaults = NSUserDefaults(suiteName = SUITE)
        val prefs = Libre3SensorPrefsIos(SUITE)

        prefs.editAndWait { putString("ble_pin", PIN) }

        assertNull(defaults.stringForKey("ble_pin"))
        assertEquals(prefs.getString("ble_pin"), prefs.stringEntries()["ble_pin"])
    }

    /**
     * Simulator or device only. A host whose Keychain does not answer leaves this test with no
     * assertion: [theKeychainQueryIsNotRejectedAsMalformed] is the check that runs everywhere.
     */
    @Test
    fun aDeviceKeychainRoundTripReadsBackTheWrite() {
        if (!keychainAnswers()) return
        val prefs = Libre3SensorPrefsIos(SUITE)

        assertTrue(
            prefs.editAndWait {
                putString("ble_pin", PIN)
                putLong("activated_at", 0L)
            },
        )
        assertEquals(PIN, prefs.getString("ble_pin"))
        assertEquals(0L, prefs.getLong("activated_at", -1L))
        assertEquals(PIN, prefs.stringEntries()["ble_pin"])
        assertTrue(prefs.editAndWait { clear() })
        assertNull(prefs.getString("ble_pin"))
        assertTrue(prefs.stringEntries().isEmpty())
    }

    /**
     * Simulator or device only. Two objects on one suite must keep each other's keys. The same
     * rule on a fake vault is Libre3PrefsMemoryTest.twoReadersOfOneSlotKeepEachOthersKeys.
     */
    @Test
    fun aSecondWriterKeepsTheFirstWritersKeys() {
        if (!keychainAnswers()) return
        val first = Libre3SensorPrefsIos(SUITE)
        val second = Libre3SensorPrefsIos(SUITE)

        assertTrue(first.editAndWait { putString("serial", "S") })
        assertTrue(second.editAndWait { putString("ble_pin", "P") })

        assertEquals("S", second.getString("serial"))
        assertEquals("P", first.getString("ble_pin"))
        assertEquals("S", second.stringEntries()["serial"])
        assertEquals("P", first.stringEntries()["ble_pin"])
    }

    @Test
    fun theKeychainQueryIsNotRejectedAsMalformed() {
        val status = Libre3KeychainVault(SUITE).probeStatus()

        assertNotEquals(
            ERR_SEC_PARAM,
            status,
            "SecItem rejected the query as malformed (errSecParam). The kSec constants have to reach " +
                "SecItem as CFStrings, so the query must be a real CFDictionary.",
        )
    }

    private fun keychainAnswers(): Boolean {
        val status = Libre3KeychainVault(SUITE).probeStatus()
        return status == ERR_SEC_SUCCESS || status == ERR_SEC_ITEM_NOT_FOUND
    }

    private fun dropKeychain() {
        Libre3KeychainVault(SUITE).delete()
        Libre3KeychainVault(OTHER_SUITE).delete()
    }

    private companion object {
        const val SUITE = "libre3_sensor_prefs_ios_test"
        const val OTHER_SUITE = "libre3_sensor_prefs_ios_test_other"
        const val PIN = "pin-bytes"

        /** `errSecSuccess`. */
        const val ERR_SEC_SUCCESS = 0

        /** `errSecItemNotFound`. */
        const val ERR_SEC_ITEM_NOT_FOUND = -25300

        /** `errSecParam` — SecItem's answer when it cannot parse the query at all. */
        const val ERR_SEC_PARAM = -50
    }
}
