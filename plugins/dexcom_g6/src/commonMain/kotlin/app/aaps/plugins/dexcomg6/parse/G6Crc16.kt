package app.aaps.plugins.dexcomg6.parse

/**
 * CRC-16 CCITT / XMODEM.
 *
 * Polynomial 0x1021, initial value 0, no reflected bytes. The value is stored
 * little endian, as the low byte and then the high byte.
 */
object G6Crc16 {

    /** The CRC of [bytes] from 0 until [end]. */
    fun value(bytes: ByteArray, end: Int = bytes.size): Int {
        var crc = 0
        for (i in 0 until end) {
            crc = crc xor ((bytes[i].toInt() and 0xff) shl 8)
            crc = crc and 0xffff
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xffff
            }
        }
        return crc
    }

    /** [bytes] with the CRC of those bytes at the end. */
    fun append(bytes: ByteArray): ByteArray {
        val crc = value(bytes)
        return bytes + byteArrayOf((crc and 0xff).toByte(), ((crc shr 8) and 0xff).toByte())
    }

    /** True when the last two bytes are the CRC of the bytes in front of them. */
    fun check(packet: ByteArray): Boolean {
        if (packet.size < 3) return false
        val crc = value(packet, packet.size - 2)
        val stored = (packet[packet.size - 2].toInt() and 0xff) or
            ((packet[packet.size - 1].toInt() and 0xff) shl 8)
        return crc == stored
    }
}
