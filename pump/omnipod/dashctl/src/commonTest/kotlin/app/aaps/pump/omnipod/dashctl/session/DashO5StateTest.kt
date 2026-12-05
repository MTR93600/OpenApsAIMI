package app.aaps.pump.omnipod.dashctl.session

import app.aaps.pump.omnipod.dashctl.driver.CrashingStore
import app.aaps.pump.omnipod.dashctl.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Omnipod 5 part of the pod state ([DashO5State]): the pod id of a pairing, the pairing, the AID
 * setup step, the reset that keeps the controller id and gives the next pod id (milos/o5
 * `O5PodStateManager.reset` and `O5BleManagerImpl.pairNewPod`, the cases of milos/o5
 * `InMemoryO5PodStateManagerTest` and `PersistedO5PodStateManagerTest` that are about these fields),
 * and the stored bytes. A Dash state has the same bytes as before. Runs on the JVM and on the iOS
 * simulator.
 */
class DashO5StateTest {

    private val ltk = ByteArray(16) { (it + 1).toByte() }

    private fun pairedO5(store: CrashingStore = CrashingStore(), podId: Long = CONTROLLER_ID + 1): DashPodStateManager =
        DashPodStateManager(store).also {
            it.startO5Pairing(CONTROLLER_ID, podId)
            it.updateFromO5Pairing(controllerId = CONTROLLER_ID, podId = podId, ltk = ltk, messageSequence = 7)
        }

    @Test
    fun `an O5 pairing stores the pod id as the unique id with the controller id`() {
        val state = pairedO5()
        assertEquals(CONTROLLER_ID + 1, state.uniqueId)
        assertContentEquals(ltk, state.ltk)
        assertEquals(1L, state.eapAkaSequenceNumber)
        assertEquals(DashO5State(controllerId = CONTROLLER_ID, podId = CONTROLLER_ID + 1), state.o5)
        assertEquals(PodType.OMNIPOD_5, state.podType)
    }

    @Test
    fun `the first command after an O5 pairing carries the message counter of the pairing as milos o5`() {
        assertEquals(7, pairedO5().messageSequenceNumber)
        val state = DashPodStateManager(CrashingStore())
        state.updateFromO5Pairing(controllerId = CONTROLLER_ID, podId = CONTROLLER_ID + 1, ltk = ltk, messageSequence = 0x13)
        assertEquals(3, state.messageSequenceNumber, "4 bits, as every command sequence")
    }

    @Test
    fun `a Dash state is a Dash pod with no O5 part`() {
        val state = DashPodStateManager(CrashingStore())
        state.updateFromPairing(uniqueId = 37879809L, ltk = ltk)
        assertNull(state.o5)
        assertEquals(PodType.DASH, state.podType)
        assertEquals(0, state.messageSequenceNumber, "a Dash pairing leaves the command sequence where it was")
        assertFailsWith<IllegalStateException> { state.markO5AidSetupDone() }
    }

    @Test
    fun `the first pairing of a controller uses the first pod id`() {
        val state = DashPodStateManager(CrashingStore())
        assertEquals(CONTROLLER_ID + 1, state.o5PodIdForPairing(CONTROLLER_ID))
        assertEquals(CONTROLLER_ID + 1, state.o5PodIdForPairing(CONTROLLER_ID + 2), "the low 2 bits of the controller id are free")
    }

    @Test
    fun `a pairing tried again uses the id its first try stored`() {
        val store = CrashingStore()
        val state = DashPodStateManager(store)
        state.startO5Pairing(CONTROLLER_ID, CONTROLLER_ID + 2)
        assertEquals(CONTROLLER_ID + 2, DashPodStateManager(store).o5PodIdForPairing(CONTROLLER_ID))
        assertEquals(OTHER_CONTROLLER_ID + 1, state.o5PodIdForPairing(OTHER_CONTROLLER_ID), "another controller starts at its own first id")
    }

    @Test
    fun `a reset gives the next pod the next id and keeps the controller id`() {
        val store = CrashingStore()
        val state = pairedO5(store)
        state.markO5AidSetupDone()
        state.updateActivationProgress(ActivationProgress.GOT_POD_VERSION)
        state.reset()
        assertNull(state.ltk)
        assertNull(state.uniqueId)
        assertEquals(ActivationProgress.NOT_STARTED, state.activationProgress)
        assertEquals(DashO5State(controllerId = CONTROLLER_ID, nextPodId = CONTROLLER_ID + 2), state.o5)
        assertEquals(DashPodState(o5 = state.o5), DashPodStateManager(store).currentState())
        assertEquals(CONTROLLER_ID + 2, state.o5PodIdForPairing(CONTROLLER_ID))
    }

    @Test
    fun `a reset after a pairing that never ended still moves on to the next id`() {
        val state = DashPodStateManager(CrashingStore())
        state.startO5Pairing(CONTROLLER_ID, CONTROLLER_ID + 1)
        state.reset()
        assertEquals(CONTROLLER_ID + 2, state.o5PodIdForPairing(CONTROLLER_ID))
    }

    @Test
    fun `the pod ids go round controller plus 1 to plus 3`() {
        val state = DashPodStateManager(CrashingStore())
        val ids = mutableListOf<Long>()
        repeat(4) {
            val id = state.o5PodIdForPairing(CONTROLLER_ID)
            ids += id
            state.startO5Pairing(CONTROLLER_ID, id)
            state.updateFromO5Pairing(CONTROLLER_ID, id, ltk, messageSequence = 7)
            state.reset()
        }
        assertEquals(listOf(1L, 2L, 3L, 1L).map { CONTROLLER_ID + it }, ids)
    }

    @Test
    fun `two resets in a row keep the next pod id`() {
        val state = pairedO5()
        state.reset()
        state.reset()
        assertEquals(CONTROLLER_ID + 2, state.o5PodIdForPairing(CONTROLLER_ID))
    }

    @Test
    fun `the next pod id of another controller is not used`() {
        val state = pairedO5()
        state.reset()
        assertEquals(OTHER_CONTROLLER_ID + 1, state.o5PodIdForPairing(OTHER_CONTROLLER_ID))
    }

    @Test
    fun `a pairing cannot start on a paired pod`() {
        assertFailsWith<IllegalStateException> { pairedO5().startO5Pairing(CONTROLLER_ID, CONTROLLER_ID + 2) }
    }

    @Test
    fun `the AID setup step is stored and survives a restart`() {
        val store = CrashingStore()
        pairedO5(store).markO5AidSetupDone()
        val restarted = DashPodStateManager(store)
        assertTrue(restarted.o5!!.aidSetupDone)
    }

    @Test
    fun `a Dash reset still clears everything`() {
        val state = DashPodStateManager(CrashingStore())
        state.updateFromPairing(uniqueId = 37879809L, ltk = ltk)
        state.reset()
        assertEquals(DashPodState(), state.currentState())
    }

    @Test
    fun `the O5 part round trips through the codec`() {
        for (o5 in listOf(
            DashO5State(controllerId = CONTROLLER_ID),
            DashO5State(controllerId = CONTROLLER_ID, podId = CONTROLLER_ID + 1, aidSetupDone = true),
            DashO5State(controllerId = CONTROLLER_ID, nextPodId = CONTROLLER_ID + 3),
            DashO5State(controllerId = 0xFFFF_FFFFL, podId = 0L, nextPodId = 0L, aidSetupDone = true),
        )) {
            val state = DashPodState(ltk = ltk, uniqueId = CONTROLLER_ID + 1, o5 = o5, acknowledgedAlerts = emptySet())
            assertEquals(state, DashPodStateCodec.decode(DashPodStateCodec.encode(state)))
        }
    }

    @Test
    fun `the O5 part is only added at the end so a Dash state has the same bytes as before`() {
        val dash = DashPodState(ltk = ltk, uniqueId = CONTROLLER_ID + 1, faultTimeMs = 5L)
        val o5 = dash.copy(o5 = DashO5State(controllerId = CONTROLLER_ID, podId = CONTROLLER_ID + 1, aidSetupDone = true))
        val dashBytes = DashPodStateCodec.encode(dash)
        val o5Bytes = DashPodStateCodec.encode(o5)
        // Same bytes up to the dose flags; the O5 state sets bit3 there and adds its part at the end.
        val flagsAt = dashBytes.size - 9
        assertEquals(0x01, dashBytes[flagsAt].toInt())
        assertEquals(0x09, o5Bytes[flagsAt].toInt())
        assertContentEquals(dashBytes.copyOfRange(0, flagsAt), o5Bytes.copyOfRange(0, flagsAt))
        assertContentEquals(dashBytes.copyOfRange(flagsAt + 1, dashBytes.size), o5Bytes.copyOfRange(flagsAt + 1, dashBytes.size))
        // controller id 8, pod id flag 1 + 8, next pod id flag 1, done flag 1.
        assertEquals(dashBytes.size + 8 + 1 + 8 + 1 + 1, o5Bytes.size)
        assertNull(DashPodStateCodec.decode(dashBytes).o5)
    }

    @Test
    fun `a Dash state with no dose part stays without one`() {
        val dash = DashPodState(ltk = ltk, uniqueId = 37879809L)
        val bytes = DashPodStateCodec.encode(dash)
        val withO5 = DashPodStateCodec.encode(dash.copy(o5 = DashO5State(controllerId = CONTROLLER_ID)))
        // Dose flags byte (1) + controller id (8) + pod id flag (1) + next id flag (1) + done flag (1).
        assertEquals(bytes.size + 12, withO5.size)
        assertContentEquals(bytes, withO5.copyOfRange(0, bytes.size))
    }

    @Test
    fun `a broken O5 part does not decode`() {
        val bytes = DashPodStateCodec.encode(DashPodState(ltk = ltk, o5 = DashO5State(controllerId = CONTROLLER_ID)))
        // The last byte is the aidSetupDone flag; 2 is not a flag.
        val bad = bytes.copyOf().also { it[it.size - 1] = 2 }
        assertFailsWith<IllegalArgumentException> { DashPodStateCodec.decode(bad) }
        // Cut short.
        assertFailsWith<IllegalArgumentException> { DashPodStateCodec.decode(bytes.copyOfRange(0, bytes.size - 1)) }
        // An unknown dose flag bit.
        val unknownBit = bytes.copyOf().also { it[it.size - 12] = 0x18 }
        assertFailsWith<IllegalArgumentException> { DashPodStateCodec.decode(unknownBit) }
        assertFalse(DashPodStateCodec.decode(bytes).o5!!.aidSetupDone)
    }

    private companion object {

        const val CONTROLLER_ID = 0x0C000000L
        const val OTHER_CONTROLLER_ID = 0x0D000000L
    }
}
