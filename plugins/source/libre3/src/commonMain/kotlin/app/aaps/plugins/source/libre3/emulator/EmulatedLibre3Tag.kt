package app.aaps.plugins.source.libre3.emulator

import app.aaps.plugins.source.libre3.nfc.Libre3NfcCommands
import app.aaps.plugins.source.libre3.nfc.Libre3NfcException
import app.aaps.plugins.source.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTransceiver
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids

/**
 * An emulated sensor in the NFC field: the patch info, the activation of a new sensor and the take-over of a running one,
 * in the layouts of the captured frames of the LibreCRKit tests (pin `a86b92f`). Each gives a new PIN. A take-over by
 * another phone drops the pairing key of the phone before: that phone needs a first pairing.
 */
class EmulatedLibre3Tag internal constructor(private val emulator: Libre3Emulator, override val id: ByteArray) : Libre3NfcTag {

    override suspend fun <T> connected(block: suspend (Libre3NfcTransceiver) -> T): T {
        val sensor = emulator.sensorForTag(id) ?: throw Libre3NfcException("the emulated sensor is not in the field", Libre3NfcFailure.LINK_LOST)
        // The same check of the answer flag as the NFC of the phone makes.
        return block(Libre3NfcTransceiver { frame -> Libre3NfcCommands.checkAnswerFlag(answer(sensor, frame)) })
    }

    private fun answer(sensor: Libre3Emulator.Sensor, frame: ByteArray): ByteArray {
        if (frame.size < 2) throw Libre3NfcException("an empty command", Libre3NfcFailure.LINK_LOST)
        return when (frame[1]) {
            Libre3NfcUids.CMD_PATCH_INFO      -> emulator.patchInfo(sensor)
            Libre3NfcUids.CMD_ACTIVATE,
            Libre3NfcUids.CMD_SWITCH_RECEIVER -> emulator.activate(sensor, frame)
            else                              -> byteArrayOf(0x01, 0x0F) // error flag: not a command this emulator knows
        }
    }
}
