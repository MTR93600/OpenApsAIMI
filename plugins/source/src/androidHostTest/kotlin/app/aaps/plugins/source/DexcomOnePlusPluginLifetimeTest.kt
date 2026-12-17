package app.aaps.plugins.source

import app.aaps.core.interfaces.ble.BleRadioPriority
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.StagingState
import app.aaps.core.keys.interfaces.PreferenceItem
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.plugins.dexcomoneplus.OnePlusCgmDriver
import app.aaps.plugins.dexcomoneplus.OnePlusCgmDriverStub
import app.aaps.plugins.dexcomoneplus.OnePlusGlucoseSample
import app.aaps.plugins.dexcomoneplus.OnePlusGlucoseWatcher
import app.aaps.plugins.dexcomoneplus.OnePlusInstalledApps
import app.aaps.plugins.dexcomoneplus.OnePlusWarmupState
import app.aaps.plugins.dexcomoneplus.identity.OnePlusSensorPrefs
import app.aaps.plugins.dexcomoneplus.identity.OnePlusSensorStore
import app.aaps.plugins.dexcomoneplus.scan.OnePlusBleScanner
import app.aaps.plugins.dexcomoneplus.scan.OnePlusBleScannerStub
import app.aaps.plugins.dexcomoneplus.session.OnePlusBondRepairState
import app.aaps.shared.tests.AAPSLoggerTest
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.timeout
import org.mockito.kotlin.times
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * When the work of the Dexcom ONE+ plugin runs.
 *
 * Nothing may run for a user who never enables the plugin, and nothing may keep running after
 * `onStop`. The state flows must still answer while the plugin is off, because the overview reads
 * them for every BG source.
 */
class DexcomOnePlusPluginLifetimeTest : TestBase() {

    @Mock lateinit var rh: ResourceHelper
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var config: Config
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var notificationManager: NotificationManager
    @Mock lateinit var activePlugin: ActivePlugin

    private val warmupBasalGuard: DexcomOnePlusWarmupBasalGuard = mock()

    /** Who holds the radio. Null: the radio is free, no pump setup holds it. */
    private val radioOwner = MutableStateFlow<String?>(null)
    private val bleRadioPriority: BleRadioPriority = mock<BleRadioPriority>().also {
        whenever(it.owner).thenReturn(radioOwner)
    }
    private lateinit var driver: OnePlusCgmDriverStub
    private lateinit var host: FakeHost
    private lateinit var plugin: DexcomOnePlusPlugin

    @BeforeEach
    fun setup() = runTest {
        whenever(persistenceLayer.getBgReadingsDataFromTime(any(), any())).thenReturn(emptyList())
        driver = OnePlusCgmDriverStub()
        host = FakeHost(driver)
        plugin = pluginWith(host)
    }

    private fun pluginWith(fakeHost: FakeHost, radio: BleRadioPriority = bleRadioPriority) = DexcomOnePlusPlugin(
        rh, AAPSLoggerTest(), preferences, config, notificationManager, fakeHost, persistenceLayer,
        warmupBasalGuard, radio, activePlugin, rxBus,
    )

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
    fun `the warm-up status follows the driver without a running collector`() {
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.WARMING, remainingMs = 60_000L))

        assertThat(plugin.warmupStatus.value).isNotNull()
        assertThat(plugin.hasRunningWork()).isFalse()

        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.READY))

        assertThat(plugin.warmupStatus.value).isNull()
    }

    @Test
    fun `nothing keeps running after onStop`() = runTest {
        plugin.onStart()
        // A lost link arms the reconnect watchdog: a coroutine that waits five minutes.
        plugin.onSession(up = false, reason = "link lost")
        assertThat(plugin.hasRunningWork()).isTrue()

        plugin.onStop()

        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `a database write still waiting is cancelled by onStop`() = runTest {
        // The write of a reading never returns, so only onStop can end it. The watchdog is not
        // involved here: onStop cancels the watchdog on its own, this checks the rest of the work.
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).doSuspendableAnswer { awaitCancellation() }
        plugin.onStart()
        plugin.onGlucose(OnePlusGlucoseSample(mgdl = 120.0, timestampMs = System.currentTimeMillis(), sequence = 900_001L))
        assertThat(plugin.hasRunningWork()).isTrue()

        plugin.onStop()

        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `a start after a stop gets working again`() = runTest {
        plugin.onStart()
        plugin.onStop()

        plugin.onStart()
        plugin.onSession(up = false, reason = "link lost")

        assertThat(plugin.hasRunningWork()).isTrue()
        plugin.onStop()
        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `the basal guard is asked on each warm-up or connection change while the plugin runs`() = runTest {
        plugin.onStart()

        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.WARMING, remainingMs = 60_000L))
        verifyBlocking(warmupBasalGuard, timeout(5_000L).times(1)) { ensureProfileBasalDuringWarmup(eq(plugin), any(), any()) }
        // A reconnect with only a new status text is a change too: the glucose may be older by now.
        // Each change is awaited before the next one: the state is a StateFlow, and two changes sent
        // at once may be merged into one before the collector sees them.
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.RECONNECTING, message = "attempt 1"))
        verifyBlocking(warmupBasalGuard, timeout(5_000L).times(2)) { ensureProfileBasalDuringWarmup(eq(plugin), any(), any()) }
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.RECONNECTING, message = "attempt 2"))
        verifyBlocking(warmupBasalGuard, timeout(5_000L).times(3)) { ensureProfileBasalDuringWarmup(eq(plugin), any(), any()) }

        plugin.onStop()
    }

    @Test
    fun `the basal guard runs only between onStart and onStop`() = runTest {
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.WARMING, remainingMs = 60_000L))
        plugin.onStart()
        verifyBlocking(warmupBasalGuard, timeout(5_000L).times(1)) { ensureProfileBasalDuringWarmup(eq(plugin), any(), any()) }
        assertThat(plugin.isWarmupGuardRunning()).isTrue()
        plugin.onStop()

        // No collector and no job are left after onStop, so nothing can call the guard again.
        assertThat(plugin.isWarmupGuardRunning()).isFalse()
        assertThat(plugin.hasRunningWork()).isFalse()
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.RECONNECTING, message = "after stop"))

        verifyBlocking(warmupBasalGuard, times(1)) { ensureProfileBasalDuringWarmup(any(), any(), any()) }
    }

    @Test
    fun `late driver callbacks after onStop start no work`() = runTest {
        plugin.onStart()
        plugin.onStop()

        plugin.onSession(up = false, reason = "link lost")
        plugin.onGlucose(OnePlusGlucoseSample(mgdl = 120.0, timestampMs = System.currentTimeMillis(), sequence = 900_002L))
        plugin.onWarmup(OnePlusWarmupState(phase = OnePlusWarmupState.Phase.RECONNECTING, message = "late"))

        assertThat(plugin.isStopped()).isTrue()
        assertThat(plugin.hasWorkScope()).isFalse()
        assertThat(plugin.isReconnectWatchdogArmed()).isFalse()
        assertThat(plugin.hasRunningWork()).isFalse()
    }

    @Test
    fun `user actions after onStop are refused and connect nothing`() = runTest {
        plugin.onStart()
        plugin.onStop()
        val attachesBefore = host.attachCount

        assertThat(plugin.beginStaging("AA:BB:CC:DD:EE:FF")).isFalse()
        assertThat(plugin.promoteStagingToProduction(allowEarly = true))
            .isEqualTo(PromotionResult.Rejected(PromotionRejectReason.STAGING_ABSENT))

        // beginStaging attaches the pre-soak driver before it connects. It never got that far.
        assertThat(host.attachCount).isEqualTo(attachesBefore)
        assertThat(plugin.hasWorkScope()).isFalse()
        assertThat(plugin.stagingState.value).isEqualTo(StagingState.ABSENT)
    }

    @Test
    fun `onStop finishes its work even when the driver throws`() = runTest {
        val throwing = ThrowingDriver()
        val throwingHost = FakeHost(throwing)
        val stopping = pluginWith(throwingHost)
        stopping.onStart()
        stopping.onSession(up = false, reason = "link lost")
        assertThat(stopping.hasRunningWork()).isTrue()

        stopping.onStop()

        assertThat(throwing.shutdownCalls).isEqualTo(2) // production and staging slot, both tried
        assertThat(throwingHost.sessionServiceWanted).contains(false)
        assertThat(stopping.hasWorkScope()).isFalse()
        assertThat(stopping.hasRunningWork()).isFalse()
    }

    @Test
    fun `onStop does not build a driver only to shut it down`() = runTest {
        val noDriverYet = FakeHost(driver, built = false)
        val stopping = pluginWith(noDriverYet)
        stopping.onStart()
        val requestsBefore = noDriverYet.settledDriverRequests()

        stopping.onStop()

        assertThat(noDriverYet.driverRequests.get()).isEqualTo(requestsBefore)
        assertThat(noDriverYet.sessionServiceWanted).contains(false)
    }

    /**
     * The driver count once the work [DexcomOnePlusPlugin.onStart] launched has made its first pass.
     *
     * Those watchers run on `aapsIoDispatcher`, which `runTest` does not drive, and each of them
     * reads the `driver` property, which asks the host every time. Reading the count straight after
     * `onStart` therefore raced them: two of their reads landed between the count and the assertion
     * below, and the test blamed `onStop` for requests `onStart` had made. It failed only under
     * load, which is the worst way for a test to fail.
     *
     * Both watchers repeat once a minute, so a count that has stopped moving is settled and leaves
     * a wide window for the assertion. Waiting for silence is bounded: if the count never settles,
     * the last one is returned and the assertion still runs.
     */
    private fun FakeHost.settledDriverRequests(): Int {
        var previous = -1
        val giveUpAt = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (System.currentTimeMillis() < giveUpAt) {
            val seen = driverRequests.get()
            if (seen == previous) return seen
            previous = seen
            Thread.sleep(SETTLE_STEP_MS)
        }
        return driverRequests.get()
    }

    @Test
    fun `a radio lease change builds no pre-soak driver when none exists`() = runTest {
        val production = RecordingDriver()
        val staging = RecordingDriver()
        val noDriverYet = FakeHost(production, built = false, staging = staging)
        val leased = pluginWith(noDriverYet)
        leased.onStart()
        awaitBackOff(production, false)

        radioOwner.value = "pump setup"
        awaitBackOff(production, true)
        radioOwner.value = null
        awaitBackOff(production, false)

        // The production driver was built by onStart and follows the lease. No pre-soak sensor is
        // stored, so nothing may build that driver, and nothing is said to it.
        assertThat(noDriverYet.stagingBuilds.get()).isEqualTo(0)
        assertThat(staging.backOffCalls).isEmpty()
        leased.onStop()
        assertThat(noDriverYet.stagingBuilds.get()).isEqualTo(0)
    }

    @Test
    fun `a pre-soak driver that exists follows the radio lease`() = runTest {
        val production = RecordingDriver()
        val staging = RecordingDriver()
        val leased = pluginWith(FakeHost(production, built = true, staging = staging))
        leased.onStart()
        awaitBackOff(staging, false)

        radioOwner.value = "pump setup"
        awaitBackOff(production, true)
        awaitBackOff(staging, true)
        radioOwner.value = null
        awaitBackOff(production, false)
        awaitBackOff(staging, false)

        leased.onStop()
    }

    @Test
    fun `a pre-soak driver started while the radio is lent out backs off at once`() = runTest {
        val production = RecordingDriver()
        val staging = RecordingDriver()
        val noDriverYet = FakeHost(production, built = false, staging = staging)
        val leased = pluginWith(noDriverYet)
        leased.onStart()
        radioOwner.value = "pump setup"
        // The watcher has seen the lease, and had no pre-soak driver to tell.
        awaitBackOff(production, true)
        assertThat(staging.backOffCalls).isEmpty()

        assertThat(leased.beginStaging("AA:BB:CC:DD:EE:FF")).isTrue()

        // Told in beginStaging itself, not by a later lease change.
        assertThat(staging.backOffCalls).containsExactly(true)
        radioOwner.value = null
        awaitBackOff(staging, false)
        leased.onStop()
    }

    @Test
    fun `a pre-soak driver started while the radio is free is told so`() = runTest {
        val production = RecordingDriver()
        val staging = RecordingDriver()
        val leased = pluginWith(FakeHost(production, built = false, staging = staging))
        leased.onStart()
        awaitBackOff(production, false)

        assertThat(leased.beginStaging("AA:BB:CC:DD:EE:FF")).isTrue()

        assertThat(staging.backOffCalls).containsExactly(false)
        leased.onStop()
    }

    @Test
    fun `a lease the watcher never saw leaves no back off on a driver built in that time`() = runTest {
        val owner = OwnerTheWatcherCanMiss()
        val radio: BleRadioPriority = mock<BleRadioPriority>().also {
            whenever(it.owner).thenReturn(owner)
        }
        val production = RecordingDriver()
        val staging = RecordingDriver()
        val leased = pluginWith(FakeHost(production, built = false, staging = staging), radio)
        leased.onStart()
        // The last answer of the watcher is "the radio is free".
        awaitBackOff(production, false)

        // A pump setup takes the radio, a pre-soak starts, and the radio is given back, all before
        // the watcher runs again. The watcher collects none of it.
        owner.now = "pump setup"
        assertThat(leased.beginStaging("AA:BB:CC:DD:EE:FF")).isTrue()
        owner.now = null

        // The owner is the same as at the last answer of the watcher, so the watcher will say
        // nothing more. A back off set from the owner itself would stay for ever.
        assertThat(staging.backOffCalls).containsExactly(false)
        assertThat(production.backOffCalls).doesNotContain(true)

        // The watcher still works, and the pre-soak driver follows the next lease.
        owner.now = "second pump setup"
        owner.seen.value = "second pump setup"
        awaitBackOff(staging, true)
        owner.now = null
        owner.seen.value = null
        awaitBackOff(staging, false)
        leased.onStop()
    }

    /**
     * An owner of the radio where the test decides what the lease watcher sees.
     *
     * A direct read of [value] gives [now]. A collector gets only what the test puts into [seen].
     * So a test can take the lease and give it back with [now] alone, and the watcher collects
     * nothing, as when both changes come before the watcher runs.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class OwnerTheWatcherCanMiss(
        val seen: MutableStateFlow<String?> = MutableStateFlow(null),
    ) : StateFlow<String?> by seen {

        @Volatile
        var now: String? = null

        override val value: String?
            get() = now
    }

    /** Waits until the last thing [driver] was told about the radio is [backOff]. */
    private fun awaitBackOff(driver: RecordingDriver, backOff: Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (driver.backOffCalls.lastOrNull() != backOff && System.currentTimeMillis() < deadline) Thread.sleep(5L)
        assertThat(driver.backOffCalls.lastOrNull()).isEqualTo(backOff)
    }

    @Test
    fun `the reconnect watchdog keeps asking while the session stays down`() = runTest {
        // The session is down and no new "session down" follows: a new session that fails before its
        // link is up reports only an error. One question was all the phone asked before.
        val asked = CountingDriver()
        val asking = pluginWith(FakeHost(asked))
        asking.reconnectWatchdogMs = 20L
        asking.onStart()

        asking.onSession(up = false, reason = "link lost")

        val deadline = System.currentTimeMillis() + 5_000L
        while (asked.resumeCalls.get() < 3 && System.currentTimeMillis() < deadline) Thread.sleep(10L)
        assertThat(asked.resumeCalls.get()).isAtLeast(3)

        asking.onStop()
        assertThat(asking.hasRunningWork()).isFalse()
    }

    @Test
    fun `the reconnect watchdog stops asking when the session is up`() = runTest {
        val asked = CountingDriver()
        val asking = pluginWith(FakeHost(asked))
        asking.reconnectWatchdogMs = 20L
        asking.onStart()
        asking.onSession(up = false, reason = "link lost")

        asking.onSession(up = true, reason = "session_reconnected")

        assertThat(asking.isReconnectWatchdogArmed()).isFalse()
        asking.onStop()
    }

    @Test
    fun `a repair tap says REPAIRING at once, before the session removes the bond`() {
        val asked = AtomicInteger(0)
        val repairing = pluginWith(FakeHost(object : OnePlusCgmDriver by OnePlusCgmDriverStub() {
            override fun requestBondRepair() {
                asked.incrementAndGet()
            }
        }))
        repairing.onBondRepair(OnePlusBondRepairState.BROKEN)

        repairing.requestBondRepair()

        assertThat(asked.get()).isEqualTo(1)
        assertThat(repairing.bondRepair.value).isEqualTo(OnePlusBondRepairState.REPAIRING)
    }

    @Test
    fun `a repair tap does nothing when the bond is not broken`() {
        val asked = AtomicInteger(0)
        val repairing = pluginWith(FakeHost(object : OnePlusCgmDriver by OnePlusCgmDriverStub() {
            override fun requestBondRepair() {
                asked.incrementAndGet()
            }
        }))

        repairing.requestBondRepair()

        assertThat(asked.get()).isEqualTo(0)
        assertThat(repairing.bondRepair.value).isEqualTo(OnePlusBondRepairState.NONE)
    }

    /** A driver whose session never comes up, and which counts how often it was asked to resume. */
    private class CountingDriver(inner: OnePlusCgmDriver = OnePlusCgmDriverStub()) : OnePlusCgmDriver by inner {

        val resumeCalls = AtomicInteger(0)

        override fun isSessionUp(): Boolean = false

        override fun resumeStoredSession(): Boolean {
            resumeCalls.incrementAndGet()
            return false
        }
    }

    /** A driver that keeps what it was told about the radio lease, in order. */
    private class RecordingDriver(inner: OnePlusCgmDriver = OnePlusCgmDriverStub()) : OnePlusCgmDriver by inner {

        val backOffCalls = CopyOnWriteArrayList<Boolean>()

        override fun setRadioBackOff(backOff: Boolean) {
            backOffCalls += backOff
        }
    }

    /** A driver whose stop calls all throw, as a broken Bluetooth stack can. */
    private class ThrowingDriver(inner: OnePlusCgmDriver = OnePlusCgmDriverStub()) : OnePlusCgmDriver by inner {

        var shutdownCalls = 0

        override fun removeWatcher(watcher: OnePlusGlucoseWatcher) = throw IllegalStateException("removeWatcher failed")

        override fun shutdown() {
            shutdownCalls++
            throw IllegalStateException("shutdown failed")
        }
    }

    private companion object {

        /** How long [settledDriverRequests] waits for the start-up reads to stop. */
        const val SETTLE_TIMEOUT_MS = 5_000L

        /** How long it waits between two looks at the count. */
        const val SETTLE_STEP_MS = 50L
    }

    /**
     * Everything the plugin asks of the phone, answered without Bluetooth or a file.
     *
     * @param built whether the registry already holds the driver instances. As in the real
     *   registry, an instance that was asked for exists from then on.
     * @param staging the pre-soak driver. The same instance as [driver] unless a test tells them apart.
     */
    private class FakeHost(
        private val driver: OnePlusCgmDriver,
        built: Boolean = true,
        private val staging: OnePlusCgmDriver = driver,
    ) : DexcomOnePlusHost {

        private val stores = mutableMapOf<String?, OnePlusSensorStore>()

        /** Calls that would build a driver in the real registry. Also counted from the IO thread. */
        val driverRequests = AtomicInteger(0)

        /** How often a pre-soak driver was built because none existed. */
        val stagingBuilds = AtomicInteger(0)
        private val productionBuilt = AtomicBoolean(built)
        private val stagingBuilt = AtomicBoolean(built)
        var attachCount = 0
        val sessionServiceWanted = mutableListOf<Boolean>()

        override fun attachPlatform(driver: OnePlusCgmDriver) {
            attachCount++
        }

        override fun slotStore(namespace: String?): OnePlusSensorStore =
            stores.getOrPut(namespace) { OnePlusSensorStore(MemoryPrefs()) }

        override val stagingNamespace: String = "staging"
        override val notUsableReason: TextRef? = null
        override val platformNote: TextRef? = null
        override val supportsStaging: Boolean = true
        override val installedApps: OnePlusInstalledApps? = null
        override fun productionDriver(): OnePlusCgmDriver = driver.also {
            driverRequests.incrementAndGet()
            productionBuilt.set(true)
        }

        override fun stagingDriver(): OnePlusCgmDriver = staging.also {
            driverRequests.incrementAndGet()
            if (stagingBuilt.compareAndSet(false, true)) stagingBuilds.incrementAndGet()
        }

        override fun existingProductionDriver(): OnePlusCgmDriver? = driver.takeIf { productionBuilt.get() }
        override fun existingStagingDriver(): OnePlusCgmDriver? = staging.takeIf { stagingBuilt.get() }
        override fun attachProductionDriver(watcher: OnePlusGlucoseWatcher): OnePlusCgmDriver =
            driver.also {
                productionBuilt.set(true)
                it.addWatcher(watcher)
            }

        override fun promoteStagingInstance(): OnePlusCgmDriver? = null
        override fun setSessionServiceWanted(wanted: Boolean) {
            sessionServiceWanted += wanted
        }
        override fun showWarmup(state: OnePlusWarmupState) = Unit
        override fun cancelWarmupNotification() = Unit
        override fun alert(message: String) = Unit
        override fun screenScanner(): OnePlusBleScanner = OnePlusBleScannerStub()
        override fun screenItems(plugin: DexcomOnePlusPlugin): List<PreferenceItem> = emptyList()
        override fun openScreen(screen: DexcomOnePlusHost.Screen, navigate: (NavigationRequest) -> Unit) = Unit
        override suspend fun driverLog(): DexcomOnePlusHost.DriverLog =
            DexcomOnePlusHost.DriverLog(emptyList(), SourceStrings.dexcom_oneplus_log_note_file)

        override val logSharer: ((String) -> Unit)? = null
    }

    /** An empty slot store in memory. */
    private class MemoryPrefs : OnePlusSensorPrefs {

        private val values = mutableMapOf<String, Any>()

        override fun getString(key: String): String? = values[key] as? String
        override fun getLong(key: String, defaultValue: Long): Long = values[key] as? Long ?: defaultValue
        override fun getInt(key: String, defaultValue: Int): Int = values[key] as? Int ?: defaultValue
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = values[key] as? Boolean ?: defaultValue
        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun edit(block: OnePlusSensorPrefs.Editor.() -> Unit) {
            object : OnePlusSensorPrefs.Editor {
                override fun putString(key: String, value: String?) {
                    if (value == null) values.remove(key) else values[key] = value
                }

                override fun putLong(key: String, value: Long) {
                    values[key] = value
                }

                override fun putInt(key: String, value: Int) {
                    values[key] = value
                }

                override fun putBoolean(key: String, value: Boolean) {
                    values[key] = value
                }

                override fun remove(key: String) {
                    values.remove(key)
                }

                override fun clear() {
                    values.clear()
                }
            }.block()
        }
    }
}
