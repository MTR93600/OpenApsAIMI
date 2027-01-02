package app.aaps.plugins.source.libre3.di

import androidx.lifecycle.ViewModel
import app.aaps.core.interfaces.alerts.AlertKindCatalogue
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.ExternalOptionCatalogue
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.pump.ble.BleCentral
import app.aaps.core.interfaces.pump.emulator.PumpEmulators
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.libre3.Libre3Log
import app.aaps.plugins.source.libre3.Libre3LogMarkers
import app.aaps.plugins.source.libre3.Libre3Options
import app.aaps.plugins.source.libre3.Libre3SourcePlugin
import app.aaps.plugins.source.libre3.alerts.Libre3AlertCatalogue
import app.aaps.plugins.source.libre3.ble.Libre3LinkTimer
import app.aaps.plugins.source.libre3.ble.Libre3SensorLink
import app.aaps.plugins.source.libre3.compose.Libre3LogViewModel
import app.aaps.plugins.source.libre3.compose.Libre3ViewModel
import app.aaps.plugins.source.libre3.emulator.Libre3Emulator
import app.aaps.plugins.source.libre3.identity.Libre3LegacyStore
import app.aaps.plugins.source.libre3.identity.Libre3PreferenceSensorPrefs
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.identity.Libre3Stores
import app.aaps.plugins.source.libre3.keys.Libre3RuntimeKey
import app.aaps.plugins.source.libre3.ports.Libre3EmulatorFile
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
 * The emulated Libre 3, when the `emulate_libre3` option file is there; null for a real sensor. It lives in
 * [PumpEmulators]: a driver reload in a test finds the same sensor.
 */
class Libre3EmulatorHost(val emulator: Libre3Emulator?)

/**
 * What makes the Libre 3 appear in the app: the BG source plugin, its alert kinds, its view models, and the parts of the
 * driver. These are the ones of a real sensor, or the emulator when the `emulate_libre3` option file is there
 * (`_docs/CGM_DRIVER_ACCEPTANCE.md`, E).
 *
 * It is not contributed by itself. A platform that can read the sensor includes it and gives [Libre3LegacyStore],
 * [Libre3EmulatorFile], `Libre3AppLog`, `Libre3Phone` and [Libre3LinkTimer]. Only Android does
 * (`Libre3AndroidRegistration`): iOS has no NFC port yet, and the other platforms have no Libre 3 at all rather than one
 * that cannot work.
 */
@BindingContainer
object Libre3Registration {

    @Provides
    @IntoSet
    fun options(): ExternalOptionCatalogue = ExternalOptionCatalogue { Libre3Options.entries }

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

    @Provides
    @SingleIn(AppScope::class)
    fun emulatorHost(config: Config, file: Libre3EmulatorFile, emulators: PumpEmulators, preferences: Preferences): Libre3EmulatorHost {
        if (!config.isEnabled(Libre3Options.EMULATE_LIBRE3)) return Libre3EmulatorHost(null)
        val emulator = emulators.getOrCreate(Libre3Emulator.KEY) {
            Libre3Emulator(file).also { emulator ->
                // A new emulated sensor starts with empty stores. A saved one keeps them, so the driver still knows it.
                if (!emulator.restored) {
                    preferences.remove(Libre3RuntimeKey.EmulatedSensorState)
                    preferences.remove(Libre3RuntimeKey.EmulatedStagingState)
                }
            }
        }
        Libre3Log.i("${Libre3LogMarkers.SESSION}: Libre 3 emulator active - no NFC, no real Bluetooth, no real first pairing")
        return Libre3EmulatorHost(emulator)
    }

    /**
     * The two sensors, each in a registered preference that goes into the settings export, so an import on another phone
     * reconnects without an NFC scan. The stores of the earlier version of the driver are imported once. The receiver id
     * of this phone is only in the store of the sensor in use. The emulated sensors have preferences of their own, with
     * nothing to import.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun stores(legacy: Libre3LegacyStore, preferences: Preferences, host: Libre3EmulatorHost): Libre3Stores {
        val emulated = host.emulator != null
        val from = if (emulated) NO_LEGACY else legacy
        val production = Libre3PreferenceSensorPrefs(
            from, preferences, if (emulated) Libre3RuntimeKey.EmulatedSensorState else Libre3RuntimeKey.SensorState, Libre3SensorStore.prefsFileName()
        )
        val staging = Libre3PreferenceSensorPrefs(
            from, preferences, if (emulated) Libre3RuntimeKey.EmulatedStagingState else Libre3RuntimeKey.StagingState, Libre3SensorStore.prefsFileName(STAGING)
        )
        return Libre3Stores(
            production = Libre3SensorStore(production),
            staging = Libre3SensorStore(staging, identityPrefs = production, prefsName = Libre3SensorStore.prefsFileName(STAGING))
        )
    }

    /** The name of the pre-soak slot in the file of the earlier version of the driver. */
    private const val STAGING = "staging"

    /** The emulated sensors have no store of an earlier version. */
    private val NO_LEGACY = object : Libre3LegacyStore {
        override fun read(fileName: String): Map<String, Any?> = emptyMap()
        override fun delete(fileName: String) {}
    }

    /**
     * Over the Bluetooth of the phone, with the first pairing scheme of the sensor, or over the Bluetooth of the emulator,
     * with its own first pairing. Each link gets a timer of its own.
     */
    @Provides
    fun linkFactory(host: Libre3EmulatorHost, phone: BleCentral, timer: () -> Libre3LinkTimer): Libre3LinkFactory {
        val emulator = host.emulator
        return if (emulator == null) Libre3LinkFactory { store, listener -> Libre3SensorLink(phone, store, Libre3PairingBlocks.factory(), listener, timer()) }
        else Libre3LinkFactory { store, listener ->
            Libre3SensorLink(emulator.central, store, emulator.pairingBlocks, listener, timer(), firstPair = emulator.firstPair)
        }
    }
}
