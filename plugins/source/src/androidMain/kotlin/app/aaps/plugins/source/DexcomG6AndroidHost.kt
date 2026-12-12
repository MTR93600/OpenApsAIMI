package app.aaps.plugins.source

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.plugins.dexcomg6.G6AndroidPlatform
import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.radio.G6CpuHold
import app.aaps.plugins.dexcomg6.radio.G6Power
import app.aaps.plugins.dexcomoneplus.scan.OnePlusScanBudget
import app.aaps.plugins.dexcomoneplus.session.OnePlusAndroidCpuLease
import app.aaps.plugins.dexcomoneplus.session.OnePlusAndroidWakeAlarm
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
 *
 * What keeps the G6 alive with the screen off, the same pieces the Dexcom ONE+ needed in the field:
 * - a `connectedDevice` foreground service while the radio runs ([setSessionServiceWanted]);
 * - an exact alarm at the end of every wait, and a partial wake lock during one connection only
 *   ([G6Power], built on the ONE+ `OnePlusAndroidWakeAlarm` and `OnePlusAndroidCpuLease`, with
 *   their own "G6" slot so they never cancel the ONE+ alarm);
 * - the scan start budget shared with the ONE+ driver ([OnePlusScanBudget]), so the two drivers
 *   together stay under the five scans in thirty seconds that Android allows.
 */
@ContributesBinding(AppScope::class, binding = binding<DexcomG6Host>())
@SingleIn(AppScope::class)
@Inject
class DexcomG6AndroidHost(
    private val context: Context,
    private val loggerUtils: () -> LoggerUtils,
) : DexcomG6Host {

    private var listenOnly: () -> Boolean = { false }

    private val gate = DexcomG6PlatformGate {
        val app = context.applicationContext
        G6AndroidPlatform(
            context = app,
            power = G6AndroidPower(app),
            reserveScanStart = { OnePlusScanBudget.reserve(SystemClock.elapsedRealtime()) },
        ).driver(listenOnly = { listenOnly() })
    }

    override val platformOpened: Boolean get() = gate.opened

    override fun openDriver(listenOnly: () -> Boolean): G6CgmDriver {
        this.listenOnly = listenOnly
        return gate.open()
    }

    override fun setSessionServiceWanted(wanted: Boolean) {
        val app = context.applicationContext
        if (wanted) DexcomG6SessionService.start(app) else DexcomG6SessionService.stop(app)
    }

    override fun bluetoothPermissionMissing(): Boolean {
        val app = context.applicationContext
        return OnePlusBlePermissionHelper.requiredPermissions().any { permission ->
            ContextCompat.checkSelfPermission(app, permission) != PackageManager.PERMISSION_GRANTED
        }
    }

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

/** [G6Power] on the ONE+ Android alarm and wake lock, in their own "G6" slot. */
private class G6AndroidPower(context: Context) : G6Power {

    private val alarm = OnePlusAndroidWakeAlarm(context, SLOT)
    private val lease = OnePlusAndroidCpuLease(context, SLOT)

    override fun wakeAt(epochMs: Long): Boolean = alarm.wakeAt(epochMs)

    override fun cancelWake() = alarm.cancel()

    override fun holdCpu(maxMs: Long): G6CpuHold? {
        val hold = lease.hold(maxMs) ?: return null
        return G6CpuHold { hold.release() }
    }

    private companion object {
        const val SLOT = "G6"
    }
}
