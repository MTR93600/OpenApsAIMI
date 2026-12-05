package app.aaps.plugins.source

import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.keys.interfaces.PreferenceItem
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.plugins.dexcomoneplus.OnePlusCgmDriver
import app.aaps.plugins.dexcomoneplus.OnePlusCompetingApps
import app.aaps.plugins.dexcomoneplus.OnePlusGlucoseWatcher
import app.aaps.plugins.dexcomoneplus.OnePlusInstalledApps
import app.aaps.plugins.dexcomoneplus.OnePlusWarmupState
import app.aaps.plugins.dexcomoneplus.identity.OnePlusSensorStore
import app.aaps.plugins.dexcomoneplus.scan.OnePlusBleScanner
import app.aaps.plugins.dexcomoneplus.session.OnePlusBondRepairState

/**
 * Everything [DexcomOnePlusPlugin] needs from the phone it runs on.
 *
 * The plugin itself is shared code: the sensor slots, the pre-soak rules, the promotion gates and
 * the ingest path read the same on both platforms. What is not shared is the host around it - the
 * driver registry, how the start and warm-up screens are opened (the screens themselves are
 * shared), where the driver log is read from, the foreground service and the status-bar
 * notification - and an iPhone has no equivalent of some of them.
 *
 * Each of those favours is named here one by one, the same way `OnePlusPlatform` names what the
 * driver needs, so the plugin never has to know what an Android `Context` is.
 *
 * ⚠️ Nothing here may answer with something that pretends to work. A host that cannot honour one of
 * these says so through [notUsableReason], and the plugin is then locked off and tells the user
 * why. A CGM plugin that is switched on and quietly never produces a reading is read by the dosing
 * engine as "no glucose", which is not the same thing as a reading.
 *
 * [platformNote] is the softer half of that: a host that CAN run the driver but has limits worth
 * reading says so there. It replaces the plugin description and locks nothing, so the person
 * reads it in the place they switch the plugin on and still decides for themselves.
 */
interface DexcomOnePlusHost {

    /**
     * Give [driver] what it needs from this phone, before anything else is asked of it.
     *
     * This is `OnePlusCgmDriver.attach` with the platform filled in by the host, because what a
     * driver needs - a key-value file, an LE scanner, a GATT stack, a wake lock - is not the same
     * set of things on every phone.
     */
    fun attachPlatform(driver: OnePlusCgmDriver)

    /**
     * The private key-value store of one sensor slot: its identity, its pairing code, its key and
     * the marks that let a restart pick the sensor up again.
     *
     * @param namespace null for the slot that feeds the loop, [stagingNamespace] for the pre-soak.
     */
    fun slotStore(namespace: String?): OnePlusSensorStore

    /** Key-value file namespace of the pre-soak slot, so both slots keep their own identity. */
    val stagingNamespace: String

    /**
     * Why this plugin cannot work on this phone, or null when it can.
     *
     * Not null means the plugin is listed but locked off, with this text under its name. It is the
     * one place the limitation is written, so a person reads it where they would try to switch the
     * plugin on.
     */
    val notUsableReason: TextRef?

    /**
     * What this phone does differently, or null when there is nothing to say.
     *
     * Shown as the plugin description instead of the generic one. Unlike [notUsableReason] it
     * never locks the switch - it is for limits the person should know about before they rely on
     * the plugin, not for a plugin that cannot work.
     */
    val platformNote: TextRef?

    /** The driver feeding the loop. */
    /**
     * True where this source is the BG source a fresh install starts with. Every phone needs one
     * BG source marked default, or start-up fails ("Default plugin not found"). On Android that is
     * the Dexcom (BYODA) source; on an iPhone, which has no BYODA, it is this one.
     */
    val isDefaultBgSource: Boolean get() = false

    fun productionDriver(): OnePlusCgmDriver

    /** The second, independent driver for a pre-soak sensor. */
    fun stagingDriver(): OnePlusCgmDriver

    /**
     * The production driver if it was already built, else null. Plugin stop asks this one, so
     * stopping does not build a driver only to shut it down.
     */
    fun existingProductionDriver(): OnePlusCgmDriver?

    /** The pre-soak driver if it was already built, else null. See [existingProductionDriver]. */
    fun existingStagingDriver(): OnePlusCgmDriver?

    /** The driver feeding the loop, with [watcher] attached. */
    fun attachProductionDriver(watcher: OnePlusGlucoseWatcher): OnePlusCgmDriver

    /**
     * Hand the pre-soak driver the production role, keeping its live link.
     *
     * @return the driver that has just been retired, for the caller to shut down, or null when
     *   there was no pre-soak driver to promote.
     */
    fun promoteStagingInstance(): OnePlusCgmDriver?

    /**
     * Ask for, or give back, the privilege that keeps a Bluetooth session alive in the background.
     *
     * On Android that is the `connectedDevice` foreground service. A host without one says so in
     * its log and changes nothing - it must never be read as "the session is now protected".
     */
    fun setSessionServiceWanted(wanted: Boolean)

    /** Show the live warm-up / reconnect state where the user can see it. */
    fun showWarmup(state: OnePlusWarmupState)

    /** Take the warm-up display down. */
    fun cancelWarmupNotification()

    /** Tell the user about a problem that happened while they were not looking. */
    fun alert(message: String)

    /**
     * Show that the loop runs only on the watch's readings since [sinceMs], or take it down (null).
     * A silent notice, shown again at screen on, see [DexcomOnePlusFeed.WATCH_ONLY_REMIND_MS].
     */
    fun showWatchOnly(sinceMs: Long?) {}

    /**
     * Show, update or take down the silent notice of a stale Android bond, see `OnePlusBondRepair`.
     * The status screen shows the same state with its Repair button, so a host without
     * notifications (a test host) loses nothing the user needs.
     */
    fun showBondRepair(state: OnePlusBondRepairState) {}

    /**
     * A reading from the production sensor was stored, at [timestampMs].
     *
     * For a phone that suspends the app: the missed BG readings alarm
     * (`LocalAlertUtils.checkStaleBGAlert`) runs inside the app, so a suspended app that is no
     * longer woken by the sensor would never ring it. iPhone arms a system notification here.
     *
     * Nothing to do by default: on Android the app keeps running, and the periodic maintenance
     * rings the missed-reading alarm as before.
     */
    fun onReadingStored(timestampMs: Long) = Unit

    /** Take down what [onReadingStored] armed, because the plugin stops. Nothing by default. */
    fun cancelMissedReadingAlarm() = Unit

    /**
     * How direct-to-watch messages reach a watch, or null when this phone has no watch link.
     *
     * Null by default, and on iPhone: an Apple Watch would need its own watchOS app, so the feature
     * is not offered there at all rather than offered and dead. Android answers with the Wear OS
     * data layer.
     */
    fun watchTransport(rxBus: RxBus): DexcomOnePlusWatchTransport? = null

    /**
     * A scanner for the setup screens to drive themselves, separate from the driver's own.
     *
     * The start screen lists what is in range so the user can pick their sensor, which is a
     * different job from the driver's pre-connect wait for one known MAC.
     *
     * ⚠️ One radio. On Android this is a second scan next to the driver's, which is what it has
     * always been. On iPhone an app gets a single scan from CoreBluetooth, so asking for this takes
     * the radio from whatever the driver was doing. That is the right trade on a screen whose whole
     * purpose is to find a sensor, and it is the same limitation that leaves the pre-soak slot out.
     */
    fun screenScanner(): OnePlusBleScanner

    /**
     * Tells which other apps are installed, for the start screen's warning about apps that fight
     * with us for the sensor (see [OnePlusCompetingApps]).
     *
     * Null on a phone that cannot tell. An iPhone app cannot list the other apps, so there the
     * warning is absent, never a "none found" it does not know.
     */
    val installedApps: OnePlusInstalledApps?

    /**
     * False when the phone's Bluetooth is switched off.
     *
     * The driver cannot tell a radio that is off from a sensor that is silent, so after some minutes
     * it suspects a wrong sensor. The screens ask here first and say "Bluetooth is off" then.
     * True by default: a host that cannot tell must not hide the driver's own message.
     */
    fun bluetoothOn(): Boolean = true

    /**
     * The entries that open this plugin's own screens from the settings tree.
     *
     * Empty on Android, where Start and Warm-up are buttons of the Status tab and open their own
     * Activity. The iPhone keeps them: its setup screens live in the settings tree, and
     * [openScreen] reaches them through these entries.
     *
     * @param plugin the plugin these screens act on. It is passed in rather than injected because
     *   the plugin builds the host, so a host that asked for the plugin would be a loop.
     */
    fun screenItems(plugin: DexcomOnePlusPlugin): List<PreferenceItem>

    /**
     * True on iPhone, where [DexcomOnePlusBooleanKey.IosPreSoak] can turn the pre-soak slot off.
     *
     * Android always runs the slot and does not show the switch. Default false, so a host that
     * does not override it changes nothing.
     */
    val offersIosPreSoakSwitch: Boolean get() = false

    /**
     * True when this phone runs the second, pre-soak sensor slot.
     *
     * False hides the pre-soak card and the end-of-life prompt of the status screen, so a phone
     * that cannot have a second slot does not show one that never fills.
     */
    val supportsStaging: Boolean

    /**
     * The screens of this plugin that the status screen opens through the host. [START] starts the
     * sensor that feeds the loop, [START_PRESOAK] a pre-soak sensor; each locks the Start screen on
     * its own slot, so the wrong kind of sensor cannot be started by accident.
     */
    enum class Screen { START, START_PRESOAK, WARMUP }

    /**
     * Opens [screen].
     *
     * @param navigate the navigation of the plugin tab, for a host whose screens live in the
     *   settings tree. A host that opens its own windows does not need it.
     */
    fun openScreen(screen: Screen, navigate: (NavigationRequest) -> Unit)

    /**
     * What the log screen shows.
     *
     * @param lines the driver lines, oldest first.
     * @param note one sentence that says where the lines come from and how long they are kept.
     */
    data class DriverLog(val lines: List<String>, val note: TextRef)

    /** Reads the newest driver lines. A host that reads a file does so off the main thread itself. */
    suspend fun driverLog(): DriverLog

    /** Hands the log text to another app, or null on a phone where the log screen offers no share. */
    val logSharer: ((String) -> Unit)?
}
