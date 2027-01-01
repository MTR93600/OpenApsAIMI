package app.aaps.plugins.source.libre3.ports

import androidx.compose.runtime.Composable
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag

/**
 * What the screens of the driver need of the phone itself: NFC, the Bluetooth permission, its settings and its share
 * sheet. One implementation for each platform that has this driver.
 */
interface Libre3Phone {

    /** Null when the phone has no NFC. */
    fun isNfcOn(): Boolean?

    fun isBluetoothAllowed(): Boolean

    /** A phone that does not tell counts as on, as in the other drivers. */
    fun isBluetoothOn(): Boolean

    fun openNfcSettings()

    fun shareLog(text: String)

    /**
     * While it is on the screen, each sensor that is held to the phone goes to [onTag], and to no other app. It is on
     * only there: a sensor touched anywhere else in AAPS is not read.
     */
    @Composable
    fun NfcReader(onTag: (Libre3NfcTag) -> Unit)

    /** Gives a function that asks the user for the Bluetooth permission. [onAnswer] runs after each answer. */
    @Composable
    fun rememberPermissionRequest(onAnswer: () -> Unit): () -> Unit
}
