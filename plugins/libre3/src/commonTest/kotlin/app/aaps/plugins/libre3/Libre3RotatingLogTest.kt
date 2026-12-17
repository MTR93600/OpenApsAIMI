package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

        assertTrue(store.read(Libre3FileLog.FILE_NAME).contains("lineD"))
        assertTrue(store.read("${Libre3FileLog.FILE_NAME}.1").contains("lineC"))
        assertTrue(store.read("${Libre3FileLog.FILE_NAME}.2").contains("lineB"))
        assertFalse(store.exists("${Libre3FileLog.FILE_NAME}.3"))
        val kept = store.read(Libre3FileLog.FILE_NAME) +
            store.read("${Libre3FileLog.FILE_NAME}.1") +
            store.read("${Libre3FileLog.FILE_NAME}.2")
        assertFalse(kept.contains("lineA"))
        assertEquals(listOf("lineD"), log.recentLines(10).map { it.substringAfterLast(' ') })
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
        assertTrue(shown.contains("lineC"))
        assertFalse(shown.contains("lineA"))
    }

    @Test
    fun `a file line uses the same clock text as the screen`() {
        val now = 1_700_000_000_123L
        val store = MemoryLogFiles()
        val log = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { now })
        log.append("INFO", "hello")

        val text = store.read(Libre3FileLog.FILE_NAME).trim()
        assertEquals(libre3LogLine(now, "INFO", "hello"), text)
        assertTrue(Regex("\\d{2}:\\d{2}:\\d{2}\\.\\d{3} INFO hello").containsMatchIn(text))
    }

    @Test
    fun `export text keeps the newest characters only`() {
        val store = MemoryLogFiles()
        val log = Libre3RotatingLog(store, maxBytes = Long.MAX_VALUE, maxFiles = 3, nowMs = { 0L })
        log.append("INFO", "oldest-line")
        log.append("INFO", "newest-line")

        val text = log.exportText(maxCharacters = "newest-line".length)

        assertEquals("newest-line", text)
        assertFalse(text.contains("oldest-line"))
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

        assertTrue(text.contains("***EE:FF"))
        assertFalse(text.contains("AA:BB"))
        assertFalse(text.contains("1357"))
        assertFalse(text.contains("00112233"))
        assertFalse(text.contains("ffeeddcc"))
        assertFalse(text.contains("abcdef0123456789"))
        assertFalse(text.contains("9999"))
        assertFalse(text.contains("305419896"))
        assertTrue(text.contains("receiver id not shown"))
        assertFalse(text.contains("12345678-1234"))
        assertTrue(text.contains("***89ABC"))
        assertFalse(text.contains("2468"))
        assertFalse(text.contains("ff00ff00"))
        assertFalse(text.contains("778899"))
        assertFalse(text.contains("12ABCDEF"))
        assertFalse(text.contains("deadbeef"))
        assertFalse(text.contains("[1, 2, 3, 4]"))
        assertFalse(text.contains("AABBCCDDEEFF"))
        assertTrue(text.contains("***DEEFF"))
        assertTrue(text.contains(Libre3BluetoothUuids.SERVICE))
        assertTrue(text.contains("2A2AE2DBCCE4"))
        assertTrue(text.contains("session up, data channels open"))
        assertTrue(text.contains("new receiver id created for this install"))
        assertTrue(text.contains("ble_pin not shown"))
        assertTrue(text.contains("pin not shown"))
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
