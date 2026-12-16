package app.aaps.plugins.libre3.reconnect

import kotlin.time.Clock

/**
 * A link that stays connected and sends no packet.
 *
 * Only the read loop starts this, and only after pairing and the handshake, so
 * those steps cannot trip it. Any data packet counts, including sensor health
 * during warm-up: warm-up sends no glucose, and treating that as silence would
 * drop a healthy sensor. A link that is already down is not this case.
 *
 * Five minutes is five missed Libre 3 readings (about one a minute) and the
 * same length as the Android plugin reconnect watchdog. That watchdog runs only
 * while the session is down. This runs only while it is up, so they do not both
 * fire. Trio waits eleven minutes, which would leave a connected sensor with no
 * glucose for longer than Android already treats as time to ask again.
 */
class Libre3StaleLink(private val clock: Clock) {

    private var streaming = false
    private var lastPacketAtMs = 0L

    /** Call when the read loop starts. Not during pairing or the handshake. */
    fun startStreaming() {
        streaming = true
        lastPacketAtMs = clock.now().toEpochMilliseconds()
    }

    /** Call for any data packet, including sensor health during warm-up. */
    fun onPacket() {
        if (!streaming) return
        lastPacketAtMs = clock.now().toEpochMilliseconds()
    }

    /**
     * @param connected true when the BLE link is still up.
     * @return true when the read loop should drop the link so the reconnect
     *   policy can run.
     */
    fun shouldDrop(connected: Boolean): Boolean {
        if (!streaming || !connected) return false
        return clock.now().toEpochMilliseconds() - lastPacketAtMs >= LIMIT_MS
    }

    companion object {

        /** How long a connected link may send nothing before it is dropped. */
        const val LIMIT_MS = 5L * 60L * 1000L
    }
}
