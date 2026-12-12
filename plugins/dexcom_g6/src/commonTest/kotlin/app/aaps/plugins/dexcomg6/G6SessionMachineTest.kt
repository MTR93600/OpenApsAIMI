package app.aaps.plugins.dexcomg6

import app.aaps.core.objects.crypto.platformAesEcbBlock
import app.aaps.plugins.dexcomg6.parse.G6Crc16
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class G6SessionMachineTest {

    private val token = "0123456789abcdef".g6Hex()
    private val aes = platformAesEcbBlock()
    private val log = G6CommLog()

    @Test
    fun aBondedCycleReadsTimeBatteryGlucoseAndDisconnects() {
        val machine = machine()
        val start = machine.start()
        assertEquals(G6SessionPhase.WAITING_FOR_AUTH, start.phase)
        assertEquals(G6Opcode.AUTH_REQUEST_TX, start.writes.single().bytes[0].toInt() and 0xff)

        val challenge = machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        assertEquals("04e60d4a7999b0fbb2", challenge.writes.single().bytes.g6Hex())

        val time = machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        assertEquals(G6Opcode.TRANSMITTER_TIME_TX, time.writes.single().bytes[0].toInt() and 0xff)
        assertTrue(G6Crc16.check(time.writes.single().bytes))
        assertTrue(machine.snapshot.authenticated)
        assertEquals(true, machine.snapshot.bonded)

        val battery = machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        assertEquals(7471687L, machine.snapshot.transmitterTimeDexSeconds)
        assertTrue(machine.snapshot.hasSensorSession)
        assertEquals(G6Opcode.BATTERY_STATUS_TX, battery.writes.single().bytes[0].toInt() and 0xff)

        val glucose = machine.accept(G6Characteristic.CONTROL, "23003c012f01cd021f247bae".g6Hex())
        assertEquals(316, machine.snapshot.batteryVoltageAHundredths)
        assertEquals(31, machine.snapshot.runtimeDays)
        assertEquals(G6Opcode.GLUCOSE_G6_TX, glucose.writes.single().bytes[0].toInt() and 0xff)

        val calibration = machine.accept(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex())
        assertEquals(204, machine.snapshot.glucoseMgDl)
        assertEquals(G6TrendArrow.FLAT, machine.snapshot.trendArrow)
        assertEquals(G6Opcode.CALIBRATION_DATA_TX, calibration.writes.single().bytes[0].toInt() and 0xff)

        val version = machine.accept(G6Characteristic.CONTROL, broken())
        assertEquals(G6Opcode.TRANSMITTER_VERSION_TX, version.writes.single().bytes[0].toInt() and 0xff)
        assertEquals("WARN", version.events.first().level)

        val disconnect = machine.accept(G6Characteristic.CONTROL, version(180))
        assertTrue(machine.snapshot.anubis)
        assertEquals(180, machine.snapshot.expiryDays)
        assertEquals(20, machine.snapshot.effectiveSensorLifeDays)
        assertEquals(G6Opcode.DISCONNECT_TX, disconnect.writes.single().bytes[0].toInt() and 0xff)
        assertEquals(G6SessionPhase.CLOSED, machine.phase)
        assertTrue(log.lines(1_000L).any { it.text.startsWith("DEXCOM_G6_BG: OK") })
        assertTrue(log.lines(1_000L).any { it.text.startsWith("DEXCOM_G6_ERROR: FAIL") })
    }

    @Test
    fun anUnbondedTransmitterAsksForThePairingKeepAlive() {
        val machine = machine()
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        val bond = machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x00))
        assertEquals(G6SessionPhase.WAITING_FOR_BOND, bond.phase)
        assertEquals("063c", bond.writes[0].bytes.g6Hex())
        assertEquals("07", bond.writes[1].bytes.g6Hex())
        val time = machine.bondFinished(accepted = true)
        assertEquals(G6Opcode.TRANSMITTER_TIME_TX, time.writes.single().bytes[0].toInt() and 0xff)
    }

    @Test
    fun bondingIsDeferredWhenTheAppIsNotOpen() {
        val machine = machine(bondingAllowed = false)
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        val deferred = machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x00))
        assertEquals(G6SessionPhase.BOND_DEFERRED, deferred.phase)
        assertTrue(deferred.writes.isEmpty())
    }

    @Test
    fun aRejectedChallengeAndABadTokenHashStopBeforeControl() {
        val rejected = machine()
        rejected.start()
        rejected.accept(G6Characteristic.AUTHENTICATION, authRx())
        val challenge = rejected.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x00, 0x00))
        assertEquals(G6SessionPhase.FAILED, challenge.phase)
        assertTrue(challenge.writes.isEmpty())

        val mismatch = machine()
        mismatch.start()
        val auth = mismatch.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x03, 0, 0, 0, 0, 0, 0, 0, 0) + token)
        assertEquals(G6SessionPhase.FAILED, auth.phase)
        assertEquals(false, mismatch.snapshot.authenticated)
        assertTrue(mismatch.snapshot.lastFailure != null)
    }

    @Test
    fun aBadTimeCrcDisconnectsAndABadBatteryCrcContinues() {
        val time = machine()
        time.start()
        time.accept(G6Characteristic.AUTHENTICATION, authRx())
        time.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        val failed = time.accept(G6Characteristic.CONTROL, flipped("2500470272007cff710001000000fa1d"))
        assertEquals(G6SessionPhase.FAILED, failed.phase)
        assertEquals(G6Opcode.DISCONNECT_TX, failed.writes.single().bytes[0].toInt() and 0xff)

        val battery = machine()
        battery.start()
        battery.accept(G6Characteristic.AUTHENTICATION, authRx())
        battery.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        battery.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        val glucose = battery.accept(G6Characteristic.CONTROL, flipped("23003c012f01cd021f247bae"))
        assertEquals(G6SessionPhase.READING, glucose.phase)
        assertEquals(G6Opcode.GLUCOSE_G6_TX, glucose.writes.single().bytes[0].toInt() and 0xff)
    }

    @Test
    fun aSessionStartIsSentAfterTimeAndARefusedCodeStillContinues() {
        val machine = machine(readBattery = false, readVersion = false)
        machine.enqueue(G6Command.StartSensor(100, 200, G6SensorCode.parse("9713")!!))
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        val start = machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        val command = machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        assertEquals("2664000000c8000000fc08540b7203", command.writes.single().bytes.g6Hex())
        assertEquals(G6Opcode.TRANSMITTER_TIME_TX, start.writes.single().bytes[0].toInt() and 0xff)

        val body = "270005000000000000000000000000".g6Hex()
        val response = machine.accept(G6Characteristic.CONTROL, G6Crc16.append(body))
        assertEquals(G6Opcode.GLUCOSE_G6_TX, response.writes.single().bytes[0].toInt() and 0xff)
        assertEquals(G6DialogueOutcome.FAIL, response.events.first().outcome)
        assertEquals(G6SessionPhase.READING, response.phase)
    }

    @Test
    fun dexcomOneUsesTheG6GlucoseOpcodeAndAnExtraSlotIsThePhoneUntilAnubis() {
        val one = G6TransmitterId("C12345")
        assertEquals(G6TransmitterModel.ONE, one.model)
        val machine = machine(id = "C12345", slot = G6TransmitterSlot.ANUBIS_EXTRA)
        val start = machine.start()
        assertEquals(G6TransmitterModel.ONE, machine.snapshot.model)
        assertEquals(G6TransmitterSlot.PHONE_APP.raw, start.writes.single().bytes[9].toInt() and 0xff)
    }

    @Test
    fun aReliableGlucoseAsksForBackfillAndThenWaitsForFrames() {
        val machine = machine(readVersion = false)
        machine.armBackfillAfter(5_542_950L)
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        machine.accept(G6Characteristic.CONTROL, "23003c012f01cd021f247bae".g6Hex())
        val backfill = machine.accept(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex())
        assertEquals(G6Opcode.GLUCOSE_BACKFILL_TX, backfill.writes.single().bytes[0].toInt() and 0xff)
        val calibration = machine.accept(G6Characteristic.CONTROL, "51000100b7ff52006604530032000000e6cb9805".g6Hex())
        assertEquals(G6Opcode.CALIBRATION_DATA_TX, calibration.writes.single().bytes[0].toInt() and 0xff)
        val waiting = machine.accept(G6Characteristic.CONTROL, broken())
        assertEquals(G6SessionPhase.WAITING_FOR_BACKFILL, waiting.phase)
    }

    @Test
    fun aFinishedBackfillReturnsTheGlucosePointsAndDisconnects() {
        val frame = backfillFrame()
        val machine = reachBackfillWait(G6Crc16.value(frame))
        val done = machine.accept(G6Characteristic.BACKFILL, frame)

        assertEquals(G6SessionPhase.CLOSED, done.phase)
        assertEquals(G6Opcode.DISCONNECT_TX, done.writes.single().bytes[0].toInt() and 0xff)
        assertEquals(1, done.backfillGlucose.size)
        assertEquals(204, done.backfillGlucose[0].rawMgDl)
        assertEquals(5730698L, done.backfillGlucose[0].timestampDexSeconds)
        assertEquals(G6DialogueOutcome.OK, done.events.first().outcome)
    }

    @Test
    fun aBadBackfillCrcReturnsNoPointsAndStillDisconnects() {
        val frame = backfillFrame()
        val machine = reachBackfillWait(G6Crc16.value(frame) xor 0xffff)
        val done = machine.accept(G6Characteristic.BACKFILL, frame)

        assertEquals(G6SessionPhase.CLOSED, done.phase)
        assertEquals(G6Opcode.DISCONNECT_TX, done.writes.single().bytes[0].toInt() and 0xff)
        assertTrue(done.backfillGlucose.isEmpty())
        assertEquals(G6DialogueOutcome.FAIL, done.events.first().outcome)
    }

    @Test
    fun noGapAfterTheLastStoredReadingAsksNoBackfill() {
        val machine = machine(readBattery = false, readVersion = false)
        // The live reading is 300 s after the stored one: one normal cycle, nothing missed.
        machine.armBackfillAfter(5_730_698L - 300L)
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        val next = machine.accept(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex())
        assertEquals(G6Opcode.CALIBRATION_DATA_TX, next.writes.single().bytes[0].toInt() and 0xff)
        assertEquals(G6BackfillOutcome.NOT_REQUESTED, machine.backfillOutcome)
    }

    @Test
    fun framesThatComeBeforeTheAnswerAreKept() {
        val frame = backfillFrame()
        val machine = reachBackfillRequest()
        // The frame arrives first, the answer after it.
        machine.accept(G6Characteristic.BACKFILL, frame)
        machine.accept(G6Characteristic.CONTROL, backfillAck(frame.size, G6Crc16.value(frame)))
        val done = machine.accept(G6Characteristic.CONTROL, broken())
        assertEquals(G6SessionPhase.CLOSED, done.phase)
        assertEquals(1, done.backfillGlucose.size)
        assertEquals(G6BackfillOutcome.COMPLETE, machine.backfillOutcome)
    }

    @Test
    fun theFrameIdentifierComesFromFrameOneNotFromTheAnswer() {
        val frame = byteArrayOf(1, 7, 0, 0, 0, 0) + "8a715700cc0006ff".g6Hex()
        val machine = reachBackfillWait(G6Crc16.value(frame), length = frame.size)
        val done = machine.accept(G6Characteristic.BACKFILL, frame)
        assertEquals(1, done.backfillGlucose.size)
        assertEquals(G6BackfillOutcome.COMPLETE, machine.backfillOutcome)
    }

    @Test
    fun timesThatDoNotMatchTheAnswerAreRefused() {
        val frame = backfillFrame()
        val machine = reachBackfillWait(G6Crc16.value(frame), start = 5_730_000L)
        val done = machine.accept(G6Characteristic.BACKFILL, frame)
        assertTrue(done.backfillGlucose.isEmpty())
        assertEquals(G6BackfillOutcome.REJECTED, machine.backfillOutcome)
    }

    @Test
    fun aPartialBackfillDeliversItsPrefixWhenTheWaitEnds() {
        val first = byteArrayOf(1, 0, 0, 0, 0, 0) + "8a715700cc0006ff".g6Hex()
        // The answer announces two frames; only the first comes.
        val machine = reachBackfillWait(0x1234, length = first.size * 2, end = 5_731_000L)
        machine.accept(G6Characteristic.BACKFILL, first)
        assertEquals(G6SessionPhase.WAITING_FOR_BACKFILL, machine.phase)
        val done = machine.backfillTimedOut()
        assertEquals(G6SessionPhase.CLOSED, done.phase)
        assertEquals(G6Opcode.DISCONNECT_TX, done.writes.single().bytes[0].toInt() and 0xff)
        assertEquals(1, done.backfillGlucose.size)
        assertEquals(G6BackfillOutcome.PARTIAL, machine.backfillOutcome)
    }

    @Test
    fun aBackfillWithNoFrameAtAllIsRefusedAndStillDisconnects() {
        val machine = reachBackfillWait(0x1234)
        val done = machine.backfillTimedOut()
        assertEquals(G6SessionPhase.CLOSED, done.phase)
        assertTrue(done.backfillGlucose.isEmpty())
        assertEquals(G6BackfillOutcome.REJECTED, machine.backfillOutcome)
    }

    @Test
    fun anubisLearnedOnAnEarlierLinkUsesSlotThreeAtOnce() {
        val machine = machine(slot = G6TransmitterSlot.ANUBIS_EXTRA, knownAnubis = true)
        val first = machine.start()
        assertEquals(G6TransmitterSlot.ANUBIS_EXTRA.raw, first.writes.single().bytes[9].toInt() and 0xff)
        assertTrue(machine.snapshot.anubis)
    }

    @Test
    fun anubisUsesSlotThreeOnTheNextAuthAfterVersion() {
        val machine = machine(slot = G6TransmitterSlot.ANUBIS_EXTRA, readBattery = false)
        val first = machine.start()
        assertEquals(G6TransmitterSlot.PHONE_APP.raw, first.writes.single().bytes[9].toInt() and 0xff)
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        val reading = machine.accept(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex())
        assertEquals(5730698L, reading.snapshot.timestampDexSeconds)
        machine.accept(G6Characteristic.CONTROL, broken())
        val closed = machine.accept(G6Characteristic.CONTROL, version(180))

        assertTrue(closed.snapshot.anubis)
        assertEquals(G6SessionPhase.CLOSED, closed.phase)
        val second = machine.start()
        assertEquals(G6TransmitterSlot.ANUBIS_EXTRA.raw, second.writes.single().bytes[9].toInt() and 0xff)
        assertEquals(0x03, machine.snapshot.slot)
    }

    private fun machine(
        id: String = "123456",
        bondingAllowed: Boolean = true,
        slot: G6TransmitterSlot = G6TransmitterSlot.PHONE_APP,
        readBattery: Boolean = true,
        readVersion: Boolean = true,
        knownAnubis: Boolean = false,
    ) = G6SessionMachine(
        transmitterId = id,
        token = token,
        nowMs = { 1_000L },
        log = log,
        bondingAllowed = bondingAllowed,
        requestedSlot = slot,
        readBattery = readBattery,
        readVersion = readVersion,
        sensorLifeDays = 20,
        knownAnubisAtStart = knownAnubis,
        aes = aes,
    )

    /** Up to the backfill request: the answer has not come yet. */
    private fun reachBackfillRequest(): G6SessionMachine {
        val machine = machine(readBattery = false, readVersion = false)
        machine.armBackfillAfter(1L)
        machine.start()
        machine.accept(G6Characteristic.AUTHENTICATION, authRx())
        machine.accept(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01))
        machine.accept(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex())
        val reading = machine.accept(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex())
        assertEquals(5730698L, reading.snapshot.timestampDexSeconds)
        assertEquals(G6Opcode.GLUCOSE_BACKFILL_TX, reading.writes.single().bytes[0].toInt() and 0xff)
        return machine
    }

    private fun reachBackfillWait(
        bufferCrc: Int,
        length: Int = backfillFrame().size,
        start: Long = 5_730_698L,
        end: Long = 5_730_698L,
    ): G6SessionMachine {
        val machine = reachBackfillRequest()
        machine.accept(G6Characteristic.CONTROL, backfillAck(length, bufferCrc, start, end))
        val waiting = machine.accept(G6Characteristic.CONTROL, broken())
        assertEquals(G6SessionPhase.WAITING_FOR_BACKFILL, waiting.phase)
        return machine
    }

    private fun backfillFrame(): ByteArray = byteArrayOf(1, 0, 0, 0, 0, 0) + "8a715700cc0006ff".g6Hex()

    private fun backfillAck(length: Int, bufferCrc: Int, start: Long = 5_730_698L, end: Long = 5_730_698L): ByteArray {
        val body = ArrayList<Byte>()
        fun u8(value: Int) {
            body.add((value and 0xff).toByte())
        }
        fun u32(value: Long) {
            u8(value.toInt())
            u8((value shr 8).toInt())
            u8((value shr 16).toInt())
            u8((value shr 24).toInt())
        }
        u8(0x51)
        u8(0)
        u8(0)
        u8(0)
        u32(start)
        u32(end)
        u32(length.toLong())
        u8(bufferCrc)
        u8(bufferCrc shr 8)
        return G6Crc16.append(body.toByteArray())
    }

    private fun authRx(): ByteArray {
        val hash = G6TransmitterId("123456").computeHash(token, aes)!!
        return byteArrayOf(0x03) + hash + token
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

    private fun broken(): ByteArray = byteArrayOf(0)

    private fun flipped(hex: String): ByteArray {
        val copy = hex.g6Hex().copyOf()
        copy[copy.size - 1] = (copy[copy.size - 1].toInt() xor 0xff).toByte()
        return copy
    }
}
