package app.aaps.pump.omnipod.o5ctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendResult
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.dashctl.comm.session.Session
import app.aaps.pump.omnipod.dashctl.comm.session.SessionKeys
import app.aaps.pump.omnipod.dashctl.crypto.DashNonce
import app.aaps.pump.omnipod.dashctl.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.dashctl.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.o5ctl.crypto.platformAesCcmCipher
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of the milos/o5 `SessionSigningTest`: the `dashctl` [Session] with a real [O5CertificateStore]
 * as its signer. The key is made at run time; no real credential is used. The signature must verify
 * with the registered public key, so this is more than "some bytes were added".
 *
 * Added here: the pod side rebuilds the signed bytes from the wire bytes alone (parse, then the
 * header of the parsed message), and gets the same bytes and a signature that verifies.
 */
class O5SessionSigningTest {

    private val p256 = platformP256Crypto()
    private val usedControllerIds = mutableListOf<Long>()

    @AfterTest
    fun tearDown() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    private fun installValidRegistration(controllerId: Long) {
        usedControllerIds.add(controllerId)
        val privateKey = p256.generatePrivateKey()
        O5RegistrationData.install(
            O5RegistrationData(
                controllerId = controllerId,
                privateKeyHex = privateKey.toO5Hex(),
                publicKeyHex = p256.publicFromPrivate(privateKey).toO5Hex(),
                intermediateCABase64 = "",
                tlsCertificateBase64 = ""
            ),
            source = O5RegistrationData.O5RegistrationSource.DOWNLOADED,
        )
    }

    private class RecordingChannel : MessageChannel {

        val sent = mutableListOf<MessagePacket>()
        override fun sendMessage(msg: MessagePacket): MessageSendResult = MessageSendSuccess.also { sent += msg }
        override fun receiveMessage(readRTS: Boolean): MessagePacket? = null
    }

    private fun session(channel: MessageChannel, signer: O5CertificateStore?): Session {
        val keys = SessionKeys(ck = ByteArray(16), nonce = DashNonce(ByteArray(8), 0), msgSequenceNumber = 1)
        val enDecrypt = EnDecrypt(NoLogger, keys.nonce, keys.ck, platformAesCcmCipher())
        return Session(NoLogger, channel, Ids.forController(Id.fromInt(1), Id.fromInt(2)), keys, enDecrypt, signer)
    }

    private fun deactivate() = DeactivateCommand.Builder().setUniqueId(1).setSequenceNumber(1).setNonce(0).build()

    @Test
    fun deactivateIsSentSignedWithASignatureThatVerifies() {
        val controllerId = 0x11112222L
        installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val channel = RecordingChannel()

        session(channel, store).sendCommand(deactivate())

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED_SIGNED, sent.type)
        val signature = assertNotNull(sent.signatureData)
        assertEquals(64, signature.size)
        val aad = sent.asByteArray(forEncryption = false).copyOfRange(0, 16)
        assertTrue(O5CertificateStore.verifySignature(signature, aad + sent.payload, store.signingPublicKeyRaw))
    }

    @Test
    fun thePodRebuildsTheSignedBytesFromTheWireAndTheSignatureVerifies() {
        val controllerId = 0x55556666L
        installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val channel = RecordingChannel()
        session(channel, store).sendCommand(deactivate())
        val wire = channel.sent.single().asByteArray()

        val parsed = MessagePacket.parse(wire)
        val signatureOnWire = wire.copyOfRange(wire.size - 64, wire.size)
        val podAad = parsed.asByteArray(forEncryption = false).copyOfRange(0, 16)

        assertEquals(MessageType.ENCRYPTED_SIGNED, parsed.type)
        assertContentEquals(wire.copyOfRange(0, 16), podAad)
        assertEquals(wire.size - 16 - 64, parsed.payload.size)
        assertTrue(O5CertificateStore.verifySignature(signatureOnWire, podAad + parsed.payload, store.signingPublicKeyRaw))
    }

    @Test
    fun aCommandOutsideTheSignedListIsSentPlainEncryptedEvenWithASigner() {
        val controllerId = 0x33334444L
        installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val channel = RecordingChannel()
        val command = GetStatusCommand.Builder()
            .setUniqueId(1).setSequenceNumber(1)
            .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
            .build()

        session(channel, store).sendCommand(command)

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED, sent.type)
        assertNull(sent.signatureData)
    }

    @Test
    fun deactivateIsNeverSignedWithoutASignerAsOnDash() {
        val channel = RecordingChannel()

        session(channel, signer = null).sendCommand(deactivate())

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED, sent.type)
        assertNull(sent.signatureData)
    }
}
