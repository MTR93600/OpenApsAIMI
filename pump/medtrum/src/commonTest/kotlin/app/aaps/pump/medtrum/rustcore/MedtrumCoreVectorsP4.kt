package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.packets.GetRecordPacket
import app.aaps.pump.medtrum.util.MedtrumTimeUtil

/**
 * Slice P4 of the vector files: the history records, for the Rust crate
 * `rust/aimi-ml/medtrum-core`.
 *
 * Every result comes from the real Kotlin code: [GetRecordPacket], run with a record sink that
 * keeps the records it hands on ([RecordingRecordSync]) and a logger that keeps the head of the
 * record, which the Kotlin code only logs ([RecordingLogger]). Every message is made here, from
 * a generator with a fixed seed and, for the lines of kind `fixed`, from values chosen by hand
 * (a round date, the serial number 0x0A0B0C0D, the patch id 0x1234). No input comes from a pump.
 *
 * The format is explained in the header of the file, see [header].
 */
internal object MedtrumCoreVectorsP4 {

    const val FILE_PATH = "src/commonTest/vectors/medtrum_core_p4.txt"

    /** The kind of one case line: its first two words. */
    fun kindOf(line: String): String = line.split(' ').take(2).joinToString(" ")

    fun fileLines(): List<String> {
        val cases = cases()
        return header(cases) + cases
    }

    private fun header(cases: List<String>): List<String> = listOf(
        "# Medtrum driver core, slice P4: the history records. Vectors shared by Kotlin and Rust.",
        "#",
        "# Written by the Kotlin test MedtrumCoreVectorsTest (pump/medtrum, commonTest) from the real",
        "# Kotlin code. Do not edit by hand. To write it again, run the test with the environment",
        "# variable ${MedtrumCoreVectors.WRITE_VARIABLE}=1; that run fails by design, run it again without the variable.",
        "# Read by MedtrumCoreVectorsTest (JVM, Android host, iOS simulator) and by",
        "# rust/aimi-ml/medtrum-core/tests/vectors_p4.rs. Both must match every line.",
        "#",
        "# The messages are synthetic: built in the test from fixed values and a seeded generator. No",
        "# message, serial number, time or dose here was taken from a pump or from a person. The lines",
        "# of kind \"fixed\" hold values chosen by hand: the time 2026-01-01 00:00 UTC, the serial number",
        "# 0x0A0B0C0D and the patch id 0x1234.",
        "#",
        "# record <kind> <message> <result>",
        "#     GetRecordPacket.handleResponse(message). Bytes are hex. <result> is:",
        "#       fail, wait, throw   as in the file of slice P2",
        "#       ok <header> <type> <serial> <patch id> <sequence> <record>",
        "#     <record> is what the Kotlin code handed on:",
        "#       none",
        "#       bolus <start millis> <normal amount> <normal delivered> <extended amount>",
        "#             <extended duration millis> <extended delivered> <carbs> <glucose> <type position> <wizard>",
        "#       basal <type position> <rate> <delivered> <percent> <sequence> <patch id> <start millis>",
        "#             <end millis> <end reason position, or - when it is not in the list>",
        "#       tdd <millis> <total> <basal> <bolus>",
        "#     An amount is a Double, written as the 16 hex digits of its bits, or \"nan\".",
        "#",
        "# <kind> tells what the case is for: bolus, basal, tdd, not_read (a record type that the Kotlin",
        "# code does not read), bad_header, bad_bolus_type, bad_basal_type, truncated (a record cut",
        "# short), short (cut before the record), base (the checks of every answer), random, fixed",
        "# (values chosen by hand).",
        "#",
        countLine(cases, ::kindOf),
    )

    private const val HEAD = "Record header: "

    private fun recordCase(kind: String, message: ByteArray): String {
        val state = RecordingProtocolState()
        val logger = RecordingLogger()
        val sink = RecordingRecordSync()
        val outcome = MedtrumCoreVectorsP2.outcome(GetRecordPacket(state, 0, sink, MedtrumTimeUtil(), logger), message)
        if (outcome != "ok") return "record $kind ${hex(message)} $outcome"

        val head = logger.lines.single { it.contains(HEAD) }
        fun headValue(key: String): String = head.substringAfter(key).substringBefore(',').trim()
        val sequence = headValue("sequence: ")
        check(sequence == state.written.getValue("syncedSequenceNumber").toString())
        check(sink.boluses.size + sink.basals.size + sink.tdds.size <= 1)
        val record = sink.boluses.singleOrNull()?.let {
            "bolus ${it.timestamp} ${bits(it.normalAmount)} ${bits(it.normalDelivered)} ${bits(it.extendedAmount)} ${it.extendedDurationMs} " +
                "${bits(it.extendedDelivered)} ${it.carbs} ${it.glucose} ${it.bolusType.ordinal} ${if (it.bolusWizard) 1 else 0}"
        } ?: sink.basals.singleOrNull()?.let {
            "basal ${it.basalType.ordinal} ${bits(it.basalRate)} ${bits(it.basalDelivered)} ${it.basalPercent} ${it.basalSequence} ${it.basalPatchId} " +
                "${it.basalStartTime} ${it.basalEndTime} ${it.basalEndReason?.ordinal ?: "-"}"
        } ?: sink.tdds.singleOrNull()?.let {
            "tdd ${it.timestamp} ${bits(it.tdd)} ${bits(it.basalTdd)} ${bits(it.bolusTdd)}"
        } ?: "none"
        return "record $kind ${hex(message)} ok ${headValue(HEAD)} ${headValue(", type: ")} ${headValue("serial: ")} ${headValue("patchId: ")} $sequence $record"
    }

    // ---- making messages ----

    /** The answer of get record up to the record: the head of every answer, then 12 bytes. */
    private fun head(random: SplitMix64, header: Int, type: Int): ByteArray =
        MedtrumCoreVectorsP2.answer(
            random, 99, 0,
            byteArrayOf(header.toByte(), random.next().toByte(), type.toByte(), random.next().toByte()) + random.bytes(4) + random.bytes(2) + random.bytes(2),
        )

    /** A made-up pump time: seconds since 2014, in the years 2025 to 2027. */
    private fun pumpTime(random: SplitMix64): ByteArray = le(350_000_000L + random.below(90_000_000), 4)

    private fun steps(random: SplitMix64, most: Int): ByteArray = le(random.between(0, most).toLong(), 2)

    /** The 28 bytes of a bolus record. */
    private fun bolusBody(random: SplitMix64, typeAndWizard: Int): ByteArray =
        byteArrayOf(typeAndWizard.toByte(), random.next().toByte()) + random.bytes(2) + pumpTime(random) + steps(random, 600) + steps(random, 600) + steps(random, 600) +
            le(random.between(0, 480).toLong(), 2) + steps(random, 600) + le(random.between(0, 200).toLong(), 2) + random.bytes(2) + random.bytes(6)

    /** The 16 bytes of a basal record. */
    private fun basalBody(random: SplitMix64, type: Int, endReason: Int): ByteArray =
        pumpTime(random) + pumpTime(random) + byteArrayOf(type.toByte(), endReason.toByte()) + steps(random, 800) + steps(random, 2000) + le(random.between(0, 500).toLong(), 2)

    /** The 64 bytes of a daily total record. [total] and [basal] are the bits of two Floats. */
    private fun tddBody(random: SplitMix64, total: Int, basal: Int): ByteArray =
        pumpTime(random) + random.bytes(8) + le(total.toLong(), 4) + le(basal.toLong(), 4) + random.bytes(44)

    private fun cases(): List<String> {
        val random = SplitMix64(seed = 401L)
        val cases = mutableListOf<String>()

        // Bolus records: each type with and without the wizard bits, then seeded ones.
        for (type in 0..3) for (wizard in listOf(0x00, 0x10, 0x80, 0xF0)) {
            cases += recordCase("bolus", head(random, 170, 1) + bolusBody(random, type or wizard))
        }
        repeat(60) { cases += recordCase("bolus", head(random, 170, random.pick(listOf(1, 65))) + bolusBody(random, random.below(4) or (random.below(16) shl 4))) }
        // The fields at the ends of their 2 bytes, and more bytes than the record needs.
        cases += recordCase("bolus", head(random, 170, 1) + byteArrayOf(1, 0, 0, 0) + ByteArray(24))
        cases += recordCase("bolus", head(random, 170, 1) + byteArrayOf(3, 0, 0, 0) + ByteArray(24) { 0xFF.toByte() })
        cases += recordCase("bolus", head(random, 170, 65) + bolusBody(random, 1) + random.bytes(5))
        for (type in 4..15) cases += recordCase("bad_bolus_type", head(random, 170, 1) + bolusBody(random, type))
        cases += recordCase("bad_bolus_type", head(random, 170, 65) + bolusBody(random, 0xF4))

        // Basal records: every basal type, every end reason, numbers after the end of each list.
        for (type in 0..41) cases += recordCase("basal", head(random, 170, 2) + basalBody(random, type, random.below(26)))
        for (endReason in (0..30) + listOf(127, 128, 255)) cases += recordCase("basal", head(random, 170, 66) + basalBody(random, random.below(42), endReason))
        repeat(40) { cases += recordCase("basal", head(random, 170, random.pick(listOf(2, 66))) + basalBody(random, random.below(42), random.below(26))) }
        cases += recordCase("basal", head(random, 170, 2) + ByteArray(16))
        cases += recordCase("basal", head(random, 170, 2) + ByteArray(8) { 0xFF.toByte() } + byteArrayOf(41, 25) + ByteArray(6) { 0xFF.toByte() })
        cases += recordCase("basal", head(random, 170, 2) + basalBody(random, 6, 0) + random.bytes(3))
        for (type in listOf(42, 43, 100, 128, 255)) cases += recordCase("bad_basal_type", head(random, 170, 2) + basalBody(random, type, 0))

        // Daily totals. The two numbers are 32-bit floating point.
        val floats = listOf(
            0f, -0f, 17f, 53.15f, 0.05f, 100.25f, 1e-10f, 3.4e38f, -5.5f, Float.MIN_VALUE, Float.MAX_VALUE,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN,
        ).map { it.toRawBits() }
        for (total in floats) for (basal in floats) cases += recordCase("tdd", head(random, 170, 9) + tddBody(random, total, basal))
        repeat(40) {
            val total = (random.between(0, 20000) / 100f).toRawBits()
            val basal = (random.between(0, 8000) / 100f).toRawBits()
            cases += recordCase("tdd", head(random, 170, 9) + tddBody(random, total, basal))
        }
        repeat(20) { cases += recordCase("tdd", head(random, 170, 9) + tddBody(random, random.next().toInt(), random.next().toInt())) }
        cases += recordCase("tdd", head(random, 170, 9) + tddBody(random, floats[2], floats[3]) + random.bytes(4))

        // Record types that the Kotlin code does not read: nothing after the head is needed.
        for (type in listOf(0, 3, 4, 5, 6, 7, 8, 10, 64, 67, 73, 129, 255)) {
            cases += recordCase("not_read", head(random, 170, type))
            cases += recordCase("not_read", head(random, 170, type) + random.bytes(random.between(1, 30)))
        }
        // A header that is not 170: the record is not read, whatever its type and length.
        for (header in listOf(0, 1, 85, 169, 171, 255)) for (type in listOf(1, 2, 9, 65, 66)) {
            cases += recordCase("bad_header", head(random, header, type))
        }
        cases += recordCase("bad_header", head(random, 169, 1) + bolusBody(random, 7))

        // A record cut short, at every length from the end of the head on: the Kotlin code throws.
        for ((type, body) in listOf(1 to bolusBody(random, 1), 2 to basalBody(random, 1, 0), 9 to tddBody(random, floats[2], floats[3]))) {
            val full = head(random, 170, type) + body
            for (length in 18 until full.size) cases += recordCase("truncated", full.copyOf(length))
            // Cut before the end of the head: refused as too short.
            for (length in 0 until 18) cases += recordCase("short", full.copyOf(length))
        }

        // The checks of every answer.
        val good = head(random, 170, 2) + basalBody(random, 1, 0)
        for (opCode in listOf(98, 100, 0, 35)) cases += recordCase("base", good.copyOf().also { it[1] = opCode.toByte() })
        for (code in listOf(16384, 1, 255, 256, 16385, 65535)) cases += recordCase("base", good.copyOf().also { le(code.toLong(), 2).copyInto(it, 4) })
        cases += recordCase("base", good.copyOf(6).also { le(16384, 2).copyInto(it, 4) })

        // Records with values chosen by hand.
        for (message in fixedRecords()) cases += recordCase("fixed", message)

        repeat(80) {
            val message = random.bytes(random.between(18, 90))
            message[1] = 99
            message[4] = 0
            message[5] = 0
            if (random.below(4) != 0) message[6] = 170.toByte()
            if (random.below(2) == 0) message[8] = random.pick(listOf<Byte>(1, 2, 9, 65, 66))
            cases += recordCase("random", message)
        }
        return cases
    }

    // ---- records with values chosen by hand ----

    /** 2026-01-01 00:00:00 UTC in pump seconds (4383 days after 2014-01-01). A round date, not a moment of a pump. */
    private const val FIXED_TIME = 378_691_200L

    /**
     * The answer of get record up to the record, with values chosen by hand: sequence number 1,
     * the serial number 0x0A0B0C0D, the patch id 0x1234. [body] only gives the size byte.
     */
    private fun fixedHead(type: Int, sequence: Int, body: ByteArray): ByteArray =
        byteArrayOf((18 + body.size + 1).toByte(), 99, 1, 0, 0, 0, 170.toByte(), 0, type.toByte(), 0) + le(0x0A0B0C0D, 4) + le(0x1234, 2) + le(sequence.toLong(), 2)

    /** The 28 bytes of a bolus record. Amounts are in steps of 0.05 U, the length in minutes. */
    private fun fixedBolus(type: Int, normal: Int, extended: Int, minutes: Int): ByteArray =
        byteArrayOf(type.toByte(), 0, 0, 0) + le(FIXED_TIME, 4) + le(normal.toLong(), 2) + le(normal.toLong(), 2) + le(extended.toLong(), 2) + le(minutes.toLong(), 2) +
            le(extended.toLong(), 2) + ByteArray(10)

    /** The 16 bytes of a basal record of 30 minutes. */
    private fun fixedBasal(type: Int, endReason: Int, rate: Int, delivered: Int, percent: Int): ByteArray =
        le(FIXED_TIME, 4) + le(FIXED_TIME + 1800, 4) + byteArrayOf(type.toByte(), endReason.toByte()) + le(rate.toLong(), 2) + le(delivered.toLong(), 2) + le(percent.toLong(), 2)

    /** The 64 bytes of a daily total record. */
    private fun fixedTdd(total: Float, basal: Float): ByteArray =
        le(FIXED_TIME, 4) + ByteArray(8) + le(total.toRawBits().toLong(), 4) + le(basal.toRawBits().toLong(), 4) + ByteArray(44)

    /**
     * Together they hold each record type that the Kotlin code reads (bolus, basal, daily total),
     * the three kinds of bolus, a standard basal, the two kinds of temporary basal, a basal that
     * the pump suspended, two end reasons, an answer cut before its record, and a byte after the
     * end of a record.
     */
    private fun fixedRecords(): List<ByteArray> {
        fun record(type: Int, sequence: Int, body: ByteArray, extra: ByteArray = ByteArray(0)): ByteArray = fixedHead(type, sequence, body) + body + extra
        return listOf(
            // A standard basal of 1.0 U/h, and the same answer cut inside its head.
            record(2, 0x0100, fixedBasal(type = 1, endReason = 0, rate = 20, delivered = 10, percent = 0), byteArrayOf(0)),
            record(2, 0x0100, fixedBasal(type = 1, endReason = 0, rate = 20, delivered = 10, percent = 0)).copyOf(17),
            // A normal bolus of 1.0 U, an extended one of 1.5 U in 30 minutes, and a combi of both.
            record(1, 0x0101, fixedBolus(type = 1, normal = 20, extended = 0, minutes = 0), byteArrayOf(0)),
            record(1, 0x0102, fixedBolus(type = 2, normal = 0, extended = 30, minutes = 30), byteArrayOf(0)),
            record(1, 0x0103, fixedBolus(type = 3, normal = 40, extended = 20, minutes = 30), byteArrayOf(0)),
            // An absolute temp basal of 3.0 U/h and a relative one of 200 %.
            record(2, 0x0104, fixedBasal(type = 6, endReason = 0, rate = 60, delivered = 30, percent = 60), byteArrayOf(0)),
            record(2, 0x0105, fixedBasal(type = 7, endReason = 0, rate = 4, delivered = 1, percent = 200), byteArrayOf(0)),
            // A basal that was suspended by hand.
            record(2, 0x0106, fixedBasal(type = 18, endReason = 0, rate = 0, delivered = 0, percent = 0), byteArrayOf(0)),
            // A standard basal and a temp basal that ended with the reason 4.
            record(2, 0x0107, fixedBasal(type = 1, endReason = 4, rate = 10, delivered = 2, percent = 0), byteArrayOf(0)),
            record(2, 0x0108, fixedBasal(type = 6, endReason = 4, rate = 16, delivered = 3, percent = 16), byteArrayOf(0)),
            // A daily total of 40.0 U with 15.5 U of basal.
            record(9, 0x0109, fixedTdd(total = 40.0f, basal = 15.5f), byteArrayOf(0, 0, 0, 0)),
        )
    }
}
