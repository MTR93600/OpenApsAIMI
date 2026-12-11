package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.parse.G6Messages
import app.aaps.plugins.dexcomg6.parse.G6SessionStartResponse
import app.aaps.plugins.dexcomg6.parse.G6SessionStopResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class G6MessageRoundTripTest {

    @Test
    fun sessionStartWithoutACodeKeepsTheShortFrame() {
        val frame = G6Messages.sessionStart(100, 200, G6SensorCode.NONE)
        assertEquals(11, frame.size)
        assertEquals("2664000000c8000000c649", frame.g6Hex())
        assertTrue(G6Crc16.check(frame))
    }

    @Test
    fun sessionStartWithACodeAppendsTheParameters() {
        val code = G6SensorCode.parse("9713")!!
        val frame = G6Messages.sessionStart(100, 200, code)
        assertEquals(15, frame.size)
        assertEquals("2664000000c8000000fc08540b7203", frame.g6Hex())
        assertEquals(2300, code.parameter1)
        assertEquals(2900, code.parameter2)
    }

    @Test
    fun controlRequestsAreOpcodePlusCrcAndBondPacketsAreBare() {
        assertEquals(G6Opcode.GLUCOSE_G6_TX, G6Messages.glucoseRequest()[0].toInt() and 0xff)
        assertTrue(G6Crc16.check(G6Messages.glucoseRequest()))
        assertTrue(G6Crc16.check(G6Messages.transmitterTimeRequest()))
        assertTrue(G6Crc16.check(G6Messages.batteryRequest()))
        assertTrue(G6Crc16.check(G6Messages.versionRequest()))
        assertEquals(0x06, G6Messages.keepAlive(60)[0].toInt() and 0xff)
        assertEquals(60, G6Messages.keepAlive(60)[1].toInt() and 0xff)
        assertEquals(0x07, G6Messages.bondRequest()[0].toInt() and 0xff)
        assertEquals(0x09, G6Messages.disconnect()[0].toInt() and 0xff)
        assertEquals(1, G6Messages.disconnect().size)
    }

    @Test
    fun publishedTimeBatteryVersionAndSessionFramesParse() {
        val quiet = G6Messages.parseTransmitterTimeRx("2500e8f87100ffffffff010000000a70".g6Hex())!!
        assertEquals(0, quiet.status)
        assertEquals(7469288L, quiet.currentTime)
        assertEquals(0xffffffffL, quiet.sessionStartTime)
        assertFalse(quiet.hasValidSensorSession)

        val live = G6Messages.parseTransmitterTimeRx("2500470272007cff710001000000fa1d".g6Hex())!!
        assertEquals(7471687L, live.currentTime)
        assertEquals(7470972L, live.sessionStartTime)
        assertTrue(live.hasValidSensorSession)

        val battery = G6Messages.parseBatteryRx("23003c012f01cd021f247bae".g6Hex())!!
        assertEquals(316, battery.voltageA)
        assertEquals(303, battery.voltageB)
        assertEquals(717, battery.resistance)
        assertEquals(31, battery.runtimeDays)
        assertEquals(36, battery.temperatureC)

        val short = G6Messages.parseBatteryRx(G6Crc16.append("23003c012f01cd02".g6Hex()))!!
        assertEquals(316, short.voltageA)
        assertNull(short.runtimeDays)
        assertNull(short.temperatureC)
        assertNull(G6Messages.parseBatteryRx(flipped("23003c012f01cd021f247bae")))
        assertNull(G6Messages.parseBatteryRx(G6Crc16.append("22003c012f01cd02".g6Hex())))

        val version = G6Messages.parseVersionRx("4b0001000011df2900005100037000f00009b6".g6Hex())!!
        assertEquals(listOf(1, 0, 0, 17), version.firmware.toList())
        assertEquals(112, version.expiryDays)
        assertFalse(version.isAnubis)
        assertEquals("1.0.0.17", version.firmwareText())

        val start = G6Messages.parseSessionStartRx("2700014bf871004bf87100e9f8710095d9".g6Hex())!!
        assertEquals(1, start.received)
        assertEquals(G6SessionStartResponse.STARTED, start.response)
        assertTrue(start.response!!.isAccepted)
        assertEquals(7469131L, start.requestedStartTime)
        assertEquals(7469289L, start.transmitterTime)

        val stop = G6Messages.parseSessionStopRx("29000128027200ffffffff47027200ba85".g6Hex())!!
        assertEquals(G6SessionStopResponse.STOPPED, stop.response)
        assertEquals(7471656L, stop.sessionStopTime)
        assertEquals(0xffffffffL, stop.sessionStartTime)
    }

    @Test
    fun versionExpiryDistinguishesAnubisFromStockAndOddValues() {
        assertEquals(90, G6Messages.parseVersionRx(version(90))!!.expiryDays)
        assertFalse(G6Messages.parseVersionRx(version(90))!!.isAnubis)
        assertTrue(G6Messages.parseVersionRx(version(180))!!.isAnubis)
        assertFalse(G6Messages.parseVersionRx(version(112))!!.isAnubis)
        assertNull(G6Messages.parseVersionRx(version(90).dropLast(1).toByteArray()))
        assertNull(G6Messages.parseVersionRx(flipped(version(90).g6Hex())))
    }

    @Test
    fun calibrateAndCalibrationDataRoundTrip() {
        val request = G6Messages.calibrate(100, 50)
        assertTrue(G6Crc16.check(request))
        assertEquals(G6Opcode.CALIBRATE_GLUCOSE_TX, request[0].toInt() and 0xff)
        assertTrue(G6Messages.parseCalibrateRx(G6Crc16.append(byteArrayOf(0x35, 0, 0))))
        assertFalse(G6Messages.parseCalibrateRx(G6Crc16.append(byteArrayOf(0x34, 0, 0))))

        val body = ByteArray(17)
        body[0] = 0x33
        body[11] = 0x64
        val data = G6Messages.parseCalibrationDataRx(G6Crc16.append(body))!!
        assertEquals(100, data.glucose)
        assertEquals(0L, data.timestampDexSeconds)
    }

    @Test
    fun publishedBackfillRequestAndAcknowledgement() {
        val tx = G6Messages.parseBackfillRx("51000100b7ff52006604530032000000e6cb9805".g6Hex())!!
        assertEquals(1, tx.backfillStatus)
        assertEquals(0, tx.identifier)
        assertEquals(50L, tx.bufferLength)
        assertEquals(0xcbe6, tx.bufferCrc)
        val request = G6Messages.backfillRequest(tx.startTime, tx.endTime, 0)
        assertEquals("50050200b7ff5200660453000000000000007138", request.g6Hex())
    }

    @Test
    fun sessionResponsesThatAreNotAccepted() {
        assertFalse(G6SessionStartResponse.TRANSMITTER_END_OF_LIFE.isAccepted)
        assertFalse(G6SessionStartResponse.STALE_START.isAccepted)
        assertTrue(G6SessionStartResponse.ALREADY_IN_PROGRESS.isAccepted)
        assertFalse(G6SessionStopResponse.NO_SESSION.isAccepted)
    }

    private fun version(expiry: Int): ByteArray {
        val body = byteArrayOf(
            0x4b, 0x00,
            0x01, 0x00, 0x00, 0x11,
            0xdf.toByte(), 0x29, 0x00, 0x00, 0x51, 0x00, 0x03,
            (expiry and 0xff).toByte(),
            ((expiry shr 8) and 0xff).toByte(),
            0xf0.toByte(), 0x00,
        )
        return G6Crc16.append(body)
    }

    private fun flipped(hex: String): ByteArray = flipped(hex.g6Hex())

    private fun flipped(bytes: ByteArray): ByteArray {
        val copy = bytes.copyOf()
        copy[copy.size - 1] = (copy[copy.size - 1].toInt() xor 0xff).toByte()
        return copy
    }

    private fun ByteArray.dropLast(count: Int): List<Byte> = this.toList().dropLast(count)
}
