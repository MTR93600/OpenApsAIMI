package app.aaps.pump.omnipod.o5ctl.ios.plugin

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.ios.plugin.IosDashPlatform
import app.aaps.pump.omnipod.dashctl.ios.store.DashKeychainStateStore
import app.aaps.pump.omnipod.dashctl.ios.store.IosDashHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import app.aaps.pump.omnipod.o5ctl.comm.IosO5Radio
import app.aaps.pump.omnipod.o5ctl.comm.O5Radio
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay

/**
 * What the Omnipod 5 driver host ([IosO5DriverHost]) takes from the iPhone: the same parts as
 * [IosDashPlatform], with the O5 radio and with stores of its own. Its own type, so the graph binds
 * the Dash platform and this one apart, and a test graph can replace this one alone.
 */
interface IosO5Platform : IosDashPlatform

/**
 * [IosO5Platform] on the iPhone:
 * - the pod state in its own Keychain item (service [KEYCHAIN_SERVICE]), never the item of a Dash pod;
 * - the pod history in its own user defaults key ([HISTORY_KEY]);
 * - the radio [IosO5Radio]: the Dash CoreBluetooth host with the O5 profile, the O5 restore identifier
 *   and the HELLO id of the O5 rules. It needs the rules, so it is made when the host asks for the
 *   connector ([connectorFactory] with the rules), which the host does once, when it is built.
 *
 * Building it does not touch the radio; [openRadio] starts CoreBluetooth.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CoreBluetoothO5Platform(private val aapsLogger: AAPSLogger) : IosO5Platform {

    private var radio: O5Radio? = null

    override fun podStateStore(): DashPodStateStore = DashKeychainStateStore(service = KEYCHAIN_SERVICE, aapsLogger = aapsLogger)

    override fun historyStore(): DashPodHistoryStore = IosDashHistoryStore(key = HISTORY_KEY)

    /** Not used: the O5 radio needs the rules. Throws, so a wrong call fails at once. */
    override fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector =
        error("The Omnipod 5 radio needs the O5 pod rules")

    override fun connectorFactory(storedPodAddress: String?, podRules: PodSessionRules?): (DashLinkClient) -> DashPodConnector {
        val rules = podRules ?: error("The Omnipod 5 radio needs the O5 pod rules")
        val made = IosO5Radio(aapsLogger, rules)
        radio = made
        return made.connectorFactory(storedPodAddress)
    }

    override fun openRadio() {
        radio?.open()
    }

    override suspend fun sleep(ms: Long) = delay(ms)

    companion object {

        /** The Keychain service of the O5 pod state. Dash uses `app.aaps.pump.omnipod.dash`. */
        const val KEYCHAIN_SERVICE = "app.aaps.pump.omnipod.o5"

        /** The user defaults key of the O5 pod history. Dash uses `app.aaps.pump.omnipod.dash.history`. */
        const val HISTORY_KEY = "app.aaps.pump.omnipod.o5.history"
    }
}
