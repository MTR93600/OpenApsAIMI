package app.aaps.pump.omnipod.o5ctl.comm

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.pump.ble.session.BleRestoreIdentifier
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.ios.ble.IosDashBleHost

/**
 * The Omnipod 5 radio on iOS: the Dash CoreBluetooth host (`IosDashBleHost`: its own
 * `CoreBluetoothCentral`, `QueuedBleCentral`, the held connection) with [PodProfile.OMNIPOD_5], the O5
 * restore identifier ([BleRestoreIdentifier.OMNIPOD_5]) and the HELLO id of the rules
 * ([PodSessionRules.helloControllerId], on the phone [O5PodLink]).
 *
 * Building it does not touch the radio; [open] starts CoreBluetooth (see `IosDashBleHost.open`).
 */
class IosO5Radio(
    aapsLogger: AAPSLogger,
    podRules: PodSessionRules,
) : O5Radio {

    private val host = IosDashBleHost(
        aapsLogger = aapsLogger,
        profile = PodProfile.OMNIPOD_5,
        restoreIdentifier = BleRestoreIdentifier.OMNIPOD_5,
        helloControllerId = podRules::helloControllerId,
    )

    override fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector =
        host.connectorFactory(storedPodAddress)

    override fun open() {
        host.open()
    }
}
