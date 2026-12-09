package app.aaps.pump.omnipod.dashctl.ios.plugin

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.ios.ble.IosDashBleHost
import app.aaps.pump.omnipod.dashctl.ios.store.DashKeychainStateStore
import app.aaps.pump.omnipod.dashctl.ios.store.IosDashHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay

/**
 * [IosDashPlatform] on the iPhone: CoreBluetooth ([IosDashBleHost]), the Keychain, the user defaults
 * and the real time. Building it does not touch the radio (see [IosDashBleHost]).
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CoreBluetoothDashPlatform(private val aapsLogger: AAPSLogger) : IosDashPlatform {

    private val bleHost = IosDashBleHost(aapsLogger)

    override fun podStateStore(): DashPodStateStore = DashKeychainStateStore(aapsLogger = aapsLogger)

    override fun historyStore(): DashPodHistoryStore = IosDashHistoryStore()

    override fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector = bleHost.connectorFactory(storedPodAddress)

    override fun openRadio() = bleHost.open()

    override suspend fun sleep(ms: Long) = delay(ms)
}
