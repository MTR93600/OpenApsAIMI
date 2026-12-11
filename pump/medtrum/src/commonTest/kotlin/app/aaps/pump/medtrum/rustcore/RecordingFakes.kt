package app.aaps.pump.medtrum.rustcore

import app.aaps.pump.medtrum.comm.MedtrumBasalRecord
import app.aaps.pump.medtrum.comm.MedtrumBolusRecord
import app.aaps.pump.medtrum.comm.MedtrumLogger
import app.aaps.pump.medtrum.comm.MedtrumProtocolState
import app.aaps.pump.medtrum.comm.MedtrumRecordSync
import app.aaps.pump.medtrum.comm.MedtrumTddRecord
import app.aaps.pump.medtrum.comm.enums.AlarmSetting
import app.aaps.pump.medtrum.comm.enums.AlarmState
import app.aaps.pump.medtrum.comm.enums.BasalType
import app.aaps.pump.medtrum.comm.enums.MedtrumPumpState

/** One call of `handleBasalStatusUpdate`. [receivedTime] is null for the call without it. */
internal data class BasalUpdate(val type: BasalType, val rate: Double, val sequence: Int, val patchId: Long, val startTime: Long, val receivedTime: Long?)

/** One call of `handleBolusStatusUpdate`. */
internal data class BolusUpdate(val type: Int, val completed: Boolean, val delivered: Double)

/**
 * A pump state for the vector generators. It keeps what a packet class writes into it, so that
 * the generator can print every value that the real Kotlin code read from a message.
 *
 * The start values are chosen so that a packet always writes: the Kotlin code skips a write when
 * the new value is the old one, and a skipped write could not be seen.
 * - [lastBasalRate] is NaN, which is equal to nothing, so a basal field is always handed on.
 * - [currentSequenceNumber] is -1, under every sequence number of a message.
 * - [patchStartTime] and [deviceType] have values that no message can hold.
 *
 * [patchId] is the patch id that the packet compares with; nothing here changes it.
 */
internal class RecordingProtocolState(knownPatchId: Long = 0L) : MedtrumProtocolState {

    /** The name of each value that was written, with the last value. */
    val written = mutableMapOf<String, Any?>()
    val basalUpdates = mutableListOf<BasalUpdate>()
    val bolusUpdates = mutableListOf<BolusUpdate>()
    val stopUpdates = mutableListOf<Pair<Int, Long>>()
    val newPatches = mutableListOf<Triple<Long, Int, Long>>()

    override var pumpSN: Long = 0L
    override var deviceType: Int = -1
        set(value) {
            field = value
            written["deviceType"] = value
        }
    override var swVersion: String = ""
        set(value) {
            field = value
            written["swVersion"] = value
        }
    override var patchId: Long = knownPatchId
    override var patchSessionToken: Long = 0L
    override var patchStartTime: Long = Long.MIN_VALUE
        set(value) {
            field = value
            written["patchStartTime"] = value
        }
    override var currentSequenceNumber: Int = -1
        set(value) {
            field = value
            written["currentSequenceNumber"] = value
        }
    override var syncedSequenceNumber: Int = -1
        set(value) {
            field = value
            written["syncedSequenceNumber"] = value
        }
    override var desiredPatchExpiration: Boolean = false
    override var desiredAlarmSetting: AlarmSetting = AlarmSetting.LIGHT_VIBRATE_AND_BEEP
    override var desiredHourlyMaxInsulin: Int = 0
    override var desiredDailyMaxInsulin: Int = 0
    override var actualBasalProfile: ByteArray = byteArrayOf(0)
    override var pumpTimeZoneOffset: Int = 0
    override var pumpState: MedtrumPumpState = MedtrumPumpState.NONE
    override var activeAlarms: MutableSet<AlarmState> = mutableSetOf()
    override var pumpWarning: AlarmState = AlarmState.NONE
    override var primeProgress: Int = 0
        set(value) {
            field = value
            written["primeProgress"] = value
        }
    override var reservoir: Double = 0.0
        set(value) {
            field = value
            written["reservoir"] = value
        }
    override var batteryVoltage_A: Double = 0.0
        set(value) {
            field = value
            written["batteryVoltage_A"] = value
        }
    override var batteryVoltage_B: Double = 0.0
        set(value) {
            field = value
            written["batteryVoltage_B"] = value
        }
    override var lastBolusTime: Long? = null
    override var lastBolusAmount: Double? = null
    override var lastBasalStartTime: Long = 0L
    override var lastBasalRate: Double = Double.NaN
    override var lastTimeReceivedFromPump: Long = 0L
        set(value) {
            field = value
            written["lastTimeReceivedFromPump"] = value
        }
    override var suspendTime: Long = 0L
        set(value) {
            field = value
            written["suspendTime"] = value
        }
    override var patchAge: Long = 0L
        set(value) {
            field = value
            written["patchAge"] = value
        }

    override fun handleBasalStatusUpdate(basalType: BasalType, basalValue: Double, basalSequence: Int, basalPatchId: Long, basalStartTime: Long) {
        basalUpdates += BasalUpdate(basalType, basalValue, basalSequence, basalPatchId, basalStartTime, null)
    }

    override fun handleBasalStatusUpdate(basalType: BasalType, basalRate: Double, basalSequence: Int, basalPatchId: Long, basalStartTime: Long, receivedTime: Long) {
        basalUpdates += BasalUpdate(basalType, basalRate, basalSequence, basalPatchId, basalStartTime, receivedTime)
    }

    override fun handleBolusStatusUpdate(bolusType: Int, bolusCompleted: Boolean, amountDelivered: Double) {
        bolusUpdates += BolusUpdate(bolusType, bolusCompleted, amountDelivered)
    }

    override fun handleStopStatusUpdate(stopSequence: Int, stopPatchId: Long) {
        stopUpdates += stopSequence to stopPatchId
    }

    override fun handleNewPatch(newPatchId: Long, sequenceNumber: Int, newStartTime: Long) {
        newPatches += Triple(newPatchId, sequenceNumber, newStartTime)
    }

    override fun addAlarm(alarmState: AlarmState) = Unit
    override fun removeAlarm(alarmState: AlarmState) = Unit
    override fun clearAlarmState() = Unit
}

/**
 * Keeps every log line of a packet class. A few values of a message are read by the Kotlin code
 * and only logged (the alarm flags, the patch id of the storage field, the head of a record), so
 * the generators take them from the log text. If such a log text changes, the generator stops
 * with a clear message.
 */
internal class RecordingLogger : MedtrumLogger {

    val lines = mutableListOf<String>()

    override fun debug(tag: String, message: String) {
        lines += message
    }

    override fun error(tag: String, message: String) {
        lines += message
    }

    override fun warn(tag: String, message: String) {
        lines += message
    }

    /** The text after [key] in the one log line that holds it, up to the next `,` or the end. Null when no line holds [key]. */
    fun valueAfter(key: String): String? {
        val found = lines.filter { it.contains(key) }
        check(found.size <= 1) { "More than one log line with '$key': $found" }
        return found.firstOrNull()?.substringAfter(key)?.substringBefore(',')?.trim()
    }

    fun has(key: String): Boolean = lines.any { it.contains(key) }
}

/** Keeps the records that `GetRecordPacket` hands on. */
internal class RecordingRecordSync : MedtrumRecordSync {

    val boluses = mutableListOf<MedtrumBolusRecord>()
    val basals = mutableListOf<MedtrumBasalRecord>()
    val tdds = mutableListOf<MedtrumTddRecord>()

    override fun syncBolusRecord(record: MedtrumBolusRecord, pumpSerialHex: String) {
        boluses += record
    }

    override fun syncBasalRecord(record: MedtrumBasalRecord, pumpSerialHex: String) {
        basals += record
    }

    override fun syncTddRecord(record: MedtrumTddRecord, pumpSerialHex: String) {
        tdds += record
    }
}
