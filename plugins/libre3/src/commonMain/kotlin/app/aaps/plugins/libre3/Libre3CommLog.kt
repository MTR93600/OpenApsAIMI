package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock

/**
 * The newest driver lines, kept in memory, for a phone that has no log file.
 *
 * On Android the driver writes through slf4j into `AndroidAPS.log`, and the log screen reads that
 * file back. iPhone has no such file yet: its sink prints to standard output, which only Xcode can
 * read. So the iOS sink also hands every line to this buffer, and a later log screen can read it
 * here.
 *
 * Two limits keep it small: lines older than [MAX_AGE_MS] (24 h) are dropped, and never more than
 * [MAX_LINES] are kept. The buffer is lost when the app stops.
 *
 * It is a log and nothing else: no driver decision reads it.
 *
 * ## Secrets
 *
 * This buffer does not format a PIN, a phase 5 key, `k_enc` or `iv_enc`. Callers already hide a
 * Bluetooth address or a serial with [Libre3LogMask] before they log. [add] still scrubs what it
 * stores, so a line that slipped through does not keep a full address, a full peripheral id, or a
 * hex dump of radio bytes. The print to Xcode is a separate path and is not scrubbed here.
 */
class Libre3CommLog(
    private val maxLines: Int = MAX_LINES,
    private val maxAgeMs: Long = MAX_AGE_MS,
) {

    /** One kept line. */
    data class Line(val atMs: Long, val level: String, val text: String)

    private val lock = AapsLock()
    private val lines = ArrayDeque<Line>()

    /** Keeps [text], written at [atMs] with [level], and drops what is now too old or too many. */
    fun add(atMs: Long, level: String, text: String) {
        val kept = scrub(text)
        lock.withLock {
            lines.addLast(Line(atMs, level, kept))
            prune(atMs)
        }
    }

    /** The kept lines, oldest first, as they are at [nowMs]. */
    fun lines(nowMs: Long): List<Line> = lock.withLock {
        prune(nowMs)
        lines.toList()
    }

    /** Forgets every line. */
    fun clear() {
        lock.withLock { lines.clear() }
    }

    private fun prune(nowMs: Long) {
        while (lines.size > maxLines) lines.removeFirst()
        while (lines.isNotEmpty() && nowMs - lines.first().atMs > maxAgeMs) lines.removeFirst()
    }

    companion object {

        /** How long a line is kept: one day. */
        const val MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L

        /** How many lines are kept at most, so a busy day cannot fill the memory. */
        const val MAX_LINES: Int = 3000

        /** The one buffer the iOS sink writes to. */
        val shared: Libre3CommLog = Libre3CommLog()

        private val MAC = Regex("(?i)[0-9a-f]{2}(?::[0-9a-f]{2}){5}")
        private val PERIPHERAL_ID = Regex(
            "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
        )

        /**
         * Hides addresses, peripheral ids and hex dumps before a line is kept.
         *
         * A hex dump is the shape [app.aaps.plugins.libre3.session.Libre3PairingTrace] uses when
         * raw bytes are turned on: a length, the word "bytes", then hex. Only the length stays.
         */
        fun scrub(text: String): String {
            val withoutHex = redactHexDump(text)
            val withoutId = PERIPHERAL_ID.replace(withoutHex) { match -> Libre3LogMask.mac(match.value) }
            return MAC.replace(withoutId) { match -> Libre3LogMask.mac(match.value) }
        }

        private fun redactHexDump(text: String): String {
            val marker = " bytes "
            val at = text.indexOf(marker)
            if (at < 0) return text
            val tail = text.substring(at + marker.length)
            val hexOnly = tail.isNotEmpty() && tail.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ' ' }
            if (!hexOnly || tail.count { it != ' ' } < 8) return text
            return text.substring(0, at + marker.length) + "not shown"
        }
    }
}
