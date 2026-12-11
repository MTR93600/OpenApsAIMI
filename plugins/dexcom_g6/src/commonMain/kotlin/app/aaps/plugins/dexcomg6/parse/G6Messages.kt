package app.aaps.plugins.dexcomg6.parse

import app.aaps.plugins.dexcomg6.G6CalibrationState
import app.aaps.plugins.dexcomg6.G6GlucosePoint
import app.aaps.plugins.dexcomg6.G6GlucoseRx
import app.aaps.plugins.dexcomg6.G6Opcode
import app.aaps.plugins.dexcomg6.G6SensorCode
import app.aaps.plugins.dexcomg6.G6TransmitterSlot
import app.aaps.plugins.dexcomg6.G6TransmitterStatus
import app.aaps.plugins.dexcomg6.glucoseWord

/**
 * Encode and decode of the G6-family packets.
 *
 * Authentication, keep-alive, bond, and disconnect have no CRC.
 * Every control request and response in this file that is longer than a single opcode
 * carries a CRC-16, except the reset response, which is the opcode and a status byte.
 */

class G6AuthRequestRx(val tokenHash: ByteArray, val challenge: ByteArray)

class G6AuthChallengeRx(val isAuthenticated: Boolean, val isBonded: Boolean)

class G6TransmitterTimeRx(
    val status: Int,
    val currentTime: Long,
    val sessionStartTime: Long,
) {
    /** 0xffffffff means no sensor session. A start after the current time is not a live session. */
    val hasValidSensorSession: Boolean =
        sessionStartTime != NO_SESSION && sessionStartTime <= currentTime

    companion object {
        const val NO_SESSION: Long = 0xffffffffL
    }
}

class G6BatteryStatusRx(
    val status: Int,
    val voltageA: Int,
    val voltageB: Int,
    val resistance: Int,
    val runtimeDays: Int?,
    val temperatureC: Int?,
)

class G6TransmitterVersionRx(
    val status: Int,
    val firmware: IntArray,
    val expiryDays: Int,
) {
    val isAnubis: Boolean get() = expiryDays == 180

    fun firmwareText(): String = firmware.joinToString(".")
}

class G6SessionStartRx(
    val status: Int,
    val received: Int,
    val requestedStartTime: Long,
    val sessionStartTime: Long,
    val transmitterTime: Long,
) {
    val response: G6SessionStartResponse? = G6SessionStartResponse.of(received)
}

enum class G6SessionStartResponse(val raw: Int) {
    STARTED(0x01),
    ALREADY_IN_PROGRESS(0x02),
    STALE_START(0x03),
    ERROR(0x04),
    TRANSMITTER_END_OF_LIFE(0x05),
    AUTO_CALIBRATION_IN_PROGRESS(0x06),
    ;

    val isAccepted: Boolean
        get() = when (this) {
            STARTED, ALREADY_IN_PROGRESS, AUTO_CALIBRATION_IN_PROGRESS -> true
            STALE_START, ERROR, TRANSMITTER_END_OF_LIFE -> false
        }

    companion object {
        fun of(raw: Int): G6SessionStartResponse? = entries.firstOrNull { it.raw == raw }
    }
}

class G6SessionStopRx(
    val status: Int,
    val received: Int,
    val sessionStopTime: Long,
    val sessionStartTime: Long,
    val transmitterTime: Long,
) {
    val response: G6SessionStopResponse? = G6SessionStopResponse.of(received)
}

enum class G6SessionStopResponse(val raw: Int) {
    STOPPED(0x01),
    NO_SESSION(0x02),
    STALE_STOP(0x03),
    ;

    val isAccepted: Boolean get() = this == STOPPED

    companion object {
        fun of(raw: Int): G6SessionStopResponse? = entries.firstOrNull { it.raw == raw }
    }
}

class G6CalibrationDataRx(val glucose: Int, val timestampDexSeconds: Long)

class G6BackfillRx(
    val status: Int,
    val backfillStatus: Int,
    val identifier: Int,
    val startTime: Long,
    val endTime: Long,
    val bufferLength: Long,
    val bufferCrc: Int,
)

class G6ResetRx(val status: Int)

object G6Messages {

    fun authRequest(token: ByteArray, slot: G6TransmitterSlot): ByteArray = packet {
        addU8(G6Opcode.AUTH_REQUEST_TX)
        for (byte in token) add(byte)
        addU8(slot.raw)
    }

    fun parseAuthRequestRx(bytes: ByteArray): G6AuthRequestRx? {
        if (bytes.size < 17 || bytes.u8(0) != G6Opcode.AUTH_REQUEST_RX) return null
        return G6AuthRequestRx(bytes.copyOfRange(1, 9), bytes.copyOfRange(9, 17))
    }

    fun authChallenge(challengeHash: ByteArray): ByteArray = packet {
        addU8(G6Opcode.AUTH_CHALLENGE_TX)
        for (byte in challengeHash) add(byte)
    }

    fun parseAuthChallengeRx(bytes: ByteArray): G6AuthChallengeRx? {
        if (bytes.size < 3 || bytes.u8(0) != G6Opcode.AUTH_CHALLENGE_RX) return null
        return G6AuthChallengeRx(isAuthenticated = bytes.u8(1) == 1, isBonded = bytes.u8(2) == 1)
    }

    fun keepAlive(seconds: Int): ByteArray = packet {
        addU8(G6Opcode.KEEP_ALIVE)
        addU8(seconds)
    }

    fun bondRequest(): ByteArray = byteArrayOf(G6Opcode.BOND_REQUEST.toByte())

    fun disconnect(): ByteArray = byteArrayOf(G6Opcode.DISCONNECT_TX.toByte())

    fun transmitterTimeRequest(): ByteArray = crcOpcode(G6Opcode.TRANSMITTER_TIME_TX)

    fun parseTransmitterTimeRx(bytes: ByteArray): G6TransmitterTimeRx? {
        if (bytes.size != 16 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.TRANSMITTER_TIME_RX) return null
        return G6TransmitterTimeRx(bytes.u8(1), bytes.u32le(2), bytes.u32le(6))
    }

    fun batteryRequest(): ByteArray = crcOpcode(G6Opcode.BATTERY_STATUS_TX)

    fun parseBatteryRx(bytes: ByteArray): G6BatteryStatusRx? {
        if (bytes.size < 10 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.BATTERY_STATUS_RX) return null
        val runtime = if (bytes.size >= 12) bytes.u8(8) else null
        val temperature = if (bytes.size >= 12) bytes.u8(9) else null
        return G6BatteryStatusRx(
            status = bytes.u8(1),
            voltageA = bytes.u16le(2),
            voltageB = bytes.u16le(4),
            resistance = bytes.u16le(6),
            runtimeDays = runtime,
            temperatureC = temperature,
        )
    }

    fun versionRequest(): ByteArray = crcOpcode(G6Opcode.TRANSMITTER_VERSION_TX)

    fun parseVersionRx(bytes: ByteArray): G6TransmitterVersionRx? {
        if (bytes.size != 19 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.TRANSMITTER_VERSION_RX) return null
        val firmware = IntArray(4) { index -> bytes.u8(2 + index) }
        val expiry = (bytes.u8(14) shl 8) + bytes.u8(13)
        return G6TransmitterVersionRx(bytes.u8(1), firmware, expiry)
    }

    fun glucoseRequest(): ByteArray = crcOpcode(G6Opcode.GLUCOSE_G6_TX)

    fun parseGlucosePoint(bytes: ByteArray, at: Int = 0): G6GlucosePoint? {
        if (!bytes.fits(at, 8)) return null
        val word = glucoseWord(bytes.u16le(at + 4))
        return G6GlucosePoint(
            timestampDexSeconds = bytes.u32le(at),
            displayOnly = word.first,
            rawMgDl = word.second,
            state = G6CalibrationState(bytes.u8(at + 6)),
            trend = bytes[at + 7].toInt(),
        )
    }

    fun parseGlucoseRx(bytes: ByteArray): G6GlucoseRx? {
        if (bytes.size < 16 || !G6Crc16.check(bytes)) return null
        val opcode = bytes.u8(0)
        if (opcode != G6Opcode.GLUCOSE_RX && opcode != G6Opcode.GLUCOSE_G6_RX) return null
        val point = parseGlucosePoint(bytes, 6) ?: return null
        val status = bytes.u8(1)
        return G6GlucoseRx(status, G6TransmitterStatus.of(status), bytes.u32le(2), point)
    }

    /**
     * Session start. Parameters are appended only when the code carries them.
     * [startDexSeconds] is transmitter time. [unixSeconds] is the wall clock.
     */
    fun sessionStart(startDexSeconds: Long, unixSeconds: Long, code: G6SensorCode): ByteArray {
        val body = packet {
            addU8(G6Opcode.SESSION_START_TX)
            addU32le(startDexSeconds)
            addU32le(unixSeconds)
            if (code.carriesParameters) {
                addS16le(code.parameter1)
                addS16le(code.parameter2)
            }
        }
        return G6Crc16.append(body)
    }

    fun parseSessionStartRx(bytes: ByteArray): G6SessionStartRx? {
        if (bytes.size != 17 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.SESSION_START_RX) return null
        return G6SessionStartRx(
            status = bytes.u8(1),
            received = bytes.u8(2),
            requestedStartTime = bytes.u32le(3),
            sessionStartTime = bytes.u32le(7),
            transmitterTime = bytes.u32le(11),
        )
    }

    fun sessionStop(stopDexSeconds: Long): ByteArray = G6Crc16.append(packet {
        addU8(G6Opcode.SESSION_STOP_TX)
        addU32le(stopDexSeconds)
    })

    fun parseSessionStopRx(bytes: ByteArray): G6SessionStopRx? {
        if (bytes.size != 17 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.SESSION_STOP_RX) return null
        return G6SessionStopRx(
            status = bytes.u8(1),
            received = bytes.u8(2),
            sessionStopTime = bytes.u32le(3),
            sessionStartTime = bytes.u32le(7),
            transmitterTime = bytes.u32le(11),
        )
    }

    fun calibrate(glucoseMgDl: Int, atDexSeconds: Long): ByteArray = G6Crc16.append(packet {
        addU8(G6Opcode.CALIBRATE_GLUCOSE_TX)
        addS16le(glucoseMgDl)
        addU32le(atDexSeconds)
    })

    /** True when the transmitter accepted the calibration. The payload has no numbers. */
    fun parseCalibrateRx(bytes: ByteArray): Boolean {
        return bytes.size == 5 && G6Crc16.check(bytes) && bytes.u8(0) == G6Opcode.CALIBRATE_GLUCOSE_RX
    }

    fun calibrationDataRequest(): ByteArray = crcOpcode(G6Opcode.CALIBRATION_DATA_TX)

    fun parseCalibrationDataRx(bytes: ByteArray): G6CalibrationDataRx? {
        if (bytes.size != 19 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.CALIBRATION_DATA_RX) return null
        return G6CalibrationDataRx(bytes.u16le(11) and 0xfff, bytes.u32le(13))
    }

    fun resetRequest(): ByteArray = crcOpcode(G6Opcode.RESET_TX)

    fun parseResetRx(bytes: ByteArray): G6ResetRx? {
        if (bytes.size < 2 || bytes.u8(0) != G6Opcode.RESET_RX) return null
        return G6ResetRx(bytes.u8(1))
    }

    /**
     * Backfill request. The four zero fields are the length and the buffer CRC the phone sends.
     * The transmitter answers with the length and CRC of the frames it will notify.
     */
    fun backfillRequest(startDexSeconds: Long, endDexSeconds: Long, identifier: Int = 0): ByteArray =
        G6Crc16.append(packet {
            addU8(G6Opcode.GLUCOSE_BACKFILL_TX)
            addU8(BACKFILL_BYTE_1)
            addU8(BACKFILL_BYTE_2)
            addU8(identifier)
            addU32le(startDexSeconds)
            addU32le(endDexSeconds)
            addU32le(0)
            addS16le(0)
        })

    fun parseBackfillRx(bytes: ByteArray): G6BackfillRx? {
        if (bytes.size != 20 || !G6Crc16.check(bytes) || bytes.u8(0) != G6Opcode.GLUCOSE_BACKFILL_RX) return null
        return G6BackfillRx(
            status = bytes.u8(1),
            backfillStatus = bytes.u8(2),
            identifier = bytes.u8(3),
            startTime = bytes.u32le(4),
            endTime = bytes.u32le(8),
            bufferLength = bytes.u32le(12),
            bufferCrc = bytes.u16le(16),
        )
    }

    private fun crcOpcode(opcode: Int): ByteArray = G6Crc16.append(byteArrayOf(opcode.toByte()))

    const val BACKFILL_BYTE_1: Int = 5
    const val BACKFILL_BYTE_2: Int = 2
}
