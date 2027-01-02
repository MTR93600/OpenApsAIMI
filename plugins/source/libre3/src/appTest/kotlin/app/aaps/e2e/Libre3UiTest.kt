package app.aaps.e2e

import android.Manifest
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import app.aaps.ComposeMainActivity
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.StringKey
import app.aaps.di.EmulatedOptions
import app.aaps.di.ResetGraphRule
import app.aaps.di.testGraphs
import app.aaps.plugins.source.libre3.Libre3Options
import app.aaps.plugins.source.libre3.Libre3SourcePlugin
import app.aaps.plugins.source.libre3.di.Libre3Accessors
import app.aaps.plugins.source.libre3.emulator.Libre3Emulator
import app.aaps.plugins.source.libre3.platform.AndroidLibre3EmulatorFile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * An emulated FreeStyle Libre 3 on the plugin's own screen (acceptance U1, U2, U4 to U6): the wizard with its two scans,
 * the status with a value from the sensor, the driver log, the system Back, and forgetting the sensor. Real NFC and
 * Bluetooth are never used, see [Libre3Options.EMULATE_LIBRE3]: the scan steps have buttons in place of NFC. English only.
 *
 * What the driver does with the sensor is in [Libre3ScenarioTest].
 */
@RunWith(AndroidJUnit4::class)
class Libre3UiTest {

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RetryRule()).around(ResetGraphRule())

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val screen get() = ScreenDriver(device)
    private val libre3: PluginBase get() = testGraphs.pluginStore.plugins.first { it is Libre3SourcePlugin }
    private val emulator: Libre3Emulator
        get() = checkNotNull((testGraphs.rootGraph as Libre3Accessors).libre3EmulatorHost.emulator) { "The Libre 3 emulator is not active" }

    @Before
    fun setUp() {
        clearAppSettings(instrumentation.targetContext)
        forgetSavedEmulator()
        EmulatedOptions.enabled = setOf(Libre3Options.EMULATE_LIBRE3)
        listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS).forEach {
            val _ = runCatching { instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, it) }
        }
        device.executeShellCommand("settings put global heads_up_notifications_enabled 0")
        testGraphs.preferences.put(BooleanNonKey.GeneralSetupWizardProcessed, true)
        testGraphs.preferences.put(StringKey.GeneralUnits, "mg/dl")
        testGraphs.preferences.put(BooleanKey.GeneralSimpleMode, false)
        testGraphs.pluginStore.plugins = testGraphs.allPlugins(testGraphs.aapsLogger)
        testGraphs.configBuilder.initialize()
        testGraphs.configBuilder.performPluginSwitch(libre3, true, PluginType.BGSOURCE)
        testGraphs.config.initCompleted()
    }

    @After
    fun tearDown() {
        val _ = runCatching { runBlocking { libre3.setPluginEnabledAwaiting(PluginType.BGSOURCE, false) } }
        EmulatedOptions.enabled = emptySet()
        forgetSavedEmulator()
        clearAppSettings(instrumentation.targetContext)
    }

    /** A sensor that runs already: AAPS takes it over, shows its values, and forgets it again. */
    @Test
    fun aRunningSensorIsTakenOverShownAndForgotten() {
        assertThat(emulator.control.setAgeOfLastReading(0L)).isTrue()
        onThePluginScreen {
            val _ = screen.find("No sensor.")
            scanAndAgree(question = "Connect to the sensor?")
            // From here on the sensor measures this value. No scan follows, so only Bluetooth can bring it.
            assertThat(emulator.control.setGlucose(READING_MGDL)).isTrue()
            screen.clickButton("Finish")
            waitForTheTabs()
            val _ = screen.find("$READING_MGDL mg/dl", READING_TIMEOUT)
            await("$READING_MGDL mg/dl is stored") { lastStoredMgdl() == READING_MGDL.toDouble() }
            val _ = screen.find("Sensor active")

            // The log takes the place of the tabs, and Back returns to them, not to the overview.
            screen.clickButton("Driver log")
            screen.waitForVisibleOrThrow("These are the lines of the Libre 3 driver")
            screen.waitForGoneOrThrow("Readings")
            screen.pressBack()
            waitForTheTabs()

            // The sensor stays when the user thinks again.
            openTheForgetDialog()
            screen.clickButton("Cancel")
            screen.waitForGoneOrThrow("Cancel")
            val _ = screen.find("Sensor active")
            openTheForgetDialog()
            screen.clickButton("OK")
            val _ = screen.find("No sensor.")
        }
    }

    /** A sensor from the box: nothing is changed on it before the user agrees, whichever way the user leaves the wizard. */
    @Test
    fun aNewSensorIsStartedOnlyAfterTheUserAgrees() {
        onThePluginScreen {
            // Nothing is lost on the first step, so Back leaves at once.
            openTheWizard()
            screen.pressBack()
            waitForTheTabs()

            // After the first scan Back asks. Cancel stays on the step, OK leaves.
            scan(question = "Start the sensor?")
            screen.pressBack()
            screen.waitForVisibleOrThrow("Do you want to leave?")
            screen.clickButton("Cancel")
            screen.waitForGoneOrThrow("Cancel")
            screen.waitForExactOrThrow("Start the sensor?")
            screen.pressBack()
            screen.waitForVisibleOrThrow("Do you want to leave?")
            screen.clickButton("OK")
            waitForTheTabs()
            assertThat(emulator.control.state().insertedAtMs).isEqualTo(NOT_STARTED)
            val _ = screen.find("No sensor.")

            scanAndAgree(question = "Start the sensor?")
            assertThat(emulator.control.state().insertedAtMs).isNotEqualTo(NOT_STARTED)
            val _ = screen.find("The sensor was started")
            screen.clickButton("Finish")
            waitForTheTabs()
            val _ = screen.find("Warm-up:")
        }

        // In the closed status row. On a small screen the notification button covers the arrow that opens the row.
        onTheOverview { screen.waitForVisibleOrThrow("Warm-up") }
    }

    /** An error gets what is on the screen, read before the app is closed. */
    private fun onTheOverview(test: () -> Unit) {
        ActivityScenario.launch(ComposeMainActivity::class.java).use {
            try {
                screen.waitForOverview()
                test()
            } catch (t: Throwable) {
                t.addSuppressed(IllegalStateException("On the screen: " + screen.logScreen("E2E_Libre3")))
                throw t
            }
        }
    }

    /** The plugin's screen, opened with the CGM entry of the Manage sheet. */
    private fun onThePluginScreen(test: () -> Unit) = onTheOverview {
        screen.openVia("Manage", expect = "Temp Target")
        screen.openVia("CGM", expect = "Readings", exact = true)
        test()
    }

    private fun waitForTheTabs() = screen.waitForExactOrThrow("Readings", ScreenDriver.COMMAND_TIMEOUT)

    private fun openTheWizard() {
        screen.clickButton("Start new sensor")
        screen.waitForExactOrThrow("Before you scan")
    }

    /** The first scan. It only reads the sensor, and ends with [question]. */
    private fun scan(question: String) {
        openTheWizard()
        screen.clickButton("Next")
        screen.waitForExactOrThrow("Scan the sensor")
        screen.clickButton("Scan sensor")
        screen.waitForExactOrThrow(question, ScreenDriver.COMMAND_TIMEOUT)
        assertThat(emulator.control.state().pairings).isEqualTo(0)
    }

    /** Both scans, with the yes of the user between them. Ends on the last step of the wizard, with the sensor paired. */
    private fun scanAndAgree(question: String) {
        scan(question)
        screen.clickButton("Next")
        screen.waitForExactOrThrow("Scan the sensor again")
        screen.clickButton("Scan sensor")
        screen.waitForExactOrThrow("Sensor connected", ScreenDriver.COMMAND_TIMEOUT)
        // The first pairing runs on the Bluetooth link that the scan started.
        await("the sensor is paired") { emulator.control.state().pairings == 1 }
    }

    private fun openTheForgetDialog() {
        screen.clickButton("Forget this sensor")
        screen.waitForVisibleOrThrow("AAPS will stop reading this sensor")
    }

    private fun lastStoredMgdl(): Double? = runBlocking { testGraphs.persistenceLayer.getLastGlucoseValue() }?.value

    private fun await(what: String, reached: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ScreenDriver.COMMAND_TIMEOUT
        while (!reached()) {
            check(SystemClock.uptimeMillis() < end) { "Timeout waiting for: $what" }
            SystemClock.sleep(POLL_MS)
        }
    }

    /** Each test begins with a sensor from the box, and leaves none for the next test. */
    private fun forgetSavedEmulator() {
        File(instrumentation.targetContext.filesDir, AndroidLibre3EmulatorFile.FILE_NAME).delete()
    }

    private companion object {

        /** The emulated sensor by itself gives 90 to 170, so this one is surely the one the test has set. */
        const val READING_MGDL = 183

        /** The sensor sends a value each minute. Time enough for one that is lost. */
        const val READING_TIMEOUT = 150_000L

        /** What the emulator gives as the start while no phone has the sensor. */
        const val NOT_STARTED = 0L

        const val POLL_MS = 200L
    }
}
