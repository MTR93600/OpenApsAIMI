package app.aaps.plugins.source

/**
 * Where the CoreNFC adapter is plugged in.
 *
 * [hook] is null in this lot. The status screen then says NFC is unavailable. A free Apple
 * developer account cannot use CoreNFC, and the iOS simulator has no NFC radio.
 *
 * `Libre3NfcReaderIos.start` runs on the main thread and calls back on the main thread. It does
 * not implement [Libre3NfcScanHook]. The plug-in is a small adapter from `Libre3NfcScanResult` to
 * [Libre3NfcScanOutcome], assigned here when a scan is offered, not while the dependency graph is
 * built:
 *
 * `Libre3IosNfc.hook = adapter`
 *
 * This object does not construct `Libre3IosPlatform`.
 */
object Libre3IosNfc {

    var hook: Libre3NfcScanHook? = null
}
