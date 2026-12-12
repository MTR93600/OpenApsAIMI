package app.aaps.plugins.dexcomg6.radio

import app.aaps.plugins.dexcomg6.G6Characteristic

/**
 * One indication or notification from the transmitter.
 *
 * Auth and control arrive as indications. Backfill frames arrive as notifications.
 */
data class G6Packet(
    val characteristic: G6Characteristic,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (other !is G6Packet) return false
        return characteristic == other.characteristic && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = characteristic.hashCode() xor bytes.contentHashCode()
}

/**
 * The connected G6 radio.
 *
 * [connect] blocks until the CGM service is discovered and the session subscriptions are on:
 * authentication indicate, control indicate, backfill notify. It throws when that does not
 * finish. The driver runs this off the main thread.
 *
 * Bonding is not the same on the two platforms. Android can call `createBond` and can watch
 * the bond state. iOS pairs by itself the first time an encrypted write needs it, and there
 * is no API to read or remove that pairing. [createBond] and [awaitBondComplete] still exist
 * on both, so the driver can follow [app.aaps.plugins.dexcomg6.G6SessionMachine] without a
 * platform branch. On iOS [createBond] means "the next write may sit on the system pairing
 * dialog", and [removeBond] returns false.
 *
 * ⚠️ ASYNC IMPACT: [connect], [write], [awaitPacket] and [awaitBondComplete] block the caller.
 * GATT callbacks arrive on the platform radio thread and must not wait for these methods.
 */
interface G6GattClient {

    fun connect(deviceAddress: String)

    fun disconnect()

    fun isConnected(): Boolean

    /**
     * GATT status of the last drop, when the platform reports one.
     * On Android, 8 is a supervision timeout and 19 means the transmitter closed the link.
     */
    fun lastLinkDownStatus(): Int?

    fun write(characteristic: G6Characteristic, bytes: ByteArray)

    /** The next session packet, or null on timeout or disconnect. */
    fun awaitPacket(timeoutMs: Long): G6Packet?

    fun isBonded(): Boolean

    /** False when the platform could not start pairing. */
    fun createBond(): Boolean

    fun awaitBondComplete(timeoutMs: Long): Boolean

    /**
     * Drops the Android bond. iOS cannot do this. The person removes the pairing in Settings.
     * True when there is nothing left to remove, or when the request was accepted.
     */
    fun removeBond(): Boolean
}
