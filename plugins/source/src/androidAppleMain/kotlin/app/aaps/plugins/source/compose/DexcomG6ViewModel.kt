package app.aaps.plugins.source.compose

import androidx.lifecycle.ViewModel
import app.aaps.plugins.source.DexcomG6Host
import app.aaps.plugins.source.DexcomG6Plugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey

/** The plugin and the host, for the shared G6 screens. The screen only reads them. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class DexcomG6ViewModel(
    val plugin: DexcomG6Plugin,
    val host: DexcomG6Host,
) : ViewModel()
