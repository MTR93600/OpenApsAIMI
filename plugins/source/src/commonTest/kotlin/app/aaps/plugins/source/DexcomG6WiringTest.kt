package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.G6LogMarkers
import app.aaps.plugins.source.logs.CgmLogLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DexcomG6WiringTest {

    @Test
    fun thePluginIsNotTheDefaultSourceAndKeepsItsOwnOrderKey() {
        assertFalse(dexcomG6Description().defaultPlugin)
        assertEquals(445, DEXCOM_G6_PLUGIN_ORDER)
        assertTrue(DEXCOM_G6_PLUGIN_ORDER != 440)
        assertTrue(DEXCOM_G6_PLUGIN_ORDER != 446)
        assertTrue(DEXCOM_G6_PLUGIN_ORDER != 447)
    }

    @Test
    fun thePlatformGateStaysClosedUntilOpen() {
        var calls = 0
        val gate = DexcomG6PlatformGate {
            calls += 1
            error("not opened in this test")
        }
        assertFalse(gate.opened)
        assertEquals(0, calls)
    }

    @Test
    fun aSessionDoesNotOpenTheDriverUntilStartAndStopBeforeStartIsHarmless() {
        var calls = 0
        val session = DexcomG6Session(openDriver = {
            calls += 1
            error("not started")
        })
        assertFalse(session.opened)
        assertEquals(0, calls)
        assertTrue(session.stop())
        assertEquals(0, calls)
    }

    @Test
    fun theG6LoggerNameIsTheOneTheLogScreenKeeps() {
        assertEquals("DEXCOM_G6", G6LogMarkers.TAG)
        val lines = listOf(
            "10:00:00.001 [main] I/LIBRE3: LIBRE3_SESSION: link is up",
            "10:00:00.002 [main] I/DEXCOM_G6: DEXCOM_G6_BG: OK mg/dL=204",
            "10:00:00.003 [main] E/DEXCOM_G6: DEXCOM_G6_ERROR: FAIL scan timed out",
            "java.io.IOException: link closed",
            "10:00:00.004 [main] I/DEXCOM_ONEPLUS: DEXCOM_ONEPLUS_BG: value taken",
        )
        val kept = CgmLogLines.keep(lines, setOf(G6LogMarkers.TAG), 100)
        assertEquals(3, kept.size)
        assertTrue(kept[0].contains("DEXCOM_G6_BG: OK"))
        assertTrue(kept[1].contains("DEXCOM_G6_ERROR: FAIL"))
        assertTrue(kept[2].contains("IOException"))
        assertEquals(5, CgmLogLines.keep(lines, setOf("LIBRE3", "DEXCOM_ONEPLUS", G6LogMarkers.TAG), 100).size)
    }

    @Test
    fun openReturnsTheSameDriverTheSecondTime() {
        var calls = 0
        val gate = DexcomG6PlatformGate {
            calls += 1
            fakeDriver()
        }
        val first = gate.open()
        val second = gate.open()
        assertTrue(first === second)
        assertEquals(1, calls)
        assertTrue(gate.opened)
    }

    private fun fakeDriver(): G6CgmDriver = G6CgmDriver(
        scanner = IdleScanner(),
        gatt = IdleGatt(),
        store = app.aaps.plugins.dexcomg6.store.G6SessionStore(IdlePrefs()),
        nowMs = { 0L },
        sleep = {},
        echoToPlatform = false,
    )
}
