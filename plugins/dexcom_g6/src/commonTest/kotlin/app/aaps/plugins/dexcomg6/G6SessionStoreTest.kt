package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.store.G6Prefs
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import app.aaps.plugins.dexcomg6.store.newG6AuthToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class G6SessionStoreTest {

    @Test
    fun commandsAndLearnedFactsSurviveANewStoreOnTheSamePrefs() {
        val prefs = MemoryPrefs()
        val store = G6SessionStore(prefs)
        store.transmitterId = "8ABCDE"
        store.peripheralId = "peripheral-1"
        store.bonded = true
        store.lastDexSeconds = 42L
        store.knownAnubis = true
        store.dexEpochMs = 1_700_000_000_000L
        store.enqueue(
            G6Command.Calibrate(glucoseMgDl = 118, atDexSeconds = 40L, measuredAtMs = 90L),
            queuedAtMs = 100L,
            notifyIfUndelivered = true,
        )
        store.enqueue(G6Command.Reset, queuedAtMs = 110L)

        val again = G6SessionStore(prefs)
        assertEquals("8ABCDE", again.transmitterId)
        assertEquals("peripheral-1", again.peripheralId)
        assertEquals(true, again.bonded)
        assertEquals(42L, again.lastDexSeconds)
        assertEquals(true, again.knownAnubis)
        assertEquals(1_700_000_000_000L, again.dexEpochMs)
        assertEquals(2, again.pending().size)
        val calibrate = again.pending()[0]
        assertEquals(118, (calibrate.command as G6Command.Calibrate).glucoseMgDl)
        assertEquals(true, calibrate.notifyIfUndelivered)
        again.removeKind("calibrate")
        assertEquals(1, again.pending().size)
        assertEquals(G6Command.Reset, again.pending().single().command)
    }

    @Test
    fun clearRadioForgetsTheOldTransmitterAndKeepsTheId() {
        val store = G6SessionStore(MemoryPrefs())
        store.transmitterId = "123456"
        store.knownAnubis = true
        store.dexEpochMs = 5L
        store.lastDexSeconds = 7L
        store.enqueue(G6Command.StopSensor(10L), queuedAtMs = 1L)
        store.clearRadio()
        assertEquals("123456", store.transmitterId)
        assertNull(store.peripheralId)
        assertEquals(false, store.bonded)
        assertNull(store.lastDexSeconds)
        assertTrue(store.pending().isEmpty())
        assertEquals(false, store.knownAnubis)
        assertNull(store.dexEpochMs)
    }

    @Test
    fun everyAuthGetsANewToken() {
        val first = newG6AuthToken()
        val second = newG6AuthToken()
        assertEquals(8, first.size)
        assertTrue(!first.contentEquals(second))
    }
}

private class MemoryPrefs : G6Prefs {
    private val strings = mutableMapOf<String, String>()
    private val longs = mutableMapOf<String, Long>()
    private val bools = mutableMapOf<String, Boolean>()

    override fun getString(key: String): String? = strings[key]
    override fun getLong(key: String, defaultValue: Long): Long = longs[key] ?: defaultValue
    override fun getInt(key: String, defaultValue: Int): Int = defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bools[key] ?: defaultValue
    override fun contains(key: String): Boolean = strings.containsKey(key) || longs.containsKey(key) || bools.containsKey(key)

    override fun edit(block: G6Prefs.Editor.() -> Unit) {
        object : G6Prefs.Editor {
            override fun putString(key: String, value: String?) {
                if (value == null) strings.remove(key) else strings[key] = value
            }
            override fun putLong(key: String, value: Long) {
                longs[key] = value
            }
            override fun putInt(key: String, value: Int) = Unit
            override fun putBoolean(key: String, value: Boolean) {
                bools[key] = value
            }
            override fun remove(key: String) {
                strings.remove(key)
                longs.remove(key)
                bools.remove(key)
            }
            override fun clear() {
                strings.clear()
                longs.clear()
                bools.clear()
            }
        }.block()
    }
}
