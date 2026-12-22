package app.aaps.plugins.source.compose

import androidx.lifecycle.ViewModel
import app.aaps.plugins.source.DexcomG6Host
import app.aaps.plugins.source.DexcomG6Plugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey

/**
 * The plugin and the host, for the shared G6 screens.
 *
 * The screen reads the state from [plugin] and asks it to start or stop a session. It writes
 * nothing else: the plugin checks every refusal again before it touches the queue, and a
 * calibration goes through the shared calibration dialogue in `:ui`, not through this screen.
 */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class DexcomG6ViewModel(
    val plugin: DexcomG6Plugin,
    val host: DexcomG6Host,
) : ViewModel()
