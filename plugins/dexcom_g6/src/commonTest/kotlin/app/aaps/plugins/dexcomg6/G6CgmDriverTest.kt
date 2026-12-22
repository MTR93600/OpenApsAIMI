package app.aaps.plugins.dexcomg6

import app.aaps.core.objects.crypto.platformAesEcbBlock
import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6CpuHold
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.G6Power
import app.aaps.plugins.dexcomg6.radio.G6RadioUuids
import app.aaps.plugins.dexcomg6.radio.G6ReconnectPolicy
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.G6ScanListener
import app.aaps.plugins.dexcomg6.store.G6Prefs
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock

class G6CgmDriverTest {

    private val token = "0123456789abcdef".g6Hex()
    private val aes = platformAesEcbBlock()
    private val hit = G6ScanHit(
        id = "AA:BB:CC:DD:EE:FF",
        name = "Dexcom56",
        rssi = -62,
        serviceUuids = listOf(G6RadioUuids.ADVERTISEMENT),
    )

    @Test
    fun aBondedCycleEmitsLiveGlucoseAndRecordsTheLog() {
        G6CommLog.shared.clear()
        val log = G6CommLog()
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, "23003c012f01cd021f247bae".g6Hex()),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
            packet(G6Characteristic.CONTROL, version(180)),
        )
        val listener = RecordingListener()
        val store = store()
        val result = driver(gatt = gatt, store = store, log = log).runOnce(listener)

        val read = assertIs<G6CycleResult.Read>(result)
        assertEquals(204, read.live?.mgDl)
        assertEquals(204, listener.live.single().mgDl)
        assertTrue(read.backfill.isEmpty())
        assertTrue(read.snapshot.anubis)
        assertEquals(true, read.snapshot.bonded)
        assertEquals(read.live?.timestampDexSeconds, store.lastDexSeconds)
        assertEquals(G6Opcode.AUTH_REQUEST_TX, opcode(gatt.writes[0]))
        assertEquals(G6Opcode.DISCONNECT_TX, opcode(gatt.writes.last()))
        assertTrue(log.lines(2_000_000L).any { it.text.startsWith("DEXCOM_G6_BG: OK mg/dL=204") })
        assertTrue(log.lines(2_000_000L).any { it.text.startsWith("DEXCOM_G6_SCAN: OK") })
        assertTrue(
            G6CommLog.shared.lines(Clock.System.now().toEpochMilliseconds()).any { "DEXCOM_G6_SCAN" in it.text },
        )
        assertTrue(gatt.disconnectCount >= 1)
    }

    @Test
    fun anUnbondedTransmitterBondsBeforeTheTimeRequest() {
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x00)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
        )
        val result = driver(gatt = gatt, readBattery = false, readVersion = false).runOnce()
        assertIs<G6CycleResult.Read>(result)
        assertEquals(1, gatt.bondCalls)
        assertEquals(G6Opcode.KEEP_ALIVE, opcode(gatt.writes[2]))
        assertEquals(G6Opcode.BOND_REQUEST, opcode(gatt.writes[3]))
        assertEquals(G6Opcode.TRANSMITTER_TIME_TX, opcode(gatt.writes[4]))
    }

    @Test
    fun bondingIsDeferredWithoutABondCall() {
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x00)),
        )
        val result = driver(gatt = gatt, bondingAllowed = false).runOnce()
        val failed = assertIs<G6CycleResult.Failed>(result)
        assertEquals("bond deferred", failed.reason)
        assertEquals(false, failed.retrySoon)
        assertEquals(0, gatt.bondCalls)
    }

    @Test
    fun aRejectedChallengeDropsTheBond() {
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x00, 0x00)),
        )
        gatt.bonded = true
        val store = store()
        store.bonded = true
        val log = G6CommLog()
        val result = driver(gatt = gatt, store = store, log = log).runOnce()
        val failed = assertIs<G6CycleResult.Failed>(result)
        assertTrue(failed.reason.contains("rejected the challenge"))
        assertEquals(1, gatt.removeBondCalls)
        assertEquals(false, store.bonded)
        assertTrue(log.lines(2_000_000L).any { it.text.startsWith("DEXCOM_G6_ERROR: FAIL") })
    }

    @Test
    fun backfillFramesAreEmittedWhenTheCrcMatches() {
        val previous = 5_000_000L
        val gatt = scripted(*backfillPackets(crcMatches = true, includeFrame = true))
        val store = store()
        store.lastDexSeconds = previous
        val listener = RecordingListener()
        val result = driver(
            gatt = gatt,
            store = store,
            readBattery = false,
            readVersion = false,
        ).runOnce(listener)
        val read = assertIs<G6CycleResult.Read>(result)
        assertEquals(1, read.backfill.size)
        assertEquals(204, read.backfill.single().mgDl)
        assertEquals(204, listener.backfill.single().single().mgDl)
        assertTrue(gatt.writes.any { opcode(it) == G6Opcode.GLUCOSE_BACKFILL_TX })
        val liveTime = read.live!!.timestampDexSeconds
        val backfillTime = read.backfill.maxOf { it.timestampDexSeconds }
        assertEquals(maxOf(previous, liveTime, backfillTime), store.lastDexSeconds)
        assertTrue(store.lastDexSeconds!! > previous)
    }

    @Test
    fun aCursorAheadOfTheReadingIsNotMovedBackward() {
        // Ahead of the live reading, but behind the transmitter clock: a normal state, kept.
        val ahead = 5_730_798L
        val gatt = bondedShort()
        val store = store()
        store.lastDexSeconds = ahead
        val result = driver(gatt = gatt, store = store, readBattery = false, readVersion = false).runOnce()
        assertIs<G6CycleResult.Read>(result)
        assertEquals(ahead, store.lastDexSeconds)
        assertTrue(gatt.writes.none { opcode(it) == G6Opcode.GLUCOSE_BACKFILL_TX })
    }

    @Test
    fun aCursorAheadOfTheTransmitterClockStartsAgainAfterAReset() {
        val gatt = bondedShort()
        val store = store()
        store.lastDexSeconds = 20_000_000L
        val result = driver(gatt = gatt, store = store, readBattery = false, readVersion = false).runOnce()
        val read = assertIs<G6CycleResult.Read>(result)
        assertEquals(read.live!!.timestampDexSeconds, store.lastDexSeconds)
    }

    @Test
    fun aBackfillWithNoFrameEndsTheCycleWithoutMovingTheCursor() {
        val previous = 5_000_000L
        val gatt = scripted(*backfillPackets(crcMatches = true, includeFrame = false))
        val store = store()
        store.lastDexSeconds = previous
        val listener = RecordingListener()
        val result = driver(
            gatt = gatt,
            store = store,
            readBattery = false,
            readVersion = false,
        ).runOnce(listener)
        assertIs<G6CycleResult.Read>(result)
        assertEquals(1, listener.live.size)
        assertTrue(listener.backfill.isEmpty())
        assertEquals(previous, store.lastDexSeconds)
        assertEquals(G6Opcode.DISCONNECT_TX, opcode(gatt.writes.last()))
    }

    @Test
    fun noBackfillIsAskedWhenTheLastStoredReadingIsTheOneBefore() {
        val gatt = bondedShort()
        val store = store()
        store.lastDexSeconds = 5_730_698L - 300L
        val result = driver(gatt = gatt, store = store, readBattery = false, readVersion = false).runOnce()
        assertIs<G6CycleResult.Read>(result)
        assertTrue(gatt.writes.none { opcode(it) == G6Opcode.GLUCOSE_BACKFILL_TX })
        assertEquals(5_730_698L, store.lastDexSeconds)
    }

    @Test
    fun controlIsOpenedOnceAfterTheAuthAndBeforeTheFirstControlWrite() {
        val gatt = bondedShort()
        assertIs<G6CycleResult.Read>(driver(gatt = gatt, readBattery = false, readVersion = false).runOnce())
        assertEquals(1, gatt.openControlCalls)
        // Auth request and challenge first, then the channel, then the time request.
        assertEquals(2, gatt.writesBeforeOpenControl)
        assertEquals(G6Opcode.TRANSMITTER_TIME_TX, opcode(gatt.writes[2]))
    }

    @Test
    fun pairingPausesAfterTwoFailedPairingsUntilRearm() {
        val store = store()
        fun unbonded(): ScriptedGatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x00)),
        ).also { it.bondAccepted = false }
        val first = unbonded()
        val second = unbonded()
        val third = unbonded()
        val gatts = ArrayDeque(listOf(first, second, third))
        val switching = SwitchingGatt { gatts.first() }
        val reading = G6CgmDriver(
            scanner = FakeScanner(listOf(hit)),
            gatt = switching,
            store = store.also { it.transmitterId = "123456" },
            log = G6CommLog(),
            nowMs = { 1_000_000L },
            sleep = {},
            readBattery = false,
            readVersion = false,
            newToken = { token },
        )
        assertIs<G6CycleResult.Failed>(reading.runOnce())
        gatts.removeFirst()
        assertIs<G6CycleResult.Failed>(reading.runOnce())
        gatts.removeFirst()
        val paused = assertIs<G6CycleResult.Failed>(reading.runOnce())
        assertEquals("bond deferred", paused.reason)
        assertEquals(1, first.bondCalls)
        assertEquals(1, second.bondCalls)
        assertEquals(0, third.bondCalls)
        reading.rearm()
        val again = unbonded()
        gatts.removeFirst()
        gatts.addLast(again)
        assertIs<G6CycleResult.Failed>(reading.runOnce())
        assertEquals(1, again.bondCalls)
    }

    @Test
    fun listenOnlyNeverWritesAndReadsWhatTheTransmitterSays() {
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
        )
        gatt.bonded = true
        val store = store()
        store.bonded = true
        val listener = RecordingListener()
        val result = driver(gatt = gatt, store = store, listenOnly = true).runOnce(listener)
        val read = assertIs<G6CycleResult.Read>(result)
        assertTrue(gatt.writes.isEmpty())
        assertEquals(1, gatt.openControlCalls)
        assertEquals(0, gatt.bondCalls)
        assertEquals(0, gatt.removeBondCalls)
        assertEquals(204, read.live?.mgDl)
        assertEquals(204, listener.live.single().mgDl)
        assertEquals(7_471_687L, read.snapshot.transmitterTimeDexSeconds)
        assertEquals(5_730_698L, store.lastDexSeconds)
        assertEquals(1_000_000L - 7_471_687L * 1000L, store.dexEpochMs)
    }

    @Test
    fun listenOnlyDatesAGlucoseWithTheLearnedClockWhenNoTimeIsHeard() {
        val gatt = scripted(packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()))
        val store = store()
        store.dexEpochMs = 1_000_000L - 5_730_758L * 1000L
        val result = driver(gatt = gatt, store = store, listenOnly = true).runOnce()
        val read = assertIs<G6CycleResult.Read>(result)
        assertEquals(5_730_758L, read.snapshot.transmitterTimeDexSeconds)
        assertTrue(gatt.writes.isEmpty())
    }

    @Test
    fun aPendingConnectIsUsedWhenThePlatformKeepsOneAndATimeoutScansNext() {
        var scans = 0
        val scanner = object : G6BleScanner {
            override fun startScan(listener: G6ScanListener) = Unit
            override fun stopScan() = Unit
            override fun isScanning(): Boolean = false
            override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
                scans += 1
                return null
            }
        }
        val gatt = bondedShort()
        gatt.pending = true
        val store = store()
        store.peripheralId = "peripheral-1"
        val reading = driver(scanner = scanner, gatt = gatt, store = store, readBattery = false, readVersion = false)
        assertIs<G6CycleResult.Read>(reading.runOnce(startDelaySeconds = 240))
        assertEquals(0, scans)
        assertEquals(240, gatt.pendingDelays.single())

        gatt.pendingAnswer = false
        val timedOut = assertIs<G6CycleResult.Failed>(reading.runOnce())
        assertEquals("pending connect timed out", timedOut.reason)
        assertEquals(0, scans)
        reading.runOnce()
        assertEquals(1, scans)
    }

    @Test
    fun theWaitAsksForAWakeAlarmAndEndsOnThePhoneClock() {
        var now = 1_000_000L
        val power = RecordingPower()
        lateinit var reading: G6CgmDriver
        val sleeps = mutableListOf<Long>()
        reading = G6CgmDriver(
            scanner = FakeScanner(emptyList()),
            gatt = scripted(),
            store = store().also { it.transmitterId = "123456" },
            log = G6CommLog(),
            nowMs = { now },
            // Deep sleep: one slice of thread time is a whole minute on the phone clock.
            sleep = { millis ->
                sleeps += millis
                now += 60_000L
                if (sleeps.size >= 10) reading.stop()
            },
            power = power,
            newToken = { token },
        )
        reading.run()
        // The first wait is the first fast retry (3 s): one slice, then the clock is past it.
        assertEquals(1_000_000L + G6ReconnectPolicy.FIRST_RETRY_MS, power.wakes.first())
        assertTrue(power.cancels >= 1)
        assertTrue(power.holds >= 1)
        assertEquals(power.holds, power.releases)
    }

    @Test
    fun aBackfillCrcMismatchDoesNotAdvanceTheCursor() {
        val previous = 5_000_000L
        val gatt = scripted(*backfillPackets(crcMatches = false, includeFrame = true))
        val store = store()
        store.lastDexSeconds = previous
        val listener = RecordingListener()
        val log = G6CommLog()
        val result = driver(
            gatt = gatt,
            store = store,
            log = log,
            readBattery = false,
            readVersion = false,
        ).runOnce(listener)
        assertIs<G6CycleResult.Read>(result)
        assertTrue(listener.backfill.isEmpty())
        assertEquals(previous, store.lastDexSeconds)
        assertTrue(log.lines(2_000_000L).any { "backfill crc does not match" in it.text })
    }

    @Test
    fun stopDuringTheGlucoseReplyLeavesTheCursorAlone() {
        val previous = 5_000_000L
        val store = store()
        store.lastDexSeconds = previous
        lateinit var reading: G6CgmDriver
        val gatt = bondedShort()
        gatt.onPacket = { packet ->
            val opcode = packet.bytes.firstOrNull()?.toInt()?.and(0xff)
            if (opcode == G6Opcode.GLUCOSE_RX) reading.stop()
        }
        val listener = RecordingListener()
        reading = driver(gatt = gatt, store = store, readBattery = false, readVersion = false)
        val result = reading.runOnce(listener)
        assertIs<G6CycleResult.Stopped>(result)
        assertEquals(1, listener.live.size)
        assertEquals(previous, store.lastDexSeconds)
        assertTrue(gatt.disconnectCount >= 1)
    }

    @Test
    fun aQueuedCalibrationIsWrittenAfterTransmitterTime() {
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, G6Crc16.append(byteArrayOf(0x35, 0, 0))),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
        )
        val store = store()
        val reading = driver(gatt = gatt, store = store, readBattery = false, readVersion = false)
        reading.enqueue(G6Command.Calibrate(120, 50L, 1_000_000L))
        val result = reading.runOnce()
        assertIs<G6CycleResult.Read>(result)
        assertTrue(gatt.writes.any { opcode(it) == G6Opcode.CALIBRATE_GLUCOSE_TX })
        assertTrue(store.pending().isEmpty())
    }

    @Test
    fun anAnsweredCalibrationIsAcceptedAndNotReportedAsLost() {
        // The machine used to record an Answered event for START and STOP only. A calibration
        // that was written, answered and CRC checked then fell through to the "Sent with no
        // answer" line, so the person was told it may not have happened. The sentence for Unknown
        // tells them NOT to ask again, which is the opposite of what a lost calibration needs.
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, G6Crc16.append(byteArrayOf(0x35, 0x02, 0))),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
        )
        val store = store()
        val reading = driver(gatt = gatt, store = store, readBattery = false, readVersion = false)
        reading.enqueue(G6Command.Calibrate(120, 50L, 1_000_000L))
        reading.runOnce()

        val outcome = assertIs<G6CommandOutcome.Accepted>(reading.outcome)
        assertEquals(G6CommandKind.CALIBRATE, outcome.kind)
        assertEquals(0x02, outcome.received, "the raw answer byte must reach the caller")
        assertTrue(store.pending().isEmpty(), "a sent command leaves the store")
    }

    @Test
    fun aCalibrationTooOldToSendIsReportedAndLeavesTheStore() {
        // The queue drops a fingerstick older than five minutes. That used to be a log line only:
        // no event, so the screen kept the Queued it wrote when the person pressed, for ever, and
        // the entry stayed in the store and was dropped again on every later cycle. Since every
        // action is refused while one command is pending, that bricked the whole card.
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
        )
        val store = store()
        val reading = driver(gatt = gatt, store = store, readBattery = false, readVersion = false)
        // nowMs in this harness is 1_000_000. A prick at 500_000 is eight minutes old.
        reading.enqueue(G6Command.Calibrate(120, G6Command.AT_SEND_TIME, 500_000L))
        assertIs<G6CommandOutcome.Queued>(reading.outcome)
        reading.runOnce()

        val outcome = assertIs<G6CommandOutcome.NotSent>(reading.outcome)
        assertEquals(G6CommandKind.CALIBRATE, outcome.kind)
        assertTrue(store.pending().isEmpty(), "a dropped command must not be read back for ever")
        assertTrue(gatt.writes.none { opcode(it) == G6Opcode.CALIBRATE_GLUCOSE_TX }, "nothing was sent")
    }

    @Test
    fun aLinkLostAfterTheBytesWentOutStillSaysWhatHappened() {
        // A radio error leaves runSession through its catch, and that path never drained the
        // events, so a start whose bytes had already gone out stayed on "waiting for the
        // transmitter" for ever. The honest answer is Unknown: it may have acted, so asking again
        // may act twice.
        val gatt = scripted(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
        )
        gatt.breakLinkAfterWrite = G6Opcode.SESSION_START_TX
        val reading = driver(gatt = gatt, store = store(), readBattery = false, readVersion = false)
        reading.enqueue(G6Command.StartSensor(G6Command.AT_SEND_TIME, 1_700_000_000L, G6SensorCode.NONE))
        val result = reading.runOnce()

        assertIs<G6CycleResult.Failed>(result)
        assertTrue(gatt.writes.any { opcode(it) == G6Opcode.SESSION_START_TX }, "the bytes did go out")
        val outcome = assertIs<G6CommandOutcome.Unknown>(reading.outcome)
        assertEquals(G6CommandKind.START, outcome.kind)
    }

    @Test
    fun aMissingAdvertisementRetriesAndARadioErrorDisconnects() {
        val log = G6CommLog()
        val missed = driver(scanner = FakeScanner(emptyList()), log = log).runOnce()
        val failed = assertIs<G6CycleResult.Failed>(missed)
        assertEquals("scan timed out", failed.reason)
        assertTrue(failed.retrySoon)
        assertTrue(log.lines(2_000_000L).any { "scan timed out" in it.text })

        val gatt = scripted()
        gatt.connectError = "gatt down"
        val radio = driver(gatt = gatt).runOnce()
        val broken = assertIs<G6CycleResult.Failed>(radio)
        assertEquals("gatt down", broken.reason)
        assertTrue(gatt.disconnectCount >= 1)
    }

    @Test
    fun aWrongNameIsNotConnectedAndAMissingIdDoesNotScan() {
        val scanner = FakeScanner(
            listOf(hit.copy(name = "DXCM56"), hit.copy(serviceUuids = listOf("0000180a-0000-1000-8000-00805f9b34fb"))),
        )
        val missed = driver(scanner = scanner).runOnce()
        assertEquals("scan timed out", assertIs<G6CycleResult.Failed>(missed).reason)

        val store = G6SessionStore(G6MemoryPrefs())
        val result = driver(store = store, configure = false).runOnce()
        val failed = assertIs<G6CycleResult.Failed>(result)
        assertEquals("transmitter id is missing", failed.reason)
        assertEquals(false, failed.retrySoon)
    }

    @Test
    fun stopBeforeRunDoesNotScan() {
        var scans = 0
        val scanner = object : G6BleScanner {
            override fun startScan(listener: G6ScanListener) = Unit
            override fun stopScan() = Unit
            override fun isScanning(): Boolean = false
            override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
                scans += 1
                return null
            }
        }
        val reading = driver(scanner = scanner)
        reading.stop()
        reading.run()
        assertEquals(0, scans)
    }

    @Test
    fun runRetriesAFailureThenStops() {
        var scans = 0
        val scanner = object : G6BleScanner {
            override fun startScan(listener: G6ScanListener) = Unit
            override fun stopScan() = Unit
            override fun isScanning(): Boolean = false
            override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
                scans += 1
                return null
            }
        }
        lateinit var reading: G6CgmDriver
        val sleeps = mutableListOf<Long>()
        reading = driver(scanner = scanner, sleep = { millis ->
            sleeps += millis
            if (scans >= 2) reading.stop()
        })
        reading.run()
        assertTrue(scans >= 2)
        assertEquals(G6ReconnectPolicy.FIRST_RETRY_MS, sleeps.take(3).sum())
    }

    @Test
    fun fiveScanFailuresReachTheQuietGap() {
        var scans = 0
        val scanner = object : G6BleScanner {
            override fun startScan(listener: G6ScanListener) = Unit
            override fun stopScan() = Unit
            override fun isScanning(): Boolean = false
            override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
                scans += 1
                return null
            }
        }
        lateinit var reading: G6CgmDriver
        val sleeps = mutableListOf<Long>()
        val log = G6CommLog()
        reading = driver(scanner = scanner, log = log, sleep = { millis ->
            sleeps += millis
            if (scans >= 5) reading.stop()
        })
        reading.run()
        assertTrue(scans >= 5)
        assertTrue(sleeps.sum() >= G6ReconnectPolicy.QUIET_GAP_MS)
        assertTrue(log.lines(2_000_000L).any { "in ${G6ReconnectPolicy.QUIET_GAP_MS}ms" in it.text })
    }

    @Test
    fun aNewTokenIsAskedForEveryConnection() {
        var asked = 0
        val store = store()
        store.transmitterId = "123456"
        val reading = G6CgmDriver(
            scanner = FakeScanner(listOf(hit)),
            gatt = SwitchingGatt { bondedShort() },
            store = store,
            nowMs = { 1_000_000L },
            sleep = {},
            readBattery = false,
            readVersion = false,
            newToken = {
                asked += 1
                token
            },
        )
        reading.runOnce()
        reading.runOnce()
        assertEquals(2, asked)
    }

    @Test
    fun reconnectDelaysStayShortInsideTheAdvertisingWindow() {
        assertEquals(3_000L, G6ReconnectPolicy.delayAfterFailure(1, retrySoon = true))
        assertEquals(9_000L, G6ReconnectPolicy.delayAfterFailure(3, retrySoon = true))
        assertEquals(G6ReconnectPolicy.QUIET_GAP_MS, G6ReconnectPolicy.delayAfterFailure(1, retrySoon = false))
        assertEquals(G6ReconnectPolicy.QUIET_GAP_MS, G6ReconnectPolicy.delayAfterFailure(4, retrySoon = true))
        assertEquals(3_000L, G6ReconnectPolicy.gapAfterReading(0L, G6ReconnectPolicy.READING_PERIOD_MS))
        assertTrue(!g6HitMatches(G6TransmitterId("123456"), hit.copy(name = "DXCM56")))
        assertTrue(g6HitMatches(G6TransmitterId("123456"), hit.copy(name = null, serviceUuids = emptyList())))
    }

    private fun bondedShort(): ScriptedGatt = scripted(
        packet(G6Characteristic.AUTHENTICATION, authRx()),
        packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
        packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
        packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
        packet(G6Characteristic.CONTROL, byteArrayOf(0)),
    )

    private fun driver(
        scanner: G6BleScanner = FakeScanner(listOf(hit)),
        gatt: ScriptedGatt = scripted(),
        store: G6SessionStore = store(),
        log: G6CommLog = G6CommLog(),
        bondingAllowed: Boolean = true,
        readBattery: Boolean = true,
        readVersion: Boolean = true,
        configure: Boolean = true,
        sleep: (Long) -> Unit = {},
        listenOnly: Boolean = false,
    ): G6CgmDriver {
        if (configure) {
            if (store.transmitterId.isEmpty()) store.transmitterId = "123456"
        }
        return G6CgmDriver(
            scanner = scanner,
            gatt = gatt,
            store = store,
            log = log,
            nowMs = { 1_000_000L },
            sleep = sleep,
            bondingAllowed = { bondingAllowed },
            readBattery = readBattery,
            readVersion = readVersion,
            listenOnly = { listenOnly },
            newToken = { token },
        )
    }

    private fun store(): G6SessionStore = G6SessionStore(G6MemoryPrefs())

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

    private fun backfillPackets(crcMatches: Boolean, includeFrame: Boolean): Array<G6Packet> {
        val record = "8a715700cc0006ff".g6Hex()
        val frame = byteArrayOf(1, 0, 0, 0, 0, 0) + record
        val crc = if (crcMatches) G6Crc16.value(frame) else G6Crc16.value(frame) xor 0xffff
        val body = ByteArray(18)
        body[0] = G6Opcode.GLUCOSE_BACKFILL_RX.toByte()
        body[2] = 1
        // Start and end of the answer: the one record in the frame, 0x0057718a.
        for (at in listOf(4, 8)) {
            body[at] = 0x8a.toByte()
            body[at + 1] = 0x71
            body[at + 2] = 0x57
            body[at + 3] = 0x00
        }
        body[12] = (frame.size and 0xff).toByte()
        body[13] = ((frame.size shr 8) and 0xff).toByte()
        body[16] = (crc and 0xff).toByte()
        body[17] = ((crc shr 8) and 0xff).toByte()
        val packets = mutableListOf(
            packet(G6Characteristic.AUTHENTICATION, authRx()),
            packet(G6Characteristic.AUTHENTICATION, byteArrayOf(0x05, 0x01, 0x01)),
            packet(G6Characteristic.CONTROL, "2500470272007cff710001000000fa1d".g6Hex()),
            packet(G6Characteristic.CONTROL, "3100680a00008a715700cc0006ffc42a".g6Hex()),
            packet(G6Characteristic.CONTROL, G6Crc16.append(body)),
            packet(G6Characteristic.CONTROL, byteArrayOf(0)),
        )
        if (includeFrame) packets += packet(G6Characteristic.BACKFILL, frame)
        return packets.toTypedArray()
    }

    private fun opcode(write: G6Write): Int = write.bytes[0].toInt() and 0xff

    private fun packet(characteristic: G6Characteristic, bytes: ByteArray) = G6Packet(characteristic, bytes)

    private fun scripted(vararg packets: G6Packet) = ScriptedGatt(packets.toList())
}

private class RecordingListener : G6ReadingListener {
    val live = mutableListOf<G6GlucosePoint>()
    val backfill = mutableListOf<List<G6GlucosePoint>>()
    val statuses = mutableListOf<G6StatusSnapshot>()

    override fun onStatus(snapshot: G6StatusSnapshot) {
        statuses += snapshot
    }

    override fun onLive(point: G6GlucosePoint, snapshot: G6StatusSnapshot) {
        live += point
    }

    override fun onBackfill(points: List<G6GlucosePoint>, snapshot: G6StatusSnapshot) {
        backfill += points
    }
}

private class FakeScanner(private val hits: List<G6ScanHit>) : G6BleScanner {
    override fun startScan(listener: G6ScanListener) = Unit
    override fun stopScan() = Unit
    override fun isScanning(): Boolean = false
    override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? =
        hits.firstOrNull(accept)
}

private class ScriptedGatt(packets: List<G6Packet>) : G6GattClient {
    val writes = mutableListOf<G6Write>()
    private val incoming = ArrayDeque(packets)
    var connectError: String? = null
    var disconnectCount = 0
    var bondCalls = 0
    var removeBondCalls = 0
    var bonded = false
    var bondAccepted = true
    var onPacket: ((G6Packet) -> Unit)? = null

    /** Opcode after whose write the link breaks, the way a real radio drops mid-cycle. */
    var breakLinkAfterWrite: Int? = null
    private var linkBroken = false
    var openControlCalls = 0
    var writesBeforeOpenControl = -1
    var pending = false
    var pendingAnswer = true
    val pendingDelays = mutableListOf<Int>()

    override val keepsPendingConnect: Boolean get() = pending

    override fun connect(deviceAddress: String) {
        connectError?.let { error(it) }
    }

    override fun connectPending(deviceAddress: String, startDelaySeconds: Int, timeoutMs: Long): Boolean {
        pendingDelays += startDelaySeconds
        return pendingAnswer
    }

    override fun openControl() {
        openControlCalls += 1
        if (writesBeforeOpenControl < 0) writesBeforeOpenControl = writes.size
    }

    override fun disconnect() {
        disconnectCount += 1
    }

    override fun isConnected(): Boolean = true

    override fun lastLinkDownStatus(): Int? = null

    override fun write(characteristic: G6Characteristic, bytes: ByteArray) {
        writes += G6Write(characteristic, bytes.copyOf())
        if (bytes.firstOrNull()?.toInt()?.and(0xff) == breakLinkAfterWrite) linkBroken = true
    }

    override fun awaitPacket(timeoutMs: Long): G6Packet? {
        if (linkBroken) error("link lost")
        if (incoming.isEmpty()) return null
        val next = incoming.removeFirst()
        onPacket?.invoke(next)
        return next
    }

    override fun isBonded(): Boolean = bonded

    override fun createBond(): Boolean {
        bondCalls += 1
        return true
    }

    override fun awaitBondComplete(timeoutMs: Long): Boolean {
        bonded = bondAccepted
        return bondAccepted
    }

    override fun removeBond(): Boolean {
        removeBondCalls += 1
        bonded = false
        return true
    }
}

/** Hands every call to the gatt [current] gives, so one driver can meet a new script per connection. */
private class SwitchingGatt(private val current: () -> G6GattClient) : G6GattClient {
    private var active: G6GattClient? = null
    private fun gatt(): G6GattClient = active ?: current().also { active = it }

    override fun connect(deviceAddress: String) {
        active = current()
        active!!.connect(deviceAddress)
    }

    override fun openControl() = gatt().openControl()
    override fun disconnect() {
        active?.disconnect()
    }

    override fun isConnected(): Boolean = gatt().isConnected()
    override fun lastLinkDownStatus(): Int? = gatt().lastLinkDownStatus()
    override fun write(characteristic: G6Characteristic, bytes: ByteArray) = gatt().write(characteristic, bytes)
    override fun awaitPacket(timeoutMs: Long): G6Packet? = gatt().awaitPacket(timeoutMs)
    override fun isBonded(): Boolean = gatt().isBonded()
    override fun createBond(): Boolean = gatt().createBond()
    override fun awaitBondComplete(timeoutMs: Long): Boolean = gatt().awaitBondComplete(timeoutMs)
    override fun removeBond(): Boolean = gatt().removeBond()
}

private class RecordingPower : G6Power {
    val wakes = mutableListOf<Long>()
    var cancels = 0
    var holds = 0
    var releases = 0

    override fun wakeAt(epochMs: Long): Boolean {
        wakes += epochMs
        return true
    }

    override fun cancelWake() {
        cancels += 1
    }

    override fun holdCpu(maxMs: Long): G6CpuHold {
        holds += 1
        return G6CpuHold { releases += 1 }
    }
}

private class G6MemoryPrefs : G6Prefs {
    private val strings = mutableMapOf<String, String>()
    private val longs = mutableMapOf<String, Long>()
    private val ints = mutableMapOf<String, Int>()
    private val bools = mutableMapOf<String, Boolean>()

    override fun getString(key: String): String? = strings[key]

    override fun getLong(key: String, defaultValue: Long): Long = longs[key] ?: defaultValue

    override fun getInt(key: String, defaultValue: Int): Int = ints[key] ?: defaultValue

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bools[key] ?: defaultValue

    override fun contains(key: String): Boolean =
        strings.containsKey(key) || longs.containsKey(key) || ints.containsKey(key) || bools.containsKey(key)

    override fun edit(block: G6Prefs.Editor.() -> Unit) {
        Editor().block()
    }

    private inner class Editor : G6Prefs.Editor {
        override fun putString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override fun putLong(key: String, value: Long) {
            longs[key] = value
        }

        override fun putInt(key: String, value: Int) {
            ints[key] = value
        }

        override fun putBoolean(key: String, value: Boolean) {
            bools[key] = value
        }

        override fun remove(key: String) {
            strings.remove(key)
            longs.remove(key)
            ints.remove(key)
            bools.remove(key)
        }

        override fun clear() {
            strings.clear()
            longs.clear()
            ints.clear()
            bools.clear()
        }
    }
}
