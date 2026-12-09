package app.aaps.pump.omnipod.dashctl.android.ble

import android.content.Context
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.connection.DashHeldConnection
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * The Android side of the Dash family driver: the glue only, every rule is in [DashHeldConnection]
 * (commonMain), as `IosDashBleHost` on the iPhone.
 *
 * - its own [AndroidBleCentral] (its own radio thread [threadName]), asking [requestedMtu] after each
 *   connect;
 * - one [DashHeldConnection] that gets every event of the central (on the radio thread) and runs the
 *   link set up on [scope].
 *
 * Differences from the iPhone host, both because Android is not iOS:
 * - **No connect watchdog** (`schedule` null). The 2 s watchdog of OmnipodKit is for a CoreBluetooth
 *   connect that never ends. An Android connect ends by itself after about 30 s (status 133) and the
 *   held connection asks again; a healthy Android connect can take longer than 2 s, so the watchdog
 *   would cut good connects.
 * - **Nothing restored.** The death of the process closes every GATT on Android.
 *
 * Building this host and the connector does not touch the radio; [open] starts the central.
 */
class AndroidDashBleHost(
    context: Context,
    private val aapsLogger: AAPSLogger,
    threadName: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher),
    private val profile: PodProfile = PodProfile.DASH,
    requestedMtu: Int? = null,
    private val helloControllerId: () -> Int? = { null },
) {

    private val central = AndroidBleCentral(context, aapsLogger, threadName, requestedMtu)

    /** The connector for the pump [client]; [storedPodAddress] is the Bluetooth address of the paired pod, if any. */
    fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector = { client ->
        val held = DashHeldConnection(
            central = central,
            aapsLogger = aapsLogger,
            client = client,
            runOnWorker = { block -> scope.launch { block() } },
            now = { Clock.System.now().toEpochMilliseconds() },
            schedule = null,
            watchForFaults = profile.podType.isDash,
            peripheralConnected = { id -> central.isPeripheralConnected(id) },
            profile = profile,
            helloControllerId = helloControllerId,
        )
        storedPodAddress?.let { held.setPod(it) }
        central.events = held::onEvent
        held
    }

    /** Starts the central: the adapter state comes. Call it after [connectorFactory] ran. A second call is safe. */
    fun open() {
        central.open()
    }
}
