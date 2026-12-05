package app.aaps.pump.omnipod.dashctl.ios.plugin

import app.aaps.core.data.model.BS
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.pump.omnipod.dashctl.comm.connection.DashConnectResult
import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.comm.session.FakeDashPod.Packet
import app.aaps.pump.omnipod.dashctl.ios.pump.DashPumpOnFakePod
import app.aaps.pump.omnipod.dashctl.parity.parityHex
import app.aaps.pump.omnipod.dashctl.pod.command.base.CommandType
import app.aaps.pump.omnipod.dashctl.pod.definition.BasalProgram
import app.aaps.pump.omnipod.dashctl.session.DashCommandConfirmation
import app.aaps.pump.omnipod.dashctl.session.DashCommandKind
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import app.aaps.pump.omnipod.dashctl.session.DashTempBasal
import app.aaps.pump.omnipod.dashctl.util.BasalOnlyProfile
import app.aaps.pump.omnipod.dashctl.util.mapProfileToBasalProgram
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/**
 * Q3 of the Omnipod 5 port: every dose recovery case of milos/o5 `O5DoseRecoveryTest` (pinned at
 * `b6aedf874b`), one test each, run on the Dash recovery of this module: the open command of the pod
 * state (`DashActiveCommand`, decided by a status, `DashCommandConfirmation`), the last bolus, and the
 * `PumpSync` recorder. Each test is named after the milos/o5 case it answers. The table of cases, with
 * what milos/o5 does and what happens here, is in `docs/o5-kmp/PLAN.md`, section 0.
 *
 * The same stack as `IosDashPluginPumpTest`: the real driver against the simulated pod, the `PumpSync`
 * recorder and [DashPluginRules] wired as `IosDashDriverHost` wires them. The pod is a Dash pod: the
 * recovery does not depend on the pod type, it reads the sequence of the last programming command and
 * the delivery status, which both pods report the same way.
 *
 * The main difference in the mechanism: milos/o5 may send a stop while the bolus is still not
 * confirmed, so its later status can carry the sequence of the stop and say nothing about the bolus; it
 * keeps that case open. Here nothing that programs the pod is sent while a command is still open: a
 * status is read first. So the sequence a status reports always belongs to the last command sent, and
 * the milos/o5 cases about a "cancel sequence" end here in a decided outcome, never in a guess.
 *
 * Message numbers after a fresh pairing: 1-4 pairing, 5-6 session, 7 the first command and 8 its ACK.
 */
class O5DoseRecoveryCasesTest {

    private val f = DashPumpOnFakePod()
    private val pumpSync = RecordingDashPumpSync()
    private val notices = RecordingNotificationManager(NameTextResolver)
    private val queue = RecordingCommandQueue()

    private val recorder = DashPumpSyncRecorder(
        pumpSync = pumpSync,
        aapsLogger = SilentPodLogger,
        countAsTakenWhileUnknown = f.stateManager::countAsTakenWhileUnknown,
        serialNumber = { f.stateManager.uniqueId?.toString() ?: IosDashPluginPump.PUMP_SERIAL_FOR_FAKE_TBR },
    )

    private val rules = DashPluginRules(
        driver = f.pump,
        stateManager = f.stateManager,
        pumpSync = pumpSync,
        notificationManager = notices,
        readBoolean = { key: BooleanNonPreferenceKey -> key.defaultValue },
        readInt = { key: IntNonPreferenceKey -> key.defaultValue },
        rh = NameTextResolver,
        aapsLogger = SilentPodLogger,
        commandQueue = { queue },
        rxBus = { RecordingRxBus() },
        uiInteraction = { RecordingUiInteraction() },
        serialNumber = { f.stateManager.uniqueId?.toString() ?: IosDashPluginPump.PUMP_SERIAL_FOR_FAKE_TBR },
        launch = { },
        now = { f.nowMs },
    )

    private val pump = IosDashPluginPump(f.pump, f.stateManager, recorder, rules, SilentPodLogger, now = { f.nowMs })

    init {
        f.onOutcome = {
            recorder.onOutcome(it)
            rules.onOutcome(it)
        }
        f.onSent = recorder::onCommandSent
        f.nowMs = SENT_AT
    }

    @AfterTest
    fun closePod() {
        f.pod.close()
        f.pod.assertNoProblems()
    }

    private fun bolus(units: Double, type: BS.Type = BS.Type.NORMAL) = DetailedBolusInfo().apply {
        insulin = units
        bolusType = type
    }

    private fun bolusLine(at: Long, units: Double, type: BS.Type?) =
        "bolus(timestamp=$at, amount=$units, type=$type, pumpId=$at, pumpType=OMNIPOD_DASH, serial=$SERIAL)"

    private fun tempBasalLine(at: Long, rate: Double, durationMs: Long, type: PumpSync.TemporaryBasalType) =
        "tempBasal(timestamp=$at, rate=$rate, duration=$durationMs, isAbsolute=true, type=$type, pumpId=$at, pumpType=OMNIPOD_DASH, serial=$SERIAL)"

    private fun stopLine(at: Long) = "stopTempBasal(timestamp=$at, endPumpId=$at, pumpType=OMNIPOD_DASH, serial=$SERIAL)"

    private fun tempBasalLines() = pumpSync.calls.filter { it.startsWith("tempBasal(") }
    private fun bolusLines() = pumpSync.calls.filter { it.startsWith("bolus(") }

    /** The pod runs [PROGRAM] (1 U/h all day), so a temp basal below 1 U/h is "below the schedule". */
    private fun runProgramOfOneUnit() {
        f.stateManager.overwriteForTest { it.copy(basalProgram = PROGRAM) }
    }

    /** The pod takes the command and answers with a NAK, not a status: the command stays open. */
    private fun takenWithNakFor(which: (ByteArray) -> Boolean) {
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            val answer = normal(command)
            if (which(command)) parityHex(NAK) else answer
        }
    }

    private fun reconnect() {
        f.pod.dropLinkWhileAnswering = null
        f.pod.dropLinkOnPhoneMessage = null
        assertSame(DashConnectResult.SessionReady, f.reconnect())
    }

    // ---------------------------------------------------------------- temp basal and basal program

    @Test
    fun `milos o5 lost temp response restores original type and delivery once`() = runTest {
        f.pairAndConnect()
        runProgramOfOneUnit()
        pump.getPumpStatus("first status")
        // Status 7-8, the temp basal is message 9: the pod takes it, its answer is lost.
        f.pod.dropLinkWhileAnswering = 9 to 0

        assertFalse(pump.setTempBasalAbsolute(0.7, 30, false, PumpSync.TemporaryBasalType.EMULATED_PUMP_SUSPEND).success)
        assertTrue(tempBasalLines().isEmpty(), "below the schedule: not counted while its outcome is not known")

        f.nowMs = SENT_AT + 10 * ONE_MINUTE
        reconnect()
        pump.getPumpStatus("decide the open temp basal")
        pump.getPumpStatus("a second status")

        assertEquals(
            listOf(tempBasalLine(SENT_AT, 0.7, 30 * ONE_MINUTE, PumpSync.TemporaryBasalType.EMULATED_PUMP_SUSPEND)),
            tempBasalLines(),
            "written once, at the send time, with the type of its call"
        )
        assertEquals(DashTempBasal(startTimeMs = SENT_AT, rate = 0.7, durationInMinutes = 30), f.stateManager.tempBasal)
        assertNull(f.stateManager.activeCommand)
    }

    @Test
    fun `milos o5 accepted expired temp is recorded without a running temp`() = runTest {
        f.pairAndConnect()
        runProgramOfOneUnit()
        pump.getPumpStatus("first status")
        f.pod.dropLinkWhileAnswering = 9 to 0
        assertFalse(pump.setTempBasalAbsolute(0.5, 30, false, PumpSync.TemporaryBasalType.NORMAL).success)

        // Two hours later: the pod took the temp basal (its sequence) and it has ended.
        f.nowMs = SENT_AT + 120 * ONE_MINUTE
        f.tempBasalRunning = false
        reconnect()
        pump.getPumpStatus("decide the open temp basal")
        pump.getPumpStatus("a second status")

        assertEquals(listOf(tempBasalLine(SENT_AT, 0.5, 30 * ONE_MINUTE, PumpSync.TemporaryBasalType.NORMAL)), tempBasalLines())
        assertFalse(f.pump.tempBasalActive(), "no temp basal runs now")
        assertNull(f.stateManager.activeCommand)
    }

    @Test
    fun `milos o5 lost profile response restores exact program and ends suspension once`() = runTest {
        f.pairAndConnect()
        f.basalRunning = true
        pump.getPumpStatus("first status")
        // Status 7-8, suspend 9-10, the program is message 11: the pod takes it, its answer is lost.
        f.pod.dropLinkWhileAnswering = 11 to 0
        assertFalse(pump.setNewBasalProfile(PROFILE).success)
        assertNull(f.stateManager.timeZoneOffsetMs, "no answer to the program, no time zone yet")

        f.nowMs = SENT_AT + 10 * ONE_MINUTE
        reconnect()
        pump.getPumpStatus("decide the open program")
        pump.getPumpStatus("a second status")

        assertEquals(mapProfileToBasalProgram(PROFILE, PumpType.OMNIPOD_DASH), f.stateManager.basalProgram)
        assertFalse(f.stateManager.isSuspended)
        assertNotNull(f.stateManager.timeZoneId, "Q3 adaptation: the program set the pod clock, its time zone is stored")
        assertEquals(SENT_AT, f.stateManager.timeZoneUpdatedMs, "the time zone of the send time")
        assertEquals(1, pumpSync.calls.count { it.startsWith("stopTempBasal(") }, "the suspend ends once")
        assertNull(f.stateManager.activeCommand)
    }

    @Test
    fun `milos o5 old active basal does not confirm a rejected new profile`() = runTest {
        f.pairAndConnect()
        val old = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))
        f.stateManager.overwriteForTest { it.copy(basalProgram = old) }
        f.basalRunning = true
        pump.getPumpStatus("first status")
        // The pod refuses the suspend (9), so its old basal goes on, and does not take the program (11),
        // whose answer is a NAK. Only status reads are answered as the pod is.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            when {
                DashPumpOnFakePod.isBasalProgram(command)      -> parityHex(NAK)
                command[6] == CommandType.GET_STATUS.value     -> normal(command)
                else                                           ->
                    DashPumpOnFakePod.defaultStatus(f.lastProgrammingSequence, deliveryStatus = DashPumpOnFakePod.BASAL_ACTIVE)
            }
        }
        assertFalse(pump.setNewBasalProfile(PROFILE).success)

        // The old basal runs on the pod: not a sign the new program was taken.
        pump.getPumpStatus("decide the open program")

        assertEquals(old, f.stateManager.basalProgram)
        val program = f.decided.last()
        assertEquals(DashCommandKind.BASAL_PROGRAM to DashCommandConfirmation.DENIED, program.command.kind to program.confirmation)
        assertTrue(pumpSync.calls.none { it.startsWith("stopTempBasal(") }, pumpSync.calls.toString())
        assertNull(f.stateManager.activeCommand)
    }

    @Test
    fun `milos o5 old active basal alone leaves a profile with no acceptance evidence pending`() = runTest {
        f.pairAndConnect()
        val old = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))
        f.stateManager.overwriteForTest { it.copy(basalProgram = old) }
        f.basalRunning = true
        pump.getPumpStatus("first status")
        f.pod.dropLinkWhileAnswering = 11 to 0
        assertFalse(pump.setNewBasalProfile(PROFILE).success)

        // No status can be read: nothing says what the pod did.
        pump.getPumpStatus("link down")

        assertEquals(DashCommandKind.BASAL_PROGRAM, f.stateManager.activeCommand?.kind, "still open")
        assertEquals(old, f.stateManager.basalProgram)
        assertFalse(pump.setTempBasalAbsolute(2.0, 30, false, PumpSync.TemporaryBasalType.NORMAL).success, "nothing new goes while it is open")
        assertEquals(0, f.pod.commands.count { DashPumpOnFakePod.isTempBasal(it) })
    }

    @Test
    fun `milos o5 rejected temp does not create a delivery record`() = runTest {
        f.pairAndConnect()
        runProgramOfOneUnit()
        pump.getPumpStatus("first status")
        // The pod does not take the temp basal: its answer reports the old sequence.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            if (DashPumpOnFakePod.isTempBasal(command)) DashPumpOnFakePod.defaultStatus(f.lastProgrammingSequence) else normal(command)
        }

        assertFalse(pump.setTempBasalAbsolute(0.5, 30, false, PumpSync.TemporaryBasalType.NORMAL).success)

        assertTrue(tempBasalLines().isEmpty(), pumpSync.calls.toString())
        assertNull(pumpSync.expectedTemporaryBasal)
        assertNull(f.stateManager.tempBasal)
        assertEquals(DashCommandConfirmation.DENIED, f.decided.last().confirmation)
    }

    @Test
    fun `milos o5 normal temp and profile responses use the same confirmation state`() = runTest {
        f.pairAndConnect()
        f.basalRunning = true
        pump.getPumpStatus("first status")

        assertTrue(pump.setTempBasalAbsolute(0.7, 30, false, PumpSync.TemporaryBasalType.SUPERBOLUS).success)
        assertEquals(0.7, f.stateManager.tempBasal?.rate)
        assertNull(f.stateManager.activeCommand)

        assertTrue(pump.setNewBasalProfile(PROFILE).success)
        assertEquals(mapProfileToBasalProgram(PROFILE, PumpType.OMNIPOD_DASH), f.stateManager.basalProgram)
        assertNull(f.stateManager.tempBasal, "the suspend before the program ended the temp basal")
        assertNull(f.stateManager.activeCommand)
        assertTrue(f.decided.all { it.confirmation == DashCommandConfirmation.SUCCESS && !it.decidedLate })
    }

    @Test
    fun `milos o5 failed accounting leaves accepted temp pending until it can be saved`() = runTest {
        f.pairAndConnect()
        runProgramOfOneUnit()
        pump.getPumpStatus("first status")
        // Below the schedule: written only on its SUCCESS, and that write fails once.
        pumpSync.tempBasalWritesToFail = 1

        assertTrue(pump.setTempBasalAbsolute(0.5, 30, false, PumpSync.TemporaryBasalType.NORMAL).success)

        // Q3 adaptation: the failed write was kept and written again before the checks after the command,
        // with the type of its call. Before, it was lost, and the check then stopped the temp basal on the
        // pod because AAPS did not know it.
        assertEquals(listOf(tempBasalLine(SENT_AT, 0.5, 30 * ONE_MINUTE, PumpSync.TemporaryBasalType.NORMAL)), tempBasalLines())
        assertTrue(pumpSync.calls.none { it.startsWith("stopTempBasal(") }, pumpSync.calls.toString())
        assertTrue(f.tempBasalRunning, "the temp basal runs on the pod")
        assertEquals(0.5, f.stateManager.tempBasal?.rate)

        pump.getPumpStatus("a later status writes nothing more")
        assertEquals(1, tempBasalLines().size)
    }

    @Test
    fun `a failed write of a late SUCCESS is written again before the checks with the type of its call`() = runTest {
        f.pairAndConnect()
        runProgramOfOneUnit()
        pump.getPumpStatus("first status")
        f.pod.dropLinkWhileAnswering = 9 to 0
        assertFalse(pump.setTempBasalAbsolute(0.5, 30, false, PumpSync.TemporaryBasalType.EMULATED_PUMP_SUSPEND).success)
        // The write of the late SUCCESS fails once.
        pumpSync.tempBasalWritesToFail = 1
        reconnect()
        pump.getPumpStatus("decide the open temp basal")
        pump.getPumpStatus("a later status writes nothing more")

        assertEquals(
            listOf(tempBasalLine(SENT_AT, 0.5, 30 * ONE_MINUTE, PumpSync.TemporaryBasalType.EMULATED_PUMP_SUSPEND)),
            tempBasalLines(),
            "once, at the send time, with the type of its call"
        )
        assertTrue(pumpSync.calls.none { it.startsWith("stopTempBasal(") }, pumpSync.calls.toString())
    }

    // ---------------------------------------------------------------- bolus

    @Test
    fun `milos o5 cancel sequence alone cannot settle an unaccepted bolus or zero its record`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 30
        // The pod takes the bolus, its answer is a NAK, and the user asks to stop it.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            val answer = normal(command)
            if (DashPumpOnFakePod.isBolus(command)) {
                f.pump.stopBolusDelivering()
                parityHex(NAK)
            } else {
                answer
            }
        }
        // No status can be read after it: message 9 is lost and the link with it.
        f.pod.dropLinkOnPhoneMessage = 9 to Packet.FIRST

        pump.deliverTreatment(bolus(2.0))

        assertTrue(f.bolusStops.isEmpty(), "no stop goes blind while the bolus is not decided")
        assertEquals(DashCommandKind.BOLUS, f.stateManager.activeCommand?.kind, "the bolus stays open")
        assertEquals(listOf(bolusLine(SENT_AT, 2.0, BS.Type.NORMAL)), bolusLines(), "counted at the asked amount, never 0")
        assertFalse(pump.deliverTreatment(bolus(0.5)).success, "a new bolus is refused")
        assertEquals(1, f.bolusCommands())
    }

    @Test
    fun `milos o5 older pending bolus without saved cancel intent cannot be rejected from another sequence`() = runTest {
        f.pairAndConnect()
        // The pod does not take the bolus, the answer is lost with the link.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command -> if (DashPumpOnFakePod.isBolus(command)) parityHex(NAK) else normal(command) }
        f.pod.dropLinkWhileAnswering = 7 to 0
        assertTrue(pump.deliverTreatment(bolus(1.0)).success, "counted at the asked amount until a status decides it")

        // While it is open nothing else that programs the pod is sent, so no other sequence can come from this phone.
        assertFalse(pump.setTempBasalAbsolute(2.0, 30, false, PumpSync.TemporaryBasalType.NORMAL).success)
        assertEquals(0, f.pod.commands.count { DashPumpOnFakePod.isTempBasal(it) || DashPumpOnFakePod.isStopOf(it, DashPumpOnFakePod.BOLUS_BIT) })

        reconnect()
        pump.getPumpStatus("decide the open bolus")

        assertEquals(DashCommandKind.BOLUS to DashCommandConfirmation.DENIED, f.decided.last().command.kind to f.decided.last().confirmation)
        assertEquals(mapOf(SENT_AT to (0.0 to BS.Type.NORMAL)), pumpSync.bolusRecords, "the pod reports the sequence before the bolus: not taken")
    }

    @Test
    fun `milos o5 accepted bolus survives a later cancel sequence and accounts partial delivery once`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        val delivery = async { pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(5_000L)
        // The stop is message 9: the pod takes it, its answer is lost.
        f.pod.dropLinkWhileAnswering = 9 to 0
        pump.stopBolusDelivering()
        delivery.await()
        assertEquals(DashCommandKind.STOP_BOLUS, f.stateManager.activeCommand?.kind, "the stop stays open")

        // The milos/o5 vector: the status after the stop reports its sequence and 12 pulses not given.
        f.bolusPulsesRemaining = 12
        reconnect()
        pump.getPumpStatus("decide the open stop")
        // A real pod reports 0 pulses left once the bolus is stopped (else the pulses read as a new bolus).
        f.bolusPulsesRemaining = 0
        pump.getPumpStatus("a second status")

        assertEquals(0.4, assertNotNull(f.stateManager.lastBolus?.deliveredUnits()), 1e-9)
        assertEquals(mapOf(SENT_AT to (0.4 to BS.Type.NORMAL)), pumpSync.bolusRecords, "one record, corrected once to what went in")
        assertTrue(bolusLines().none { it.contains("amount=0.0") })
        assertEquals(1, f.bolusCommands())
        assertEquals(1, f.bolusStops.size)
    }

    @Test
    fun `milos o5 a running accepted bolus cannot be finalized from its remaining pulses`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        val delivery = async { pump.deliverTreatment(bolus(1.0)) }
        // The estimate of 1 U is 43 s; then a status: 12 pulses left, the bolus still runs.
        advanceTimeBy(20_000L)
        f.bolusPulsesRemaining = 12
        advanceTimeBy(25_000L)

        val running = assertNotNull(f.stateManager.lastBolus)
        assertFalse(running.deliveryComplete)
        assertEquals(0.6, running.bolusUnitsRemaining, 1e-9)
        assertEquals(listOf(bolusLine(SENT_AT, 1.0, BS.Type.NORMAL)), bolusLines(), "no correction while it runs")

        f.bolusRunning = false
        f.bolusPulsesRemaining = 0
        assertEquals(1.0, delivery.await().bolusDelivered, 1e-9)
    }

    @Test
    fun `milos o5 saved acceptance cannot finalize from an unrelated inactive status`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        // The bolus is confirmed by its answer; the statuses of the wait are lost with the link.
        f.pod.dropLinkOnPhoneMessage = 9 to Packet.FIRST
        assertEquals(1.0, pump.deliverTreatment(bolus(1.0)).bolusDelivered)
        assertFalse(assertNotNull(f.stateManager.lastBolus).deliveryComplete)

        // The milos/o5 vector: a later status reports another sequence and no bolus running. Here no
        // other programming command can be open, so no bolus runs and none is left: it ended.
        reconnect()
        f.bolusRunning = false
        f.bolusPulsesRemaining = 0
        f.lastProgrammingSequence = (f.lastProgrammingSequence + 5) and 0x0f
        pump.getPumpStatus("an inactive status with another sequence")

        // All of it given: never less than asked, and never more.
        assertEquals(1.0, f.stateManager.lastBolus?.deliveredUnits())
        assertEquals(mapOf(SENT_AT to (1.0 to BS.Type.NORMAL)), pumpSync.bolusRecords)
    }

    @Test
    fun `milos o5 unknown delivery status cannot finalize or account a requested bolus`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        // Every status of the wait says nothing about delivery (an unknown delivery status) and 20 pulses left.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            val answer = normal(command)
            if (command[6] == CommandType.GET_STATUS.value) {
                DashPumpOnFakePod.defaultStatus(f.lastProgrammingSequence, bolusPulsesRemaining = 20, deliveryStatus = UNKNOWN_DELIVERY)
            } else {
                answer
            }
        }

        val result = pump.deliverTreatment(bolus(1.0))

        assertEquals(1.0, result.bolusDelivered, 1e-9, "Q3 adaptation: never ended with 20 pulses 'left' it may have given")
        assertFalse(assertNotNull(f.stateManager.lastBolus).deliveryComplete)
        assertEquals(listOf(bolusLine(SENT_AT, 1.0, BS.Type.NORMAL)), bolusLines(), "no correction to 0 U")
    }

    @Test
    fun `milos o5 failed finalization retains accounted progress and retry adds no pulses`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 40
        val delivery = async { pump.deliverTreatment(bolus(2.0)) }
        advanceTimeBy(10_000L)
        f.bolusPulsesRemaining = 30
        // The correction of the record after the stop fails twice: when the stop is decided, and when it is
        // written again after the command.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            if (DashPumpOnFakePod.isStopOf(command, DashPumpOnFakePod.BOLUS_BIT)) pumpSync.bolusWritesToFail = 2
            normal(command)
        }
        pump.stopBolusDelivering()
        assertEquals(0.5, delivery.await().bolusDelivered, 1e-9)
        assertEquals(mapOf(SENT_AT to (2.0 to BS.Type.NORMAL)), pumpSync.bolusRecords, "the correction failed: still the asked amount")

        pump.getPumpStatus("the next status writes it again")
        pump.getPumpStatus("and nothing more")

        assertEquals(mapOf(SENT_AT to (0.5 to BS.Type.NORMAL)), pumpSync.bolusRecords)
        assertEquals(0.5, f.stateManager.lastBolus?.deliveredUnits())
        assertEquals(1, bolusLines().count { it.contains("amount=0.5") }, "corrected once")
    }

    @Test
    fun `milos o5 normal response saves acceptance before cancellation with lost stop responses NORMAL`() = runTest {
        acceptanceBeforeLostStop(BS.Type.NORMAL)
    }

    @Test
    fun `milos o5 normal response saves acceptance before cancellation with lost stop responses SMB`() = runTest {
        acceptanceBeforeLostStop(BS.Type.SMB)
    }

    /** milos/o5 `normal response saves acceptance before cancellation with lost stop responses`, one bolus type. */
    private suspend fun acceptanceBeforeLostStop(type: BS.Type) {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 10
        // The pod takes the bolus and answers with a status (accepted), and the user asks to stop it then.
        val normal = f.pod.answerFor
        f.pod.answerFor = { command ->
            val answer = normal(command)
            if (DashPumpOnFakePod.isBolus(command)) f.pump.stopBolusDelivering()
            answer
        }
        // The stop is message 9: taken, its answer lost.
        f.pod.dropLinkWhileAnswering = 9 to 0
        pump.deliverTreatment(bolus(0.5, type))
        assertEquals(DashCommandKind.BOLUS to DashCommandConfirmation.SUCCESS, f.decided.first().command.kind to f.decided.first().confirmation)
        assertEquals(DashCommandKind.STOP_BOLUS, f.stateManager.activeCommand?.kind)

        f.bolusPulsesRemaining = 4
        reconnect()
        pump.getPumpStatus("decide the open stop")
        // A real pod reports 0 pulses left once the bolus is stopped (else the pulses read as a new bolus).
        f.bolusPulsesRemaining = 0
        pump.getPumpStatus("a second status")

        assertEquals(0.3, assertNotNull(f.stateManager.lastBolus?.deliveredUnits()), 1e-9)
        assertEquals(mapOf(SENT_AT to (0.3 to type)), pumpSync.bolusRecords)
        assertTrue(bolusLines().none { it.contains("amount=0.0") })
    }

    @Test
    fun `milos o5 successful write without response keeps SMB unknown rather than accepted`() = runTest {
        f.pairAndConnect()
        f.pod.dropLinkWhileAnswering = 7 to 0

        assertTrue(pump.deliverTreatment(bolus(0.5, BS.Type.SMB)).success)
        assertEquals(DashCommandKind.BOLUS, f.stateManager.activeCommand?.kind, "open, not taken as accepted")
        assertTrue(f.decided.isEmpty())
        assertTrue(notices.posts().any { it.contains("OMNIPOD_UNCERTAIN_SMB") }, notices.posts().toString())

        reconnect()
        pump.getPumpStatus("decide the open SMB")
        pump.getPumpStatus("a second status")

        assertEquals(DashCommandConfirmation.SUCCESS, f.decided.single().confirmation)
        assertEquals(0.5, f.stateManager.lastBolus?.deliveredUnits())
        assertNull(f.stateManager.activeCommand)
        assertEquals(mapOf(SENT_AT to (0.5 to BS.Type.SMB)), pumpSync.bolusRecords)
    }

    @Test
    fun `milos o5 cancel requested during lost program response sends a stop but does not invent acceptance`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 30
        takenWithNakFor(DashPumpOnFakePod::isBolus)
        val nak = f.pod.answerFor
        f.pod.answerFor = { command ->
            if (DashPumpOnFakePod.isBolus(command)) f.pump.stopBolusDelivering()
            nak(command)
        }

        val result = pump.deliverTreatment(bolus(2.0))

        // A status decided the bolus first (taken by its sequence, not by the write), then the stop went.
        val bolus = f.decided.first()
        assertEquals(DashCommandKind.BOLUS to DashCommandConfirmation.SUCCESS, bolus.command.kind to bolus.confirmation)
        assertEquals(listOf(30), f.bolusStops, "the stop reached the pod")
        assertEquals(0.5, result.bolusDelivered, 1e-9)
        assertTrue(bolusLines().none { it.contains("amount=0.0") })
    }

    @Test
    fun `milos o5 restart after accepted bolus and lost stop response keeps partial accounting once`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        val delivery = async { pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(5_000L)
        f.pod.dropLinkWhileAnswering = 9 to 0
        pump.stopBolusDelivering()
        delivery.await()

        // The app stops: the stored state keeps the open stop and the bolus; a new recorder knows nothing.
        val restarted = DashPodStateManager(f.store)
        assertEquals(DashCommandKind.STOP_BOLUS, restarted.activeCommand?.kind)
        assertFalse(assertNotNull(restarted.lastBolus).deliveryComplete)
        val afterRestart = DashPumpSyncRecorder(pumpSync, SilentPodLogger, f.stateManager::countAsTakenWhileUnknown, serialNumber = { SERIAL })
        f.onOutcome = afterRestart::onOutcome

        f.bolusPulsesRemaining = 12
        reconnect()
        pump.getPumpStatus("decide the open stop")
        // A real pod reports 0 pulses left once the bolus is stopped (else the pulses read as a new bolus).
        f.bolusPulsesRemaining = 0
        pump.getPumpStatus("a second status")

        assertEquals(0.4, assertNotNull(DashPodStateManager(f.store).lastBolus?.deliveredUnits()), 1e-9)
        assertEquals(mapOf(SENT_AT to (0.4 to BS.Type.NORMAL)), pumpSync.bolusRecords, "one record, corrected once")
    }

    @Test
    fun `milos o5 estimated delivery stays unconfirmed when final status cannot be read`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        f.pod.dropLinkOnPhoneMessage = 9 to Packet.FIRST

        val result = pump.deliverTreatment(bolus(1.0))

        assertEquals(1.0, result.bolusDelivered, "the asked amount, as Android: updated later by a status")
        assertFalse(assertNotNull(f.stateManager.lastBolus).deliveryComplete, "not finalized")
        assertEquals(listOf(bolusLine(SENT_AT, 1.0, BS.Type.NORMAL)), bolusLines())
        assertEquals(1, f.bolusCommands(), "never sent again")
    }

    @Test
    fun `milos o5 cancellation stops the estimate and confirms the partial delivery`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        val delivery = async { pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(10_000L)
        f.bolusPulsesRemaining = 15
        val commandsBeforeStop = f.pod.commands.size
        pump.stopBolusDelivering()
        val result = delivery.await()

        assertEquals(0.25, result.bolusDelivered, 1e-9)
        assertEquals(listOf(15), f.bolusStops)
        val after = f.pod.commands.drop(commandsBeforeStop)
        assertEquals(1, after.size, "only the stop: its answer confirms it, no status read")
        assertNull(f.stateManager.activeCommand)
        assertEquals(mapOf(SENT_AT to (0.25 to BS.Type.NORMAL)), pumpSync.bolusRecords)
    }

    @Test
    fun `milos o5 bolus cancellation returns while the dose lock is held and sends a stop command`() = runTest {
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20
        val delivery = async { pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(5_000L)
        assertFalse(f.pump.tryLockLink(), "the bolus holds the command lock")

        pump.stopBolusDelivering()
        delivery.await()

        assertEquals(1, f.bolusStops.size, "the bolus wait sent the stop")
    }

    private companion object {

        const val SENT_AT = 1_794_564_000_000L
        const val ONE_MINUTE = 60_000L

        /** The unique id of the SetUniqueId answer of the fixture: 0x02420001. */
        const val SERIAL = "37879809"

        /** A NAK answer (Android capture). */
        const val NAK = "0603070009"

        /** A delivery status nibble that is no `DeliveryStatus`: read as UNKNOWN. */
        const val UNKNOWN_DELIVERY = 0x0f

        val PROFILE = BasalOnlyProfile(0 to 0.5, 43200 to 1.0)

        /** 1 U/h all day. */
        val PROGRAM = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))
    }
}
