package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.parse.G6Messages

/**
 * Backfill frames on the backfill characteristic.
 *
 * Byte 0 is the frame index, starting at 1. Byte 1 is an identifier.
 * The CRC is of the frames with those two bytes still on them.
 * Glucose starts four bytes after the two-byte headers have been removed.
 *
 * Built the way G6SensorKit builds it: frame 1 starts a new buffer and gives the identifier, and
 * each later frame must have the next index and the same identifier. Frames can arrive before the
 * backfill answer on the control characteristic, so the identifier is taken from frame 1, not
 * from that answer. A frame out of order is dropped, so the buffer is always a prefix of the
 * stream with no holes.
 */
class G6BackfillAssembler {

    private val frames = ArrayList<ByteArray>()

    /** The identifier of frame 1, or null before frame 1. */
    var identifier: Int? = null
        private set

    fun append(frame: ByteArray) {
        if (frame.size <= 2) return
        val index = frame[0].toInt() and 0xff
        val id = frame[1].toInt() and 0xff
        if (index == 1) {
            frames.clear()
            identifier = id
            frames.add(frame.copyOf())
            return
        }
        if (index != frames.size + 1 || id != identifier) return
        frames.add(frame.copyOf())
    }

    val frameCount: Int get() = frames.size

    val byteCount: Int get() = frames.sumOf { it.size }

    fun crc(): Int {
        val joined = ByteArray(byteCount)
        var at = 0
        for (frame in frames) {
            frame.copyInto(joined, at)
            at += frame.size
        }
        return G6Crc16.value(joined)
    }

    fun glucose(): List<G6GlucosePoint> {
        val headers = frames.sumOf { (it.size - 2).coerceAtLeast(0) }
        val joined = ByteArray(headers)
        var at = 0
        for (frame in frames) {
            frame.copyInto(joined, at, 2)
            at += frame.size - 2
        }
        if (joined.size < 4) return emptyList()
        val points = ArrayList<G6GlucosePoint>()
        var offset = 4
        while (offset + 8 <= joined.size) {
            val point = G6Messages.parseGlucosePoint(joined, offset)
            if (point != null) points.add(point)
            offset += 8
        }
        return points
    }
}

/** What happened to the backfill of one connection. The driver moves its stored cursor from this. */
enum class G6BackfillOutcome {

    /** No backfill was asked: no stored reading yet, or no gap since the last stored reading. */
    NOT_REQUESTED,

    /** Asked, and the transmitter has nothing stored for the window. */
    NOTHING_STORED,

    /** Every byte arrived, the CRC matched and the times matched the answer. */
    COMPLETE,

    /** Only a prefix arrived before the wait ended. Its points were delivered, the rest is asked again. */
    PARTIAL,

    /** Asked, but no usable answer: no answer, a bad CRC, times that do not match, or no frame at all. */
    REJECTED,
}
