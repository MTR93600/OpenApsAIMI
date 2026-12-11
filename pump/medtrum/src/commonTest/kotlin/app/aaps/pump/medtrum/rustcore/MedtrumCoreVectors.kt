package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.ReadDataPacket
import app.aaps.pump.medtrum.comm.WriteCommandPackets
import app.aaps.pump.medtrum.encryption.Crypt
import app.aaps.pump.medtrum.util.CrcUtils

/**
 * Builds the lines of the vector file that the Rust crate `rust/aimi-ml/medtrum-core` reads.
 *
 * Every result comes from the real Kotlin code: [CrcUtils.calcCrc8], [Crypt.keyGen],
 * [Crypt.simpleDecrypt], [WriteCommandPackets] and [ReadDataPacket]. Every input is made here,
 * from fixed lists and from a generator with a fixed seed, so two runs give the same lines.
 * No input comes from a pump.
 *
 * The format is explained in the header of the file, see [header].
 */
internal object MedtrumCoreVectors {

    /** The file, as a path from the folder of this module. */
    const val FILE_PATH = "src/commonTest/vectors/medtrum_core_p1.txt"

    /** The environment variable that makes the test write the file again. */
    const val WRITE_VARIABLE = "MEDTRUM_VECTORS_WRITE"

    /** The whole file: header, then one case per line. */
    fun fileLines(): List<String> {
        val cases = cases()
        return header(cases) + cases
    }

    /** The kind of one case line. A `read` line counts under `read <kind>`. */
    fun kindOf(line: String): String {
        val words = line.split(' ')
        return if (words[0] == "read") "read ${words[1]}" else words[0]
    }

    private fun header(cases: List<String>): List<String> {
        return listOf(
            "# Medtrum driver core, slice P1: vectors shared by Kotlin and Rust.",
            "#",
            "# Written by the Kotlin test MedtrumCoreVectorsTest (pump/medtrum, commonTest) from the real",
            "# Kotlin code. Do not edit by hand. To write it again, run the test with the environment",
            "# variable $WRITE_VARIABLE=1; that run fails by design, run it again without the variable.",
            "# Read by MedtrumCoreVectorsTest (JVM, Android host, iOS simulator) and by",
            "# rust/aimi-ml/medtrum-core/tests/vectors.rs. Both must match every line.",
            "#",
            "# All inputs are synthetic: fixed edge values and values of a seeded generator written in the",
            "# test. No serial number here was taken from a pump.",
            "#",
            "# One case per line, fields separated by one space. Bytes are hex, 2 digits per byte, lower",
            "# case, with \"-\" for no bytes. Lists are separated by \",\".",
            "#",
            "# crc8 <bytes> <crc>",
            "#     CrcUtils.calcCrc8 over all the bytes.",
            "# keygen <serial> <key>",
            "#     Crypt.keyGen. Both are signed 64-bit numbers in decimal (a Kotlin Long).",
            "# decrypt <input> <output>",
            "#     Crypt.simpleDecrypt. Same form.",
            "# write <sequence> <command> <packets>",
            "#     WriteCommandPackets(command, sequence), then every getNextPacket(). <sequence> is the",
            "#     Kotlin Int in decimal; the Kotlin code keeps its low 8 bits.",
            "# read <kind> <packets> <steps> <data>",
            "#     ReadDataPacket(first packet), then addData(packet) for each next packet.",
            "#     <steps> has one entry per packet: two digits, allDataReceived() then failed() after",
            "#     that packet (1 is true), or T when the Kotlin code threw. After a T of addData the",
            "#     message is as before and the case goes on. A T of the first packet ends the case.",
            "#     <data> is getData() at the end.",
            "#     <kind> only tells what the case is for: good, signed_size (size byte 0x80 or more),",
            "#     bad_crc, wrong_order, truncated, extra, index_wrap, header_differs (a next packet with",
            "#     another size byte, op code or sequence number, which the Kotlin code does not look",
            "#     at), short_then_right (a packet that is too short, then the right one), long_packet",
            "#     (packets of more than 20 bytes).",
            "#",
            countLine(cases, ::kindOf),
        )
    }

    private fun cases(): List<String> = crcCases() + keyGenCases() + decryptCases() + writeCases() + readCases()

    // ---- CRC8 ----

    private fun crcCases(): List<String> {
        val random = SplitMix64(seed = 20261210L)
        val inputs = mutableListOf<ByteArray>()
        // Each single byte: this reads every entry of the table once.
        for (value in 0..255) inputs += byteArrayOf(value.toByte())
        // Every length from 0 to 255. 254 is the longest input the packet code can give (a command
        // of 251 bytes with its header).
        for (length in 0..255) inputs += random.bytes(length)
        inputs += ByteArray(20)
        inputs += ByteArray(20) { 0xFF.toByte() }
        inputs += ByteArray(255) { 0xFF.toByte() }
        return inputs.map { "crc8 ${hex(it)} ${hex(byteArrayOf(CrcUtils.calcCrc8(it, it.size)))}" }
    }

    // ---- Crypt ----

    /** The constant `MED_CIPHER` of [Crypt], which is private there. */
    private const val MED_CIPHER = 1344751489L

    /** Inputs for [Crypt.keyGen] and [Crypt.simpleDecrypt]: edge values, then seeded values. */
    private fun longInputs(seed: Long): List<Long> {
        val random = SplitMix64(seed)
        val edges = listOf(
            0L, 1L, 2L,
            // Around the divisor of the generator step inside keyGen.
            127772L, 127773L, 127774L,
            // Around the sign bit of a 32-bit number, and the end of 32 bits.
            2147483646L, 2147483647L, 2147483648L, 2147483649L,
            4294967294L, 4294967295L, 4294967296L, 4294967297L,
            // Around the constant that keyGen and simpleDecrypt mix in.
            MED_CIPHER - 1, MED_CIPHER, MED_CIPHER + 1, MED_CIPHER xor 0x80000000L,
            // High bit of the low 32 bits set.
            0x80000001L, 0xA5A5A5A5L, 0xDEADBEEFL, 0xFFFF0000L, 0xFFFFFFFEL,
            // Outside 32 bits, and negative: a serial number is a Long in the Kotlin code.
            -1L, -2L, -127773L, -4294967296L, 0x7FFFFFFF00000000L, 0x123456789ABCDEFL,
            Long.MAX_VALUE, Long.MAX_VALUE - 1, Long.MIN_VALUE, Long.MIN_VALUE + 1,
        )
        // 300 values of 32 bits without sign, which is what a pump serial number is.
        val small = List(300) { random.next() ushr 32 }
        // 100 values that use all 64 bits.
        val wide = List(100) { random.next() }
        return edges + small + wide
    }

    private fun keyGenCases(): List<String> {
        val crypt = Crypt()
        return longInputs(seed = 1L).map { "keygen $it ${crypt.keyGen(it)}" }
    }

    private fun decryptCases(): List<String> {
        val crypt = Crypt()
        return longInputs(seed = 2L).map { "decrypt $it ${crypt.simpleDecrypt(it)}" }
    }

    // ---- WriteCommandPackets ----

    /** All packets that [WriteCommandPackets] gives for one command. */
    private fun packetsOf(command: ByteArray, sequence: Int): List<ByteArray> {
        val writer = WriteCommandPackets(command, sequence)
        val packets = mutableListOf<ByteArray>()
        while (true) packets += writer.getNextPacket() ?: break
        check(writer.allPacketsConsumed())
        return packets
    }

    private fun writeCase(command: ByteArray, sequence: Int): String =
        "write $sequence ${hex(command)} ${hexList(packetsOf(command, sequence))}"

    private fun writeCases(): List<String> {
        val random = SplitMix64(seed = 3L)
        // 1 to 50 covers the limits 15/16, 30/31 and 45/46. Then each next limit up to 240, and
        // the longest command whose size (length + 4) fits in one byte: 251.
        val lengths = (1..50) + (4..16).flatMap { listOf(15 * it - 1, 15 * it, 15 * it + 1) } + listOf(250, 251)
        // The driver counts 0..255. The other values show that only the low 8 bits are used.
        val sequences = listOf(0, 1, 2, 127, 128, 254, 255, 256, 257, -1, -128, 65535)
        val cases = mutableListOf<String>()
        lengths.forEachIndexed { index, length ->
            // Two commands per length. The first byte is the op code; it is random too.
            cases += writeCase(random.bytes(length), sequences[(2 * index) % sequences.size])
            cases += writeCase(random.bytes(length), sequences[(2 * index + 1) % sequences.size])
        }
        for (length in listOf(15, 16, 30, 31)) {
            cases += writeCase(ByteArray(length), 255)
            cases += writeCase(ByteArray(length) { 0xFF.toByte() }, 255)
        }
        return cases
    }

    // ---- ReadDataPacket ----

    /**
     * Runs [ReadDataPacket] over [packets] and writes what it said after each one.
     *
     * An exception is part of the behaviour that the Rust port must copy (it gives an error at the
     * same place), so it is caught and written as `T`.
     */
    private fun readCase(kind: String, packets: List<ByteArray>): String {
        val steps = mutableListOf<String>()
        var reader: ReadDataPacket? = null
        for ((index, packet) in packets.withIndex()) {
            if (index == 0) {
                reader = try {
                    ReadDataPacket(packet)
                } catch (_: Exception) {
                    null
                }
                if (reader == null) {
                    check(packets.size == 1) { "A case whose first packet throws must have one packet" }
                    steps += "T"
                    break
                }
            } else {
                val current = checkNotNull(reader)
                val threw = try {
                    current.addData(packet)
                    false
                } catch (_: Exception) {
                    true
                }
                if (threw) {
                    steps += "T"
                    continue
                }
            }
            val current = checkNotNull(reader)
            steps += flag(current.allDataReceived()) + flag(current.failed())
        }
        val data = reader?.getData() ?: ByteArray(0)
        return "read $kind ${hexList(packets)} ${steps.joinToString(",")} ${hex(data)}"
    }

    private fun flag(value: Boolean): String = if (value) "1" else "0"

    /** One packet as the pump sends it: 4 header bytes, data, then the CRC8 of all of them. */
    private fun packet(size: Int, opCode: Int, sequence: Int, index: Int, data: ByteArray): ByteArray {
        val body = byteArrayOf(size.toByte(), opCode.toByte(), sequence.toByte(), index.toByte()) + data
        return body + CrcUtils.calcCrc8(body, body.size)
    }

    /** A copy of [packet] with one bit changed at [position]. */
    private fun withBitFlipped(packet: ByteArray, position: Int, bit: Int): ByteArray =
        packet.copyOf().also { it[position] = (it[position].toInt() xor (1 shl bit)).toByte() }

    /** A good packet that could follow [last]: same first 3 header bytes, index + [indexStep]. */
    private fun packetAfter(last: ByteArray, indexStep: Int, data: ByteArray): ByteArray =
        packet(last[0].toInt(), last[1].toInt(), last[2].toInt(), last[3].toInt() + indexStep, data)

    private fun readCases(): List<String> {
        val random = SplitMix64(seed = 4L)
        // An answer of the pump has the same frame as a command, so WriteCommandPackets makes
        // good packets to read. `length` is the length of the message without header and checksum,
        // plus one; the size byte is length + 4.
        fun stream(length: Int): List<ByteArray> = packetsOf(random.bytes(length), (random.next() and 0xFF).toInt())

        val cases = mutableListOf<String>()

        // Good messages. 123 gives the size byte 127, the largest that is not negative as a Byte.
        for (length in (1..50) + listOf(60, 75, 76, 100, 122, 123)) cases += readCase("good", stream(length))

        // Size byte 128 to 255. All packets are given, whatever allDataReceived() says.
        for (length in listOf(124, 125, 150, 200, 251)) cases += readCase("signed_size", stream(length))

        // One bit wrong in one packet: once in the last byte, once in a data byte.
        for (length in listOf(5, 15, 16, 31, 46, 100)) {
            val good = stream(length)
            for (number in good.indices) {
                val target = good[number]
                val inLastByte = withBitFlipped(target, target.size - 1, (random.next() and 7).toInt())
                cases += readCase("bad_crc", good.toMutableList().also { it[number] = inLastByte })
                val position = 4 + (random.next() and 0xFFFF).toInt() % (target.size - 5)
                val inData = withBitFlipped(target, position, (random.next() and 7).toInt())
                cases += readCase("bad_crc", good.toMutableList().also { it[number] = inData })
            }
        }

        // Good checksums, wrong order: two packets swapped, one packet twice, one packet missing
        // in the middle.
        for (length in listOf(31, 46, 100)) {
            val good = stream(length)
            for (first in 0 until good.size - 1) {
                cases += readCase("wrong_order", good.toMutableList().also { it[first] = good[first + 1]; it[first + 1] = good[first] })
            }
            cases += readCase("wrong_order", good.toMutableList().also { it.add(1, good[1]) })
            cases += readCase("wrong_order", good.toMutableList().also { it.removeAt(1) })
        }

        // The last packet never comes.
        for (length in listOf(16, 31, 100)) cases += readCase("truncated", stream(length).dropLast(1))

        // One packet is cut short. A message of 3 full packets (20 bytes each); the cut packet is
        // the second or the last.
        val cutLengths = listOf(0, 1, 2, 3, 4, 5, 6, 10)
        for (number in listOf(1, 2)) {
            for (cut in cutLengths) {
                val good = stream(45)
                cases += readCase("truncated", good.toMutableList().also { it[number] = good[number].copyOf(cut) })
            }
        }
        // The first packet is cut short. Under 4 bytes the Kotlin code throws, and the case ends.
        for (cut in listOf(0, 1, 2, 3)) cases += readCase("truncated", listOf(stream(31)[0].copyOf(cut)))
        for (cut in listOf(4, 5, 10)) {
            val good = stream(31)
            cases += readCase("truncated", good.toMutableList().also { it[0] = good[0].copyOf(cut) })
        }

        // One packet more than the message has: with the next index, with a wrong index, too short.
        for (length in listOf(5, 16, 46)) {
            val good = stream(length)
            cases += readCase("extra", good + listOf(packetAfter(good.last(), 1, random.bytes(3))))
            cases += readCase("extra", good + listOf(packetAfter(good.last(), 2, random.bytes(3))))
            cases += readCase("extra", good + listOf(good.last().copyOf(4)))
        }

        // The packet index goes over 127 (the end of a positive Byte) and over 255.
        for (firstIndex in listOf(126, 127, 254, 255)) {
            val size = 51
            val sequence = (random.next() and 0xFF).toInt()
            cases += readCase(
                "index_wrap",
                listOf(
                    packet(size, 99, sequence, firstIndex, random.bytes(15)),
                    packet(size, 99, sequence, firstIndex + 1, random.bytes(15)),
                    packet(size, 99, sequence, firstIndex + 2, random.bytes(15)),
                    packet(size, 99, sequence, firstIndex + 3, random.bytes(2)),
                ),
            )
        }

        // A next packet whose size byte, op code or sequence number is not the one of the first
        // packet, with a good checksum and the right index. The Kotlin code does not look at
        // these three bytes, so nothing fails.
        for (length in listOf(31, 46)) {
            val good = stream(length)
            for (number in 1 until good.size) {
                for (position in 0..2) {
                    val target = good[number]
                    val body = target.copyOf(target.size - 1)
                    body[position] = (body[position].toInt() xor (1 + (random.next() and 0x7F).toInt())).toByte()
                    cases += readCase("header_differs", good.toMutableList().also { it[number] = body + CrcUtils.calcCrc8(body, body.size) })
                }
            }
        }

        // A good first packet, a packet that is too short (the Kotlin code throws), then the right
        // next packets. The flags show that the short packet changed nothing: the index of the
        // next packet is still the right one.
        for (length in listOf(16, 31, 46)) {
            val good = stream(length)
            for (cut in listOf(0, 1, 4)) {
                cases += readCase("short_then_right", good.toMutableList().also { it.add(1, good[1].copyOf(cut)) })
            }
            // The same before the last packet.
            cases += readCase("short_then_right", good.toMutableList().also { it.add(good.size - 1, good.last().copyOf(3)) })
        }

        // Packets of more than 20 bytes. The Kotlin code has no limit of 20: it takes what comes.
        // The whole message stays under 255 bytes, the limit of the Rust port.
        for (sizes in listOf(listOf(30), listOf(100), listOf(249), listOf(21, 21), listOf(40, 60), listOf(16, 100, 16), listOf(80, 80, 79))) {
            val total = sizes.sum() + 4
            val sequence = (random.next() and 0xFF).toInt()
            cases += readCase("long_packet", sizes.mapIndexed { index, size -> packet(total, 99, sequence, index, random.bytes(size)) })
        }
        return cases
    }
}
