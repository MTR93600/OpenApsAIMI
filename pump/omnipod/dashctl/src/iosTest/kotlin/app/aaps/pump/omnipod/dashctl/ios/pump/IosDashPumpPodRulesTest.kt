package app.aaps.pump.omnipod.dashctl.ios.pump

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessageIO
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.comm.pair.LTKExchanger
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.crypto.DashKeyExchange
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesCmac
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosX25519Dh
import app.aaps.pump.omnipod.dashctl.parity.parityHex
import app.aaps.pump.omnipod.dashctl.pod.command.ProgramAlertsCommand
import app.aaps.pump.omnipod.dashctl.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.dashctl.pod.definition.AlarmType
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepType
import app.aaps.pump.omnipod.dashctl.pod.definition.PodStatus
import app.aaps.pump.omnipod.dashctl.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.dashctl.session.DashAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashExpirationAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashLowReservoirAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashPodState
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/**
 * The pump with the rules of a pod that is not Dash ([PodSessionRules], Omnipod 5 gives `O5PodLink`):
 * the pump type it reports and the bolus bytes it builds. The rules here pair as Dash does, so the
 * simulated Dash pod takes the session; only [PodSessionRules.usesO5BolusFormat] is switched on.
 */
class IosDashPumpPodRulesTest {

    private var fixture: DashPumpOnFakePod? = null

    @AfterTest
    fun closePod() {
        fixture?.pod?.close()
        fixture?.pod?.assertNoProblems()
    }

    /** Pairs as the Dash pump does (`IosDashPump.pairWithLock`), with the O5 bolus format on. */
    private class DashPairingO5BolusRules(
        private val stateManager: DashPodStateManager,
        /** What [alertConfigurations] gives; null: the Dash alerts. */
        private val alerts: List<AlertConfiguration>? = null,
        /**
         * Not null: the session reads answers with the Omnipod 5 rules (CRC check, a NAK or an alarm
         * answer is a failed command). The fake pod does not check signatures.
         */
        private val signer: CommandSigner? = null,
    ) : PodSessionRules {

        /** The arguments of the last [alertConfigurations] call. */
        var alertCall: Triple<DashAlertSettings, Long, Long>? = null

        override fun alertConfigurations(settings: DashAlertSettings, expiryMs: Long, nowMs: Long): List<AlertConfiguration>? {
            alertCall = Triple(settings, expiryMs, nowMs)
            return alerts
        }


        override fun beforePairingScan() = Unit

        override fun pair(messageIO: MessageChannel): Byte {
            val ids = Ids(podIdOf(DashPumpOnFakePod.POD_ADDRESS))
            val keyExchange = DashKeyExchange(
                IosX25519Dh(), IosAesCmac(),
                pdmNonce = parityHex(DashPumpOnFakePod.PDM_NONCE), pdmPrivate = parityHex(DashPumpOnFakePod.PDM_PRIVATE)
            )
            val result = LTKExchanger(SilentPodLogger, messageIO as MessageIO, ids, keyExchange).negotiateLTK()
            stateManager.updateFromPairing(uniqueId = ids.podId.toLong(), ltk = result.ltk)
            return result.msgSeq
        }

        override fun sessionIds(): Ids = Ids(stateManager.uniqueId)

        override fun commandSigner(): CommandSigner? = signer

        override val usesO5BolusFormat: Boolean get() = true

        private fun podIdOf(address: ByteArray): Long = address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
    }

    private fun bolus(units: Double) = DetailedBolusInfo().apply { insulin = units }

    /** The bytes of a bolus command for the pod of the fixture, with every sequence the pump may use. */
    private fun bolusBytes(units: Double, uniqueId: Int, o5: Boolean, pulseRate: Byte): List<ByteArray> = (0..15).map { seq ->
        ProgramBolusCommand.Builder()
            .setUniqueId(uniqueId)
            .setSequenceNumber(seq.toShort())
            .setNonce(NONCE)
            .setNumberOfUnits(units)
            .setDelayBetweenPulsesInEighthSeconds(pulseRate)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0))
            .also { if (o5) it.setO5BolusInfo(mealUnits = 0.0, correctionUnits = units) }
            .build()
            .encoded
    }

    @Test
    fun `with O5 rules a bolus has the O5 bolus info and a pulse every 2 seconds`() = runTest {
        val f = DashPumpOnFakePod(podRules = { DashPairingO5BolusRules(it) }, pumpType = PumpType.OMNIPOD_5).also { fixture = it }
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20

        val delivery = async { f.pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(1_000L)
        f.bolusPulsesRemaining = 0
        f.bolusRunning = false
        advanceTimeBy(120_000L)
        assertTrue(delivery.await().success)

        val sent = f.pod.commands.single { DashPumpOnFakePod.isBolus(it) }
        val uniqueId = assertNotNull(f.stateManager.uniqueId).toInt()
        val expected = bolusBytes(1.0, uniqueId, o5 = true, pulseRate = PodSessionRules.O5_BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS)
        assertTrue(expected.any { it.contentEquals(sent) }, "the bolus is the milos/o5 O5 bolus")
        val dash = bolusBytes(1.0, uniqueId, o5 = false, pulseRate = PodSessionRules.O5_BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS)
        assertTrue(dash.none { it.contentEquals(sent) }, "not the Dash bolus")
        assertEquals(PumpType.OMNIPOD_5, f.pump.model())
        assertEquals(PumpType.OMNIPOD_5, f.pump.pumpDescription.pumpType)
    }

    @Test
    fun `with O5 answer rules a faulted pod is stored from the alarm answer of a failed command`() = runTest {
        val signer = object : CommandSigner {
            override fun signRaw(data: ByteArray): ByteArray = ByteArray(64)
        }
        val f = DashPumpOnFakePod(podRules = { DashPairingO5BolusRules(it, signer = signer) }, pumpType = PumpType.OMNIPOD_5).also { fixture = it }
        f.pairAndConnect()
        val sequenceBefore = f.stateManager.messageSequenceNumber
        f.faultAlarmType = DashPumpOnFakePod.OCCLUDED

        f.pump.getPumpStatus("status")

        // milos/o5 SharedBleManager: the alarm answer of a failed command is still stored.
        assertEquals(PodStatus.ALARM, f.stateManager.reportedPodStatus)
        assertTrue(f.stateManager.isPodKaput)
        assertEquals(AlarmType.ALARM_OCCLUDED, f.stateManager.alarmType)
        // The status command moved the sequence once; the failed answer does not move it again.
        assertEquals((sequenceBefore + 1) and DashPodState.MESSAGE_SEQ_MAX, f.stateManager.messageSequenceNumber)
    }

    @Test
    fun `without rules a bolus keeps the Dash bytes and the Dash pump type`() = runTest {
        val f = DashPumpOnFakePod().also { fixture = it }
        f.pairAndConnect()
        f.bolusPulsesOnNextBolus = 20

        val delivery = async { f.pump.deliverTreatment(bolus(1.0)) }
        advanceTimeBy(1_000L)
        f.bolusPulsesRemaining = 0
        f.bolusRunning = false
        advanceTimeBy(120_000L)
        assertTrue(delivery.await().success)

        val sent = f.pod.commands.single { DashPumpOnFakePod.isBolus(it) }
        val uniqueId = assertNotNull(f.stateManager.uniqueId).toInt()
        val pulseRate = assertNotNull(f.stateManager.pulseRate).toByte()
        val dash = bolusBytes(1.0, uniqueId, o5 = false, pulseRate = pulseRate)
        assertTrue(dash.any { it.contentEquals(sent) }, "the Dash bolus, as before")
        assertEquals(PumpType.OMNIPOD_DASH, f.pump.model())
    }

    @Test
    fun `the O5 bolus is 5 bytes longer than the Dash bolus`() {
        val o5 = bolusBytes(1.0, 1, o5 = true, pulseRate = 16).first()
        val dash = bolusBytes(1.0, 1, o5 = false, pulseRate = 16).first()
        assertEquals(dash.size + 5, o5.size)
        assertContentEquals(dash.copyOfRange(0, 4), o5.copyOfRange(0, 4), "same unique id")
    }

    @Test
    fun `with rules that give alerts the alert update sends those alerts and stores the settings`() = runTest {
        val ruleAlerts = listOf(
            AlertConfiguration(AlertType.EXPIRATION, true, 360, false, AlertTrigger.TimerTrigger(100), BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.XXX3),
            AlertConfiguration(AlertType.LOW_RESERVOIR, true, 0, false, AlertTrigger.ReservoirVolumeTrigger(200), BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.XXX),
        )
        var rules: DashPairingO5BolusRules? = null
        val f = DashPumpOnFakePod(
            podRules = { DashPairingO5BolusRules(it, ruleAlerts).also { made -> rules = made } },
            pumpType = PumpType.OMNIPOD_5
        ).also { fixture = it }
        f.pairAndConnect()
        f.pump.getPumpStatus("status first")
        val start = f.pod.commands.size

        val result = f.pump.updateAlertConfiguration(ALERT_SETTINGS)

        assertTrue(result.success, result.comment)
        val sent = f.pod.commands.drop(start).single()
        val uniqueId = assertNotNull(f.stateManager.uniqueId).toInt()
        val expected = (0..15).map { seq ->
            ProgramAlertsCommand.Builder()
                .setUniqueId(uniqueId)
                .setSequenceNumber(seq.toShort())
                .setNonce(NONCE)
                .setAlertConfigurations(ruleAlerts)
                .setMultiCommandFlag(false)
                .build()
                .encoded
        }
        assertTrue(expected.any { it.contentEquals(sent) }, "the alerts of the rules, not the Dash ones")
        val call = assertNotNull(assertNotNull(rules).alertCall)
        assertEquals(ALERT_SETTINGS, call.first)
        assertEquals(f.stateManager.expiryMs, call.second)
        assertTrue(f.stateManager.sameAlertSettings(ALERT_SETTINGS))
    }

    private companion object {

        /** `IosDashPump.NONCE`, the fixed nonce of Android Dash. */
        const val NONCE = 1229869870

        val ALERT_SETTINGS = DashAlertSettings(
            expiration = DashExpirationAlertSettings(reminderEnabled = true, reminderHours = 9, alarmEnabled = true, alarmHours = 7),
            lowReservoir = DashLowReservoirAlertSettings(enabled = true, units = 20),
        )
    }
}
