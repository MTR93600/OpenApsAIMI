package app.aaps.pump.omnipod.o5ctl.ios.plugin

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.dashctl.ios.plugin.DashFamilyDriverHost
import app.aaps.pump.omnipod.o5ctl.comm.O5PodLink
import app.aaps.pump.omnipod.o5ctl.registerO5Strings
import app.aaps.pump.omnipod.o5ctl.store.O5RegistrationStore
import app.aaps.pump.omnipod.o5ctl.ui.O5CredentialImportModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The Omnipod 5 driver host of the two phones (written first for the iPhone, hence the name): the Dash driver host ([DashFamilyDriverHost]: the driver
 * `IosDashPump`, the `PumpSync` recorder, the Android rules, the pod history) built for O5:
 * - [PumpType.OMNIPOD_5] for the pump and every `PumpSync` record;
 * - the serial [UNPAIRED_SERIAL] while no pod is paired (milos/o5 `O5PumpPlugin.UNPAIRED_SERIAL`);
 * - the O5 pairing and session rules [O5PodLink] (controller id of a certificate, the O5 key exchange,
 *   signed insulin commands, the AID setup and the O5 bolus format);
 * - its own Keychain item, history key and radio ([IosO5Platform]).
 *
 * The dose recovery is the Dash one (owner decision Q3, see `O5DoseRecoveryCasesTest` in
 * `:pump:omnipod:dashctl`).
 *
 * It also owns the certificate store ([registrationStore], in the Keychain through
 * [IosO5Platform.registrationVault]). The certificates are read into the registry by
 * [loadCertificates], which the plugin calls when it starts, not here: a graph that only builds the
 * plugin (a test) must not need the Keychain.
 *
 * Nothing here touches the radio (see `IosDashDriverHost`).
 */
@SingleIn(AppScope::class)
@Inject
class IosO5DriverHost(
    private val aapsLogger: AAPSLogger,
    pumpSync: PumpSync,
    preferences: Preferences,
    bolusProgressData: BolusProgressData,
    notificationManager: NotificationManager,
    rh: TextResolver,
    // Providers: the queue, the bus and the alarm window are only needed once a command runs, and
    // the queue reaches the active pump, which would be a cycle back to this plugin.
    commandQueue: () -> CommandQueue,
    rxBus: () -> RxBus,
    uiInteraction: () -> UiInteraction,
    /** The radio, the stores and the timer: CoreBluetooth, Keychain and real time on the iPhone. */
    platform: IosO5Platform,
) : DashFamilyDriverHost(
    aapsLogger = aapsLogger,
    pumpSync = pumpSync,
    preferences = preferences,
    bolusProgressData = bolusProgressData,
    notificationManager = notificationManager,
    rh = rh,
    commandQueue = commandQueue,
    rxBus = rxBus,
    uiInteraction = uiInteraction,
    platform = platform,
    pumpType = PumpType.OMNIPOD_5,
    noPodSerial = UNPAIRED_SERIAL,
    podRulesFactory = { stateManager -> O5PodLink(aapsLogger, stateManager) },
) {

    init {
        // The texts of the certificate screen (see `registerO5Strings`).
        registerO5Strings()
    }

    /** The certificates the user imported, on this phone only (iPhone: the Keychain; Android: the Keystore). */
    val registrationStore = O5RegistrationStore(aapsLogger, platform.registrationVault())

    /** Reads the stored certificates into the registry, so a pairing and a signed session can use them. */
    fun loadCertificates() {
        registrationStore.loadAndInstallAll()
    }

    /**
     * The model of the certificate screen. A certificate cannot be removed while a pod is paired
     * (it has a key): without its certificate such a pod could not be sent a signed command, not even
     * the deactivation. Upstream blocks it only once the activation is completed; this blocks it from
     * the pairing on (fail closed).
     */
    fun newCredentialImportModel(): O5CredentialImportModel =
        O5CredentialImportModel(registrationStore) { stateManager.ltk != null }

    companion object {

        /** milos/o5 `O5PumpPlugin.UNPAIRED_SERIAL`. */
        const val UNPAIRED_SERIAL = "O5-unpaired"
    }
}
