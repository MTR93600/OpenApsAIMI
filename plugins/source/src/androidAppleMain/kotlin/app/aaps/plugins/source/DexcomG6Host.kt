package app.aaps.plugins.source

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.dexcomg6.G6CgmDriver

/** Lines for the diagnostic log, and a sentence that says where they came from. */
data class DexcomG6DriverLog(
    val lines: List<String>,
    val note: TextRef,
)

/**
 * What [DexcomG6Plugin] asks of the phone.
 *
 * Android reads `AndroidAPS.log`. iPhone reads [app.aaps.plugins.dexcomg6.G6CommLog].
 * [openDriver] is the first moment Bluetooth is opened. The host constructor must not call it.
 */
interface DexcomG6Host {
    fun openDriver(): G6CgmDriver
    suspend fun driverLog(): DexcomG6DriverLog
    val logSharer: ((String) -> Unit)?
    val platformOpened: Boolean
}
