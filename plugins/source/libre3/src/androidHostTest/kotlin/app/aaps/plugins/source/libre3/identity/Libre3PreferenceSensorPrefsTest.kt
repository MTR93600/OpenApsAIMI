package app.aaps.plugins.source.libre3.identity

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.libre3.keys.Libre3RuntimeKey
import app.aaps.plugins.source.libre3.session.Libre3SessionStart
import app.aaps.plugins.source.libre3.session.Libre3SessionStartPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The state of the sensor in a registered, exported preference: the import of the earlier store, and the move of the
 * sensor to another phone with a settings export.
 */
class Libre3PreferenceSensorPrefsTest {

    /** The AAPS preferences of one phone, with only the keys of the two sensors. */
    private class Phone(var stored: String? = null, var staging: String? = null) {

        val preferences: Preferences = mock()

        init {
            whenever(preferences.getIfExists(Libre3RuntimeKey.SensorState)).thenAnswer { stored }
            whenever(preferences.get(Libre3RuntimeKey.SensorState)).thenAnswer { stored ?: "{}" }
            doAnswer { stored = it.getArgument(1); null }.whenever(preferences).put(eq(Libre3RuntimeKey.SensorState), any<String>())
            whenever(preferences.getIfExists(Libre3RuntimeKey.StagingState)).thenAnswer { staging }
            whenever(preferences.get(Libre3RuntimeKey.StagingState)).thenAnswer { staging ?: "{}" }
            doAnswer { staging = it.getArgument(1); null }.whenever(preferences).put(eq(Libre3RuntimeKey.StagingState), any<String>())
        }
    }

    /** The SharedPreferences files of the earlier driver by name, how often one was read, and which were deleted. */
    private class Legacy(var values: Map<String, Any?> = emptyMap(), val files: Map<String, Map<String, Any?>> = emptyMap()) : Libre3LegacyStore {

        var reads = 0
        var deletes = 0
        val deleted = mutableListOf<String>()

        override fun read(fileName: String): Map<String, Any?> {
            reads++
            return files[fileName] ?: values.takeIf { fileName == Libre3SensorStore.prefsFileName() }.orEmpty()
        }

        override fun delete(fileName: String) {
            deletes++
            deleted += fileName
        }
    }

    private val identity = Libre3SensorIdentity(
        serialNumber = "0RRC989AQ", bleAddress = "CC:22:DF:B8:F9:58", blePin = byteArrayOf(0x32, 0x25, 0xEC.toByte(), 0x72), receiverId = 0x6F0D8378,
        generation = 1, warmupMinutes = 60, wearDurationMinutes = 21600, activatedAtMs = 1_777_216_508_000L,
    )

    @Test
    fun `the store of the earlier driver is imported once, with its types`() {
        val phone = Phone()
        val legacy = Legacy(mapOf("serial" to "0RRC989AQ", "receiver_id" to 42, "activated_at" to 1_777_216_508_000L, "flag" to true))

        val prefs = Libre3PreferenceSensorPrefs(legacy, phone.preferences)

        assertThat(prefs.getString("serial")).isEqualTo("0RRC989AQ")
        assertThat(prefs.getInt("receiver_id", -1)).isEqualTo(42)
        assertThat(prefs.getLong("activated_at", 0L)).isEqualTo(1_777_216_508_000L)
        assertThat(prefs.getBoolean("flag", false)).isTrue()
        Libre3PreferenceSensorPrefs(legacy, phone.preferences)
        assertThat(legacy.reads).isEqualTo(1)
    }

    /** It holds the PIN and the pairing key: deleted, but only at a start after the import, when the import is saved. */
    @Test
    fun `the store of the earlier driver is deleted at the start after the import`() {
        val phone = Phone()
        val legacy = Legacy(mapOf("serial" to "0RRC989AQ"))

        Libre3PreferenceSensorPrefs(legacy, phone.preferences)
        assertThat(legacy.deletes).isEqualTo(0)

        val prefs = Libre3PreferenceSensorPrefs(legacy, phone.preferences)
        assertThat(legacy.deletes).isEqualTo(1)
        assertThat(prefs.getString("serial")).isEqualTo("0RRC989AQ")
    }

    @Test
    fun `a new install starts with no sensor`() {
        val phone = Phone()

        Libre3PreferenceSensorPrefs(Legacy(), phone.preferences)

        assertThat(phone.stored).isEqualTo("{}")
        assertThat(Libre3SensorStore(Libre3PreferenceSensorPrefs(Legacy(), phone.preferences)).loadIdentity()).isNull()
    }

    @Test
    fun `a removed value is gone and a clear empties the state`() {
        val prefs = Libre3PreferenceSensorPrefs(Legacy(), Phone().preferences)
        prefs.editAndWait {
            putString("a", "1")
            putInt("b", 2)
        }

        prefs.editAndWait { remove("a") }
        assertThat(prefs.getString("a")).isNull()
        assertThat(prefs.getInt("b", 0)).isEqualTo(2)

        prefs.editAndWait {
            clear()
            putInt("c", 3)
        }
        assertThat(prefs.getInt("b", 0)).isEqualTo(0)
        assertThat(prefs.getInt("c", 0)).isEqualTo(3)
    }

    /**
     * The settings export carries the sensor: the other phone has its identity, its PIN, its pairing key and the
     * receiver id the sensor is bound to, so it reconnects with the short reconnect, with no NFC scan.
     */
    @Test
    fun `an import on another phone reconnects to the sensor with no scan`() {
        val oldPhone = Phone()
        val oldStore = Libre3SensorStore(Libre3PreferenceSensorPrefs(Legacy(), oldPhone.preferences))
        val receiverId = oldStore.receiverId()
        assertThat(oldStore.saveIdentityAndWait(identity.copy(receiverId = receiverId))).isTrue()
        assertThat(oldStore.savePhase5RawKeyAndWait(ByteArray(16) { 5 })).isTrue()
        oldStore.saveLastLifeCount(1234)
        assertThat(Libre3RuntimeKey.SensorState.exportable).isTrue()

        // The export holds the value of the key, and the import writes it on the other phone.
        val newPhone = Phone(stored = oldPhone.stored)
        val newStore = Libre3SensorStore(Libre3PreferenceSensorPrefs(Legacy(), newPhone.preferences))

        val moved = newStore.loadIdentity()
        assertThat(moved).isEqualTo(identity.copy(receiverId = receiverId))
        assertThat(newStore.receiverId()).isEqualTo(receiverId)
        assertThat(newStore.loadSessionKeys().hasPairingKey).isTrue()
        // No reading is stored twice on the new phone.
        assertThat(newStore.loadLastLifeCount()).isEqualTo(1234)
        val decision = Libre3SessionStartPolicy.decide(hasStoredSensor = true, pinWriteFinished = true, hasPairingKey = true, firstPairAvailable = false)
        assertThat(decision.start).isEqualTo(Libre3SessionStart.CACHED_RECONNECT)
    }

    /** The pre-soak file of the earlier driver goes into the preference of the second sensor, not into the one in use. */
    @Test
    fun `the pre-soak file of the earlier driver is imported as the second sensor`() {
        val phone = Phone()
        val stagingFile = Libre3SensorStore.prefsFileName("staging")
        val legacy = Legacy(files = mapOf(stagingFile to mapOf("serial" to "0SECOND01")))

        val staging = Libre3PreferenceSensorPrefs(legacy, phone.preferences, Libre3RuntimeKey.StagingState, stagingFile)

        assertThat(staging.getString("serial")).isEqualTo("0SECOND01")
        assertThat(phone.stored).isNull()
        Libre3PreferenceSensorPrefs(legacy, phone.preferences, Libre3RuntimeKey.StagingState, stagingFile)
        assertThat(legacy.deleted).containsExactly(stagingFile)
    }
}
