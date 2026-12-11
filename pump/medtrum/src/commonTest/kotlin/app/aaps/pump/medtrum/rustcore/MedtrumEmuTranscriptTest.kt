package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.MedtrumLogger
import app.aaps.pump.medtrum.comm.ReadDataPacket
import app.aaps.pump.medtrum.comm.WriteCommandPackets
import app.aaps.pump.medtrum.session.MedtrumBleCallback
import app.aaps.pump.medtrum.session.MedtrumBleTransport
import app.aaps.pump.medtrum.session.MedtrumClock
import app.aaps.pump.medtrum.session.MedtrumSession
import app.aaps.pump.medtrum.session.MedtrumSessionState
import app.aaps.pump.medtrum.util.MedtrumTimeUtil
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * Plays the transcript file of the Rust patch emulator (`rust/aimi-ml/medtrum-emu`, slice P6)
 * into the real [MedtrumSession].
 *
 * The file is written by the Rust test `tests/transcript.rs`: the Rust driver core talks to the
 * Rust emulator, scenario by scenario, and every packet is written down. This test does each
 * scenario again with the Kotlin session over a transport that reads the file:
 * - each packet that the session writes (cut by the real [WriteCommandPackets]) must be the next
 *   `w` line of the file;
 * - the `i` lines go through the real [ReadDataPacket] and reach the session as answers, the
 *   `n` lines reach it as notifications, an `x` line drops the link;
 * - each call must give the result of its `call` line;
 * - at each `state` line the state of the session must hold what the emulated patch holds.
 *
 * So one file shows three things that agree: the Rust driver core, the Kotlin session and the
 * emulator. It shows nothing about a real patch: the patch side of the file is an emulator.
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
        var checks = 0
        for ((number, start) in starts.withIndex()) {
            val end = starts.getOrElse(number + 1) { cases.size }
            val replay = Replay(cases.subList(start, end))
            replay.run()
            checks += replay.checkedValues
        }
        println("Medtrum emulator transcript: ${starts.size} scenarios played, $checks state values compared")
        assertTrue(checks > 0)
    }

    /** A clock that the replay sets. The minute of the day is the one of the Rust test driver. */
    private class ReplayClock(var now: Long, private val offsetMinutes: Int) : MedtrumClock {

        override fun nowMillis(): Long = now
        override fun minuteOfDay(millis: Long): Int = (((millis / 60_000 + offsetMinutes) % 1440 + 1440) % 1440).toInt()
        override fun utcOffsetMinutes(millis: Long): Int = offsetMinutes
    }

    /** One scenario: the lines of the file, and the session that must follow them. */
    private class Replay(private val lines: List<String>) : MedtrumBleTransport {

        private val header = lines[0].split(' ')
        private val name = header[1]
        private val values = header.drop(2).associate { it.substringBefore('=') to it.substringAfter('=').toLong() }
        private val start = values.getValue("start")
        private val clock = ReplayClock(start, values.getValue("tz").toInt())
        private val state = MedtrumSessionState(MedtrumLogger.NO_OP, clock).apply {
            pumpSN = values.getValue("serial")
            patchSessionToken = values.getValue("token")
        }
        private val session = MedtrumSession(
            transport = this,
            state = state,
            clock = clock,
            timeUtil = MedtrumTimeUtil(clock::nowMillis),
            timeZoneOffsetMinutes = { values.getValue("tz").toInt() },
            sleeper = { millis -> sleep(millis) },
        )

        /** The next line of the file. */
        private var at = 1
        private var callback: MedtrumBleCallback? = null
        private var linkUp = false
        private var writeSequenceNumber = 0
        private var readPacket: ReadDataPacket? = null
        var checkedValues = 0
            private set

        private fun where(): String = "scenario $name, line ${at + 1} of the scenario"

        // ---- the transport ----

        override fun setCallback(callback: MedtrumBleCallback?) {
            this.callback = callback
        }

        override fun connect(from: String, deviceSN: Long): Boolean {
            // As the two transports at the start of a connection.
            linkUp = true
            writeSequenceNumber = 0
            readPacket = null
            callback?.onConnected()
            return true
        }

        override fun disconnect(from: String) {
            linkUp = false
            readPacket = null
            callback?.onDisconnected()
        }

        override fun sendMessage(message: ByteArray) {
            val packets = WriteCommandPackets(message, writeSequenceNumber)
            writeSequenceNumber = (writeSequenceNumber + 1) % 256
            while (true) {
                val packet = packets.getNextPacket() ?: break
                val line = lines.getOrNull(at) ?: fail("${where()}: the session writes ${hex(packet)} after the end of the scenario")
                assertEquals(line, "w ${hex(packet)}", "${where()}: the packet that the session writes")
                at++
            }
            // What the patch sends at once: the answer, and what it tells after it.
            while (deliverNext()) Unit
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
                    at++
                    callback?.onNotification(unhex(line.substring(2)))
                }

                line == "x"           -> {
                    at++
                    linkUp = false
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

        // ---- the time ----

        private fun timeOf(line: String): Long = start + line.substring(2).toLong()

        /**
         * The wait of the session. The clock goes on by [millis], and what the file holds for
         * that time is handed on at its moment. A stop that the test pressed while a bolus runs
         * is a `call stop_bolus` line inside the wait.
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

        // ---- the scenario ----

        suspend fun run() {
            while (at < lines.size) {
                val line = lines[at]
                when {
                    line.startsWith("t ")     -> {
                        at++
                        if (timeOf(line) > clock.now) clock.now = timeOf(line)
                    }

                    line.startsWith("call ")  -> {
                        at++
                        call(line)
                    }

                    line.startsWith("state ") -> {
                        at++
                        checkState(line)
                    }

                    // Something that the patch sent between two calls.
                    deliverNext()             -> Unit
                    else                      -> fail("${where()}: a line that the test cannot play: $line")
                }
            }
            session.close()
        }

        private suspend fun call(line: String) {
            val text = line.removePrefix("call ").substringBefore(" > ")
            val expected = if (line.contains(" > ")) line.substringAfter(" > ") else null
            val words = text.split(' ')
            val result: String? = when (words[0]) {
                // The handshake runs on the scope of the session, in real time. The test waits for
                // it on a real dispatcher, so that the virtual time of the test cannot run out.
                "connect"           -> withContext(Dispatchers.Default) { session.connect("emulator transcript") }.toString()

                "disconnect"        -> {
                    session.disconnect("emulator transcript")
                    null
                }

                "token"             -> {
                    state.patchSessionToken = words[1].toLong()
                    null
                }

                "prime"             -> session.prime().toString()
                "activate"          -> session.activate(unhex(words[1])).toString()
                "user_settings"     -> session.setUserSettings().toString()
                "temp_basal"        -> session.setTempBasal(words[1].toInt() * STEP, words[2].toInt()).toString()
                "cancel_temp_basal" -> session.cancelTempBasal().toString()
                "profile"           -> session.updateBasalProfile(profilePairs(unhex(words[1]))).toString()
                "clear_alarm"       -> session.clearAlarm(words[1].toInt()).toString()
                "resume"            -> session.resumePump().toString()
                "sync_records"      -> session.syncRecords().toString()
                "deactivate"        -> session.deactivatePatch().toString()
                "bolus"             -> session.setBolus(words[1].toInt() * STEP).name
                "stop_bolus"        -> session.stopBolus().toString()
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

        private fun steps(units: Double): Long = round(units / STEP).toLong()

        private fun checkState(line: String) {
            for (part in line.removePrefix("state ").split(',')) {
                val key = part.substringBefore('=')
                val truth = part.substringAfter('=').toLong()
                val held: Long = when (key) {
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
                    "battery_b"   -> round(state.batteryVoltage_B * 512).toLong()
                    "patch_start" -> state.patchStartTime
                    else          -> fail("scenario $name: no state value named $key")
                }
                assertEquals(truth, held, "${where()}: '$key' of the session state against the emulated patch")
                checkedValues++
            }
        }
    }

    private companion object {

        const val FILE_PATH = "src/commonTest/vectors/medtrum_emu_p6.txt"

        /** One pump step in units. */
        const val STEP = 0.05

        /** The same numbers are in `rust/aimi-ml/medtrum-emu/tests/transcript.rs`. */
        val EXPECTED_COUNTS = mapOf(
            "scenario" to 17,
            "t" to 235,
            "call" to 92,
            "w" to 206,
            "i" to 244,
            "n" to 230,
            "state" to 44,
            "x" to 1,
        )

        fun unhex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
