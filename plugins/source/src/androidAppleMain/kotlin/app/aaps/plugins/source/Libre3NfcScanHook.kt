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
 * Optional NFC reader for the Libre 3 start step.
 *
 * This lot does not implement CoreNFC. `Libre3IosNfc` holds no reader, so the scan stays
 * unavailable. The CoreNFC lot plugs one reader in with a single assignment on that object.
 *
 * ⚠️ ASYNC IMPACT: [startScan] may block while the tag answers. Do not run it on the main thread.
 * [onFinished] may be called from a background thread. The screen must not assume the main thread.
 */
interface Libre3NfcScanHook {

    fun availability(): Libre3NfcAvailability

    fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit)
}
