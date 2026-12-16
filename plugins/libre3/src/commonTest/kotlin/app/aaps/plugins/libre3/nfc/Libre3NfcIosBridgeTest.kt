package app.aaps.plugins.libre3.nfc

import app.aaps.plugins.libre3.libre3HexLower
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Frame splitting, CoreNFC error mapping, and the several-tag decision. The byte vectors
 * are the same ones as `Libre3NfcCommandsTest` (LibreCRKit pin `a86b92f`).
 */
class Libre3NfcIosBridgeTest {

    @Test
    fun patchInfoFrameSplitsIntoFlagCodeAndNoParams() {
        val frame = Libre3NfcCommands.patchInfoFrame()

        assertEquals("02a17a", frame.libre3HexLower())
        val parts = splitLibre3NfcCustomCommand(frame)
        assertEquals(Libre3NfcUids.REQUEST_FLAG, parts.flags)
        assertEquals(Libre3NfcUids.CMD_PATCH_INFO, parts.code)
        assertEquals(0, parts.params.size)
    }

    @Test
    fun activateFrameDropsTheManufacturerByte() {
        val frame = Libre3NfcCommands.activationFrame(
            Libre3NfcUids.CMD_ACTIVATE,
            1777216508L,
            0x6F0D8378.toInt(),
        )

        assertEquals("02a07afc2bee6978830d6fb471", frame.libre3HexLower())
        val parts = splitLibre3NfcCustomCommand(frame)
        assertEquals(0x02.toByte(), parts.flags)
        assertEquals(Libre3NfcUids.CMD_ACTIVATE, parts.code)
        assertEquals("fc2bee6978830d6fb471", parts.params.libre3HexLower())
        assertEquals(frame.size, parts.params.size + 3)
    }

    @Test
    fun switchReceiverFramesDropTheManufacturerByte() {
        val first = Libre3NfcCommands.activationFrame(
            Libre3NfcUids.CMD_SWITCH_RECEIVER,
            1778097295L,
            0xC3251F23.toInt(),
        )
        val second = Libre3NfcCommands.activationFrame(
            Libre3NfcUids.CMD_SWITCH_RECEIVER,
            1778100341L,
            0x6F0D8378.toInt(),
        )

        assertEquals("02a87a8f9cfb69231f25c3aac8", first.libre3HexLower())
        assertEquals("02a87a75a8fb6978830d6f4cd4", second.libre3HexLower())
        assertEquals("8f9cfb69231f25c3aac8", splitLibre3NfcCustomCommand(first).params.libre3HexLower())
        assertEquals("75a8fb6978830d6f4cd4", splitLibre3NfcCustomCommand(second).params.libre3HexLower())
        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, splitLibre3NfcCustomCommand(first).code)
        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, splitLibre3NfcCustomCommand(second).code)
    }

    @Test
    fun aManufacturerByteInsideTheBodyIsKept() {
        val frame = byteArrayOf(0x02, Libre3NfcUids.CMD_SWITCH_RECEIVER, Libre3NfcUids.MANUFACTURER, 0x7A, 0x01)

        val parts = splitLibre3NfcCustomCommand(frame)

        assertEquals(2, parts.params.size)
        assertEquals(0x7A.toByte(), parts.params[0])
        assertEquals(0x01.toByte(), parts.params[1])
    }

    @Test
    fun aFrameForAnotherManufacturerIsRefused() {
        val failure = assertFailsWith<Libre3NfcException> {
            splitLibre3NfcCustomCommand(byteArrayOf(0x02, Libre3NfcUids.CMD_PATCH_INFO, 0x07))
        }
        assertSame(Libre3NfcFailure.NOT_A_LIBRE3_SENSOR, failure.failure)
    }

    @Test
    fun aFrameShorterThanThreeBytesIsRefused() {
        val failure = assertFailsWith<Libre3NfcException> {
            splitLibre3NfcCustomCommand(byteArrayOf(0x02, Libre3NfcUids.CMD_PATCH_INFO))
        }
        assertSame(Libre3NfcFailure.NOT_A_LIBRE3_SENSOR, failure.failure)
    }

    @Test
    fun anEmptyFrameIsRefused() {
        val failure = assertFailsWith<Libre3NfcException> { splitLibre3NfcCustomCommand(ByteArray(0)) }
        assertSame(Libre3NfcFailure.NOT_A_LIBRE3_SENSOR, failure.failure)
    }

    @Test
    fun anAnswerThatAlreadyHasTheSuccessFlagIsUnchanged() {
        val raw = byteArrayOf(0x00, 0xA5.toByte(), 0x01)
        assertSame(raw, normalizeLibre3NfcIosAnswer(raw))
    }

    @Test
    fun anAnswerThatStartsWithA5GetsTheSuccessFlagBack() {
        val raw = byteArrayOf(0xA5.toByte(), 0x00, 0x01)
        val normalized = normalizeLibre3NfcIosAnswer(raw)
        assertEquals("00a50001", normalized.libre3HexLower())
        assertSame(normalized, Libre3NfcCommands.checkAnswerFlag(normalized))
    }

    @Test
    fun anErrorFlagIsNotRewritten() {
        val raw = byteArrayOf(0x01, 0x0F)
        assertSame(raw, normalizeLibre3NfcIosAnswer(raw))
        val failure = assertFailsWith<Libre3NfcException> { Libre3NfcCommands.checkAnswerFlag(raw) }
        assertSame(Libre3NfcFailure.SENSOR_REFUSED, failure.failure)
    }

    @Test
    fun anEmptyAnswerIsNotRewritten() {
        val raw = ByteArray(0)
        assertSame(raw, normalizeLibre3NfcIosAnswer(raw))
    }

    @Test
    fun aLostTagIsALostLink() {
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.TAG_CONNECTION_LOST.toLong())
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.LINK_LOST, failed.failure)
        assertTrue(failed.message.contains("lost"), failed.message)
    }

    @Test
    fun tooManyRetriesIsALostLink() {
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.RETRY_EXCEEDED.toLong())
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.LINK_LOST, failed.failure)
        assertTrue(failed.message.contains("retries"), failed.message)
    }

    @Test
    fun aSessionTimeoutIsALostLink() {
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.SESSION_TIMEOUT.toLong())
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.LINK_LOST, failed.failure)
        assertTrue(failed.message.contains("timed out"), failed.message)
    }

    @Test
    fun otherLinkCodesAreALostLink() {
        val codes = intArrayOf(
            Libre3NfcCoreErrorCodes.SESSION_INVALIDATED,
            Libre3NfcCoreErrorCodes.TAG_NOT_CONNECTED,
            Libre3NfcCoreErrorCodes.SESSION_TERMINATED,
            Libre3NfcCoreErrorCodes.SYSTEM_BUSY,
            999,
        )
        for (code in codes) {
            val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, code.toLong())
            val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
            assertSame(Libre3NfcFailure.LINK_LOST, failed.failure, "code $code")
        }
    }

    @Test
    fun theUserClosingTheSheetIsNotAnError() {
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.USER_CANCELED.toLong())
        assertIs<Libre3NfcCoreError.Cancelled>(mapped)
    }

    @Test
    fun theShortErrorDomainIsAcceptedForACancel() {
        val mapped = mapLibre3NfcCoreError("NFCError", Libre3NfcCoreErrorCodes.USER_CANCELED.toLong())
        assertIs<Libre3NfcCoreError.Cancelled>(mapped)
    }

    @Test
    fun anIso15693ErrorIsARefusal() {
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.TAG_RESPONSE_ERROR.toLong())
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.SENSOR_REFUSED, failed.failure)
        assertTrue(failed.message.contains("ISO 15693"), failed.message)
    }

    @Test
    fun aMissingEntitlementIsItsOwnState() {
        assertEquals(2, Libre3NfcCoreErrorCodes.SECURITY_VIOLATION)
        val mapped = mapLibre3NfcCoreError(Libre3NfcCoreErrorCodes.DOMAIN, Libre3NfcCoreErrorCodes.SECURITY_VIOLATION.toLong())
        val missing = assertIs<Libre3NfcCoreError.EntitlementMissing>(mapped)
        assertEquals(Libre3NfcCoreErrorCodes.ENTITLEMENT_MESSAGE, missing.message)
        assertTrue(missing.message.contains("paid Apple Developer account"), missing.message)
    }

    @Test
    fun anActivateAnswerKeepsTheLengthAndHeaderAndHidesThePin() {
        // Same answer as Libre3NfcCommandsTest: address 58f9b8df22cc, PIN 3225ec72.
        val raw = bytes("00a50058f9b8df22cc3225ec7200000000ad06")
        val line = libre3NfcResponseLogSummary(Libre3NfcUids.CMD_ACTIVATE, raw)

        assertEquals(19, raw.size)
        assertTrue(line.contains("bytes=19"), line)
        assertTrue(line.contains("header=00a500"), line)
        assertTrue(line.contains("(payload redacted)"), line)
        assertTrue(!line.contains("58f9b8df22cc"), line)
        assertTrue(!line.contains("3225ec72"), line)
        assertTrue(!line.contains(raw.libre3HexLower()), line)
    }

    @Test
    fun aSwitchReceiverAnswerKeepsTheLengthAndHeaderAndHidesThePin() {
        // Address 58f9b8df22cc, PIN 02bafbbb, activation time fc2bee69.
        val raw = bytes("00a50058f9b8df22cc02bafbbbfc2bee698e6e")
        val line = libre3NfcResponseLogSummary(Libre3NfcUids.CMD_SWITCH_RECEIVER, raw)

        assertTrue(line.contains("bytes=19"), line)
        assertTrue(line.contains("header=00a500"), line)
        assertTrue(line.contains("(payload redacted)"), line)
        assertTrue(!line.contains("58f9b8df22cc"), line)
        assertTrue(!line.contains("02bafbbb"), line)
        assertTrue(!line.contains("fc2bee69"), line)
    }

    @Test
    fun anUnknownCommandIsRedactedTheSameWay() {
        val raw = byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44)
        val line = libre3NfcResponseLogSummary(0xB0.toByte(), raw)

        assertTrue(line.contains("bytes=5"), line)
        assertTrue(line.contains("header=001122"), line)
        assertTrue(line.contains("(payload redacted)"), line)
        assertTrue(!line.contains("3344"), line)
    }

    @Test
    fun aShortActivateAnswerUsesOnlyTheBytesItHas() {
        val raw = byteArrayOf(0x00, 0xA5.toByte())
        val line = libre3NfcResponseLogSummary(Libre3NfcUids.CMD_ACTIVATE, raw)

        assertTrue(line.contains("bytes=2"), line)
        assertTrue(line.contains("header=00a5"), line)
        assertTrue(line.contains("(payload redacted)"), line)
    }

    @Test
    fun aMissingActivateAnswerIsEmptyAndRedacted() {
        val line = libre3NfcResponseLogSummary(Libre3NfcUids.CMD_ACTIVATE, null)

        assertTrue(line.contains("bytes=0"), line)
        assertTrue(line.contains("header="), line)
        assertTrue(line.contains("(payload redacted)"), line)
    }

    @Test
    fun aPatchInfoAnswerKeepsTheFullHex() {
        val raw = bytes("00a50001000200010060541e020401040c0130525243393839415151ff17")
        val line = libre3NfcResponseLogSummary(Libre3NfcUids.CMD_PATCH_INFO, raw)

        assertTrue(line.contains("bytes=${raw.size}"), line)
        assertTrue(line.contains(raw.libre3HexLower()), line)
        assertTrue(!line.contains("payload redacted"), line)
    }

    @Test
    fun aForeignDomainIsALostLink() {
        val mapped = mapLibre3NfcCoreError("NSCocoaErrorDomain", 200)
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.LINK_LOST, failed.failure)
        assertTrue(failed.message.contains("NSCocoaErrorDomain"), failed.message)
    }

    @Test
    fun oneTagIsReadAndAnEmptyListIsNotARestart() {
        assertFalse(libre3NfcSeveralTagsInRange(0))
        assertFalse(libre3NfcSeveralTagsInRange(1))
    }

    @Test
    fun severalTagsAskForOneSensorAndDoNotPick() {
        // The count is the whole list CoreNFC reported. A Libre tag sitting next to
        // another tag is still several tags. The reader must not keep the Libre one.
        assertTrue(libre3NfcSeveralTagsInRange(2))
        assertTrue(libre3NfcSeveralTagsInRange(3))
        assertEquals(
            "More than one sensor is in range. Present one Libre 3 sensor and try again.",
            LIBRE3_NFC_ONE_SENSOR_MESSAGE,
        )
    }

    private fun bytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
