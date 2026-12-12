package app.aaps.plugins.dexcomg6.parse

/** Little-endian fields of a G6 packet. Every multi-byte field is little endian. */

internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xff

internal fun ByteArray.u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

internal fun ByteArray.u32le(at: Int): Long =
    (u8(at).toLong()) or
        (u8(at + 1).toLong() shl 8) or
        (u8(at + 2).toLong() shl 16) or
        (u8(at + 3).toLong() shl 24)

internal fun ByteArray.fits(at: Int, size: Int): Boolean = at >= 0 && at + size <= this.size

internal fun MutableList<Byte>.addU8(value: Int) {
    add((value and 0xff).toByte())
}

internal fun MutableList<Byte>.addS16le(value: Int) {
    add((value and 0xff).toByte())
    add(((value shr 8) and 0xff).toByte())
}

internal fun MutableList<Byte>.addU32le(value: Long) {
    add((value and 0xff).toByte())
    add(((value shr 8) and 0xff).toByte())
    add(((value shr 16) and 0xff).toByte())
    add(((value shr 24) and 0xff).toByte())
}

internal fun packet(block: MutableList<Byte>.() -> Unit): ByteArray {
    val list = ArrayList<Byte>()
    list.block()
    return list.toByteArray()
}
