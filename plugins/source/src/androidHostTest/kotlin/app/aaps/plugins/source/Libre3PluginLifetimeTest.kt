package app.aaps.plugins.source

import app.aaps.core.interfaces.ble.BleRadioPriority
import android.content.Context
import android.content.SharedPreferences
import app.aaps.core.interfaces.calibration.Calibration
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.StagingState
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.libre3.Libre3CgmDriverReal
import app.aaps.plugins.libre3.Libre3CgmDrivers
import app.aaps.plugins.libre3.Libre3GlucoseSample
import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SensorStore
import app.aaps.plugins.libre3.session.Libre3DisconnectPolicy
import app.aaps.plugins.libre3.session.Libre3MacArbiter
import app.aaps.shared.tests.AAPSLoggerTest
import app.aaps.shared.tests.SharedPreferencesMock
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * When the work of the Libre 3 plugin runs, and which driver it listens to.
 *
 * Nothing may run for a user who never enables the plugin, and nothing may keep running after
 * `onStop`. The state flows must still answer while the plugin is off. And after a stop and a new
 * start, the plugin must listen to the new production driver, because the old one was shut down.
 */
class Libre3PluginLifetimeTest : TestBase() {

    @Mock lateinit var rh: ResourceHelper
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var config: Config
    @Mock lateinit var context: Context
    @Mock lateinit var persistenceLayer: PersistenceLayer

    private val notificationManager: NotificationManager = mock()
    private val activePlugin: ActivePlugin = mock()

    private val productionPrefs: SharedPreferences = SharedPreferencesMock()
    private val stagingPrefs: SharedPreferences = SharedPreferencesMock()

    private lateinit var plugin: Libre3NativePlugin

    @BeforeEach
    fun setup() = runTest {
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.getSharedPreferences(PRODUCTION_PREFS_NAME, Context.MODE_PRIVATE)).thenReturn(productionPrefs)
        whenever(context.getSharedPreferences(STAGING_PREFS_NAME, Context.MODE_PRIVATE)).thenReturn(stagingPrefs)
        whenever(persistenceLayer.getBgReadingsDataFromTime(any(), any())).thenReturn(emptyList())
        Libre3Ingest.reset()
        Libre3MacArbiter.reset()
        plugin = Libre3NativePlugin(
            rh, aapsLogger, preferences, config, notificationManager, context, persistenceLayer, mock<BleRadioPriority>(), activePlugin,
        )
    }

    @AfterEach
    fun tearDown() {
        Libre3CgmDrivers.releaseStagingInstance()?.let { runCatching { it.shutdown() } }
        runCatching { Libre3CgmDrivers.default().shutdown() }
        Libre3MacArbiter.reset()
        Libre3Ingest.reset()
    }

    @Test
    fun `a plugin that was never started runs nothing and its flows still answer`() {
        assertThat(plugin.hasRunningWork()).isFalse()
        assertThat(plugin.warmupStatus.value).isNull()
        assertThat(plugin.lifecycle.value).isNull()
        assertThat(plugin.stagingState.value).isEqualTo(StagingState.ABSENT)
        assertThat(plugin.stagingLifecycle.value).isNull()
        assertThat(plugin.stagingEvidence.value).isNull()
        assertThat(plugin.stagingSettleRemainingMs.value).isNull()
    }

    @Test
    fun `nothing keeps running after onStop`() = runTest {
        plugin.onStart()
        // A lost link arms the reconnect watchdog: a coroutine that waits five minutes.
        plugin.onSession(up = false, reason = Libre3DisconnectPolicy.Reason.LINK_LOST.name)
        assertThat(plugin.hasRunningWork()).isTrue()

        plugin.onStop()

        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `a database write still waiting is cancelled by onStop`() = runTest {
        // The write of a reading never returns, so only onStop can end it.
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).doSuspendableAnswer { awaitCancellation() }
        plugin.onStart()
        plugin.onGlucose(Libre3GlucoseSample(mgdl = 120.0, timestampMs = System.currentTimeMillis(), lifeCount = 900))
        assertThat(plugin.hasRunningWork()).isTrue()

        plugin.onStop()

        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `a start after a stop gets working again`() = runTest {
        plugin.onStart()
        plugin.onStop()

        plugin.onStart()
        plugin.onSession(up = false, reason = Libre3DisconnectPolicy.Reason.LINK_LOST.name)

        assertThat(plugin.hasRunningWork()).isTrue()
        plugin.onStop()
        assertThat(plugin.hasRunningWork()).isFalse()
    }

    // How the three tests below see a delivery: a lost link arms the reconnect watchdog (running
    // work), and a disconnect from the driver tells its watchers that the user asked for it, which
    // cancels the watchdog. So the watchdog stops only if the driver really has the plugin as a
    // watcher. The warm-up state cannot be used here: it posts a notification, which needs a real
    // Android, see Libre3PluginWarmupStatusTest.

    /**
     * Waits for the plugin's work to end, then says whether it did.
     *
     * A disconnect reaches the plugin through a watcher and the watchdog is cancelled from there,
     * so the end of the work is not on the thread that asked for it. Reading the flag straight
     * after the disconnect raced that hand-off: these two tests passed alone and failed in the
     * full suite, which is the worst way for a test to fail. Bounded, so a watchdog that really
     * keeps running still fails the assertion instead of hanging.
     */
    private fun noRunningWorkWithin(timeoutMs: Long = 5_000L): Boolean {
        val giveUpAt = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < giveUpAt) {
            if (!plugin.hasRunningWork()) return true
            Thread.sleep(25L)
        }
        return !plugin.hasRunningWork()
    }

    private fun armWatchdog() {
        plugin.onSession(up = false, reason = Libre3DisconnectPolicy.Reason.LINK_LOST.name)
        assertThat(plugin.hasRunningWork()).isTrue()
    }

    @Test
    fun `the plugin uses the real driver and listens to it`() = runTest {
        plugin.onStart()
        val driver = Libre3CgmDrivers.default()
        assertThat(driver).isInstanceOf(Libre3CgmDriverReal::class.java)
        armWatchdog()

        driver.disconnect()

        assertThat(noRunningWorkWithin()).isTrue()
        plugin.onStop()
    }

    @Test
    fun `after onStop and onStart the rebuilt driver delivers to the plugin`() = runTest {
        plugin.onStart()
        val first = Libre3CgmDrivers.default()
        plugin.onStop()
        assertThat((first as Libre3CgmDriverReal).isShutDown()).isTrue()

        plugin.onStart()
        val rebuilt = Libre3CgmDrivers.default()
        assertThat(rebuilt).isNotSameInstanceAs(first)
        armWatchdog()

        rebuilt.disconnect()

        assertThat(noRunningWorkWithin()).isTrue()
        plugin.onStop()
    }

    @Test
    fun `a driver that is not attached does not reach the plugin`() = runTest {
        // The control case of the test above: a driver rebuilt behind the plugin's back has no
        // watcher, so its disconnect does not reach the plugin and the watchdog keeps running.
        plugin.onStart()
        Libre3CgmDrivers.default().shutdown()
        val rebuiltWithoutStart = Libre3CgmDrivers.default()
        armWatchdog()

        rebuiltWithoutStart.disconnect()

        assertThat(plugin.hasRunningWork()).isTrue()
        plugin.onStop()
    }

    @Test
    fun `late driver callbacks after onStop start no work`() = runTest {
        plugin.onStart()
        plugin.onStop()

        plugin.onSession(up = false, reason = Libre3DisconnectPolicy.Reason.LINK_LOST.name)
        plugin.onGlucose(Libre3GlucoseSample(mgdl = 120.0, timestampMs = System.currentTimeMillis(), lifeCount = 901))

        assertThat(plugin.isStopped()).isTrue()
        assertThat(plugin.hasWorkScope()).isFalse()
        assertThat(plugin.isReconnectWatchdogArmed()).isFalse()
        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `user actions after onStop are refused and build or connect no driver`() = runTest {
        plugin.onStart()
        plugin.onStop()

        plugin.connectStoredSensor("AA:BB:CC:DD:EE:FF")
        assertThat(plugin.beginStaging(STAGED)).isFalse()
        plugin.connectStagingSensor(STAGED.bleAddress)
        assertThat(plugin.promoteStagingToProduction(allowEarly = true))
            .isEqualTo(PromotionResult.Rejected(PromotionRejectReason.STAGING_ABSENT))

        // No driver was built for any of them, so none can have connected.
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()
        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()
        assertThat(plugin.hasWorkScope()).isFalse()
        assertThat(plugin.stagingState.value).isEqualTo(StagingState.ABSENT)
    }

    @Test
    fun `onStop finishes its work when a step throws`() = runTest {
        plugin.onStart()
        val production = Libre3CgmDrivers.productionOrNull()
        armWatchdog()
        // The last step before the work cancel.
        whenever(context.stopService(any())).thenThrow(SecurityException("refused"))

        plugin.onStop()

        assertThat((production as Libre3CgmDriverReal).isShutDown()).isTrue()
        assertThat(plugin.hasWorkScope()).isFalse()
        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `onStop of a plugin that never started builds no driver`() = runTest {
        // Leaves the registry with no live production instance, as on a fresh app start.
        runCatching { Libre3CgmDrivers.default().shutdown() }
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()

        plugin.onStop()

        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()
    }

    // The radio lease. The plugin of the tests above gets a lease with no owner flow, so its watcher
    // ends at once. The tests below use a plugin with a real owner flow.

    /** Who holds the radio. Null: the radio is free, no pump setup holds it. */
    private val radioOwner = MutableStateFlow<String?>(null)

    private fun pluginWithRadioLease(logger: AAPSLogger = aapsLogger): Libre3NativePlugin {
        val bleRadioPriority: BleRadioPriority = mock<BleRadioPriority>().also {
            whenever(it.owner).thenReturn(radioOwner)
        }
        return Libre3NativePlugin(
            rh, logger, preferences, config, notificationManager, context, persistenceLayer, bleRadioPriority, activePlugin,
        )
    }

    /** Waits until [condition] is true, and fails with [what] when it does not become true. */
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(5L)
        assertWithMessage(what).that(condition()).isTrue()
    }

    /** Waits until the driver that [driver] gives is backed off, or not, as [backOff] says. */
    private fun awaitBackOff(backOff: Boolean, driver: () -> Libre3CgmDriverReal?) {
        val deadline = System.currentTimeMillis() + AWAIT_MS
        while (driver()?.isRadioBackedOff() != backOff && System.currentTimeMillis() < deadline) Thread.sleep(5L)
        assertThat(driver()?.isRadioBackedOff()).isEqualTo(backOff)
    }

    /**
     * One lease that is taken and given back, seen by [driver] both times.
     *
     * After it the watcher has given at least one answer, and its last answer is "the radio is free".
     */
    private fun takeAndGiveBackLease(driver: () -> Libre3CgmDriverReal?) {
        radioOwner.value = "pump setup"
        awaitBackOff(true, driver)
        radioOwner.value = null
        awaitBackOff(false, driver)
    }

    @Test
    fun `a radio lease change builds no production driver when none exists`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        // A pre-soak driver that exists. The watcher tells it after the production driver, so when
        // it has the answer, the watcher is done with the production driver.
        val presoak = Libre3CgmDrivers.staging()
        // The production driver goes away behind the plugin, as after a stop.
        Libre3CgmDrivers.default().shutdown()

        radioOwner.value = "pump setup"
        awaitBackOff(true) { presoak }
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()

        // No sensor is stored, so the end of the lease has nothing to connect and builds nothing.
        radioOwner.value = null
        awaitBackOff(false) { presoak }
        // The watcher works on one owner at a time. When it gives the answer for the next lease,
        // it has finished every step of the release before, the reconnect step too.
        radioOwner.value = "second pump setup"
        awaitBackOff(true) { presoak }
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()
        leased.onStop()
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()
    }

    @Test
    fun `a radio lease change builds no pre-soak driver when none exists`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()

        takeAndGiveBackLease { Libre3CgmDrivers.productionOrNull() }
        // The answer for the next lease comes after every step of the two changes before.
        radioOwner.value = "second pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }

        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()
        leased.onStop()
        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()
    }

    @Test
    fun `the drivers that exist follow the radio lease`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        val production = Libre3CgmDrivers.productionOrNull()
        val presoak = Libre3CgmDrivers.staging()

        radioOwner.value = "pump setup"
        awaitBackOff(true) { production }
        awaitBackOff(true) { presoak }
        radioOwner.value = null
        awaitBackOff(false) { production }
        awaitBackOff(false) { presoak }

        // The same instance all the time: the watcher did not replace it.
        assertThat(Libre3CgmDrivers.productionOrNull()).isSameInstanceAs(production)
        leased.onStop()
    }

    @Test
    fun `a pre-soak driver started while the radio is lent out backs off at once`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        radioOwner.value = "pump setup"
        // The watcher has seen the lease, and had no pre-soak driver to tell.
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()

        assertThat(leased.beginStaging(STAGED)).isTrue()

        // Told in beginStaging itself, not by a later lease change.
        assertThat(Libre3CgmDrivers.stagingOrNull()?.isRadioBackedOff()).isTrue()
        radioOwner.value = null
        awaitBackOff(false) { Libre3CgmDrivers.stagingOrNull() }
        leased.onStop()
    }

    @Test
    fun `a pre-soak driver connected while the radio is lent out backs off at once`() = runTest {
        // Without the files the pairing needs, the plugin refuses before it builds a driver.
        assumeTrue(Libre3CgmDrivers.stagingBlockedReason() == null)
        val leased = pluginWithRadioLease()
        leased.onStart()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }

        // The driver is built here, with the back off set before any connect is asked of it.
        leased.connectStagingSensor(STAGED.bleAddress)

        val presoak = Libre3CgmDrivers.stagingOrNull()
        assertThat(presoak).isNotNull()
        assertThat(presoak?.isRadioBackedOff()).isTrue()
        leased.onStop()
    }

    @Test
    fun `a pre-soak driver started while the radio is free is told so`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        // The last answer of the watcher is "the radio is free".
        takeAndGiveBackLease { Libre3CgmDrivers.productionOrNull() }
        // A pre-soak driver with a back off left on it. A new driver is not backed off anyway, so
        // only a left over back off can show that the plugin really said "free".
        val presoak = Libre3CgmDrivers.staging()
        presoak.setRadioBackOff(true)

        assertThat(leased.beginStaging(STAGED)).isTrue()

        assertThat(Libre3CgmDrivers.stagingOrNull()).isSameInstanceAs(presoak)
        assertThat(presoak.isRadioBackedOff()).isFalse()
        leased.onStop()
    }

    @Test
    fun `a production driver built while the radio is lent out backs off at once`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        // The production driver goes away behind the plugin, and the watcher builds no new one.
        Libre3CgmDrivers.default().shutdown()

        leased.attachProductionDriver()

        // Told when it was attached, not by a later lease change.
        assertThat(Libre3CgmDrivers.productionOrNull()?.isRadioBackedOff()).isTrue()
        radioOwner.value = null
        awaitBackOff(false) { Libre3CgmDrivers.productionOrNull() }
        leased.onStop()
    }

    @Test
    fun `a driver built while no watcher runs is not backed off`() = runTest {
        // Never started, so no watcher runs: nobody would take the back off away again.
        val notStarted = pluginWithRadioLease()
        radioOwner.value = "pump setup"

        notStarted.attachProductionDriver()
        assertThat(notStarted.beginStaging(STAGED)).isTrue()

        assertThat(Libre3CgmDrivers.productionOrNull()?.isRadioBackedOff()).isFalse()
        assertThat(Libre3CgmDrivers.stagingOrNull()?.isRadioBackedOff()).isFalse()
    }

    @Test
    fun `after onStop and onStart the new driver follows the radio lease`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        val first = Libre3CgmDrivers.productionOrNull()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { first }
        leased.onStop()
        // The lease ends while the plugin is off.
        radioOwner.value = null

        leased.onStart()

        val rebuilt = Libre3CgmDrivers.productionOrNull()
        assertThat(rebuilt).isNotNull()
        assertThat(rebuilt).isNotSameInstanceAs(first)
        // The new watcher tells the new driver about a lease, and takes it away again.
        takeAndGiveBackLease { rebuilt }
        leased.onStop()
    }

    @Test
    fun `a start while the radio is still lent out backs the new driver off`() = runTest {
        val leased = pluginWithRadioLease()
        leased.onStart()
        val first = Libre3CgmDrivers.productionOrNull()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { first }
        // Stopped and started again, and the pump setup holds the radio all the time.
        leased.onStop()

        leased.onStart()

        val rebuilt = Libre3CgmDrivers.productionOrNull()
        assertThat(rebuilt).isNotSameInstanceAs(first)
        // A new driver is not backed off, so this waits for the answer of the new watcher.
        awaitBackOff(true) { rebuilt }
        radioOwner.value = null
        awaitBackOff(false) { rebuilt }
        leased.onStop()
    }

    @Test
    fun `the end of a lease connects the stored sensor when there is no production driver`() = runTest {
        // Without the files the pairing needs, the plugin refuses before it asks for a connect.
        assumeTrue(Libre3CgmDrivers.realDriverBlockedReason() == null)
        val leased = pluginWithRadioLease()
        leased.onStart()
        // Stored after the start, so the start itself asks for no connect.
        assertThat(Libre3SensorStore(context, null).saveIdentityAndWait(RUNNING)).isTrue()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        // The production driver goes away behind the plugin, and the watcher builds no new one.
        Libre3CgmDrivers.default().shutdown()
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()

        radioOwner.value = null

        // The driver takes the sensor as its own when it opens a session. That needs a driver that
        // was built, that has its platform, and that was asked to connect.
        await("a new production driver was asked to connect the stored sensor") {
            Libre3CgmDrivers.productionOrNull()?.ownsSensor(RUNNING.bleAddress) == true
        }
        val rebuilt = Libre3CgmDrivers.productionOrNull()
        assertThat(rebuilt?.isRadioBackedOff()).isFalse()
        // And the plugin listens to it: its disconnect reaches the plugin and stops the watchdog.
        leased.onSession(up = false, reason = Libre3DisconnectPolicy.Reason.LINK_LOST.name)
        assertThat(leased.isReconnectWatchdogArmed()).isTrue()
        rebuilt?.disconnect()
        assertThat(leased.isReconnectWatchdogArmed()).isFalse()
        leased.onStop()
    }

    @Test
    fun `the end of a lease builds and connects nothing when the plugin is stopped`() = runTest {
        val held = HeldPreferences(productionPrefs)
        whenever(context.getSharedPreferences(PRODUCTION_PREFS_NAME, Context.MODE_PRIVATE)).thenReturn(held)
        val logger = InfoRecordingLogger()
        val leased = pluginWithRadioLease(logger)
        leased.onStart()
        assertThat(Libre3SensorStore(context, null).saveIdentityAndWait(RUNNING)).isTrue()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        try {
            // The watcher is held in its reconnect step, where it reads the stored sensor.
            held.holdOtherThreads()
            radioOwner.value = null
            assertThat(held.awaitHeldRead()).isTrue()

            // The plugin stops while the watcher is in that step.
            leased.onStop()
        } finally {
            held.letGo()
        }

        // The watcher goes on with the sensor it has read, and the plugin refuses the connect.
        await("the connect was refused because the plugin is stopped") {
            logger.infos.any { it.contains(STOPPED_CONNECT_REFUSAL) }
        }
        assertThat(Libre3CgmDrivers.productionOrNull()).isNull()
        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()
        assertThat(leased.hasWorkScope()).isFalse()
    }

    @Test
    fun `a pre-soak promoted while the radio is lent out stays backed off until the radio is free`() = runTest {
        whenever(activePlugin.activeCalibration).thenReturn(mock<Calibration>())
        val leased = pluginWithRadioLease()
        leased.promotionAlerter = {}
        leased.onStart()
        radioOwner.value = "pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        assertThat(Libre3SensorStore(context, Libre3CgmDrivers.STAGING_NAMESPACE).saveIdentityAndWait(STAGED)).isTrue()
        assertThat(leased.beginStaging(STAGED)).isTrue()
        val presoak = Libre3CgmDrivers.stagingOrNull()
        assertThat(presoak?.isRadioBackedOff()).isTrue()

        assertThat(leased.promoteStagingToProduction()).isEqualTo(PromotionResult.Ok)

        // The promoted instance is the production driver now, and it is still backed off.
        assertThat(Libre3CgmDrivers.productionOrNull()).isSameInstanceAs(presoak)
        assertThat(Libre3CgmDrivers.stagingOrNull()).isNull()
        assertThat(presoak?.isRadioBackedOff()).isTrue()
        // The watcher takes the back off away from it as from any production driver.
        radioOwner.value = null
        awaitBackOff(false) { presoak }
        leased.onStop()
    }

    @Test
    fun `a lease the watcher never saw leaves no back off on a driver built in that time`() = runTest {
        val held = HeldPreferences(productionPrefs)
        whenever(context.getSharedPreferences(PRODUCTION_PREFS_NAME, Context.MODE_PRIVATE)).thenReturn(held)
        val leased = pluginWithRadioLease()
        leased.onStart()
        radioOwner.value = "first pump setup"
        awaitBackOff(true) { Libre3CgmDrivers.productionOrNull() }
        try {
            // The watcher says "the radio is free" and is then held in its reconnect step, so it
            // cannot see the next owners.
            held.holdOtherThreads()
            radioOwner.value = null
            awaitBackOff(false) { Libre3CgmDrivers.productionOrNull() }
            assertThat(held.awaitHeldRead()).isTrue()

            // A pump setup takes the radio, a pre-soak starts, and the radio is given back, all
            // before the watcher runs again.
            radioOwner.value = "second pump setup"
            assertThat(leased.beginStaging(STAGED)).isTrue()
            radioOwner.value = null

            // The owner is the same as at the last answer of the watcher, so the watcher will say
            // nothing more. A back off set from the owner itself would stay for ever.
            assertThat(Libre3CgmDrivers.stagingOrNull()?.isRadioBackedOff()).isFalse()
        } finally {
            held.letGo()
        }

        // The watcher still works, and the pre-soak driver follows the next lease.
        takeAndGiveBackLease { Libre3CgmDrivers.stagingOrNull() }
        leased.onStop()
    }

    /**
     * Preferences whose reads can be held for every thread but the one of the test.
     *
     * It holds the lease watcher at the place where it reads the stored sensor, which is after its
     * answer to the drivers and before any connect.
     */
    private class HeldPreferences(private val real: SharedPreferences) : SharedPreferences by real {

        private val testThread = Thread.currentThread()
        private val heldRead = CountDownLatch(1)

        @Volatile
        private var gate: CountDownLatch? = null

        /** From now on a read from another thread waits for [letGo]. */
        fun holdOtherThreads() {
            gate = CountDownLatch(1)
        }

        /** Waits until a read of another thread is held. False when none came. */
        fun awaitHeldRead(): Boolean = heldRead.await(AWAIT_MS, TimeUnit.MILLISECONDS)

        /** Lets the held reads go on, and holds no more. */
        fun letGo() {
            val current = gate
            gate = null
            current?.countDown()
        }

        override fun getString(key: String?, defValue: String?): String? {
            val current = gate
            if (current != null && Thread.currentThread() !== testThread) {
                heldRead.countDown()
                current.await(2 * AWAIT_MS, TimeUnit.MILLISECONDS)
            }
            return real.getString(key, defValue)
        }
    }

    /** A logger that keeps the info lines, so a test can wait for one. */
    private class InfoRecordingLogger(
        private val delegate: AAPSLogger = AAPSLoggerTest(),
    ) : AAPSLogger by delegate {

        val infos = CopyOnWriteArrayList<String>()

        override fun info(tag: LTag, message: String) {
            infos += message
            delegate.info(tag, message)
        }
    }

    companion object {

        private val STAGED = Libre3SensorIdentity(
            serialNumber = "MH0STOPPED",
            bleAddress = "AA:BB:CC:DD:EE:03",
            blePin = byteArrayOf(9, 8, 7, 6),
            receiverId = 4321,
            generation = 0,
            warmupMinutes = 60,
            wearDurationMinutes = 14 * 24 * 60,
            activatedAtMs = 1_777_216_508_000L,
        )

        /** A sensor for the production slot. */
        private val RUNNING = Libre3SensorIdentity(
            serialNumber = "MH0RUNNING",
            bleAddress = "AA:BB:CC:DD:EE:01",
            blePin = byteArrayOf(1, 2, 3, 4),
            receiverId = 1234,
            generation = 0,
            warmupMinutes = 60,
            wearDurationMinutes = 14 * 24 * 60,
            activatedAtMs = 1_777_000_000_000L,
        )

        /** How long a test waits for another thread at most. */
        private const val AWAIT_MS = 5_000L

        /** What the plugin logs when a connect is asked while it is stopped. */
        private const val STOPPED_CONNECT_REFUSAL = "BLE not started, the plugin is stopped"

        private const val PRODUCTION_PREFS_NAME = "libre3_sensor_store"
        private const val STAGING_PREFS_NAME = "libre3_sensor_store_staging"
    }
}
