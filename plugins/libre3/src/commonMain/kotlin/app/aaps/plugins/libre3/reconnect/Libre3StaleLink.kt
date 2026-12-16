package app.aaps.plugins.libre3.reconnect

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * A link that stays connected and sends no packet.
 *
 * Only the read loop starts this, and only after pairing and the handshake.
 * The wait is a monotonic mark, so a jump of the phone clock cannot drop a
 * link that is still sending. The driver does not start this during warm-up:
 * nothing promises a packet every five minutes while the sensor is warming up.
 *
 * Five minutes is five missed Libre 3 readings (about one a minute) and the
 * same length as the Android plugin reconnect watchdog. That watchdog runs only
 * while the session is down. This runs only while it is up. Trio waits eleven
 * minutes, which would leave a connected sensor with no glucose for longer
 * than Android already treats as time to ask again.
 */
class Libre3StaleLink(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {

    private var streaming = false
    private var lastPacket: TimeMark? = null

    /** Call when the read loop may watch the link. Not during pairing, the handshake, or warm-up. */
    fun startStreaming() {
        streaming = true
        lastPacket = timeSource.markNow()
    }

    /** Call for any data packet once [startStreaming] has run. */
    fun onPacket() {
        lastPacket = timeSource.markNow()
    }

    /** @return true when the read loop should drop the link so the reconnect policy can run. */
    fun shouldDrop(): Boolean {
        if (!streaming) return false
        val mark = lastPacket ?: return false
        return mark.elapsedNow() >= LIMIT_MS.milliseconds
    }

    companion object {

        /** How long a connected link may send nothing before it is dropped. */
        const val LIMIT_MS = 5L * 60L * 1000L
    }
}
