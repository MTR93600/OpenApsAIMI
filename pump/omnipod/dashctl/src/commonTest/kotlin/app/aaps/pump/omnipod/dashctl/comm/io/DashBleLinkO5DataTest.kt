package app.aaps.pump.omnipod.dashctl.comm.io

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.core.interfaces.pump.ble.session.BleGattCharacteristic
import app.aaps.core.interfaces.pump.ble.session.BleGattService
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.connection.DashConnectResult
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnection
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodLink
import app.aaps.pump.omnipod.dashctl.parity.toParityHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Step 4 of the O5 port in [DashBleLink]: the O5 DATA characteristic (milos/o5 `ServiceDiscoverer`,
 * `SharedBleConnection.createMessageIO`, `IncomingPackets`), notify or indicate by the property
 * (milos/o5 `BleIO.usesIndicate`), the HELLO id (milos/o5 `O5Connection.hello`), and the write length
 * check (risk R6 of the plan). The Dash link must not change.
 *
 * The fake central answers inside each call; the link takes the answers from its queues.
 */
class DashBleLinkO5DataTest {

    private val central = AnsweringCentral()

    private fun link(profile: PodProfile, hello: Int? = null): DashBleLink =
        DashBleLink(central, POD, SilentPodLogger, profile) { hello }.also { central.link = it }

    @Test
    fun anO5LinkReadsTheO5DataCharacteristicAndIgnoresTheDashOne() {
        val link = link(PodProfile.OMNIPOD_5)
        link.onEvent(BleCentralEvent.Value(POD, CharacteristicType.DATA.value, byteArrayOf(1)))
        link.onEvent(BleCentralEvent.Value(POD, CharacteristicType.DATA_O5.value.uppercase(), byteArrayOf(2)))

        assertContentEquals(byteArrayOf(2), link.data.receivePacket(0))
        assertNull(link.data.receivePacket(0))
        assertNull(link.cmd.receivePacket(0))
    }

    @Test
    fun aDashLinkIgnoresTheO5DataCharacteristic() {
        val link = link(PodProfile.DASH)
        link.onEvent(BleCentralEvent.Value(POD, CharacteristicType.DATA_O5.value, byteArrayOf(2)))

        assertNull(link.data.receivePacket(0))
    }

    @Test
    fun anO5DataWriteGoesToTheO5CharacteristicAndItsConfirmationIsTaken() {
        val link = link(PodProfile.OMNIPOD_5)

        assertEquals(BleSendSuccess, link.data.sendAndConfirmPacket(byteArrayOf(9)))
        assertEquals(listOf("write ${CharacteristicType.DATA_O5.value} 09"), central.calls.filter { it.startsWith("write") })
    }

    @Test
    fun everyO5WriteGoesWithoutResponseAndNeedsNoConfirmation() {
        val link = link(PodProfile.OMNIPOD_5)

        assertEquals(BleSendSuccess, link.data.sendAndConfirmPacket(byteArrayOf(9)))
        assertEquals(BleSendSuccess, link.cmd.sendAndConfirmPacket(byteArrayOf(4)))
        assertEquals(listOf(false, false), central.writeTypes)
    }

    @Test
    fun aDashWriteStillGoesWithResponse() {
        val link = link(PodProfile.DASH)

        assertEquals(BleSendSuccess, link.data.sendAndConfirmPacket(byteArrayOf(9)))
        assertEquals(listOf(true), central.writeTypes)
    }

    @Test
    fun anO5WriteFailsWhenThePlatformNeverGetsReady() {
        val link = link(PodProfile.OMNIPOD_5)
        central.canSend = false

        assertIs<BleSendErrorSending>(link.data.sendAndConfirmPacket(byteArrayOf(9)))
        assertTrue(central.writeTypes.isEmpty())
    }

    @Test
    fun anO5PrepareFindsTheO5DataCharacteristicSaysHelloWithTheControllerIdAndPicksNotifyByProperty() {
        central.dataProperties = setOf(BleCharProperty.Write, BleCharProperty.Notify)
        central.writeLength = 244
        val link = link(PodProfile.OMNIPOD_5, hello = 0x11223344)

        assertEquals(DashLinkSetupResult.Ready, link.prepare(SHORT))

        assertEquals(
            listOf(
                "discoverServices",
                "discoverCharacteristics ${DashBleLink.SERVICE_UUID}",
                "maximumWriteValueLength withResponse=false",
                "write ${CharacteristicType.CMD.value} 06010411223344",
                "enableNotify ${CharacteristicType.CMD.value} indicate=true",
                "enableNotify ${CharacteristicType.DATA_O5.value} indicate=false",
            ),
            central.calls
        )
    }

    @Test
    fun anO5PrepareFailsWhenThePodHasOnlyTheDashDataCharacteristic() {
        central.dataUuid = CharacteristicType.DATA.value
        val link = link(PodProfile.OMNIPOD_5)

        val failed = assertIs<DashLinkSetupResult.Failed>(link.prepare(SHORT))
        assertEquals(DashLinkSetupStep.FIND_CHARACTERISTICS, failed.step)
        assertTrue(failed.reason.contains(CharacteristicType.DATA_O5.value), failed.reason)
    }

    /** milos/o5 only logs a smaller MTU; the link is set up as usual. */
    @Test
    fun anO5LinkWithASmallWriteLengthIsNotRefused() {
        central.writeLength = 182
        val link = link(PodProfile.OMNIPOD_5, hello = 1)

        assertEquals(DashLinkSetupResult.Ready, link.prepare(SHORT))
        assertTrue(central.calls.any { it.startsWith("enableNotify") }, "${central.calls}")
    }

    /** A platform that cannot tell is not refused (only logged). */
    @Test
    fun anUnknownWriteLengthIsNotRefused() {
        central.writeLength = null
        val link = link(PodProfile.OMNIPOD_5, hello = 1)

        assertEquals(DashLinkSetupResult.Ready, link.prepare(SHORT))
    }

    @Test
    fun withoutAHelloIdTheO5LinkSendsTheDashIdAsUpstream() {
        central.writeLength = 244
        val link = link(PodProfile.OMNIPOD_5, hello = null)

        assertEquals(DashLinkSetupResult.Ready, link.prepare(SHORT))
        assertTrue("write ${CharacteristicType.CMD.value} 06010400001092" in central.calls, "${central.calls}")
    }

    /** Dash: no write length asked, indications always, the Dash DATA characteristic, the Dash hello. */
    @Test
    fun theDashPrepareIsAsBefore() {
        central.dataUuid = CharacteristicType.DATA.value
        central.dataProperties = setOf(BleCharProperty.Write, BleCharProperty.Notify)
        val link = link(PodProfile.DASH, hello = null)

        assertEquals(DashLinkSetupResult.Ready, link.prepare(SHORT))

        assertEquals(
            listOf(
                "discoverServices",
                "discoverCharacteristics ${DashBleLink.SERVICE_UUID}",
                "write ${CharacteristicType.CMD.value} 06010400001092",
                "enableNotify ${CharacteristicType.CMD.value} indicate=true",
                "enableNotify ${CharacteristicType.DATA.value} indicate=true",
            ),
            central.calls
        )
    }

    /** [DashPodConnection] gives the profile and the hello id to its link and its `MessageIO`. */
    @Test
    fun anO5ConnectionSetsUpAnO5LinkForAnUnpairedPod() {
        central.writeLength = 244
        val client = UnpairedClient()
        val connection = DashPodConnection(
            central, POD, SilentPodLogger, client, discoveryTimeoutMs = SHORT,
            profile = PodProfile.OMNIPOD_5, helloControllerId = { 0x00ABCDEF }
        )
        central.onAnyEvent = connection::onEvent

        assertIs<DashConnectResult.LinkReady>(connection.connect())

        assertTrue("write ${CharacteristicType.CMD.value} 06010400abcdef" in central.calls, "${central.calls}")
        assertTrue("enableNotify ${CharacteristicType.DATA_O5.value} indicate=true" in central.calls, "${central.calls}")
        assertEquals(1, client.links.size)
    }

    private class UnpairedClient : DashLinkClient {

        val links = mutableListOf<DashPodLink>()
        override fun isPaired(): Boolean = false
        override fun hasSession(): Boolean = false
        override fun tryLockLink(): Boolean = true
        override fun unlockLink() {}
        override fun attachLink(link: DashPodLink) {
            links += link
        }

        override fun startSession() = error("not paired")
    }

    /** Answers each call at once, inside the call. Records the calls. */
    private class AnsweringCentral : BleCentral {

        var link: DashBleLink? = null
        var onAnyEvent: ((BleCentralEvent) -> Unit)? = null
        val calls = mutableListOf<String>()
        var dataUuid = CharacteristicType.DATA_O5.value
        var dataProperties = setOf(BleCharProperty.Write, BleCharProperty.Indicate)
        var writeLength: Int? = 244
        val writeTypes = mutableListOf<Boolean>()
        var canSend = true

        private fun deliver(event: BleCentralEvent) {
            onAnyEvent?.invoke(event) ?: link?.onEvent(event)
        }

        override fun discoverServices(id: String) {
            calls += "discoverServices"
            deliver(BleCentralEvent.Services(id, listOf(BleGattService(DashBleLink.SERVICE_UUID, emptyList())), 0))
        }

        override fun discoverCharacteristics(id: String, serviceUuid: String) {
            calls += "discoverCharacteristics $serviceUuid"
            deliver(
                BleCentralEvent.Characteristics(
                    id,
                    serviceUuid,
                    listOf(
                        BleGattCharacteristic(CharacteristicType.CMD.value, setOf(BleCharProperty.Write, BleCharProperty.Indicate)),
                        BleGattCharacteristic(dataUuid, dataProperties)
                    ),
                    0
                )
            )
        }

        override fun maximumWriteValueLength(id: String, withResponse: Boolean): Int? {
            calls += "maximumWriteValueLength withResponse=$withResponse"
            return writeLength
        }

        override fun write(id: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean): Boolean {
            calls += "write $characteristicUuid ${data.toParityHex()}"
            writeTypes += withResponse
            // As CoreBluetooth: only a write with response is confirmed.
            if (withResponse) deliver(BleCentralEvent.Written(id, characteristicUuid, 0))
            return true
        }

        override fun canSendWriteWithoutResponse(id: String): Boolean = canSend

        override fun enableNotify(id: String, characteristicUuid: String, indicate: Boolean): Boolean {
            calls += "enableNotify $characteristicUuid indicate=$indicate"
            deliver(BleCentralEvent.DescriptorWritten(id, DashBleLink.CCC_DESCRIPTOR_UUID, 0))
            return true
        }

        override fun adapterState(): BleAdapterState = BleAdapterState.PoweredOn
        override fun startScan() {}
        override fun stopScan() {}
        override fun connect(id: String): Boolean = true
        override fun cancel(id: String) {
            calls += "cancel"
        }

        override fun release(id: String) {}
        override fun cachedName(id: String): String? = null
    }

    private companion object {

        const val POD = "POD-O5"
        const val SHORT = 300L
    }
}
