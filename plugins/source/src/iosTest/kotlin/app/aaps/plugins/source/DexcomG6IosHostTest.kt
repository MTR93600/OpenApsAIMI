package app.aaps.plugins.source

import app.aaps.core.interfaces.utils.DateUtil
import kotlin.test.Test
import kotlin.test.assertFalse

/**
 * Building the host must not build [app.aaps.plugins.dexcomg6.G6IosPlatform].
 * That object creates `CBCentralManager`.
 */
class DexcomG6IosHostTest {

    @Test
    fun theConstructorDoesNotOpenBluetooth() {
        val host = DexcomG6IosHost(dateUtil = { error("date util is not used until the log is read") })
        assertFalse(host.platformOpened)
    }
}
