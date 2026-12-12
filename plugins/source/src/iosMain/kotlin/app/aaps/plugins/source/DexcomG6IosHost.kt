package app.aaps.plugins.source

import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.G6CommLog
import app.aaps.plugins.dexcomg6.G6IosPlatform
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.time.Clock

/**
 * iPhone host.
 *
 * [gate] holds the lambda that builds [G6IosPlatform]. Nothing in this constructor calls it.
 * `CBCentralManager` is created when the plugin starts and the transmitter id is set, not while
 * the iOS app graph is built.
 */
@ContributesBinding(AppScope::class, binding = binding<DexcomG6Host>())
@SingleIn(AppScope::class)
@Inject
class DexcomG6IosHost(
    private val dateUtil: () -> DateUtil,
) : DexcomG6Host {

    private var listenOnly: () -> Boolean = { false }

    private val gate = DexcomG6PlatformGate { G6IosPlatform().driver(listenOnly = { listenOnly() }) }

    override val platformOpened: Boolean get() = gate.opened

    override fun openDriver(listenOnly: () -> Boolean): G6CgmDriver {
        this.listenOnly = listenOnly
        return gate.open()
    }

    override suspend fun driverLog(): DexcomG6DriverLog {
        val lines = G6CommLog.shared.lines(Clock.System.now().toEpochMilliseconds()).map { line ->
            "${dateUtil().timeStringWithSeconds(line.atMs)} ${line.level} ${line.text}"
        }
        return DexcomG6DriverLog(lines = lines, note = SourceStrings.dexcom_g6_log_note_memory)
    }

    /** The lines can be selected and copied. There is no share sheet from this screen. */
    override val logSharer: ((String) -> Unit)? = null
}
