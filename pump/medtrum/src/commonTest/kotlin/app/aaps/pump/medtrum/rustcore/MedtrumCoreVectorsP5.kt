package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.MedtrumHandover
import app.aaps.pump.medtrum.comm.MedtrumBasalRecord
import app.aaps.pump.medtrum.comm.MedtrumBolusRecord
import app.aaps.pump.medtrum.comm.MedtrumLogger
import app.aaps.pump.medtrum.comm.MedtrumRecordSync
import app.aaps.pump.medtrum.comm.MedtrumTddRecord
import app.aaps.pump.medtrum.comm.WriteCommandPackets
import app.aaps.pump.medtrum.comm.enums.AlarmState
import app.aaps.pump.medtrum.comm.enums.BasalType
import app.aaps.pump.medtrum.comm.enums.MedtrumPumpState
import app.aaps.pump.medtrum.comm.packets.ActivatePacket
import app.aaps.pump.medtrum.comm.packets.AuthorizePacket
import app.aaps.pump.medtrum.comm.packets.CancelTempBasalPacket
import app.aaps.pump.medtrum.comm.packets.GetRecordPacket
import app.aaps.pump.medtrum.comm.packets.GetTimePacket
import app.aaps.pump.medtrum.comm.packets.NotificationPacket
import app.aaps.pump.medtrum.comm.packets.SetBasalProfilePacket
import app.aaps.pump.medtrum.comm.packets.SetBolusPacket
import app.aaps.pump.medtrum.comm.packets.SetTempBasalPacket
import app.aaps.pump.medtrum.comm.packets.SetTimeZonePacket
import app.aaps.pump.medtrum.comm.packets.StopPatchPacket
import app.aaps.pump.medtrum.comm.packets.SynchronizePacket
import app.aaps.pump.medtrum.session.MedtrumClock
import app.aaps.pump.medtrum.session.MedtrumSessionState
import app.aaps.pump.medtrum.util.MedtrumTimeUtil

/**
 * Slice P5 of the vector files: the pump state, the handover and the command counter, for the
 * Rust crate `rust/aimi-ml/medtrum-core`.
 *
 * The oracle is the real Kotlin code: one [MedtrumSessionState] per scenario, and the real
 * packet classes run over it, one step after the other. A clock that the generator sets, a
 * history sink that keeps what it is told ([OracleRecordSync]) and a logger that keeps the error
 * lines ([OracleLogger]) stand in for the app. After every step the generator prints what the
 * step changed in the state and what it told the app.
 *
 * Every message is made here, from values chosen by hand (a round date, the serial number
 * 0x0A0B0C0D, the patch id 0x1234) and from a generator with a fixed seed. No input comes from
 * a pump or from a person.
 *
 * One rule here is not run from Kotlin code but copied: the command counter of a link,
 * `(n + 1) % 256`. It lives in the two transports (`MedtrumBleTransportImpl`,
 * `IosMedtrumBleTransport`), which shared test code cannot reach. The packets of the `link`
 * lines are made by the real [WriteCommandPackets].
 *
 * The format is explained in the header of the file, see [header].
 */
internal object MedtrumCoreVectorsP5 {

    const val FILE_PATH = "src/commonTest/vectors/medtrum_core_p5.txt"

    /** The kind of one case line: its first two words. */
    fun kindOf(line: String): String = line.split(' ').take(2).joinToString(" ")

    fun fileLines(): List<String> {
        val cases = edgeCases() + randomCases() + rateCases() + linkCases() + limitCases()
        return header(cases) + cases
    }

    private fun header(cases: List<String>): List<String> = listOf(
        "# Medtrum driver core, slice P5: the pump state, the handover, the command counter. Vectors",
        "# shared by Kotlin and Rust.",
        "#",
        "# Written by the Kotlin test MedtrumCoreVectorsTest (pump/medtrum, commonTest) from the real",
        "# Kotlin code. Do not edit by hand. To write it again, run the test with the environment",
        "# variable ${MedtrumCoreVectors.WRITE_VARIABLE}=1; that run fails by design, run it again without the variable.",
        "# Read by MedtrumCoreVectorsTest (JVM, Android host, iOS simulator) and by",
        "# rust/aimi-ml/medtrum-core/tests/vectors_p5.rs. Both must match every line.",
        "#",
        "# The inputs are synthetic: built in the test from values chosen by hand (the time",
        "# 2026-01-01 00:00 UTC, the serial number 0x0A0B0C0D, the patch id 0x1234) and from a seeded",
        "# generator. No message, serial number, token, time or dose here was taken from a pump or",
        "# from a person.",
        "#",
        "# One case per line, fields separated by one space. Bytes are hex, with \"-\" for no bytes. A",
        "# Double is the 16 hex digits of its bits.",
        "#",
        "# step <event> <inputs> > <outcome> <told> <changes>",
        "#     One step of a scenario. The steps of a scenario follow each other on one",
        "#     MedtrumSessionState; \"step new\" starts a scenario with a new state.",
        "#     <told> is what the Kotlin code told the app during the step, in its order, separated",
        "#     by \",\", or \"-\":",
        "#       bolus_update                                onBolusUpdate was called",
        "#       basal_status:<type position>:<rate>:<start millis>:<profile rate now>",
        "#                                                   recordSync.syncBasalStatus was called",
        "#       basal_other_patch:<id>, stop_other_patch:<id>   the error line \"PatchId in status",
        "#                                                   update does not match current patchId!\"",
        "#       storage_other_patch:<id>                    the warning \"We got wrong patch id!\"",
        "#       new_patch:<start millis>                    recordSync.syncNewPatch was called",
        "#     <changes> is every value of the state that the step changed, as name=value separated",
        "#     by \",\", or \"-\". \"step new\" and \"step dump\" give every value. The names:",
        "#       serial device sw patch token patch_start seq synced profile tz pump primed alarms",
        "#       warning prime reservoir volt_a volt_b bolus_at bolus_units basal_type basal_rate",
        "#       basal_seq basal_patch basal_start basal_min stop_seq stop_patch suspend age pump_time",
        "#       progress_at progress_units progress_done tbr tbr_rate",
        "#     (pump: the state byte; alarms: one bit per AlarmState, by position; warning and",
        "#     basal_type: a position; sw, bolus_at, bolus_units: \"-\" when empty or null; tbr and",
        "#     tbr_rate: tempBasalInProgress and tempBasalAbsoluteRate.)",
        "#     The events, with their inputs and outcomes:",
        "#       new <label>, dump                           outcome ok",
        "#       serial <n>, token <n>, pump_state <byte>, alarm_add <position>,",
        "#       alarm_remove <position>, alarm_clear, reset_patch, basal_duration <n>",
        "#                                                   a value written as the driver does; ok",
        "#       notif <message> <now> <minute> <duration>   NotificationPacket.handleNotification:",
        "#                                                   ok, refused (the status gave false), throw",
        "#       sync <answer> <now> <minute> <duration>     SynchronizePacket.handleResponse:",
        "#                                                   ok, fail, wait, throw (wait also when the",
        "#                                                   status gave false)",
        "#       authorize <answer>, get_time <answer>, set_time_zone <offset> <answer>,",
        "#       activate <profile> <now> <answer> <minute> <duration>,",
        "#       set_basal_profile <profile> <answer> <minute> <duration>,",
        "#       set_temp_basal <answer> <minute> <duration>,",
        "#       cancel_temp_basal <answer> <minute> <duration>, stop_patch <answer>,",
        "#       record <answer> <should sync suspend> <minute> <duration>",
        "#                                                   handleResponse of the packet class: ok,",
        "#                                                   fail, wait, throw",
        "#       export                                      MedtrumHandover.export: ok with the",
        "#                                                   handover in place of <told>, or none",
        "#       import <handover>                           MedtrumHandover.import: ok, refused",
        "#       cmd_authorize, cmd_get_record <index>       getRequest of the packet class on the",
        "#                                                   state: ok with the bytes in place of <told>",
        "#     <now> is what the clock gives (millis), <minute> its minute of the day, <duration>",
        "#     what recordSync.syncBasalStatus gives back. <handover> is",
        "#       serial:device:sw:patch:token:patch_start:seq:synced:profile:tz:pump:bolus_at:bolus_units",
        "#     A notif or sync line with the outcome throw holds the Kotlin state at the point of the",
        "#     error. The Rust port returns an error there and keeps only the pump state byte, so its",
        "#     test does not expect suspend, the three progress values and bolus_update on such a",
        "#     line, and the generator starts a new scenario after it.",
        "#",
        "# rate <kind> <profile> <minute> > <rate | throw>",
        "#     MedtrumSessionState.getHourlyBasalFromMedtrumProfileArray with a clock that gives",
        "#     <minute> as the minute of the day.",
        "#",
        "# link new",
        "# link send <number> <command> > <command bytes> <packets>",
        "#     The commands of one link, in order. <number> is the sequence number that the command",
        "#     gets: 0 after \"link new\", then (n + 1) % 256, the rule of the two Kotlin transports",
        "#     (copied here, see MedtrumCoreVectorsP5). <packets> is what WriteCommandPackets gives,",
        "#     separated by \",\". <command> is a name and its numbers, separated by \":\":",
        "#       synchronize, get_time, cancel_temp_basal, set_bolus:<steps>,",
        "#       set_temp_basal:<rate steps>:<minutes>, get_record:<index>:<patch id>,",
        "#       set_basal_profile:<entries>:<seed>   (entry i starts at minute 30 * i with the rate",
        "#                                            (seed + 7 * i) % 400 steps)",
        "#",
        "# limit handover <field> <value> > <ok | refused>",
        "#     MedtrumHandover.import of a good handover with one field replaced by a value that the",
        "#     Rust port does not take. For actualBasalProfile and lastBolusAmount the Rust test gives",
        "#     the value to the crate, which must refuse it. For the other fields the type of the",
        "#     Rust field cannot hold the value, so no crate code runs: the Rust test only checks that",
        "#     the text does not parse as that type.",
        "#",
        countLine(cases, ::kindOf),
    )

    // ---- the oracle ----

    private const val BASAL_OTHER = "basal_other_patch"
    private const val STOP_OTHER = "stop_other_patch"
    private const val STORAGE_OTHER = "storage_other_patch"
    private const val STORAGE_LINE = "Last known sequence number: "

    /** The names of the values that a notif or sync line with the outcome throw may show as changed. */
    private val storedBeforeTheThrow = setOf("suspend", "progress_at", "progress_units", "progress_done")

    /** A clock that gives what the generator sets. */
    private class StepClock : MedtrumClock {

        var now = 0L
        var minute = 0

        override fun nowMillis(): Long = now
        override fun minuteOfDay(millis: Long): Int = minute
    }

    /** The history of the app: it keeps what it is told, and it answers what the generator sets. */
    private class OracleRecordSync(private val told: MutableList<String>) : MedtrumRecordSync {

        var duration = 0
        var shouldSyncSuspend = true

        override fun syncBolusRecord(record: MedtrumBolusRecord, pumpSerialHex: String) = Unit
        override fun syncBasalRecord(record: MedtrumBasalRecord, pumpSerialHex: String) = Unit
        override fun syncTddRecord(record: MedtrumTddRecord, pumpSerialHex: String) = Unit
        override fun shouldSyncPumpSuspend(basalEndTime: Long): Boolean = shouldSyncSuspend

        override fun syncBasalStatus(
            basalType: BasalType,
            basalRate: Double,
            basalStartTime: Long,
            baseBasalRate: Double,
            splitAtMidnightOf: Long?,
        ): Int {
            told += "basal_status:${basalType.ordinal}:${bits(basalRate)}:$basalStartTime:${bits(baseBasalRate)}"
            // The vectors compare the shared rule against the Rust core, which has no midnight split:
            // the caller's half of that rule is pinned by MedtrumPumpSyncHistoryTest instead.
            return duration
        }

        override fun syncNewPatch(newStartTime: Long) {
            told += "new_patch:$newStartTime"
        }
    }

    /** Keeps every log line, and tells the three lines about a patch id that does not match. */
    private class OracleLogger(private val told: MutableList<String>) : MedtrumLogger {

        val lines = mutableListOf<String>()

        override fun debug(tag: String, message: String) {
            lines += message
        }

        override fun error(tag: String, message: String) {
            lines += message
            if (message.startsWith("handleBasalStatusUpdate: PatchId in status update does not match")) told += BASAL_OTHER
            if (message.startsWith("handleStopStatusUpdate: PatchId in status update does not match")) told += STOP_OTHER
        }

        override fun warn(tag: String, message: String) {
            lines += message
            if (message.contains("We got wrong patch id!")) told += STORAGE_OTHER
        }

        fun has(key: String): Boolean = lines.any { it.contains(key) }
    }

    /** The values of a handover. [sw] is empty for no version; [pump] is the state byte, 0 to 255. */
    private class Pairing(
        val serial: Long,
        val device: Int,
        val sw: String,
        val patch: Long,
        val token: Long,
        val patchStart: Long,
        val sequence: Int,
        val synced: Int,
        val profile: ByteArray,
        val timeZone: Int,
        val pump: Int,
        val bolusAt: Long?,
        val bolusUnits: Double?,
    ) {

        fun text(): String = listOf(
            serial, device, sw.ifEmpty { "-" }, patch, token, patchStart, sequence, synced, hex(profile), timeZone, pump,
            bolusAt ?: "-", bolusUnits?.let { bits(it) } ?: "-",
        ).joinToString(":")
    }

    private fun stateOrNull(byte: Int): MedtrumPumpState? = try {
        MedtrumPumpState.fromByte(byte.toByte())
    } catch (_: Exception) {
        null
    }

    /** One pump state object and the fakes around it. Each function runs one step and gives its line. */
    private class Oracle {

        private val clock = StepClock()
        private val told = mutableListOf<String>()
        private val logger = OracleLogger(told)
        private val sync = OracleRecordSync(told)
        private val timeUtil = MedtrumTimeUtil()

        var state: MedtrumSessionState = fresh()
            private set

        /** True after a notif or sync step with the outcome throw that shows one of [storedBeforeTheThrow]. */
        var partlyWritten = false
            private set

        private fun fresh(): MedtrumSessionState = MedtrumSessionState(logger, clock).also {
            it.recordSync = sync
            it.onBolusUpdate = { told += "bolus_update" }
        }

        private fun flag(value: Boolean): String = if (value) "1" else "0"

        private fun values(): Map<String, String> {
            val s = state
            return linkedMapOf(
                "serial" to s.pumpSN.toString(),
                "device" to s.deviceType.toString(),
                "sw" to s.swVersion.ifEmpty { "-" },
                "patch" to s.patchId.toString(),
                "token" to s.patchSessionToken.toString(),
                "patch_start" to s.patchStartTime.toString(),
                "seq" to s.currentSequenceNumber.toString(),
                "synced" to s.syncedSequenceNumber.toString(),
                "profile" to hex(s.actualBasalProfile),
                "tz" to s.pumpTimeZoneOffset.toString(),
                "pump" to (s.pumpState.state.toInt() and 0xFF).toString(),
                "primed" to flag(s.patchPrimed),
                "alarms" to s.activeAlarms.sumOf { 1 shl it.ordinal }.toString(),
                "warning" to s.pumpWarning.ordinal.toString(),
                "prime" to s.primeProgress.toString(),
                "reservoir" to bits(s.reservoir),
                "volt_a" to bits(s.batteryVoltage_A),
                "volt_b" to bits(s.batteryVoltage_B),
                "bolus_at" to (s.lastBolusTime?.toString() ?: "-"),
                "bolus_units" to (s.lastBolusAmount?.let { bits(it) } ?: "-"),
                "basal_type" to s.lastBasalType.ordinal.toString(),
                "basal_rate" to bits(s.lastBasalRate),
                "basal_seq" to s.lastBasalSequence.toString(),
                "basal_patch" to s.lastBasalPatchId.toString(),
                "basal_start" to s.lastBasalStartTime.toString(),
                "basal_min" to s.lastBasalDuration.toString(),
                "stop_seq" to s.lastStopSequence.toString(),
                "stop_patch" to s.lastStopPatchId.toString(),
                "suspend" to s.suspendTime.toString(),
                "age" to s.patchAge.toString(),
                "pump_time" to s.lastTimeReceivedFromPump.toString(),
                "progress_at" to s.bolusProgressLastTimeStamp.toString(),
                "progress_units" to bits(s.bolusAmountDelivered),
                "progress_done" to flag(s.bolusDone),
                "tbr" to flag(s.tempBasalInProgress),
                "tbr_rate" to bits(s.tempBasalAbsoluteRate),
            )
        }

        /** The patch id that a line about a wrong patch id is about. The log line does not hold it. */
        private fun withPatchId(entry: String): String = when (entry) {
            BASAL_OTHER   -> "$entry:${state.lastBasalPatchId}"
            STOP_OTHER    -> "$entry:${state.lastStopPatchId}"
            STORAGE_OTHER -> "$entry:${logger.lines.single { it.startsWith(STORAGE_LINE) }.substringAfter(", patch id: ")}"
            else          -> entry
        }

        /**
         * Runs one step. [run] gives the outcome and, for a step that prints something else than
         * what the app was told, that text.
         */
        private fun step(event: String, inputs: List<Any>, all: Boolean = false, inStatus: Boolean = false, run: () -> Pair<String, String?>): String {
            val before = values()
            told.clear()
            logger.lines.clear()
            val (outcome, text) = run()
            val after = values()
            val changed = after.filter { (name, value) -> all || before[name] != value }
            partlyWritten = outcome == "throw" && changed.keys.any { it in storedBeforeTheThrow }
            // The Rust test expects no change on a line with the outcome throw, but for the
            // values named above on a notif or sync line. This stops the generator if a line
            // would show more.
            if (outcome == "throw" && !inStatus) check(changed.isEmpty() && told.isEmpty()) { "$event threw after it stored $changed and told $told" }
            if (outcome == "throw") check((changed.keys - storedBeforeTheThrow - setOf("pump", "primed")).isEmpty()) { "$event threw after it stored $changed" }
            val head = (listOf("step", event) + inputs.map { it.toString() }).joinToString(" ")
            val toldText = text ?: told.joinToString(",") { withPatchId(it) }.ifEmpty { "-" }
            val changes = changed.entries.joinToString(",") { "${it.key}=${it.value}" }.ifEmpty { "-" }
            return "$head > $outcome $toldText $changes"
        }

        private fun set(now: Long, minute: Int, duration: Int) {
            clock.now = now
            clock.minute = minute
            sync.duration = duration
        }

        fun new(label: String): String = step("new", listOf(label), all = true) {
            state = fresh()
            "ok" to null
        }

        fun dump(): String = step("dump", emptyList(), all = true) { "ok" to null }

        fun serial(value: Long): String = step("serial", listOf(value)) {
            state.pumpSN = value
            "ok" to null
        }

        fun token(value: Long): String = step("token", listOf(value)) {
            state.patchSessionToken = value
            "ok" to null
        }

        fun pumpState(byte: Int): String = step("pump_state", listOf(byte)) {
            state.pumpState = MedtrumPumpState.fromByte(byte.toByte())
            "ok" to null
        }

        fun alarmAdd(position: Int): String = step("alarm_add", listOf(position)) {
            state.addAlarm(AlarmState.entries[position])
            "ok" to null
        }

        fun alarmRemove(position: Int): String = step("alarm_remove", listOf(position)) {
            state.removeAlarm(AlarmState.entries[position])
            "ok" to null
        }

        fun alarmClear(): String = step("alarm_clear", emptyList()) {
            state.clearAlarmState()
            "ok" to null
        }

        fun resetPatch(): String = step("reset_patch", emptyList()) {
            state.resetPatchParameters()
            "ok" to null
        }

        fun basalDuration(minutes: Int): String = step("basal_duration", listOf(minutes)) {
            state.lastBasalDuration = minutes
            "ok" to null
        }

        fun notif(message: ByteArray, now: Long, minute: Int, duration: Int): String =
            step("notif", listOf(hex(message), now, minute, duration), inStatus = true) {
                set(now, minute, duration)
                val threw = try {
                    NotificationPacket(state, timeUtil, logger).handleNotification(message)
                    false
                } catch (_: Exception) {
                    true
                }
                // The Kotlin code does not tell that a status gave false. Its log does.
                val refused = logger.has("Incorrect message length") || logger.has("Invalid") || logger.has("Mismatched patch ID")
                (if (threw) "throw" else if (refused) "refused" else "ok") to null
            }

        fun sync(message: ByteArray, now: Long, minute: Int, duration: Int): String =
            step("sync", listOf(hex(message), now, minute, duration), inStatus = true) {
                set(now, minute, duration)
                MedtrumCoreVectorsP2.outcome(SynchronizePacket(state, timeUtil, logger), message) to null
            }

        fun authorize(message: ByteArray): String = step("authorize", listOf(hex(message))) {
            MedtrumCoreVectorsP2.outcome(AuthorizePacket(state, logger), message) to null
        }

        fun getTime(message: ByteArray): String = step("get_time", listOf(hex(message))) {
            MedtrumCoreVectorsP2.outcome(GetTimePacket(state, timeUtil, logger), message) to null
        }

        fun setTimeZone(offset: Int, message: ByteArray): String = step("set_time_zone", listOf(offset, hex(message))) {
            MedtrumCoreVectorsP2.outcome(SetTimeZonePacket(state, offset, timeUtil, logger), message) to null
        }

        fun activate(profile: ByteArray, now: Long, message: ByteArray, minute: Int, duration: Int): String =
            step("activate", listOf(hex(profile), now, hex(message), minute, duration)) {
                set(now, minute, duration)
                // Named, so a new parameter of ActivatePacket cannot shift the others again. The
                // phone clock is no longer injected: activation reads the time the patch gives.
                MedtrumCoreVectorsP2.outcome(
                    ActivatePacket(state, profile, tddToday = 0.0, timeUtil = timeUtil, logger = logger),
                    message,
                ) to null
            }

        fun setBasalProfile(profile: ByteArray, message: ByteArray, minute: Int, duration: Int): String =
            step("set_basal_profile", listOf(hex(profile), hex(message), minute, duration)) {
                set(clock.now, minute, duration)
                MedtrumCoreVectorsP2.outcome(SetBasalProfilePacket(state, logger, timeUtil, profile), message) to null
            }

        fun setTempBasal(message: ByteArray, minute: Int, duration: Int): String =
            step("set_temp_basal", listOf(hex(message), minute, duration)) {
                set(clock.now, minute, duration)
                // The rate and the length of the command are not read by handleResponse.
                MedtrumCoreVectorsP2.outcome(SetTempBasalPacket(state, logger, timeUtil, 0.0, 30), message) to null
            }

        fun cancelTempBasal(message: ByteArray, minute: Int, duration: Int): String =
            step("cancel_temp_basal", listOf(hex(message), minute, duration)) {
                set(clock.now, minute, duration)
                MedtrumCoreVectorsP2.outcome(CancelTempBasalPacket(state, timeUtil, logger), message) to null
            }

        fun stopPatch(message: ByteArray): String = step("stop_patch", listOf(hex(message))) {
            MedtrumCoreVectorsP2.outcome(StopPatchPacket(state, logger), message) to null
        }

        fun record(message: ByteArray, shouldSyncSuspend: Boolean, minute: Int, duration: Int): String =
            step("record", listOf(hex(message), flag(shouldSyncSuspend), minute, duration)) {
                set(clock.now, minute, duration)
                sync.shouldSyncSuspend = shouldSyncSuspend
                MedtrumCoreVectorsP2.outcome(GetRecordPacket(state, 0, sync, timeUtil, logger), message) to null
            }

        fun export(): String = step("export", emptyList()) {
            val fields = MedtrumHandover.export(state)
            if (fields == null) "none" to "-" else "ok" to pairingOf(fields).text()
        }

        fun import(pairing: Pairing): String = step("import", listOf(pairing.text())) {
            (if (MedtrumHandover.import(fieldsOf(pairing), state) == null) "refused" else "ok") to null
        }

        fun cmdAuthorize(): String = step("cmd_authorize", emptyList()) {
            "ok" to hex(AuthorizePacket(state, logger).getRequest())
        }

        fun cmdGetRecord(index: Int): String = step("cmd_get_record", listOf(index)) {
            "ok" to hex(GetRecordPacket(state, index, sync, timeUtil, logger).getRequest())
        }

        /** The handover of the state as values, or null when there is none. */
        fun pairing(): Pairing? = MedtrumHandover.export(state)?.let { pairingOf(it) }
    }

    // ---- handover fields ----

    /** The values in the fields that the real export wrote. */
    private fun pairingOf(fields: Map<String, String>): Pairing = Pairing(
        serial = fields.getValue("serial").toLong(16),
        device = fields.getValue("deviceType").toInt(),
        sw = fields.getValue("swVersion"),
        patch = fields.getValue("patchId").toLong(),
        token = fields.getValue("sessionToken").toLong(),
        patchStart = fields.getValue("patchStartTime").toLong(),
        sequence = fields.getValue("currentSequenceNumber").toInt(),
        synced = fields.getValue("syncedSequenceNumber").toInt(),
        profile = fields.getValue("actualBasalProfile").chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
        timeZone = fields.getValue("pumpTimeZoneOffset").toInt(),
        pump = fields.getValue("pumpState").toInt() and 0xFF,
        bolusAt = fields["lastBolusTime"]?.toLong(),
        bolusUnits = fields["lastBolusAmount"]?.toDouble(),
    )

    /**
     * The fields of a handover with the values of [pairing], written by the real export from a
     * state that holds them. Two values cannot be held by a state that exports: the serial number
     * 0 and a pump state byte that is not in the list. Their two fields are replaced after.
     */
    private fun fieldsOf(pairing: Pairing): Map<String, String> {
        val known = stateOrNull(pairing.pump)
        val donor = MedtrumSessionState(clock = MedtrumClock.fixed(0L)).apply {
            pumpSN = if (pairing.serial == 0L) 1L else pairing.serial
            deviceType = pairing.device
            swVersion = pairing.sw
            patchId = pairing.patch
            patchSessionToken = pairing.token
            patchStartTime = pairing.patchStart
            currentSequenceNumber = pairing.sequence
            syncedSequenceNumber = pairing.synced
            actualBasalProfile = pairing.profile
            pumpTimeZoneOffset = pairing.timeZone
            pumpState = known ?: MedtrumPumpState.NONE
            lastBolusTime = pairing.bolusAt
            lastBolusAmount = pairing.bolusUnits
        }
        var fields = checkNotNull(MedtrumHandover.export(donor))
        if (pairing.serial == 0L) fields = fields + ("serial" to "0")
        if (known == null) fields = fields + ("pumpState" to pairing.pump.toByte().toString())
        return fields
    }

    // ---- making messages ----

    /** The size of the field of each bit of the mask. Only used to make messages. */
    private val fieldSizes = listOf(4, 3, 3, 12, 1, 2, 4, 3, 4, 4, 4, 2, 5, 2, 2, 2)

    /** A serial number, a token and a patch id that are plainly made up. */
    private const val SERIAL = 0x0A0B0C0DL
    private const val TOKEN = 0x11223344L
    private const val PATCH = 0x1234

    private const val EPOCH = 1_388_534_400_000L

    /** 2026-01-01 00:00:00 UTC in pump seconds (4383 days after 2014-01-01). A round date, not a moment of a pump. */
    private const val FIXED_TIME = 378_691_200L

    /** A made-up "now": two hours after the round date. */
    private const val NOW = EPOCH + (FIXED_TIME + 7200) * 1000 + 123

    private fun millis(pumpSeconds: Long): Long = EPOCH + pumpSeconds * 1000

    /** A made-up pump time: seconds since 2014, in the years 2025 to 2027. */
    private fun pumpSeconds(random: SplitMix64): Long = 350_000_000L + random.below(90_000_000)

    /** The fields of one status, by the bit of each. */
    private class Status {

        private val fields = mutableMapOf<Int, ByteArray>()

        private fun put(bit: Int, bytes: ByteArray): Status {
            fields[bit] = bytes
            return this
        }

        fun suspend(seconds: Long): Status = put(0, le(seconds, 4))
        fun bolus(first: Int, steps: Int): Status = put(1, byteArrayOf(first.toByte()) + le(steps.toLong(), 2))
        fun extended(value: Long): Status = put(2, le(value, 3))
        fun basal(type: Int, sequence: Int, patch: Int, start: Long, rate: Int, delivered: Int = 0): Status =
            put(3, byteArrayOf(type.toByte()) + le(sequence.toLong(), 2) + le(patch.toLong(), 2) + le(start, 4) + le((rate or (delivered shl 12)).toLong(), 3))

        fun prime(progress: Int): Status = put(4, byteArrayOf(progress.toByte()))
        fun reservoir(steps: Int): Status = put(5, le(steps.toLong(), 2))
        fun start(seconds: Long): Status = put(6, le(seconds, 4))
        fun battery(a: Int, b: Int): Status = put(7, le((a or (b shl 12)).toLong(), 3))
        fun storage(sequence: Int, patch: Int): Status = put(8, le(sequence.toLong(), 2) + le(patch.toLong(), 2))
        fun alarm(flags: Int, parameter: Int = 0): Status = put(9, le(flags.toLong(), 2) + le(parameter.toLong(), 2))
        fun age(value: Long): Status = put(10, le(value, 4))
        fun raw(bit: Int, bytes: ByteArray): Status = put(bit, bytes)

        fun field(bit: Int): ByteArray? = fields[bit]

        /** The field mask, then the fields in the order of the bits. */
        fun bytes(): ByteArray {
            val bits = fields.keys.sorted()
            var bytes = le(bits.fold(0) { mask, bit -> mask or (1 shl bit) }.toLong(), 2)
            for (bit in bits) bytes += fields.getValue(bit)
            return bytes
        }
    }

    private fun notification(pump: Int, status: Status? = null): ByteArray = byteArrayOf(pump.toByte()) + (status?.bytes() ?: ByteArray(0))

    /** A joined answer: size, op code, sequence byte, packet index, response code, fields. */
    private fun answer(opCode: Int, fields: ByteArray, code: Int = 0, sequenceByte: Int = 1): ByteArray =
        byteArrayOf((6 + fields.size + 1).toByte(), opCode.toByte(), sequenceByte.toByte(), 0) + le(code.toLong(), 2) + fields

    private fun syncAnswer(pump: Int, status: Status, code: Int = 0): ByteArray = answer(3, byteArrayOf(pump.toByte()) + status.bytes(), code)

    /** The 11 bytes of a basal in the answer of a basal command. */
    private fun basalBlock(type: Int, rate: Int, sequence: Int, patch: Int, start: Long): ByteArray =
        byteArrayOf(type.toByte()) + le(rate.toLong(), 2) + le(sequence.toLong(), 2) + le(patch.toLong(), 2) + le(start, 4)

    private fun activateAnswer(patch: Long, time: Long, basal: ByteArray): ByteArray = answer(18, le(patch, 4) + le(time, 4) + basal)

    private fun recordAnswer(type: Int, patch: Int, sequence: Int, body: ByteArray, header: Int = 170): ByteArray =
        answer(99, byteArrayOf(header.toByte(), 0, type.toByte(), 0) + le(SERIAL, 4) + le(patch.toLong(), 2) + le(sequence.toLong(), 2) + body)

    /**
     * The 28 bytes of a bolus record. The amount that was asked is always 27 steps more than the
     * amount that was given, so that a reader that takes the wrong one of the two is seen.
     */
    private fun bolusBody(type: Int, start: Long, delivered: Int): ByteArray =
        byteArrayOf(type.toByte(), 0, 0, 0) + le(start, 4) + le(((delivered + 27) and 0xFFFF).toLong(), 2) + le(delivered.toLong(), 2) + ByteArray(16)

    /** The 16 bytes of a basal record. */
    private fun basalBody(start: Long, end: Long, type: Int, endReason: Int, rate: Int): ByteArray =
        le(start, 4) + le(end, 4) + byteArrayOf(type.toByte(), endReason.toByte()) + le(rate.toLong(), 2) + ByteArray(4)

    /** The 64 bytes of a daily total record of 40.0 U with 15.5 U of basal. */
    private fun tddBody(time: Long): ByteArray = le(time, 4) + ByteArray(8) + le(40.0f.toRawBits().toLong(), 4) + le(15.5f.toRawBits().toLong(), 4) + ByteArray(44)

    /** A basal profile from the real Kotlin builder. Each entry is a start in minutes and a rate in steps of 0.05 U/h. */
    private fun profile(entries: List<Pair<Int, Int>>): ByteArray =
        checkNotNull(MedtrumSessionState(clock = MedtrumClock.fixed(0L)).buildMedtrumProfileArray(entries.map { (minute, steps) -> steps * 0.05 to minute * 60 }))

    /** 1.0 U/h from 00:00, 0.6 U/h from 06:00, 1.5 U/h from 18:00. */
    private val threeEntries: ByteArray = profile(listOf(0 to 20, 360 to 12, 1080 to 30))

    private fun pairing(
        serial: Long = SERIAL,
        device: Int = 80,
        sw: String = "1.2.3",
        patch: Long = PATCH.toLong(),
        token: Long = TOKEN,
        patchStart: Long = millis(FIXED_TIME - 86400),
        sequence: Int = 100,
        synced: Int = 90,
        profile: ByteArray = threeEntries,
        timeZone: Int = 60,
        pump: Int = 32,
        bolusAt: Long? = null,
        bolusUnits: Double? = null,
    ): Pairing = Pairing(serial, device, sw, patch, token, patchStart, sequence, synced, profile, timeZone, pump, bolusAt, bolusUnits)

    // ---- scenarios written by hand ----

    private fun edgeCases(): List<String> {
        val o = Oracle()
        val out = mutableListOf<String>()

        /** A new scenario with a paired pump and, unless [patch] is 0, a known patch. */
        fun start(label: String, patch: Long = PATCH.toLong(), profile: ByteArray = threeEntries) {
            out += o.new(label)
            out += o.import(pairing(patch = patch, profile = profile))
        }

        fun notif(pump: Int, status: Status? = null, minute: Int = 600, duration: Int = 0) {
            out += o.notif(notification(pump, status), NOW, minute, duration)
        }

        fun tempBasal(type: Int, rate: Int, sequence: Int, patch: Int, start: Long, minute: Int = 600, duration: Int = 30) {
            out += o.setTempBasal(answer(24, basalBlock(type, rate, sequence, patch, start)), minute, duration)
        }

        // A new state, and what it gives when nothing was stored.
        out += o.new("defaults")
        out += o.export()
        out += o.cmdAuthorize()
        out += o.cmdGetRecord(1)
        out += o.serial(SERIAL)
        out += o.token(TOKEN)
        out += o.cmdAuthorize()
        out += o.export()
        out += o.dump()

        // The pump state and the "primed" flag: set by PRIMING and later, cleared by STOPPED only.
        out += o.new("primed_by_setter")
        for (pump in listOf(1, 2, 3, 2, 1, 0, 128, 2, 4, 5, 6, 32, 33, 64, 65, 66, 67, 68, 69, 70, 96, 97, 98, 99, 100, 101, 102, 103, 1, 128, 0, 32, 128, 128, 3)) {
            out += o.pumpState(pump)
        }
        out += o.new("primed_by_notification")
        for (pump in listOf(1, 2, 3, 3, 4, 2, 0, 5, 6, 32, 1, 128, 2, 103, 128, 0, 32, 0)) notif(pump)
        // A state byte that is not in the list: nothing is stored.
        for (pump in listOf(7, 31, 34, 63, 71, 95, 104, 127, 129, 255)) notif(pump)
        out += o.notif(ByteArray(0), NOW, 0, 0)
        out += o.new("primed_by_synchronize")
        for (pump in listOf(2, 3, 2, 128, 2, 32, 128)) out += o.sync(syncAnswer(pump, Status().age(7)), NOW, 0, 0)
        for (pump in listOf(7, 129)) out += o.sync(syncAnswer(pump, Status().age(7)), NOW, 0, 0)
        out += o.new("primed_by_import")
        for (pump in listOf(2, 3, 2, 128, 1, 4, 0, 128, 32)) out += o.import(pairing(pump = pump))
        out += o.dump()

        // The life of a patch from the first answer to the stop. In the answer of activate the
        // basal starts 10 seconds before the pump time, so that the two times cannot be mixed up.
        out += o.new("patch_life")
        out += o.serial(SERIAL)
        out += o.token(TOKEN)
        out += o.authorize(answer(5, byteArrayOf(0, 80, 1, 2, 3)))
        out += o.authorize(answer(5, byteArrayOf(0, 80, 1, 2, 3)))
        out += o.authorize(answer(5, byteArrayOf(9, -1, 0, -1, 10)))
        out += o.getTime(answer(11, le(FIXED_TIME + 7195, 4)))
        for (offset in listOf(60, 0, -720, 720, 780, 840, -1)) out += o.setTimeZone(offset, answer(12, ByteArray(0)))
        out += o.setTimeZone(120, answer(12, ByteArray(0), code = 16384))
        out += o.setTimeZone(120, answer(12, ByteArray(0), code = 5))
        out += o.setTimeZone(120, answer(11, ByteArray(0)))
        notif(1)
        notif(2)
        notif(3, Status().prime(10))
        notif(3, Status().prime(150))
        notif(4, Status().prime(150).reservoir(4000).battery(0x600, 0x580))
        out += o.activate(threeEntries, NOW, activateAnswer(PATCH.toLong(), FIXED_TIME + 7200, basalBlock(1, 12, 1, PATCH, FIXED_TIME + 7190)), 600, 0)
        notif(32, Status().basal(1, 1, PATCH, FIXED_TIME + 7190, 12).storage(1, PATCH).start(FIXED_TIME + 7200).age(0))
        out += o.cmdGetRecord(2)
        out += o.cmdAuthorize()
        out += o.stopPatch(answer(31, le(40, 2) + le(PATCH.toLong(), 2)))
        notif(128)
        out += o.resetPatch()
        out += o.dump()

        // An answer that is refused changes nothing, whatever command it is for.
        start("answers_refused")
        val good = basalBlock(6, 40, 101, PATCH, FIXED_TIME + 7300)
        for (code in listOf(16384, 1, 65535)) {
            out += o.setTempBasal(answer(24, good, code), 600, 30)
            out += o.cancelTempBasal(answer(25, good, code), 600, 30)
            out += o.setBasalProfile(threeEntries, answer(21, good, code), 600, 30)
            out += o.activate(threeEntries, NOW, activateAnswer(77, FIXED_TIME, good).also { le(code.toLong(), 2).copyInto(it, 4) }, 600, 30)
            out += o.stopPatch(answer(31, le(200, 2) + le(PATCH.toLong(), 2), code))
            out += o.getTime(answer(11, le(FIXED_TIME, 4), code))
            out += o.authorize(answer(5, byteArrayOf(0, 1, 2, 3, 4), code))
            out += o.record(recordAnswer(1, PATCH, 91, bolusBody(1, FIXED_TIME, 20)).also { le(code.toLong(), 2).copyInto(it, 4) }, true, 600, 30)
            out += o.sync(syncAnswer(33, Status().reservoir(100), code), NOW, 600, 30)
        }
        // The op code of another command, and an answer cut before the end of its fields.
        out += o.setTempBasal(answer(25, good), 600, 30)
        out += o.cancelTempBasal(answer(24, good), 600, 30)
        out += o.setBasalProfile(threeEntries, answer(24, good), 600, 30)
        out += o.stopPatch(answer(30, le(200, 2) + le(PATCH.toLong(), 2)))
        out += o.setTempBasal(answer(24, good).copyOf(16), 600, 30)
        out += o.setBasalProfile(threeEntries, answer(21, good).copyOf(16), 600, 30)
        out += o.activate(threeEntries, NOW, activateAnswer(77, FIXED_TIME, good).copyOf(24), 600, 30)
        out += o.stopPatch(answer(31, le(200, 2) + le(PATCH.toLong(), 2)).copyOf(9))
        out += o.getTime(answer(11, le(FIXED_TIME, 4)).copyOf(9))
        out += o.authorize(answer(5, byteArrayOf(0, 1, 2, 3, 4)).copyOf(10))
        out += o.record(recordAnswer(1, PATCH, 91, bolusBody(1, FIXED_TIME, 20)).copyOf(17), true, 600, 30)
        out += o.sync(syncAnswer(33, Status()).copyOf(9), NOW, 600, 30)
        // A byte that is not in a list: the Kotlin code throws before it stores anything.
        out += o.setTempBasal(answer(24, basalBlock(42, 40, 101, PATCH, FIXED_TIME + 7300)), 600, 30)
        out += o.cancelTempBasal(answer(25, basalBlock(255, 40, 101, PATCH, FIXED_TIME + 7300)), 600, 30)
        out += o.setBasalProfile(threeEntries, answer(21, basalBlock(42, 40, 101, PATCH, FIXED_TIME + 7300)), 600, 30)
        out += o.activate(threeEntries, NOW, activateAnswer(77, FIXED_TIME, basalBlock(42, 40, 101, 77, FIXED_TIME)), 600, 30)
        out += o.record(recordAnswer(1, PATCH, 91, bolusBody(4, FIXED_TIME, 20)), true, 600, 30)
        out += o.record(recordAnswer(2, PATCH, 91, basalBody(FIXED_TIME, FIXED_TIME + 60, 42, 0, 20)), true, 600, 30)
        out += o.record(recordAnswer(1, PATCH, 91, bolusBody(1, FIXED_TIME, 20)).copyOf(30), true, 600, 30)
        out += o.sync(syncAnswer(7, Status().reservoir(100)), NOW, 600, 30)
        out += o.dump()

        // The basal of a notification is handed on only when its rate or its start is new.
        start("basal_only_when_new")
        notif(32, Status().basal(1, 101, PATCH, FIXED_TIME + 100, 20), duration = 0)
        notif(32, Status().basal(1, 101, PATCH, FIXED_TIME + 100, 20), duration = 0)
        notif(32, Status().basal(6, 102, PATCH, FIXED_TIME + 100, 20), duration = 30)
        notif(32, Status().basal(6, 102, PATCH, FIXED_TIME + 100, 21), duration = 30)
        notif(32, Status().basal(6, 103, PATCH, FIXED_TIME + 101, 21), duration = 45)
        notif(32, Status().basal(7, 103, PATCH, FIXED_TIME + 101, 21), duration = 60)
        notif(32, Status().basal(1, 104, PATCH, FIXED_TIME + 200, 0), duration = 0)
        notif(32, Status().basal(1, 104, PATCH, FIXED_TIME + 200, 800, delivered = 4095))
        // The rate of the profile at the minute of the day, at each edge of an entry.
        for ((index, minute) in listOf(0, 359, 360, 1079, 1080, 1439, 1440, 65535).withIndex()) {
            notif(32, Status().basal(6, 105, PATCH, FIXED_TIME + 300 + index, 40), minute = minute, duration = 30)
        }
        // The answers of the basal commands always hand the basal on.
        tempBasal(6, 40, 106, PATCH, FIXED_TIME + 400)
        tempBasal(6, 40, 106, PATCH, FIXED_TIME + 400)
        out += o.cancelTempBasal(answer(25, basalBlock(1, 12, 107, PATCH, FIXED_TIME + 500)), 600, 0)
        tempBasal(7, 65535, 108, PATCH, FIXED_TIME + 600, duration = -1)
        out += o.basalDuration(15)
        out += o.dump()

        // A sequence number goes up, never down, except with a new patch and with a record.
        start("sequence_numbers")
        tempBasal(6, 40, 99, PATCH, FIXED_TIME + 400)
        tempBasal(6, 40, 100, PATCH, FIXED_TIME + 401)
        tempBasal(6, 40, 101, PATCH, FIXED_TIME + 402)
        tempBasal(6, 40, 0, PATCH, FIXED_TIME + 403)
        tempBasal(6, 40, 65535, PATCH, FIXED_TIME + 404)
        out += o.import(pairing())
        out += o.stopPatch(answer(31, le(99, 2) + le(PATCH.toLong(), 2)))
        out += o.stopPatch(answer(31, le(100, 2) + le(PATCH.toLong(), 2)))
        out += o.stopPatch(answer(31, le(101, 2) + le(PATCH.toLong(), 2)))
        notif(32, Status().storage(50, PATCH))
        notif(32, Status().storage(101, PATCH))
        notif(32, Status().storage(102, PATCH))
        notif(32, Status().basal(1, 5, PATCH, FIXED_TIME + 1, 20))
        notif(32, Status().basal(1, 200, PATCH, FIXED_TIME + 2, 20).storage(150, PATCH))
        // A record sets the synced number to its own number, also when that is lower.
        out += o.record(recordAnswer(9, PATCH, 91, tddBody(FIXED_TIME)), true, 600, 0)
        out += o.record(recordAnswer(9, PATCH, 92, tddBody(FIXED_TIME)), true, 600, 0)
        out += o.record(recordAnswer(9, PATCH, 10, tddBody(FIXED_TIME)), true, 600, 0)
        out += o.record(recordAnswer(3, PATCH, 300, ByteArray(0)), true, 600, 0)
        out += o.record(recordAnswer(1, PATCH, 301, ByteArray(0), header = 0), true, 600, 0)
        // A new patch takes the sequence number of its answer, also when that is lower.
        out += o.activate(threeEntries, NOW, activateAnswer(0x2345, FIXED_TIME + 7200, basalBlock(1, 12, 3, 0x2345, FIXED_TIME + 7190)), 600, 0)
        out += o.dump()

        // A patch id that does not match.
        start("patch_id_mismatch")
        notif(32, Status().basal(1, 101, PATCH + 1, FIXED_TIME + 100, 20))
        notif(32, Status().storage(101, PATCH + 1))
        notif(32, Status().storage(101, PATCH + 1).start(FIXED_TIME))
        notif(33, Status().reservoir(100).basal(1, 101, 0, FIXED_TIME + 100, 20))
        out += o.sync(syncAnswer(32, Status().storage(101, PATCH + 1).reservoir(50)), NOW, 600, 0)
        // The answers of the commands store the values all the same, and an error line is written.
        tempBasal(6, 40, 101, PATCH + 1, FIXED_TIME + 400)
        tempBasal(6, 40, 102, 0, FIXED_TIME + 401)
        out += o.cancelTempBasal(answer(25, basalBlock(1, 12, 103, 0xFFFF, FIXED_TIME + 500)), 600, 0)
        out += o.setBasalProfile(threeEntries, answer(21, basalBlock(1, 12, 104, PATCH + 2, FIXED_TIME + 600)), 600, 0)
        out += o.stopPatch(answer(31, le(105, 2) + le((PATCH + 3).toLong(), 2)))
        out += o.stopPatch(answer(31, le(106, 2) + le(PATCH.toLong(), 2)))
        out += o.record(recordAnswer(2, PATCH + 4, 91, basalBody(FIXED_TIME, FIXED_TIME + 60, 1, 6, 20)), true, 600, 0)
        // A new patch whose basal is of another patch.
        out += o.activate(threeEntries, NOW, activateAnswer(0x2345, FIXED_TIME + 7200, basalBlock(1, 12, 3, 0x2346, FIXED_TIME + 7190)), 600, 0)
        out += o.dump()

        // The answer of activate holds the patch id in 4 bytes. Kotlin stores them as they come.
        for (patch in listOf(0L, 65535L, 65536L, 65537L, 0x12340000L, 0x00011234L, 0xFFFFFFFFL)) {
            start("activate_patch_id_$patch", patch = 0)
            out += o.activate(threeEntries, NOW, activateAnswer(patch, FIXED_TIME + 7200, basalBlock(1, 12, 1, PATCH, FIXED_TIME + 7190)), 600, 0)
            out += o.cmdGetRecord(2)
            notif(32, Status().reservoir(4000))
            notif(32, Status().basal(1, 2, PATCH, FIXED_TIME + 7300, 20))
            notif(32, Status().storage(2, PATCH))
            notif(32, Status().storage(3, PATCH).start(FIXED_TIME + 7200))
            out += o.sync(syncAnswer(32, Status().storage(4, 0).basal(1, 4, 0, FIXED_TIME + 7400, 20)), NOW, 600, 0)
            tempBasal(6, 40, 5, PATCH, FIXED_TIME + 7500)
            out += o.stopPatch(answer(31, le(6, 2) + le(PATCH.toLong(), 2)))
            out += o.export()
            out += o.dump()
        }

        // No patch is known: a storage field of a patch is told, and with a start time in the
        // same status it becomes the patch.
        start("no_patch_known", patch = 0)
        notif(32, Status().storage(120, PATCH))
        notif(32, Status().basal(1, 121, PATCH, FIXED_TIME + 100, 20))
        notif(32, Status().storage(0, 0))
        notif(32, Status().start(FIXED_TIME + 50))
        notif(32, Status().storage(60, PATCH).start(FIXED_TIME + 60).basal(1, 130, PATCH, FIXED_TIME + 110, 20).bolus(0x81, 40))
        notif(32, Status().storage(61, PATCH).start(FIXED_TIME + 60))
        notif(32, Status().storage(61, PATCH + 1).start(FIXED_TIME + 60))
        start("no_patch_known_synchronize", patch = 0)
        out += o.sync(syncAnswer(32, Status().storage(7, PATCH).start(FIXED_TIME + 60).extended(0x010203)), NOW, 600, 0)
        out += o.dump()

        // The alarm field. Bit n is the alarm at position n of the Kotlin list.
        start("alarms")
        for (flags in listOf(0, 1, 2, 4, 8, 15, 16, 0, 6, 0x8000, 9, 0xFFFF, 0)) notif(32, Status().alarm(flags, 7))
        out += o.alarmAdd(11)
        notif(96, Status().alarm(2))
        notif(96, Status().alarm(16))
        out += o.alarmAdd(3)
        out += o.alarmAdd(3)
        out += o.alarmRemove(3)
        out += o.alarmRemove(18)
        for (position in 0..18) out += o.alarmAdd(position)
        notif(96, Status().alarm(4))
        for (position in listOf(0, 18, 9)) out += o.alarmRemove(position)
        notif(32, Status().alarm(0))
        notif(32, Status().alarm(0))
        out += o.alarmAdd(12)
        out += o.alarmClear()
        out += o.alarmClear()
        out += o.dump()

        // The bolus progress, and the last bolus of the records.
        start("bolus")
        notif(32, Status().bolus(0x01, 0))
        notif(32, Status().bolus(0x01, 13))
        notif(32, Status().bolus(0x81, 40))
        notif(32, Status().bolus(0x00, 1000))
        notif(32, Status().bolus(0xFF, 1000))
        notif(32, Status().bolus(0x81, 1001))
        out += o.sync(syncAnswer(32, Status().bolus(0x02, 7).extended(5)), NOW + 1000, 600, 0)
        out += o.record(recordAnswer(1, PATCH, 91, bolusBody(1, FIXED_TIME + 100, 20)), true, 600, 0)
        out += o.record(recordAnswer(1, PATCH, 92, bolusBody(1, FIXED_TIME + 50, 30)), true, 600, 0)
        out += o.record(recordAnswer(1, PATCH, 93, bolusBody(1, FIXED_TIME + 100, 40)), true, 600, 0)
        out += o.record(recordAnswer(65, PATCH, 94, bolusBody(0x13, FIXED_TIME + 101, 65535)), true, 600, 0)
        out += o.record(recordAnswer(1, PATCH, 95, bolusBody(2, FIXED_TIME + 102, 0)), true, 600, 0)
        out += o.export()
        out += o.dump()

        // A basal record that the pump ended: every end reason, with and without "should sync".
        start("record_end_reasons")
        for (reason in (0..27) + listOf(255)) for (should in listOf(false, true)) {
            out += o.record(recordAnswer(2, PATCH, 91 + reason, basalBody(FIXED_TIME + reason, FIXED_TIME + 1000 + reason, 6, reason, 40)), should, 700, 15)
        }
        out += o.record(recordAnswer(66, PATCH + 9, 50, basalBody(FIXED_TIME, FIXED_TIME + 5000, 1, 7, 20)), true, 1300, 0)
        out += o.dump()

        // Every field of a status, in a notification and in the answer of synchronize.
        fun everyField(): Status = Status().suspend(FIXED_TIME).bolus(0x81, 40).extended(0x030201).basal(6, 0x0102, PATCH, FIXED_TIME + 3600, 20, delivered = 10)
            .prime(50).reservoir(2000).start(FIXED_TIME - 86400).battery(0x600, 0x580).storage(0x0100, PATCH).alarm(2).age(86400)
            .raw(11, le(0x0200, 2)).raw(12, ByteArray(5)).raw(13, le(1, 2)).raw(14, le(0x1000, 2)).raw(15, ByteArray(2))
        start("every_field")
        notif(69, everyField(), duration = 30)
        start("every_field_synchronize")
        out += o.sync(syncAnswer(69, everyField()), NOW, 600, 30)
        out += o.dump()
        // A status that is refused: the pump state is stored, nothing else.
        start("status_refused")
        notif(33, everyField().bolus(0x81, 1001))
        notif(64, everyField().reservoir(8001))
        notif(65, Status().basal(6, 1, PATCH, FIXED_TIME, 801))
        notif(66, Status().reservoir(1))
        out += o.notif(notification(67, everyField()).copyOf(30), NOW, 600, 0)
        out += o.notif(byteArrayOf(68, 0x20, 0), NOW, 600, 0)
        out += o.notif(byteArrayOf(70, 0x20, 0, 1), NOW, 600, 0)
        out += o.sync(syncAnswer(96, everyField().reservoir(8001)), NOW, 600, 0)
        out += o.sync(syncAnswer(97, Status().bolus(1, 1).extended(1)).let { it.copyOf(it.size - 2) }, NOW, 600, 0)
        out += o.dump()

        // An unknown basal type inside a status, alone and after other fields. The lines hold the
        // state at the point of the error.
        start("status_throws_alone")
        notif(33, Status().basal(42, 101, PATCH, FIXED_TIME + 100, 20).reservoir(100).storage(150, PATCH).alarm(2).age(5))
        out += o.dump()
        start("status_throws_after_suspend")
        notif(69, Status().suspend(FIXED_TIME + 5).basal(255, 101, PATCH, FIXED_TIME + 100, 20).reservoir(100))
        start("status_throws_after_bolus")
        notif(32, Status().bolus(0x01, 13).basal(42, 101, PATCH, FIXED_TIME + 100, 20).reservoir(100))
        start("status_throws_after_both")
        notif(32, Status().suspend(FIXED_TIME + 5).bolus(0x81, 40).basal(100, 101, PATCH, FIXED_TIME + 100, 20).prime(9).start(FIXED_TIME))
        start("status_throws_in_synchronize")
        out += o.sync(syncAnswer(33, Status().suspend(FIXED_TIME + 5).bolus(0x81, 40).basal(42, 101, PATCH, FIXED_TIME + 100, 20).age(9)), NOW, 600, 0)
        start("status_throws_in_synchronize_alone")
        out += o.sync(syncAnswer(33, Status().basal(42, 101, PATCH, FIXED_TIME + 100, 20).age(9)), NOW, 600, 0)
        out += o.dump()

        // A stored profile that is not a good one.
        val oneEntryAtTen = byteArrayOf(1) + le(((20 shl 12) + 600).toLong(), 3)
        val cut = byteArrayOf(5) + le(((20 shl 12) + 600).toLong(), 3)
        for ((label, bytes) in listOf(
            "profile_empty" to ByteArray(0), "profile_one_byte" to byteArrayOf(3), "profile_bad_length" to byteArrayOf(1, 2, 3, 4, 5),
            "profile_starts_late" to oneEntryAtTen, "profile_too_many" to byteArrayOf(25) + ByteArray(75), "profile_longest" to ByteArray(247) { 1 },
        )) {
            start(label, profile = bytes)
            tempBasal(6, 40, 101, PATCH, FIXED_TIME + 400, minute = 599)
            tempBasal(6, 40, 102, PATCH, FIXED_TIME + 401, minute = 600)
            notif(32, Status().basal(1, 103, PATCH, FIXED_TIME + 500, 20), minute = 700)
            out += o.record(recordAnswer(2, PATCH, 91, basalBody(FIXED_TIME, FIXED_TIME + 60, 1, 6, 20)), true, 800, 0)
            out += o.export()
        }
        // The count byte tells 5 entries and one is there.
        start("profile_cut", profile = cut)
        tempBasal(6, 40, 101, PATCH, FIXED_TIME + 400, minute = 600)
        tempBasal(6, 41, 102, PATCH, FIXED_TIME + 401, minute = 599)
        out += o.cancelTempBasal(answer(25, basalBlock(1, 12, 103, PATCH, FIXED_TIME + 500)), 599, 0)
        out += o.record(recordAnswer(2, PATCH, 91, basalBody(FIXED_TIME, FIXED_TIME + 60, 1, 6, 20)), true, 599, 0)
        out += o.record(recordAnswer(2, PATCH, 91, basalBody(FIXED_TIME, FIXED_TIME + 60, 1, 6, 20)), false, 599, 0)
        out += o.record(recordAnswer(2, PATCH, 92, basalBody(FIXED_TIME, FIXED_TIME + 60, 1, 0, 20)), true, 599, 0)
        notif(32, Status().basal(1, 104, PATCH, FIXED_TIME + 600, 20).reservoir(77), minute = 599)
        notif(32, Status().basal(1, 104, PATCH, FIXED_TIME + 600, 20).reservoir(78), minute = 600)
        notif(32, Status().basal(1, 104, PATCH, FIXED_TIME + 600, 20).reservoir(79), minute = 599)
        out += o.sync(syncAnswer(32, Status().basal(1, 105, PATCH, FIXED_TIME + 700, 20).reservoir(80)), NOW, 599, 0)
        // A new profile from the pump puts it right.
        out += o.setBasalProfile(threeEntries, answer(21, basalBlock(1, 20, 106, PATCH, FIXED_TIME + 800)), 599, 0)
        tempBasal(6, 41, 107, PATCH, FIXED_TIME + 900, minute = 599)
        out += o.dump()
        start("profile_cut_after_bolus", profile = cut)
        notif(32, Status().suspend(FIXED_TIME + 9).bolus(0x81, 40).basal(1, 104, PATCH, FIXED_TIME + 600, 20).reservoir(77), minute = 599)

        // A profile of the pump with more than 24 entries: the rate of the profile is told as 0.
        start("profile_25_entries")
        val long = profile((0 until 25).map { it * 30 to 10 + it })
        out += o.setBasalProfile(long, answer(21, basalBlock(1, 10, 101, PATCH, FIXED_TIME + 800)), 0, 0)
        out += o.activate(profile((0 until 78).map { it * 10 to it }), NOW, activateAnswer(0x2345, FIXED_TIME + 7200, basalBlock(1, 12, 3, 0x2345, FIXED_TIME + 7190)), 15, 0)
        out += o.setBasalProfile(profile((0 until 24).map { it * 60 to 10 + it }), answer(21, basalBlock(1, 33, 4, 0x2345, FIXED_TIME + 9000)), 1439, 0)
        out += o.dump()

        // The handover: what is refused, and what a state takes.
        out += o.new("handover")
        out += o.export()
        out += o.import(pairing(serial = 0))
        out += o.import(pairing(serial = -1))
        out += o.import(pairing(serial = Long.MIN_VALUE))
        for (pump in listOf(7, 31, 34, 127, 129, 255)) out += o.import(pairing(pump = pump))
        out += o.dump()
        out += o.import(pairing(bolusAt = millis(FIXED_TIME), bolusUnits = 1.25))
        out += o.export()
        out += o.import(pairing())
        out += o.import(pairing(serial = 1, device = 0, sw = "", patch = 0, token = 0, patchStart = 0, sequence = 0, synced = 0, profile = ByteArray(0), timeZone = 0, pump = 0))
        out += o.export()
        out += o.import(
            pairing(
                serial = Long.MAX_VALUE, device = 255, sw = "255.255.255", patch = 0xFFFFFFFFL, token = 0xFFFFFFFFL, patchStart = Long.MAX_VALUE, sequence = 65535, synced = 65535,
                profile = ByteArray(247) { it.toByte() }, timeZone = Int.MIN_VALUE, pump = 128, bolusAt = Long.MIN_VALUE, bolusUnits = 5e-324,
            )
        )
        out += o.export()
        out += o.cmdAuthorize()
        out += o.cmdGetRecord(65535)
        out += o.import(pairing(timeZone = Int.MAX_VALUE, bolusAt = 0, bolusUnits = -0.0))
        out += o.import(pairing(bolusAt = millis(FIXED_TIME), bolusUnits = null))
        out += o.import(pairing(bolusAt = null, bolusUnits = 0.1))
        out += o.import(pairing(pump = 7))
        out += o.import(pairing(serial = 0, patch = 1))
        out += o.dump()
        // A state with a negative serial number exports, and no state takes that handover.
        out += o.new("handover_negative_serial")
        out += o.serial(-5)
        out += o.export()
        out += o.cmdAuthorize()
        out += o.new("handover_negative_serial_import")
        out += o.import(pairing(serial = -5))
        // A handover does not touch what it does not hold.
        start("handover_keeps_the_rest")
        notif(96, everyField(), duration = 30)
        out += o.alarmAdd(11)
        out += o.import(pairing(patch = 0x2345, pump = 128))
        out += o.dump()
        return out
    }

    // ---- scenarios made by rule ----

    private const val SCENARIOS = 120

    /** What the generator remembers of a scenario to make the next message. */
    private class Memory {

        var basalField: ByteArray? = null
    }

    private fun now(random: SplitMix64): Long = millis(pumpSeconds(random)) + random.below(1000)

    private fun duration(random: SplitMix64): Int = random.pick(listOf(0, 0, 30, 60, 120, 1440, -1))

    /** The patch id for a message: mostly the one of the state, when a status can hold it. */
    private fun patchFor(random: SplitMix64, o: Oracle): Int {
        val known = o.state.patchId
        return if (known in 1L..65535L && random.below(8) != 0) known.toInt() else random.between(0, 65535)
    }

    private fun sequenceNear(random: SplitMix64, number: Int): Int = (number + random.between(-3, 6)).coerceIn(0, 65535)

    private fun pumpByte(random: SplitMix64): Int = when (random.below(20)) {
        in 0..11 -> 32
        in 12..17 -> MedtrumPumpState.entries[random.below(MedtrumPumpState.entries.size)].state.toInt() and 0xFF
        18 -> 128
        else -> random.pick(listOf(7, 34, 104, 200))
    }

    private fun randomStatus(random: SplitMix64, o: Oracle, memory: Memory): Status {
        val status = Status()
        if (random.below(6) == 0) status.suspend(pumpSeconds(random))
        if (random.below(3) == 0) status.bolus(random.below(4) or (random.below(2) shl 7), if (random.below(25) == 0) random.between(1001, 3000) else random.between(0, 1000))
        if (random.below(12) == 0) status.extended(random.below(1 shl 24).toLong())
        if (random.below(2) == 0) {
            val again = memory.basalField
            if (again != null && random.below(4) == 0) {
                // The basal of the last status once more, so that the "only when new" rule runs.
                status.raw(3, again)
            } else {
                val type = if (random.below(40) == 0) random.between(42, 255) else random.below(42)
                val rate = if (random.below(30) == 0) random.between(801, 4095) else random.between(0, 800)
                status.basal(type, sequenceNear(random, o.state.currentSequenceNumber), patchFor(random, o), pumpSeconds(random), rate, random.below(4096))
            }
            memory.basalField = status.field(3)
        }
        if (random.below(8) == 0) status.prime(random.below(151))
        if (random.below(3) == 0) status.reservoir(if (random.below(30) == 0) random.between(8001, 65535) else random.between(0, 8000))
        if (random.below(10) == 0) status.start(pumpSeconds(random))
        if (random.below(3) == 0) status.battery(random.below(4096), random.below(4096))
        if (random.below(3) == 0) status.storage(sequenceNear(random, o.state.currentSequenceNumber), patchFor(random, o))
        if (random.below(4) == 0) status.alarm(random.pick(listOf(0, 0, 0, 1, 2, 4, 8, 3, 6, 12, 15, 16, 0x8001, 0xFFFF)), random.below(65536))
        if (random.below(4) == 0) status.age(random.below(400_000).toLong())
        for (bit in 11..15) if (random.below(15) == 0) status.raw(bit, random.bytes(fieldSizes[bit]))
        return status
    }

    /** [message], or sometimes the same answer with one fault. [fieldsEnd] is the length that the reader needs. */
    private fun withFault(random: SplitMix64, message: ByteArray, fieldsEnd: Int): ByteArray = when (random.below(16)) {
        0    -> message.copyOf().also { it[1] = (it[1] + 1).toByte() }
        1    -> message.copyOf().also { le(16384, 2).copyInto(it, 4) }
        2    -> message.copyOf().also { le(random.between(1, 255).toLong(), 2).copyInto(it, 4) }
        3    -> message.copyOf(random.between(3, fieldsEnd - 1))
        else -> message
    }

    private fun randomProfile(random: SplitMix64): ByteArray {
        val count = if (random.below(6) == 0) random.between(25, 48) else random.between(1, 24)
        val step = 1440 / count
        return profile((0 until count).map { index -> (if (index == 0) 0 else index * step - random.below(step / 2 + 1)) to random.between(0, 600) })
    }

    private fun randomBasalBlock(random: SplitMix64, o: Oracle, type: Int): ByteArray = basalBlock(
        if (random.below(40) == 0) random.between(42, 255) else type,
        random.between(0, 800), sequenceNear(random, o.state.currentSequenceNumber), patchFor(random, o), pumpSeconds(random),
    )

    private fun randomActivate(random: SplitMix64, o: Oracle): String {
        val patch = when (random.below(12)) {
            0    -> 0L
            1    -> 65536L + random.below(1 shl 20)
            else -> random.between(1, 65535).toLong()
        }
        val basalPatch = if (random.below(10) == 0) random.between(0, 65535) else (patch and 0xFFFF).toInt()
        val time = pumpSeconds(random)
        // The basal starts before the pump time, so that the two times cannot be mixed up.
        val basalStart = time - random.between(1, 600)
        val message = activateAnswer(patch, time, basalBlock(if (random.below(40) == 0) 42 else 1, random.between(0, 800), random.between(0, 5), basalPatch, basalStart))
        return o.activate(randomProfile(random), millis(time) + random.below(5000), withFault(random, message, 25), random.below(1440), duration(random))
    }

    private fun randomRecord(random: SplitMix64, o: Oracle): String {
        val sequence = if (random.below(10) == 0) random.between(0, 65535) else (o.state.syncedSequenceNumber + 1).coerceIn(0, 65535)
        val patch = patchFor(random, o)
        val start = pumpSeconds(random)
        val message = when (random.below(10)) {
            in 0..3 -> recordAnswer(random.pick(listOf(1, 65)), patch, sequence, bolusBody(if (random.below(30) == 0) random.between(4, 15) else random.below(4) or (random.below(2) shl 4), start, random.between(0, 600)))
            in 4..7 -> recordAnswer(
                random.pick(listOf(2, 66)), patch, sequence,
                basalBody(start, start + random.between(60, 7200), if (random.below(30) == 0) random.between(42, 255) else random.below(42), if (random.below(3) == 0) random.below(30) else 0, random.between(0, 800)),
            )
            8       -> recordAnswer(9, patch, sequence, tddBody(start))
            else    -> recordAnswer(random.pick(listOf(0, 3, 4, 5, 10, 200)), patch, sequence, random.bytes(random.below(20)), header = random.pick(listOf(170, 170, 0, 85)))
        }
        return o.record(withFault(random, message, 18), random.below(4) != 0, random.below(1440), duration(random))
    }

    private fun randomEvent(random: SplitMix64, o: Oracle, memory: Memory): String = when (random.below(100)) {
        in 0..37  -> {
            val message = notification(pumpByte(random), if (random.below(8) == 0) null else randomStatus(random, o, memory))
            o.notif(if (random.below(25) == 0) message.copyOf(random.below(message.size + 1)) else message, now(random), random.below(1440), duration(random))
        }

        in 38..47 -> {
            val status = randomStatus(random, o, memory)
            val message = syncAnswer(pumpByte(random), status)
            o.sync(withFault(random, message, minOf(message.size, 10)), now(random), random.below(1440), duration(random))
        }

        in 48..55 -> o.setTempBasal(withFault(random, answer(24, randomBasalBlock(random, o, 6)), 17), random.below(1440), random.pick(listOf(30, 60, 120)))
        in 56..59 -> o.cancelTempBasal(withFault(random, answer(25, randomBasalBlock(random, o, 1)), 17), random.below(1440), 0)
        in 60..63 -> o.setBasalProfile(randomProfile(random), withFault(random, answer(21, randomBasalBlock(random, o, 1)), 17), random.below(1440), 0)
        in 64..78 -> randomRecord(random, o)
        in 79..80 -> o.stopPatch(withFault(random, answer(31, le(sequenceNear(random, o.state.currentSequenceNumber).toLong(), 2) + le(patchFor(random, o).toLong(), 2)), 10))
        in 81..83 -> o.getTime(withFault(random, answer(11, le(pumpSeconds(random), 4)), 10))
        84        -> o.authorize(withFault(random, answer(5, random.bytes(5)), 11))
        85        -> o.setTimeZone(random.between(-720, 840), withFault(random, answer(12, ByteArray(0)), 6))
        86        -> o.alarmAdd(random.below(19))
        87        -> o.alarmRemove(random.below(19))
        88        -> o.alarmClear()
        89        -> o.pumpState(MedtrumPumpState.entries[random.below(MedtrumPumpState.entries.size)].state.toInt() and 0xFF)
        90        -> o.resetPatch()
        91        -> o.basalDuration(random.between(0, 1440))
        in 92..94 -> o.export()
        95        -> o.cmdAuthorize()
        96        -> o.cmdGetRecord(random.between(0, 65535))
        else      -> randomActivate(random, o)
    }

    /** The start of a scenario: a pump that is paired, and most times a patch. */
    private fun begin(random: SplitMix64, o: Oracle, out: MutableList<String>, label: String) {
        out += o.new(label)
        if (random.below(3) == 0) {
            // A device that got its pairing from another one.
            out += o.import(
                pairing(
                    device = random.below(256), sw = if (random.below(5) == 0) "" else "${random.below(256)}.${random.below(256)}.${random.below(256)}",
                    patch = if (random.below(6) == 0) 0L else random.between(1, 65535).toLong(), token = random.next() and 0xFFFFFFFFL, patchStart = millis(pumpSeconds(random)),
                    sequence = random.between(0, 400), synced = random.between(0, 400), profile = randomProfile(random), timeZone = random.between(-720, 840),
                    pump = random.pick(listOf(32, 32, 32, 33, 69, 4, 128)), bolusAt = if (random.below(2) == 0) null else millis(pumpSeconds(random)),
                    bolusUnits = if (random.below(2) == 0) null else random.between(0, 400) * 0.05,
                )
            )
        } else {
            out += o.serial(SERIAL)
            out += o.token(random.next() and 0xFFFFFFFFL)
            out += o.authorize(answer(5, random.bytes(5)))
            out += o.getTime(answer(11, le(pumpSeconds(random), 4)))
            for (pump in listOf(1, 2, 3, 4).take(random.below(5))) out += o.notif(notification(pump, if (pump == 3) Status().prime(random.below(151)) else null), now(random), 0, 0)
            if (random.below(6) != 0) out += randomActivate(random, o)
        }
    }

    private fun randomCases(): List<String> {
        val random = SplitMix64(seed = 501L)
        val out = mutableListOf<String>()
        for (number in 0 until SCENARIOS) {
            val o = Oracle()
            val memory = Memory()
            var part = 0
            begin(random, o, out, "random_$number")
            repeat(random.between(15, 40)) {
                out += randomEvent(random, o, memory)
                if (o.partlyWritten) {
                    // The Rust test wants a new scenario after such a line.
                    part++
                    begin(random, o, out, "random_${number}_$part")
                } else if (random.below(40) == 0) {
                    // The state goes to another device and the scenario goes on there.
                    out += o.export()
                    val handed = o.pairing()
                    if (handed != null) {
                        part++
                        out += o.new("random_${number}_$part")
                        out += o.import(handed)
                    }
                }
            }
            out += o.dump()
        }
        return out
    }

    // ---- the rate of a profile at a time of day ----

    private fun rateCase(kind: String, profile: ByteArray, minute: Int): String {
        val state = MedtrumSessionState(clock = MedtrumClock.fixed(0L, minuteOfDay = minute))
        val result = try {
            bits(state.getHourlyBasalFromMedtrumProfileArray(profile, 0L))
        } catch (_: Exception) {
            "throw"
        }
        return "rate $kind ${hex(profile)} $minute > $result"
    }

    private fun entry(minute: Int, steps: Int): ByteArray = le(((steps shl 12) + minute).toLong(), 3)

    private fun rateCases(): List<String> {
        val cases = mutableListOf<String>()
        val beyond = listOf(1440, 1441, 4095, 4096, 65535)

        // Good profiles over the whole day: every 11 minutes, and around the start of each entry.
        val good = listOf(
            profile(listOf(0 to 20)),
            threeEntries,
            profile((0 until 24).map { it * 60 to 10 + it }),
            profile((0 until 24).map { it * 37 to (it * 173) % 4096 }),
            profile(listOf(0 to 0, 1 to 4095, 1439 to 1)),
        )
        for (bytes in good) {
            val starts = (0 until bytes[0].toInt()).map { index -> (bytes[1 + 3 * index].toInt() and 0xFF) or ((bytes[2 + 3 * index].toInt() and 0x0F) shl 8) }
            val minutes = ((0 until 1440 step 11) + starts.flatMap { listOf(it - 1, it, it + 1) }.filter { it >= 0 } + beyond).distinct().sorted()
            for (minute in minutes) cases += rateCase("day", bytes, minute)
        }

        // Arrays that are not a good profile.
        val minutes = listOf(0, 1, 599, 600, 601, 899, 900, 1439) + beyond
        val bad = listOf(
            ByteArray(0),
            byteArrayOf(0), byteArrayOf(1), byteArrayOf(24), byteArrayOf(-1),
            byteArrayOf(1, 0), byteArrayOf(1, 0, 0),
            // A length that is not 1 + 3 * n.
            byteArrayOf(1) + entry(0, 20) + byteArrayOf(0), byteArrayOf(1) + entry(0, 20) + byteArrayOf(0, 0),
            // A count of 0, and a count byte with the high bit set, with entries behind.
            byteArrayOf(0) + entry(0, 20), byteArrayOf(-128) + entry(0, 20), byteArrayOf(-1) + entry(0, 20),
            // More than 24 entries: the count, the bytes, or both.
            byteArrayOf(25) + ByteArray(75), byteArrayOf(25) + entry(0, 20), byteArrayOf(127) + entry(0, 20),
            profile((0 until 25).map { it * 30 to 10 + it }), profile((0 until 48).map { it * 30 to 10 + it }),
            // The count tells more entries than there are.
            byteArrayOf(2) + entry(0, 20), byteArrayOf(5) + entry(600, 20), byteArrayOf(24) + entry(0, 20) + entry(600, 30), byteArrayOf(3) + entry(600, 20) + entry(900, 30),
            // The count tells fewer entries than there are: the next entry still ends the one before.
            byteArrayOf(1) + entry(0, 20) + entry(600, 30) + entry(900, 40), byteArrayOf(2) + entry(0, 20) + entry(600, 30) + entry(900, 40),
            // The first entry does not start at 00:00, entries out of order, a start after 24:00.
            byteArrayOf(1) + entry(600, 20), byteArrayOf(2) + entry(900, 20) + entry(600, 30), byteArrayOf(2) + entry(0, 20) + entry(0, 30),
            byteArrayOf(2) + entry(0, 20) + entry(4095, 30), byteArrayOf(1) + entry(1440, 20), byteArrayOf(2) + entry(600, 4095) + entry(601, 0),
            ByteArray(247) { 1 }, ByteArray(250) { 1 }, ByteArray(4) { -1 },
        )
        for (bytes in bad) for (minute in minutes) cases += rateCase("bad", bytes, minute)

        val random = SplitMix64(seed = 502L)
        repeat(400) {
            val bytes = random.bytes(if (random.below(3) == 0) random.below(40) else 1 + 3 * random.below(9))
            if (bytes.isNotEmpty() && random.below(4) != 0) bytes[0] = random.below(10).toByte()
            // Starts inside the day, so that some minutes are in an entry.
            for (index in 2 until bytes.size step 3) if (random.below(3) != 0) bytes[index] = (bytes[index].toInt() and 0xF3).toByte()
            cases += rateCase("random", bytes, if (random.below(10) == 0) random.pick(beyond) else random.below(1440))
        }
        return cases
    }

    // ---- the command counter of a link ----

    private fun linkCases(): List<String> {
        val cases = mutableListOf<String>()
        val random = SplitMix64(seed = 503L)
        val state = MedtrumSessionState(clock = MedtrumClock.fixed(0L))
        val timeUtil = MedtrumTimeUtil()

        fun command(number: Int): Pair<String, ByteArray> = when (number % 7) {
            0    -> "synchronize" to SynchronizePacket(state, timeUtil).getRequest()
            1    -> "get_time" to GetTimePacket(state, timeUtil).getRequest()
            2    -> random.between(1, 600).let { "set_bolus:$it" to SetBolusPacket(it * 0.05).getRequest() }
            3    -> (random.between(0, 800) to random.between(1, 1440)).let { (rate, minutes) ->
                "set_temp_basal:$rate:$minutes" to SetTempBasalPacket(state, MedtrumLogger.NO_OP, timeUtil, rate * 0.05, minutes).getRequest()
            }

            4    -> "cancel_temp_basal" to CancelTempBasalPacket(state, timeUtil).getRequest()
            5    -> (random.between(0, 65535) to random.between(0, 65535)).let { (index, patch) ->
                state.patchId = patch.toLong()
                "get_record:$index:$patch" to GetRecordPacket(state, index).getRequest()
            }

            else -> (random.between(1, 48) to random.below(400)).let { (count, seed) ->
                "set_basal_profile:$count:$seed" to
                    SetBasalProfilePacket(state, MedtrumLogger.NO_OP, timeUtil, profile((0 until count).map { it * 30 to (seed + 7 * it) % 400 })).getRequest()
            }
        }

        for (sends in listOf(600, 3, 300)) {
            cases += "link new"
            // The rule of `MedtrumBleTransportImpl.sendMessage` and `IosMedtrumBleTransport.sendMessage`.
            var writeSequenceNumber = 0
            repeat(sends) { number ->
                val (name, bytes) = command(number)
                val packets = WriteCommandPackets(bytes, writeSequenceNumber)
                val list = generateSequence { packets.getNextPacket() }.toList()
                cases += "link send $writeSequenceNumber $name > ${hex(bytes)} ${hexList(list)}"
                writeSequenceNumber = (writeSequenceNumber + 1) % 256
            }
        }
        return cases
    }

    // ---- what Kotlin takes and the Rust port does not ----

    private fun limitCases(): List<String> {
        val good = fieldsOf(pairing())
        val values = listOf(
            "deviceType" to "256", "deviceType" to "-1",
            "swVersion" to "1.2", "swVersion" to "1.2.3.4", "swVersion" to "1.256.3", "swVersion" to "abc",
            "patchId" to "4294967296", "patchId" to "-1",
            "sessionToken" to "4294967296", "sessionToken" to "-1",
            "currentSequenceNumber" to "65536", "currentSequenceNumber" to "-1",
            "syncedSequenceNumber" to "65536", "syncedSequenceNumber" to "-1",
            "actualBasalProfile" to "01".repeat(248), "actualBasalProfile" to "00".repeat(300),
            "lastBolusAmount" to "NaN", "lastBolusAmount" to "Infinity", "lastBolusAmount" to "-Infinity", "lastBolusAmount" to "-0.05", "lastBolusAmount" to "-1.0E300",
        )
        return values.map { (field, value) ->
            val state = MedtrumSessionState(clock = MedtrumClock.fixed(0L))
            val taken = MedtrumHandover.import(good + (field to value), state) != null
            "limit handover $field $value > ${if (taken) "ok" else "refused"}"
        }
    }
}
