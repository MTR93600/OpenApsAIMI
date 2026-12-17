package app.aaps.plugins.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The Bluetooth object is built on first use, once. Runs on the JVM host and on the iOS simulator.
 */
class Libre3LazyPlatformTest {

    @Test
    fun nothingIsBuiltUntilSomethingAsks() {
        var calls = 0
        val gate = Libre3LazyPlatform {
            calls += 1
            "radio"
        }
        assertFalse(gate.isBuilt)
        assertEquals(0, calls)
    }

    @Test
    fun theFirstAskBuildsItAndTheSecondReusesIt() {
        var calls = 0
        val gate = Libre3LazyPlatform {
            calls += 1
            "radio"
        }
        val first = gate.getOrCreate()
        val second = gate.getOrCreate()
        assertEquals("radio", first)
        assertSame(first, second)
        assertEquals(1, calls)
        assertTrue(gate.isBuilt)
    }
}
