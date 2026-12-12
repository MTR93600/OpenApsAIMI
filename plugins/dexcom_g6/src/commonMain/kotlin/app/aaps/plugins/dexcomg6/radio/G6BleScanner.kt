package app.aaps.plugins.dexcomg6.radio

/**
 * One advertisement the scanner is willing to hand to the driver.
 *
 * [id] is a MAC address on Android and a CoreBluetooth peripheral identifier on iOS.
 * The two values are not the same device id. Each phone stores the id it actually used.
 *
 * [serviceUuids] is what the advertisement listed. Empty means the platform did not say.
 */
data class G6ScanHit(
    val id: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String> = emptyList(),
)

fun interface G6ScanListener {
    fun onDevice(hit: G6ScanHit)
}

/**
 * Scan for a G6-family transmitter.
 *
 * A background scan on iOS has to filter on [G6RadioUuids.ADVERTISEMENT]. Android uses the
 * same filter so the two platforms see the same set.
 *
 * ⚠️ ASYNC IMPACT: [awaitMatch] blocks the caller. The platform delivers advertisements on
 * its own thread. Do not call this from the main thread or from that callback thread.
 */
interface G6BleScanner {

    fun startScan(listener: G6ScanListener)

    fun stopScan()

    fun isScanning(): Boolean

    /**
     * Block until [accept] matches an advertisement, or until [timeoutMs] passes.
     *
     * [stopScan] must end this wait. The driver calls it from [app.aaps.plugins.dexcomg6.G6CgmDriver.stop].
     */
    fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit?
}
