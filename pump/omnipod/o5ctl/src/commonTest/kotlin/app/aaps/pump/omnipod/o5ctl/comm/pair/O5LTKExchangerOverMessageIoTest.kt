package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.message.MessageIO
import app.aaps.pump.omnipod.o5ctl.comm.message.O5PacketPod
import app.aaps.pump.omnipod.o5ctl.crypto.platformAesCcmCipher
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole O5 pairing ([O5LTKExchanger]) over the real `dashctl` `MessageIO` with the O5 profile,
 * not only over a `MessageChannel`: every message is cut into O5 packets by the phone, joined by the
 * pod ([O5PacketPod]), and the pod answers come back as packets. With real-size certificates the
 * SPS2.1 and SPS2 messages take several packets in both directions.
 *
 * This shows that the step 2 framing and the step 1 pairing work together. It does not show that the
 * bytes match a real pod; nothing can, without hardware.
 */
class O5LTKExchangerOverMessageIoTest {

    private val p256 = platformP256Crypto()
    private val usedControllerIds = mutableListOf<Long>()

    @AfterTest
    fun tearDownRegistrations() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    @Test
    fun theFullHandshakeRunsOverO5PacketsAndBothSidesDeriveTheSameLtk() {
        val controllerId = 0x2000000AL
        usedControllerIds.add(controllerId)
        val padding = 400
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        val intermediateCa = byteArrayOf(1, 2, 3, 4) + ByteArray(padding) { it.toByte() }
        val tlsCertificate = TestDer.seq(TestDer.spki(publicKey), TestDer.tlv(0x04, ByteArray(padding)))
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
        val certStore = O5CertificateStore(NoLogger, p256, controllerId)
        val myId = Id.fromLong(certStore.controllerId)
        val podId = myId.increment()
        val pod = FakeO5PairingPod(
            p256 = p256,
            aesCcm = platformAesCcmCipher(),
            podId = podId,
            controllerPublicKey = certStore.signingPublicKeyRaw,
            expectedIntermediateCa = intermediateCa,
            expectedTlsCertificate = tlsCertificate,
            podCertificatePadding = padding
        )
        val link = O5PacketPod(pod)
        val messageIO = MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5)

        val result = O5LTKExchanger(NoLogger, messageIO, certStore, myId, podId).o5NegotiateLTK()

        assertEquals(emptyList(), pod.problems)
        assertContentEquals(pod.podLtk, result.ltk)
        assertEquals(6.toByte(), result.msgSeq)
        // O5 framing: no RTS (00) and no CTS (01) on CMD, the phone only answers SUCCESS (04).
        assertTrue(link.writes.filter { it.startsWith("CMD") }.all { it == "CMD 04" }, "${link.writes}")
        // Packets of at most 244 bytes, and some messages needed more than one, both ways.
        assertTrue(link.dataWriteSizes.all { it <= 244 }, "${link.dataWriteSizes}")
        assertTrue(link.podPacketSizes.all { it <= 244 }, "${link.podPacketSizes}")
        assertTrue(link.dataWriteSizes.size > 6, "${link.dataWriteSizes}")
        assertTrue(link.podPacketSizes.size > 5, "${link.podPacketSizes}")
    }
}
