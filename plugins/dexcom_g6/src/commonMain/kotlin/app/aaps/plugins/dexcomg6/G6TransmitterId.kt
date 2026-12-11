package app.aaps.plugins.dexcomg6

import app.aaps.core.objects.crypto.AesEcbBlock

/** Which G6-family radio this id belongs to. Dexcom ONE uses the same packets as G6. */
enum class G6TransmitterModel {
    G6,
    ONE,
}

/**
 * The display slot in the last byte of the authentication request.
 *
 * A transmitter keeps one link per slot, so a phone and a receiver can both read it.
 * Anubis firmware adds a third slot. Stock firmware rejects that third byte.
 */
enum class G6TransmitterSlot(val raw: Int) {
    RECEIVER_OR_PUMP(0x01),
    PHONE_APP(0x02),
    ANUBIS_EXTRA(0x03),
    ;

    /** The slot to send. An Anubis-only slot on a stock transmitter becomes [PHONE_APP]. */
    fun resolved(isAnubis: Boolean): G6TransmitterSlot =
        if (this in available(isAnubis)) this else PHONE_APP

    companion object {
        val DEFAULT: G6TransmitterSlot = PHONE_APP

        fun available(isAnubis: Boolean): List<G6TransmitterSlot> =
            if (isAnubis) listOf(PHONE_APP, RECEIVER_OR_PUMP, ANUBIS_EXTRA)
            else listOf(PHONE_APP, RECEIVER_OR_PUMP)

        /**
         * A second device reading beside [slot], such as a watch.
         * Anubis uses the extra slot when [slot] is already the phone.
         */
        fun secondary(alongside: G6TransmitterSlot, isAnubis: Boolean): G6TransmitterSlot {
            val open = available(isAnubis)
            return listOf(ANUBIS_EXTRA, RECEIVER_OR_PUMP, PHONE_APP).first { it != alongside && it in open }
        }
    }
}

/**
 * A 6-character transmitter id, the AES key derived from it, and the model.
 *
 * The key is the ASCII of `00` + id + `00` + id, 16 bytes.
 * The auth hash is AES-128 ECB of the 8-byte token repeated twice, then the first 8 ciphertext bytes.
 */
class G6TransmitterId(val id: String) {

    val model: G6TransmitterModel = when (id.firstOrNull()) {
        '5', 'c', 'C' -> G6TransmitterModel.ONE
        else -> G6TransmitterModel.G6
    }

    /** 16-byte AES key, or null when [id] is not 6 characters. */
    fun cryptKey(): ByteArray? {
        if (id.length != 6) return null
        return "00${id}00$id".encodeToByteArray()
    }

    /**
     * First 8 bytes of AES-128 ECB over [token] repeated twice.
     * Null when [token] is not 8 bytes or the id cannot make a key.
     */
    fun computeHash(token: ByteArray, aes: AesEcbBlock): ByteArray? {
        if (token.size != 8) return null
        val key = cryptKey() ?: return null
        val block = token + token
        return aes.encryptBlock(key, block).copyOf(8)
    }

    /** Last two characters, the suffix the transmitter puts in its advertised name. */
    fun advertisedSuffix(): String = id.takeLast(2).uppercase()

    /**
     * True when [name] ends with [advertisedSuffix].
     * A missing name is accepted: the scan is already filtered to [G6Uuids.ADVERTISEMENT],
     * and the auth handshake is what rejects the wrong transmitter.
     */
    fun matchesAdvertisedName(name: String?): Boolean {
        if (name == null) return true
        return name.takeLast(2).uppercase() == advertisedSuffix()
    }
}
