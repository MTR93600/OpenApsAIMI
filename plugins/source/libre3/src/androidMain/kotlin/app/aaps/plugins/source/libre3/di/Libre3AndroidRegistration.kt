package app.aaps.plugins.source.libre3.di

import android.content.Context
import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.plugins.source.libre3.ble.Libre3LinkTimer
import app.aaps.plugins.source.libre3.ble.Libre3WakeAlarm
import app.aaps.plugins.source.libre3.identity.Libre3LegacyStore
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.platform.AndroidLibre3AppLog
import app.aaps.plugins.source.libre3.platform.AndroidLibre3Phone
import app.aaps.plugins.source.libre3.ports.Libre3AppLog
import app.aaps.plugins.source.libre3.ports.Libre3Phone
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides

/** The Libre 3 on Android, with what it needs of the phone. */
@ContributesTo(AppScope::class)
@BindingContainer(includes = [Libre3Registration::class])
object Libre3AndroidRegistration {

    /** The SharedPreferences file of the earlier version of the driver, read once to import it, then deleted. */
    @Provides
    fun legacyStore(context: Context): Libre3LegacyStore = object : Libre3LegacyStore {
        override fun read(): Map<String, Any?> = context.getSharedPreferences(Libre3SensorStore.prefsFileName(), Context.MODE_PRIVATE).all

        // The file goes, not only its values: false when there was none
        override fun delete() {
            context.deleteSharedPreferences(Libre3SensorStore.prefsFileName())
        }
    }

    @Provides
    fun appLog(loggerUtils: LoggerUtils): Libre3AppLog = AndroidLibre3AppLog { loggerUtils.logDirectory }

    @Provides
    fun phone(context: Context): Libre3Phone = AndroidLibre3Phone(context)

    @Provides
    fun linkTimer(context: Context): Libre3LinkTimer = Libre3WakeAlarm(context.applicationContext)
}
