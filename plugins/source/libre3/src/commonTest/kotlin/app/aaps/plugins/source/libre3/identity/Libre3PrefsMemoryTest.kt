package app.aaps.plugins.source.libre3.identity

import app.aaps.core.interfaces.concurrent.AapsLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The slot record that [Libre3SensorPrefsIos] keeps in the Keychain.
 *
 * A write that the vault refuses must not become visible: the driver treats "the value is there" as
 * "it is safe to open Bluetooth". These tests run on the host. The Keychain itself does not.
 */
class Libre3PrefsMemoryTest {

    @Test
    fun anAbsentKeyAnswersTheDefaultAndNotZero() {
        val prefs = Libre3PrefsMemory(FakeVault())

        assertNull(prefs.getString("missing"))
        assertEquals(-1L, prefs.getLong("missing", -1L))
        assertEquals(7, prefs.getInt("missing", 7))
        assertTrue(prefs.getBoolean("missing", true))
    }

    @Test
    fun aValueWrittenIsTheValueReadBack() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)

        assertTrue(
            prefs.editAndWait {
                putString("ble_pin", "pin-bytes")
                putString("phase5_raw_key", "phase5-bytes")
                putString("k_enc", "k-bytes")
                putString("iv_enc", "iv-bytes")
                putString("ble_mac", "AA:BB:CC:DD:EE:FF")
                putLong("activated_at", 1_700_000_000_000L)
                putInt("wear_minutes", 20160)
                putInt("receiver_id", 42)
                putBoolean("slot_present", true)
            },
        )

        assertEquals("pin-bytes", prefs.getString("ble_pin"))
        assertEquals("phase5-bytes", prefs.getString("phase5_raw_key"))
        assertEquals("k-bytes", prefs.getString("k_enc"))
        assertEquals("iv-bytes", prefs.getString("iv_enc"))
        assertEquals("AA:BB:CC:DD:EE:FF", prefs.getString("ble_mac"))
        assertEquals(1_700_000_000_000L, prefs.getLong("activated_at", -1L))
        assertEquals(20160, prefs.getInt("wear_minutes", -1))
        assertEquals(42, prefs.getInt("receiver_id", -1))
        assertTrue(prefs.getBoolean("slot_present", false))

        val reloaded = Libre3PrefsMemory(vault)
        assertEquals("pin-bytes", reloaded.getString("ble_pin"))
        assertEquals(1_700_000_000_000L, reloaded.getLong("activated_at", -1L))
        assertEquals(42, reloaded.getInt("receiver_id", -1))
        assertTrue(reloaded.getBoolean("slot_present", false))
    }

    @Test
    fun aStoredZeroIsToldApartFromAnAbsentKey() {
        val prefs = Libre3PrefsMemory(FakeVault())

        assertTrue(prefs.editAndWait { putLong("activated_at", 0L) })
        assertTrue(prefs.editAndWait { putInt("wear_minutes", 0) })
        assertTrue(prefs.editAndWait { putBoolean("slot_present", false) })

        assertEquals(0L, prefs.getLong("activated_at", -1L))
        assertEquals(0, prefs.getInt("wear_minutes", -1))
        assertFalse(prefs.getBoolean("slot_present", true))
    }

    @Test
    fun aStringThatIsNotPlainRoundTrips() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)
        val text = "line\ntwo\tπ"

        assertTrue(prefs.editAndWait { putString("note", text) })

        assertEquals(text, Libre3PrefsMemory(vault).getString("note"))
    }

    @Test
    fun writingANullStringRemovesTheKey() {
        val prefs = Libre3PrefsMemory(FakeVault())

        assertTrue(prefs.editAndWait { putString("serial", "ABC") })
        assertTrue(prefs.editAndWait { putString("serial", null) })

        assertNull(prefs.getString("serial"))
    }

    @Test
    fun clearEmptiesTheSlot() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)
        assertTrue(
            prefs.editAndWait {
                putString("ble_pin", "pin-bytes")
                putLong("activated_at", 5L)
            },
        )

        assertTrue(prefs.editAndWait { clear() })

        assertNull(prefs.getString("ble_pin"))
        assertEquals(-1L, prefs.getLong("activated_at", -1L))
        assertNull(vault.text)
        assertNull(Libre3PrefsMemory(vault).getString("ble_pin"))
    }

    @Test
    fun clearThenPutKeepsOnlyThePut() {
        val prefs = Libre3PrefsMemory(FakeVault())
        assertTrue(
            prefs.editAndWait {
                putString("ble_pin", "old")
                putString("serial", "S")
            },
        )

        assertTrue(
            prefs.editAndWait {
                clear()
                putString("serial", "NEW")
            },
        )

        assertNull(prefs.getString("ble_pin"))
        assertEquals("NEW", prefs.getString("serial"))
    }

    @Test
    fun aRefusedWriteLeavesThePreviousValue() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)
        assertTrue(prefs.editAndWait { putString("ble_pin", "old") })
        val kept = vault.text
        vault.accept = false

        assertFalse(
            prefs.editAndWait {
                putString("ble_pin", "new")
                putString("ble_mac", "AA:BB")
            },
        )

        assertEquals("old", prefs.getString("ble_pin"))
        assertNull(prefs.getString("ble_mac"))
        assertEquals(kept, vault.text)
    }

    @Test
    fun aRefusedDeleteLeavesThePreviousValue() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)
        assertTrue(prefs.editAndWait { putString("ble_pin", "pin-bytes") })
        vault.accept = false

        assertFalse(prefs.editAndWait { clear() })

        assertEquals("pin-bytes", prefs.getString("ble_pin"))
        assertEquals("pin-bytes", Libre3PrefsMemory(FakeVault().also { it.text = vault.text }).getString("ble_pin"))
    }

    @Test
    fun twoSlotsDoNotSeeEachOther() {
        val first = Libre3PrefsMemory(FakeVault())
        val second = Libre3PrefsMemory(FakeVault())

        assertTrue(first.editAndWait { putString("ble_pin", "1111") })
        assertTrue(second.editAndWait { putString("ble_pin", "2222") })

        assertEquals("1111", first.getString("ble_pin"))
        assertEquals("2222", second.getString("ble_pin"))
    }

    @Test
    fun twoReadersOfOneSlotKeepEachOthersKeys() {
        val vault = FakeVault()
        val gate = AapsLock()
        val first = Libre3PrefsMemory(vault, gate)
        val second = Libre3PrefsMemory(vault, gate)

        assertTrue(first.editAndWait { putString("serial", "S") })
        assertTrue(second.editAndWait { putString("ble_pin", "P") })

        assertEquals("S", first.getString("serial"))
        assertEquals("P", first.getString("ble_pin"))
        assertEquals("S", second.getString("serial"))
        assertEquals("P", second.getString("ble_pin"))
    }

    @Test
    fun openingDiscardsALegacySuiteAndDoesNotCopyIt() {
        val vault = FakeVault()
        var discarded = false

        val prefs = Libre3PrefsMemory(vault, discardLegacy = { discarded = true })

        assertTrue(discarded)
        assertEquals(0, vault.storeCalls)
        assertNull(prefs.getString("ble_pin"))
        assertNull(vault.text)
    }

    @Test
    fun stringEntriesReturnsOnlyStrings() {
        val prefs = Libre3PrefsMemory(FakeVault())
        assertTrue(
            prefs.editAndWait {
                putString("ble_pin", "pin-bytes")
                putLong("activated_at", 5L)
                putInt("receiver_id", 42)
                putBoolean("slot_present", true)
            },
        )

        assertEquals(mapOf("ble_pin" to "pin-bytes"), prefs.stringEntries())
    }

    @Test
    fun aVaultThatIsDownDoesNotPublishAndIsTriedAgain() {
        val vault = FakeVault()
        val writer = Libre3PrefsMemory(vault)
        assertTrue(writer.editAndWait { putString("ble_pin", "pin-bytes") })
        val kept = vault.text
        vault.down = true
        val prefs = Libre3PrefsMemory(vault)

        assertNull(prefs.getString("ble_pin"))
        assertFalse(prefs.editAndWait { putString("serial", "NEW") })
        assertFalse(prefs.editAndWait { clear() })
        assertEquals(kept, vault.text)
        assertEquals(0, vault.deleteCalls)
        assertEquals(0, vault.storeCalls - 1)

        vault.down = false

        assertEquals("pin-bytes", prefs.getString("ble_pin"))
        assertNull(prefs.getString("serial"))
    }

    @Test
    fun productionForgetRemovesRecoverAnUnreadableRecord() {
        val vault = FakeVault()
        vault.text = "not a record"
        val prefs = Libre3PrefsMemory(vault)

        Libre3SensorStore(prefs).clear()

        assertNull(vault.text)
        assertEquals(1, vault.deleteCalls)
        assertTrue(prefs.editAndWait { putString("app_uuid", "new-phone") })
        assertEquals("new-phone", prefs.getString("app_uuid"))
    }

    @Test
    fun aForgetDoesNotDeleteARecordThatBecameReadable() {
        val vault = FakeVault()
        vault.text = "not a record"
        val stale = Libre3PrefsMemory(vault)
        assertNull(stale.getString("app_uuid"))

        assertTrue(
            Libre3PrefsMemory(vault).editAndWait {
                putString("app_uuid", "phone-id")
                putInt("receiver_id", 7)
                putString("serial", "OLD")
            },
        )

        Libre3SensorStore(stale).clear()

        assertEquals("phone-id", stale.getString("app_uuid"))
        assertEquals(7, stale.getInt("receiver_id", -1))
        assertNull(stale.getString("serial"))
        assertTrue(vault.text != null)
    }

    @Test
    fun aRefusedBestEffortEditIsNotVisible() {
        val vault = FakeVault()
        val prefs = Libre3PrefsMemory(vault)
        assertTrue(prefs.editAndWait { putString("ble_pin", "pin-bytes") })
        vault.accept = false

        prefs.edit { putString("serial", "ABC") }

        assertEquals("pin-bytes", prefs.getString("ble_pin"))
        assertNull(prefs.getString("serial"))

        vault.accept = true
        assertTrue(prefs.editAndWait { putInt("generation", 3) })

        val reloaded = Libre3PrefsMemory(vault)
        assertEquals("pin-bytes", reloaded.getString("ble_pin"))
        assertNull(reloaded.getString("serial"))
        assertEquals(3, reloaded.getInt("generation", -1))
    }

    private class FakeVault : Libre3PrefsVault {
        var text: String? = null
        var down = false
        var accept = true
        var storeCalls = 0
        var deleteCalls = 0

        override fun load(): Result<String?> =
            if (down) Result.failure(IllegalStateException("down")) else Result.success(text)

        override fun store(text: String): Boolean {
            storeCalls += 1
            if (!accept) return false
            this.text = text
            return true
        }

        override fun delete(): Boolean {
            deleteCalls += 1
            if (!accept) return false
            text = null
            return true
        }
    }
}
