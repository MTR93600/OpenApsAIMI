package app.aaps.pump.omnipod.dashctl.comm.message

/**
 * Sends and receives whole messages to and from a pod. [MessageIO] is the BLE implementation.
 *
 * Upstream (milos/o5) the O5 pairing takes `MessageIO` itself, and its tests mock it. Mockito does
 * not exist in common code, so the O5 pairing (`O5LTKExchanger` in `:pump:omnipod:o5ctl`) takes this
 * interface, and its common tests drive it with a scripted pod. [MessageIO] behaves the same as
 * before: it only declares that it implements this interface.
 */
interface MessageChannel {

    /** Sends one message and waits for the pod to confirm it. */
    fun sendMessage(msg: MessagePacket): MessageSendResult

    /**
     * Reads one message. Returns null when nothing could be read.
     * [readRTS] false means the RTS of the pod was already read (see [MessageIO.sendMessage]).
     */
    fun receiveMessage(readRTS: Boolean = true): MessagePacket?
}
