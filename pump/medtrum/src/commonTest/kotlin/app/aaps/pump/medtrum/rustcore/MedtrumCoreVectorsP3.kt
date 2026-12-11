package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.enums.MedtrumPumpState
import app.aaps.pump.medtrum.comm.packets.NotificationPacket
import app.aaps.pump.medtrum.comm.packets.SynchronizePacket
import app.aaps.pump.medtrum.util.MedtrumTimeUtil

/**
 * Slice P3 of the vector files: the pump status, for the Rust crate `rust/aimi-ml/medtrum-core`.
 *
 * Every result comes from the real Kotlin code: [NotificationPacket] and [SynchronizePacket],
 * run on a pump state that keeps what they write ([RecordingProtocolState]) and on a logger that
 * keeps what they log ([RecordingLogger]). Every message is made here, from a generator with a
 * fixed seed and, for the lines of kind `fixed`, from values chosen by hand (a round date, the
 * patch id 0x1234). No input comes from a pump.
 *
 * The format is explained in the header of the file, see [header].
 */
internal object MedtrumCoreVectorsP3 {

    const val FILE_PATH = "src/commonTest/vectors/medtrum_core_p3.txt"

    /** The kind of one case line: its first two words. */
    fun kindOf(line: String): String = line.split(' ').take(2).joinToString(" ")

    fun fileLines(): List<String> {
        val cases = statusCases() + notificationCases() + synchronizeCases()
        return header(cases) + cases
    }

    private fun header(cases: List<String>): List<String> = listOf(
        "# Medtrum driver core, slice P3: the pump status. Vectors shared by Kotlin and Rust.",
        "#",
        "# Written by the Kotlin test MedtrumCoreVectorsTest (pump/medtrum, commonTest) from the real",
        "# Kotlin code. Do not edit by hand. To write it again, run the test with the environment",
        "# variable ${MedtrumCoreVectors.WRITE_VARIABLE}=1; that run fails by design, run it again without the variable.",
        "# Read by MedtrumCoreVectorsTest (JVM, Android host, iOS simulator) and by",
        "# rust/aimi-ml/medtrum-core/tests/vectors_p3.rs. Both must match every line.",
        "#",
        "# The messages are synthetic: built in the test from fixed values and a seeded generator. No",
        "# message, time or patch id here was taken from a pump or from a person. The lines of kind",
        "# \"fixed\" hold values chosen by hand: the time 2026-01-01 00:00 UTC and the patch id 0x1234.",
        "#",
        "# One case per line, fields separated by one space. Bytes are hex, with \"-\" for no bytes. A",
        "# Double is the 16 hex digits of its bits. <patch id> is the patch id that the driver holds",
        "# (0 for none); a basal field or a storage field of another patch is refused. The Rust port",
        "# holds a patch id of 2 bytes, so it cannot be given an id under 0 or over 65535: its test",
        "# does not run these lines (they are counted).",
        "#",
        "# status <kind> <patch id> <message> <result>",
        "#     NotificationPacket.handleMaskedMessage(message). <result> is:",
        "#       ok <fields>     it gave true",
        "#       false <reason>  it gave false: length, bolus, patch_id:<the id in the message>, basal_rate, reservoir",
        "#       throw           it threw an exception",
        "# notif <kind> <patch id> <message> <result>",
        "#     NotificationPacket.handleNotification(message). <result> is \"throw\" when no pump state",
        "#     was read, or else the pump state byte and then:",
        "#       absent          the message is too short to hold fields, nothing more was read",
        "#       ok <fields>, false <reason>, throw   as above (the pump state was stored before)",
        "# sync <kind> <patch id> <message> <result>",
        "#     SynchronizePacket.handleResponse(message). <result> is:",
        "#       fail, wait      the answer was refused before its pump state was read",
        "#       throw           it threw before or while its pump state was read",
        "#       <pump state byte> ok <fields> | false <reason> | throw   as above",
        "#     After \"false\" the Kotlin packet has failed == false.",
        "#",
        "# <fields> is a list separated by \";\", one entry per field that the Kotlin code read, in the",
        "# order of the field mask, or \"-\" for none:",
        "#   sus:<millis>                              suspend time",
        "#   bol:<type>:<completed>:<units>            normal bolus",
        "#   ext:<number>                              extended bolus, the 3 bytes as one number",
        "#   bas:<type position>:<sequence>:<patch id>:<start millis>:<rate>:<delivered>",
        "#   pri:<number>                              prime progress",
        "#   res:<units>                               reservoir",
        "#   st:<millis>                               patch start time",
        "#   bat:<voltage A>:<voltage B>               battery",
        "#   sto:<sequence>:<patch id>                 storage",
        "#   alm:<flags>:<parameter>                   alarm",
        "#   age:<number>                              patch age",
        "#   mag:<number>  cgm:<number>  cc:<number>  as:<number>  leg:<number>   read and logged only",
        "#",
        "# <kind> tells what the case is for: single (one field), all, mixed, extra (more bytes than",
        "# needed), short, limit, patch_id, order (two faults, the first one counts), bad_basal_type,",
        "# alarm, bolus_type (every value of the first byte of the bolus field), state_only, bad_state,",
        "# ext_bolus, base (the checks of every answer), random, fixed (values chosen by hand).",
        "#",
        countLine(cases, ::kindOf),
    )

    // ---- reading what the Kotlin code read ----

    private const val MISMATCH = "Mismatched patch ID: "

    /** The reason of a `false`, from the error line that the Kotlin code logged. */
    private fun reason(logger: RecordingLogger): String = when {
        logger.has("Incorrect message length") -> "length"
        logger.has("Invalid bolus delivered")  -> "bolus"
        logger.has(MISMATCH)                   -> "patch_id:" + logger.lines.single { it.contains(MISMATCH) }.substringAfter(MISMATCH).substringBefore(" vs")
        logger.has("Invalid basal rate")       -> "basal_rate"
        logger.has("Invalid reservoir value")  -> "reservoir"
        else                                   -> error("handleMaskedMessage gave false without a known error line: ${logger.lines}")
    }

    /** The fields that the Kotlin code read, from what it wrote into the state and into the log. */
    private fun fieldsText(state: RecordingProtocolState, logger: RecordingLogger): String {
        val parts = mutableListOf<String>()
        state.written["suspendTime"]?.let { parts += "sus:$it" }
        state.bolusUpdates.singleOrNull()?.let { parts += "bol:${it.type}:${if (it.completed) 1 else 0}:${bits(it.delivered)}" }
        logger.valueAfter("Extended bolus data: ")?.let { parts += "ext:$it" }
        state.basalUpdates.singleOrNull()?.let {
            val delivered = checkNotNull(logger.valueAfter("basal delivery: ")).toDouble()
            parts += "bas:${it.type.ordinal}:${it.sequence}:${it.patchId}:${it.startTime}:${bits(it.rate)}:${bits(delivered)}"
        }
        state.written["primeProgress"]?.let { parts += "pri:$it" }
        state.written["reservoir"]?.let { parts += "res:${bits(it as Double)}" }
        state.written["patchStartTime"]?.let { parts += "st:$it" }
        state.written["batteryVoltage_A"]?.let { parts += "bat:${bits(it as Double)}:${bits(state.written.getValue("batteryVoltage_B") as Double)}" }
        state.written["currentSequenceNumber"]?.let { parts += "sto:$it:${checkNotNull(logger.valueAfter(", patch id: "))}" }
        logger.valueAfter("Alarm flags: ")?.let { parts += "alm:$it:${checkNotNull(logger.valueAfter("alarm parameter: "))}" }
        state.written["patchAge"]?.let { parts += "age:$it" }
        logger.valueAfter("Magneto placement: ")?.let { parts += "mag:$it" }
        logger.valueAfter("Unused CGM data: ")?.let { parts += "cgm:$it" }
        logger.valueAfter("Unused command confirm data: ")?.let { parts += "cc:$it" }
        logger.valueAfter("Unused auto status data: ")?.let { parts += "as:$it" }
        logger.valueAfter("Unused legacy data: ")?.let { parts += "leg:$it" }
        return if (parts.isEmpty()) "-" else parts.joinToString(";")
    }

    private fun statusCase(kind: String, patchId: Long, message: ByteArray): String {
        val state = RecordingProtocolState(patchId)
        val logger = RecordingLogger()
        val result = try {
            if (NotificationPacket(state, MedtrumTimeUtil(), logger).handleMaskedMessage(message)) "ok ${fieldsText(state, logger)}" else "false ${reason(logger)}"
        } catch (_: Exception) {
            "throw"
        }
        return "status $kind $patchId ${hex(message)} $result"
    }

    private fun stateOrNull(byte: Byte): MedtrumPumpState? = try {
        MedtrumPumpState.fromByte(byte)
    } catch (_: Exception) {
        null
    }

    private fun notificationCase(kind: String, patchId: Long, message: ByteArray): String {
        val state = RecordingProtocolState(patchId)
        val logger = RecordingLogger()
        val threw = try {
            NotificationPacket(state, MedtrumTimeUtil(), logger).handleNotification(message)
            false
        } catch (_: Exception) {
            true
        }
        val pumpState = message.firstOrNull()?.let { stateOrNull(it) }
        val result = when {
            pumpState == null                                        -> "throw".also { check(threw) }
            threw                                                    -> "${pumpState.state.toInt() and 0xFF} throw"
            // The Kotlin code does not tell whether it read fields. Its log does.
            !logger.has("Message field mask: ") && !logger.has("Incorrect message length") && !logger.has("Invalid") && !logger.has(MISMATCH) ->
                "${pumpState.state.toInt() and 0xFF} absent".also { check(message.size <= 3) }

            logger.has("Message field mask: ")                       -> "${pumpState.state.toInt() and 0xFF} ok ${fieldsText(state, logger)}"
            else                                                     -> "${pumpState.state.toInt() and 0xFF} false ${reason(logger)}"
        }
        if (pumpState != null) check(state.pumpState == pumpState)
        return "notif $kind $patchId ${hex(message)} $result"
    }

    private fun synchronizeCase(kind: String, patchId: Long, message: ByteArray): String {
        val state = RecordingProtocolState(patchId)
        val logger = RecordingLogger()
        val packet = SynchronizePacket(state, MedtrumTimeUtil(), logger)
        val outcome = MedtrumCoreVectorsP2.outcome(packet, message)
        // The pump state was read when the log has the line that follows it.
        val stateRead = logger.has("SynchronizePacket: state: ")
        val result = when {
            !stateRead          -> outcome.also { check(it != "ok") }
            outcome == "ok"     -> "${state.pumpState.state.toInt() and 0xFF} ok ${fieldsText(state, logger)}"
            outcome == "throw"  -> "${state.pumpState.state.toInt() and 0xFF} throw"
            outcome == "wait"   -> "${state.pumpState.state.toInt() and 0xFF} false ${reason(logger)}"
            else                -> error("SynchronizePacket failed after it read the pump state: ${logger.lines}")
        }
        return "sync $kind $patchId ${hex(message)} $result"
    }

    // ---- making messages ----

    /** The size of the field of each bit of the mask. Only used to make messages. */
    private val fieldSizes = listOf(4, 3, 3, 12, 1, 2, 4, 3, 4, 4, 4, 2, 5, 2, 2, 2)

    /** A made-up pump time: seconds since 2014, in the years 2025 to 2027. */
    private fun pumpTime(random: SplitMix64): ByteArray = le(350_000_000L + random.below(90_000_000), 4)

    /** The bytes of the field of [bit] with values that the Kotlin checks take. */
    private fun field(random: SplitMix64, bit: Int, patchId: Long): ByteArray {
        val patch = if (patchId in 1L..65535L) patchId else random.between(1, 65535).toLong()
        return when (bit) {
            0    -> pumpTime(random)
            1    -> byteArrayOf((random.below(4) or (random.below(2) shl 7)).toByte()) + le(random.between(0, 1000).toLong(), 2)
            3    -> byteArrayOf(random.below(42).toByte()) + random.bytes(2) + le(patch, 2) + pumpTime(random) +
                le((random.between(0, 800) or (random.between(0, 4095) shl 12)).toLong(), 3)

            4    -> byteArrayOf(random.below(151).toByte())
            5    -> le(random.between(0, 8000).toLong(), 2)
            6    -> pumpTime(random)
            8    -> random.bytes(2) + le(patch, 2)
            9    -> le(random.pick(listOf(0, 0, 1, 2, 4, 8, 3, 6, 15, 16, 0x8000)).toLong(), 2) + random.bytes(2)
            10   -> le(random.below(400_000).toLong(), 4)
            else -> random.bytes(fieldSizes[bit])
        }
    }

    /** A status: the field mask, then the field of each bit of [mask]. [change] may replace the bytes of one field. */
    private fun status(random: SplitMix64, mask: Int, patchId: Long, change: (Int, ByteArray) -> ByteArray = { _, bytes -> bytes }): ByteArray {
        var bytes = le(mask.toLong(), 2)
        for (bit in 0..15) if (mask and (1 shl bit) != 0) bytes += change(bit, field(random, bit, patchId))
        return bytes
    }

    /** A basal field with the given type, patch id and rate. */
    private fun basalField(random: SplitMix64, type: Int, patch: Int, rateSteps: Int): ByteArray =
        byteArrayOf(type.toByte()) + random.bytes(2) + le(patch.toLong(), 2) + pumpTime(random) + le((rateSteps or (random.between(0, 4095) shl 12)).toLong(), 3)

    private fun bolusField(steps: Int): ByteArray = byteArrayOf(1) + le(steps.toLong(), 2)

    // ---- messages with values chosen by hand ----

    /** A patch id that is plainly made up. */
    private const val FIXED_PATCH = 0x1234

    /** 2026-01-01 00:00:00 UTC in pump seconds (4383 days after 2014-01-01). A round date, not a moment of a pump. */
    private const val FIXED_TIME = 378_691_200L

    /** The field of [bit] with values chosen by hand. The named values are the ones a case changes. */
    private fun fixedField(bit: Int, patch: Int = FIXED_PATCH, bolusFirst: Int = 0x81, bolusSteps: Int = 40, basalRate: Int = 20, reservoirSteps: Int = 2000): ByteArray =
        when (bit) {
            0    -> le(FIXED_TIME, 4)
            1    -> byteArrayOf(bolusFirst.toByte()) + le(bolusSteps.toLong(), 2)
            2    -> le(0x030201, 3)
            // Absolute temp basal, sequence 0x0102, started one hour after the round date, 10 steps given.
            3    -> byteArrayOf(6) + le(0x0102, 2) + le(patch.toLong(), 2) + le(FIXED_TIME + 3600, 4) + le((basalRate or (10 shl 12)).toLong(), 3)
            4    -> byteArrayOf(50)
            5    -> le(reservoirSteps.toLong(), 2)
            6    -> le(FIXED_TIME - 86400, 4)
            // 3.0 V and 2.75 V.
            7    -> le((0x600 or (0x580 shl 12)).toLong(), 3)
            8    -> le(0x0100, 2) + le(patch.toLong(), 2)
            9    -> ByteArray(4)
            10   -> le(86400, 4)
            11   -> le(0x0200, 2)
            12   -> ByteArray(5)
            13   -> le(1, 2)
            14   -> le(0x1000, 2)
            else -> ByteArray(2)
        }

    /** A status with values chosen by hand: the field mask, then the field of each bit of [mask]. */
    private fun fixedStatus(mask: Int, field: (Int) -> ByteArray = { fixedField(it) }): ByteArray {
        var bytes = le(mask.toLong(), 2)
        for (bit in 0..15) if (mask and (1 shl bit) != 0) bytes += field(bit)
        return bytes
    }

    /**
     * Notifications with values chosen by hand. Together they hold every field of the mask, a
     * bolus that runs and one that is done, each limit that the Kotlin code checks, a message
     * that is cut, and a storage field of another patch.
     */
    private val fixedNotifications: List<ByteArray> = listOf(
        // Basal, reservoir, auto status.
        byteArrayOf(32) + fixedStatus(0x4028),
        // Storage, CGM.
        byteArrayOf(32) + fixedStatus(0x1100),
        // A bolus that runs, reservoir, CGM.
        byteArrayOf(32) + fixedStatus(0x1022) { fixedField(it, bolusFirst = 0x01, bolusSteps = 3) },
        // A bolus that is done, reservoir, storage, CGM.
        byteArrayOf(32) + fixedStatus(0x1122),
        // Suspended by the hourly limit; the message ends inside its fields.
        (byteArrayOf(67) + fixedStatus(0x4329)).copyOf(20),
        // A bolus of more than 50 U, at the limit and far over it.
        byteArrayOf(32) + fixedStatus(0x1122) { fixedField(it, bolusSteps = 1001) },
        byteArrayOf(32) + fixedStatus(0x1122) { fixedField(it, bolusSteps = 0x8000) },
        // The most that the reservoir may tell: 400 U.
        byteArrayOf(32) + fixedStatus(0x4028) { fixedField(it, reservoirSteps = 8000) },
        // A basal rate of more than 40 U/h.
        byteArrayOf(32) + fixedStatus(0x4028) { fixedField(it, basalRate = 801) },
        // A reservoir of more than 400 U.
        byteArrayOf(32) + fixedStatus(0x1022) { fixedField(it, reservoirSteps = 8001) },
        // A storage field of the patch 0x1235.
        byteArrayOf(32) + fixedStatus(0x1122) { fixedField(it, patch = FIXED_PATCH + 1) },
        // Every field.
        byteArrayOf(32) + fixedStatus(0xFFFF),
    )

    /** The answer of synchronize with values chosen by hand: sequence number 1, response code 0. */
    private fun fixedSyncAnswer(state: Int, status: ByteArray): ByteArray =
        byteArrayOf((7 + status.size + 1).toByte(), 3, 1, 0, 0, 0, state.toByte()) + status

    private fun patchIdFor(random: SplitMix64): Long = when (random.below(3)) {
        0    -> 0L
        else -> random.between(1, 65535).toLong()
    }

    // ---- the cases ----

    private fun statusCases(): List<String> {
        val random = SplitMix64(seed = 301L)
        val cases = mutableListOf<String>()

        // Each field alone.
        for (bit in 0..15) repeat(3) {
            val patchId = patchIdFor(random)
            cases += statusCase("single", patchId, status(random, 1 shl bit, patchId))
        }
        // No field, and all fields.
        cases += statusCase("all", 0, le(0, 2))
        repeat(6) {
            val patchId = patchIdFor(random)
            cases += statusCase("all", patchId, status(random, 0xFFFF, patchId))
        }
        // Any mask.
        repeat(200) {
            val patchId = patchIdFor(random)
            cases += statusCase("mixed", patchId, status(random, (random.next() and 0xFFFF).toInt(), patchId))
        }
        // More bytes than the mask needs.
        repeat(12) {
            val patchId = patchIdFor(random)
            cases += statusCase("extra", patchId, status(random, (random.next() and 0xFFFF).toInt(), patchId) + random.bytes(random.between(1, 6)))
        }
        cases += statusCase("extra", 0, le(0, 2) + random.bytes(3))
        // Fewer bytes than the mask needs. Under 2 bytes there is no mask at all.
        cases += statusCase("short", 0, ByteArray(0))
        cases += statusCase("short", 0, byteArrayOf(1))
        for (mask in listOf(0x0001, 0x0008, 0x0010, 0x8000, 0xFFFF)) cases += statusCase("short", 0, le(mask.toLong(), 2))
        repeat(40) {
            val patchId = patchIdFor(random)
            val mask = 1 + random.below(0xFFFF)
            val full = status(random, mask, patchId)
            cases += statusCase("short", patchId, full.copyOf(random.between(2, full.size - 1)))
        }
        for (mask in listOf(0x0002, 0x0008, 0x0020, 0x0100, 0x012A)) {
            val full = status(random, mask, 0)
            cases += statusCase("short", 0, full.copyOf(full.size - 1))
        }

        // The three limits that the Kotlin code checks.
        for (steps in listOf(0, 999, 1000, 1001, 1002, 32767, 32768, 65535)) {
            cases += statusCase("limit", 0, status(random, 0x0002, 0) { _, _ -> bolusField(steps) })
        }
        for (rate in listOf(0, 799, 800, 801, 802, 2048, 4095)) {
            cases += statusCase("limit", 0, status(random, 0x0008, 0) { _, _ -> basalField(random, 1, 7, rate) })
        }
        for (steps in listOf(0, 7999, 8000, 8001, 8002, 32768, 65535)) {
            cases += statusCase("limit", 0, status(random, 0x0020, 0) { _, _ -> le(steps.toLong(), 2) })
        }

        // The patch id. A message holds 2 bytes, so an id over 65535 or under 0 never matches.
        for (known in listOf(0L, 14L, 15L, 65535L, 65536L + 14, 70000L, -1L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            cases += statusCase("patch_id", known, status(random, 0x0008, 0) { _, _ -> basalField(random, 6, 14, 17) })
            cases += statusCase("patch_id", known, status(random, 0x0100, 0) { _, _ -> random.bytes(2) + le(14, 2) })
            cases += statusCase("patch_id", known, status(random, 0x0108, 0) { bit, _ -> if (bit == 3) basalField(random, 6, 14, 17) else random.bytes(2) + le(14, 2) })
        }
        // The basal field is of the known patch and the storage field is not, and the other way.
        cases += statusCase("patch_id", 14, status(random, 0x0108, 0) { bit, _ -> if (bit == 3) basalField(random, 6, 14, 17) else random.bytes(2) + le(99, 2) })
        cases += statusCase("patch_id", 14, status(random, 0x0108, 0) { bit, _ -> if (bit == 3) basalField(random, 6, 98, 17) else random.bytes(2) + le(14, 2) })
        cases += statusCase("patch_id", 14, status(random, 0x0108, 0) { bit, _ -> if (bit == 3) basalField(random, 6, 98, 17) else random.bytes(2) + le(99, 2) })

        // Two faults in one message: the first check of the Kotlin code tells the reason.
        cases += statusCase("order", 0, status(random, 0x0022, 0) { bit, _ -> if (bit == 1) bolusField(1001) else le(8001, 2) })
        cases += statusCase("order", 14, status(random, 0x000A, 14) { bit, _ -> if (bit == 1) bolusField(1001) else basalField(random, 1, 15, 801) })
        cases += statusCase("order", 14, status(random, 0x0008, 14) { _, _ -> basalField(random, 1, 15, 801) })
        cases += statusCase("order", 14, status(random, 0x0028, 14) { bit, _ -> if (bit == 3) basalField(random, 1, 14, 801) else le(8001, 2) })
        cases += statusCase("order", 14, status(random, 0x0120, 14) { bit, _ -> if (bit == 5) le(8001, 2) else random.bytes(2) + le(15, 2) })
        // A fault in a field and a message that is too short: the length is checked first.
        cases += statusCase("order", 0, (status(random, 0x0022, 0) { bit, _ -> if (bit == 1) bolusField(1001) else le(8001, 2) }).copyOf(6))

        // A basal type that is not in the list: the Kotlin code throws. With another fault in the
        // same message it gives false, because the checks come before the reading.
        // 41 is the last type of the list.
        cases += statusCase("limit", 0, status(random, 0x0008, 0) { _, _ -> basalField(random, 41, 7, 17) })
        for (type in listOf(42, 43, 100, 128, 255)) {
            cases += statusCase("bad_basal_type", 0, status(random, 0x0008, 0) { _, _ -> basalField(random, type, 7, 17) })
            cases += statusCase("bad_basal_type", 0, status(random, 0x002B, 0) { bit, bytes -> if (bit == 3) basalField(random, type, 7, 17) else bytes })
        }
        cases += statusCase("bad_basal_type", 0, status(random, 0x0028, 0) { bit, _ -> if (bit == 3) basalField(random, 99, 7, 17) else le(8001, 2) })
        cases += statusCase("bad_basal_type", 0, status(random, 0x0008, 0) { _, _ -> basalField(random, 99, 7, 801) })

        // Every alarm flag alone, none, and all.
        for (flags in listOf(0, 0xFFFF) + (0..15).map { 1 shl it }) {
            cases += statusCase("alarm", 0, status(random, 0x0200, 0) { _, _ -> le(flags.toLong(), 2) + random.bytes(2) })
        }

        // Every value of the first byte of the bolus field: the low 7 bits are the type, the high
        // bit says that the bolus is done.
        for (first in 0..255) cases += statusCase("bolus_type", 0, fixedStatus(0x0002) { fixedField(it, bolusFirst = first) })

        // Any bytes.
        repeat(80) { cases += statusCase("random", patchIdFor(random), random.bytes(random.below(41))) }
        return cases
    }

    private val pumpStates = MedtrumPumpState.entries.map { it.state }

    private fun notificationCases(): List<String> {
        val random = SplitMix64(seed = 302L)
        val cases = mutableListOf<String>()

        cases += notificationCase("state_only", 0, ByteArray(0))
        // Every value of the state byte, alone.
        for (byte in 0..255) cases += notificationCase(if (stateOrNull(byte.toByte()) == null) "bad_state" else "state_only", 0, byteArrayOf(byte.toByte()))
        // 2 and 3 bytes: a field mask with no field byte after it is not read, whatever it says.
        for (rest in listOf(byteArrayOf(0), byteArrayOf(0, 0), byteArrayOf(1, 0), byteArrayOf(-1, -1), byteArrayOf(8))) {
            cases += notificationCase("state_only", 0, byteArrayOf(32) + rest)
        }
        // 4 bytes: the mask is read. An empty mask with one more byte is good, a mask with a field is too short.
        cases += notificationCase("mixed", 0, byteArrayOf(32, 0, 0, 0))
        cases += notificationCase("short", 0, byteArrayOf(32, 1, 0, 0))
        cases += notificationCase("single", 0, byteArrayOf(32, 16, 0, 77))

        // A state that is not in the list, with good fields after it.
        for (byte in listOf(7, 31, 34, 127, 129, 255)) {
            cases += notificationCase("bad_state", 0, byteArrayOf(byte.toByte()) + status(random, 0x0020, 0))
        }
        // Every state with any fields.
        for (state in pumpStates) repeat(5) {
            val patchId = patchIdFor(random)
            cases += notificationCase("mixed", patchId, byteArrayOf(state) + status(random, 1 + random.below(0xFFFF), patchId))
        }
        repeat(20) {
            // Bit 0 is always set, so that the message has at least 7 bytes and every cut is too short.
            val full = byteArrayOf(random.pick(pumpStates)) + status(random, random.below(0x10000) or 0x0001, 0)
            cases += notificationCase("short", 0, full.copyOf(random.between(4, full.size - 1)))
        }
        for (type in listOf(42, 255)) {
            cases += notificationCase("bad_basal_type", 0, byteArrayOf(32) + status(random, 0x000B, 0) { bit, bytes -> if (bit == 3) basalField(random, type, 7, 17) else bytes })
        }
        cases += notificationCase("limit", 0, byteArrayOf(32) + status(random, 0x0002, 0) { _, _ -> bolusField(1001) })
        cases += notificationCase("patch_id", 14, byteArrayOf(32) + status(random, 0x0100, 0) { _, _ -> random.bytes(2) + le(15, 2) })

        // The messages with values chosen by hand, without a known patch and with the patch of these messages.
        for (message in fixedNotifications) for (patchId in listOf(0L, FIXED_PATCH.toLong())) cases += notificationCase("fixed", patchId, message)

        repeat(80) {
            val message = random.bytes(random.between(1, 40))
            if (random.below(4) != 0) message[0] = random.pick(pumpStates)
            cases += notificationCase("random", patchIdFor(random), message)
        }
        return cases
    }

    /** The answer of synchronize: the head of every answer, the pump state, the field mask, the fields. */
    private fun syncAnswer(random: SplitMix64, responseCode: Int, state: Byte, status: ByteArray): ByteArray =
        MedtrumCoreVectorsP2.answer(random, 3, responseCode, byteArrayOf(state) + status)

    private fun synchronizeCases(): List<String> {
        val random = SplitMix64(seed = 303L)
        val cases = mutableListOf<String>()

        // Without an extended bolus field.
        for (state in pumpStates) repeat(2) {
            val patchId = patchIdFor(random)
            val mask = (random.next() and 0xFFFB).toInt()
            cases += synchronizeCase("mixed", patchId, syncAnswer(random, 0, state, status(random, mask, patchId)))
        }
        cases += synchronizeCase("all", 0, syncAnswer(random, 0, 32, status(random, 0xFFFB, 0)))
        // No field at all: 9 bytes are not enough for the Kotlin code, 10 are.
        cases += synchronizeCase("base", 0, syncAnswer(random, 0, 32, le(0, 2)))
        cases += synchronizeCase("mixed", 0, syncAnswer(random, 0, 32, le(0, 2) + byteArrayOf(0)))

        // With an extended bolus field: the Kotlin code takes its 3 bytes out before it reads the rest.
        for (mask in listOf(0x0004, 0x0005, 0x0006, 0x0007, 0x000C, 0x000F, 0x0024, 0xFFFF, 0xFFFC)) repeat(3) {
            val patchId = patchIdFor(random)
            cases += synchronizeCase("ext_bolus", patchId, syncAnswer(random, 0, 32, status(random, mask, patchId)))
        }
        repeat(40) {
            val patchId = patchIdFor(random)
            val mask = (random.next() and 0xFFFF).toInt() or 0x0004
            cases += synchronizeCase("ext_bolus", patchId, syncAnswer(random, 0, random.pick(pumpStates), status(random, mask, patchId)))
        }
        // The message ends before or inside the extended bolus field: the Kotlin code throws. It ends
        // after it and before the end of the next field: false.
        for (mask in listOf(0x0004, 0x0007, 0x0024)) {
            val full = syncAnswer(random, 0, 32, status(random, mask, 0))
            for (length in 10 until full.size) cases += synchronizeCase("ext_bolus", 0, full.copyOf(length))
        }

        // Fewer bytes than the mask needs.
        repeat(30) {
            // Bit 0 is always set, so that the message has at least 13 bytes and every cut is too short.
            val mask = (random.below(0x10000) and 0xFFFB) or 0x0001
            val full = syncAnswer(random, 0, random.pick(pumpStates), status(random, mask, 0))
            cases += synchronizeCase("short", 0, full.copyOf(random.between(10, full.size - 1)))
        }

        // The checks of every answer.
        val good = syncAnswer(random, 0, 32, status(random, 0x0020, 0))
        for (length in 0..9) cases += synchronizeCase("base", 0, good.copyOf(length))
        cases += synchronizeCase("base", 0, good.copyOf().also { it[1] = 4 })
        cases += synchronizeCase("base", 0, syncAnswer(random, 16384, 32, status(random, 0x0020, 0)))
        cases += synchronizeCase("base", 0, syncAnswer(random, 16384, 32, ByteArray(0)).copyOf(6))
        for (code in listOf(1, 255, 256, 16385, 65535)) cases += synchronizeCase("base", 0, syncAnswer(random, code, 32, status(random, 0x0020, 0)))

        // A pump state that is not in the list.
        for (byte in listOf(7, 31, 34, 127, 129, 255)) cases += synchronizeCase("bad_state", 0, syncAnswer(random, 0, byte.toByte(), status(random, 0x0020, 0)))

        // Faults in the fields.
        cases += synchronizeCase("limit", 0, syncAnswer(random, 0, 32, status(random, 0x0002, 0) { _, _ -> bolusField(1001) }))
        cases += synchronizeCase("limit", 0, syncAnswer(random, 0, 32, status(random, 0x0020, 0) { _, _ -> le(8001, 2) }))
        cases += synchronizeCase("limit", 0, syncAnswer(random, 0, 32, status(random, 0x0008, 0) { _, _ -> basalField(random, 1, 7, 801) }))
        cases += synchronizeCase("patch_id", 14, syncAnswer(random, 0, 32, status(random, 0x0008, 0) { _, _ -> basalField(random, 1, 15, 17) }))
        cases += synchronizeCase("patch_id", 14, syncAnswer(random, 0, 32, status(random, 0x0100, 0) { _, _ -> random.bytes(2) + le(15, 2) }))
        cases += synchronizeCase("patch_id", 14, syncAnswer(random, 0, 32, status(random, 0x010C, 14)))
        for (type in listOf(42, 255)) {
            cases += synchronizeCase("bad_basal_type", 0, syncAnswer(random, 0, 32, status(random, 0x0008, 0) { _, _ -> basalField(random, type, 7, 17) }))
            cases += synchronizeCase("bad_basal_type", 0, syncAnswer(random, 0, 32, status(random, 0x000F, 0) { bit, bytes -> if (bit == 3) basalField(random, type, 7, 17) else bytes }))
        }

        // Answers with values chosen by hand. 0x0FCE and 0x0DEE both hold an extended bolus field.
        val fixedAnswers = listOf(
            // Pump state IDLE: bolus, extended bolus, basal, start time, battery, storage, alarm, age, magneto.
            fixedSyncAnswer(1, fixedStatus(0x0FCE)),
            // The same answer cut after its field mask: 9 bytes are not enough.
            fixedSyncAnswer(1, fixedStatus(0x0FCE)).copyOf(9),
            // Pump state ACTIVE: bolus, extended bolus, basal, reservoir, start time, battery, storage, age, magneto.
            fixedSyncAnswer(32, fixedStatus(0x0DEE)),
            // A basal field and a storage field of the patch 0x1235.
            fixedSyncAnswer(32, fixedStatus(0x0FCE) { fixedField(it, patch = FIXED_PATCH + 1) }),
        )
        for (message in fixedAnswers) for (patchId in listOf(0L, FIXED_PATCH.toLong())) cases += synchronizeCase("fixed", patchId, message)

        repeat(60) {
            val message = random.bytes(random.between(7, 60))
            message[1] = 3
            message[4] = 0
            message[5] = 0
            if (random.below(4) != 0) message[6] = random.pick(pumpStates)
            cases += synchronizeCase("random", patchIdFor(random), message)
        }
        return cases
    }
}
