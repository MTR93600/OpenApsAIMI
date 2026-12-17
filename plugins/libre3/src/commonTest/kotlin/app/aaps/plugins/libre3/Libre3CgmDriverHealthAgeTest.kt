package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SensorPrefs
import app.aaps.plugins.libre3.identity.Libre3SensorStore
import app.aaps.plugins.libre3.parse.Libre3PatchStatusParser
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A health message's current age, and the rule that an older count does not win.
 * The driver is built only so [Libre3CgmDriverReal.handlePlaintext] can be called.
 */
class Libre3CgmDriverHealthAgeTest {

    @Test
    fun aHealthMessageUsesTheCurrentAgeNotTheEventLog() {
        val driver = Libre3CgmDriverReal(pairingBlocks = { error("the pairing block is not used") })
        try {
            val age = driver.handlePlaintext(
                health(eventLogMinutes = 4, currentAgeMinutes = 25),
                fromGlucoseChannel = false,
                identity = identity(),
                sensorStore = Libre3SensorStore(EmptyPrefs()),
            )
            assertEquals(25, age)
            assertEquals(25, newerSensorAge(seen = null, incoming = age!!))
            assertEquals(25, newerSensorAge(seen = 25, incoming = 4))
        } finally {
            driver.shutdown()
        }
    }

    private fun identity() = Libre3SensorIdentity(
        serialNumber = "0M00000000",
        bleAddress = "AA:BB:CC:DD:EE:FF",
        blePin = byteArrayOf(1, 2, 3, 4),
        receiverId = 1,
        generation = 0,
        warmupMinutes = 60,
        wearDurationMinutes = 20_160,
        activatedAtMs = 0L,
    )

    private fun health(eventLogMinutes: Int, currentAgeMinutes: Int): ByteArray {
        val out = ByteArray(Libre3PatchStatusParser.PLAINTEXT_SIZE)
        putS16(out, 0, eventLogMinutes)
        out[7] = 4
        putS16(out, 8, currentAgeMinutes)
        return out
    }

    private fun putS16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private class EmptyPrefs : Libre3SensorPrefs {
        override fun getString(key: String): String? = null
        override fun getInt(key: String, defaultValue: Int): Int = defaultValue
        override fun getLong(key: String, defaultValue: Long): Long = defaultValue
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
        override fun editAndWait(block: Libre3SensorPrefs.Editor.() -> Unit): Boolean = true
        override fun edit(block: Libre3SensorPrefs.Editor.() -> Unit) = Unit
    }
}
