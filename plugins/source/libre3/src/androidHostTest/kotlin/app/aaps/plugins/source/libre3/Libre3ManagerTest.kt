package app.aaps.plugins.source.libre3

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.alerts.Alert
import app.aaps.core.interfaces.alerts.AlertLifetime
import app.aaps.core.interfaces.alerts.Alerts
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.source.CgmAttention
import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.libre3.alerts.Libre3AlertKind
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules
import app.aaps.plugins.source.libre3.ble.Libre3LinkListener
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.identity.Libre3Stores
import app.aaps.plugins.source.libre3.identity.MemorySensorPrefs
import app.aaps.plugins.source.libre3.keys.Libre3BooleanKey
import app.aaps.plugins.source.libre3.keys.Libre3IntKey
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTransceiver
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3PatchState
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.parse.Libre3SensorCondition
import app.aaps.plugins.source.libre3.parse.Libre3Trend
import app.aaps.plugins.source.libre3.ports.Libre3Link
import app.aaps.plugins.source.libre3.ports.Libre3LinkFactory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub

/**
 * What the driver stores from what the link gives (`_docs/CGM_DRIVER_ACCEPTANCE.md`, B1 to B5), and when the link runs.
 * The real store, in memory; a link that the test drives; a database that writes down each insert.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Libre3ManagerTest {

    private companion object {

        const val MINUTE = 60_000L
        const val START = 1_777_216_508_000L

        val IDENTITY = Libre3SensorIdentity(
            serialNumber = "0RRC989AQ", bleAddress = "CC:22:DF:B8:F9:58", blePin = byteArrayOf(1, 2, 3, 4), receiverId = 42,
            generation = 1, warmupMinutes = 60, wearDurationMinutes = 15 * 24 * 60, activatedAtMs = START,
        )
    }

    private class FakeLink : Libre3Link {

        override val state = MutableStateFlow(Libre3LinkState.IDLE)
        var connects = 0
        var closed = false

        override fun connect() {
            connects++
        }

        override suspend fun close() {
            closed = true
        }
    }

    /** One insert: the values and the sensor change. */
    private data class Insert(val values: List<GV>, val sensorChange: Long?)

    /**
     * The phone time at the start of a test. It goes on with the virtual time of the test: a clock that stands still
     * would keep a wait for the end of the warm-up from ever ending, and the test would hang.
     */
    private var start = START + 3 * 24 * 60 * MINUTE
    private var virtualTime: () -> Long = { 0L }
    private fun now(): Long = start + virtualTime()
    private val dateUtil: DateUtil = mock { on { now() } doAnswer { now() } }
    private val inserts = mutableListOf<Insert>()
    private var databaseFails = false
    private val persistence: PersistenceLayer = mock<PersistenceLayer>().stub {
        on { insertCgmSourceData(any(), any(), any(), anyOrNull()) } doAnswer { call ->
            if (databaseFails) error("disk full")
            @Suppress("UNCHECKED_CAST")
            inserts += Insert(call.arguments[1] as List<GV>, call.arguments[3] as Long?)
            PersistenceLayer.TransactionResult()
        }
    }

    /** The alerts raised and not resolved, by key. */
    private val raised = mutableMapOf<String, Alert>()
    private val alerts: Alerts = mock {
        on { raise(any()) } doAnswer { call -> (call.arguments[0] as Alert).let { raised[it.key] = it }; Unit }
        on { resolve(any(), any()) } doAnswer { call -> raised.remove(call.arguments[1] as String); Unit }
        on { resolveAll(any()) } doAnswer { raised.clear(); Unit }
    }

    /** The setting of the automatic switch. */
    private var autoSwitch = false
    private val preferences: Preferences = mock {
        on { get(Libre3BooleanKey.AutoSwitch) } doAnswer { autoSwitch }
        on { get(Libre3IntKey.AutoSwitchHours) } doAnswer { 10 }
    }

    /** The settings of the two sensors: they stay over an app restart. */
    private val prefs = MemorySensorPrefs()
    private val stagingPrefs = MemorySensorPrefs()

    /** The links of the sensor in use, and their listeners. */
    private val links = mutableListOf<FakeLink>()
    private val listeners = mutableListOf<Libre3LinkListener>()

    /** The links of the second sensor, and their listeners. */
    private val stagingLinks = mutableListOf<FakeLink>()
    private val stagingListeners = mutableListOf<Libre3LinkListener>()

    private fun stagingStore() = Libre3SensorStore(stagingPrefs, identityPrefs = prefs, prefsName = "staging")

    /** The store of the second sensor that the manager got: the link of each slot is told apart by it. */
    private var currentStagingStore: Libre3SensorStore? = null
    private val factory = Libre3LinkFactory { store, listener ->
        FakeLink().also {
            if (store === currentStagingStore) {
                stagingLinks += it
                stagingListeners += listener
            } else {
                links += it
                listeners += listener
            }
        }
    }

    /** The managers of a test, closed at its end: a driver job that waits on (the minute check of a second sensor) would keep the test from ending. */
    private val managers = mutableListOf<Libre3Manager>()

    private fun TestScope.manager(): Libre3Manager {
        virtualTime = { testScheduler.currentTime }
        val staging = stagingStore().also { currentStagingStore = it }
        return Libre3Manager(dateUtil, persistence, alerts, preferences, Libre3Stores(Libre3SensorStore(prefs), staging), factory, StandardTestDispatcher(testScheduler))
            .also { managers += it }
    }

    /** A test in virtual time that closes its managers at its end. */
    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            managers.forEach { it.close() }
            managers.clear()
        }
    }

    private fun TestScope.activeManager(): Libre3Manager {
        Libre3SensorStore(prefs).saveIdentityAndWait(IDENTITY)
        return manager().also {
            it.setActive(true)
            runCurrent()
        }
    }

    private fun reading(lifeCount: Int, mgdl: Int? = 142, quality: Boolean = true) = Libre3GlucoseReading(
        lifeCount = lifeCount, glucoseMgdl = mgdl, uncappedGlucoseMgdl = mgdl ?: 700, rateOfChangeMgdlPerMinute = null,
        trend = Libre3Trend.STABLE, sensorCondition = Libre3SensorCondition.OK, dataQualityGood = quality, actionable = true, trendAndStatusByte = 0,
    )

    private fun TestScope.give(reading: Libre3GlucoseReading) {
        listeners.last().onGlucose(reading)
        runCurrent()
    }

    @Test
    fun `a good reading is stored as Libre 3 at the sensor time, with the sensor change at its start`() = test {
        activeManager()

        give(reading(lifeCount = 120, mgdl = 142))

        assertThat(inserts).hasSize(1)
        val value = inserts[0].values.single()
        assertThat(value.value).isEqualTo(142.0)
        assertThat(value.timestamp).isEqualTo(START + 120 * MINUTE)
        assertThat(value.sourceSensor).isEqualTo(SourceSensor.LIBRE_3)
        assertThat(inserts[0].sensorChange).isEqualTo(START)
    }

    @Test
    fun `the sensor change is recorded once, also after an app restart`() = test {
        activeManager()
        give(reading(lifeCount = 120))
        give(reading(lifeCount = 121))

        manager().setActive(true)
        runCurrent()
        give(reading(lifeCount = 122))

        assertThat(inserts.map { it.sensorChange }).containsExactly(START, null, null).inOrder()
    }

    @Test
    fun `a reading that came already is stored once, also after an app restart`() = test {
        activeManager()
        give(reading(lifeCount = 120))
        give(reading(lifeCount = 120))

        manager().setActive(true)
        runCurrent()
        give(reading(lifeCount = 120))

        assertThat(inserts).hasSize(1)
    }

    @Test
    fun `a low or a high is not stored, and shows as a problem of the sensor until a good reading`() = test {
        val manager = activeManager()

        give(reading(lifeCount = 120, mgdl = null))

        assertThat(inserts).isEmpty()
        assertThat(manager.hasProblem()).isTrue()
        assertThat(manager.sensorState.value.problemSinceMs).isEqualTo(now())

        give(reading(lifeCount = 121, mgdl = 80))
        assertThat(inserts).hasSize(1)
        assertThat(manager.hasProblem()).isFalse()
    }

    @Test
    fun `a reading in the warm-up is not stored and is no problem`() = test {
        start = START + 30 * MINUTE
        val manager = activeManager()

        give(reading(lifeCount = 30))

        assertThat(inserts).isEmpty()
        assertThat(manager.hasProblem()).isFalse()
        assertThat(manager.sensorState.value.warmup?.endsAtMs).isEqualTo(START + 60 * MINUTE)
    }

    @Test
    fun `a reading that the database did not take is stored at the next try`() = test {
        activeManager()
        databaseFails = true

        give(reading(lifeCount = 120))
        assertThat(inserts).isEmpty()

        databaseFails = false
        give(reading(lifeCount = 121))
        // The first one failed, so the sensor change and the restart mark did not move: both come with the next one.
        assertThat(inserts).hasSize(1)
        assertThat(inserts[0].sensorChange).isEqualTo(START)
    }

    @Test
    fun `nothing is stored and no link runs while Libre 3 is not the BG source`() = test {
        Libre3SensorStore(prefs).saveIdentityAndWait(IDENTITY)
        val manager = manager()
        runCurrent()

        assertThat(links).isEmpty()

        manager.setActive(true)
        runCurrent()
        assertThat(links.single().connects).isEqualTo(1)

        manager.setActive(false)
        runCurrent()
        assertThat(links.single().closed).isTrue()
        listeners.last().onGlucose(reading(lifeCount = 120))
        runCurrent()
        assertThat(inserts).isEmpty()
    }

    @Test
    fun `without a sensor there is no link, and the user is asked to pair`() = test {
        val manager = manager()
        manager.setActive(true)
        runCurrent()

        assertThat(links).isEmpty()
        assertThat(manager.attention.value).isEqualTo(CgmAttention.NOT_PAIRED)
        assertThat(manager.sensorLifetimeHours.value).isEqualTo(0)
    }

    @Test
    fun `the sensor lifetime is the life read over NFC, with no grace period`() = test {
        val manager = activeManager()

        assertThat(manager.sensorLifetimeHours.value).isEqualTo(15 * 24)
        assertThat(manager.attention.value).isNull()
    }

    @Test
    fun `a link that stops for good asks the user to scan the sensor again`() = test {
        val manager = activeManager()

        listeners.last().onStopped("the sensor refused this phone")
        runCurrent()

        assertThat(links.single().closed).isTrue()
        assertThat(manager.stoppedReason.value).isEqualTo("the sensor refused this phone")
        assertThat(manager.attention.value).isEqualTo(CgmAttention.NOT_PAIRED)
    }

    @Test
    fun `a scan while Libre 3 is not the BG source reads nothing`() = test {
        val manager = manager()
        var touched = false
        val tag = object : Libre3NfcTag {
            override val id = ByteArray(8)
            override suspend fun <T> connected(block: suspend (Libre3NfcTransceiver) -> T): T {
                touched = true
                error("not to be read")
            }
        }

        assertThat(manager.scan(tag, Libre3NfcConsent(ByteArray(8), activate = true))).isEqualTo(Libre3ScanOutcome.NotActive)
        assertThat(touched).isFalse()
    }

    // ---- the alerts (acceptance, section A) ----

    private fun status(error: Int = 0, state: Int = 4, life: Int = 4000) = Libre3PatchStatus(
        lifeCount = life, errorData = error, eventData = 0, index = 0, patchState = Libre3PatchState(state),
        currentLifeCount = life, stackDisconnectReason = 0, appDisconnectReason = 0,
    )

    private fun TestScope.give(status: Libre3PatchStatus) {
        listeners.last().onPatchStatus(status)
        runCurrent()
    }

    @Test
    fun `a fault of the sensor is raised at the time of the sensor and resolved when it is gone`() = test {
        val manager = activeManager()

        give(status(error = 3, life = 4000))

        val alert = raised.getValue(Libre3AlertKind.SENSOR_ERROR.id)
        assertThat(alert.raisedAt).isEqualTo(START + 4000 * MINUTE)
        assertThat(alert.lifetime).isEqualTo(AlertLifetime.CONDITION)
        assertThat(manager.hasSensorError()).isTrue()

        give(status(life = 4001))
        assertThat(raised).isEmpty()
        assertThat(manager.hasSensorError()).isFalse()
    }

    @Test
    fun `a code the driver does not know counts only from the second message in a row`() = test {
        activeManager()

        give(status(error = 99, life = 4000))
        assertThat(raised).isEmpty()

        give(status(error = 99, life = 4001))
        assertThat(raised.keys).containsExactly(Libre3AlertKind.SENSOR_ERROR.id)
    }

    @Test
    fun `a transmission problem raises nothing`() = test {
        activeManager()

        give(status(error = 7))

        assertThat(raised).isEmpty()
    }

    @Test
    fun `a refused link is raised, and a stopped driver resolves all its alerts`() = test {
        val manager = activeManager()
        val stoppedAt = now()

        listeners.last().onStopped("the sensor refused this phone")
        runCurrent()
        assertThat(raised.getValue(Libre3AlertKind.PAIRING_LOST.id).raisedAt).isEqualTo(stoppedAt)

        manager.setActive(false)
        runCurrent()
        assertThat(raised).isEmpty()
    }

    @Test
    fun `the end of life is announced 12 hours before, as a message to read`() = test {
        activeManager()
        val end = START + IDENTITY.wearDurationMinutes * MINUTE
        val ending = end - Libre3AlertRules.ENDING_LEAD_MS

        advanceTimeBy(ending - now() - MINUTE)
        runCurrent()
        assertThat(raised).isEmpty()

        advanceTimeBy(2 * MINUTE)
        runCurrent()
        val alert = raised.getValue(Libre3AlertKind.SENSOR_ENDING.id)
        assertThat(alert.raisedAt).isEqualTo(ending)
        assertThat(alert.lifetime).isEqualTo(AlertLifetime.EVENT)
    }

    /** The user's "Forget this sensor": the link ends, nothing is written to the sensor, and the marks of the sensor stay. */
    @Test
    fun `a forgotten sensor has no link, and the same sensor scanned again stores nothing twice`() = test {
        val manager = activeManager()
        give(reading(lifeCount = 120))

        manager.forgetSensor()
        runCurrent()

        assertThat(links.single().closed).isTrue()
        assertThat(manager.identity.value).isNull()
        assertThat(manager.attention.value).isEqualTo(CgmAttention.NOT_PAIRED)
        // The same sensor comes back with its old marks: reading 120 and its sensor change are not stored again.
        Libre3SensorStore(prefs).saveIdentityAndWait(IDENTITY)
        assertThat(Libre3SensorStore(prefs).loadLastLifeCount()).isEqualTo(120)
        assertThat(Libre3SensorStore(prefs).loadSensorChangeLoggedSerial()).isEqualTo(IDENTITY.serialNumber)
    }

    // ---- the second sensor (pre-soak) ----

    private val second = IDENTITY.copy(serialNumber = "0SECOND01", bleAddress = "AA:BB:CC:DD:EE:01", activatedAtMs = START + 2 * 24 * 60 * MINUTE)

    /** A sensor in use and a second sensor, both stored, with Libre 3 the BG source. */
    private fun TestScope.managerWithSecond(): Libre3Manager {
        Libre3SensorStore(prefs).saveIdentityAndWait(IDENTITY)
        stagingStore().saveIdentityAndWait(second)
        return manager().also {
            it.setActive(true)
            runCurrent()
        }
    }

    /** A reading of the second sensor, [minutes] after its start. */
    private fun TestScope.giveSecond(minutes: Int, mgdl: Int? = 120) {
        stagingListeners.last().onGlucose(reading(lifeCount = minutes, mgdl = mgdl))
        runCurrent()
    }

    /** Sets the phone clock to [minutes] after the start of the second sensor. */
    private fun clockAtSecond(minutes: Int) {
        start = second.activatedAtMs + minutes * MINUTE - virtualTime()
    }

    @Test
    fun `the readings of the second sensor are counted and never stored`() = test {
        clockAtSecond(105)
        val manager = managerWithSecond()

        for (minute in 100..104) giveSecond(minute)

        assertThat(inserts).isEmpty()
        val shown = manager.sensorState.value.secondSensor!!
        assertThat(shown.readings).isEqualTo(5)
        assertThat(shown.phase).isEqualTo(CgmSecondSensor.Phase.READY)
        assertThat(shown.switchOffer).isEqualTo(CgmSecondSensor.SwitchOffer.NORMAL)
        assertThat(stagingLinks.single().connects).isEqualTo(1)

        // Half an hour with no reading: the overview stops offering the switch, as the rules refuse it.
        advanceTimeBy(31 * MINUTE)
        runCurrent()
        assertThat(manager.sensorState.value.secondSensor!!.switchOffer).isNull()
    }

    @Test
    fun `the switch takes the second sensor into use and the calibration starts from the switch`() = test {
        clockAtSecond(105)
        val manager = managerWithSecond()
        for (minute in 100..104) giveSecond(minute)
        val switchedAt = now()

        assertThat(manager.promote(allowEarly = false)).isEqualTo(PromotionResult.Ok)
        runCurrent()

        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(second.serialNumber)
        assertThat(stagingStore().loadIdentity()).isNull()
        assertThat(manager.calibrationSessionStart).isEqualTo(switchedAt)
        assertThat(manager.sensorState.value.secondSensor).isNull()
        // Both old links closed, and the sensor that soaked has a link as the sensor in use.
        assertThat(links.first().closed).isTrue()
        assertThat(stagingLinks.single().closed).isTrue()
        assertThat(links.last().connects).isEqualTo(1)
        // Its first stored reading records its sensor change at its start.
        give(reading(lifeCount = 106))
        assertThat(inserts.single().sensorChange).isEqualTo(second.activatedAtMs)
    }

    @Test
    fun `a second sensor that is not ready is refused, and an early switch needs a recent reading`() = test {
        clockAtSecond(101)
        val manager = managerWithSecond()
        giveSecond(100)

        assertThat(manager.promote(allowEarly = false)).isEqualTo(PromotionResult.Rejected(PromotionRejectReason.STAGING_NO_VALID_GLUCOSE))
        assertThat(manager.switchOffer()).isEqualTo(CgmSecondSensor.SwitchOffer.EARLY)

        // 21 minutes later the early switch is refused: a sensor that went silent must not take over.
        start += 21 * MINUTE
        assertThat(manager.promote(allowEarly = true)).isEqualTo(PromotionResult.Rejected(PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE))
        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(IDENTITY.serialNumber)
    }

    @Test
    fun `a second sensor that reports a fault is never taken into use`() = test {
        clockAtSecond(105)
        val manager = managerWithSecond()
        for (minute in 100..104) giveSecond(minute)

        stagingListeners.last().onPatchStatus(status(error = 3, life = 105))
        runCurrent()

        assertThat(manager.promote(allowEarly = true)).isEqualTo(PromotionResult.Rejected(PromotionRejectReason.STAGING_SENSOR_FAILED))
        assertThat(manager.switchOffer()).isNull()
    }

    /** The sensor in use gives the loop nothing: the second one can take over at once, also with no reading yet. */
    @Test
    fun `the second sensor takes over at once when the sensor in use has ended`() = test {
        clockAtSecond(30)
        val manager = managerWithSecond()

        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()

        assertThat(manager.switchOffer()).isEqualTo(CgmSecondSensor.SwitchOffer.SENSOR_OUT)
        assertThat(manager.promote(allowEarly = false)).isEqualTo(PromotionResult.Ok)
    }

    @Test
    fun `giving the second sensor up ends its link and forgets it`() = test {
        val manager = managerWithSecond()

        manager.forgetStaging()
        runCurrent()

        assertThat(stagingLinks.single().closed).isTrue()
        assertThat(stagingStore().loadIdentity()).isNull()
        assertThat(manager.sensorState.value.secondSensor).isNull()
        assertThat(Libre3SensorStore(prefs).loadIdentity()).isEqualTo(IDENTITY)
    }

    // ---- the automatic switch ----

    @Test
    fun `with the automatic switch off nothing switches by itself`() = test {
        clockAtSecond(11 * 60)
        val manager = managerWithSecond()
        for (minute in 11 * 60 - 20 until 11 * 60) giveSecond(minute)

        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()

        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(IDENTITY.serialNumber)
        assertThat(manager.sensorState.value.secondSensor).isNotNull()
    }

    /** The sensor in use gives the loop nothing: with the automatic switch on, the second one takes over at once. */
    @Test
    fun `the automatic switch takes over at once when the sensor in use ends`() = test {
        autoSwitch = true
        clockAtSecond(30)
        managerWithSecond()

        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()

        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(second.serialNumber)
        assertThat(raised.getValue(Libre3AlertKind.SENSOR_SWITCHED.id).lifetime).isEqualTo(AlertLifetime.EVENT)
    }

    @Test
    fun `the automatic switch waits for the set hours and for recent readings`() = test {
        autoSwitch = true
        clockAtSecond(9 * 60)
        managerWithSecond()
        for (minute in 9 * 60 - 15 until 9 * 60) giveSecond(minute)
        // 9 hours after its scan: too early.
        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(IDENTITY.serialNumber)

        clockAtSecond(10 * 60 + 15)
        for (minute in 10 * 60 until 10 * 60 + 15) giveSecond(minute)
        runCurrent()

        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(second.serialNumber)
        assertThat(Libre3SensorStore(prefs).loadTakenIntoUse()).isGreaterThan(0L)
    }

    // ---- the switch on the alerts ----

    /** As the Dexcom G7: the alarm of a sensor that gives nothing has the switch to the second sensor, and it switches. */
    @Test
    fun `the alert of an ended sensor carries the switch to the second sensor`() = test {
        clockAtSecond(30)
        managerWithSecond()

        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()

        val alert = raised.getValue(Libre3AlertKind.SENSOR_ENDED_EARLY.id)
        val action = alert.action!!
        assertThat(action.run()).isTrue()
        runCurrent()
        assertThat(Libre3SensorStore(prefs).loadIdentity()?.serialNumber).isEqualTo(second.serialNumber)
    }

    @Test
    fun `without a second sensor the alert has no switch`() = test {
        activeManager()

        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()

        assertThat(raised.getValue(Libre3AlertKind.SENSOR_ENDED_EARLY.id).action).isNull()
    }

    /** A second sensor that reports a fault can never take over, so the alert loses the switch. */
    @Test
    fun `a failed second sensor takes the switch off the alert`() = test {
        clockAtSecond(30)
        managerWithSecond()
        listeners.last().onPatchStatus(status(error = 5))
        runCurrent()
        assertThat(raised.getValue(Libre3AlertKind.SENSOR_ENDED_EARLY.id).action).isNotNull()

        stagingListeners.last().onPatchStatus(status(error = 3, life = 31))
        runCurrent()

        assertThat(raised.getValue(Libre3AlertKind.SENSOR_ENDED_EARLY.id).action).isNull()
    }
}
