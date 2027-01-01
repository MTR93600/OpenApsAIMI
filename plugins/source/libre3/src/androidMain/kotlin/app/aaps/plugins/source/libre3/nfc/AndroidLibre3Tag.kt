package app.aaps.plugins.source.libre3.nfc

import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.NfcV
import app.aaps.plugins.source.libre3.Libre3Log
import app.aaps.plugins.source.libre3.Libre3LogMarkers
import java.io.IOException

/**
 * A Libre 3 sensor that Android gave to the app, over NFC-V (ISO 15693). On Android the whole frame is built by hand,
 * because `NfcV.transceive` does not add the flag, the command code and the manufacturer code.
 */
class AndroidLibre3Tag(private val tag: Tag) : Libre3NfcTag {

    override val id: ByteArray get() = tag.id

    override suspend fun <T> connected(block: suspend (Libre3NfcTransceiver) -> T): T {
        val nfc = NfcV.get(tag) ?: run {
            Libre3Log.e("${Libre3LogMarkers.ERROR}: the NFC tag is not NfcV, not a Libre 3 sensor")
            throw Libre3NfcException("the tag is not NfcV", Libre3NfcFailure.NOT_A_LIBRE3_SENSOR)
        }
        return try {
            nfc.use {
                nfc.connect()
                block(Libre3NfcTransceiver { frame -> Libre3NfcCommands.checkAnswerFlag(nfc.send(frame)) })
            }
        } catch (e: IOException) {
            // The tag left the field, usually because the phone moved away too early.
            throw Libre3NfcException("the NFC link failed, ${e::class.simpleName}", Libre3NfcFailure.LINK_LOST)
        }
    }

    private fun NfcV.send(frame: ByteArray): ByteArray =
        try {
            transceive(frame)
        } catch (e: TagLostException) {
            throw Libre3NfcException("the tag left the field", Libre3NfcFailure.LINK_LOST)
        }
}
