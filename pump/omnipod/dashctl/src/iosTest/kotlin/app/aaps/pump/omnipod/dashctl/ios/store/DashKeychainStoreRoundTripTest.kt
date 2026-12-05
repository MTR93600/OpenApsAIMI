package app.aaps.pump.omnipod.dashctl.ios.store

import app.aaps.pump.omnipod.dashctl.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dashctl.session.DashPodState
import app.aaps.pump.omnipod.dashctl.session.DashPodStateRead
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The real iOS Keychain: the query the store builds is accepted, and on a host with a Keychain a pod
 * state is written, read back, replaced and removed.
 *
 * The store used to give the Keychain a Kotlin `Map`, and every call answered `errSecParam` (-50): on
 * a phone nothing was ever saved and every pod command was refused. The codec tests could not see it,
 * because they never call the Keychain. A probe on the simulator gave -50 for the old query and -25291
 * (`errSecNotAvailable`: the test process has no Keychain) for the new one, so the query check below
 * fails on the old code even where the round trip cannot run.
 */
class DashKeychainStoreRoundTripTest {

    private val store = DashKeychainStateStore(service = "app.aaps.test.dash.roundtrip", account = "pod-state-test")

    @AfterTest
    fun cleanUp() {
        store.clear()
    }

    @Test
    fun theKeychainAcceptsTheQuery() {
        val read = store.read()
        val reason = (read as? DashPodStateRead.Unreadable)?.reason.orEmpty()
        assertFalse(reason.endsWith("status $ERR_SEC_PARAM"), reason)
    }

    @Test
    fun aSavedStateIsReadBackThenReplacedThenRemoved() {
        store.clear()
        val start = store.read()
        if ((start as? DashPodStateRead.Unreadable)?.reason?.endsWith("status $ERR_SEC_NOT_AVAILABLE") == true) return // no Keychain in this test host
        assertIs<DashPodStateRead.Empty>(start, (start as? DashPodStateRead.Unreadable)?.reason)

        val first = DashPodState(
            ltk = ByteArray(16) { (it * 3).toByte() },
            eapAkaSequenceNumber = 42L,
            messageSequenceNumber = 7,
            uniqueId = 123456L,
            activationProgress = ActivationProgress.COMPLETED,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF"
        )
        assertTrue(store.saveChecked(first))
        val read = assertIs<DashPodStateRead.Loaded>(store.read())
        assertEquals(first, read.state)
        assertContentEquals(first.ltk, read.state.ltk)

        val second = first.copy(eapAkaSequenceNumber = 43L, messageSequenceNumber = 8)
        assertTrue(store.saveChecked(second))
        assertEquals(second, assertIs<DashPodStateRead.Loaded>(store.read()).state)

        store.clear()
        assertIs<DashPodStateRead.Empty>(store.read())
    }

    private companion object {

        /** iOS `errSecParam`: the query itself is wrong. */
        const val ERR_SEC_PARAM = -50

        /** iOS `errSecNotAvailable`: no Keychain in this process (the simulator test host). */
        const val ERR_SEC_NOT_AVAILABLE = -25291
    }
}
