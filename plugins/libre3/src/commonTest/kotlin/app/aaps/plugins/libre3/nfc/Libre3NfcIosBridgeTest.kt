package app.aaps.plugins.libre3.nfc

import app.aaps.plugins.libre3.libre3HexLower
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Frame splitting and CoreNFC error mapping. The byte vectors are the same ones as
 * `Libre3NfcCommandsTest` (LibreCRKit pin `a86b92f`).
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
    fun aForeignDomainIsALostLink() {
        val mapped = mapLibre3NfcCoreError("NSCocoaErrorDomain", 200)
        val failed = assertIs<Libre3NfcCoreError.Failed>(mapped)
        assertSame(Libre3NfcFailure.LINK_LOST, failed.failure)
        assertTrue(failed.message.contains("NSCocoaErrorDomain"), failed.message)
    }
}
