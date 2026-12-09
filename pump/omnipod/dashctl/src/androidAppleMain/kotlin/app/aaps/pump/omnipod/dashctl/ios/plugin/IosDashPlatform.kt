package app.aaps.pump.omnipod.dashctl.ios.plugin

import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore

/**
 * What the Dash driver host ([IosDashDriverHost]) takes from the iPhone itself: the radio, where the
 * pod state and the pod history are kept, and the timer of the waits of the driver. Everything else
 * of the plugin is the same code on a phone and in a test.
 *
 * On the iPhone this is [CoreBluetoothDashPlatform]. A test graph leaves that one out
 * (`@DependencyGraph(excludes = ...)`) and gives its own, so the real plugin, the real command queue
 * and the real `PumpSync` run against a simulated pod (`:ios:shell`, `DashCommandQueueEndToEndTest`).
 */
interface IosDashPlatform {

    /** Where the pod state is kept. On the iPhone the Keychain ([DashKeychainStateStore]). */
    fun podStateStore(): DashPodStateStore

    /** Where the pod history is kept. On the iPhone the user defaults ([IosDashHistoryStore]). */
    fun historyStore(): DashPodHistoryStore

    /**
     * The BLE side of the pump, for `IosDashPump(connectorFactory = ...)`. [storedPodAddress] is the
     * peripheral of the paired pod, if any. On the iPhone [IosDashBleHost.connectorFactory].
     */
    fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector

    /**
     * [connectorFactory] for a pump with [podRules] (a pod that is not Dash). The radio of such a pod
     * reads what it needs from the rules (Omnipod 5: the HELLO controller id). Dash: [connectorFactory].
     */
    fun connectorFactory(storedPodAddress: String?, podRules: PodSessionRules?): (DashLinkClient) -> DashPodConnector =
        connectorFactory(storedPodAddress)

    /** Starts the radio. On the iPhone the first call makes iOS ask for the Bluetooth permission. */
    fun openRadio()

    /** The timer of the waits of the driver: the bolus wait, the prime and the cannula insertion. */
    suspend fun sleep(ms: Long)
}
