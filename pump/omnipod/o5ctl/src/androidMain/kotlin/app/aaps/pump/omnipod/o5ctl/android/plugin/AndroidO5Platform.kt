package app.aaps.pump.omnipod.o5ctl.android.plugin

import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.dashctl.android.store.AndroidDashHistoryStore
import app.aaps.pump.omnipod.dashctl.android.store.AndroidDashStateStore
import app.aaps.pump.omnipod.dashctl.comm.connection.DashLinkClient
import app.aaps.pump.omnipod.dashctl.comm.connection.DashPodConnector
import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.history.DashPodHistoryStore
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import app.aaps.pump.omnipod.o5ctl.comm.AndroidO5Radio
import app.aaps.pump.omnipod.o5ctl.comm.O5Radio
import app.aaps.pump.omnipod.o5ctl.ios.plugin.IosO5Platform
import app.aaps.pump.omnipod.o5ctl.store.AndroidO5RegistrationVault
import app.aaps.pump.omnipod.o5ctl.store.O5RegistrationVault
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay

/**
 * [IosO5Platform] on Android, the counterpart of `CoreBluetoothO5Platform`:
 * - the pod state in its own encrypted file ([STATE_FILE], Keystore key [STATE_KEY_ALIAS]); never the
 *   state of the old Android Dash driver, which keeps its own preferences;
 * - the pod history in its own file ([HISTORY_FILE]);
 * - the certificates in their own encrypted file ([AndroidO5RegistrationVault]);
 * - the radio [AndroidO5Radio]: the Android Dash host with the O5 profile and MTU, made when the host
 *   asks for the connector with the rules, which it does once, when it is built.
 *
 * Building it does not touch the radio; [openRadio] starts the central.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidO5Platform(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
) : IosO5Platform {

    private var radio: O5Radio? = null

    override fun podStateStore(): DashPodStateStore =
        AndroidDashStateStore(context, fileName = STATE_FILE, keyAlias = STATE_KEY_ALIAS, aapsLogger = aapsLogger)

    override fun historyStore(): DashPodHistoryStore = AndroidDashHistoryStore(context, fileName = HISTORY_FILE)

    override fun registrationVault(): O5RegistrationVault = AndroidO5RegistrationVault(context)

    /** Not used: the O5 radio needs the rules. Throws, so a wrong call fails at once. */
    override fun connectorFactory(storedPodAddress: String?): (DashLinkClient) -> DashPodConnector =
        error("The Omnipod 5 radio needs the O5 pod rules")

    override fun connectorFactory(storedPodAddress: String?, podRules: PodSessionRules?): (DashLinkClient) -> DashPodConnector {
        val rules = podRules ?: error("The Omnipod 5 radio needs the O5 pod rules")
        val made = AndroidO5Radio(context, aapsLogger, rules)
        radio = made
        return made.connectorFactory(storedPodAddress)
    }

    override fun openRadio() {
        radio?.open()
    }

    override suspend fun sleep(ms: Long) = delay(ms)

    companion object {

        const val STATE_FILE = "omnipod5_pod_state.bin"
        const val STATE_KEY_ALIAS = "app.aaps.pump.omnipod.o5.pod_state"
        const val HISTORY_FILE = "omnipod5_pod_history.bin"
    }
}
