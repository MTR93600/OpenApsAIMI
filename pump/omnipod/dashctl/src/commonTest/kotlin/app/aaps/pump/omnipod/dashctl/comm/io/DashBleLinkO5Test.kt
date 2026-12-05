package app.aaps.pump.omnipod.dashctl.comm.io

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.command.BleCommandSuccess
import app.aaps.pump.omnipod.dashctl.parity.toParityHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The O5 parts of [DashBleLink] in step 2 of the O5 port: the PAIR_STATUS skip of
 * [CmdBleIO.expectCommandType] (milos/o5 `CmdBleIO`), only with [PodProfile.OMNIPOD_5], and
 * [CmdBleIO.hello] with another controller id.
 *
 * The packets are given to the link before the wait, so no wait is really needed.
 */
class DashBleLinkO5Test {

    private val central = ConfirmingCentral()

    private fun link(profile: PodProfile): DashBleLink =
        DashBleLink(central, POD, SilentPodLogger, profile).also { central.link = it }

    private fun DashBleLink.podSendsOnCmd(vararg packets: ByteArray) {
        for (packet in packets) onEvent(BleCentralEvent.Value(POD, CharacteristicType.CMD.value, packet))
    }

    @Test
    fun o5SkipsPairStatusPacketsBeforeTheExpectedCommand() {
        val link = link(PodProfile.OMNIPOD_5)
        link.podSendsOnCmd(byteArrayOf(0x08), byteArrayOf(0x08), byteArrayOf(0x04))

        assertEquals(BleConfirmSuccess, link.cmd.expectCommandType(BleCommandSuccess, 1000))
        assertNull(link.cmd.receivePacket(0))
    }

    @Test
    fun o5GivesAnErrorWhenOnlyPairStatusComesBeforeTheTimeout() {
        val link = link(PodProfile.OMNIPOD_5)
        link.podSendsOnCmd(byteArrayOf(0x08))

        assertIs<BleConfirmError>(link.cmd.expectCommandType(BleCommandSuccess, 50))
    }

    @Test
    fun o5GivesIncorrectDataForAnotherCommandAfterPairStatus() {
        val link = link(PodProfile.OMNIPOD_5)
        link.podSendsOnCmd(byteArrayOf(0x08), byteArrayOf(0x05))

        val result = assertIs<BleConfirmIncorrectData>(link.cmd.expectCommandType(BleCommandSuccess, 1000))
        assertContentEquals(byteArrayOf(0x05), result.payload)
    }

    @Test
    fun o5GivesIncorrectDataForAnEmptyPacket() {
        val link = link(PodProfile.OMNIPOD_5)
        link.podSendsOnCmd(ByteArray(0))

        assertIs<BleConfirmIncorrectData>(link.cmd.expectCommandType(BleCommandSuccess, 1000))
    }

    /** Dash keeps its behaviour: a PAIR_STATUS packet is a wrong answer, as before (Q5 is open). */
    @Test
    fun dashTreatsPairStatusAsAWrongAnswerAsBefore() {
        val link = link(PodProfile.DASH)
        link.podSendsOnCmd(byteArrayOf(0x08), byteArrayOf(0x04))

        val result = assertIs<BleConfirmIncorrectData>(link.cmd.expectCommandType(BleCommandSuccess, 1000))
        assertContentEquals(byteArrayOf(0x08), result.payload)
    }

    /** The default profile is Dash. */
    @Test
    fun aLinkWithoutAProfileIsDash() {
        val link = DashBleLink(central, POD, SilentPodLogger).also { central.link = it }
        link.podSendsOnCmd(byteArrayOf(0x08))

        assertIs<BleConfirmIncorrectData>(link.cmd.expectCommandType(BleCommandSuccess, 1000))
    }

    @Test
    fun helloWithAControllerIdSendsThatIdInTheDashHelloBytes() {
        val link = link(PodProfile.OMNIPOD_5)

        assertEquals(BleSendSuccess, link.cmd.hello(0x11223344))
        assertEquals(BleSendSuccess, link.cmd.hello())

        assertEquals(listOf("06010411223344", "06010400001092"), central.writes)
    }

    /** Confirms every write at once, inside the call. Nothing else. */
    private class ConfirmingCentral : BleCentral {

        lateinit var link: DashBleLink
        val writes = mutableListOf<String>()

        override fun write(id: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean): Boolean {
            writes += data.toParityHex()
            link.onEvent(BleCentralEvent.Written(id, characteristicUuid, 0))
            return true
        }

        override fun adapterState(): BleAdapterState = BleAdapterState.PoweredOn
        override fun startScan() {}
        override fun stopScan() {}
        override fun connect(id: String): Boolean = true
        override fun cancel(id: String) {}
        override fun release(id: String) {}
        override fun discoverServices(id: String) {}
        override fun discoverCharacteristics(id: String, serviceUuid: String) {}
        override fun enableNotify(id: String, characteristicUuid: String, indicate: Boolean): Boolean = true
        override fun cachedName(id: String): String? = null
    }

    private companion object {

        const val POD = "POD-O5"
    }
}
