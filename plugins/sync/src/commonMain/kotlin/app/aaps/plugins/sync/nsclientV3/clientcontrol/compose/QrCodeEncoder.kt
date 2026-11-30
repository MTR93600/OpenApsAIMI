/*
 * A Kotlin port of parts of the "QR Code generator library" (Java version) by Project Nayuki.
 * Only what this app needs is kept: one byte segment in UTF-8 after an ECI header, error
 * correction level M, version 1 to 40 chosen automatically, mask chosen by penalty score.
 *
 * Original work: Copyright (c) Project Nayuki. (MIT License)
 * https://www.nayuki.io/page/qr-code-generator-library
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of
 * this software and associated documentation files (the "Software"), to deal in
 * the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
 * the Software, and to permit persons to whom the Software is furnished to do so,
 * subject to the following conditions:
 * - The above copyright notice and this permission notice shall be included in
 *   all copies or substantial portions of the Software.
 * - The Software is provided "as is", without warranty of any kind, express or
 *   implied, including but not limited to the warranties of merchantability,
 *   fitness for a particular purpose and noninfringement. In no event shall the
 *   authors or copyright holders be liable for any claim, damages or other
 *   liability, whether in an action of contract, tort or otherwise, arising from,
 *   out of or in connection with the Software or the use or other dealings in the
 *   Software.
 */
package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Makes QR codes in pure Kotlin, so every platform can make one without a system library. The iOS
 * master uses it; Android and the desktop use ZXing (see `QrCode.jvmShared.kt`), and the JVM tests
 * check that ZXing reads back every code made here.
 *
 * The data is written like ZXing writes it with the UTF-8 hint: an ECI header that says "UTF-8"
 * (ECI 26), then the text as bytes. So the same text gives a code of the same size on every
 * platform, and a reader never has to guess the character set.
 */
internal object QrCodeEncoder {

    const val MIN_VERSION = 1
    const val MAX_VERSION = 40

    /** The squares of [text] as a QR code without border, or null if the text is too long for version 40. */
    fun encode(text: String): QrModules? {
        val data = text.encodeToByteArray()
        val version = (MIN_VERSION..MAX_VERSION).firstOrNull { dataBits(data.size, it) <= dataCodewords(it) * 8 } ?: return null
        val codewords = dataCodewordsFor(data, version)
        return Symbol(version).apply { draw(codewords) }.toModules()
    }

    /** Side length in squares of a code of [version]. */
    fun sizeOf(version: Int): Int = version * 4 + 17

    /** Bits the ECI header and the byte segment need, or a huge number if the length does not fit the count field. */
    private fun dataBits(byteCount: Int, version: Int): Int {
        val countBits = byteCountBits(version)
        if (byteCount >= 1 shl countBits) return Int.MAX_VALUE
        return ECI_HEADER_BITS + 4 + countBits + byteCount * 8
    }

    /** Length of the character count field of a byte segment. */
    private fun byteCountBits(version: Int): Int = if (version <= 9) 8 else 16

    /** The data codewords: header, bytes, terminator and pad bytes, filling [version] exactly. */
    private fun dataCodewordsFor(data: ByteArray, version: Int): IntArray {
        val capacityBits = dataCodewords(version) * 8
        val bits = BitBuffer()
        // ECI header: mode 0111, then the ECI number 26 (UTF-8) in 8 bits.
        bits.append(0x7, 4)
        bits.append(ECI_UTF8, 8)
        // Byte segment: mode 0100, the byte count, the bytes.
        bits.append(0x4, 4)
        bits.append(data.size, byteCountBits(version))
        for (b in data) bits.append(b.toInt() and 0xFF, 8)
        // Terminator, then fill up to a whole byte, then the two pad bytes in turn.
        bits.append(0, min(4, capacityBits - bits.length))
        bits.append(0, (8 - bits.length % 8) % 8)
        var pad = 0xEC
        while (bits.length < capacityBits) {
            bits.append(pad, 8)
            pad = pad xor 0xEC xor 0x11
        }
        return IntArray(bits.length / 8) { i ->
            var value = 0
            for (j in 0 until 8) value = (value shl 1) or bits[i * 8 + j]
            value
        }
    }

    /** Number of data codewords (not error correction) a code of [version] at level M holds. */
    internal fun dataCodewords(version: Int): Int =
        rawDataModules(version) / 8 - ECC_CODEWORDS_PER_BLOCK[version] * NUM_ERROR_CORRECTION_BLOCKS[version]

    /** Number of squares that carry data or error correction, after the function patterns are taken out. */
    private fun rawDataModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val numAlign = version / 7 + 2
            result -= (25 * numAlign - 10) * numAlign - 55
            if (version >= 7) result -= 36
        }
        return result
    }

    /** Centre positions of the alignment patterns, the same list for rows and columns. */
    private fun alignmentPatternPositions(version: Int): IntArray {
        if (version == 1) return IntArray(0)
        val numAlign = version / 7 + 2
        val step = (version * 8 + numAlign * 3 + 5) / (numAlign * 4 - 4) * 2
        val result = IntArray(numAlign)
        result[0] = 6
        var pos = sizeOf(version) - 7
        for (i in numAlign - 1 downTo 1) {
            result[i] = pos
            pos -= step
        }
        return result
    }

    /** One code being drawn. [modules] holds the squares, [isFunction] the ones the data must not touch. */
    private class Symbol(val version: Int) {

        val size = sizeOf(version)
        val modules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun get(x: Int, y: Int): Boolean = modules[y * size + x]

        fun draw(dataCodewords: IntArray) {
            drawFunctionPatterns()
            drawCodewords(addEccAndInterleave(dataCodewords))
            // Try the 8 masks and keep the one with the lowest penalty. XOR twice undoes a mask.
            var bestMask = 0
            var minPenalty = Int.MAX_VALUE
            for (mask in 0 until 8) {
                applyMask(mask)
                drawFormatBits(mask)
                val penalty = penaltyScore()
                if (penalty < minPenalty) {
                    bestMask = mask
                    minPenalty = penalty
                }
                applyMask(mask)
            }
            applyMask(bestMask)
            drawFormatBits(bestMask)
        }

        fun toModules(): QrModules = QrModules(size, modules.copyOf())

        private fun setFunctionModule(x: Int, y: Int, dark: Boolean) {
            modules[y * size + x] = dark
            isFunction[y * size + x] = true
        }

        private fun drawFunctionPatterns() {
            // Timing patterns
            for (i in 0 until size) {
                setFunctionModule(6, i, i % 2 == 0)
                setFunctionModule(i, 6, i % 2 == 0)
            }
            // Finder patterns, with their separators, in three corners
            drawFinderPattern(3, 3)
            drawFinderPattern(size - 4, 3)
            drawFinderPattern(3, size - 4)
            // Alignment patterns, except where they would cover a finder pattern
            val positions = alignmentPatternPositions(version)
            val numAlign = positions.size
            for (i in 0 until numAlign) for (j in 0 until numAlign) {
                val onFinder = (i == 0 && j == 0) || (i == 0 && j == numAlign - 1) || (i == numAlign - 1 && j == 0)
                if (!onFinder) drawAlignmentPattern(positions[i], positions[j])
            }
            // Reserve the format areas (drawn for real after the mask is chosen) and draw the version.
            drawFormatBits(0)
            drawVersion()
        }

        /** The 15 format bits (level M and [mask], with their BCH check) in both copies, and the always-dark square. */
        fun drawFormatBits(mask: Int) {
            val data = (FORMAT_BITS_M shl 3) or mask
            var rem = data
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
            val bits = ((data shl 10) or rem) xor 0x5412
            // First copy, around the top left finder pattern
            for (i in 0..5) setFunctionModule(8, i, bit(bits, i))
            setFunctionModule(8, 7, bit(bits, 6))
            setFunctionModule(8, 8, bit(bits, 7))
            setFunctionModule(7, 8, bit(bits, 8))
            for (i in 9 until 15) setFunctionModule(14 - i, 8, bit(bits, i))
            // Second copy, split between the top right and bottom left finder patterns
            for (i in 0 until 8) setFunctionModule(size - 1 - i, 8, bit(bits, i))
            for (i in 8 until 15) setFunctionModule(8, size - 15 + i, bit(bits, i))
            setFunctionModule(8, size - 8, true)
        }

        /** The 18 version bits in both copies, for version 7 and higher. */
        private fun drawVersion() {
            if (version < 7) return
            var rem = version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val bits = (version shl 12) or rem
            for (i in 0 until 18) {
                val dark = bit(bits, i)
                val a = size - 11 + i % 3
                val b = i / 3
                setFunctionModule(a, b, dark)
                setFunctionModule(b, a, dark)
            }
        }

        private fun drawFinderPattern(x: Int, y: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = max(abs(dx), abs(dy))
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until size && yy in 0 until size) setFunctionModule(xx, yy, dist != 2 && dist != 4)
            }
        }

        private fun drawAlignmentPattern(x: Int, y: Int) {
            for (dy in -2..2) for (dx in -2..2) setFunctionModule(x + dx, y + dy, max(abs(dx), abs(dy)) != 1)
        }

        /** Splits the data into blocks, adds Reed-Solomon error correction to each, and interleaves them. */
        private fun addEccAndInterleave(data: IntArray): IntArray {
            val numBlocks = NUM_ERROR_CORRECTION_BLOCKS[version]
            val blockEccLen = ECC_CODEWORDS_PER_BLOCK[version]
            val rawCodewords = rawDataModules(version) / 8
            val numShortBlocks = numBlocks - rawCodewords % numBlocks
            val shortBlockLen = rawCodewords / numBlocks
            val divisor = reedSolomonDivisor(blockEccLen)
            val blocks = ArrayList<IntArray>(numBlocks)
            var k = 0
            for (i in 0 until numBlocks) {
                val dataLen = shortBlockLen - blockEccLen + if (i < numShortBlocks) 0 else 1
                val dat = data.copyOfRange(k, k + dataLen)
                k += dataLen
                // Short blocks get one unused slot before the error correction, so all blocks have the same length.
                val block = dat.copyOf(shortBlockLen + 1)
                val ecc = reedSolomonRemainder(dat, divisor)
                ecc.copyInto(block, block.size - blockEccLen)
                blocks.add(block)
            }
            val result = IntArray(rawCodewords)
            var index = 0
            for (i in 0 until blocks[0].size) for (j in 0 until numBlocks) {
                // Skip the unused slot of the short blocks.
                if (i != shortBlockLen - blockEccLen || j >= numShortBlocks) {
                    result[index] = blocks[j][i]
                    index++
                }
            }
            return result
        }

        /** Writes the codewords in the zigzag order, two columns at a time, from the bottom right. */
        private fun drawCodewords(data: IntArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                // Column 6 is the vertical timing pattern: skip it.
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunction[y * size + x] && i < data.size * 8) {
                        modules[y * size + x] = bit(data[i ushr 3], 7 - (i and 7))
                        i++
                    }
                }
                right -= 2
            }
        }

        /** XORs the data squares with mask pattern [mask]. Applying the same mask again undoes it. */
        private fun applyMask(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    7 -> ((x + y) % 2 + x * y % 3) % 2 == 0
                    else -> error("Mask $mask is not 0 to 7")
                }
                val index = y * size + x
                if (invert && !isFunction[index]) modules[index] = !modules[index]
            }
        }

        /** The penalty score of the standard (rules N1 to N4). The mask with the lowest score is used. */
        private fun penaltyScore(): Int {
            var result = 0
            // Runs of the same colour, and patterns that look like a finder, in rows and then in columns.
            for (horizontal in listOf(true, false)) {
                for (a in 0 until size) {
                    var runColor = false
                    var runLength = 0
                    val runHistory = IntArray(7)
                    for (b in 0 until size) {
                        val dark = if (horizontal) get(b, a) else get(a, b)
                        if (dark == runColor) {
                            runLength++
                            if (runLength == 5) result += PENALTY_N1
                            else if (runLength > 5) result++
                        } else {
                            finderPenaltyAddHistory(runLength, runHistory)
                            if (!runColor) result += finderPenaltyCountPatterns(runHistory) * PENALTY_N3
                            runColor = dark
                            runLength = 1
                        }
                    }
                    result += finderPenaltyTerminateAndCount(runColor, runLength, runHistory) * PENALTY_N3
                }
            }
            // 2 x 2 blocks of the same colour
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val color = get(x, y)
                if (color == get(x + 1, y) && color == get(x, y + 1) && color == get(x + 1, y + 1)) result += PENALTY_N2
            }
            // Balance of dark and light squares
            val dark = modules.count { it }
            val total = size * size
            val k = (abs(dark * 20 - total * 10) + total - 1) / total - 1
            result += k * PENALTY_N4
            return result
        }

        /** How many finder-like patterns (1:1:3:1:1 with light space on one side) end at the newest run. */
        private fun finderPenaltyCountPatterns(runHistory: IntArray): Int {
            val n = runHistory[1]
            val core = n > 0 && runHistory[2] == n && runHistory[3] == n * 3 && runHistory[4] == n && runHistory[5] == n
            return (if (core && runHistory[0] >= n * 4 && runHistory[6] >= n) 1 else 0) +
                (if (core && runHistory[6] >= n * 4 && runHistory[0] >= n) 1 else 0)
        }

        /** Ends a row or column: adds the light border after it, then counts the patterns. */
        private fun finderPenaltyTerminateAndCount(currentRunColor: Boolean, currentRunLength: Int, runHistory: IntArray): Int {
            var length = currentRunLength
            if (currentRunColor) {
                finderPenaltyAddHistory(length, runHistory)
                length = 0
            }
            length += size
            finderPenaltyAddHistory(length, runHistory)
            return finderPenaltyCountPatterns(runHistory)
        }

        /** Pushes a finished run to the front of [runHistory]. The first run gets the light border before it. */
        private fun finderPenaltyAddHistory(currentRunLength: Int, runHistory: IntArray) {
            val length = if (runHistory[0] == 0) currentRunLength + size else currentRunLength
            runHistory.copyInto(runHistory, 1, 0, runHistory.size - 1)
            runHistory[0] = length
        }
    }

    /** The generator polynomial of the given degree, highest power first, without the leading 1. */
    private fun reedSolomonDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in result.indices) {
                result[j] = reedSolomonMultiply(result[j], root)
                if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
            }
            root = reedSolomonMultiply(root, 0x02)
        }
        return result
    }

    /** The Reed-Solomon error correction codewords of [data]. */
    private fun reedSolomonRemainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            result.copyInto(result, 0, 1, result.size)
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor reedSolomonMultiply(divisor[i], factor)
        }
        return result
    }

    /** Multiplication in GF(2^8) modulo x^8 + x^4 + x^3 + x^2 + 1. */
    private fun reedSolomonMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun bit(value: Int, index: Int): Boolean = ((value ushr index) and 1) != 0

    /** A growing list of bits, each stored as 0 or 1. */
    private class BitBuffer {

        private var bits = IntArray(256)
        var length = 0
            private set

        operator fun get(index: Int): Int = bits[index]

        /** Appends the [count] low bits of [value], highest bit first. */
        fun append(value: Int, count: Int) {
            if (length + count > bits.size) bits = bits.copyOf(max(bits.size * 2, length + count))
            for (i in count - 1 downTo 0) {
                bits[length] = (value ushr i) and 1
                length++
            }
        }
    }

    /** The two format bits of error correction level M. */
    private const val FORMAT_BITS_M = 0

    /** The ECI number of UTF-8. */
    private const val ECI_UTF8 = 26

    /** Mode indicator (4) and ECI number (8) of the ECI header. */
    private const val ECI_HEADER_BITS = 12

    private const val PENALTY_N1 = 3
    private const val PENALTY_N2 = 3
    private const val PENALTY_N3 = 40
    private const val PENALTY_N4 = 10

    /** Error correction codewords per block at level M, by version. Index 0 is not used. */
    private val ECC_CODEWORDS_PER_BLOCK = intArrayOf(
        -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26,
        26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28
    )

    /** Number of error correction blocks at level M, by version. Index 0 is not used. */
    private val NUM_ERROR_CORRECTION_BLOCKS = intArrayOf(
        -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16,
        17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49
    )
}
