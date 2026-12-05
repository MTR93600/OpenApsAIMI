package app.aaps.pump.omnipod.o5ctl.comm.message

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessageIO
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendResult
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The `dashctl` `MessageIO` with [PodProfile.OMNIPOD_5] (milos/o5 `MessageIO`): no RTS/CTS in either
 * direction, 244-byte packets without padding, and 5 s waits for a DATA packet and for the SUCCESS
 * after a sent message. The pod is an [O5PacketPod] in front of a pod that keeps whole messages.
 */
class O5MessageIoTest {

    /** Keeps what it gets, answers with [replies]. */
    private class EchoPod : MessageChannel {

        val got = mutableListOf<MessagePacket>()
        val replies = ArrayDeque<MessagePacket>()
        override fun sendMessage(msg: MessagePacket): MessageSendResult = MessageSendSuccess.also { got += msg }
        override fun receiveMessage(readRTS: Boolean): MessagePacket? = replies.removeFirstOrNull()
    }

    private fun message(payloadSize: Int, type: MessageType = MessageType.PAIRING) = MessagePacket(
        type = type,
        source = Id.fromLong(0x11223344L),
        destination = Id.fromLong(0xFFFFFFFEL),
        payload = ByteArray(payloadSize) { (it * 7 + 1).toByte() },
        sequenceNumber = 3
    )

    @Test
    fun aShortMessageIsOneUnpaddedPacketWithoutRtsAndWaitsFiveSecondsForSuccess() {
        val pod = EchoPod()
        val link = O5PacketPod(pod)
        val msg = message(28) // 16 + 28 = 44 bytes, the size of a pairing message

        val result = MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5).sendMessage(msg)

        assertEquals(MessageSendSuccess, result)
        assertEquals(listOf(51), link.dataWriteSizes) // 7 header bytes + 44, not 244
        assertTrue(link.writes.none { it.startsWith("CMD") }, "no RTS: ${link.writes}")
        assertEquals("CMD 5000", link.readTimeouts.last())
        assertEquals(msg.asByteArray().toO5Hex(), pod.got.single().asByteArray().toO5Hex())
    }

    @Test
    fun aLongMessageIsCutIntoO5PacketsOfAtMost244Bytes() {
        val pod = EchoPod()
        val link = O5PacketPod(pod)
        val msg = message(642 - 16)

        val result = MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5).sendMessage(msg)

        assertEquals(MessageSendSuccess, result)
        assertEquals(3, link.dataWriteSizes.size)
        assertTrue(link.dataWriteSizes.all { it <= 244 }, "${link.dataWriteSizes}")
        assertTrue(link.dataWriteSizes.last() < 244)
        assertEquals(msg.asByteArray().toO5Hex(), pod.got.single().asByteArray().toO5Hex())
    }

    @Test
    fun aLongAnswerIsReadWithoutCtsAndAnsweredWithSuccessOnly() {
        val pod = EchoPod()
        val reply = message(700)
        pod.replies.addLast(reply)
        val link = O5PacketPod(pod)

        val received = MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5).receiveMessage()

        assertContentEquals(reply.asByteArray(), assertNotNull(received).asByteArray())
        assertEquals(listOf("CMD 04"), link.writes) // no CTS, only the final SUCCESS
        assertTrue(link.readTimeouts.filter { it.startsWith("DATA") }.all { it == "DATA 5000" }, "${link.readTimeouts}")
        assertTrue(link.readTimeouts.none { it.startsWith("CMD") }, "no RTS wait: ${link.readTimeouts}")
        assertTrue(link.podPacketSizes.size > 1)
    }

    @Test
    fun anEncryptedAnswerKeepsItsTagWithTheO5Layout() {
        val pod = EchoPod()
        val reply = message(300, MessageType.ENCRYPTED).copy(eqos = 0) // eqos 0: Q4, the type comes from flag byte 2
        pod.replies.addLast(reply)
        val link = O5PacketPod(pod)

        val received = assertNotNull(MessageIO(NoLogger, link.cmd, link.data, PodProfile.OMNIPOD_5).receiveMessage())

        assertEquals(MessageType.ENCRYPTED, received.type)
        assertContentEquals(reply.payload, received.payload)
    }
}
