package app.aaps.plugins.aps.openAPSAIMI.effects

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The record and replay seam of [AimiSingleFlightCache]: the observer and the frozen mode.
 *
 * What the cache does with nothing attached is pinned by [AimiSingleFlightCacheTest]. The last test
 * here adds that a cache that had an observer and was frozen is a normal cache again afterwards.
 */
@OptIn(ExperimentalAtomicApi::class)
class AimiSingleFlightCacheSeamTest {

    @Test
    fun `the observer sees every get with the name and the value returned`() = runTest {
        val cache = AimiSingleFlightCache(7, name = "steps")
        val seen = mutableListOf<Pair<String, Int>>()
        cache.observe { name, value -> seen.add(name to value) }

        assertEquals(7, cache.get())
        cache.refresh(scope = this, load = { 42 }, onFailure = { -1 })
        // The cache never waits: the read is not done, so the old value is returned and observed.
        assertEquals(7, cache.get())
        runCurrent()
        assertEquals(42, cache.get())
        cache.set(50)
        assertEquals(50, cache.get())

        assertEquals(listOf("steps" to 7, "steps" to 7, "steps" to 42, "steps" to 50), seen)

        cache.observe(null)
        assertEquals(50, cache.get())
        assertEquals(4, seen.size)
    }

    @Test
    fun `a frozen cache returns the frozen value and never calls its loader`() = runTest {
        val cache = AimiSingleFlightCache(7)
        val loads = AtomicInt(0)
        val fallbacks = AtomicInt(0)

        cache.freeze(99)
        repeat(3) {
            cache.refresh(
                scope = this,
                load = { loads.fetchAndAdd(1); 42 },
                onFailure = { fallbacks.fetchAndAdd(1); -1 },
            )
            assertFalse(cache.isRefreshing(), "a frozen cache must not take the refresh guard")
            runCurrent()
            assertEquals(99, cache.get())
        }

        assertEquals(0, loads.load())
        assertEquals(0, fallbacks.load())
    }

    @Test
    fun `a frozen cache can hold null`() {
        val cache = AimiSingleFlightCache<String?>("stored")

        cache.freeze(null)

        assertNull(cache.get())
    }

    @Test
    fun `the observer sees the frozen value`() {
        val cache = AimiSingleFlightCache(7, name = "tdd2Days")
        val seen = mutableListOf<Pair<String, Int>>()
        cache.observe { name, value -> seen.add(name to value) }

        cache.freeze(99)

        assertEquals(99, cache.get())
        assertEquals(listOf("tdd2Days" to 99), seen)
    }

    @Test
    fun `a value set while frozen is hidden until the cache is unfrozen`() {
        val cache = AimiSingleFlightCache(7)

        cache.freeze(99)
        cache.set(5)
        assertEquals(99, cache.get())

        cache.unfreeze()
        assertEquals(5, cache.get())
    }

    @Test
    fun `after unfreeze and with the observer removed the cache reads and refreshes as before`() = runTest {
        val cache = AimiSingleFlightCache(7)
        val loads = AtomicInt(0)
        cache.observe { _, _ -> }
        cache.freeze(99)
        cache.unfreeze()
        cache.observe(null)

        assertEquals(7, cache.get())
        cache.refresh(scope = this, load = { loads.fetchAndAdd(1); 42 }, onFailure = { -1 })
        assertEquals(7, cache.get())
        runCurrent()

        assertEquals(1, loads.load())
        assertEquals(42, cache.get())
        assertFalse(cache.isRefreshing())
    }
}
