package app.aaps.plugins.source

/**
 * Where the CoreNFC adapter is plugged in.
 *
 * [Libre3IosHost] assigns [Libre3IosNfcAdapter] here. The reader is not this hook.
 * A free Apple account cannot use CoreNFC, and the iOS simulator has no NFC radio: the adapter
 * then reports the scan unavailable, and the button stays off.
 *
 * This object does not construct `Libre3IosPlatform`.
 */
object Libre3IosNfc {

    var hook: Libre3NfcScanHook? = null
}
