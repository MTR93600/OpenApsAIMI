package app.aaps.e2e

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.source.emulator.CgmEmulatorControl
import app.aaps.core.interfaces.source.emulator.EmulatedCgmAlarm
import app.aaps.core.interfaces.source.emulator.EmulatedCgmRequest
import app.aaps.di.testGraphs
import app.aaps.e2e.scenario.AbstractCgmScenarioTest
import app.aaps.e2e.scenario.CgmScenario
import app.aaps.e2e.scenario.CgmUnderTest
import app.aaps.plugins.source.libre3.Libre3Options
import app.aaps.plugins.source.libre3.alerts.Libre3AlertKind
import app.aaps.plugins.source.libre3.compose.Libre3ViewModel
import app.aaps.plugins.source.libre3.compose.Libre3WizardStep
import app.aaps.plugins.source.libre3.di.Libre3Accessors
import app.aaps.plugins.source.libre3.emulator.Libre3Emulator
import app.aaps.plugins.source.libre3.platform.AndroidLibre3EmulatorFile
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The CGM scenarios with the emulated FreeStyle Libre 3. The user starts or takes over a sensor with two NFC scans in the
 * wizard: the first reads it, the second, after the user agreed, writes to it.
 *
 * A Libre 3 sends one value each minute, and the driver reads no history of the sensor. So a minute is "given out" only
 * when a reading reached a paired phone (`Libre3Emulator.givenOut`), and a minute the phone missed stays missing. Some
 * scenarios are changed for that or for the one storing sensor, see their KDoc.
 */
@RunWith(AndroidJUnit4::class)
class Libre3ScenarioTest : AbstractCgmScenarioTest() {

    override fun cgmUnderTest(): CgmUnderTest = Libre3UnderTest()

    /** As the shared run, without the calibration: a Libre 3 is calibrated in the factory and takes none (B8). */
    @Test
    override fun fullRun() {
        scenario.bringUp()
        scenario.checkNothingStored()

        scenario.pair()
        scenario.awaitNewReading()
        scenario.checkNoGap()
        scenario.checkReadings()
        scenario.checkSensorChanges(1)
        scenario.checkNoAlert()
    }

    /** The phone is away for two minutes. The driver reads no history, so the gap stays, and the values go on after it. */
    @Test
    override fun outOfRangeAndBackFillsTheGap() =
        missMinutes { missing -> check(scenario.control.setOutOfRange(missing)) { "The emulator cannot be out of range" } }

    /** As [outOfRangeAndBackFillsTheGap], but the phone's Bluetooth is off. */
    @Test
    override fun bluetoothOffAndOn() =
        missMinutes { missing -> check(scenario.control.setBluetoothOn(!missing)) { "The emulator cannot switch Bluetooth off" } }

    /** @param miss with true, the phone gets nothing from the sensor until it is called with false */
    private fun missMinutes(miss: (Boolean) -> Unit) {
        scenario.bringUp()
        scenario.pair()
        scenario.awaitNewReading()
        scenario.checkNoGap()
        val emulator = Libre3UnderTest.emulator()

        val last = emulator.sensorMinute()
        miss(true)
        scenario.awaitTrue("the sensor measures two minutes the phone does not get", MINUTES_3_MS) { emulator.sensorMinute() >= last + MISSED + 1 }
        miss(false)

        scenario.awaitTrue("readings after the gap", MINUTES_5_MS) { emulator.sensorMinute() >= last + MISSED + AFTER_MINUTES }
        scenario.awaitNewReading()
        val given = scenario.control.state().readings.map { it.atMs }
        assertWithMessage("the second minute of the gap").that(given).doesNotContain(emulator.timeOfMinute(last + MISSED))
        scenario.checkNoGap()
        scenario.checkReadings()
        scenario.checkStillPaired()
    }

    /** One reading is lost on the way. The sensor does not send it again, so AAPS never gets that minute. The link stays up. */
    @Test
    override fun aLostAnswerKeepsTheLink() {
        scenario.bringUp()
        scenario.pair()
        scenario.awaitNewReading()
        val emulator = Libre3UnderTest.emulator()
        val links = scenario.control.state().links

        check(scenario.control.loseAnswer(EmulatedCgmRequest.READING)) { "The emulator cannot lose a reading" }
        val lost = emulator.sensorMinute() + 1
        scenario.awaitTrue("readings after the lost one", MINUTES_5_MS) { emulator.sensorMinute() >= lost + 2 }
        scenario.awaitNewReading()

        assertWithMessage("the lost minute").that(scenario.control.state().readings.map { it.atMs }).doesNotContain(emulator.timeOfMinute(lost))
        scenario.checkNoGap()
        scenario.checkReadings()
        assertWithMessage("links").that(scenario.control.state().links).isEqualTo(links)
        scenario.checkStillPaired()
    }

    /**
     * As the shared test, but the sensor change is not recorded at the scan. The driver records it with the first
     * reading of a new sensor, and a new one is in its 60 minute warm-up. The alert ends with the scan of the new sensor.
     */
    @Test
    override fun aFailedSensorAlertsUntilTheNextOne() {
        scenario.bringUp()
        scenario.pair()
        scenario.awaitNewReading()
        scenario.checkSensorChanges(1)
        scenario.checkNoAlert()

        check(scenario.control.raise(EmulatedCgmAlarm.SENSOR_FAILED)) { "The emulator cannot report a failed sensor" }
        scenario.checkAlert()

        scenario.startNewSensor()
        scenario.checkNoAlert()
        val emulator = Libre3UnderTest.emulator()
        scenario.awaitTrue("the new sensor runs in its warm-up", MINUTES_3_MS) { emulator.sensorMinute() >= WARMUP_MINUTES_SEEN }
        assertWithMessage("sensor changes in AAPS while the new sensor warms up").that(sensorChanges()).isEqualTo(1)
        scenario.checkNoAlert()
    }

    private fun sensorChanges(): Int =
        runBlocking { testGraphs.persistenceLayer.getTherapyEventDataFromTime(0L, TE.Type.SENSOR_CHANGE, ascending = true) }.count { it.isValid }

    @Test
    @Ignore("A Libre 3 is calibrated in the factory and takes no calibration (acceptance B8: CalibrationMode.AAPS)")
    override fun aRefusedCalibrationIsReportedAndKeepsTheLink() = Unit

    @Test
    @Ignore("A Libre 3 is calibrated in the factory and takes no calibration (acceptance B8: CalibrationMode.AAPS)")
    override fun aCalibrationWhoseAnswerIsLostIsNotSentAgain() = Unit

    private companion object {

        /** Minutes the phone misses. */
        const val MISSED = 2

        const val AFTER_MINUTES = 3

        /** Minutes of the new sensor before the check: none of them may record a sensor change. */
        const val WARMUP_MINUTES_SEEN = 2

        const val MINUTES_3_MS = 180_000L
        const val MINUTES_5_MS = 300_000L
    }
}

private class Libre3UnderTest : CgmUnderTest {

    override val emulatorOption = Libre3Options.EMULATE_LIBRE3
    override val pluginName = "Libre3SourcePlugin"
    override val alertSource = Libre3AlertKind.SOURCE
    override val readingInterval: Duration = 1.minutes

    /** The driver reads no history of the sensor: after a pairing AAPS has the live readings only. */
    override fun readingsIn(history: Duration): Int = 1

    override fun control(): CgmEmulatorControl = emulator().control

    override fun forgetSavedEmulator(context: Context) {
        File(context.filesDir, AndroidLibre3EmulatorFile.FILE_NAME).delete()
    }

    /** The scans start the sensor or take it over. The first pairing runs on the link that follows. */
    override fun pair(scenario: CgmScenario) {
        val pairings = control().state().pairings
        scan(scenario)
        scenario.awaitTrue("the sensor is paired", PAIRING_TIMEOUT) { control().state().pairings > pairings }
    }

    override fun startNewSensor(scenario: CgmScenario) {
        emulator().newSensor()
        scan(scenario)
    }

    /** The Libre 3 screen tells the user to scan the sensor again. */
    override fun repairPairing(scenario: CgmScenario) = scan(scenario)

    override fun tellsCalibrationRefused(scenario: CgmScenario): Boolean = false

    /** The driver raises its alert from the second health message in a row with an unknown code. `checkAlert` waits. */
    override fun endAlertDelay(scenario: CgmScenario) = Unit

    /**
     * The user goes through the two scans of the wizard on the Libre 3 screen: the first reads the sensor, the user
     * agrees, the second writes to it. The emulator's button stands for the phone held to the sensor.
     */
    private fun scan(scenario: CgmScenario) =
        scenario.withViewModel(Libre3ViewModel::class.java) { screen ->
            scenario.onMain { screen.scanSensor() }
            scenario.onMain { screen.scanEmulated(putOnNew = false) }
            scenario.awaitTrue("the sensor is read", SCAN_TIMEOUT) { screen.wizard.value?.step == Libre3WizardStep.CONFIRM }
            scenario.onMain { screen.wizardNext() }
            scenario.onMain { screen.scanEmulated(putOnNew = false) }
            scenario.awaitTrue("the sensor is stored", SCAN_TIMEOUT) { screen.wizard.value?.step == Libre3WizardStep.DONE }
            scenario.onMain { screen.closeWizard() }
        }

    companion object {

        fun emulator(): Libre3Emulator =
            checkNotNull((testGraphs.rootGraph as Libre3Accessors).libre3EmulatorHost.emulator) { "The Libre 3 emulator is not active" }

        const val SCAN_TIMEOUT = 30_000L
        const val PAIRING_TIMEOUT = 60_000L
    }
}
