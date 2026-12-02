package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.o5ctl.crypto.platformAesCcmCipher
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.crypto.platformSecureRandomBytes
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [O5LTKExchanger]. Port of the upstream (milos/o5) `O5LTKExchangerTest`: the two CRC-16 functions,
 * the failure paths of `o5NegotiateLTK()`, and the full handshake. Upstream drives a Mockito
 * `MessageIO`; here [FakeO5PairingPod] plays the pod behind a `MessageChannel`. The fake checks every
 * message the controller sends (bytes, CRCs, AES-CCM, the SPS2 signature), which the upstream mock
 * did not.
 *
 * As upstream says, this does NOT show that the wire format matches a real pod: nothing here can,
 * without hardware. The certificate bytes are synthetic; no real credential is used.
 */
class O5LTKExchangerTest {

    @Test
    fun crc16XmodemMatchesTheStandardCrc16XmodemCheckValue() {
        assertEquals(0x31C3, O5LTKExchanger.crc16XMODEM("123456789".encodeToByteArray()))
    }

    @Test
    fun crc16XmodemOfEmptyInputIsZero() {
        assertEquals(0, O5LTKExchanger.crc16XMODEM(ByteArray(0)))
    }

    @Test
    fun classicCrc16IsDeterministicAndSensitiveToEveryInputByte() {
        val a = O5LTKExchanger.classicCrc16(byteArrayOf(0x01, 0x02, 0x03))
        val aAgain = O5LTKExchanger.classicCrc16(byteArrayOf(0x01, 0x02, 0x03))
        val b = O5LTKExchanger.classicCrc16(byteArrayOf(0x01, 0x02, 0x04))

        assertEquals(a, aAgain)
        assertNotEquals(a, b)
    }

    @Test
    fun classicCrc16AndCrc16XmodemAreDifferentAlgorithms() {
        val data = "regression guard".encodeToByteArray()

        assertNotEquals(O5LTKExchanger.crc16XMODEM(data), O5LTKExchanger.classicCrc16(data))
    }

    @Test
    fun classicCrc16OfEmptyInputIsZero() {
        assertEquals(0, O5LTKExchanger.classicCrc16(ByteArray(0)))
    }

    /** Values computed by a Python script from the upstream table, not from this code. */
    @Test
    fun classicCrc16KnownValues() {
        assertEquals(0x0265, O5LTKExchanger.classicCrc16("123456789".encodeToByteArray()))
        assertEquals(0x0246, O5LTKExchanger.classicCrc16(byteArrayOf(0x12, 0x34, 0x56, 0x79, 0x00, 0x03, 0x0e, 0x01, 0x00)))
    }

    private val p256 = platformP256Crypto()
    private val usedControllerIds = mutableListOf<Long>()
    private val dummyId = Id.fromLong(0xDEADBEEFL)

    @AfterTest
    fun tearDownRegistrations() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    private class Setup(val certStore: O5CertificateStore, val intermediateCa: ByteArray, val tlsCertificate: ByteArray)

    private fun newCertStore(controllerId: Long): Setup {
        usedControllerIds.add(controllerId)
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        // Synthetic certificate bytes, as upstream. Kept below 256 bytes: see FakeO5PairingPod.podCertificate.
        val intermediateCa = byteArrayOf(1, 2, 3, 4)
        val tlsCertificate = TestDer.seq(TestDer.spki(publicKey))
        O5RegistrationData.install(
            O5RegistrationData(
                controllerId = controllerId,
                privateKeyHex = privateKey.toO5Hex(),
                publicKeyHex = publicKey.toO5Hex(),
                intermediateCABase64 = JavaBase64.encode(intermediateCa),
                tlsCertificateBase64 = JavaBase64.encode(tlsCertificate)
            ),
            source = O5RegistrationData.O5RegistrationSource.DOWNLOADED,
        )
        return Setup(O5CertificateStore(NoLogger, p256, controllerId), intermediateCa, tlsCertificate)
    }

    private fun newPod(setup: Setup, podId: Id) = FakeO5PairingPod(
        p256 = p256,
        aesCcm = platformAesCcmCipher(),
        podId = podId,
        controllerPublicKey = setup.certStore.signingPublicKeyRaw,
        expectedIntermediateCa = setup.intermediateCa,
        expectedTlsCertificate = setup.tlsCertificate
    )

    @Test
    fun o5NegotiateLtkThrowsWhenTheSp1Sp2SendFails() {
        val setup = newCertStore(0x10000001L)
        val pod = newPod(setup, dummyId.increment()).apply { failSendAtSequence = 1 }

        assertFailsWith<PairingException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, dummyId, dummyId.increment()).o5NegotiateLTK()
        }
    }

    @Test
    fun o5NegotiateLtkThrowsWhenSps0IsNeverReceived() {
        val setup = newCertStore(0x10000002L)
        val pod = newPod(setup, dummyId.increment()).apply { replyLimit = 0 }

        val exception = assertFailsWith<PairingException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, dummyId, dummyId.increment()).o5NegotiateLTK()
        }
        assertTrue(exception.message!!.contains("SPS0"))
    }

    @Test
    fun o5NegotiateLtkThrowsWhenThePodsSps0CrcDoesNotMatch() {
        val setup = newCertStore(0x10000003L)
        val pod = newPod(setup, dummyId.increment()).apply { sps0Reply = byteArrayOf(0x00, 0x00, 0x09, 0x00, 0x00) }

        val exception = assertFailsWith<PairingException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, dummyId, dummyId.increment()).o5NegotiateLTK()
        }
        assertEquals("SPS0 CRC mismatch: expected 9129, received 0000", exception.message)
    }

    @Test
    fun o5NegotiateLtkThrowsWhenSps1IsNeverReceived() {
        val setup = newCertStore(0x10000004L)
        val pod = newPod(setup, dummyId.increment()).apply { replyLimit = 1 }

        val exception = assertFailsWith<PairingException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, dummyId, dummyId.increment()).o5NegotiateLTK()
        }
        assertTrue(exception.message!!.contains("SPS1"))
    }

    @Test
    fun o5NegotiateLtkThrowsMessageIoExceptionWhenThePodsSps1PayloadIsTheWrongSize() {
        val setup = newCertStore(0x10000005L)
        val pod = newPod(setup, dummyId.increment()).apply { sps1Reply = ByteArray(10) }

        assertFailsWith<MessageIOException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, dummyId, dummyId.increment()).o5NegotiateLTK()
        }
    }

    @Test
    fun o5NegotiateLtkCompletesTheFullHandshakeAndDerivesAMatchingLtk() {
        val setup = newCertStore(0x10000006L)
        val myId = Id.fromLong(setup.certStore.controllerId)
        val podId = myId.increment()
        val pod = newPod(setup, podId)
        val keyExchange = O5KeyExchange(NoLogger, p256, platformSecureRandomBytes(), setup.certStore.controllerIdData)

        val result = O5LTKExchanger(NoLogger, pod, setup.certStore, myId, podId, keyExchange).o5NegotiateLTK()

        assertEquals(emptyList(), pod.problems)
        assertContentEquals(pod.podLtk, result.ltk)
        assertEquals(6.toByte(), result.msgSeq)
        // The pod transcript helper of O5KeyExchange matches what the pod signed, and the pod's
        // signature verifies with the public key of its SPS2.1 certificate.
        assertContentEquals(pod.podTranscript, keyExchange.buildPodChannelBindingTranscript())
        val podCertKey = O5CertificateStore.extractP256PublicKey(pod.podCertificate)!!
        assertTrue(O5CertificateStore.verifySignature(pod.podSignature!!, keyExchange.buildPodChannelBindingTranscript(), podCertKey))
    }

    @Test
    fun aMissingP0OrAFailedSp0Gp0SendStillEndsThePairing() {
        val setup = newCertStore(0x10000007L)
        val myId = Id.fromLong(setup.certStore.controllerId)
        val pod = newPod(setup, myId.increment()).apply {
            failSendAtSequence = 6
            replyLimit = 4
        }

        val result = O5LTKExchanger(NoLogger, pod, setup.certStore, myId, myId.increment()).o5NegotiateLTK()

        assertEquals(emptyList(), pod.problems)
        assertContentEquals(pod.podLtk, result.ltk)
    }

    @Test
    fun aWrongP0PayloadEndsThePairingWithAnError() {
        val setup = newCertStore(0x10000008L)
        val myId = Id.fromLong(setup.certStore.controllerId)
        val pod = newPod(setup, myId.increment()).apply { p0Reply = byteArrayOf(0x5a) }

        val exception = assertFailsWith<PairingException> {
            O5LTKExchanger(NoLogger, pod, setup.certStore, myId, myId.increment()).o5NegotiateLTK()
        }
        assertEquals("Received unexpected P0 payload: 5a", exception.message)
    }

    @Test
    fun aWrongTagOnThePodsSps2EndsThePairing() {
        val setup = newCertStore(0x10000009L)
        val myId = Id.fromLong(setup.certStore.controllerId)
        val pod = newPod(setup, myId.increment()).apply { corruptSps2Tag = true }

        assertFails {
            O5LTKExchanger(NoLogger, pod, setup.certStore, myId, myId.increment()).o5NegotiateLTK()
        }
    }
}
