package app.aaps.pump.medtrum.rustcore

import kotlin.test.assertEquals
import kotlin.test.fail

// What the vector generators of all slices share: the seeded generator, the text forms, and the
// comparison of a generator with its file.

/**
 * SplitMix64, written out here so that the inputs never depend on a library or on a default
 * seed. The Rust side does not need it: it reads the inputs from the file.
 */
internal class SplitMix64(seed: Long) {

    private var state = seed

    fun next(): Long {
        state += 0x9E3779B97F4A7C15uL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
        return z xor (z ushr 31)
    }

    fun bytes(length: Int): ByteArray = ByteArray(length) { next().toByte() }

    /** A number from 0 to [bound] - 1. */
    fun below(bound: Int): Int = ((next() ushr 1) % bound).toInt()

    /** A number from [first] to [last], both included. */
    fun between(first: Int, last: Int): Int = first + below(last - first + 1)

    fun <T> pick(list: List<T>): T = list[below(list.size)]
}

/** Bytes as hex, 2 digits per byte, lower case. `-` is no bytes. */
internal fun hex(bytes: ByteArray): String =
    if (bytes.isEmpty()) "-" else bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

internal fun hexList(list: List<ByteArray>): String = list.joinToString(",") { hex(it) }

/**
 * A Double as the 16 hex digits of its bits, so that no digit is lost in the text. Every NaN is
 * written as `nan`: the bits of a NaN are not the same on every processor.
 */
internal fun bits(value: Double): String =
    if (value.isNaN()) "nan" else value.toRawBits().toULong().toString(16).padStart(16, '0')

/** A Float as the 8 hex digits of its bits, or `nan`. */
internal fun bits(value: Float): String =
    if (value.isNaN()) "nan" else value.toRawBits().toUInt().toString(16).padStart(8, '0')

/** The lowest [count] bytes of [value], lowest byte first. Test input only. */
internal fun le(value: Long, count: Int): ByteArray = ByteArray(count) { (value shr (8 * it)).toByte() }

/** How many case lines of each kind there are. [kindOf] gives the kind of one case line. */
internal fun countByKind(lines: List<String>, kindOf: (String) -> String): Map<String, Int> =
    lines.filter { it.isNotBlank() && !it.startsWith("#") }.groupingBy(kindOf).eachCount()

/** The last header line of every vector file: the counts, for a reader of the file. */
internal fun countLine(cases: List<String>, kindOf: (String) -> String): String =
    "# Case lines: ${cases.size} (${countByKind(cases, kindOf).entries.joinToString(", ") { "${it.key} ${it.value}" }})"

/**
 * Compares the lines that the Kotlin code gives now ([now]) with the vector file [path].
 *
 * With the write variable set, the file is written again and the test fails, so that a write run
 * can never be taken for a green run.
 */
internal fun compareWithVectorFile(path: String, now: List<String>, expectedCounts: Map<String, Int>, kindOf: (String) -> String) {
    if (writeMedtrumCoreVectorFileIfAsked(path, now.joinToString("\n", postfix = "\n"))) {
        fail(
            "${MedtrumCoreVectors.WRITE_VARIABLE} is set: $path was written again with ${now.size} lines. " +
                "This run is not a check. Run the test again without the variable."
        )
    }
    val locked = readMedtrumCoreVectorFile(path).lines().dropLastWhile { it.isEmpty() }

    val counts = countByKind(locked, kindOf)
    println("Medtrum core vectors $path: ${counts.values.sum()} case lines compared, $counts")
    // The file must be the full one: a file cut short and a generator cut short would still agree.
    assertEquals(expectedCounts, counts, "the number of case lines of each kind in $path")

    for (index in 0 until minOf(now.size, locked.size)) {
        if (now[index] != locked[index]) {
            fail("Line ${index + 1} of $path is not what the Kotlin code gives.\nfile: ${locked[index]}\nnow:  ${now[index]}")
        }
    }
    assertEquals(now.size, locked.size, "the number of lines of $path")
}
