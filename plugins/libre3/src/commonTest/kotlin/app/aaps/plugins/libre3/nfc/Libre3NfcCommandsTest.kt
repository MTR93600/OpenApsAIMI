package app.aaps.plugins.libre3.nfc

import app.aaps.plugins.libre3.libre3HexLower
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Byte vectors taken from the LibreCRKit tests
 * (`Tests/LibreCRKitTests/NFCActivationCommandTests.swift`, pin `a86b92f`).
 *
 * The receiver id and the unique text below are **test** values. Production builds a new unique
 * text once per install, see `Libre3SensorStore.receiverId`.
 */
class Libre3NfcCommandsTest {

    private fun hex(data: ByteArray): String = data.libre3HexLower()

    private fun bytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `receiver id of the pinned test text matches the vector`() {
        val receiverId = Libre3NfcCommands.receiverIdFrom("5abb0ad8-dc2e-4ede-9e2d-67472a3e630e")

        assertEquals(0x6F0D8378.toInt(), receiverId)
        assertEquals("78830d6f", hex(Libre3NfcCommands.receiverIdBytes(receiverId)))
    }

    @Test
    fun `receiver id of the second pinned test text matches the vector`() {
        val receiverId = Libre3NfcCommands.receiverIdFrom("6147368e-c060-44a5-9e96-1c02333f43c0")

        assertEquals(0xC3251F23.toInt(), receiverId)
        assertEquals("231f25c3", hex(Libre3NfcCommands.receiverIdBytes(receiverId)))
    }

    @Test
    fun `the CRC of the pinned body matches the vector`() {
        assertEquals(0x71B4, Libre3NfcCommands.abbottCrc16(bytes("fc2bee6978830d6f")))
    }

    @Test
    fun theActivationBodyCarriesTimeReceiverIdAndCrcAllLittleEndian() {
        val body = Libre3NfcCommands.activationBody(1777216508L, 0x6F0D8378.toInt())

        assertEquals(10, body.size)
        assertEquals("fc2bee6978830d6fb471", hex(body))
    }

    @Test
    fun `the activate frame matches the captured wire bytes`() {
        val frame = Libre3NfcCommands.activationFrame(Libre3NfcUids.CMD_ACTIVATE, 1777216508L, 0x6F0D8378.toInt())

        assertEquals("02a07afc2bee6978830d6fb471", hex(frame))
    }

    @Test
    fun `the switch receiver frames match the captured wire bytes`() {
        val first = Libre3NfcCommands.activationFrame(Libre3NfcUids.CMD_SWITCH_RECEIVER, 1778097295L, 0xC3251F23.toInt())
        val second = Libre3NfcCommands.activationFrame(Libre3NfcUids.CMD_SWITCH_RECEIVER, 1778100341L, 0x6F0D8378.toInt())

        assertEquals("02a87a8f9cfb69231f25c3aac8", hex(first))
        assertEquals("02a87a75a8fb6978830d6f4cd4", hex(second))
    }

    @Test
    fun `the patch info frame is the three fixed bytes`() {
        assertEquals("02a17a", hex(Libre3NfcCommands.patchInfoFrame()))
    }

    @Test
    fun `only frames with the sensor manufacturer code are accepted`() {
        assertTrue(Libre3NfcCommands.isForThisManufacturer(bytes("02a17a")))
        // Same command, another manufacturer. This frame is not for a Libre 3.
        assertFalse(Libre3NfcCommands.isForThisManufacturer(bytes("02a107")))
        assertFalse(Libre3NfcCommands.isForThisManufacturer(bytes("02a1")))
    }

    @Test
    fun `a fresh sensor is read and asks for the activate command`() {
        val info = Libre3NfcCommands.parsePatchInfo(
            bytes("00a50001000200010060541e020401040c0130525243393839415151ff17")
        )

        assertEquals("0RRC989AQ", info.serialNumber)
        assertEquals(0x01.toByte(), info.state)
        assertEquals(1, info.generation)
        assertTrue(info.isPlus)
        assertEquals(21600, info.wearDurationMinutes)
        assertEquals(60, info.warmupMinutes)
        assertEquals(4, info.productType)
        assertEquals("1.4.2.30", info.firmwareVersion)
        assertEquals(Libre3NfcUids.CMD_ACTIVATE, info.recommendedCommand)
    }

    @Test
    fun `a running sensor is read and asks for the switch receiver command`() {
        val info = Libre3NfcCommands.parsePatchInfo(
            bytes("00a50001000200010060541e020401040c04305252433938394151c6ca")
        )

        assertEquals("0RRC989AQ", info.serialNumber)
        assertEquals(0x04.toByte(), info.state)
        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, info.recommendedCommand)
    }

    @Test
    fun `patch info is read when the leading zero is missing`() {
        val info = Libre3NfcCommands.parsePatchInfo(
            bytes("a50001000200010060541e020401040c04305252433938394151c6ca")
        )

        assertEquals("0RRC989AQ", info.serialNumber)
        assertEquals(0x04.toByte(), info.state)
    }

    @Test
    fun `patch info is read when the reader padded the answer with a5 bytes`() {
        val info = Libre3NfcCommands.parsePatchInfo(
            bytes("00a5a5a5a5a5a5a5a50001000200010060541e020401040c04305252433938394151c6ca")
        )

        assertEquals("0RRC989AQ", info.serialNumber)
        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, info.recommendedCommand)
    }

    @Test
    fun `patch info is read when extra bytes sit in front of the real frame`() {
        val padded = ByteArray(36) { 0x11 } +
            bytes("00a50001000200010060541e020401040c04305252433938394151c6ca")

        val info = Libre3NfcCommands.parsePatchInfo(padded)

        assertEquals(65, padded.size)
        assertEquals("0RRC989AQ", info.serialNumber)
        assertEquals(0x04.toByte(), info.state)
    }

    @Test
    fun `a patch info answer that is too short is refused`() {
        assertFailsWith<Libre3NfcException> { Libre3NfcCommands.parsePatchInfo(bytes("00a50001")) }
    }

    @Test
    fun `the activation answer gives the address and the PIN`() {
        val answer = Libre3NfcCommands.parseActivationResponse(bytes("00a50058f9b8df22cc3225ec7200000000ad06"))

        assertEquals("58f9b8df22cc", hex(answer.bleAddressLittleEndian))
        assertEquals("CC:22:DF:B8:F9:58", answer.bleAddressDisplay)
        assertEquals("3225ec72", hex(answer.blePin))
        assertEquals("00000000", hex(answer.activationTimeRaw))
    }

    @Test
    fun `the switch receiver answer of a running sensor carries its activation time`() {
        val answer = Libre3NfcCommands.parseActivationResponse(bytes("00a50058f9b8df22cc02bafbbbfc2bee698e6e"))

        assertEquals("CC:22:DF:B8:F9:58", answer.bleAddressDisplay)
        assertEquals("02bafbbb", hex(answer.blePin))
        assertEquals("fc2bee69", hex(answer.activationTimeRaw))
    }

    @Test
    fun `the activation answer is read when the leading zero is missing`() {
        val answer = Libre3NfcCommands.parseActivationResponse(bytes("a50058f9b8df22cc3225ec7200000000ad06"))

        assertEquals("CC:22:DF:B8:F9:58", answer.bleAddressDisplay)
        assertEquals("3225ec72", hex(answer.blePin))
    }

    @Test
    fun `an activation answer of the wrong length is refused`() {
        assertFailsWith<Libre3NfcException> {
            Libre3NfcCommands.parseActivationResponse(bytes("00a50058f9b8df22cc3225ec720000"))
        }
    }

    @Test
    fun `an unknown command byte is refused before anything is sent`() {
        assertFailsWith<IllegalArgumentException> {
            Libre3NfcCommands.activationFrame(0xA5.toByte(), 1777216508L, 0x6F0D8378.toInt())
        }
    }
}
