package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.hexToBytes
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.random.Random

/**
 * PKI registration material for one Omnipod 5 controller identity: a secondary P-256 signing key
 * pair plus the certificate chain issued for it, all keyed by controllerId.
 *
 * Only a data holder and an in-memory registry. This open-source project ships no real registration
 * material, and neither do its tests: they make their keys at run time. Real data is added at run
 * time with [installPacked] or [fromJsonMap] then [install] ([O5RegistrationSource.IMPORTED]), or by
 * [install] from other code ([O5RegistrationSource.DOWNLOADED]).
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../comm/pair/O5RegistrationData.kt` (itself from
 * OmnipodKit's O5RegistrationData.swift, loopandlearn/OmnipodKit). Differences required by common
 * code:
 * - no `ServiceLoader` and no `Installer` interface: Kotlin/Native has no `ServiceLoader`, and
 *   nothing in this repository provides an installer. [O5RegistrationSource.BUILT_IN] stays, because
 *   it is stored with a credential. Built-in credentials would be an owner decision, not a port
 *   detail;
 * - an [AapsLock] around two plain maps instead of two `ConcurrentHashMap`s;
 * - `kotlin.random.Random` instead of `java.util.Random` for [getRandom];
 * - [JavaBase64] instead of `java.util.Base64`, with the same rules for what is taken and refused.
 */
data class O5RegistrationData(
    /** The 32-bit controller id this registration applies to (kept as Long to avoid
     *  unsigned-overflow pitfalls; valid values fit in the low 32 bits). */
    val controllerId: Long,
    val privateKeyHex: String,
    val publicKeyHex: String,
    val intermediateCABase64: String,
    val tlsCertificateBase64: String
) {

    val privateKey: ByteArray get() = hexToBytes(privateKeyHex)
    val publicKey: ByteArray get() = hexToBytes(publicKeyHex)

    val intermediateCA: ByteArray? get() = decodeBase64OrNull(intermediateCABase64)
    val tlsCertificate: ByteArray? get() = decodeBase64OrNull(tlsCertificateBase64)

    /** The controllerId as its 4-byte big-endian representation. */
    val controllerIdData: ByteArray
        get() {
            val id = controllerId and 0xFFFFFFFFL
            return byteArrayOf(
                ((id shr 24) and 0xFF).toByte(),
                ((id shr 16) and 0xFF).toByte(),
                ((id shr 8) and 0xFF).toByte(),
                (id and 0xFF).toByte()
            )
        }

    /**
     * The shape matches OmnipodKit's "o5keypair" file format, so persisted entries and imported
     * files and strings share one representation.
     */
    fun toJsonMap(): Map<String, String> = mapOf(
        "controllerId" to controllerId.toString(),
        "privateKey" to privateKeyHex,
        "publicKey" to publicKeyHex,
        "intermediateCA" to intermediateCABase64,
        "tlsCertificate" to tlsCertificateBase64
    )

    /** Where a given registration entry originally came from, for diagnostics and display. */
    enum class O5RegistrationSource { BUILT_IN, IMPORTED, DOWNLOADED }

    companion object {

        private val lock = AapsLock()
        private val registry = LinkedHashMap<Long, O5RegistrationData>()
        private val sources = LinkedHashMap<Long, O5RegistrationSource>()

        fun install(value: O5RegistrationData, source: O5RegistrationSource) {
            lock.withLock {
                registry[value.controllerId] = value
                sources[value.controllerId] = source
            }
        }

        fun markSource(controllerId: Long, source: O5RegistrationSource) {
            lock.withLock { sources[controllerId] = source }
        }

        fun source(forControllerId: Long): O5RegistrationSource? =
            lock.withLock { sources[forControllerId] }

        fun get(controllerId: Long): O5RegistrationData? =
            lock.withLock { registry[controllerId] }

        fun getRandom(): O5RegistrationData? {
            val values = allValues
            return if (values.isEmpty()) null else values[Random.nextInt(values.size)]
        }

        val allValues: List<O5RegistrationData>
            get() = lock.withLock { registry.values.toList() }

        val isEmpty: Boolean
            get() = lock.withLock { registry.isEmpty() }

        fun contains(controllerId: Long): Boolean = get(controllerId) != null

        fun remove(controllerId: Long) {
            lock.withLock {
                registry.remove(controllerId)
                sources.remove(controllerId)
            }
        }

        /** Randomly picks an available O5 controllerId, or 0 if none is available. */
        val pickControllerId: Long
            get() = getRandom()?.controllerId ?: 0L

        /**
         * Parses a compact credential string: `"controllerId|privB64|pubB64|icaB64|tlsB64"`
         * (OmnipodKit's own `install(packed:)` format, so a credential exported from one can be
         * pasted into the other), turns the base64 private and public keys into hex, and installs
         * it with source [O5RegistrationSource.IMPORTED].
         *
         * Returns true if the string parsed and was installed, false if it was malformed (wrong
         * field count, controllerId not a number, keys not base64). Never throws: it checks
         * arbitrary user input. The two certificates are kept as given, not checked, as upstream.
         */
        fun installPacked(packed: String): Boolean {
            val parts = packed.trim().split("|")
            if (parts.size != 5) return false
            val controllerId = parts[0].toLongOrNull() ?: return false

            val privateKeyHex = base64ToHexOrNull(parts[1]) ?: return false
            val publicKeyHex = base64ToHexOrNull(parts[2]) ?: return false

            install(
                O5RegistrationData(
                    controllerId = controllerId,
                    privateKeyHex = privateKeyHex,
                    publicKeyHex = publicKeyHex,
                    intermediateCABase64 = parts[3],
                    tlsCertificateBase64 = parts[4]
                ),
                source = O5RegistrationSource.IMPORTED
            )
            return true
        }

        /** The packed string form of [data], the inverse of [installPacked], for export or backup. */
        fun toPacked(data: O5RegistrationData): String {
            val privB64 = JavaBase64.encode(data.privateKey)
            val pubB64 = JavaBase64.encode(data.publicKey)
            return "${data.controllerId}|$privB64|$pubB64|${data.intermediateCABase64}|${data.tlsCertificateBase64}"
        }

        /**
         * Parses an "o5keypair" map (as [O5RegistrationData.toJsonMap] makes it, or read from a JSON
         * file) into an [O5RegistrationData]. Returns null if a field is missing or the controllerId
         * is not a number. Only parses; the caller decides whether to [install] the result.
         */
        fun fromJsonMap(json: Map<String, String?>): O5RegistrationData? {
            val controllerId = json["controllerId"]?.toLongOrNull() ?: return null
            val privateKeyHex = json["privateKey"] ?: return null
            val publicKeyHex = json["publicKey"] ?: return null
            val intermediateCABase64 = json["intermediateCA"] ?: return null
            val tlsCertificateBase64 = json["tlsCertificate"] ?: return null
            return O5RegistrationData(
                controllerId = controllerId,
                privateKeyHex = privateKeyHex,
                publicKeyHex = publicKeyHex,
                intermediateCABase64 = intermediateCABase64,
                tlsCertificateBase64 = tlsCertificateBase64
            )
        }

        private fun base64ToHexOrNull(base64: String): String? =
            try {
                JavaBase64.decode(base64).toO5Hex()
            } catch (_: IllegalArgumentException) {
                null
            }

        private fun decodeBase64OrNull(value: String): ByteArray? =
            try {
                JavaBase64.decode(value)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}
