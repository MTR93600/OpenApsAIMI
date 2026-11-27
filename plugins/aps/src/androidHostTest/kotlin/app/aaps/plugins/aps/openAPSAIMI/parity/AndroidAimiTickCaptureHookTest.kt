package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorageHelper
import app.aaps.plugins.aps.openAPSAIMI.utils.AndroidAimiStorage
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Files

/**
 * The recorder switch must follow the expert preference, in both directions, at every tick.
 * Before this, nothing wrote the switch and the recorder never ran.
 */
class AndroidAimiTickCaptureHookTest {

    private val preferences = mock<Preferences>()
    private val hook = AndroidAimiTickCaptureHook(preferences)
    private var savedMaxTicks = 0

    @BeforeEach
    fun setUp() {
        savedMaxTicks = AimiParityCaptureHook.maxTicks
        // Zero ticks allowed: a tick that reaches the recorder returns before it builds anything.
        AimiParityCaptureHook.maxTicks = 0
        AimiParityCaptureHook.enabled = false
    }

    @AfterEach
    fun tearDown() {
        AimiParityCaptureHook.enabled = false
        AimiParityCaptureHook.maxTicks = savedMaxTicks
    }

    private fun tick() = hook.maybeCapture(
        storage = mock<AimiStorage>(),
        glucoseStatusAimi = mock<GlucoseStatusAIMI>(),
        currentTemp = mock<CurrentTemp>(),
        iobArray = emptyArray(),
        profile = mock<OapsProfileAimi>(),
        autosensResult = mock<AutosensResult>(),
        mealData = mock<MealData>(),
        microBolusAllowed = true,
        currentTime = 0L,
        flatBGsDetected = false,
        dynIsfMode = false,
        pkpdIobDataArray = null,
        effectiveDiaHours = null,
        effectivePeakMinutes = null,
        rt = mock<RT>(),
    )

    @Test
    fun `preference off keeps the recorder off after a tick`() {
        whenever(preferences.get(BooleanKey.AimiParityCaptureEnable)).thenReturn(false)
        tick()
        assertFalse(AimiParityCaptureHook.enabled)
    }

    @Test
    fun `turning the preference on makes the recorder switch true at the next tick`() {
        whenever(preferences.get(BooleanKey.AimiParityCaptureEnable)).thenReturn(true)
        assertFalse(AimiParityCaptureHook.enabled)
        tick()
        assertTrue(AimiParityCaptureHook.enabled)
    }

    @Test
    fun `turning the preference off again switches the recorder off while the app runs`() {
        whenever(preferences.get(BooleanKey.AimiParityCaptureEnable)).thenReturn(true)
        tick()
        assertTrue(AimiParityCaptureHook.enabled)

        whenever(preferences.get(BooleanKey.AimiParityCaptureEnable)).thenReturn(false)
        tick()
        assertFalse(AimiParityCaptureHook.enabled)
    }

    /** A storage on a new empty folder, built like in `RecursiveBeliefExportReaderTest`. */
    private fun storageIn(directory: File): AimiStorage {
        val helper = mock<AimiStorageHelper>()
        whenever(helper.getAimiFile(any(), any())).thenAnswer { invocation ->
            File(File(directory, invocation.getArgument<String>(0)), invocation.getArgument<String>(1))
        }
        return AndroidAimiStorage(helper)
    }

    private fun replayCapture(tickIndex: Int): AimiReplayCapture {
        val noPreferences = AimiPreferenceDump(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet())
        val result = RT(runningDynamicIsf = false)
        return AimiReplayCapture(
            sessionId = "0123456789abcdef",
            tickIndex = tickIndex,
            ticksSinceEngineCreated = tickIndex,
            zoneId = "Europe/Paris",
            arguments = AimiParityCaptureBuilder.buildCapture(
                generation = tickIndex.toLong(),
                glucoseStatusAimi = GlucoseStatusAIMI(glucose = 140.0, delta = 2.0),
                currentTemp = CurrentTemp(duration = 30, rate = 0.5, minutesrunning = null),
                iobArray = arrayOf(IobTotal(time = 1_000L)),
                profile = zeroedAimiProfile(),
                autosensResult = AutosensResult(),
                mealData = MealData(),
                microBolusAllowed = true,
                currentTime = 1_000L,
                flatBGsDetected = false,
                dynIsfMode = false,
                pkpdIobDataArray = null,
                effectiveDiaHours = 5.0,
                effectivePeakMinutes = 60.0,
                rt = result,
                tickIndex = tickIndex,
            ),
            preferencesBefore = noPreferences,
            preferencesAfter = noPreferences,
            clockReads = listOf(1_000L, 1_001L),
            reads = emptyList(),
            effects = emptyList(),
            result = result,
        )
    }

    /**
     * The file is written on a background thread, so the test waits until the whole text is
     * there, at most five seconds.
     */
    private fun waitForText(file: File, expected: String): Boolean {
        repeat(250) {
            if (file.exists() && file.readText() == expected) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test
    fun `a version 2 capture is written to the replay folder of its session`() {
        AimiParityCaptureHook.maxTicks = 100
        val directory = Files.createTempDirectory("aimi-replay").toFile()
        val capture = replayCapture(tickIndex = 7)

        hook.writeReplayCapture(storageIn(directory), capture)

        val file = File(directory, "replay/0123456789abcdef/tick-000007.json")
        assertTrue(waitForText(file, capture.encodeToString()))
        assertEquals(7, AimiReplayCapture.decodeFromString(file.readText()).tickIndex)
        // Version 1 has its own folder and is not touched.
        assertFalse(File(directory, AimiParityCaptureBuilder.DIRECTORY).exists())
        directory.deleteRecursively()
    }

    @Test
    fun `a version 2 capture at the tick limit is not written`() {
        AimiParityCaptureHook.maxTicks = 3
        val directory = Files.createTempDirectory("aimi-replay").toFile()
        val storage = storageIn(directory)

        val underLimit = replayCapture(tickIndex = 2)
        hook.writeReplayCapture(storage, replayCapture(tickIndex = 3))
        hook.writeReplayCapture(storage, underLimit)

        // The writer keeps the order, so when tick 2 is there the turn of tick 3 has passed.
        assertTrue(waitForText(File(directory, "replay/0123456789abcdef/tick-000002.json"), underLimit.encodeToString()))
        assertFalse(File(directory, "replay/0123456789abcdef/tick-000003.json").exists())
        directory.deleteRecursively()
    }
}
