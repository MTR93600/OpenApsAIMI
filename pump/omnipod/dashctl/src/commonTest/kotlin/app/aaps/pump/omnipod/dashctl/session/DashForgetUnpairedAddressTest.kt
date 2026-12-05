package app.aaps.pump.omnipod.dashctl.session

import app.aaps.pump.omnipod.dashctl.driver.CrashingStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [DashPodStateManager.forgetUnpairedBluetoothAddress]: milos/o5 `O5BleManagerImpl.pairNewPod`
 * forgets the stored address of a pod that never got paired, so the next scan may find a pod under any
 * address. A paired pod keeps its address.
 */
class DashForgetUnpairedAddressTest {

    @Test
    fun theAddressOfAPodThatWasNeverPairedIsForgottenAndStored() {
        val store = CrashingStore()
        val state = DashPodStateManager(store)
        state.updateBluetoothAddress("POD-1")
        val savesBefore = store.saves

        assertEquals("POD-1", state.forgetUnpairedBluetoothAddress())

        assertNull(state.bluetoothAddress)
        assertEquals(savesBefore + 1, store.saves)
        state.updateBluetoothAddress("POD-2")
        assertEquals("POD-2", state.bluetoothAddress)
    }

    @Test
    fun aPairedPodKeepsItsAddress() {
        val state = DashPodStateManager(CrashingStore())
        state.updateBluetoothAddress("POD-1")
        state.updateFromPairing(uniqueId = 37879809L, ltk = ByteArray(16))

        assertNull(state.forgetUnpairedBluetoothAddress())
        assertEquals("POD-1", state.bluetoothAddress)
    }

    @Test
    fun nothingStoredNothingWritten() {
        val store = CrashingStore()
        val state = DashPodStateManager(store)
        val savesBefore = store.saves

        assertNull(state.forgetUnpairedBluetoothAddress())
        assertEquals(savesBefore, store.saves)
    }
}
