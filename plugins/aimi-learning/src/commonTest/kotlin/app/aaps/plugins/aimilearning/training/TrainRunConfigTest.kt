// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The run configuration, checked field by field against the layout of `config.rs`
 * (`rust/aimi-ml/SPEC_NOTES.md` point 19). The values are the synthetic ones of the Rust test
 * `config::tests::sample`.
 */
class TrainRunConfigTest {

    private fun sample(parent: String = "m-41", tEnd: Long = 1_800_000_000_000L) = TrainRunConfig(
        masterSeed = 20_260_822L,
        tEndMs = tEnd,
        teacherModelVersion = 42L,
        createdAtMs = 1_800_000_100_000L,
        parentModelId = parent,
        baselineFormulaVersion = 3,
    )

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Long = (0 until 4).fold(0L) { acc, i -> acc or ((b[o + i].toLong() and 0xFF) shl (8 * i)) }
    private fun u64(b: ByteArray, o: Int): Long = (0 until 8).fold(0L) { acc, i -> acc or ((b[o + i].toLong() and 0xFF) shl (8 * i)) }

    @Test
    fun every_field_is_at_its_offset() {
        val b = assertNotNull(sample().encode())

        assertEquals(128, b.size)
        assertEquals(1, u16(b, 0))
        assertEquals(128, u16(b, 2))
        assertEquals(3, u16(b, 4))
        assertEquals(0, u16(b, 6))
        assertEquals(20_260_822L, u64(b, 8))
        assertEquals(1_800_000_000_000L, u64(b, 16))
        assertEquals(42L, u64(b, 24))
        assertEquals(1_800_000_100_000L, u64(b, 32))
        assertEquals("m-41", b.copyOfRange(40, 44).decodeToString())
        assertEquals(List(28) { 0.toByte() }, b.copyOfRange(44, 72).toList())
        assertEquals(listOf(90, 6, 50, 7, 12, 12, 5, 0), (72..86 step 2).map { u16(b, it) })
        assertEquals(listOf(2_000L, 1_500L, 400L, 1_000L, 500L), (88..104 step 4).map { u32(b, it) })
        assertEquals(List(20) { 0.toByte() }, b.copyOfRange(108, 128).toList())
    }

    @Test
    fun the_constants_are_the_values_of_spec_2() {
        assertEquals(90, TrainRunConstants.WINDOW_DAYS)
        assertEquals(6, TrainRunConstants.WASHOUT_HOURS)
        assertEquals(2_000, TrainRunConstants.MIN_LABELLED_ROWS)
        assertEquals(3, TrainRunConstants.AIMI_VALUE_BASELINE_VERSION)
    }

    @Test
    fun no_parent_is_all_zero() {
        val b = assertNotNull(sample(parent = "").encode())
        assertEquals(List(32) { 0.toByte() }, b.copyOfRange(40, 72).toList())
    }

    @Test
    fun a_negative_seed_keeps_its_64_bits() {
        val b = assertNotNull(TrainRunConfig(-1L, 1L, 0L, 0L, "", 3).encode())
        assertEquals(List(8) { 0xFF.toByte() }, b.copyOfRange(8, 16).toList())
    }

    @Test
    fun values_the_kernel_would_refuse_are_not_written() {
        assertNull(sample(tEnd = 0L).encode())
        assertNull(sample(parent = "a".repeat(33)).encode())
        assertNull(sample(parent = "has space").encode())
        assertNull(TrainRunConfig(1L, 1L, -1L, 0L, "", 3).encode())
        assertNull(TrainRunConfig(1L, 1L, 0L, 0L, "", 70_000).encode())
        assertNotNull(sample(parent = "a".repeat(32)).encode())
    }
}
