package app.aaps.pump.omnipod.dashctl.pod.command

import app.aaps.pump.omnipod.dashctl.pod.command.base.CommandType
import app.aaps.pump.omnipod.dashctl.pod.command.base.HeaderEnabledCommand
import app.aaps.pump.omnipod.dashctl.pod.command.base.builder.NonceEnabledCommandBuilder
import app.aaps.pump.omnipod.dashctl.pod.command.insulin.program.BolusShortInsulinProgramElement
import app.aaps.pump.omnipod.dashctl.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.dashctl.pod.util.MessageUtil
import app.aaps.pump.omnipod.dashctl.pod.util.PodByteBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * NOT SUPPORTED: extended bolus.
 *
 * Omnipod 5: with [Builder.setO5BolusInfo] the bolus part gets 5 more bytes at its end (body length 18
 * instead of 13): the bolus source (always 1, "typically 1" in OmnipodKit), then the meal and the
 * correction part of the bolus, each in tenth pulses (units x 200, rounded as Java `Math.round`). The
 * O5 pod needs this format; a Dash pod gets the 13-byte body as before. Ported from milos/o5
 * `pump/omnipod/common/.../ProgramBolusCommand.kt` (O5 part), same bytes.
 */
class ProgramBolusCommand private constructor(
    private val interlockCommand: ProgramInsulinCommand,
    uniqueId: Int,
    sequenceNumber: Short,
    multiCommandFlag: Boolean,
    private val programReminder: ProgramReminder,
    private val numberOfTenthPulses: Short,
    private val delayUntilFirstTenthPulseInUsec: Int,
    private val o5BolusInfo: O5BolusInfo?
) : HeaderEnabledCommand(CommandType.PROGRAM_BOLUS, uniqueId, sequenceNumber, multiCommandFlag) {

    /**
     * The O5-only end of the bolus part, see the class doc. [mealUnitsTenthPulses] and
     * [correctionUnitsTenthPulses] are 0 for the prime and the cannula bolus.
     */
    class O5BolusInfo(
        val bolusSource: Byte,
        val mealUnitsTenthPulses: Short,
        val correctionUnitsTenthPulses: Short
    )

    override val encoded: ByteArray
        get() {
            val length = if (o5BolusInfo != null) O5_LENGTH else LENGTH
            val bodyLength = if (o5BolusInfo != null) O5_BODY_LENGTH else BODY_LENGTH
            val bolusCommandBuffer = PodByteBuffer.allocate(length.toInt())
                .put(commandType.value)
                .put(bodyLength)
                .put(programReminder.encoded)
                .putShort(numberOfTenthPulses)
                .putInt(delayUntilFirstTenthPulseInUsec)
                .putShort(0.toShort()) // Extended bolus pulses
                .putInt(0) // Delay between tenth extended pulses in usec
            if (o5BolusInfo != null) {
                bolusCommandBuffer
                    .put(o5BolusInfo.bolusSource)
                    .putShort(o5BolusInfo.mealUnitsTenthPulses)
                    .putShort(o5BolusInfo.correctionUnitsTenthPulses)
            }
            val bolusCommand = bolusCommandBuffer.array()
            val interlockCommand = interlockCommand.encoded
            val header: ByteArray = encodeHeader(
                uniqueId,
                sequenceNumber,
                (bolusCommand.size + interlockCommand.size).toShort(),
                multiCommandFlag
            )
            return appendCrc(
                PodByteBuffer.allocate(header.size + interlockCommand.size + bolusCommand.size)
                    .put(header)
                    .put(interlockCommand)
                    .put(bolusCommand)
                    .array()
            )
        }

    override fun toString(): String {
        return "ProgramBolusCommand{" +
            "interlockCommand=" + interlockCommand +
            ", programReminder=" + programReminder +
            ", numberOfTenthPulses=" + numberOfTenthPulses +
            ", delayUntilFirstTenthPulseInUsec=" + delayUntilFirstTenthPulseInUsec +
            ", o5BolusInfo=" + (o5BolusInfo != null) +
            ", commandType=" + commandType +
            ", uniqueId=" + uniqueId +
            ", sequenceNumber=" + sequenceNumber +
            ", multiCommandFlag=" + multiCommandFlag +
            '}'
    }

    class Builder : NonceEnabledCommandBuilder<Builder, ProgramBolusCommand>() {

        private var numberOfUnits: Double? = null
        private var delayBetweenPulsesInEighthSeconds: Byte? = null
        private var programReminder: ProgramReminder? = null
        private var mealUnits: Double? = null
        private var correctionUnits: Double? = null

        fun setNumberOfUnits(numberOfUnits: Double): Builder {
            require(numberOfUnits > 0.0) { "Number of units should be greater than zero" }
            // Round, not cut: 16.15 * 1000 is 16149.99..., which a cut made 16149, so a bolus of 16.15 U was refused.
            // Same fix as the Android copy in pump/omnipod/common (commit dec98d6397), with a closer check.
            // Checked on the step itself, so an amount just off it (0.0749 U) is still refused.
            require(abs(numberOfUnits * 20 - (numberOfUnits * 20).roundToInt()) < 1e-6) { "Number of units must be dividable by 0.05" }
            this.numberOfUnits = (numberOfUnits * 100).roundToInt() / 100.0
            return this
        }

        fun setDelayBetweenPulsesInEighthSeconds(delayBetweenPulsesInEighthSeconds: Byte): Builder {
            this.delayBetweenPulsesInEighthSeconds = delayBetweenPulsesInEighthSeconds
            return this
        }

        fun setProgramReminder(programReminder: ProgramReminder): Builder {
            this.programReminder = programReminder
            return this
        }

        /**
         * Omnipod 5 only: selects the O5 format (see the class doc). Never call it for a Dash pod, which
         * takes the shorter format.
         */
        fun setO5BolusInfo(mealUnits: Double, correctionUnits: Double): Builder {
            this.mealUnits = mealUnits
            this.correctionUnits = correctionUnits
            return this
        }

        override fun buildCommand(): ProgramBolusCommand {
            requireNotNull(numberOfUnits) { "numberOfUnits can not be null" }
            requireNotNull(delayBetweenPulsesInEighthSeconds) { "delayBetweenPulsesInEighthSeconds can not be null" }
            requireNotNull(programReminder) { "programReminder can not be null" }

            val numberOfPulses = floor(numberOfUnits!! * 20 + 0.5).toLong().toShort()
            val byte10And11 = (numberOfPulses * delayBetweenPulsesInEighthSeconds!!).toShort()
            val interlockCommand = ProgramInsulinCommand(
                uniqueId!!,
                sequenceNumber!!,
                multiCommandFlag,
                nonce!!,
                listOf(BolusShortInsulinProgramElement(numberOfPulses)),
                calculateChecksum(0x01.toByte(), byte10And11, numberOfPulses),
                0x01.toByte(),
                byte10And11,
                numberOfPulses,
                ProgramInsulinCommand.DeliveryType.BOLUS
            )
            val delayUntilFirstTenthPulseInUsec = delayBetweenPulsesInEighthSeconds!! / 8 * 100000
            // Java Math.round, as upstream: Kotlin roundToLong also rounds a tie up.
            val o5BolusInfo = mealUnits?.let { meal ->
                O5BolusInfo(
                    bolusSource = O5_BOLUS_SOURCE,
                    mealUnitsTenthPulses = (meal * 200).roundToLong().toShort(),
                    correctionUnitsTenthPulses = ((correctionUnits ?: 0.0) * 200).roundToLong().toShort()
                )
            }
            return ProgramBolusCommand(
                interlockCommand,
                uniqueId!!,
                sequenceNumber!!,
                multiCommandFlag,
                programReminder!!,
                (numberOfPulses * 10).toShort(),
                delayUntilFirstTenthPulseInUsec,
                o5BolusInfo
            )
        }
    }

    companion object {

        private const val LENGTH: Short = 15
        private const val BODY_LENGTH: Byte = 13
        private const val O5_LENGTH: Short = 20
        private const val O5_BODY_LENGTH: Byte = 18
        private const val O5_BOLUS_SOURCE: Byte = 1

        private fun calculateChecksum(numberOfSlots: Byte, byte10And11: Short, numberOfPulses: Short): Short {
            return MessageUtil.calculateChecksum(
                PodByteBuffer.allocate(7)
                    .put(numberOfSlots)
                    .putShort(byte10And11)
                    .putShort(numberOfPulses)
                    .putShort(numberOfPulses)
                    .array()
            )
        }
    }
}
