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
}

/**
 * Optional NFC scan for the iPhone screen.
 *
 * This lot does not implement CoreNFC. `Libre3IosNfc.hook` stays null, so the scan button stays off.
 *
 * `Libre3NfcReaderIos` is not this interface. Its `start` is called on the main thread and delivers
 * the callback on the main thread. Wiring it is a small adapter from `Libre3NfcScanResult` to
 * [Libre3NfcScanOutcome], then one assignment of that adapter. It is not an assignment of the
 * reader itself.
 *
 * ⚠️ ASYNC IMPACT: call [startScan] on the main thread. [onFinished] runs on the main thread too.
 * Do not block in either one.
 */
interface Libre3NfcScanHook {

    fun availability(): Libre3NfcAvailability

    fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit)
}
