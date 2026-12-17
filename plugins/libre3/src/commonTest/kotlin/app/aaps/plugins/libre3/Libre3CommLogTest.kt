package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Libre3CommLogTest {

    @Test
    fun keepsLinesOldestFirst() {
        val log = Libre3CommLog()
        log.add(1_000L, "INFO", "first")
        log.add(2_000L, "WARN", "second")

        val lines = log.lines(nowMs = 3_000L)

        assertEquals(listOf("first", "second"), lines.map { it.text })
        assertEquals("WARN", lines.last().level)
    }

    @Test
    fun dropsLinesOlderThanOneDay() {
        val log = Libre3CommLog()
        log.add(0L, "INFO", "old")
        log.add(Libre3CommLog.MAX_AGE_MS, "INFO", "new")

        assertEquals(listOf("old", "new"), log.lines(Libre3CommLog.MAX_AGE_MS).map { it.text })
        assertEquals(listOf("new"), log.lines(Libre3CommLog.MAX_AGE_MS + 1L).map { it.text })
    }

    @Test
    fun neverKeepsMoreThanTheLimit() {
        val log = Libre3CommLog(maxLines = 3)
        for (i in 1..5) log.add(i.toLong(), "INFO", "line $i")

        assertEquals(listOf("line 3", "line 4", "line 5"), log.lines(6L).map { it.text })
    }

    @Test
    fun clearForgetsEverything() {
        val log = Libre3CommLog()
        log.add(1L, "INFO", "a")
        log.clear()

        assertTrue(log.lines(2L).isEmpty())
    }

    @Test
    fun aFullAddressIsCutDownBeforeItIsKept() {
        val log = Libre3CommLog()
        log.add(1L, "INFO", "seen AA:BB:CC:DD:EE:FF rssi=-40")

        val text = log.lines(2L).single().text
        assertEquals("seen ***EE:FF rssi=-40", text)
        assertFalse(text.contains("AA:BB"))
    }

    @Test
    fun aPeripheralIdIsCutDownBeforeItIsKept() {
        val log = Libre3CommLog()
        log.add(1L, "INFO", "id 12345678-1234-1234-1234-123456789ABC")

        val text = log.lines(2L).single().text
        assertEquals("id ***89ABC", text)
        assertFalse(text.contains("12345678"))
    }

    @Test
    fun aHexDumpOfRadioBytesIsNotKept() {
        val log = Libre3CommLog()
        log.add(1L, "INFO", "pairing key 16 bytes 00112233445566778899aabbccddeeff")

        val text = log.lines(2L).single().text
        assertEquals("pairing key 16 bytes not shown", text)
        assertFalse(text.contains("001122"))
    }

    @Test
    fun aLengthOnlyTraceLineStays() {
        val log = Libre3CommLog()
        log.add(1L, "INFO", "pairing key 16 bytes, not shown")

        assertEquals("pairing key 16 bytes, not shown", log.lines(2L).single().text)
    }

    @Test
    fun aLibre3ChannelUuidStaysAndAPeripheralIdDoesNot() {
        val log = Libre3CommLog()
        val service = Libre3BluetoothUuids.SERVICE.lowercase()
        val channel = Libre3BluetoothUuids.GLUCOSE_DATA
        log.add(
            1L,
            "INFO",
            "service $service channel $channel id 12345678-1234-1234-1234-123456789ABC",
        )

        val text = log.lines(2L).single().text
        assertTrue(text.contains(service))
        assertTrue(text.contains(channel))
        assertTrue(text.contains("***89ABC"))
        assertFalse(text.contains("12345678"))
    }

    @Test
    fun aHexDumpFollowedByACauseIsNotKept() {
        val log = Libre3CommLog()
        log.add(
            1L,
            "ERROR",
            "pairing key 16 bytes 00112233445566778899aabbccddeeff cause=timeout",
        )

        val text = log.lines(2L).single().text
        assertEquals("pairing key 16 bytes not shown cause=timeout", text)
        assertFalse(text.contains("001122"))
    }
}
