// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.arc4random_buf

/**
 * `arc4random_buf`: the secure random source of Apple. It never fails and needs no seed (the same
 * choice as `keksRandomBytes` in `:plugins:libkeks`).
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformSecureSeed(): Long? {
    val bytes = ByteArray(Long.SIZE_BYTES)
    bytes.usePinned { pinned -> arc4random_buf(pinned.addressOf(0), bytes.size.toULong()) }
    var value = 0L
    for (b in bytes) value = (value shl 8) or (b.toLong() and 0xFF)
    return value
}
