package app.aaps.ui.compose.snapshot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.InitProgress
import app.aaps.core.interfaces.resources.TextRefValueRegistry
import app.aaps.core.keys.KeysStringsValues
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.AppPlatform
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStringsValues
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsFab
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.SliderWithButtons
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.glass.AapsAmbientBackground
import app.aaps.core.ui.compose.preference.AdaptivePreferenceList
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import app.aaps.core.ui.compose.preference.ListPreference
import app.aaps.core.ui.compose.preference.Preference
import app.aaps.core.ui.compose.preference.PreferenceCategory
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.core.ui.compose.preference.SwitchPreference
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.StatusBanner
import app.aaps.core.ui.compose.pump.StepProgressIndicator
import app.aaps.core.ui.compose.pump.WizardButton
import app.aaps.core.ui.compose.pump.WizardStepLayout
import app.aaps.ui.UiStringsValues
import app.aaps.ui.compose.main.MainNavigationBar
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.Test

/**
 * Draws the shared components into PNG files, so a person can look at the Glass style and at Classic.
 *
 * It does nothing unless the system property or the environment variable `AAPS_SNAPSHOT_DIR` names a
 * folder, so a normal test run (and CI) writes no file. Each screen is drawn at phone size, 390 x 844
 * dp at density 2, in three looks: glass light, glass dark and classic light.
 *
 * Only for looking: it checks nothing. The behaviour of the components is tested elsewhere.
 */
class GlassSnapshotTest {

    private val outDir: File? = (System.getProperty(SNAPSHOT_DIR) ?: System.getenv(SNAPSHOT_DIR))
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it) }

    private enum class Look(val style: String, val dark: String) {
        GLASS_LIGHT("glass", "light"),
        GLASS_DARK("glass", "dark"),
        CLASSIC("classic", "light"),
        CLASSIC_DARK("classic", "dark"),
    }

    @Test
    fun drawSnapshots() {
        val dir = outDir ?: return
        dir.mkdirs()
        TextRefValueRegistry.register("coreUi") { name, locale -> CoreUiStringsValues.textOf(name, locale) }
        TextRefValueRegistry.register("ui") { name, locale -> UiStringsValues.textOf(name, locale) }
        TextRefValueRegistry.register("keys") { name, locale -> KeysStringsValues.textOf(name, locale) }
        val screens: List<Pair<String, @Composable () -> Unit>> = listOf(
            "preferences" to { PreferencesScreen() },
            "preferences-adaptive" to { AdaptivePreferencesScreen() },
            "cards" to { CardListScreen(withDialog = false) },
            "dialog" to { CardListScreen(withDialog = true) },
            "navbar" to { NavBarScreen() },
            "pump" to { PumpScreen() },
            "wizard" to { WizardScreen() },
        )
        for (look in Look.entries) {
            for ((name, screen) in screens) {
                render(File(dir, "${name}-${look.name.lowercase().replace('_', '-')}.png"), look, screen)
            }
        }
    }

    private fun render(file: File, look: Look, screen: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = WIDTH_DP * DENSITY, height = HEIGHT_DP * DENSITY, density = Density(DENSITY.toFloat())) {
            CompositionLocalProvider(
                LocalPreferences provides fakePreferences(look.style, look.dark),
                LocalConfig provides fakeConfig(),
            ) {
                AapsTheme {
                    AapsAmbientBackground(modifier = Modifier.fillMaxSize()) {
                        ProvidePreferenceTheme { screen() }
                    }
                }
            }
        }
        try {
            // A second frame later, so enter animations and the first layout pass have settled.
            scene.render(0L)
            val image = scene.render(FRAME_NANOS)
            val png = image.encodeToData(EncodedImageFormat.PNG) ?: error("PNG encoding failed for $file")
            file.writeBytes(png.bytes)
        } finally {
            scene.close()
        }
    }

    @Composable
    private fun BackButton() {
        IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
    }

    @Composable
    private fun Screen(title: String, bottomBar: @Composable () -> Unit = {}, fab: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
        Scaffold(
            topBar = {
                AapsTopAppBar(
                    title = { Text(title) },
                    navigationIcon = { BackButton() },
                    actions = { IconButton(onClick = {}) { Icon(Icons.Filled.MoreVert, contentDescription = "More") } }
                )
            },
            bottomBar = bottomBar,
            floatingActionButton = fab,
            containerColor = MaterialTheme.colorScheme.background,
            content = content
        )
    }

    @Composable
    private fun PreferencesScreen() {
        Screen("Settings") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PreferenceCategory(title = { Text("Loop") })
                CollapsibleCardSectionContent(title = TextRef.Literal("Loop"), expanded = true, onToggle = {}, icon = Icons.Filled.Autorenew) {
                    Preference(
                        title = { Text("OpenAPS AIMI") },
                        summary = { Text("Active algorithm") },
                        icon = { Icon(Icons.Filled.Insights, contentDescription = null) },
                        onClick = {}
                    )
                    SwitchPreference(value = true, onValueChange = {}, title = { Text("Closed loop") }, summary = { Text("Automatic SMB and basal") })
                    Preference(title = { Text("Max IOB") }, summary = { Text("8.0 U") }, onClick = {})
                }
                PreferenceCategory(title = { Text("AIMI") })
                CollapsibleCardSectionContent(title = TextRef.Literal("AIMI"), expanded = true, onToggle = {}, icon = Icons.Filled.Tune) {
                    Preference(title = { Text("SMB aggressiveness") }, summary = { Text("70 %") })
                    SliderWithButtons(value = 70.0, onValueChange = {}, valueRange = 0.0..100.0, step = 5.0, formatAsInt = true, dialogLabel = "SMB aggressiveness")
                    ListPreference(
                        value = "Glass",
                        onValueChange = {},
                        values = listOf("Classic", "Glass"),
                        title = { Text("Style") },
                        summary = { Text("Glass") },
                        valueToText = { AnnotatedString(it) }
                    )
                    SwitchPreference(value = false, onValueChange = {}, title = { Text("Woman cycle") }, summary = { Text("Luteal phase, day 21") })
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    /** The rows the app really draws: keys through AdaptivePreferenceList, which adds the glass row lines. */
    @Composable
    private fun AdaptivePreferencesScreen() {
        Screen("Settings") { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CollapsibleCardSectionContent(title = TextRef.Literal("OpenAPS SMB"), expanded = true, onToggle = {}, icon = Icons.Filled.Autorenew) {
                    AdaptivePreferenceList(
                        items = listOf(BooleanKey.ApsUseSmb, BooleanKey.ApsUseUam, DoubleKey.ApsSmbMaxIob, DoubleKey.ApsMaxBasal, BooleanKey.ApsUseAutosens)
                    )
                }
                CollapsibleCardSectionContent(title = TextRef.Literal("Appearance"), expanded = true, onToggle = {}, icon = Icons.Filled.Tune) {
                    AdaptivePreferenceList(items = listOf(StringKey.GeneralDarkMode, StringKey.GeneralUiStyle, BooleanKey.OverviewKeepScreenOn))
                }
            }
        }
    }

    @Composable
    private fun CardListScreen(withDialog: Boolean) {
        Screen("Treatments", fab = { AapsFab(onClick = {}) { Icon(Icons.Filled.Add, contentDescription = "Add") } }) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AapsCard(modifier = Modifier.fillMaxWidth(), onClick = {}) { CardBody("Bolus 0.40 U", "09:42  SMB") }
                AapsCard(modifier = Modifier.fillMaxWidth(), selected = true, onClick = {}) { CardBody("Carbs 18 g", "09:30  selected card") }
                AapsCard(modifier = Modifier.fillMaxWidth()) { CardBody("Temporary basal 1.20 U/h", "18 min left") }
                AapsCard(modifier = Modifier.fillMaxWidth()) { CardBody("Profile switch", "Default 100 %") }
            }
        }
        if (withDialog) {
            OkCancelDialog(
                title = "Confirm bolus",
                message = "Bolus: 2.40 U\nCarbs: 30 g",
                secondMessage = "Check the dose before you confirm.",
                icon = Icons.Filled.Vaccines,
                onConfirm = {},
                onDismiss = {}
            )
        }
    }

    @Composable
    private fun CardBody(title: String, subtitle: String) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun NavBarScreen() {
        Screen(
            "AAPS",
            bottomBar = {
                MainNavigationBar(
                    onManageClick = {},
                    onTreatmentClick = {},
                    automationTotal = 3,
                    permissionsMissing = true,
                )
            },
            fab = { AapsFab(onClick = {}) { Icon(Icons.Filled.Add, contentDescription = "Add") } }
        ) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(6) { index -> AapsCard(modifier = Modifier.fillMaxWidth()) { CardBody("Glucose card ${index + 1}", "Text under the navigation bar must not show through") } }
            }
        }
    }

    @Composable
    private fun PumpScreen() {
        val state = PumpOverviewUiState(
            statusBanner = StatusBanner("Pod active. Last connection 0 min ago", StatusLevel.NORMAL),
            infoRows = listOf(
                PumpInfoRow("Reservoir", "124 U"),
                PumpInfoRow("Base basal rate", "0.70 U/h"),
                PumpInfoRow("Temporary basal", "1.20 U/h, 18 min"),
                PumpInfoRow("Last bolus", "0.40 U, 09:42"),
                PumpInfoRow("Pod expires", "in 3 h", StatusLevel.WARNING),
                PumpInfoRow("Firmware", "6.0.0 / BLE 56.0.5"),
            ),
            primaryActions = listOf(
                ScreenAction(label = "Refresh", icon = Icons.Filled.Refresh, onClick = {}),
                ScreenAction(label = "Test beep", onClick = {}),
            ),
            managementActions = listOf(
                ScreenAction(label = "Pod history", onClick = {}),
                ScreenAction(label = "Deactivate pod", destructive = true, onClick = {}),
            ),
        )
        Screen("Omnipod Dash") { padding -> PumpOverviewScreen(state = state, modifier = Modifier.padding(padding)) }
    }

    @Composable
    private fun WizardScreen() {
        Screen("Activate pod") { padding ->
            Column(Modifier.padding(padding)) {
                StepProgressIndicator(totalSteps = 5, currentStep = 2, modifier = Modifier.fillMaxWidth().padding(16.dp))
                WizardStepLayout(
                    primaryButton = WizardButton(text = "Next", onClick = {}),
                    secondaryButton = WizardButton(text = "Cancel", onClick = {}),
                ) {
                    Text("Fill the pod", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text("Fill the new pod with insulin. Wait for two beeps, then press Next.", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(16.dp))
                    AapsCard {
                        Row(Modifier.padding(16.dp)) { Text("Use at least 80 U of insulin.", color = Color.Unspecified) }
                    }
                }
            }
        }
    }

    /** A [Preferences] that answers the default of every key, except the style and the dark mode. */
    private fun fakePreferences(style: String, dark: String): Preferences =
        Proxy.newProxyInstance(Preferences::class.java.classLoader, arrayOf(Preferences::class.java)) { proxy, method, args ->
            val key = args?.firstOrNull()
            val value: Any? = when {
                key == StringKey.GeneralUiStyle  -> style
                key == StringKey.GeneralDarkMode -> dark
                key == null                      -> null
                else                             -> runCatching { key.javaClass.getMethod("getDefaultValue").invoke(key) }.getOrNull()
            }
            when {
                method.name == "toString"                      -> "SnapshotPreferences"
                method.name == "hashCode"                      -> System.identityHashCode(proxy)
                method.name == "equals"                        -> proxy === key
                method.name == "observe"                       -> MutableStateFlow(value)
                method.returnType == Void.TYPE                 -> null
                method.returnType == java.lang.Boolean.TYPE    -> value as? Boolean ?: false
                method.returnType == Integer.TYPE              -> value as? Int ?: 0
                method.returnType == java.lang.Long.TYPE       -> value as? Long ?: 0L
                method.returnType == java.lang.Double.TYPE     -> value as? Double ?: 0.0
                List::class.java.isAssignableFrom(method.returnType) -> emptyList<Any>()
                else                                           -> value
            }
        } as Preferences

    /** A master [Config] on Android with every option off. */
    private fun fakeConfig(): Config =
        Proxy.newProxyInstance(Config::class.java.classLoader, arrayOf(Config::class.java)) { proxy, method, _ ->
            when (method.name) {
                "toString"          -> "SnapshotConfig"
                "hashCode"          -> System.identityHashCode(proxy)
                "equals"            -> false
                "getAPS"            -> true
                "getPUMPDRIVERS"    -> true
                "getPlatform"       -> AppPlatform.Android
                "getAppName"        -> TextRef.Literal("AAPS")
                "getInitProgressFlow" -> MutableStateFlow(InitProgress(done = true))
                "getInitSnackbarFlow" -> MutableSharedFlow<String>()
                else                -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE           -> 0
                    String::class.java     -> ""
                    else                   -> null
                }
            }
        } as Config

    private companion object {

        const val SNAPSHOT_DIR = "AAPS_SNAPSHOT_DIR"
        const val WIDTH_DP = 390
        const val HEIGHT_DP = 844
        const val DENSITY = 2
        const val FRAME_NANOS = 2_000_000_000L
    }
}
