package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex

/**
 * Reads the key/value payload of the Omnipod 5 pairing messages: each key, then a 2-byte big endian
 * length, then the value.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../comm/message/StringLengthPrefixEncoding.kt`
 * (`parseKeys`). Upstream O5 changed the length there to `(b0 shl 8) or b1`. `dashctl`
 * `StringLengthPrefixEncoding.parseKeys` still reads `(b0 shl 1) or b1`, as Android Dash does today,
 * and that misreads any value of 256 bytes or more. The pod's SPS2.1 and SPS2 answers carry its
 * certificate and are often that long. So O5 uses this copy, and Dash keeps its own parser until
 * the owner decides whether Dash takes the change too.
 *
 * The rest is upstream as is, also the check before reading a value (`size >= length`, not
 * `size >= 2 + length`): a payload that is too short ends in an `IndexOutOfBoundsException` from
 * `copyOfRange`, not a [MessageIOException]. Only change: `toHex()` from `:core:utils` is
 * [toO5Hex], same text.
 */
internal object O5StringLengthPrefixEncoding {

    private const val LENGTH_BYTES = 2

    fun parseKeys(keys: Array<String>, payload: ByteArray): Array<ByteArray> {
        val ret = Array(keys.size) { ByteArray(0) }
        var remaining = payload
        for ((index, key) in keys.withIndex()) {
            remaining.assertSizeAtLeast(key.length)
            when {
                remaining.copyOfRange(0, key.length).decodeToString() != key ->
                    throw MessageIOException("Key not found: $key in ${payload.toO5Hex()}")
                // last key can be empty, no length
                index == keys.size - 1 && remaining.size == key.length       ->
                    return ret
            }
            remaining.assertSizeAtLeast(key.length + LENGTH_BYTES)

            remaining = remaining.copyOfRange(key.length, remaining.size)
            val length = ((remaining[0].toInt() and 0xff) shl 8) or (remaining[1].toInt() and 0xff)
            remaining.assertSizeAtLeast(length)
            ret[index] = remaining.copyOfRange(LENGTH_BYTES, LENGTH_BYTES + length)
            remaining = remaining.copyOfRange(LENGTH_BYTES + length, remaining.size)
        }
        return ret
    }

    private fun ByteArray.assertSizeAtLeast(size: Int) {
        if (this.size < size) {
            throw MessageIOException("Payload too short: ${this.toO5Hex()}")
        }
    }
}
