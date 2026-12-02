package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Port of the milos/o5 `SessionResponseValidationTest`: [Session.validateSequenceNumber], the O5
 * check that the pod answer carries the command sequence number PLUS ONE. The pairs are real
 * request/answer traffic captured by upstream (Dash pod `1749dbcb`; the sequence rule is the same on
 * Dash and O5, unlike the CRC).
 */
class SessionResponseValidationTest {

    private fun session(): Session = SessionTestKit.session(ScriptedSessionChannel())

    /** Bytes 4 and 5 of a pod message: the length and sequence short. */
    private fun lengthAndSequenceBytesOf(message: String): ByteArray = hex(message).copyOfRange(4, 6)

    private fun sequenceNumberOf(message: String): Short {
        val bytes = lengthAndSequenceBytesOf(message)
        val packed = ((bytes[0].toInt() shl 8) or (bytes[1].toInt() and 0xff)).toShort().toInt()
        return ((packed shr 10) and 0x0f).toShort()
    }

    private val capturedPairs = listOf(
        "1749dbcb38071f05494e532e028173" to "1749dbcb3c0a1d180403700000472fff0310",
        "1749dbcb00201a0e494e532e01008501384000060006160e0000003c01c9c380003c01c9c380010c" to
            "1749dbcb040a1d280403000000472fff83db",
        "1749dbcb04030e010782e2" to "1749dbcb080a1d280403000000473bff8219",
        "1749dbcb08030e010700e7" to "1749dbcb0c0a1d280403800000474bff03c9",
        "1749dbcb0c030e010781ec" to "1749dbcb100a1d2804038000004757ff0192"
    )

    @Test
    fun everyCapturedAnswerCarriesTheRequestSequencePlusOne() {
        val session = session()
        for ((request, response) in capturedPairs) {
            val sent = sequenceNumberOf(request)
            assertEquals((sent.toInt() + 1) and 0x0f, sequenceNumberOf(response).toInt())
            session.validateSequenceNumber(lengthAndSequenceBytesOf(response), sent)
        }
    }

    @Test
    fun anAnswerWithTheRequestOwnSequenceNumberIsRefused() {
        val session = session()
        val (request, _) = capturedPairs.first()
        val sent = sequenceNumberOf(request)

        assertFailsWith<CouldNotParseResponseException> {
            session.validateSequenceNumber(lengthAndSequenceBytesOf(request), sent)
        }
    }

    @Test
    fun sequenceNumbersWrapAt4BitsARequestAt15ExpectsAnAnswerAt0() {
        session().validateSequenceNumber(packed(sequenceNumber = 0, length = 10, multiCommandFlag = false), sentSequenceNumber = 15)
    }

    @Test
    fun theLengthAndMultiCommandBitsInTheSameShortAreIgnored() {
        session().validateSequenceNumber(packed(sequenceNumber = 4, length = 1000, multiCommandFlag = true), sentSequenceNumber = 3)
    }

    @Test
    fun anAnswerOutOfOrderIsRefused() {
        assertFailsWith<CouldNotParseResponseException> {
            session().validateSequenceNumber(packed(sequenceNumber = 9, length = 10, multiCommandFlag = false), sentSequenceNumber = 3)
        }
    }

    /** As `HeaderEnabledCommand.encodeHeader` writes the second short, without the unique id. */
    private fun packed(sequenceNumber: Short, length: Short, multiCommandFlag: Boolean): ByteArray {
        val value = (sequenceNumber.toInt() and 0x0f shl 10) or length.toInt() or ((if (multiCommandFlag) 1 else 0) shl 15)
        return byteArrayOf((value ushr 8).toByte(), value.toByte())
    }
}
