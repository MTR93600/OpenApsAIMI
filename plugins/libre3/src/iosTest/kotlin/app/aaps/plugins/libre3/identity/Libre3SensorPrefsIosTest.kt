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
 * A test host has no Keychain of its own, so a round trip comes back "not available" and the value
 * must stay unread. A signed app on a device is what can store and read the item. What this host
 * can prove is that the old suite is deleted rather than copied, and that SecItem does not reject
 * the query as malformed (`errSecParam`, -50).
 *
 * No test name contains a comma.
 */
class Libre3SensorPrefsIosTest {

    @BeforeTest
    fun clean() {
        Libre3SensorPrefsIos(SUITE)
        Libre3SensorPrefsIos(OTHER_SUITE)
    }

    @AfterTest
    fun cleanAfter() {
        Libre3SensorPrefsIos(SUITE)
        Libre3SensorPrefsIos(OTHER_SUITE)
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
    fun aWriteIsVisibleOnlyWhenTheKeychainAcceptsIt() {
        val defaults = NSUserDefaults(suiteName = SUITE)
        val prefs = Libre3SensorPrefsIos(SUITE)

        val wrote = prefs.editAndWait {
            putString("ble_pin", PIN)
            putLong("activated_at", 0L)
        }

        assertNull(defaults.stringForKey("ble_pin"))
        if (wrote) {
            assertEquals(PIN, prefs.getString("ble_pin"))
            assertEquals(0L, prefs.getLong("activated_at", -1L))
            assertTrue(prefs.editAndWait { clear() })
            assertNull(prefs.getString("ble_pin"))
        } else {
            assertNull(prefs.getString("ble_pin"))
            assertEquals(-1L, prefs.getLong("activated_at", -1L))
        }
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

    private companion object {
        const val SUITE = "libre3_sensor_prefs_ios_test"
        const val OTHER_SUITE = "libre3_sensor_prefs_ios_test_other"
        const val PIN = "pin-bytes"

        /** `errSecParam` — SecItem's answer when it cannot parse the query at all. */
        const val ERR_SEC_PARAM = -50
    }
}
