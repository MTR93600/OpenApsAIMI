package app.aaps.plugins.source

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.libre3.nfc.Libre3NfcFailure

/**
 * What a screen needs to know before it offers an NFC scan.
 *
 * [reason] is shown when [available] is false. It is null when the scan can run.
 */
data class Libre3NfcAvailability(
    val available: Boolean,
    val reason: TextRef? = null,
)

/**
 * One finished NFC scan.
 *
 * [Stored.serial] is the full serial. The screen masks it before showing it. Do not log it.
 */
sealed class Libre3NfcScanOutcome {

    data class Stored(val serial: String, val generation: Int) : Libre3NfcScanOutcome()

    data class Failed(val failure: Libre3NfcFailure) : Libre3NfcScanOutcome()

    /** The sheet could not open. [Libre3NfcReaderIos.start] returned false, or the entitlement is missing. */
    data object Unavailable : Libre3NfcScanOutcome()
}

/**
 * Optional NFC scan for the iPhone screen.
 *
 * The iPhone reader is not this interface. A small adapter calls it and maps the result onto
 * [Libre3NfcScanOutcome]. `start` is called on the main thread and the callback returns there.
 *
 * ⚠️ ASYNC IMPACT: call [startScan] on the main thread. [onFinished] runs on the main thread too.
 * Do not block in either one.
 */
interface Libre3NfcScanHook {

    fun availability(): Libre3NfcAvailability

    fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit)
}
