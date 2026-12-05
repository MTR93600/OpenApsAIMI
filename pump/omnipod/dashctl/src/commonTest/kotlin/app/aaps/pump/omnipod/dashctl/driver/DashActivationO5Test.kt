package app.aaps.pump.omnipod.dashctl.driver

import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.dashctl.pod.command.base.CommandType
import app.aaps.pump.omnipod.dashctl.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.dashctl.pod.definition.BasalProgram
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepType
import app.aaps.pump.omnipod.dashctl.pod.definition.PodStatus
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import app.aaps.pump.omnipod.dashctl.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The Omnipod 5 activation ([DashActivation] with [DashO5ActivationSteps]), in the order of milos/o5
 * `O5PodActivation`, against [ActivatingPodModel] with the state stored as bytes ([CrashingStore]).
 * The AID setup batch is a recording fake here; its bytes are tested in `o5ctl` (`O5AidSetupCommandsTest`).
 */
class DashActivationO5Test {

    private val nowMs = 1_700_000_000_000L
    private val program = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))
    private val lowReservoir = AlertTrigger.ReservoirVolumeTrigger(200)

    /** The O5 steps: counts the AID setup batches, can fail them, and gives one fixed alert. */
    private class FakeO5Steps(private val pod: FakeActivationPod) : DashO5ActivationSteps {

        var aidSetups = 0

        /** Command types sent before each AID setup batch (to check the order). */
        val typesBeforeAidSetup = mutableListOf<List<Byte>>()
        var failAidSetup: String? = null
        val alertCalls = mutableListOf<List<Any?>>()

        override fun sendAidSetup() {
            typesBeforeAidSetup += pod.types()
            failAidSetup?.let {
                failAidSetup = null
                throw IllegalStateException(it)
            }
            aidSetups++
        }

        override fun expirationAlerts(expiryMs: Long, nowMs: Long, reminderHours: Long?, alarmHours: Long?): List<AlertConfiguration> {
            alertCalls += listOf(expiryMs, nowMs, reminderHours, alarmHours)
            return listOf(
                AlertConfiguration(
                    AlertType.USER_SET_EXPIRATION, enabled = false, durationInMinutes = 0, autoOff = false,
                    AlertTrigger.TimerTrigger(0), BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.EVERY_MINUTE_AND_EVERY_15_MIN
                )
            )
        }
    }

    private class Rig(val store: CrashingStore, val model: ActivatingPodModel, val nowMs: Long) {

        var state = DashPodStateManager(store)
        val pod = FakeActivationPod(state, model) { nowMs }
        val steps = FakeO5Steps(pod)
        val sleeps = mutableListOf<Long>()

        fun activation() = DashActivation(state, pod, SilentPodLogger, { nowMs }, { sleeps += it }, o5 = steps)

        fun restart() {
            store.crashAfterSaves = null
            state = DashPodStateManager(store)
            pod.state = state
        }
    }

    private fun o5Rig(model: ActivatingPodModel = ActivatingPodModel()): Rig {
        val rig = Rig(CrashingStore(), model, nowMs)
        rig.state.updateFromO5Pairing(
            controllerId = CONTROLLER_ID, podId = ActivatingPodModel.UNIQUE_ID,
            ltk = ByteArray(16) { it.toByte() }, messageSequence = 0
        )
        return rig
    }

    private fun Rig.typeNames(): List<CommandType?> {
        val t = CommandType.entries.associateBy { it.value }
        return pod.types().map { t[it] }
    }

    @Test
    fun `a full O5 activation sends the AID setup after GetVersion and before SetUniqueId`() = runTest {
        val rig = o5Rig()
        rig.activation().activatePart1(lowReservoir)
        rig.activation().activatePart2(program, userConfiguredExpirationReminderHours = 4, userConfiguredExpirationAlarmHours = 7)
        assertEquals(
            listOf(
                CommandType.GET_VERSION, CommandType.SET_UNIQUE_ID,
                CommandType.PROGRAM_ALERTS, CommandType.PROGRAM_ALERTS,
                CommandType.PROGRAM_INSULIN, CommandType.GET_STATUS,
                CommandType.PROGRAM_INSULIN, CommandType.PROGRAM_ALERTS,
                CommandType.PROGRAM_INSULIN, CommandType.GET_STATUS,
            ),
            rig.typeNames()
        )
        assertEquals(1, rig.steps.aidSetups)
        assertEquals(listOf(listOf(CommandType.GET_VERSION.value)), rig.steps.typesBeforeAidSetup)
        assertTrue(rig.state.o5!!.aidSetupDone)
        assertEquals(PodType.OMNIPOD_5, rig.state.podType)
        assertEquals(ActivationProgress.COMPLETED, rig.state.activationProgress)
        assertEquals(1, rig.model.primes)
        assertEquals(1, rig.model.cannulaInsertions)
    }

    @Test
    fun `the prime and the cannula bolus carry the O5 bolus info with meal and correction 0`() = runTest {
        val rig = o5Rig()
        rig.activation().activatePart1(lowReservoir)
        rig.activation().activatePart2(program, 4, 7)
        val boluses = rig.pod.sent.filter { FakeActivationPod.isBolus(it) }
        assertEquals(2, boluses.size)
        val prime = ProgramBolusCommand.Builder()
            .setUniqueId(ActivatingPodModel.UNIQUE_ID.toInt())
            .setSequenceNumber(8)
            .setNonce(DashActivation.NONCE)
            .setNumberOfUnits(2.6)
            .setDelayBetweenPulsesInEighthSeconds(8)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0))
            .setO5BolusInfo(mealUnits = 0.0, correctionUnits = 0.0)
            .build()
        assertEquals(prime.encoded.toList(), boluses[0].toList())
        for (bolus in boluses) {
            val bolusPart = 8 + (bolus[7].toInt() and 0xff)
            assertEquals(0x17.toByte(), bolus[bolusPart])
            assertEquals(18.toByte(), bolus[bolusPart + 1], "O5 bolus body length")
            // Bolus source 1, meal 0, correction 0, then the 2-byte CRC.
            assertEquals(listOf<Byte>(1, 0, 0, 0, 0), bolus.copyOfRange(bolus.size - 7, bolus.size - 2).toList())
        }
    }

    @Test
    fun `the prime wait is pulses times the prime pulse rate over 8 seconds as milos o5`() = runTest {
        val rig = o5Rig()
        rig.activation().activatePart1(lowReservoir)
        rig.activation().activatePart2(program, 4, 7)
        // SetUniqueId vector: prime pulse rate 8, 52 then 10 pulses: 52 x 8 / 8 s and 10 x 8 / 8 s.
        assertEquals(listOf(52_000L, 10_000L), rig.sleeps)
    }

    @Test
    fun `a failed AID setup stops before SetUniqueId and the next try sends the whole batch again`() = runTest {
        val rig = o5Rig()
        rig.steps.failAidSetup = "answer lost"
        val error = assertFailsWith<DashActivationException> { rig.activation().activatePart1(lowReservoir) }
        assertTrue(error.message!!.startsWith("AID setup:"))
        assertEquals(ActivationProgress.GOT_POD_VERSION, rig.state.activationProgress)
        assertFalse(rig.state.o5!!.aidSetupDone)
        assertEquals(listOf(CommandType.GET_VERSION), rig.typeNames())

        rig.restart()
        rig.activation().activatePart1(lowReservoir)
        assertEquals(1, rig.steps.aidSetups)
        // GetVersion is not sent again; the AID setup comes first on the second try.
        assertEquals(1, rig.typeNames().count { it == CommandType.GET_VERSION })
        assertEquals(ActivationProgress.PHASE_1_COMPLETED, rig.state.activationProgress)
    }

    @Test
    fun `a stored AID setup is not sent again after a later step failed`() = runTest {
        val rig = o5Rig()
        rig.pod.failBeforeRadioOf = { it[6] == CommandType.SET_UNIQUE_ID.value }
        assertFailsWith<DashActivationException> { rig.activation().activatePart1(lowReservoir) }
        assertTrue(rig.state.o5!!.aidSetupDone)
        rig.restart()
        rig.activation().activatePart1(lowReservoir)
        assertEquals(1, rig.steps.aidSetups)
        assertEquals(ActivationProgress.PHASE_1_COMPLETED, rig.state.activationProgress)
    }

    @Test
    fun `an O5 activation on a pod not paired as O5 stops before the AID setup`() = runTest {
        val rig = Rig(CrashingStore(), ActivatingPodModel(), nowMs)
        rig.state.updateFromPairing(uniqueId = ActivatingPodModel.UNIQUE_ID, ltk = ByteArray(16))
        assertFailsWith<DashActivationException> { rig.activation().activatePart1(lowReservoir) }
        assertEquals(0, rig.steps.aidSetups)
        assertEquals(listOf(CommandType.GET_VERSION), rig.typeNames())
    }

    @Test
    fun `the O5 expiration alerts come from the O5 steps with the pod end`() = runTest {
        val rig = o5Rig()
        rig.activation().activatePart1(lowReservoir)
        rig.activation().activatePart2(program, userConfiguredExpirationReminderHours = 4, userConfiguredExpirationAlarmHours = null)
        assertEquals(listOf(listOf<Any?>(rig.state.expiryMs, nowMs, 4L, null)), rig.steps.alertCalls)
    }

    @Test
    fun `the basal program beeps at its start only when asked on O5`() = runTest {
        val rig = o5Rig()
        rig.activation().activatePart1(lowReservoir)
        rig.activation().activatePart2(program, 4, 7, basalBeeps = true)
        val basal = rig.pod.sent.single { it[6] == CommandType.PROGRAM_INSULIN.value && !FakeActivationPod.isBolus(it) }
        val basalPart = 8 + (basal[7].toInt() and 0xff)
        // The program reminder byte: bit 7 = beep at start.
        assertEquals(0x80, basal[basalPart + 2].toInt() and 0x80)
    }

    @Test
    fun `a Dash activation ignores basalBeeps`() = runTest {
        val store = CrashingStore()
        val state = DashPodStateManager(store)
        state.updateFromPairing(uniqueId = ActivatingPodModel.UNIQUE_ID, ltk = ByteArray(16))
        val pod = FakeActivationPod(state, ActivatingPodModel()) { nowMs }
        val activation = DashActivation(state, pod, SilentPodLogger, { nowMs }, { })
        activation.activatePart1(lowReservoir)
        activation.activatePart2(program, 4, 7, basalBeeps = true)
        val basal = pod.sent.single { it[6] == CommandType.PROGRAM_INSULIN.value && !FakeActivationPod.isBolus(it) }
        val basalPart = 8 + (basal[7].toInt() and 0xff)
        assertEquals(0, basal[basalPart + 2].toInt() and 0x80)
    }

    @Test
    fun `an O5 pod whose activation time is over stops the activation`() = runTest {
        val model = ActivatingPodModel()
        val rig = o5Rig(model)
        rig.activation().activatePart1(lowReservoir)
        model.podStatus = PodStatus.LUMP_OF_COAL
        val error = assertFailsWith<DashActivationException> {
            rig.activation().activatePart2(program, 4, 7)
        }
        assertEquals("Pod activation time exceeded", error.message)
        assertEquals(ActivationProgress.PHASE_1_COMPLETED, rig.state.activationProgress)
    }

    @Test
    fun `an O5 SetUniqueId answer without prime values never takes the fixed Dash values`() = runTest {
        val rig = o5Rig()
        // The pod answers SetUniqueId with a NAK: an answer, but with no prime values in it. Dash would
        // read a status and maybe use its fixed prime values; an O5 pod stops.
        rig.pod.nakOf = { it[6] == CommandType.SET_UNIQUE_ID.value }
        val error = assertFailsWith<DashActivationException> { rig.activation().activatePart1(lowReservoir) }
        assertTrue(error.message!!.contains("not used for an Omnipod 5"))
        assertEquals(null, rig.state.firstPrimeBolusVolume)
        assertEquals(listOf(CommandType.GET_VERSION, CommandType.SET_UNIQUE_ID), rig.typeNames())
        assertEquals(0, rig.model.primes)
        assertTrue(rig.state.activationProgress.isBefore(ActivationProgress.SET_UNIQUE_ID))
    }

    private companion object {

        const val CONTROLLER_ID = 0x0C000000L
    }
}
