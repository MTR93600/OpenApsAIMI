package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.MedtrumBasalRecord
import app.aaps.pump.medtrum.comm.MedtrumBolusRecord
import app.aaps.pump.medtrum.comm.MedtrumLogger
import app.aaps.pump.medtrum.comm.MedtrumRecordSync
import app.aaps.pump.medtrum.comm.MedtrumTddRecord
import app.aaps.pump.medtrum.comm.ReadDataPacket
import app.aaps.pump.medtrum.comm.WriteCommandPackets
import app.aaps.pump.medtrum.session.MedtrumBleCallback
import app.aaps.pump.medtrum.session.MedtrumBleTransport
import app.aaps.pump.medtrum.session.MedtrumClock
import app.aaps.pump.medtrum.session.MedtrumSession
import app.aaps.pump.medtrum.session.MedtrumSessionState
import app.aaps.pump.medtrum.util.MedtrumTimeUtil
import kotlin.concurrent.Volatile
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * Plays the transcript file of the Rust patch emulator (`rust/aimi-ml/medtrum-emu`, slice P6)
 * into the real [MedtrumSession].
 *
 * The file is written by the Rust test `tests/transcript.rs`: the Rust driver core talks to the
 * Rust emulator, scenario by scenario, and every packet is written down. This test does each
 * scenario again with the Kotlin session over a transport that reads the file.
 *
 * What is compared:
 * - each packet that the session writes (cut by the real [WriteCommandPackets]) must be the next
 *   `w` line of the file;
 * - each call must give the result of its `call` line;
 * - each history record that the real `GetRecordPacket` hands on must be the next `record` line,
 *   which the Rust side wrote from what the emulated patch holds; for a `passed` line (a record
 *   of a kind that the reader passes over) the session must hand on nothing;
 * - at each `state` line the named values of the session state must be the values that the
 *   emulated patch holds. Only the named values are compared, at these lines and nowhere else;
 * - at each `differs` line (`name=<patch>/<driver>`) the session state must hold the second
 *   value, the one that the Rust driver core holds;
 * - a notification with a `refused` line after it must be refused by the real
 *   `NotificationPacket` with its message "Incorrect message length", and no other notification
 *   may be.
 *
 * What the session gets: the `i` lines through the real [ReadDataPacket] as answers, the `n`
 * lines as notifications, an `x` line as a link that dropped. The emulator follows field logs of
 * real patches where they show a shape. For some of these shapes the file has `refused`, `passed`
 * and `differs` lines, on which the two sides must agree as on every other line.
 *
 * What is not compared: values that the session state does not hold (what a basal gave so far,
 * the settings of the patch, the answer of get device type), the alarm parameter, the time that
 * the patch told in get time, and the state between two `state` lines.
 *
 * So one file shows three things that agree at these points: the Rust driver core, the Kotlin
 * session and the emulator. It shows nothing about a real patch: the patch side of the file is an
 * emulator.
 *
 * ## The order of things, and the waits
 *
 * The session waits for an answer with a time limit (30, 60 or 120 seconds). This test runs in
 * virtual time. While a call of the session waits, the lines that the file holds for that time are
 * handed over at their moment, in the order of the file, before the time limit of the session can
 * run out. So a notification that came during the wait for an answer that never came reaches the
 * session during that wait, as on the Rust side. An answer comes a moment after its command, and
 * the answer of get record can come packet by packet with a notification between two packets.
 *
 * The handshake (`connect`) is the one exception: it runs on the scope of the session in real
 * time. What the patch tells at the start of a link is handed over before the session is told
 * that the link is up, so it comes before the first packet of authorize. After each packet that
 * the handshake writes, the lines up to its answer are handed over at once, and the clock of the
 * replay is set from the `t` lines among them.
 *
 * The lengths of the waits are not checked here. The Rust test driver copies them by hand from the
 * session (the three time limits, the 20 seconds without bolus progress, the length of a bolus),
 * and a different number in the session would not fail this test as long as each call still gives
 * the result of the file.
 *
 * Two rules of the transports are copied here, because shared test code cannot reach them: the
 * command counter `(n + 1) % 256`, and the joining of answer packets of
 * `MedtrumBleTransportImpl.handleIndication`.
 */
class MedtrumEmuTranscriptTest {

    @Test
    fun theKotlinSessionPlaysEveryScenarioOfTheEmulator() = runTest {
        val cases = readMedtrumCoreVectorFile(FILE_PATH).lines().filter { it.isNotBlank() && !it.startsWith("#") }
        val counts = cases.groupingBy { it.substringBefore(' ') }.eachCount()
        println("Medtrum emulator transcript $FILE_PATH: ${cases.size} lines, $counts")
        // The file must be the full one: a file cut short would still replay without an error.
        assertEquals(EXPECTED_COUNTS, counts, "the number of lines of each kind in $FILE_PATH")

        val starts = cases.indices.filter { cases[it].startsWith("scenario ") }
        assertEquals(0, starts.firstOrNull(), "the file starts with a scenario")
        var values = 0
        var differences = 0
        var records = 0
        var passed = 0
        var refused = 0
        var inWaits = 0
        for ((number, start) in starts.withIndex()) {
            val end = starts.getOrElse(number + 1) { cases.size }
            val replay = Replay(cases.subList(start, end))
            replay.run()
            values += replay.comparedValues
            differences += replay.comparedDifferences
            records += replay.comparedRecords
            passed += replay.passedRecords
            refused += replay.refusedNotifications
            inWaits += replay.handedOverInWaits
        }
        println(
            "Medtrum emulator transcript: ${starts.size} scenarios played, $values state values, $differences expected differences " +
                "and $records records compared, $passed records passed over, $refused notifications refused, " +
                "$inWaits lines handed over while a call waited"
        )
        assertEquals(EXPECTED_STATE_VALUES, values, "the number of state values that were compared")
        assertEquals(EXPECTED_DIFFERENCES, differences, "the number of expected differences that were compared")
        assertEquals(counts["record"], records, "every record line was compared")
        assertEquals(counts["passed"], passed, "every passed line was played")
        assertEquals(counts["refused"], refused, "every refused line was played")
        assertTrue(inWaits > 0, "no line was handed over while a call waited")
    }

    /** A clock that the replay sets. The minute of the day is the one of the Rust test driver. */
    private class ReplayClock(@Volatile var now: Long, private val offsetMinutes: Int) : MedtrumClock {

        override fun nowMillis(): Long = now
        override fun minuteOfDay(millis: Long): Int = (((millis / 60_000 + offsetMinutes) % 1440 + 1440) % 1440).toInt()
        override fun utcOffsetMinutes(millis: Long): Int = offsetMinutes
    }

    /** Keeps the records that the real `GetRecordPacket` hands on, in the text of the file. */
    private class RecordedRecords : MedtrumRecordSync {

        val lines = ArrayDeque<String>()

        override fun syncBolusRecord(record: MedtrumBolusRecord, pumpSerialHex: String) {
            lines += "record bolus start=${record.timestamp} asked=${steps(record.normalAmount)} given=${steps(record.normalDelivered)}"
        }

        override fun syncBasalRecord(record: MedtrumBasalRecord, pumpSerialHex: String) {
            lines += "record basal seq=${record.basalSequence} type=${record.basalType.ordinal} rate=${steps(record.basalRate)} " +
                "start=${record.basalStartTime} end=${record.basalEndTime} reason=${record.basalEndReason?.ordinal ?: -1} " +
                "given=${steps(record.basalDelivered)} percent=${record.basalPercent}"
        }

        override fun syncTddRecord(record: MedtrumTddRecord, pumpSerialHex: String) {
            lines += "record tdd time=${record.timestamp} total=${bits(record.tdd.toFloat())} basal=${bits(record.basalTdd.toFloat())}"
        }
    }

    /** Counts the messages with which the real `NotificationPacket` refuses a status. */
    private class RefusalLog : MedtrumLogger {

        @Volatile
        var refusals = 0
            private set

        override fun debug(tag: String, message: String) = Unit
        override fun warn(tag: String, message: String) = Unit
        override fun error(tag: String, message: String) {
            if (message.startsWith(REFUSAL_MESSAGE)) refusals++
        }
    }

    /** One scenario: the lines of the file, and the session that must follow them. */
    private class Replay(private val lines: List<String>) : MedtrumBleTransport {

        private val header = lines[0].split(' ')
        private val name = header[1]
        private val values = header.drop(2).associate { it.substringBefore('=') to it.substringAfter('=').toLong() }
        private val start = values.getValue("start")
        private val clock = ReplayClock(start, values.getValue("tz").toInt())
        private val records = RecordedRecords()
        private val log = RefusalLog()
        private val state = MedtrumSessionState(log, clock).apply {
            pumpSN = values.getValue("serial")
            patchSessionToken = values.getValue("token")
        }
        private val session = MedtrumSession(
            transport = this,
            state = state,
            recordSync = records,
            logger = log,
            clock = clock,
            timeUtil = MedtrumTimeUtil(clock::nowMillis),
            timeZoneOffsetMinutes = { values.getValue("tz").toInt() },
            sleeper = { millis -> sleep(millis) },
        )

        /** The next line of the file. A handshake moves it from the thread of the session. */
        @Volatile
        private var at = 1

        /** True while a `connect` call runs: the handshake is played in real time. */
        @Volatile
        private var connecting = false

        /** Tells the wait of [whileThePatchGoesOn] that the session wrote its next command. */
        private val written = Channel<Unit>(Channel.CONFLATED)
        private var callback: MedtrumBleCallback? = null
        private var writeSequenceNumber = 0
        private var readPacket: ReadDataPacket? = null
        var comparedValues = 0
            private set
        var comparedDifferences = 0
            private set
        var comparedRecords = 0
            private set
        var passedRecords = 0
            private set

        @Volatile
        var refusedNotifications = 0
            private set

        /** Lines that reached the session while one of its calls waited for an answer. */
        var handedOverInWaits = 0
            private set

        private fun where(): String = "scenario $name, line ${at + 1} of the scenario"

        // ---- the transport ----

        override fun setCallback(callback: MedtrumBleCallback?) {
            this.callback = callback
        }

        override fun connect(from: String, deviceSN: Long): Boolean {
            // As the two transports at the start of a connection.
            writeSequenceNumber = 0
            readPacket = null
            // What the patch tells at the start of the link, before the first command.
            var more = deliverNext()
            while (more) more = deliverNext()
            callback?.onConnected()
            return true
        }

        override fun disconnect(from: String) {
            readPacket = null
            callback?.onDisconnected()
        }

        override fun sendMessage(message: ByteArray) {
            takeRecordLines()
            val packets = WriteCommandPackets(message, writeSequenceNumber)
            writeSequenceNumber = (writeSequenceNumber + 1) % 256
            while (true) {
                val packet = packets.getNextPacket() ?: break
                val line = lines.getOrNull(at) ?: fail("${where()}: the session writes ${hex(packet)} after the end of the scenario")
                assertEquals(line, "w ${hex(packet)}", "${where()}: the packet that the session writes")
                at++
            }
            // What the patch sends at once. In a handshake also what it sends up to the answer:
            // the handshake runs in real time, so the moments of the file are taken at once.
            while (true) {
                if (deliverNext()) continue
                val line = lines.getOrNull(at) ?: break
                if (!connecting || !line.startsWith("t ") || !anAnswerStillComes()) break
                at++
                if (timeOf(line) > clock.now) clock.now = timeOf(line)
            }
            written.trySend(Unit)
        }

        /** True when a packet of an answer comes before the next line that is not from the patch. */
        private fun anAnswerStillComes(): Boolean {
            var index = at
            while (true) {
                val line = lines.getOrNull(index) ?: return false
                if (line.startsWith("i ")) return true
                if (!line.startsWith("t ") && !line.startsWith("n ") && line != "refused") return false
                index++
            }
        }

        /** Hands the next line on when it is something that the patch sends. False when it is not. */
        private fun deliverNext(): Boolean {
            val line = lines.getOrNull(at) ?: return false
            when {
                line.startsWith("i ") -> {
                    at++
                    indication(unhex(line.substring(2)))
                }

                line.startsWith("n ") -> {
                    val expectRefusal = lines.getOrNull(at + 1) == "refused"
                    val place = where()
                    at += if (expectRefusal) 2 else 1
                    val before = log.refusals
                    callback?.onNotification(unhex(line.substring(2)))
                    val refusals = log.refusals - before
                    if (expectRefusal) {
                        assertEquals(1, refusals, "$place: the reader must refuse this notification with '$REFUSAL_MESSAGE'")
                        refusedNotifications++
                    } else {
                        assertEquals(0, refusals, "$place: the reader refused a notification that the Rust reader took")
                    }
                }

                line == "x"           -> {
                    at++
                    readPacket = null
                    callback?.onDisconnected()
                }

                else                  -> return false
            }
            return true
        }

        /** `MedtrumBleTransportImpl.handleIndication`, copied. */
        private fun indication(value: ByteArray) {
            val packet = readPacket?.also { it.addData(value) } ?: ReadDataPacket(value).also { readPacket = it }
            if (packet.allDataReceived()) {
                readPacket = null
                if (packet.failed()) callback?.onSendMessageError("ReadDataPacket failed", false)
                else callback?.onIndication(packet.getData())
            }
        }

        /**
         * Compares the records that the session handed on with the `record` lines that come now.
         * For a `passed` line the session must have handed on nothing: a record that it did hand
         * on would be compared with the next `record` line, or be left over at the end.
         */
        private fun takeRecordLines() {
            while (true) {
                val line = lines.getOrNull(at) ?: break
                if (line.startsWith("passed ")) {
                    assertTrue(records.lines.isEmpty(), "${where()}: the session handed on a record of a kind that the Rust reader passes over")
                    at++
                    passedRecords++
                } else if (line.startsWith("record ")) {
                    val got = records.lines.removeFirstOrNull() ?: fail("${where()}: the file holds a record that the session did not hand on")
                    assertEquals(line, got, "${where()}: the record that the session read")
                    at++
                    comparedRecords++
                } else {
                    break
                }
            }
        }

        // ---- the time ----

        private fun timeOf(line: String): Long = start + line.substring(2).toLong()

        /**
         * The wait of the session in a bolus. The clock goes on by [millis], and what the file
         * holds for that time is handed on at its moment. A stop that the test pressed while a
         * bolus runs is a `call stop_bolus` line inside the wait.
         */
        private suspend fun sleep(millis: Long) {
            val target = clock.now + millis
            while (true) {
                val line = lines.getOrNull(at) ?: break
                if (line.startsWith("t ")) {
                    if (timeOf(line) > target) break
                    at++
                    if (timeOf(line) > clock.now) clock.now = timeOf(line)
                } else if (line.startsWith("call stop_bolus")) {
                    at++
                    call(line)
                } else if (!deliverNext()) {
                    break
                }
            }
            if (target > clock.now) clock.now = target
        }

        /**
         * Runs [block], a call of the session. While the call waits for an answer, the lines of
         * the file are handed over at their moment: a `t` line is a wait in the virtual time of
         * the test, so it comes before a time limit of the session that ends later, and after
         * one that ends sooner. At a `w` line it waits until the session wrote that packet, so a
         * call that sends several commands (a record sync) gets the answer of each.
         */
        private suspend fun <T> whileThePatchGoesOn(block: suspend () -> T): T = coroutineScope {
            val patch = launch {
                while (true) {
                    val index = at
                    val line = lines.getOrNull(index) ?: break
                    if (line.startsWith("t ")) {
                        // A time before the clock of the replay is no wait at all.
                        delay((timeOf(line) - clock.now).coerceAtLeast(0))
                        if (at != index) break
                        at++
                        if (timeOf(line) > clock.now) clock.now = timeOf(line)
                    } else if (line.startsWith("record ") || line.startsWith("passed ")) {
                        // The session handed the record on while it took the answer.
                        takeRecordLines()
                    } else if (line.startsWith("w ")) {
                        written.receive()
                    } else if (deliverNext()) {
                        handedOverInWaits++
                    } else {
                        break
                    }
                }
            }
            try {
                block()
            } finally {
                patch.cancel()
            }
        }

        // ---- the scenario ----

        suspend fun run() {
            while (at < lines.size) {
                val line = lines[at]
                when {
                    line.startsWith("t ")      -> {
                        at++
                        if (timeOf(line) > clock.now) clock.now = timeOf(line)
                    }

                    line.startsWith("call ")   -> {
                        at++
                        call(line)
                    }

                    line.startsWith("state ")  -> {
                        at++
                        checkState(line)
                    }

                    line.startsWith("differs ") -> {
                        at++
                        checkDifferences(line)
                    }

                    line.startsWith("record ") || line.startsWith("passed ") -> takeRecordLines()

                    // Something that the patch sent between two calls.
                    deliverNext()              -> Unit
                    else                       -> fail("${where()}: a line that the test cannot play: $line")
                }
            }
            assertTrue(records.lines.isEmpty(), "scenario $name: the session handed on records that the file does not hold: ${records.lines}")
            session.close()
        }

        private suspend fun call(line: String) {
            val text = line.removePrefix("call ").substringBefore(" > ")
            val expected = if (line.contains(" > ")) line.substringAfter(" > ") else null
            val words = text.split(' ')
            val result: String? = when (words[0]) {
                // The handshake runs on the scope of the session, in real time. The test waits for
                // it on a real dispatcher, so that the virtual time of the test cannot run out.
                "connect"           -> {
                    connecting = true
                    try {
                        withContext(Dispatchers.Default) { session.connect("emulator transcript") }.toString()
                    } finally {
                        connecting = false
                    }
                }

                "disconnect"        -> {
                    session.disconnect("emulator transcript")
                    null
                }

                "token"             -> {
                    state.patchSessionToken = words[1].toLong()
                    null
                }

                "prime"             -> whileThePatchGoesOn { session.prime() }.toString()
                "activate"          -> whileThePatchGoesOn { session.activate(unhex(words[1])) }.toString()
                "user_settings"     -> whileThePatchGoesOn { session.setUserSettings() }.toString()
                "temp_basal"        -> whileThePatchGoesOn { session.setTempBasal(words[1].toInt() * STEP, words[2].toInt()) }.toString()
                "cancel_temp_basal" -> whileThePatchGoesOn { session.cancelTempBasal() }.toString()
                "profile"           -> whileThePatchGoesOn { session.updateBasalProfile(profilePairs(unhex(words[1]))) }.toString()
                "clear_alarm"       -> whileThePatchGoesOn { session.clearAlarm(words[1].toInt()) }.toString()
                "resume"            -> whileThePatchGoesOn { session.resumePump() }.toString()
                "sync_records"      -> whileThePatchGoesOn { session.syncRecords() }.toString()
                "deactivate"        -> whileThePatchGoesOn { session.deactivatePatch() }.toString()
                "bolus"             -> whileThePatchGoesOn { session.setBolus(words[1].toInt() * STEP) }.name
                "stop_bolus"        -> whileThePatchGoesOn { session.stopBolus() }.toString()
                else                -> fail("scenario $name: no call named ${words[0]}")
            }
            assertEquals(expected, result, "scenario $name: the result of the call '$text'")
        }

        /** The entries of profile bytes as (rate in U/h, start in seconds of the day) pairs. */
        private fun profilePairs(bytes: ByteArray): List<Pair<Double, Int>> =
            (0 until bytes[0].toInt()).map { index ->
                val at = 1 + 3 * index
                val value = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or ((bytes[at + 2].toInt() and 0xFF) shl 16)
                (value shr 12) * STEP to (value and 0xFFF) * 60
            }

        /** The three numbers of the software version as one number, -1 for no version. */
        private fun version(text: String): Long {
            val parts = text.split('.').mapNotNull { it.toLongOrNull() }
            return if (parts.size == 3) (parts[0] shl 16) or (parts[1] shl 8) or parts[2] else -1L
        }

        /** What the session state holds for the name of a `state` or `differs` line. */
        private fun held(key: String): Long = when (key) {
            "pump"        -> state.pumpState.state.toLong() and 0xFF
            "patch"       -> state.patchId
            "seq"         -> state.currentSequenceNumber.toLong()
            "synced"      -> state.syncedSequenceNumber.toLong()
            "reservoir"   -> steps(state.reservoir)
            "basal_type"  -> state.lastBasalType.ordinal.toLong()
            "basal_rate"  -> steps(state.lastBasalRate)
            "basal_seq"   -> state.lastBasalSequence.toLong()
            "basal_start" -> state.lastBasalStartTime
            "tbr"         -> if (state.tempBasalInProgress) 1L else 0L
            "bolus_done"  -> if (state.bolusDone) 1L else 0L
            "delivered"   -> steps(state.bolusAmountDelivered)
            "last_bolus"  -> state.lastBolusAmount?.let { steps(it) } ?: -1L
            "tz"          -> state.pumpTimeZoneOffset.toLong()
            "battery_a"   -> round(state.batteryVoltage_A * 512).toLong()
            "battery_b"   -> round(state.batteryVoltage_B * 512).toLong()
            "patch_start" -> state.patchStartTime
            "age"         -> state.patchAge
            "suspend"     -> state.suspendTime
            "prime"       -> state.primeProgress.toLong()
            "alarms"      -> state.activeAlarms.sumOf { 1L shl it.ordinal }
            "stop_seq"    -> state.lastStopSequence.toLong()
            "stop_patch"  -> state.lastStopPatchId
            "device"      -> state.deviceType.toLong()
            "sw"          -> version(state.swVersion)
            else          -> fail("scenario $name: no state value named $key")
        }

        private fun checkState(line: String) {
            for (part in line.removePrefix("state ").split(',')) {
                val key = part.substringBefore('=')
                val truth = part.substringAfter('=').toLong()
                assertEquals(truth, held(key), "${where()}: '$key' of the session state against the emulated patch")
                comparedValues++
            }
        }

        /**
         * A `differs` line, `name=<patch>/<driver>`: the session state must hold the second value,
         * the one that the Rust driver core holds.
         */
        private fun checkDifferences(line: String) {
            for (part in line.removePrefix("differs ").split(',')) {
                val key = part.substringBefore('=')
                val truth = part.substringAfter('=').substringBefore('/').toLong()
                val driver = part.substringAfter('/').toLong()
                assertNotEquals(truth, driver, "${where()}: '$key' is no difference in the file")
                assertEquals(driver, held(key), "${where()}: '$key' of the session state against the Rust driver core (the emulated patch holds $truth)")
                comparedDifferences++
            }
        }
    }

    private companion object {

        const val FILE_PATH = "src/commonTest/vectors/medtrum_emu_p6.txt"

        /** One pump step in units. */
        const val STEP = 0.05

        /** The same numbers are in `rust/aimi-ml/medtrum-emu/tests/transcript.rs`. */
        val EXPECTED_COUNTS = mapOf(
            "scenario" to 30,
            "t" to 1471,
            "call" to 174,
            "w" to 393,
            "i" to 517,
            "n" to 1075,
            "refused" to 3,
            "record" to 35,
            "passed" to 10,
            "state" to 91,
            "differs" to 9,
            "x" to 1,
        )

        /** The number of `name=value` pairs in the `state` lines of the file. */
        const val EXPECTED_STATE_VALUES = 371

        /** The number of `name=<patch>/<driver>` pairs in the `differs` lines of the file. */
        const val EXPECTED_DIFFERENCES = 32

        /** How the real `NotificationPacket` starts its message when it refuses a status. */
        const val REFUSAL_MESSAGE = "Incorrect message length"

        fun unhex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        fun steps(units: Double): Long = round(units / STEP).toLong()
    }
}
