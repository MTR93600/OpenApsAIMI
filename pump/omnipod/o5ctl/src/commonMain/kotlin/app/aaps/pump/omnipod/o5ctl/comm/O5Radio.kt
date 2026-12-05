package app.aaps.pump.omnipod.o5ctl.comm

import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector

/**
 * The radio of the Omnipod 5 driver: what the driver needs from Bluetooth. Ported from milos/o5
 * `O5Radio` (`scanForNewPod`, `createConnection`).
 *
 * Here the radio makes the `dashctl` connection ([DashPodConnector], on iOS `DashHeldConnection`)
 * with [PodProfile.OMNIPOD_5] and the HELLO id of [O5PodLink.helloControllerId]. The connector does
 * what upstream `O5Radio` does: `DashPodConnector.connectNewPod` is the O5 scan (one pairable pod,
 * upstream `PodTypeAwarePodScanner`) and the connection; `DashPodConnector.awaitConnection` is the
 * connection to a paired pod.
 *
 * Platforms: iOS gives `IosO5Radio` (iosMain). The Android radio comes with the Android `BleCentral`
 * (owner decision Q1 = B, a later piece of work): it only has to build a [DashPodConnector] with the
 * O5 profile, as `IosO5Radio` does.
 */
interface O5Radio {

    /**
     * The connector for the pump [DashLinkClient] (`IosDashPump(connectorFactory = ...)`).
     * [storedPodAddress] is the peripheral of the paired pod, if any.
     */
    fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector

    /** Starts the radio. The first call may make the platform ask for the Bluetooth permission. */
    fun open()
}
