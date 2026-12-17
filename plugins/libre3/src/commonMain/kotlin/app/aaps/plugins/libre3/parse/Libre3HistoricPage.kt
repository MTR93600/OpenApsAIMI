package app.aaps.plugins.libre3.parse

import app.aaps.plugins.libre3.Libre3GlucoseSample

/**
 * One page of the readings a Libre 3 keeps for itself, as it arrives on the historic channel.
 *
 * A sensor stores a reading every five minutes and hands them back on request, which is how a gap
 * left by a lost link can be filled. The plaintext is exactly 14 bytes: seven little-endian 16 bit
 * words, the first being the life count of the first sample and the other six being the readings.
 * There are no flags, no trend and no checksum in a page; the four byte AES-CCM tag that carried
 * it is the only integrity check there is.
 *
 * Shape and the published vectors below come from reading `RoundWhiteDiscKit`
 * (`DataPlane/HistoricalReadingPage.swift`, MIT), not from copying it.
 */
object Libre3HistoricPage {

    /** A page is this many bytes once decrypted. Anything else is not a page. */
    const val PLAINTEXT_SIZE = 14

    /** Readings per page. */
    const val SAMPLES_PER_PAGE = 6

    /** Minutes of sensor life between two stored readings. */
    const val SAMPLE_SPACING = 5

    /**
     * What one stored word says.
     *
     * The sensor uses the whole 16 bit range to mean more than a number, and the bands below are
     * not glucose. A value under the low band is reported by the sensor as "under 39", not as a
     * measurement of 39, so turning it into 39 would invent a reading. Only [Valid] carries a
     * number this driver is willing to call glucose.
     */
    sealed interface Reading {

        /** A real measurement, 39 to 501 mg/dL. */
        data class Valid(val mgdl: Int) : Reading

        /** The sensor says "below the display range". Not a measurement. */
        data object BelowRange : Reading

        /** The sensor says "above the display range". Not a measurement. */
        data object AboveRange : Reading

        /** No reading at this minute. */
        data object Unavailable : Reading
    }

    /** The lowest and highest numbers the sensor reports as a real measurement. */
    const val MIN_VALID_MGDL = 39
    const val MAX_VALID_MGDL = 501

    /** Reads one stored word. */
    fun reading(word: Int): Reading = when {
        word in MIN_VALID_MGDL..MAX_VALID_MGDL -> Reading.Valid(word)
        word in 1 until MIN_VALID_MGDL         -> Reading.BelowRange
        word in (MAX_VALID_MGDL + 1)..999      -> Reading.AboveRange
        else                                   -> Reading.Unavailable
    }

    /**
     * The samples of one page, or an empty list when [plaintext] is not a page.
     *
     * Only readings that are real measurements come back. A band marker is dropped rather than
     * turned into the number at the edge of the band: the loop must never dose on an invented one.
     *
     * @param plaintext the 14 decrypted bytes
     * @param activatedAtMs when this sensor was started, which is what turns a life count into a time
     * @param warmupMinutes readings before this minute of sensor life are dropped; a sensor that is
     *   still warming up reports numbers that are not yet glucose, and a stored page carries no
     *   flag to say so
     */
    fun samples(plaintext: ByteArray, activatedAtMs: Long, warmupMinutes: Int): List<Libre3GlucoseSample> {
        if (plaintext.size != PLAINTEXT_SIZE) return emptyList()
        val startLifeCount = word(plaintext, 0)
        // A page whose first life count is zero is not a page this sensor stored: the first stored
        // reading comes long after the start, and zero is what an empty buffer looks like.
        if (startLifeCount <= 0) return emptyList()
        val out = mutableListOf<Libre3GlucoseSample>()
        for (index in 0 until SAMPLES_PER_PAGE) {
            val value = reading(word(plaintext, 2 + index * 2))
            if (value !is Reading.Valid) continue
            val lifeCount = startLifeCount + index * SAMPLE_SPACING
            if (lifeCount < warmupMinutes) continue
            out += Libre3GlucoseSample(
                mgdl = value.mgdl.toDouble(),
                timestampMs = activatedAtMs + lifeCount * 60_000L,
                lifeCount = lifeCount,
            )
        }
        return out
    }

    /** The life count of the first sample of a page, or -1 when [plaintext] is not a page. */
    fun startLifeCount(plaintext: ByteArray): Int =
        if (plaintext.size != PLAINTEXT_SIZE) -1 else word(plaintext, 0)

    private fun word(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
