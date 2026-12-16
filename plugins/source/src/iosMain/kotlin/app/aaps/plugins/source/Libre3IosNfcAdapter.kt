package app.aaps.plugins.source

import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.plugins.libre3.Libre3CgmDrivers
import app.aaps.plugins.libre3.libre3IosIdentityStore
import app.aaps.plugins.libre3.libre3IosLoadIdentity
import app.aaps.plugins.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.libre3.nfc.libre3IosNfcReadingAvailable
import app.aaps.plugins.libre3.nfc.Libre3NfcReaderIos
import app.aaps.plugins.libre3.nfc.Libre3NfcSession

/**
 * Plugs [Libre3NfcReaderIos] into [Libre3NfcScanHook].
 *
 * The reader is not the hook. This adapter is. One reader stays for the life of the process.
 * The slot is read when the scan runs, so a change of slot does not build another reader.
 *
 * The veto is the same rule as Android: a sensor the other slot already holds is refused
 * before `A0` or `A8`. A store that did not finish is [Libre3NfcFailure.PHONE_STORAGE_FAILED],
 * and Bluetooth is not started.
 *
 * ⚠️ ASYNC IMPACT: [startScan] runs on the main thread. The reader calls back on the main thread.
 */
class Libre3IosNfcAdapter(
    private val slot: () -> SensorSlot,
) : Libre3NfcScanHook {

    private val session = Libre3NfcSession(
        store = { libre3IosIdentityStore(Libre3CgmDrivers.storeNamespace(slot())) },
        veto = { serial ->
            val other = if (slot() == SensorSlot.PRODUCTION) SensorSlot.STAGING else SensorSlot.PRODUCTION
            val stored = libre3IosLoadIdentity(Libre3CgmDrivers.storeNamespace(other))
            libre3HeldByOtherSlot(serial, stored?.serialNumber)
        },
    )

    private val reader = Libre3NfcReaderIos(session)

    override fun availability(): Libre3NfcAvailability {
        if (libre3IosNfcReadingAvailable()) return Libre3NfcAvailability(available = true)
        return Libre3NfcAvailability(
            available = false,
            reason = SourceStrings.libre3_ios_nfc_unavailable,
        )
    }

    override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) {
        val started = reader.start(
            onResult = { result ->
                val outcome = if (result.readyForBle) {
                    Libre3NfcScanOutcome.Stored(result.identity.serialNumber, result.identity.generation)
                } else {
                    Libre3NfcScanOutcome.Failed(Libre3NfcFailure.PHONE_STORAGE_FAILED)
                }
                onFinished(outcome)
            },
            onError = { failure -> onFinished(Libre3NfcScanOutcome.Failed(failure)) },
            onUnavailable = { },
        )
        if (!started) return
    }
}
