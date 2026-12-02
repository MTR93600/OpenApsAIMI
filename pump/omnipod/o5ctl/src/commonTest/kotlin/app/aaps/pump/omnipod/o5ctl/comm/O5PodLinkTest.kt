package app.aaps.pump.omnipod.o5ctl.comm

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.O5IdRotation
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.dashctl.comm.message.MessageIO
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import app.aaps.pump.omnipod.dashctl.session.DashO5State
import app.aaps.pump.omnipod.dashctl.session.DashPodState
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import app.aaps.pump.omnipod.o5ctl.comm.message.O5PacketPod
import app.aaps.pump.omnipod.o5ctl.comm.pair.FakeO5PairingPod
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.comm.pair.TestDer
import app.aaps.pump.omnipod.o5ctl.crypto.platformAesCcmCipher
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [O5PodLink]: the choices of milos/o5 `O5BleManagerImpl.pairNewPod` / `pairNewPodAttempt` (controller
 * id, pod id, forgotten address), the pairing over O5 packets ([O5PacketPod] in front of
 * [FakeO5PairingPod]), the ids of the session and the signer.
 */
class O5PodLinkTest {

    private val p256 = platformP256Crypto()
    private val usedControllerIds = mutableListOf<Long>()
    private val state = DashPodStateManager(MemoryStore())
    private val podLink = O5PodLink(NoLogger, state, p256)

    @AfterTest
    fun tearDown() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    @Test
    fun withoutACertificateNoPairingStartsAndNothingIsStored() {
        O5RegistrationData.allValues.forEach { O5RegistrationData.remove(it.controllerId) }

        val e = assertFailsWith<PairingException> { podLink.beforePairingScan() }

        assertEquals("No O5 registration data available", e.message)
        assertNull(state.o5)
        assertNull(podLink.helloControllerId())
    }

    @Test
    fun aPairingTakesTheInstalledControllerAndItsFirstPodIdAndSaysHelloWithIt() {
        val controllerId = install(0x00A1B2C0L)

        podLink.beforePairingScan()

        assertEquals(DashO5State(controllerId = controllerId, podId = O5IdRotation.firstPodId(controllerId)), state.o5)
        assertEquals(controllerId.toInt(), podLink.helloControllerId())
    }

    @Test
    fun theStoredAddressOfAPodThatWasNeverPairedIsForgotten() {
        install(0x00A1B2C4L)
        state.updateBluetoothAddress("OLD-POD")

        podLink.beforePairingScan()

        assertNull(state.bluetoothAddress)
    }

    @Test
    fun aSecondTryKeepsTheStoredControllerAndPodId() {
        val first = install(0x00A1B2C8L)
        podLink.beforePairingScan()
        install(0x00C1D2E0L)

        repeat(5) { podLink.beforePairingScan() }

        assertEquals(DashO5State(controllerId = first, podId = O5IdRotation.firstPodId(first)), state.o5)
    }

    @Test
    fun aStoredControllerWhoseCertificateWasRemovedIsReplaced() {
        val first = install(0x00A1B2CCL)
        podLink.beforePairingScan()
        O5RegistrationData.remove(first)
        val second = install(0x00C1D2E4L)

        podLink.beforePairingScan()

        assertEquals(DashO5State(controllerId = second, podId = O5IdRotation.firstPodId(second)), state.o5)
    }

    @Test
    fun aBrokenCertificateFailsBeforeTheScan() {
        val controllerId = 0x00A1B2D0L
        usedControllerIds += controllerId
        val privateKey = p256.generatePrivateKey()
        val otherPublic = p256.publicFromPrivate(p256.generatePrivateKey())
        O5RegistrationData.install(
            O5RegistrationData(controllerId, privateKey.toO5Hex(), otherPublic.toO5Hex(), "", ""),
            O5RegistrationData.O5RegistrationSource.IMPORTED
        )

        assertFailsWith<PairingException> { podLink.beforePairingScan() }
        assertNull(state.o5)
    }

    @Test
    fun pairWithoutAStartedPairingFails() {
        assertFailsWith<PairingException> { podLink.pair(MessageIO(NoLogger, O5PacketPodStub.cmd, O5PacketPodStub.data, PodProfile.OMNIPOD_5)) }
    }

    @Test
    fun thePairingOverO5PacketsStoresTheLtkAndTheIdsAndGivesTheSessionCounter() {
        val certificate = installWithCertificate(0x00A1B2D4L)
        podLink.beforePairingScan()
        val podIdLong = O5IdRotation.firstPodId(certificate.controllerId)
        val pod = FakeO5PairingPod(
            p256 = p256,
            aesCcm = platformAesCcmCipher(),
            podId = Id.fromLong(podIdLong),
            controllerPublicKey = certificate.publicKey,
            expectedIntermediateCa = certificate.intermediateCa,
            expectedTlsCertificate = certificate.tlsCertificate,
        )
        val link = O5PacketPod(pod)

        val msgSeq = podLink.pair(MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5))

        assertEquals(emptyList(), pod.problems)
        assertEquals(6.toByte(), msgSeq)
        assertContentEquals(pod.podLtk, state.ltk)
        assertEquals(podIdLong, state.uniqueId)
        assertEquals(DashO5State(controllerId = certificate.controllerId, podId = podIdLong), state.o5)
        assertEquals(PodType.OMNIPOD_5, state.podType)
        assertEquals(6, state.messageSequenceNumber)

        val ids = podLink.sessionIds()
        val expected = Ids.forController(Id.fromLong(certificate.controllerId), Id.fromLong(podIdLong))
        assertContentEquals(expected.myId.address, ids.myId.address)
        assertContentEquals(expected.podId.address, ids.podId.address)

        val signer = podLink.commandSigner()
        val signed = byteArrayOf(1, 2, 3)
        assertTrue(O5CertificateStore.verifySignature(signer.signRaw(signed), signed, certificate.publicKey))
    }

    @Test
    fun noSessionIdsAndNoSignerForAPodThatIsNotAnO5Pod() {
        assertFailsWith<PairingException> { podLink.sessionIds() }
        assertFailsWith<PairingException> { podLink.commandSigner() }
    }

    private fun install(controllerId: Long): Long {
        usedControllerIds += controllerId
        val privateKey = p256.generatePrivateKey()
        O5RegistrationData.install(
            O5RegistrationData(controllerId, privateKey.toO5Hex(), p256.publicFromPrivate(privateKey).toO5Hex(), "", ""),
            O5RegistrationData.O5RegistrationSource.IMPORTED
        )
        return controllerId
    }

    private class Certificate(val controllerId: Long, val publicKey: ByteArray, val intermediateCa: ByteArray, val tlsCertificate: ByteArray)

    private fun installWithCertificate(controllerId: Long): Certificate {
        usedControllerIds += controllerId
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        val intermediateCa = byteArrayOf(1, 2, 3, 4)
        val tlsCertificate = TestDer.seq(TestDer.spki(publicKey), TestDer.tlv(0x04, ByteArray(8)))
        O5RegistrationData.install(
            O5RegistrationData(controllerId, privateKey.toO5Hex(), publicKey.toO5Hex(), JavaBase64.encode(intermediateCa), JavaBase64.encode(tlsCertificate)),
            O5RegistrationData.O5RegistrationSource.IMPORTED
        )
        return Certificate(controllerId, publicKey, intermediateCa, tlsCertificate)
    }

    /** A link nobody answers: [O5PodLink.pair] must fail before it sends anything. */
    private val O5PacketPodStub = O5PacketPod(FakeO5PairingPod(
        p256 = p256,
        aesCcm = platformAesCcmCipher(),
        podId = Id.fromLong(1),
        controllerPublicKey = ByteArray(64),
        expectedIntermediateCa = ByteArray(0),
        expectedTlsCertificate = ByteArray(0),
    ))

    private class MemoryStore : DashPodStateStore {

        private var state: DashPodState? = null
        override fun load(): DashPodState? = state
        override fun save(state: DashPodState) {
            this.state = state
        }

        override fun clear() {
            state = null
        }
    }
}
