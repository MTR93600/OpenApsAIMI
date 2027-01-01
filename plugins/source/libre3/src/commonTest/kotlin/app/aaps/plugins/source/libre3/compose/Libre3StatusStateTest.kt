package app.aaps.plugins.source.libre3.compose

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.CgmWarmup
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the status screen shows (acceptance U2): the banner, the rows and the buttons, for each phase of the sensor. */
class Libre3StatusStateTest {

    /** Writes a text as its name, so the test sees which text is used, with which values. */
    private object NameResolver : TextResolver {

        override fun gs(ref: TextRef): String = when (ref) {
            is TextRef.Literal    -> ref.text
            is TextRef.Named      -> ref.name + ref.args
            is TextRef.AndroidRes -> "res:${ref.id}" + ref.args
        }

        override fun gs(ref: TextRef, vararg args: Any?): String = gs(ref.withArgs(*args))
        override fun gsNotLocalised(ref: TextRef): String = gs(ref)
    }

    private companion object {

        const val MINUTE = 60_000L
        const val START = 1_777_216_508_000L
        const val WEAR = 15 * 24 * 60
        const val END = START + WEAR * MINUTE

        val IDENTITY = Libre3SensorIdentity("0RRC989AQ", "CC:22:DF:B8:F9:58", byteArrayOf(1, 2, 3, 4), 42, 1, 60, WEAR, START)
    }

    private val format = Libre3StatusFormat(rh = NameResolver, glucose = { "bg$it" }, time = { "time$it" }, dateTime = { "date$it" })
    private val actions = Libre3StatusActions(onStart = {}, onScan = {}, onForget = {}, onOpenLog = {})

    private fun input(
        identity: Libre3SensorIdentity? = IDENTITY,
        link: Libre3LinkState = Libre3LinkState.STREAMING,
        state: CgmSensorState = CgmSensorState(),
        stopped: String? = null,
        sensorError: Boolean = false,
        reading: GV? = null,
        bluetoothOff: Boolean = false,
        now: Long = START + 3 * 24 * 60 * MINUTE
    ) = Libre3StatusInput(identity, link, state, stopped, sensorError, reading, bluetoothOff, now)

    private fun name(ref: TextRef) = NameResolver.gs(ref)

    @Test
    fun noSensorOffersToStartOne() {
        val screen = Libre3StatusState.build(input(identity = null), format, actions)
        assertEquals(Libre3Phase.NO_SENSOR, Libre3StatusState.phase(input(identity = null)))
        assertEquals(name(Libre3Strings.libre3_banner_no_sensor), screen.statusBanner?.text)
        assertEquals(listOf(name(Libre3Strings.libre3_start)), screen.primaryActions.map { it.label })
        // The driver log is there also without a sensor: it helps to find out why a scan failed.
        assertEquals(listOf(name(Libre3Strings.libre3_log)), screen.managementActions.map { it.label })
    }

    @Test
    fun anActiveSensorShowsItsReadingAndCanBeForgotten() {
        val reading = GV(timestamp = START + 100 * MINUTE, raw = null, value = 112.0, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.LIBRE_3)
        val screen = Libre3StatusState.build(input(reading = reading), format, actions)
        assertEquals(StatusLevel.NORMAL, screen.statusBanner?.level)
        val rows = screen.infoRows.filterIsInstance<PumpInfoRow>().associate { it.label to it.value }
        assertEquals(NameResolver.gs(Libre3Strings.libre3_reading_at, "bg112.0", "time${START + 100 * MINUTE}"), rows[name(Libre3Strings.libre3_row_last_reading)])
        assertEquals("0RRC989AQ", rows[name(Libre3Strings.libre3_row_serial)])
        assertEquals("date$END", rows[name(Libre3Strings.libre3_row_ends)])
        assertEquals(listOf(name(Libre3Strings.libre3_log), name(Libre3Strings.libre3_forget_sensor)), screen.managementActions.map { it.label })
    }

    @Test
    fun aLinkThatWaitsForAScanOffersTheScan() {
        val screen = Libre3StatusState.build(input(stopped = "refused"), format, actions)
        assertEquals(StatusLevel.WARNING, screen.statusBanner?.level)
        assertEquals(name(Libre3Strings.libre3_scan), screen.primaryActions.first().label)
    }

    @Test
    fun theWarmupShowsTheTimeLeftAndItsProgress() {
        val now = START + 15 * MINUTE
        val state = CgmSensorState(warmup = CgmWarmup(endsAtMs = START + 60 * MINUTE, totalMs = 60 * MINUTE, saidBySensor = true))
        val banner = Libre3StatusState.build(input(state = state, now = now), format, actions).statusBanner
        assertEquals(Libre3Phase.WARMING_UP, Libre3StatusState.phase(input(state = state, now = now)))
        assertEquals(0.25f, banner?.progress)
    }

    @Test
    fun anEndedSensorIsCriticalAndItsEndRowToo() {
        val screen = Libre3StatusState.build(input(now = END), format, actions)
        assertEquals(StatusLevel.CRITICAL, screen.statusBanner?.level)
        assertEquals(StatusLevel.CRITICAL, screen.infoRows.filterIsInstance<PumpInfoRow>().first { it.label == name(Libre3Strings.libre3_row_ends) }.level)
    }

    @Test
    fun theEndRowTurnsOrangeTwelveHoursBefore() {
        val ends = { now: Long -> Libre3StatusState.build(input(now = now), format, actions).infoRows.filterIsInstance<PumpInfoRow>().first { it.label == name(Libre3Strings.libre3_row_ends) }.level }
        assertEquals(StatusLevel.UNSPECIFIED, ends(END - Libre3StatusState.ENDING_SOON_MS - 1))
        assertEquals(StatusLevel.WARNING, ends(END - Libre3StatusState.ENDING_SOON_MS))
    }

    @Test
    fun aSensorProblemOrFaultIsAWarning() {
        assertEquals(Libre3Phase.PROBLEM, Libre3StatusState.phase(input(sensorError = true)))
        assertEquals(Libre3Phase.PROBLEM, Libre3StatusState.phase(input(state = CgmSensorState(problemSinceMs = START))))
    }

    @Test
    fun bluetoothOffIsTheBannerWhileTheSensorRuns() {
        val screen = Libre3StatusState.build(input(bluetoothOff = true), format, actions)
        assertEquals(name(Libre3Strings.libre3_banner_bluetooth_off), screen.statusBanner?.text)
    }

    @Test
    fun aSecondSensorIsOfferedOnlyWithASensorInUseAndNoSecondOne() {
        val labels = { i: Libre3StatusInput -> Libre3StatusState.build(i, format, actions).primaryActions.map { it.label } }
        assertTrue(name(Libre3Strings.libre3_start_second) in labels(input()))
        assertTrue(name(Libre3Strings.libre3_start_second) !in labels(input().copy(hasSecondSensor = true)))
        assertTrue(name(Libre3Strings.libre3_start_second) !in labels(input(identity = null)))
    }
}
