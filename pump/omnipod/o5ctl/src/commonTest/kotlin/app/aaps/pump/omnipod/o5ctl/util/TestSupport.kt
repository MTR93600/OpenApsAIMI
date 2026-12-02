package app.aaps.pump.omnipod.o5ctl.util

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto

/** A logger that drops everything. */
object NoLogger : AAPSLogger {

    override fun debug(message: String) {}
    override fun debug(enable: Boolean, tag: LTag, message: String) {}
    override fun debug(tag: LTag, message: String) {}
    override fun debug(tag: LTag, accessor: () -> String) {}
    override fun debug(tag: LTag, format: String, vararg arguments: Any?) {}
    override fun warn(tag: LTag, message: String) {}
    override fun warn(tag: LTag, format: String, vararg arguments: Any?) {}
    override fun info(tag: LTag, message: String) {}
    override fun info(tag: LTag, format: String, vararg arguments: Any?) {}
    override fun error(tag: LTag, message: String) {}
    override fun error(tag: LTag, message: String, throwable: Throwable) {}
    override fun error(tag: LTag, format: String, vararg arguments: Any?) {}
    override fun error(message: String) {}
    override fun error(message: String, throwable: Throwable) {}
    override fun error(format: String, vararg arguments: Any?) {}
    override fun debug(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) {}
    override fun info(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) {}
    override fun warn(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) {}
    override fun error(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) {}
}

/** Bytes of a hex text with no separator. */
fun String.hexBytes(): ByteArray = ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }

/** Always the same random bytes, cut or repeated to the asked length. */
class FixedRandomBytes(private val bytes: ByteArray) : SecureRandomBytes {

    override fun nextBytes(length: Int): ByteArray = ByteArray(length) { bytes[it % bytes.size] }
}

/**
 * A [P256Crypto] whose [generatePrivateKey] gives [privateKey] (or a fixed [publicKeyOverride] for
 * any private key), for known-answer tests. Everything else goes to [delegate].
 */
class FixedKeyP256(
    private val delegate: P256Crypto,
    private val privateKey: ByteArray,
    private val publicKeyOverride: ByteArray? = null
) : P256Crypto by delegate {

    override fun generatePrivateKey(): ByteArray = privateKey.copyOf()

    override fun publicFromPrivate(privateKey: ByteArray): ByteArray =
        publicKeyOverride ?: delegate.publicFromPrivate(privateKey)
}

/** A logger that keeps the warnings and drops everything else. */
class WarningRecorder : AAPSLogger by NoLogger {

    val warnings = mutableListOf<String>()

    override fun warn(tag: LTag, message: String) {
        warnings += message
    }
}
