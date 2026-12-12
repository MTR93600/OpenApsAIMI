package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.parse.G6Messages

/**
 * Backfill frames on the backfill characteristic.
 *
 * Byte 0 is the frame index, starting at 1. Byte 1 is the identifier from the acknowledgement.
 * The CRC is of the frames with those two bytes still on them.
 * Glucose starts four bytes after the two-byte headers have been removed.
 */
class G6BackfillAssembler(val identifier: Int) {

    private val frames = ArrayList<ByteArray>()

    fun append(frame: ByteArray) {
        if (frame.size <= 2) return
        val index = frame[0].toInt() and 0xff
        val id = frame[1].toInt() and 0xff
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
