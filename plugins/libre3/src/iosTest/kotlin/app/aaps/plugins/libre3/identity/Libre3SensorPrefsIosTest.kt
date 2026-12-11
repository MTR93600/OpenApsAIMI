package app.aaps.plugins.libre3.identity

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone side of a sensor slot's own store, on a real `NSUserDefaults` suite.
 *
 * A missing key must not read as zero. `NSUserDefaults` answers `0` and `false` for a key that was
 * never written, and a missing wear time would then look like a finished sensor.
 *
 * The PIN and the session keys are stored as they are written. `IosSecureEncrypt` lives in
 * `:implementation`, which this driver does not depend on, so this suite does not cipher them.
 * A value read back equal to the value written is that fact, not an accident.
 *
 * No test name contains a comma.
 */
class Libre3SensorPrefsIosTest {

    private val prefs = Libre3SensorPrefsIos(SUITE)

    @BeforeTest
    fun clean() {
        prefs.editAndWait { clear() }
    }

    @AfterTest
    fun cleanAfter() {
        prefs.editAndWait { clear() }
    }

    @Test
    fun anAbsentKeyAnswersTheDefaultAndNotZero() {
        assertNull(prefs.getString("missing"))
        assertEquals(-1L, prefs.getLong("missing", -1L))
        assertEquals(7, prefs.getInt("missing", 7))
        assertTrue(prefs.getBoolean("missing", true))
    }

    @Test
    fun aValueWrittenIsTheValueReadBack() {
        val waited = prefs.editAndWait {
            putString("ble_pin", "pin-bytes")
            putString("phase5_raw_key", "phase5-bytes")
            putString("k_enc", "k-bytes")
            putString("iv_enc", "iv-bytes")
            putLong("activated_at", 1_700_000_000_000L)
            putInt("wear_minutes", 20160)
            putBoolean("slot_present", true)
        }

        assertTrue(waited)
        assertEquals("pin-bytes", prefs.getString("ble_pin"))
        assertEquals("phase5-bytes", prefs.getString("phase5_raw_key"))
        assertEquals("k-bytes", prefs.getString("k_enc"))
        assertEquals("iv-bytes", prefs.getString("iv_enc"))
        assertEquals(1_700_000_000_000L, prefs.getLong("activated_at", -1L))
        assertEquals(20160, prefs.getInt("wear_minutes", -1))
        assertTrue(prefs.getBoolean("slot_present", false))
    }

    @Test
    fun aStoredZeroIsToldApartFromAnAbsentKey() {
        assertTrue(prefs.editAndWait { putLong("activated_at", 0L) })
        assertEquals(0L, prefs.getLong("activated_at", -1L))
    }

    @Test
    fun writingANullStringRemovesTheKey() {
        prefs.editAndWait { putString("serial", "ABC") }
        assertEquals("ABC", prefs.getString("serial"))
        prefs.editAndWait { putString("serial", null) }
        assertNull(prefs.getString("serial"))
    }

    @Test
    fun clearEmptiesTheSlot() {
        prefs.editAndWait {
            putString("ble_pin", "pin-bytes")
            putLong("activated_at", 5L)
        }
        assertTrue(prefs.editAndWait { clear() })
        assertNull(prefs.getString("ble_pin"))
        assertEquals(-1L, prefs.getLong("activated_at", -1L))
    }

    @Test
    fun twoSlotsDoNotSeeEachOther() {
        val other = Libre3SensorPrefsIos(OTHER_SUITE)
        other.editAndWait { clear() }
        prefs.editAndWait { putString("ble_pin", "1111") }
        other.editAndWait { putString("ble_pin", "2222") }
        assertEquals("1111", prefs.getString("ble_pin"))
        assertEquals("2222", other.getString("ble_pin"))
        assertFalse(prefs.getString("ble_pin") == other.getString("ble_pin"))
        other.editAndWait { clear() }
    }

    companion object {

        private const val SUITE = "libre3_sensor_prefs_ios_test"
        private const val OTHER_SUITE = "libre3_sensor_prefs_ios_test_other"
    }
}
