package app.aaps.ui.compose.snapshot

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import app.aaps.core.interfaces.InterfacesStringsValues
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.InitProgress
import app.aaps.core.interfaces.resources.TextRefValueRegistry
import app.aaps.core.keys.KeysStringsValues
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.AppPlatform
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStringsValues
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.glass.AapsAmbientBackground
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.ui.UiStringsValues
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Shared parts of the snapshot tests: the four looks, the drawing into a PNG and the fakes.
 *
 * Only for looking: nothing here checks anything.
 */
internal object SnapshotSupport {

    const val SNAPSHOT_DIR = "AAPS_SNAPSHOT_DIR"
    const val WIDTH_DP = 390
    const val HEIGHT_DP = 844
    const val DENSITY = 2
    const val FRAME_NANOS = 2_000_000_000L

    /** The style and the dark mode setting of one look. */
    enum class Look(val style: String, val dark: String) {
        GLASS_LIGHT("glass", "light"),
        GLASS_DARK("glass", "dark"),
        CLASSIC("classic", "light"),
        CLASSIC_DARK("classic", "dark"),
    }

    /** The folder named by `AAPS_SNAPSHOT_DIR`, or null: then a test writes nothing. */
    fun outDir(): File? = (System.getProperty(SNAPSHOT_DIR) ?: System.getenv(SNAPSHOT_DIR))
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it) }

    /** What the app does at start, so the named strings show their English text. */
    fun registerStrings() {
        TextRefValueRegistry.register("coreUi") { name, locale -> CoreUiStringsValues.textOf(name, locale) }
        TextRefValueRegistry.register("ui") { name, locale -> UiStringsValues.textOf(name, locale) }
        TextRefValueRegistry.register("keys") { name, locale -> KeysStringsValues.textOf(name, locale) }
        TextRefValueRegistry.register("interfaces") { name, locale -> InterfacesStringsValues.textOf(name, locale) }
    }

    /** Draws every screen in every look, into `<name>-<look>.png` in [dir]. */
    fun renderAll(dir: File, screens: List<Pair<String, @Composable () -> Unit>>, heightDp: Int = HEIGHT_DP) {
        dir.mkdirs()
        for (look in Look.entries) {
            for ((name, screen) in screens) {
                render(File(dir, "${name}-${look.name.lowercase().replace('_', '-')}.png"), look, heightDp, screen)
            }
        }
    }

    private fun render(file: File, look: Look, heightDp: Int, screen: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = WIDTH_DP * DENSITY, height = heightDp * DENSITY, density = Density(DENSITY.toFloat())) {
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

    /**
     * A fake of the interface [type]. A method named in [answers] gives that answer (a function of the
     * call arguments), every other method the empty value of its return type.
     */
    fun <T> fake(type: Class<T>, answers: Map<String, (Array<out Any?>) -> Any?> = emptyMap()): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            val arguments: Array<out Any?> = args ?: emptyArray()
            when {
                method.name == "toString"     -> "Snapshot${type.simpleName}"
                method.name == "hashCode"     -> System.identityHashCode(proxy)
                method.name == "equals"       -> proxy === arguments.firstOrNull()
                method.name in answers        -> answers.getValue(method.name)(arguments)
                else                          -> emptyValue(method)
            }
        })

    private fun emptyValue(method: Method): Any? = when (method.returnType) {
        java.lang.Boolean.TYPE -> false
        Integer.TYPE           -> 0
        java.lang.Long.TYPE    -> 0L
        java.lang.Double.TYPE  -> 0.0
        java.lang.Float.TYPE   -> 0f
        String::class.java     -> ""
        else                   -> if (List::class.java.isAssignableFrom(method.returnType)) emptyList<Any>() else null
    }

    /** A [Preferences] that answers the default of every key, except the style and the dark mode. */
    fun fakePreferences(style: String, dark: String): Preferences =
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
    fun fakeConfig(): Config =
        Proxy.newProxyInstance(Config::class.java.classLoader, arrayOf(Config::class.java)) { proxy, method, _ ->
            when (method.name) {
                "toString"            -> "SnapshotConfig"
                "hashCode"            -> System.identityHashCode(proxy)
                "equals"              -> false
                "getAPS"              -> true
                "getPUMPDRIVERS"      -> true
                "getPlatform"         -> AppPlatform.Android
                "getAppName"          -> TextRef.Literal("AAPS")
                "getInitProgressFlow" -> MutableStateFlow(InitProgress(done = true))
                "getInitSnackbarFlow" -> MutableSharedFlow<String>()
                else                  -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE           -> 0
                    String::class.java     -> ""
                    else                   -> null
                }
            }
        } as Config
}
