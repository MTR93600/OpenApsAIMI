package app.aaps.pump.omnipod.dashctl.ios.pump

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.O5IdRotation
import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessageIO
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.comm.pair.LTKExchanger
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.crypto.DashKeyExchange
import app.aaps.pump.omnipod.dashctl.driver.ActivatingPodModel
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesCmac
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosX25519Dh
import app.aaps.pump.omnipod.dashctl.parity.parityHex
import app.aaps.pump.omnipod.dashctl.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.dashctl.session.DashO5State
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/**
 * The pairing recovery of milos/o5 in activation part 1 ([PodSessionRules.pairsAgainBeforeFirstCommand]):
 * - `O5PodActivation.initializePod`: a pod that is paired but took no command yet is paired again;
 * - `O5BleManagerImpl.pairNewPod`: a failed pairing is tried once more after 3 s.
 *
 * The rules pair as Dash does, so the simulated Dash pod takes the key exchange, and store the pod
 * id the way the O5 rules do (`startO5Pairing`, then `updateFromO5Pairing`).
 */
class IosDashPumpO5PairingRecoveryTest {

    private var fixture: DashPumpOnFakePod? = null
    private val lowReservoir = AlertTrigger.ReservoirVolumeTrigger(200)

    @AfterTest
    fun closePod() {
        fixture?.pod?.close()
    }

    private class RecoveringRules(
        private val stateManager: DashPodStateManager,
        private val recovers: Boolean,
        /** How many of the first pairings fail before the key exchange. */
        private val failingPairings: Int = 0,
    ) : PodSessionRules {

        var pairings = 0

        override fun beforePairingScan() = Unit

        override fun pair(messageIO: MessageChannel): Byte {
            pairings++
            val podId = podIdOf(DashPumpOnFakePod.POD_ADDRESS)
            // As O5PodLink: the pod id is stored before the key exchange.
            stateManager.startO5Pairing(CONTROLLER_ID, podId)
            if (pairings <= failingPairings) throw IllegalStateException("pairing $pairings failed")
            val keyExchange = DashKeyExchange(
                IosX25519Dh(), IosAesCmac(),
                pdmNonce = parityHex(DashPumpOnFakePod.PDM_NONCE), pdmPrivate = parityHex(DashPumpOnFakePod.PDM_PRIVATE)
            )
            val result = LTKExchanger(SilentPodLogger, messageIO as MessageIO, Ids(podId), keyExchange).negotiateLTK()
            stateManager.updateFromO5Pairing(CONTROLLER_ID, podId, result.ltk, result.msgSeq.toInt())
            return result.msgSeq
        }

        override fun sessionIds(): Ids = Ids(stateManager.uniqueId)

        override fun commandSigner(): CommandSigner? = null

        override val pairsAgainBeforeFirstCommand: Boolean get() = recovers
    }

    private fun fixture(recovers: Boolean, failingPairings: Int = 0): Pair<DashPumpOnFakePod, () -> RecoveringRules> {
        var rules: RecoveringRules? = null
        val f = DashPumpOnFakePod(
            podRules = { RecoveringRules(it, recovers, failingPairings).also { made -> rules = made } },
            pumpType = PumpType.OMNIPOD_5,
        ).also { fixture = it }
        return f to { assertNotNull(rules) }
    }

    /** A pod that is paired (key and O5 ids stored) and took no command yet. */
    private fun pairedWithNoCommand(f: DashPumpOnFakePod) {
        f.stateManager.overwriteForTest {
            it.copy(
                ltk = ByteArray(16) { 7 },
                uniqueId = OLD_POD_ID,
                o5 = DashO5State(controllerId = CONTROLLER_ID, podId = OLD_POD_ID),
            )
        }
    }

    @Test
    fun `a paired O5 pod that took no command is paired again`() = runTest {
        val (f, _) = fixture(recovers = true)
        pairedWithNoCommand(f)
        val sentBefore = f.pod.commands.size

        f.pump.activatePodPart1(lowReservoir)

        // The old key is thrown away as a discard does: the next pairing uses the next pod id.
        assertNull(f.stateManager.ltk, "the old key is gone")
        assertEquals(O5IdRotation.nextPodId(OLD_POD_ID), f.stateManager.o5?.nextPodId)
        assertEquals(CONTROLLER_ID, f.stateManager.o5?.controllerId)
        assertEquals(sentBefore, f.pod.commands.size, "nothing is sent with the old key")
    }

    @Test
    fun `a paired O5 pod that already took a command is not paired again`() = runTest {
        val (f, _) = fixture(recovers = true)
        pairedWithNoCommand(f)
        f.stateManager.overwriteForTest { it.copy(activationProgress = ActivationProgress.GOT_POD_VERSION) }

        f.pump.activatePodPart1(lowReservoir)

        assertNotNull(f.stateManager.ltk, "the key stays")
        assertEquals(OLD_POD_ID, f.stateManager.o5?.podId)
    }

    @Test
    fun `without the O5 pairing rules a paired pod is never paired again`() = runTest {
        val (f, _) = fixture(recovers = false)
        pairedWithNoCommand(f)

        f.pump.activatePodPart1(lowReservoir)

        assertNotNull(f.stateManager.ltk, "Dash keeps the key")
        assertEquals(OLD_POD_ID, f.stateManager.o5?.podId)
    }

    @Test
    fun `a failed O5 pairing is tried once more after 3 seconds`() = runTest {
        val (f, rules) = fixture(recovers = true, failingPairings = 1)
        f.answerAsActivatingPod(ActivatingPodModel())

        val part1 = async { f.pump.activatePodPart1(lowReservoir) }
        advanceTimeBy(PodSessionRules.PAIRING_RETRY_DELAY_MS - 1_000L)
        assertEquals(1, rules().pairings, "no second try before 3 s")
        // The failed pairing closed the link; the phone connects to the pod again during the wait.
        f.reconnect()
        f.answerAsActivatingPod(ActivatingPodModel())
        advanceTimeBy(60_000L)
        part1.await()

        assertEquals(2, rules().pairings)
        assertNotNull(f.stateManager.ltk, "the second pairing is stored")
    }

    @Test
    fun `a failed pairing is not tried again without the O5 pairing rules`() = runTest {
        val (f, rules) = fixture(recovers = false, failingPairings = 1)

        val result = f.pump.activatePodPart1(lowReservoir)

        assertFalse(result.success)
        assertEquals(1, rules().pairings)
        assertNull(f.stateManager.ltk)
    }

    @Test
    fun `a pairing that fails twice is not tried a third time`() = runTest {
        val (f, rules) = fixture(recovers = true, failingPairings = 2)

        val part1 = async { f.pump.activatePodPart1(lowReservoir) }
        advanceTimeBy(1_000L)
        f.reconnect()
        advanceTimeBy(60_000L)
        val result = part1.await()

        assertFalse(result.success)
        assertEquals(2, rules().pairings)
        assertTrue(f.stateManager.ltk == null)
    }

    private companion object {

        const val CONTROLLER_ID = 0x12345678L
        const val OLD_POD_ID = 0x12345679L

        fun podIdOf(address: ByteArray): Long = address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
    }
}
