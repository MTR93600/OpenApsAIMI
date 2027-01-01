package app.aaps.plugins.source.libre3.gatt

/**
 * What the session says and hears on one Bluetooth link to the sensor. The link is up when the session gets it, and
 * the session never opens or closes it: `Libre3SensorLink` owns the link (`_docs/CGM_DRIVER_ACCEPTANCE.md`, D2).
 *
 * The characteristics are the texts of [Libre3BluetoothUuids]. Each call waits for its result. Only one runs at a time.
 */
interface Libre3LinkIo {

    /** True until the link is lost or closed. A link is never up again after that. */
    val isUp: Boolean

    /** Turns a channel on or off, and waits for the sensor to confirm. */
    suspend fun setNotify(characteristic: String, enabled: Boolean): Boolean

    /**
     * Writes one whole message, cut into pieces by [Libre3BleFraming], each piece with the place it belongs at. For the
     * certificate and the challenge channels only. False when a piece was not written.
     */
    suspend fun write(characteristic: String, payload: ByteArray): Boolean

    /**
     * Writes the bytes as they are, with no place marker in front. The command channel works this way: a command sent
     * with [write] would arrive as `00 00 11` instead of `11`, and the sensor would not understand it.
     */
    suspend fun writeRaw(characteristic: String, payload: ByteArray): Boolean

    /**
     * Waits for one piece as the sensor sent it. The command channel answers in single pieces whose first byte is the
     * answer itself, not a counter.
     *
     * @return the piece, or null when the wait ran out or the link ended.
     */
    suspend fun awaitNotifyRaw(characteristic: String, timeoutMs: Long): ByteArray?

    /**
     * Waits until a channel has given a whole message of [exactly] bytes. The first byte of each piece is a counter,
     * which is dropped. For the certificate and the challenge channels only.
     *
     * @return the message, or null when the wait ran out, a piece was lost, or the link ended.
     */
    suspend fun awaitNotify(characteristic: String, exactly: Int, timeoutMs: Long): ByteArray?

    /**
     * Waits for the next piece from any of the seven data channels. One stream for all of them, because glucose and
     * sensor health messages come mixed and the session must miss neither.
     *
     * @return the channel, as a text of [Libre3BluetoothUuids], and the piece as sent. Null when the wait ran out or
     *   the link ended.
     */
    suspend fun awaitDataPlaneNotify(timeoutMs: Long): Pair<String, ByteArray>?
}
