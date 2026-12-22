package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import app.aaps.plugins.source.compose.CgmWarmupPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DexcomG6ScreenTest {

    @Test
    fun phasesFollowTheSharedWarmupWords() {
        assertEquals(CgmWarmupPhase.IDLE, dexcomG6Phase(null, running = false))
        assertEquals(CgmWarmupPhase.CONNECTING, dexcomG6Phase(null, running = true))
        assertEquals(CgmWarmupPhase.WARMING, dexcomG6Phase(snap(phase = G6SessionPhase.READING, inWarmup = true), true))
        assertEquals(CgmWarmupPhase.FAILED, dexcomG6Phase(snap(sensorFailed = true), true))
        assertEquals(CgmWarmupPhase.FAILED, dexcomG6Phase(snap(stopped = true), true))
        assertEquals(CgmWarmupPhase.PAIRING, dexcomG6Phase(snap(phase = G6SessionPhase.WAITING_FOR_BOND), true))
        assertEquals(CgmWarmupPhase.READY, dexcomG6Phase(snap(glucose = 120, hasSession = true), false))
        assertEquals(
            CgmWarmupPhase.RECONNECTING,
            dexcomG6Phase(snap(phase = G6SessionPhase.CLOSED, failure = "scan timed out"), true),
        )
    }

    @Test
    fun warmupRemainingUsesTwoHoursOnTheTransmitterClock() {
        val snap = snap(
            inWarmup = true,
            sessionStart = 1_000L,
            transmitter = 4_600L,
        )
        assertEquals(3_600_000L, dexcomG6RemainingMs(snap))
        assertNull(dexcomG6RemainingMs(snap.copy(inWarmup = false)))
    }

    @Test
    fun calibrationBatteryAndModelAreMappedForTheScreen() {
        assertEquals(DexcomG6CalibrationUi.WARMUP, dexcomG6Calibration(snap(inWarmup = true)))
        assertEquals(DexcomG6CalibrationUi.NEEDED, dexcomG6Calibration(snap(needsCalibration = true, hasSession = true)))
        assertEquals(DexcomG6CalibrationUi.STOPPED, dexcomG6Calibration(snap(stopped = true, sensorFailed = true)))
        assertEquals("3.12 V", dexcomG6BatteryText(312))
        assertEquals("0.05 V", dexcomG6BatteryText(5))
        assertNull(dexcomG6BatteryText(0))
        assertEquals("Anubis", dexcomG6ModelLabel(snap(anubis = true)))
        assertEquals("ONE", dexcomG6ModelLabel(snap(model = G6TransmitterModel.ONE)))
        assertEquals("1:05:09", dexcomG6DurationText(3_909_000L))
        assertEquals("04:02", dexcomG6DurationText(242_000L))
    }

    @Test
    fun aMissingIdIsVisibleAndAReadySnapshotKeepsTheGlucose() {
        val ready = dexcomG6Screen(
            snapshot = snap(glucose = 204, hasSession = true, firmware = "1.6.5.27", battery = 300, days = 12),
            transmitterId = "8abcde",
            running = true,
        )
        assertEquals(CgmWarmupPhase.READY, ready.warmup.phase)
        assertEquals(204, ready.glucoseMgDl)
        assertEquals("3.00 V", ready.battery)
        assertEquals("1.6.5.27", ready.firmware)
        assertEquals(12, ready.runtimeDays)
        assertTrue(ready.sessionUp)
        assertEquals(false, ready.idMissing)
        assertEquals("8ABCDE", ready.transmitterId)

        val missing = dexcomG6Screen(null, "abc", running = false)
        assertTrue(missing.idMissing)
        assertEquals(CgmWarmupPhase.IDLE, missing.warmup.phase)
    }

    @Test
    fun aReconnectKeepsTheLastGlucoseAndAStopIsNotReady() {
        val ready = dexcomG6Screen(
            snapshot = snap(glucose = 204, hasSession = true, firmware = "1.6.5.27", battery = 300),
            transmitterId = "8ABCDE",
            running = true,
        )
        val reconnect = dexcomG6Screen(
            snapshot = snap(phase = G6SessionPhase.CLOSED, failure = "scan timed out"),
            transmitterId = "8ABCDE",
            running = true,
            previous = ready,
        )
        assertEquals(CgmWarmupPhase.RECONNECTING, reconnect.warmup.phase)
        assertEquals(204, reconnect.glucoseMgDl)
        assertEquals("3.00 V", reconnect.battery)
        assertEquals("1.6.5.27", reconnect.firmware)

        val stopped = dexcomG6Screen(
            snapshot = snap(glucose = 204, hasSession = true),
            transmitterId = "8ABCDE",
            running = false,
            previous = ready,
            pluginStopped = true,
        )
        assertEquals(CgmWarmupPhase.IDLE, stopped.warmup.phase)
        assertEquals(204, stopped.glucoseMgDl)

        val cleared = dexcomG6Screen(
            snapshot = snap(glucose = 204, hasSession = true),
            transmitterId = "",
            running = false,
            previous = ready,
        )
        assertEquals(CgmWarmupPhase.IDLE, cleared.warmup.phase)
        assertNull(cleared.glucoseMgDl)
        assertNull(cleared.battery)
    }

    @Test
    fun noticesStayQuietAcrossReconnectAndATransientError() {
        val gate = DexcomG6NoticeGate()
        assertEquals(DexcomG6Notice.WARMUP, gate.onReading(CgmWarmupPhase.WARMING, sensorFailed = false))
        assertNull(gate.onReading(CgmWarmupPhase.CONNECTING, sensorFailed = false))
        assertNull(gate.onReading(CgmWarmupPhase.PAIRING, sensorFailed = false))
        assertNull(gate.onReading(CgmWarmupPhase.WARMING, sensorFailed = false))
        assertEquals(DexcomG6Notice.READY, gate.onReading(CgmWarmupPhase.READY, sensorFailed = false))
        assertNull(gate.onReading(CgmWarmupPhase.RECONNECTING, sensorFailed = false))
        assertNull(gate.onReading(CgmWarmupPhase.FAILED, sensorFailed = false))
        assertEquals(DexcomG6Notice.SENSOR_FAILED, gate.onReading(CgmWarmupPhase.FAILED, sensorFailed = true))
        assertNull(gate.onReading(CgmWarmupPhase.FAILED, sensorFailed = true))
    }

    @Test
    fun the_screen_claims_a_start_only_when_the_transmitter_shows_the_session() {
        // The card reads this flag. If it could be set from our own record of asking, the screen
        // would say "started" for a command that is still sitting in the queue.
        val asked = G6CommandOutcome.Accepted(
            kind = G6CommandKind.START,
            received = 0x01,
            sessionStartDexSeconds = 100L,
            atMs = 1L,
        )
        val noSession = dexcomG6Screen(
            snapshot = snap(hasSession = false, sessionStart = null),
            transmitterId = "8ABCDE",
            running = true,
            commandOutcome = asked,
        )
        assertFalse(noSession.startConfirmed, "accepted is not started")

        val withSession = dexcomG6Screen(
            snapshot = snap(hasSession = true, sessionStart = 100L),
            transmitterId = "8ABCDE",
            running = true,
            commandOutcome = asked,
        )
        assertTrue(withSession.startConfirmed)

        val queued = dexcomG6Screen(
            snapshot = snap(hasSession = true, sessionStart = 100L),
            transmitterId = "8ABCDE",
            running = true,
            commandOutcome = G6CommandOutcome.Queued(G6CommandKind.START, queuedAtMs = 1L),
        )
        assertFalse(queued.startConfirmed, "a queued command has reached nothing")
    }

    @Test
    fun the_trend_rate_is_never_carried_over_from_an_older_snapshot() {
        // Every displayed value survives a tick with no fresh snapshot, on purpose. The rate must
        // not: it answers "is glucose moving NOW", which decides whether a calibration may go to
        // the transmitter, and a remembered rate answers a different question.
        val fresh = dexcomG6Screen(
            snapshot = snap(glucose = 120, hasSession = true, rate = 0.4),
            transmitterId = "8ABCDE",
            running = true,
        )
        val stale = dexcomG6Screen(
            snapshot = null,
            transmitterId = "8ABCDE",
            running = true,
            previous = fresh,
        )
        assertEquals(0.4, fresh.trendRateMgDlPerMin, "the fresh snapshot really carries a rate")
        assertEquals(fresh.glucoseMgDl, stale.glucoseMgDl, "the reading is still shown")
        assertNull(stale.trendRateMgDlPerMin, "but the rate is not carried over")
    }

    private fun snap(
        phase: G6SessionPhase = G6SessionPhase.CLOSED,
        inWarmup: Boolean = false,
        sensorFailed: Boolean = false,
        stopped: Boolean = false,
        needsCalibration: Boolean = false,
        hasSession: Boolean = false,
        glucose: Int? = null,
        failure: String? = null,
        sessionStart: Long? = null,
        transmitter: Long? = null,
        anubis: Boolean = false,
        model: G6TransmitterModel = G6TransmitterModel.G6,
        firmware: String? = null,
        battery: Int? = null,
        days: Int? = null,
        rate: Double? = null,
    ) = G6StatusSnapshot(
        phase = phase,
        model = model,
        transmitterId = "8ABCDE",
        slot = 2,
        inWarmup = inWarmup,
        sensorFailed = sensorFailed,
        needsCalibration = needsCalibration,
        stopped = stopped,
        glucoseMgDl = glucose,
        trendRateMgDlPerMin = rate,
        hasSensorSession = hasSession,
        lastFailure = failure,
        sessionStartDexSeconds = sessionStart,
        transmitterTimeDexSeconds = transmitter,
        anubis = anubis,
        firmware = firmware,
        batteryVoltageAHundredths = battery,
        runtimeDays = days,
    )
}
