package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.enums.AlarmSetting
import app.aaps.pump.medtrum.comm.enums.BasalEndReason
import app.aaps.pump.medtrum.comm.enums.BasalType
import app.aaps.pump.medtrum.comm.enums.BolusType
import app.aaps.pump.medtrum.comm.enums.MedtrumPumpState
import app.aaps.pump.medtrum.comm.packets.ActivatePacket
import app.aaps.pump.medtrum.comm.packets.AuthorizePacket
import app.aaps.pump.medtrum.comm.packets.CancelBolusPacket
import app.aaps.pump.medtrum.comm.packets.CancelTempBasalPacket
import app.aaps.pump.medtrum.comm.packets.ClearPumpAlarmPacket
import app.aaps.pump.medtrum.comm.packets.GetDeviceTypePacket
import app.aaps.pump.medtrum.comm.packets.GetRecordPacket
import app.aaps.pump.medtrum.comm.packets.GetTimePacket
import app.aaps.pump.medtrum.comm.packets.MedtrumPacket
import app.aaps.pump.medtrum.comm.packets.PrimePacket
import app.aaps.pump.medtrum.comm.packets.ResumePumpPacket
import app.aaps.pump.medtrum.comm.packets.SetBasalProfilePacket
import app.aaps.pump.medtrum.comm.packets.SetBolusPacket
import app.aaps.pump.medtrum.comm.packets.SetPatchPacket
import app.aaps.pump.medtrum.comm.packets.SetTempBasalPacket
import app.aaps.pump.medtrum.comm.packets.SetTimePacket
import app.aaps.pump.medtrum.comm.packets.SetTimeZonePacket
import app.aaps.pump.medtrum.comm.packets.StopPatchPacket
import app.aaps.pump.medtrum.comm.packets.SubscribePacket
import app.aaps.pump.medtrum.comm.packets.SynchronizePacket
import app.aaps.pump.medtrum.extension.toByteArray
import app.aaps.pump.medtrum.extension.toFloat
import app.aaps.pump.medtrum.extension.toInt
import app.aaps.pump.medtrum.extension.toLong
import app.aaps.pump.medtrum.session.MedtrumClock
import app.aaps.pump.medtrum.session.MedtrumSessionState
import app.aaps.pump.medtrum.util.MedtrumTimeUtil
import kotlin.math.round

/**
 * Slice P2 of the vector files: the bytes of every command, and what the Kotlin code reads from
 * every answer, for the Rust crate `rust/aimi-ml/medtrum-core`.
 *
 * Every result comes from the real Kotlin code: the packet classes of `comm/packets`, the byte
 * helpers of `extension`, [MedtrumTimeUtil], the lists of `comm/enums`, and
 * [MedtrumSessionState.buildMedtrumProfileArray]. Every input is made here, from fixed lists and
 * from a generator with a fixed seed. No input comes from a pump.
 *
 * Three packet classes have no line here: `SetBolusMotorPacket`, `ReadBolusStatePacket` and
 * `PollPatchPacket`. The driver never sends them, and the Rust crate cannot build them.
 *
 * The format is explained in the header of the file, see [header].
 */
internal object MedtrumCoreVectorsP2 {

    const val FILE_PATH = "src/commonTest/vectors/medtrum_core_p2.txt"

    /** The kind of one case line: its first two words. */
    fun kindOf(line: String): String = line.split(' ').take(2).joinToString(" ")

    fun fileLines(): List<String> {
        val cases = numberCases() + byteCases() + timeCases() + listCases() + commandCases() + answerCases()
        return header(cases) + cases
    }

    private fun header(cases: List<String>): List<String> = listOf(
        "# Medtrum driver core, slice P2: the commands and their answers. Vectors shared by Kotlin and Rust.",
        "#",
        "# Written by the Kotlin test MedtrumCoreVectorsTest (pump/medtrum, commonTest) from the real",
        "# Kotlin code. Do not edit by hand. To write it again, run the test with the environment",
        "# variable ${MedtrumCoreVectors.WRITE_VARIABLE}=1; that run fails by design, run it again without the variable.",
        "# Read by MedtrumCoreVectorsTest (JVM, Android host, iOS simulator) and by",
        "# rust/aimi-ml/medtrum-core/tests/vectors_p2.rs. Both must match every line.",
        "#",
        "# All inputs are synthetic: fixed edge values and values of a seeded generator written in the",
        "# test. No serial number, time or dose here was taken from a pump or from a person.",
        "#",
        "# One case per line, fields separated by one space. Bytes are hex, 2 digits per byte, lower",
        "# case, with \"-\" for no bytes. A Double is the 16 hex digits of its bits, or \"nan\". Whole",
        "# numbers are decimal, with the sign of the Kotlin type.",
        "#",
        "# num round <double> <int>      kotlin.math.round(x).toInt()",
        "# num toint <double> <int>      x.toInt()",
        "# num steps <double> <int>      round(x / 0.05).toInt(): units of insulin to pump steps",
        "# num cut <double> <int>        (x / 0.05).toInt(): units to pump steps without rounding",
        "#     For both, the Rust port refuses NaN, every x under zero and a result over 65535.",
        "# num units <int> <double>      steps * 0.05: pump steps to units",
        "# num volt <int> <double>       raw / 512.0: the battery voltage",
        "# le long <bytes> <long>        ByteArray.toLong()",
        "# le int <bytes> <int>          ByteArray.toInt()",
        "# le float <bytes> <float>      ByteArray.toFloat(), as the 8 hex digits of its bits, or \"nan\"",
        "# time to_millis <seconds> <millis>    MedtrumTimeUtil.convertPumpTimeToSystemTimeMillis",
        "# time from_millis <millis> <seconds>  MedtrumTimeUtil { millis }.getCurrentTimePumpSeconds()",
        "#     The Kotlin subtraction wraps for a time near the lowest Long and gives a large number",
        "#     there. The Rust port tells such a time as too early.",
        "# list pump_state <byte> <position|throw> <suspended>   MedtrumPumpState.fromByte, isSuspendedByPump",
        "# list basal_type <number> <position|throw> <temp> <suspended>   enumValues<BasalType>()[number]",
        "# list end_reason <number> <position|-> <suspended> <basal type>  BasalEndReason, BasalType.fromBasalEndReason",
        "# list bolus_type <number> <position|throw>             enumValues<BolusType>()[number]",
        "# list alarm_setting <position> <code>                  AlarmSetting.code",
        "#",
        "# enc <command> <expect> <inputs...> <bytes>",
        "#     getRequest() of the packet class of <command>. <bytes> is always what the Kotlin code",
        "#     gives (\"null\" where buildMedtrumProfileArray gives null). <expect> is what the Rust port",
        "#     must do with the same inputs:",
        "#       ok                     the same bytes",
        "#       nan:<field>            refuse: the value is NaN (Kotlin writes 0)",
        "#       negative:<field>       refuse: the value is under zero, by however little (Kotlin writes the",
        "#                              low bits of a negative number, or 0 for a value from -0.025 to 0)",
        "#       too_large:<field>      refuse: the value does not fit its bytes (Kotlin drops the high bits or gives null)",
        "#       zero_bolus             refuse: a bolus of 0 steps (Kotlin builds it)",
        "#       zero_duration          refuse: a temporary basal of 0 minutes (Kotlin builds it)",
        "#       zero_hourly_max        refuse: the hourly limit of the patch settings is 0 steps (Kotlin builds it)",
        "#       zero_daily_max         refuse: the daily limit of the patch settings is 0 steps (Kotlin builds it)",
        "#       too_many               refuse: more basal entries than a profile holds",
        "#       empty                  refuse: a basal profile without entries (Kotlin builds it)",
        "#       first_not_midnight     refuse: the first basal entry does not start at 00:00 (Kotlin builds it)",
        "#       past_day               refuse: a basal entry starts at 24:00 or later (Kotlin builds it, or gives null)",
        "#       not_increasing         refuse: a basal entry does not start after the one before (Kotlin builds it)",
        "#       too_long               refuse: too many basal entries for the activate command",
        "#       before_epoch, too_late refuse: the time does not fit the 4 bytes of the pump clock",
        "#       wrap                   the input does not fit the type that the Rust function takes",
        "#     The Rust port takes pump steps and whole minutes. Its test makes them from the inputs of",
        "#     the line in this order, and the first refusal counts: the limits, the insulin of today,",
        "#     the rate of every basal entry, then the profile (too_many, empty, then each entry: its",
        "#     start, then its rate against 12 bits), then the command (for activate and set_patch: an",
        "#     hourly limit of 0, then a daily limit of 0, and for activate then too_long).",
        "#     Inputs of each command:",
        "#       authorize <session token> <serial>      set_time <now millis>",
        "#       set_time_zone <offset minutes> <now millis>",
        "#       set_bolus <units>                        set_temp_basal <units per hour> <minutes>",
        "#       profile <entries>                        (MedtrumSessionState.buildMedtrumProfileArray alone)",
        "#       set_basal_profile <entries>",
        "#       activate <expiration> <alarm code> <hourly max> <daily max> <tdd today> <entries>",
        "#       set_patch <expiration> <alarm code> <hourly max> <daily max>",
        "#       clear_alarm <type>                       get_record <index> <patch id>",
        "#       the others have no input",
        "#     <entries> is a list of <units per hour>@<start seconds>, separated by \",\", or \"-\".",
        "#",
        "# dec <command> <kind> <message> <result>",
        "#     handleResponse(message) of the packet class of <command>. <result> is:",
        "#       ok <fields>   it gave true; the fields are what the packet wrote into the pump state",
        "#       wait          it gave false and failed is false",
        "#       fail          it gave false and failed is true",
        "#       throw         it threw an exception",
        "#     <kind> tells what the case is for, and with it the error of the Rust port: good, short,",
        "#     wrong_opcode, waiting, pump_error, bad_basal_type, random (no fixed error).",
        "#     Fields:",
        "#       authorize <device type> <software version>     get_device_type <device type> <serial>",
        "#       get_time <millis>                                stop_patch <sequence> <patch id>",
        "#       set_basal_profile, set_temp_basal, cancel_temp_basal:",
        "#           <basal type position> <rate> <sequence> <patch id> <start millis>",
        "#       activate <patch id> <pump time millis> then the 5 basal fields",
        "#       the others have no field",
        "#",
        countLine(cases, ::kindOf),
    )

    // ---- numbers ----

    private fun roundInputs(): List<Double> {
        val random = SplitMix64(seed = 201L)
        val twoPow52 = 4503599627370496.0
        val edges = listOf(
            0.0, -0.0, 0.5, 1.5, 2.5, 3.5, -0.5, -1.5, -2.5, -3.5,
            // The two neighbours of 0.5.
            0.49999999999999994, 0.5000000000000001, -0.49999999999999994, -0.5000000000000001,
            1.0, -1.0, 0.25, 0.75, -0.25, -0.75,
            Double.MIN_VALUE, -Double.MIN_VALUE, 1e-320,
            // Around the ends of Int.
            2147483646.5, 2147483647.0, 2147483647.4, 2147483647.5, 2147483648.0, 2147483649.5,
            -2147483647.5, -2147483648.0, -2147483648.5, -2147483649.0, -2147483650.5,
            // Around 2^52, where a Double has no digits after the point any more.
            twoPow52 - 1.5, twoPow52 - 0.5, twoPow52, twoPow52 + 1, 2 * twoPow52, -(twoPow52 - 0.5), -twoPow52,
            1e10, -1e10, 1e300, -1e300, Double.MAX_VALUE, -Double.MAX_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
        )
        // Every middle value from -20.5 to 20.5: half of them go up, half go down.
        val middles = (-21..20).map { it + 0.5 }
        // Numbers with a few binary digits after the point.
        val fractions = List(300) { (random.between(-100000, 100000)).toDouble() / (1 shl random.between(0, 6)) }
        // Any bits.
        val any = List(100) { Double.fromBits(random.next()) }
        return edges + middles + fractions + any
    }

    private fun stepInputs(): List<Double> {
        val random = SplitMix64(seed = 202L)
        val edges = listOf(
            0.0, -0.0, 0.01, 0.02, 0.024, 0.025, 0.026, 0.03, 0.04, 0.05, 0.074, 0.075, 0.076, 0.1, 0.125,
            -0.01, -0.02, -0.024, -0.025, -0.026, -0.03, -0.05, -0.075, -1.0, -3276.75, -1e9,
            // Around the end of a field of 2 bytes (65535 steps) and of 12 bits (4095 steps).
            3276.7, 3276.75, 3276.774, 3276.775, 3276.776, 3276.8, 3276.85, 204.7, 204.75, 204.774, 204.775, 204.8,
            // Around the end of Int.
            107374182.35, 107374182.4, 1e9, 1e300, Double.MAX_VALUE, Double.MIN_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
        )
        // Every step up to 10 U, written in two ways that do not always give the same Double.
        val steps = (0..200).flatMap { listOf(it * 0.05, it / 20.0) }
        // Every middle between two steps up to 5 U, in two ways.
        val middles = (0..100).flatMap { listOf((2 * it + 1) * 0.025, (2 * it + 1) / 40.0) }
        // Amounts with 2 digits after the point, as a person types them, and any amounts.
        val typed = List(300) { random.between(0, 3000) / 100.0 }
        val any = List(200) { (random.next() ushr 11).toDouble() / (1L shl 53).toDouble() * 50.0 }
        return edges + steps + middles + typed + any
    }

    private fun numberCases(): List<String> {
        val random = SplitMix64(seed = 203L)
        val cases = mutableListOf<String>()
        for (x in roundInputs()) cases += "num round ${bits(x)} ${round(x).toInt()}"
        for (x in roundInputs()) cases += "num toint ${bits(x)} ${x.toInt()}"
        for (x in stepInputs()) cases += "num steps ${bits(x)} ${round(x / 0.05).toInt()}"
        for (x in stepInputs()) cases += "num cut ${bits(x)} ${(x / 0.05).toInt()}"
        // Every number of steps up to 4200 (a field of 12 bits is 4095), the limits that the status
        // parser checks (1000, 800, 8000), the end of 2 bytes, and seeded values.
        val steps = (0..4200) + (7990..8010) + (65520..65535) + List(300) { random.between(0, 65535) }
        for (value in steps) cases += "num units $value ${bits(value * 0.05)}"
        val volts = (0..64) + listOf(511, 512, 513, 1351, 1352, 4094, 4095) + List(200) { random.between(0, 4095) }
        for (raw in volts) cases += "num volt $raw ${bits(raw / 512.0)}"
        return cases
    }

    // ---- bytes ----

    private fun byteCases(): List<String> {
        val random = SplitMix64(seed = 204L)
        val cases = mutableListOf<String>()
        for (length in 0..8) {
            val inputs = listOf(ByteArray(length), ByteArray(length) { 0xFF.toByte() }, ByteArray(length) { 0x80.toByte() }) + List(12) { random.bytes(length) }
            for (input in inputs) cases += "le long ${hex(input)} ${input.toLong()}"
        }
        for (length in 0..4) {
            val inputs = listOf(ByteArray(length), ByteArray(length) { 0xFF.toByte() }, ByteArray(length) { 0x80.toByte() }) + List(12) { random.bytes(length) }
            for (input in inputs) cases += "le int ${hex(input)} ${input.toInt()}"
        }
        val floats = listOf(0f, -0f, 1f, 17f, 53.15f, Float.MAX_VALUE, Float.MIN_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)
            .map { le(it.toRawBits().toLong(), 4) } + List(40) { random.bytes(4) }
        for (input in floats) cases += "le float ${hex(input)} ${bits(input.toFloat())}"
        return cases
    }

    // ---- time ----

    /** A time of the year 2026 in milliseconds since 1970. A made-up moment, not a real event. */
    private const val A_NOW_MILLIS = 1_781_000_000_123L

    private fun timeCases(): List<String> {
        val random = SplitMix64(seed = 205L)
        val cases = mutableListOf<String>()
        val seconds = listOf(0L, 1L, 59L, 86400L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFEL, 0xFFFFFFFFL) + List(60) { random.next() ushr 32 }
        for (value in seconds) cases += "time to_millis $value ${MedtrumTimeUtil().convertPumpTimeToSystemTimeMillis(value)}"
        for (now in nowInputs(random)) cases += "time from_millis $now ${MedtrumTimeUtil { now }.getCurrentTimePumpSeconds()}"
        return cases
    }

    private fun nowInputs(random: SplitMix64): List<Long> {
        val epoch = MedtrumTimeUtil.PUMP_EPOCH_MILLIS
        val last = epoch + 0xFFFFFFFFL * 1000
        return listOf(
            A_NOW_MILLIS, epoch, epoch + 1, epoch + 999, epoch + 1000, epoch + 1001,
            // Before 2014: the Kotlin division goes toward zero, so the last second before is 0 too.
            epoch - 1, epoch - 999, epoch - 1000, epoch - 1001, 0L, -1L,
            // Around the end of 4 bytes of seconds.
            last - 1, last, last + 999, last + 1000, last + 1001,
            // Around the lowest Long, where the Kotlin subtraction wraps.
            Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + epoch, Long.MIN_VALUE + epoch - 1,
        ) + List(40) { epoch + (random.next() ushr 22) }
    }

    // ---- lists ----

    private fun flag(value: Boolean): String = if (value) "1" else "0"

    private fun listCases(): List<String> {
        val cases = mutableListOf<String>()
        for (byte in 0..255) {
            val state = try {
                MedtrumPumpState.fromByte(byte.toByte())
            } catch (_: Exception) {
                null
            }
            cases += if (state == null) "list pump_state $byte throw 0" else "list pump_state $byte ${state.ordinal} ${flag(state.isSuspendedByPump())}"
        }
        for (number in 0..255) {
            val type = try {
                enumValues<BasalType>()[number]
            } catch (_: Exception) {
                null
            }
            cases += if (type == null) "list basal_type $number throw 0 0" else "list basal_type $number ${type.ordinal} ${flag(type.isTempBasal())} ${flag(type.isSuspendedByPump())}"
        }
        for (number in 0..255) {
            val reason = enumValues<BasalEndReason>().getOrNull(number)
            cases += if (reason == null) "list end_reason $number - 0 0"
            else "list end_reason $number ${reason.ordinal} ${flag(reason.isSuspendedByPump())} ${BasalType.fromBasalEndReason(reason).ordinal}"
        }
        for (number in 0..255) {
            val type = try {
                enumValues<BolusType>()[number]
            } catch (_: Exception) {
                null
            }
            cases += if (type == null) "list bolus_type $number throw" else "list bolus_type $number ${type.ordinal}"
        }
        for (setting in AlarmSetting.entries) cases += "list alarm_setting ${setting.ordinal} ${setting.code.toInt() and 0xFF}"
        return cases
    }

    // ---- commands ----

    /** One entry of a basal profile, as the Kotlin code takes it. */
    private class Entry(val rate: Double, val seconds: Int)

    private fun entriesText(entries: List<Entry>): String = if (entries.isEmpty()) "-" else entries.joinToString(",") { "${bits(it.rate)}@${it.seconds}" }

    private fun sessionState(): MedtrumSessionState = MedtrumSessionState(clock = MedtrumClock.fixed(A_NOW_MILLIS))

    private fun profileBytes(entries: List<Entry>): ByteArray? = sessionState().buildMedtrumProfileArray(entries.map { it.rate to it.seconds })

    /**
     * What the Rust port must do when it turns [units] into pump steps of 2 bytes. [cut] is for
     * the one value that the Kotlin code cuts and does not round.
     */
    private fun expectSteps(units: Double, field: String, cut: Boolean = false): String {
        if (units.isNaN()) return "nan:$field"
        // Every value under zero, also the small ones that give 0 steps. Negative zero is zero.
        if (units < 0.0) return "negative:$field"
        val steps = if (cut) (units / 0.05).toInt() else round(units / 0.05).toInt()
        return if (steps > 0xFFFF) "too_large:$field" else "ok"
    }

    /**
     * What the Rust port must do with a basal profile. The order is the one of the Rust test and
     * of `BasalProfile::from_entries`: the types of the inputs, the rate of every entry as steps,
     * the number of entries, then each entry (its start, then its rate against 12 bits).
     */
    private fun expectProfile(entries: List<Entry>): String {
        if (entries.any { it.seconds < 0 || it.seconds / 60 > 0xFFFF }) return "wrap"
        for (entry in entries) {
            val rate = expectSteps(entry.rate, "basal_rate")
            if (rate != "ok") return rate
        }
        if (entries.size > 82) return "too_many"
        if (entries.isEmpty()) return "empty"
        var previous = -1
        entries.forEachIndexed { index, entry ->
            val minutes = entry.seconds / 60
            if (index == 0 && minutes != 0) return "first_not_midnight"
            if (minutes >= 1440) return "past_day"
            if (index > 0 && minutes <= previous) return "not_increasing"
            previous = minutes
            if (round(entry.rate / 0.05).toInt() > 0xFFF) return "too_large:basal_rate"
        }
        return "ok"
    }

    private fun plainProfile(random: SplitMix64, count: Int): List<Entry> =
        List(count) { index -> Entry(random.between(0, 60) * 0.05, if (count <= 48) index * 1800 else index * 600) }

    private fun profileInputs(): List<List<Entry>> {
        val random = SplitMix64(seed = 206L)
        val inputs = mutableListOf<List<Entry>>()
        inputs += emptyList<Entry>()
        inputs += listOf(Entry(1.0, 0))
        // A rate of zero is a legal rate, also with the sign bit of a negative zero.
        inputs += listOf(Entry(0.0, 0))
        inputs += listOf(Entry(-0.0, 0))
        inputs += listOf(Entry(0.5, 0), Entry(0.0, 2 * 3600), Entry(0.85, 22 * 3600))
        inputs += listOf(Entry(0.5, 0), Entry(1.25, 6 * 3600), Entry(0.85, 22 * 3600))
        for (count in listOf(2, 4, 8, 12, 24, 48, 78, 79, 82)) inputs += plainProfile(random, count)
        // The end of the 12 bits of a rate.
        inputs += listOf(Entry(204.75, 0))
        inputs += listOf(Entry(204.774, 0))
        inputs += listOf(Entry(204.776, 0))
        inputs += listOf(Entry(204.8, 0))
        inputs += listOf(Entry(1.0, 0), Entry(204.8, 3600))
        // A rate over 2 bytes of steps is refused before the profile is looked at.
        inputs += listOf(Entry(4000.0, 60))
        // The first entry must start at 00:00.
        inputs += listOf(Entry(1.0, 60))
        inputs += listOf(Entry(1.0, 1800), Entry(2.0, 3600))
        inputs += listOf(Entry(1.0, 4095 * 60))
        inputs += listOf(Entry(1.0, 4095 * 60 + 59))
        inputs += listOf(Entry(1.0, 4096 * 60))
        // Every entry must start before 24:00. Above 4095 minutes the Kotlin code gives null.
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 1439 * 60))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 1439 * 60 + 59))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 1440 * 60))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 4095 * 60))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 4096 * 60))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 65535 * 60))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 65536 * 60))
        inputs += listOf(Entry(1.0, Int.MAX_VALUE))
        // Each entry must start after the one before.
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 7200), Entry(3.0, 3600))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 3600), Entry(3.0, 3600))
        inputs += listOf(Entry(1.0, 0), Entry(2.0, 0))
        // Two faults in one entry: the start is checked before the rate.
        inputs += listOf(Entry(1.0, 0), Entry(300.0, 0))
        inputs += listOf(Entry(300.0, 60))
        // Seconds that are not whole minutes are cut: 59 s is 00:00, and 61 s and 119 s are both 00:01.
        inputs += listOf(Entry(1.0, 59), Entry(2.0, 61), Entry(3.0, 121))
        inputs += listOf(Entry(1.0, 59), Entry(2.0, 61), Entry(3.0, 119))
        // Middle values of the rounding.
        inputs += listOf(Entry(0.025, 0), Entry(0.075, 3600), Entry(0.125, 7200), Entry(0.024, 10800), Entry(0.026, 14400))
        // Values that the Kotlin code writes into the 12 bits although they are not a rate.
        inputs += listOf(Entry(-0.05, 0))
        inputs += listOf(Entry(1.0, 0), Entry(-1.0, 3600))
        inputs += listOf(Entry(-0.02, 0))
        inputs += listOf(Entry(-0.025, 0))
        inputs += listOf(Entry(-0.026, 0))
        inputs += listOf(Entry(-Double.MIN_VALUE, 0))
        inputs += listOf(Entry(Double.NaN, 0))
        inputs += listOf(Entry(1.0, 0), Entry(Double.NaN, 3600))
        inputs += listOf(Entry(Double.POSITIVE_INFINITY, 0))
        inputs += listOf(Entry(Double.NEGATIVE_INFINITY, 0))
        inputs += listOf(Entry(1.0, -60))
        inputs += listOf(Entry(1.0, -1))
        // More entries than a profile holds.
        inputs += plainProfile(random, 83)
        inputs += plainProfile(random, 100)
        // Seeded profiles: one entry in each hour, at any minute, the first one at 00:00.
        repeat(40) {
            val count = random.between(1, 24)
            inputs += List(count) { index -> Entry(random.between(0, 4095) * 0.05, if (index == 0) 0 else index * 3600 + random.between(0, 59) * 60) }
        }
        return inputs
    }

    private fun protocolState(expiration: Boolean, alarm: AlarmSetting, hourly: Int, daily: Int): RecordingProtocolState =
        RecordingProtocolState().apply {
            desiredPatchExpiration = expiration
            desiredAlarmSetting = alarm
            desiredHourlyMaxInsulin = hourly
            desiredDailyMaxInsulin = daily
        }

    /** What the Rust port must do with the two limits of a patch. */
    private fun expectLimits(hourly: Int, daily: Int): String {
        val first = expectSteps(hourly.toDouble(), "hourly_max")
        return if (first != "ok") first else expectSteps(daily.toDouble(), "daily_max")
    }

    /**
     * What the Rust port must do with a limit of 0 steps: it refuses, the hourly limit first. The
     * Kotlin code builds the command. The steps are counted with the rule of the packet classes.
     */
    private fun expectNoZeroLimit(hourly: Int, daily: Int): String =
        if (round(hourly / 0.05).toInt() == 0) "zero_hourly_max" else if (round(daily / 0.05).toInt() == 0) "zero_daily_max" else "ok"

    /** The insulin of today is cut, not rounded: `(tdd / 0.05).toInt()`. */
    private fun expectTdd(tdd: Double): String = expectSteps(tdd, "tdd_today", cut = true)

    private fun commandCases(): List<String> {
        val random = SplitMix64(seed = 207L)
        val cases = mutableListOf<String>()

        // Commands without input.
        val state = RecordingProtocolState()
        cases += "enc synchronize ok ${hex(SynchronizePacket(state).getRequest())}"
        cases += "enc subscribe ok ${hex(SubscribePacket().getRequest())}"
        cases += "enc get_device_type ok ${hex(GetDeviceTypePacket().getRequest())}"
        cases += "enc get_time ok ${hex(GetTimePacket(state).getRequest())}"
        cases += "enc prime ok ${hex(PrimePacket().getRequest())}"
        cases += "enc cancel_temp_basal ok ${hex(CancelTempBasalPacket(state).getRequest())}"
        cases += "enc cancel_bolus ok ${hex(CancelBolusPacket().getRequest())}"
        cases += "enc stop_patch ok ${hex(StopPatchPacket(state).getRequest())}"
        cases += "enc resume_pump ok ${hex(ResumePumpPacket().getRequest())}"

        // Authorize. Serial numbers are made up: edge values and seeded values.
        val tokens = listOf(0L, 1L, 667L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL) + List(20) { random.next() ushr 32 }
        val serials = listOf(0L, 1L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL, 0x12345678L) + List(20) { random.next() ushr 32 }
        for (index in tokens.indices) {
            val packet = AuthorizePacket(RecordingProtocolState().apply { patchSessionToken = tokens[index]; pumpSN = serials[index] })
            cases += "enc authorize ok ${tokens[index]} ${serials[index]} ${hex(packet.getRequest())}"
        }
        for (token in listOf(0x100000000L, 0x1FFFFFFFFL, -1L, Long.MIN_VALUE)) {
            val packet = AuthorizePacket(RecordingProtocolState().apply { patchSessionToken = token; pumpSN = 0x12345678L })
            cases += "enc authorize wrap $token ${0x12345678L} ${hex(packet.getRequest())}"
        }

        // Set time.
        for (now in nowInputs(random)) {
            // Written without a subtraction that can wrap. The last 999 ms before 2014 are second 0.
            val epoch = MedtrumTimeUtil.PUMP_EPOCH_MILLIS
            val expect = if (now <= epoch - 1000) "before_epoch" else if ((now - epoch) / 1000 > 0xFFFFFFFFL) "too_late" else "ok"
            cases += "enc set_time $expect $now ${hex(SetTimePacket(RecordingProtocolState(), MedtrumTimeUtil { now }).getRequest())}"
        }

        // Set time zone. Every real offset is a multiple of 15 minutes from -720 to 840.
        val offsets = (-720..840 step 15).toList() + listOf(-721, 719, 720, 721, 722, 1439, 1440, 1441, -1, 1) +
            listOf(-32768, -32769, -65536, -65537, 32767, 32768, 34207, 34208, 65535, 66975, 66976, Int.MAX_VALUE, Int.MIN_VALUE)
        for (offset in offsets) {
            val sent = if (offset > 720) offset - 1440 else offset
            val expect = if (sent < -32768) "negative:utc_offset" else if (sent > 32767) "too_large:utc_offset" else "ok"
            val packet = SetTimeZonePacket(RecordingProtocolState(), offset, MedtrumTimeUtil { A_NOW_MILLIS })
            cases += "enc set_time_zone $expect $offset $A_NOW_MILLIS ${hex(packet.getRequest())}"
        }

        // Set bolus. An amount that gives 0 steps is refused by the Rust port.
        for (units in stepInputs()) {
            var expect = expectSteps(units, "bolus")
            if (expect == "ok" && round(units / 0.05).toInt() == 0) expect = "zero_bolus"
            cases += "enc set_bolus $expect ${bits(units)} ${hex(SetBolusPacket(units).getRequest())}"
        }

        // Set temp basal. A length of 0 minutes is refused by the Rust port. A rate of 0 is not.
        fun tempBasalCase(rate: Double, duration: Int) {
            var expect = expectSteps(rate, "temp_basal_rate")
            if (expect == "ok" && duration == 0) expect = "zero_duration"
            if (duration !in 0..65535) expect = "wrap"
            val packet = SetTempBasalPacket(RecordingProtocolState(), absoluteRate = rate, durationInMinutes = duration)
            cases += "enc set_temp_basal $expect ${bits(rate)} $duration ${hex(packet.getRequest())}"
        }
        val durations = listOf(0, 1, 15, 30, 60, 120, 255, 256, 720, 1440, 65535)
        stepInputs().forEachIndexed { index, rate -> tempBasalCase(rate, durations[index % durations.size]) }
        // A zero rate at every length: it is the command that stops the insulin.
        for (duration in durations) for (rate in listOf(0.0, -0.0, 0.02)) tempBasalCase(rate, duration)
        for (rate in listOf(0.05, 1.25, 40.0, 3276.75)) tempBasalCase(rate, 0)
        for (duration in listOf(-1, -60, 65536, 65596, Int.MAX_VALUE, Int.MIN_VALUE)) tempBasalCase(1.25, duration)

        // The basal profile, alone and in its two commands.
        for (entries in profileInputs()) {
            val bytes = profileBytes(entries)
            val expect = expectProfile(entries)
            // What the Rust port takes, the Kotlin code builds too.
            if (expect == "ok") checkNotNull(bytes) { "The Kotlin code gives null for a profile that the Rust port must take: ${entriesText(entries)}" }
            cases += "enc profile $expect ${entriesText(entries)} ${if (bytes == null) "null" else hex(bytes)}"
            val setProfile = bytes?.let { SetBasalProfilePacket(RecordingProtocolState(), basalProfile = it).getRequest() }
            cases += "enc set_basal_profile $expect ${entriesText(entries)} ${if (setProfile == null) "null" else hex(setProfile)}"
        }

        // Activate. One good profile for the cases about the other inputs.
        val profile = listOf(Entry(0.5, 0), Entry(1.25, 6 * 3600), Entry(0.85, 22 * 3600))
        fun activateCase(expiration: Boolean, alarm: AlarmSetting, hourly: Int, daily: Int, tdd: Double, entries: List<Entry>) {
            val bytes = profileBytes(entries)
            val request = bytes?.let { ActivatePacket(protocolState(expiration, alarm, hourly, daily), it, tddToday = tdd).getRequest() }
            var expect = expectLimits(hourly, daily)
            if (expect == "ok") expect = expectTdd(tdd)
            if (expect == "ok") expect = expectProfile(entries)
            // The command itself: a limit of 0 steps is refused before the length is looked at.
            if (expect == "ok") expect = expectNoZeroLimit(hourly, daily)
            // A profile of 79 to 82 entries is a good profile that does not fit in this command.
            if (expect == "ok" && entries.size > 78) expect = "too_long"
            cases += "enc activate $expect ${flag(expiration)} ${alarm.code} $hourly $daily ${bits(tdd)} ${entriesText(entries)} ${if (request == null) "null" else hex(request)}"
        }
        for (alarm in AlarmSetting.entries) for (expiration in listOf(false, true)) activateCase(expiration, alarm, 40, 180, 0.0, profile)
        val limits = listOf(0, 1, 2, 5, 10, 25, 40, 100, 180, 270, 3276, 3277, 3278, 6553, 6554, -1, -40, 65535, 65536, Int.MAX_VALUE, Int.MIN_VALUE)
        for (limit in limits) {
            activateCase(false, AlarmSetting.LIGHT_VIBRATE_AND_BEEP, limit, 180, 0.0, profile)
            activateCase(false, AlarmSetting.LIGHT_VIBRATE_AND_BEEP, 40, limit, 0.0, profile)
        }
        // A limit of 0 steps: both limits at once, before a profile that is too long, and after
        // a profile that is refused. No value of the seeded generator is used here.
        activateCase(false, AlarmSetting.LIGHT_VIBRATE_AND_BEEP, 0, 0, 0.0, profile)
        activateCase(false, AlarmSetting.LIGHT_VIBRATE_AND_BEEP, 0, 180, 0.0, List(79) { index -> Entry(1.0, index * 600) })
        activateCase(false, AlarmSetting.LIGHT_VIBRATE_AND_BEEP, 40, 0, 0.0, listOf(Entry(1.0, 60)))
        val tdds = listOf(
            0.0, -0.0, 0.04, 0.05, 0.09, 0.1, 0.149, 0.15, 12.34, 53.15, 100.0, 3276.75, 3276.79, 3276.8, 1e9,
            -0.01, -0.04, -0.05, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        ) + List(40) { random.between(0, 20000) / 100.0 }
        for (tdd in tdds) activateCase(true, AlarmSetting.BEEP_ONLY, 40, 180, tdd, profile)
        for (entries in profileInputs()) activateCase(false, AlarmSetting.LIGHT_AND_VIBRATE, 25, 90, 7.5, entries)
        repeat(40) {
            activateCase(random.below(2) == 1, random.pick(AlarmSetting.entries), random.between(0, 3276), random.between(0, 3276), random.between(0, 30000) / 100.0, plainProfile(random, random.between(1, 48)))
        }

        // Set patch.
        fun setPatchCase(expiration: Boolean, alarm: AlarmSetting, hourly: Int, daily: Int) {
            val request = SetPatchPacket(protocolState(expiration, alarm, hourly, daily)).getRequest()
            var expect = expectLimits(hourly, daily)
            if (expect == "ok") expect = expectNoZeroLimit(hourly, daily)
            cases += "enc set_patch $expect ${flag(expiration)} ${alarm.code} $hourly $daily ${hex(request)}"
        }
        for (alarm in AlarmSetting.entries) for (expiration in listOf(false, true)) setPatchCase(expiration, alarm, 40, 180)
        for (limit in limits) {
            setPatchCase(false, AlarmSetting.LIGHT_AND_VIBRATE, limit, 180)
            setPatchCase(true, AlarmSetting.LIGHT_AND_VIBRATE, 40, limit)
        }
        setPatchCase(false, AlarmSetting.LIGHT_AND_VIBRATE, 0, 0)
        repeat(40) { setPatchCase(random.below(2) == 1, random.pick(AlarmSetting.entries), random.between(0, 3276), random.between(0, 3276)) }

        // Clear alarm.
        for (type in listOf(0, 1, 2, 3, 4, 5, 255, 256, 4095, 65535) + List(10) { random.between(0, 65535) }) {
            cases += "enc clear_alarm ok $type ${hex(ClearPumpAlarmPacket(type).getRequest())}"
        }
        for (type in listOf(-1, 65536, Int.MAX_VALUE, Int.MIN_VALUE)) cases += "enc clear_alarm wrap $type ${hex(ClearPumpAlarmPacket(type).getRequest())}"

        // Get record.
        fun getRecordCase(index: Int, patchId: Long) {
            val expect = if (index in 0..65535 && patchId in 0L..65535L) "ok" else "wrap"
            val request = GetRecordPacket(RecordingProtocolState(knownPatchId = patchId), index).getRequest()
            cases += "enc get_record $expect $index $patchId ${hex(request)}"
        }
        getRecordCase(4, 146)
        for (index in listOf(0, 1, 255, 256, 65535)) for (patchId in listOf(0L, 1L, 255L, 256L, 65535L)) getRecordCase(index, patchId)
        repeat(20) { getRecordCase(random.between(0, 65535), random.between(0, 65535).toLong()) }
        for ((index, patchId) in listOf(-1 to 1L, 65536 to 1L, 1 to -1L, 1 to 65536L, 1 to 0x100000001L, Int.MIN_VALUE to Long.MIN_VALUE)) getRecordCase(index, patchId)
        return cases
    }

    // ---- answers ----

    /** A message as [app.aaps.pump.medtrum.comm.ReadDataPacket] hands it on: 4 header bytes, the response code, the fields. */
    internal fun answer(random: SplitMix64, opCode: Int, responseCode: Int, fields: ByteArray): ByteArray {
        val size = 6 + fields.size + 1
        return byteArrayOf(size.toByte(), opCode.toByte(), random.next().toByte(), 0) + responseCode.toByteArray(2) + fields
    }

    /** Runs [packet] over [message]. Gives `ok`, `wait`, `fail` or `throw`. */
    internal fun outcome(packet: MedtrumPacket, message: ByteArray): String {
        val success = try {
            packet.handleResponse(message)
        } catch (_: Exception) {
            return "throw"
        }
        return if (success) "ok" else if (packet.failed) "fail" else "wait"
    }

    /** One answer reader: its name in the file, its op code, the least length, and how to run it. */
    private class Reader(
        val name: String,
        val opCode: Int,
        val minLength: Int,
        /** Makes the fields of a good answer. */
        val fields: (SplitMix64) -> ByteArray,
        /** Runs the real packet class and gives the result text. */
        val run: (ByteArray) -> String,
    )

    private fun basalFields(random: SplitMix64): ByteArray =
        byteArrayOf(random.below(42).toByte()) + le(random.between(0, 4095).toLong(), 2) + random.bytes(2) + random.bytes(2) + random.bytes(4)

    private fun basalText(update: BasalUpdate): String = "${update.type.ordinal} ${bits(update.rate)} ${update.sequence} ${update.patchId} ${update.startTime}"

    private fun basalReader(name: String, opCode: Int, packet: (RecordingProtocolState) -> MedtrumPacket): Reader =
        Reader(name, opCode, 17, ::basalFields) { message ->
            val state = RecordingProtocolState()
            val result = outcome(packet(state), message)
            if (result == "ok") "ok ${basalText(state.basalUpdates.single())}" else result.also { check(state.basalUpdates.isEmpty()) }
        }

    private fun ackReader(name: String, opCode: Int, packet: () -> MedtrumPacket): Reader =
        Reader(name, opCode, 6, { random -> random.bytes(random.below(3)) }) { message -> outcome(packet(), message) }

    private fun readers(): List<Reader> = listOf(
        Reader("authorize", 5, 11, { it.bytes(5) }) { message ->
            val state = RecordingProtocolState()
            val result = outcome(AuthorizePacket(state), message)
            if (result == "ok") "ok ${state.written.getValue("deviceType")} ${state.written.getValue("swVersion")}" else result
        },
        Reader("get_device_type", 6, 11, { it.bytes(5) }) { message ->
            val packet = GetDeviceTypePacket()
            val result = outcome(packet, message)
            if (result == "ok") "ok ${packet.deviceType} ${packet.deviceSN}" else result
        },
        Reader("get_time", 11, 10, { it.bytes(4) }) { message ->
            val state = RecordingProtocolState()
            val result = outcome(GetTimePacket(state), message)
            if (result == "ok") "ok ${state.written.getValue("lastTimeReceivedFromPump")}" else result
        },
        basalReader("set_basal_profile", 21) { SetBasalProfilePacket(it, basalProfile = byteArrayOf(0)) },
        basalReader("set_temp_basal", 24) { SetTempBasalPacket(it, absoluteRate = 0.0, durationInMinutes = 0) },
        basalReader("cancel_temp_basal", 25) { CancelTempBasalPacket(it) },
        Reader("activate", 18, 25, { it.bytes(8) + basalFields(it) }) { message ->
            val state = RecordingProtocolState()
            val result = outcome(ActivatePacket(state, byteArrayOf(0)), message)
            if (result == "ok") {
                val update = state.basalUpdates.single()
                val (patchId, sequence, _) = state.newPatches.single()
                check(sequence == update.sequence && update.receivedTime == state.written.getValue("lastTimeReceivedFromPump"))
                "ok $patchId ${update.receivedTime} ${basalText(update)}"
            } else result
        },
        Reader("stop_patch", 31, 10, { it.bytes(4) }) { message ->
            val state = RecordingProtocolState()
            val result = outcome(StopPatchPacket(state), message)
            if (result == "ok") state.stopUpdates.single().let { "ok ${it.first} ${it.second}" } else result
        },
        ackReader("subscribe", 4) { SubscribePacket() },
        ackReader("set_time", 10) { SetTimePacket(RecordingProtocolState(), MedtrumTimeUtil { A_NOW_MILLIS }) },
        ackReader("set_time_zone", 12) { SetTimeZonePacket(RecordingProtocolState(), 60) },
        ackReader("prime", 16) { PrimePacket() },
        ackReader("set_bolus", 19) { SetBolusPacket(1.0) },
        ackReader("cancel_bolus", 20) { CancelBolusPacket() },
        ackReader("set_patch", 35) { SetPatchPacket(RecordingProtocolState()) },
        ackReader("clear_alarm", 115) { ClearPumpAlarmPacket(4) },
        ackReader("resume_pump", 29) { ResumePumpPacket() },
    )

    private fun answerCases(): List<String> {
        val random = SplitMix64(seed = 208L)
        val cases = mutableListOf<String>()
        for (reader in readers()) {
            fun case(kind: String, message: ByteArray, wanted: String? = null) {
                val result = reader.run(message)
                if (wanted != null) check(result.substringBefore(' ') == wanted) { "${reader.name} $kind ${hex(message)}: the case was made for '$wanted' and the Kotlin code gives '$result'" }
                cases += "dec ${reader.name} $kind ${hex(message)} $result"
            }
            val hasFields = reader.minLength > 6
            // Good answers, some with more bytes than needed.
            repeat(if (hasFields) 12 else 3) { round ->
                val extra = if (round % 2 == 1) random.bytes(random.between(1, 5)) else ByteArray(0)
                case("good", answer(random, reader.opCode, 0, reader.fields(random) + extra), "ok")
            }
            // One good answer of the least length, cut at each length.
            val least = answer(random, reader.opCode, 0, reader.fields(random)).copyOf(reader.minLength)
            case("good", least, "ok")
            for (length in 0 until reader.minLength) case("short", least.copyOf(length), "fail")
            // Another op code. The response code does not matter then.
            for (other in listOf(reader.opCode xor 1, reader.opCode + 1, 0, 255)) {
                case("wrong_opcode", answer(random, other, 0, reader.fields(random)), "fail")
            }
            case("wrong_opcode", answer(random, reader.opCode xor 0x40, 16384, reader.fields(random)), "fail")
            // "Wait", with and without fields.
            case("waiting", answer(random, reader.opCode, 16384, ByteArray(0)), "wait")
            case("waiting", answer(random, reader.opCode, 16384, reader.fields(random)), "wait")
            // Error codes. 64 is the low byte of 16384 alone and 16385 is next to it.
            for (code in listOf(1, 2, 64, 255, 256, 16383, 16385, 0x8000, 65535)) {
                case("pump_error", answer(random, reader.opCode, code, reader.fields(random)), "fail")
            }
            case("pump_error", answer(random, reader.opCode, 1, ByteArray(0)), "fail")
            // Any bytes: 20 of any length, 20 with the right op code and a good response code.
            repeat(20) { case("random", random.bytes(random.below(41))) }
            repeat(20) {
                val message = random.bytes(random.between(6, 40))
                message[1] = reader.opCode.toByte()
                message[4] = 0
                message[5] = 0
                case("random", message)
            }
        }
        // The basal type of an answer: every type of the list, and numbers that are not in it.
        for (reader in readers().filter { it.name in listOf("set_basal_profile", "set_temp_basal", "cancel_temp_basal", "activate") }) {
            val typeAt = if (reader.name == "activate") 14 else 6
            for (type in (0..41) + listOf(42, 43, 100, 128, 255)) {
                val message = answer(random, reader.opCode, 0, reader.fields(random))
                message[typeAt] = type.toByte()
                val result = reader.run(message)
                check((result == "throw") == (type > 41))
                cases += "dec ${reader.name} ${if (type > 41) "bad_basal_type" else "good"} ${hex(message)} $result"
            }
            // The rate at the ends of its 2 bytes.
            for (rate in listOf(0, 1, 800, 801, 4095, 4096, 65535)) {
                val message = answer(random, reader.opCode, 0, reader.fields(random))
                le(rate.toLong(), 2).copyInto(message, typeAt + 1)
                cases += "dec ${reader.name} good ${hex(message)} ${reader.run(message)}"
            }
        }
        return cases
    }
}
