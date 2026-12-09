package app.aaps.pump.omnipod.o5ctl.comm

import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.android.ble.AndroidDashBleHost
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules

/**
 * The Omnipod 5 radio on Android: the Android Dash host ([AndroidDashBleHost]: its own
 * `AndroidBleCentral` on its own radio thread, the held connection) with [PodProfile.OMNIPOD_5], the
 * MTU of milos/o5 `O5Connection` ([REQUESTED_MTU]) and the HELLO id of the rules
 * ([PodSessionRules.helloControllerId]). The counterpart of `IosO5Radio`.
 *
 * Building it does not touch the radio; [open] starts the central.
 */
class AndroidO5Radio(
    context: Context,
    aapsLogger: AAPSLogger,
    podRules: PodSessionRules,
) : O5Radio {

    private val host = AndroidDashBleHost(
        context = context,
        aapsLogger = aapsLogger,
        threadName = "app.aaps.ble.pump.omnipod.o5",
        profile = PodProfile.OMNIPOD_5,
        requestedMtu = REQUESTED_MTU,
        helloControllerId = podRules::helloControllerId,
    )

    override fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector =
        host.connectorFactory(storedPodAddress)

    override fun open() {
        host.open()
    }

    companion object {

        /** milos/o5 `O5Connection.REQUESTED_MTU`. The pod needs at least 247 (`MIN_REQUIRED_MTU`). */
        const val REQUESTED_MTU = 512
    }
}
