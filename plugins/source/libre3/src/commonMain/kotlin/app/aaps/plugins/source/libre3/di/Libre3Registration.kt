package app.aaps.plugins.source.libre3.di

import androidx.lifecycle.ViewModel
import app.aaps.core.interfaces.alerts.AlertKindCatalogue
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.pump.ble.BleCentral
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.libre3.Libre3SourcePlugin
import app.aaps.plugins.source.libre3.alerts.Libre3AlertCatalogue
import app.aaps.plugins.source.libre3.ble.Libre3LinkTimer
import app.aaps.plugins.source.libre3.ble.Libre3SensorLink
import app.aaps.plugins.source.libre3.compose.Libre3LogViewModel
import app.aaps.plugins.source.libre3.compose.Libre3ViewModel
import app.aaps.plugins.source.libre3.identity.Libre3LegacyStore
import app.aaps.plugins.source.libre3.identity.Libre3PreferenceSensorPrefs
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.identity.Libre3Stores
import app.aaps.plugins.source.libre3.keys.Libre3RuntimeKey
import app.aaps.plugins.source.libre3.ports.Libre3LinkFactory
import app.aaps.plugins.source.libre3.session.Libre3PairingBlocks
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.IntKey as MetroIntKey
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metrox.viewmodel.ViewModelKey

/**
 * What makes the Libre 3 appear in the app: the BG source plugin, its alert kinds, its view models, and the parts of the
 * driver.
 *
 * It is not contributed by itself. A platform that can read the sensor includes it and gives [Libre3LegacyStore],
 * `Libre3AppLog`, `Libre3Phone` and [Libre3LinkTimer]. Only Android does (`Libre3AndroidRegistration`): iOS has no NFC
 * port yet, and the other platforms have no Libre 3 at all rather than one that cannot work.
 */
@BindingContainer
object Libre3Registration {

    @Provides
    @IntoMap
    @MetroIntKey(447)
    fun plugin(plugin: Libre3SourcePlugin): PluginBase = plugin

    /** Its kinds of alert, for the alert settings (`_docs/ALARMS.md`, section 6). */
    @Provides
    @IntoSet
    fun alertKinds(catalogue: Libre3AlertCatalogue): AlertKindCatalogue = catalogue

    @Provides
    @IntoMap
    @ViewModelKey(Libre3ViewModel::class)
    fun viewModel(viewModel: Libre3ViewModel): ViewModel = viewModel

    @Provides
    @IntoMap
    @ViewModelKey(Libre3LogViewModel::class)
    fun logViewModel(viewModel: Libre3LogViewModel): ViewModel = viewModel

    /**
     * The two sensors, each in a registered preference that goes into the settings export, so an import on another phone
     * reconnects without an NFC scan. The stores of the earlier version of the driver are imported once. The receiver id
     * of this phone is only in the store of the sensor in use.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun stores(legacy: Libre3LegacyStore, preferences: Preferences): Libre3Stores {
        val production = Libre3PreferenceSensorPrefs(legacy, preferences, Libre3RuntimeKey.SensorState, Libre3SensorStore.prefsFileName())
        val staging = Libre3PreferenceSensorPrefs(legacy, preferences, Libre3RuntimeKey.StagingState, Libre3SensorStore.prefsFileName(STAGING))
        return Libre3Stores(
            production = Libre3SensorStore(production),
            staging = Libre3SensorStore(staging, identityPrefs = production, prefsName = Libre3SensorStore.prefsFileName(STAGING))
        )
    }

    /** The name of the pre-soak slot in the file of the earlier version of the driver. */
    private const val STAGING = "staging"

    /** Over the Bluetooth of the phone. Each link gets a timer of its own. */
    @Provides
    fun linkFactory(central: BleCentral, timer: () -> Libre3LinkTimer): Libre3LinkFactory =
        Libre3LinkFactory { store, listener -> Libre3SensorLink(central, store, Libre3PairingBlocks.factory(), listener, timer()) }
}
