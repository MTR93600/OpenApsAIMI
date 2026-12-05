package app.aaps.pump.omnipod.o5ctl.comm.message

import app.aaps.pump.omnipod.dashctl.comm.command.BleCommand
import app.aaps.pump.omnipod.dashctl.comm.command.BleCommandRTS
import app.aaps.pump.omnipod.dashctl.comm.io.BleCharacteristicIO
import app.aaps.pump.omnipod.dashctl.comm.io.BleConfirmError
import app.aaps.pump.omnipod.dashctl.comm.io.BleConfirmIncorrectData
import app.aaps.pump.omnipod.dashctl.comm.io.BleConfirmResult
import app.aaps.pump.omnipod.dashctl.comm.io.BleConfirmSuccess
import app.aaps.pump.omnipod.dashctl.comm.io.BleSendResult
import app.aaps.pump.omnipod.dashctl.comm.io.BleSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.io.CmdBleIO
import app.aaps.pump.omnipod.dashctl.comm.io.DataBleIO
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.packet.BlePacketLayout
import app.aaps.pump.omnipod.dashctl.comm.packet.PayloadJoiner
import app.aaps.pump.omnipod.dashctl.comm.packet.PayloadSplitter
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex

/**
 * The two pod characteristics (CMD and DATA) of an Omnipod 5 pod, at the packet level, in front of a
 * pod that works with whole messages ([pod]). With it a real `dashctl` `MessageIO` with the O5 profile
 * talks to a scripted pod, so the O5 framing is tested: no RTS/CTS, 244-byte unpadded packets.
 *
 * The pod side, as the O5 link of milos/o5 and OmnipodKit:
 * - the phone writes the DATA packets of a message; the pod joins them with the O5 layout, gives the
 *   message to [pod], and answers SUCCESS (0x04) on CMD, or FAIL (0x05) when [pod] refuses it;
 * - when the phone reads DATA and nothing is waiting, the pod takes its next message from [pod],
 *   cuts it with the O5 layout and queues its packets;
 * - the phone answers SUCCESS on CMD after a message. There is no RTS and no CTS: [writes] shows
 *   every write, so a test can check that.
 *
 * Nothing blocks: an empty queue is a timeout at once.
 */
class O5PacketPod(private val pod: MessageChannel, private val layout: BlePacketLayout = BlePacketLayout.OMNIPOD_5) {

    private val cmdQueue = ArrayDeque<ByteArray>()
    private val dataQueue = ArrayDeque<ByteArray>()

    /** Every write of the phone, in order, as "CMD <hex>" or "DATA <hex>". */
    val writes = mutableListOf<String>()

    /** The size of every DATA write of the phone. */
    val dataWriteSizes = mutableListOf<Int>()

    /** The size of every DATA packet the pod sent. */
    val podPacketSizes = mutableListOf<Int>()

    /** The timeout of every read of the phone, as "CMD <ms>" or "DATA <ms>". */
    val readTimeouts = mutableListOf<String>()

    private var joiner: PayloadJoiner? = null

    val cmd: CmdBleIO = object : PodCharacteristic("CMD", cmdQueue), CmdBleIO {
        override fun onWrite(payload: ByteArray) {}
        override fun peekCommand(): ByteArray? = cmdQueue.firstOrNull()
        override fun hello(): BleSendResult = BleSendSuccess

        override fun expectCommandType(expected: BleCommand, timeoutMs: Long): BleConfirmResult {
            val packet = receivePacket(timeoutMs) ?: return BleConfirmError("Error reading packet")
            return if (packet.isNotEmpty() && packet[0] == expected.data[0]) BleConfirmSuccess else BleConfirmIncorrectData(packet)
        }
    }

    val data: DataBleIO = object : PodCharacteristic("DATA", dataQueue), DataBleIO {
        override fun onWrite(payload: ByteArray) {
            dataWriteSizes += payload.size
            onPhoneDataPacket(payload)
        }

        override fun beforeRead() {
            if (dataQueue.isNotEmpty()) return
            val reply = pod.receiveMessage() ?: return
            for (packet in PayloadSplitter(reply.asByteArray(), layout).splitInPackets()) {
                val bytes = packet.toByteArray(layout)
                podPacketSizes += bytes.size
                dataQueue.addLast(bytes)
            }
        }
    }

    private fun onPhoneDataPacket(packet: ByteArray) {
        val index = packet[0].toInt() and 0xff
        val current = if (index == 0) PayloadJoiner(packet, layout).also { joiner = it } else joiner!!.also { it.accumulate(packet) }
        val complete =
            if (current.oneExtraPacket) index == current.fullFragments + 1
            else index == current.fullFragments
        if (!complete) return
        joiner = null
        val message = MessagePacket.parse(current.finalize())
        val result = pod.sendMessage(message)
        cmdQueue.addLast(byteArrayOf(if (result == MessageSendSuccess) 0x04 else 0x05))
    }

    private abstract inner class PodCharacteristic(
        private val name: String,
        private val queue: ArrayDeque<ByteArray>
    ) : BleCharacteristicIO {

        protected abstract fun onWrite(payload: ByteArray)
        protected open fun beforeRead() {}

        override fun receivePacket(timeoutMs: Long): ByteArray? {
            readTimeouts += "$name $timeoutMs"
            beforeRead()
            return queue.removeFirstOrNull()
        }

        override fun sendAndConfirmPacket(payload: ByteArray): BleSendResult {
            writes += "$name ${payload.toO5Hex()}"
            onWrite(payload)
            return BleSendSuccess
        }

        override fun flushIncomingQueue(): Boolean {
            var foundRts = false
            while (true) {
                val packet = queue.removeFirstOrNull() ?: break
                if (packet.isNotEmpty() && packet[0] == BleCommandRTS.data[0]) foundRts = true
            }
            return foundRts
        }

        override fun readyToRead(): BleSendResult = BleSendSuccess
    }
}
