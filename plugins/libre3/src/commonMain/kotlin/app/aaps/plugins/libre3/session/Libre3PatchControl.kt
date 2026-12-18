package app.aaps.plugins.libre3.session

/**
 * The commands a phone may write to the sensor's control channel.
 *
 * This is the first write this driver makes to `PATCH_CONTROL`, and it is the only one it will
 * ever make. Everything else the driver does is listening. Two rules follow from that:
 *
 * - **Only the range request is built here.** The sensor also understands a shutdown command. It
 *   is not here and must not be added: the one command that can end a sensor has no business in a
 *   driver whose job is to read one. `Libre3DisconnectPolicy.mayWriteSensorCommand` says the same
 *   thing for the moment a link is dropped, and nothing here changes that rule.
 * - **A refused write is harmless.** The sensor answers nothing, the gap stays unfilled, and the
 *   loop keeps running on live readings as it did before.
 *
 * Shape and the published vectors in the test come from reading `RoundWhiteDiscKit`
 * (`DataPlane/PatchControlCommand.swift`, MIT), not from copying it.
 */
object Libre3PatchControl {

    /** Every command is exactly this many plain bytes before it is sealed. */
    const val PLAINTEXT_SIZE = 7

    /** "Send me everything from this life count on". */
    private const val COMMAND_RANGE = 0x01.toByte()

    /**
     * The only value seen in the wild. The field has a name in the Swift kit and no explanation
     * anywhere, so it is pinned rather than offered as a choice.
     */
    private const val SELECTOR = 0x01.toByte()

    /** Which stored stream a request is about. */
    enum class Stream(val wire: Byte) {

        /** One reading every five minutes. This is what fills a gap in glucose history. */
        HISTORIC(0x00),

        /** One record a minute, with raw channels beside the value. Not needed to fill a gap. */
        CLINICAL(0x01),
    }

    /**
     * The plain bytes of "give me [stream] from [lifeCount] on".
     *
     * @throws IllegalArgumentException when [lifeCount] does not fit the sensor's 16 bit counter,
     *   because a wrapped counter would ask for the wrong part of the sensor's life.
     */
    fun rangeRequest(stream: Stream, lifeCount: Int): ByteArray {
        require(lifeCount in 0..0xFFFF) { "a life count of $lifeCount is not one a sensor can hold" }
        return byteArrayOf(
            COMMAND_RANGE,
            stream.wire,
            SELECTOR,
            (lifeCount and 0xFF).toByte(),
            ((lifeCount shr 8) and 0xFF).toByte(),
            0x00,
            0x00,
        )
    }
}
