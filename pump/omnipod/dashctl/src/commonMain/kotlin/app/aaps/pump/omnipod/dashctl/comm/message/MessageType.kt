package app.aaps.pump.omnipod.dashctl.comm.message

enum class MessageType(val value: Byte) {
    CLEAR(0),
    ENCRYPTED(1),
    SESSION_ESTABLISHMENT(2),
    PAIRING(3),

    /**
     * Encrypted and signed: an Omnipod 5 command that the pod accepts only with a P-256 signature
     * after the AES-CCM tag (see `Session`). Ported from milos/o5 `MessageType.kt`. Dash never
     * sends it.
     */
    ENCRYPTED_SIGNED(4);

    companion object {

        fun byValue(value: Byte): MessageType =
            MessageType.entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException("Unknown MessageType: $value")
    }
}
