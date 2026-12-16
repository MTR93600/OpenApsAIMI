package app.aaps.plugins.libre3.nfc

import app.aaps.plugins.libre3.libre3HexLower

/**
 * The part of the iOS NFC reader that has no Apple types in it, so the JVM can test it.
 *
 * Android sends one buffer: request flag, command, manufacturer code, then the body.
 * CoreNFC builds the flag, the command and the manufacturer code itself. The manufacturer
 * code is inserted for us, so the bytes we hand to `customCommand` are only the body.
 * See [Libre3NfcUids].
 */
data class Libre3NfcCustomCommand(
    /** The ISO 15693 request flag. Libre 3 always uses [Libre3NfcUids.REQUEST_FLAG]. */
    val flags: Byte,
    /** Command byte: `A1` patch info, `A0` activate, or `A8` take over a running sensor. */
    val code: Byte,
    /** Body after the manufacturer code. Empty for the patch info command. */
    val params: ByteArray,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Libre3NfcCustomCommand) return false
        return flags == other.flags && code == other.code && params.contentEquals(other.params)
    }

    override fun hashCode(): Int {
        var result = flags.toInt()
        result = 31 * result + code.toInt()
        result = 31 * result + params.contentHashCode()
        return result
    }
}

/**
 * Splits a frame built by [Libre3NfcCommands] into the three pieces CoreNFC wants.
 *
 * The frame must be `flag || command || 0x7A || body`. A shorter frame, or a frame for
 * another manufacturer, is refused and nothing is sent.
 *
 * @throws Libre3NfcException with [Libre3NfcFailure.NOT_A_LIBRE3_SENSOR] when the frame is not ours.
 */
fun splitLibre3NfcCustomCommand(frame: ByteArray): Libre3NfcCustomCommand {
    if (frame.size < COMMAND_HEADER_LENGTH || frame[MANUFACTURER_INDEX] != Libre3NfcUids.MANUFACTURER) {
        throw Libre3NfcException(
            "the command frame is not for a Libre 3 sensor, ${frame.size} bytes",
            Libre3NfcFailure.NOT_A_LIBRE3_SENSOR,
        )
    }
    return Libre3NfcCustomCommand(
        flags = frame[0],
        code = frame[1],
        params = frame.copyOfRange(COMMAND_HEADER_LENGTH, frame.size),
    )
}

/**
 * Puts a missing success flag back in front of an answer, when CoreNFC left it off.
 *
 * A successful Android `transceive` starts with `00`. CoreNFC often returns only the bytes
 * after that flag, so the answer starts with `A5`. [Libre3NfcCommands.checkAnswerFlag] reads
 * the first byte as the flag, and bit 0 of `A5` is set, so that shape would look like a refusal.
 * The shared parsers already accept a missing `00`. This puts it back so the flag check and the
 * parsers see the same bytes Android returns. An answer that already starts with `00`, and an
 * answer whose flag says the sensor refused, are left as they are.
 */
fun normalizeLibre3NfcIosAnswer(raw: ByteArray): ByteArray {
    if (raw.isEmpty() || raw[0] != PATCH_INFO_MARK) return raw
    return byteArrayOf(0x00) + raw
}

/**
 * Text for one NFC answer in the log.
 *
 * Patch info (`A1`) has no PIN and no Bluetooth address, so the whole answer stays.
 * Activate (`A0`), take over (`A8`), and any other command can carry those secrets.
 * Those lines keep the length and at most the first three bytes. The rest is left out,
 * so a log that someone exports cannot contain the PIN or the address.
 */
internal fun libre3NfcResponseLogSummary(command: Byte, raw: ByteArray?): String {
    val size = raw?.size ?: 0
    if (command == Libre3NfcUids.CMD_PATCH_INFO) {
        return "bytes=$size hex=${raw?.libre3HexLower() ?: ""}"
    }
    val header = if (raw == null || raw.isEmpty()) "" else raw.copyOfRange(0, minOf(RESPONSE_LOG_HEADER, raw.size)).libre3HexLower()
    return "bytes=$size header=$header (payload redacted)"
}

/**
 * What one CoreNFC `NSError` means for a scan.
 *
 * [Cancelled] is the user closing the sheet. The screen stays quiet.
 * [EntitlementMissing] is a build with no NFC Tag Reading capability. A free Apple account
 * cannot have that capability, so Libre 3 stays inactive and the screen can say so.
 * [Failed] is every other end of a scan. [Failed.message] is for the log, in English.
 * The screen must use [Failed.failure] and pick its own translated text.
 */
sealed class Libre3NfcCoreError {

    data object Cancelled : Libre3NfcCoreError()

    data class EntitlementMissing(val message: String) : Libre3NfcCoreError()

    data class Failed(val failure: Libre3NfcFailure, val message: String) : Libre3NfcCoreError()
}

/**
 * Numeric values of Apple's `NFCReaderError`, copied here so the mapping can be tested
 * without the iOS SDK. The names match the header. Do not renumber them.
 */
object Libre3NfcCoreErrorCodes {

    /** `NFCErrorDomain`. Some system logs print the shorter `NFCError`, which we also accept. */
    const val DOMAIN = "NFCErrorDomain"

    const val SECURITY_VIOLATION = 2
    const val TAG_CONNECTION_LOST = 100
    const val RETRY_EXCEEDED = 101
    const val TAG_RESPONSE_ERROR = 102
    const val SESSION_INVALIDATED = 103
    const val TAG_NOT_CONNECTED = 104
    const val USER_CANCELED = 200
    const val SESSION_TIMEOUT = 201
    const val SESSION_TERMINATED = 202
    const val SYSTEM_BUSY = 203

    /** Shown in the log when the profile has no NFC Tag Reading entitlement. */
    const val ENTITLEMENT_MESSAGE =
        "NFC tag reading is missing from this build. A paid Apple Developer account is required. Libre 3 stays inactive without it."
}

/**
 * Maps one CoreNFC error onto [Libre3NfcCoreError].
 *
 * Tag lost, too many retries, and the session timing out are [Libre3NfcFailure.LINK_LOST].
 * The user closing the sheet is [Libre3NfcCoreError.Cancelled], not a failure.
 * An ISO 15693 error from the sensor is [Libre3NfcFailure.SENSOR_REFUSED].
 * A missing NFC entitlement is [Libre3NfcCoreError.EntitlementMissing].
 * Any other code is [Libre3NfcFailure.LINK_LOST], with the code kept in the log line.
 */
fun mapLibre3NfcCoreError(domain: String, code: Long): Libre3NfcCoreError {
    if (!isLibre3NfcErrorDomain(domain)) {
        return Libre3NfcCoreError.Failed(
            Libre3NfcFailure.LINK_LOST,
            "NFC failed in an unexpected domain, domain=$domain code=$code",
        )
    }
    return when (code) {
        Libre3NfcCoreErrorCodes.USER_CANCELED.toLong() -> Libre3NfcCoreError.Cancelled
        Libre3NfcCoreErrorCodes.SECURITY_VIOLATION.toLong() ->
            Libre3NfcCoreError.EntitlementMissing(Libre3NfcCoreErrorCodes.ENTITLEMENT_MESSAGE)
        Libre3NfcCoreErrorCodes.TAG_RESPONSE_ERROR.toLong() ->
            Libre3NfcCoreError.Failed(
                Libre3NfcFailure.SENSOR_REFUSED,
                "the sensor refused the command, ISO 15693 error",
            )
        Libre3NfcCoreErrorCodes.TAG_CONNECTION_LOST.toLong(),
        Libre3NfcCoreErrorCodes.RETRY_EXCEEDED.toLong(),
        Libre3NfcCoreErrorCodes.SESSION_TIMEOUT.toLong(),
        -> Libre3NfcCoreError.Failed(Libre3NfcFailure.LINK_LOST, linkLostMessage(code))
        else -> Libre3NfcCoreError.Failed(Libre3NfcFailure.LINK_LOST, linkLostMessage(code))
    }
}

/** True for `NFCErrorDomain` and for the shorter `NFCError` string some system logs print. */
internal fun isLibre3NfcErrorDomain(domain: String): Boolean =
    domain == Libre3NfcCoreErrorCodes.DOMAIN || domain == "NFCError"

private fun linkLostMessage(code: Long): String = when (code) {
    Libre3NfcCoreErrorCodes.TAG_CONNECTION_LOST.toLong() -> "the link to the sensor was lost"
    Libre3NfcCoreErrorCodes.RETRY_EXCEEDED.toLong() -> "the sensor did not answer after the retries"
    Libre3NfcCoreErrorCodes.SESSION_TIMEOUT.toLong() -> "the NFC session timed out"
    Libre3NfcCoreErrorCodes.SESSION_INVALIDATED.toLong() -> "the NFC session was closed"
    Libre3NfcCoreErrorCodes.TAG_NOT_CONNECTED.toLong() -> "the sensor was not connected"
    Libre3NfcCoreErrorCodes.SESSION_TERMINATED.toLong() -> "the NFC session stopped"
    Libre3NfcCoreErrorCodes.SYSTEM_BUSY.toLong() -> "NFC was busy"
    else -> "the NFC session failed, code=$code"
}

/**
 * True when CoreNFC reported more than one tag.
 *
 * Android is told about one tag at a time, and it ignores a later tag once a scan has
 * started, so it never chooses a sensor. CoreNFC hands the whole list over before any
 * command. More than one tag is not a choice: the reader asks for one sensor and polls
 * again. One tag is read. No tag is not this case.
 */
fun libre3NfcSeveralTagsInRange(tagCount: Int): Boolean = tagCount > 1

/**
 * Text for the NFC sheet when [libre3NfcSeveralTagsInRange] is true.
 * English. Apple draws this line. It is not an Android string resource.
 */
const val LIBRE3_NFC_ONE_SENSOR_MESSAGE =
    "More than one sensor is in range. Present one Libre 3 sensor and try again."

private const val COMMAND_HEADER_LENGTH = 3
private const val MANUFACTURER_INDEX = 2

/** Status bytes kept when the rest of an answer must stay out of the log. */
private const val RESPONSE_LOG_HEADER = 3

/** Second byte of a patch info or activation answer. Also the first byte when the flag was stripped. */
private const val PATCH_INFO_MARK = 0xA5.toByte()
