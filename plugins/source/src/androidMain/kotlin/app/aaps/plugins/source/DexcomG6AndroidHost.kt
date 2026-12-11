package app.aaps.plugins.source

import android.content.Context
import android.content.Intent
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.plugins.dexcomg6.G6AndroidPlatform
import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.source.logs.DriverLogFilter
import app.aaps.plugins.source.logs.DriverLogReader
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.withContext

/**
 * Android host. The platform object, and the Bluetooth scanner inside it, are built on the first
 * [openDriver] call. That is the plugin start, not the creation of this host.
 */
@ContributesBinding(AppScope::class, binding = binding<DexcomG6Host>())
@SingleIn(AppScope::class)
@Inject
class DexcomG6AndroidHost(
    private val context: Context,
    private val loggerUtils: () -> LoggerUtils,
) : DexcomG6Host {

    private val gate = DexcomG6PlatformGate {
        G6AndroidPlatform(context.applicationContext).driver()
    }

    override val platformOpened: Boolean get() = gate.opened

    override fun openDriver(): G6CgmDriver = gate.open()

    override suspend fun driverLog(): DexcomG6DriverLog {
        val lines = withContext(aapsIoDispatcher) {
            DriverLogReader.read(loggerUtils().logDirectory, DriverLogFilter.DEXCOM_G6)
        }
        return DexcomG6DriverLog(lines = lines, note = SourceStrings.dexcom_g6_log_note_file)
    }

    override val logSharer: ((String) -> Unit) = { text ->
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.cgm_driver_log_share))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
