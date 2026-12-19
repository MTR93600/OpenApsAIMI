package app.aaps.pump.medtrum.comm.packets

import app.aaps.pump.medtrum.comm.MedtrumLogger
import app.aaps.pump.medtrum.comm.MedtrumProtocolState
import app.aaps.pump.medtrum.comm.enums.BasalType
import app.aaps.pump.medtrum.comm.enums.CommandType.ACTIVATE
import app.aaps.pump.medtrum.extension.toByte
import app.aaps.pump.medtrum.extension.toByteArray
import app.aaps.pump.medtrum.extension.toInt
import app.aaps.pump.medtrum.extension.toLong
import app.aaps.pump.medtrum.util.MedtrumTimeUtil
import kotlin.math.round

/**
 * Activates a new patch. Ported from the Android driver (pump/medtrum).
 *
 * The Android version computed TDD via `tddCalculator.calculateToday()` (a suspend database query)
 * and synced via `pumpSync`. Here the TDD value is an explicit constructor parameter [tddToday]
 * (a platform seam — the M3 layer supplies it), and the response handling updates [state] only.
 *
 * @param basalProfile the basal profile, see `MedtrumPump.buildMedtrumProfileArray`
 * @param tddToday the insulin of today in U, as the rest of AAPS counts it.
 * @param concentration the concentration of the insulin in the new patch. The patch counts insulin
 * in its own units: one patch unit is [concentration] × U.
 */
class ActivatePacket(
    private val state: MedtrumProtocolState,
    private val basalProfile: ByteArray,
    private val tddToday: Double = 0.0,
    private val concentration: Double = 1.0,
    private val timeUtil: MedtrumTimeUtil = MedtrumTimeUtil(),
    logger: MedtrumLogger = MedtrumLogger.NO_OP
) : MedtrumPacket(logger) {

    companion object {

        /**
         * The largest number a two-byte field of this command can carry: the hourly maximum, the
         * daily maximum and the insulin of today.
         */
        internal const val MAX_TWO_BYTE_STEPS = 65_535

        /**
         * [steps] as the command carries it, never above [MAX_TWO_BYTE_STEPS].
         *
         * `toByteArray(2)` keeps the low byte of each place, so a larger number came out as a small
         * one: 65536 steps went out as 0. The insulin of today then told the patch that nothing had
         * been given, and a maximum told it almost nothing was allowed. The command cannot say more
         * than the field holds, so it says the most it can.
         *
         * A value that is not a number gives 0, as it did before.
         */
        internal fun twoByteSteps(steps: Double): Int = steps.coerceIn(0.0, MAX_TWO_BYTE_STEPS.toDouble()).toInt()

        private const val RESP_PATCH_ID_START = 6
        private const val RESP_PATCH_ID_END = RESP_PATCH_ID_START + 4
        private const val RESP_TIME_START = 10
        private const val RESP_TIME_END = RESP_TIME_START + 4
        private const val RESP_BASAL_TYPE_START = 14
        private const val RESP_BASAL_TYPE_END = RESP_BASAL_TYPE_START + 1
        private const val RESP_BASAL_VALUE_START = 15
        private const val RESP_BASAL_VALUE_END = RESP_BASAL_VALUE_START + 2
        private const val RESP_BASAL_SEQUENCE_START = 17
        private const val RESP_BASAL_SEQUENCE_END = RESP_BASAL_SEQUENCE_START + 2
        private const val RESP_BASAL_PATCH_ID_START = 19
        private const val RESP_BASAL_PATCH_ID_END = RESP_BASAL_PATCH_ID_START + 2
        private const val RESP_BASAL_START_TIME_START = 21
        private const val RESP_BASAL_START_TIME_END = RESP_BASAL_START_TIME_START + 4
    }

    init {
        opCode = ACTIVATE.code
        expectedMinRespLength = RESP_BASAL_START_TIME_END
    }

    override fun getRequest(): ByteArray {
        /**
         * byte 0: opCode
         * byte 1: autoSuspendEnable         // Value for auto mode, not used for AAPS
         * byte 2: autoSuspendTime           // Value for auto mode, not used for AAPS
         * byte 3: expirationTimer           // Expiration timer, 0 = no expiration 1 = 12 hour reminder and expiration after 3 days
         * byte 4: alarmSetting              // See AlarmSetting
         * byte 5: lowSuspend                // Value for auto mode, not used for AAPS
         * byte 6: predictiveLowSuspend      // Value for auto mode, not used for AAPS
         * byte 7: predictiveLowSuspendRange // Value for auto mode, not used for AAPS
         * byte 8-9: hourlyMaxInsulin        // Max hourly dose of insulin, divided by 0.05
         * byte 10-11: dailyMaxSet           // Max daily dose of insulin, divided by 0.05
         * byte 12-13: tddToday              // Current TDD (of present day), divided by 0.05
         * byte 14: 1                        // Always 1
         * bytes 15 - end                    // Basal profile > see MedtrumPump
         */

        val autoSuspendEnable: Byte = 0
        val autoSuspendTime: Byte = 12 // Not sure why, but pump needs this in order to activate

        val patchExpiration: Byte = state.desiredPatchExpiration.toByte()
        val alarmSetting: Byte = state.desiredAlarmSetting.code

        val lowSuspend: Byte = 0
        val predictiveLowSuspend: Byte = 0
        val predictiveLowSuspendRange: Byte = 30 // Not sure why, but pump needs this in order to activate

        val hourlyMaxInsulin: Int = twoByteSteps(round(state.desiredHourlyMaxInsulin / 0.05))
        val dailyMaxInsulin: Int = twoByteSteps(round(state.desiredDailyMaxInsulin / 0.05))
        // The TDD of today is in U, the patch adds to it in patch units and compares it with its daily maximum.
        // In U with U200 the patch counted twice the insulin of today, and could stop at once.
        // Round, as for the maximums: 12.35 / 0.05 is 246.99999999999997, and toInt() made it 246
        val currentTDD: Int = twoByteSteps(round(tddToday / concentration / 0.05))

        return byteArrayOf(opCode) + autoSuspendEnable + autoSuspendTime + patchExpiration + alarmSetting + lowSuspend + predictiveLowSuspend + predictiveLowSuspendRange + hourlyMaxInsulin.toByteArray(
            2
        ) + dailyMaxInsulin.toByteArray(2) + currentTDD.toByteArray(2) + 1.toByte() + basalProfile
    }

    override fun handleResponse(data: ByteArray): Boolean {
        val success = super.handleResponse(data)
        if (success) {
            val patchId = data.copyOfRange(RESP_PATCH_ID_START, RESP_PATCH_ID_END).toLong()
            val time = timeUtil.convertPumpTimeToSystemTimeMillis(data.copyOfRange(RESP_TIME_START, RESP_TIME_END).toLong())
            val basalType = enumValues<BasalType>()[data.copyOfRange(RESP_BASAL_TYPE_START, RESP_BASAL_TYPE_END).toInt()]
            val basalValue = data.copyOfRange(RESP_BASAL_VALUE_START, RESP_BASAL_VALUE_END).toInt() * 0.05
            val basalSequence = data.copyOfRange(RESP_BASAL_SEQUENCE_START, RESP_BASAL_SEQUENCE_END).toInt()
            val basalPatchId = data.copyOfRange(RESP_BASAL_PATCH_ID_START, RESP_BASAL_PATCH_ID_END).toLong()
            val basalStartTime = timeUtil.convertPumpTimeToSystemTimeMillis(data.copyOfRange(RESP_BASAL_START_TIME_START, RESP_BASAL_START_TIME_END).toLong())

            state.lastTimeReceivedFromPump = time
            // Use the time of the patch, not of the phone. The answer comes in some BLE frames, so the phone time
            // was a few seconds after the start of the patch. The site change and the insulin change then did not
            // have the time that the patch gives later as its start time.
            // A notification can register the new patch with that start time before this answer is complete.
            // Then do not register it again: with another time, the two changes were stored twice.
            if (state.patchId != patchId) state.handleNewPatch(patchId, basalSequence, time)
            else logger.debug("PUMPCOMM", "ActivatePacket: patch $patchId is already registered")

            // Update the actual basal profile
            state.actualBasalProfile = basalProfile
            state.handleBasalStatusUpdate(basalType, basalValue, basalSequence, basalPatchId, basalStartTime, time)
        }

        return success
    }
}
