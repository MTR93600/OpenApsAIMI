package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * The iPhone file log rotates by size and drops secrets before they reach the disk.
 *
 * The files here are in memory. The same rotator writes the real files on iPhone.
 */
class Libre3RotatingLogTest {

    @Test
    fun `a full file rotates and the oldest file is dropped`() {
        val store = MemoryLogFiles()
        val probe = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { 0L })
        probe.append("INFO", "lineA")
        val oneLine = store.size(Libre3FileLog.FILE_NAME)
        store.clear()

        val log = Libre3RotatingLog(store, maxBytes = oneLine, maxFiles = 3, nowMs = { 0L })
        log.append("INFO", "lineA")
        log.append("INFO", "lineB")
        log.append("INFO", "lineC")
        log.append("INFO", "lineD")

        assertThat(store.read(Libre3FileLog.FILE_NAME)).contains("lineD")
        assertThat(store.read("${Libre3FileLog.FILE_NAME}.1")).contains("lineC")
        assertThat(store.read("${Libre3FileLog.FILE_NAME}.2")).contains("lineB")
        assertThat(store.exists("${Libre3FileLog.FILE_NAME}.3")).isFalse()
        val kept = store.read(Libre3FileLog.FILE_NAME) +
            store.read("${Libre3FileLog.FILE_NAME}.1") +
            store.read("${Libre3FileLog.FILE_NAME}.2")
        assertThat(kept).doesNotContain("lineA")
        assertThat(log.recentLines(10).map { it.substringAfterLast(' ') }).containsExactly("lineD")
    }

    @Test
    fun `the screen reads the tail of the live file and drops the cut line`() {
        val store = MemoryLogFiles()
        val probe = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { 0L })
        probe.append("INFO", "lineA")
        val one = store.size(Libre3FileLog.FILE_NAME)
        store.clear()

        val log = Libre3RotatingLog(
            store,
            maxBytes = Long.MAX_VALUE,
            maxFiles = 3,
            nowMs = { 0L },
            tailBytes = one + 8,
        )
        log.append("INFO", "lineA")
        log.append("INFO", "lineB")
        log.append("INFO", "lineC")

        val shown = log.recentLines(10).joinToString("\n")
        assertThat(shown).contains("lineC")
        assertThat(shown).doesNotContain("lineA")
    }

    @Test
    fun `a file line uses the same clock text as the screen`() {
        val now = 1_700_000_000_123L
        val store = MemoryLogFiles()
        val log = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { now })
        log.append("INFO", "hello")

        val text = store.read(Libre3FileLog.FILE_NAME).trim()
        assertThat(text).isEqualTo(libre3LogLine(now, "INFO", "hello"))
        assertThat(text).containsMatch("\\d{2}:\\d{2}:\\d{2}\\.\\d{3} INFO hello")
    }

    @Test
    fun `export text keeps the newest characters only`() {
        val store = MemoryLogFiles()
        val log = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { 0L })
        log.append("INFO", "oldest-line")
        log.append("INFO", "newest-line")

        val text = log.exportText(maxCharacters = "newest-line".length)

        assertThat(text).isEqualTo("newest-line")
        assertThat(text).doesNotContain("oldest-line")
    }

    @Test
    fun `a shared line hides the address the pin the keys and the receiver id`() {
        val store = MemoryLogFiles()
        val log = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { 0L })
        log.append("INFO", "seen AA:BB:CC:DD:EE:FF rssi=-40")
        log.append("INFO", "ble_pin=1357")
        log.append("INFO", "k_enc=00112233445566778899aabbccddeeff")
        log.append("INFO", "iv_enc=ffeeddccbbaa99887766554433221100")
        log.append("INFO", "phase5RawKey=abcdef0123456789")
        log.append("INFO", "pin=9999")
        log.append("INFO", "receiverId=305419896")
        log.append("INFO", "receiver id -42")
        log.append("INFO", "pairing key 16 bytes 00112233445566778899aabbccddeeff")
        log.append("INFO", "id 12345678-1234-1234-1234-123456789ABC")
        log.append("INFO", "pin 2468")
        log.append("INFO", "k_enc ff00ff00ff00ff00")
        log.append("INFO", "receiverId 778899")
        log.append("INFO", "receiverId 0x12ABCDEF")
        log.append("INFO", "receiverId deadbeef")
        log.append("INFO", "pin [1, 2, 3, 4]")
        log.append("INFO", "seen AABBCCDDEEFF rssi=-40")
        log.append("INFO", "service ${Libre3BluetoothUuids.SERVICE}")
        log.append("INFO", "LIBRE3_SESSION: session up, data channels open")
        log.append("INFO", "LIBRE3_NFC: new receiver id created for this install")

        val text = log.exportText(maxCharacters = 100_000)

        assertThat(text).contains("***EE:FF")
        assertThat(text).doesNotContain("AA:BB")
        assertThat(text).doesNotContain("1357")
        assertThat(text).doesNotContain("00112233")
        assertThat(text).doesNotContain("ffeeddcc")
        assertThat(text).doesNotContain("abcdef0123456789")
        assertThat(text).doesNotContain("9999")
        assertThat(text).doesNotContain("305419896")
        assertThat(text).contains("receiver id not shown")
        assertThat(text).doesNotContain("12345678-1234")
        assertThat(text).contains("***89ABC")
        assertThat(text).doesNotContain("2468")
        assertThat(text).doesNotContain("ff00ff00")
        assertThat(text).doesNotContain("778899")
        assertThat(text).doesNotContain("12ABCDEF")
        assertThat(text).doesNotContain("deadbeef")
        assertThat(text).doesNotContain("[1, 2, 3, 4]")
        assertThat(text).doesNotContain("AABBCCDDEEFF")
        assertThat(text).contains("***DEEFF")
        assertThat(text).contains(Libre3BluetoothUuids.SERVICE)
        assertThat(text).contains("2A2AE2DBCCE4")
        assertThat(text).contains("session up, data channels open")
        assertThat(text).contains("new receiver id created for this install")
        assertThat(text).contains("ble_pin not shown")
        assertThat(text).contains("pin not shown")
    }
}

/** The files the rotator writes, kept in the test instead of on disk. */
private class MemoryLogFiles : Libre3LogFiles {

    private val body = linkedMapOf<String, ByteArray>()

    fun clear() {
        body.clear()
    }

    override fun size(name: String): Long = body[name]?.size?.toLong() ?: 0L

    override fun exists(name: String): Boolean = name in body

    override fun read(name: String): String = body[name]?.decodeToString() ?: ""

    override fun readTail(name: String, maxBytes: Long): Libre3LogTail {
        val bytes = body[name] ?: return Libre3LogTail("", false)
        if (bytes.size.toLong() <= maxBytes) return Libre3LogTail(bytes.decodeToString(), false)
        val from = (bytes.size - maxBytes).toInt()
        return Libre3LogTail(
            bytes.decodeToString(startIndex = from, endIndex = bytes.size, throwOnInvalidSequence = false),
            true,
        )
    }

    override fun append(name: String, text: String) {
        val next = text.encodeToByteArray()
        val prev = body[name]
        body[name] = if (prev == null) next else prev + next
    }

    override fun delete(name: String) {
        body.remove(name)
    }

    override fun move(from: String, to: String) {
        val data = body.remove(from) ?: return
        body[to] = data
    }
}
