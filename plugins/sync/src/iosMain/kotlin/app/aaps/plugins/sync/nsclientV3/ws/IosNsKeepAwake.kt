package app.aaps.plugins.sync.nsclientV3.ws

import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.ios.IosKeepAwake
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.sync.nsclientV3.keys.NsclientIosBooleanKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Keeps AAPSClient running with the screen off, while [NsclientIosBooleanKey.KeepAwake] is on.
 *
 * iOS suspends an app in the background, and the Nightscout websocket with it. The master is woken by
 * its sensor and pump over Bluetooth; a client has no Bluetooth link, so it stopped updating, and its
 * alarms stopped, as soon as the screen went off. [IosKeepAwake] keeps the app running.
 *
 * Nothing is asked on a master. Started once by `IosNsAppLifecycle`.
 */
@SingleIn(AppScope::class)
@Inject
class IosNsKeepAwake(
    private val aapsLogger: AAPSLogger,
    private val config: Config,
    private val preferences: Preferences,
    private val keepAwake: IosKeepAwake,
) {

    private var scope: CoroutineScope? = null

    fun start() {
        if (scope != null) return
        val rule = NsKeepAwakeRule(isClient = config.AAPSCLIENT, keepAwake = keepAwake, log = { aapsLogger.info(LTag.NSCLIENT, it) })
        if (!rule.isClient) return
        val newScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        scope = newScope
        // A StateFlow: the current value comes first, then each change of the switch.
        preferences.observe(NsclientIosBooleanKey.KeepAwake)
            .collectResilient(newScope, aapsLogger, LTag.NSCLIENT) { switchOn -> rule.apply(switchOn) }
    }
}

/**
 * The decision of [IosNsKeepAwake], without a platform type so a test can run it.
 *
 * Only a client asks. It asks while the switch is on and withdraws when it is turned off. Other
 * owners (the Garmin server) keep their own wish.
 */
internal class NsKeepAwakeRule(
    val isClient: Boolean,
    private val keepAwake: IosKeepAwake,
    private val log: (String) -> Unit,
) {

    private var last: Boolean? = null

    fun apply(switchOn: Boolean) {
        val wanted = isClient && switchOn
        if (wanted == last) return
        last = wanted
        log(if (wanted) "Keep AAPSClient awake in the background: on" else "Keep AAPSClient awake in the background: off")
        keepAwake.setWanted(OWNER, wanted)
    }

    companion object {

        const val OWNER = "nsclient"
    }
}
