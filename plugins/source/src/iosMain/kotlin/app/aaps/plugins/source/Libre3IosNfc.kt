package app.aaps.plugins.source

/**
 * Where the CoreNFC reader is plugged in.
 *
 * [hook] is null in this lot. The status screen then says NFC is unavailable. A free Apple
 * developer account cannot use CoreNFC, and the iOS simulator has no NFC radio.
 *
 * When the CoreNFC reader lands, one line replaces the hook. Do it where a scan is offered, not
 * while the dependency graph is built:
 *
 * `Libre3IosNfc.hook = theReader`
 *
 * The reader implements [Libre3NfcScanHook]. This object does not construct `Libre3IosPlatform`.
 */
object Libre3IosNfc {

    var hook: Libre3NfcScanHook? = null
}
