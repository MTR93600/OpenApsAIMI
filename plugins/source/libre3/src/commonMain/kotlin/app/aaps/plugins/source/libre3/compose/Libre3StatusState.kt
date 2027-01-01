package app.aaps.plugins.source.libre3.compose

import app.aaps.core.data.model.GV
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.formatMinutesAsDuration
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.StatusBanner
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity

/** Where the sensor is, for the banner of the status screen. */
enum class Libre3Phase { NO_SENSOR, NEEDS_SCAN, WARMING_UP, ENDED, PROBLEM, ACTIVE }

/** What the status screen shows, at one moment. */
data class Libre3StatusInput(
    val identity: Libre3SensorIdentity?,
    val linkState: Libre3LinkState,
    val sensorState: CgmSensorState,
    /** Why the link waits for a new NFC scan, or null. */
    val stoppedReason: String?,
    /** A fault or an end that the sensor reported. */
    val sensorError: Boolean,
    val lastReading: GV?,
    val bluetoothOff: Boolean,
    val nowMs: Long,
    /** There is a second sensor in its pre-soak. */
    val hasSecondSensor: Boolean = false
)

/** How the plain values are written for a person. */
class Libre3StatusFormat(
    val rh: TextResolver,
    val glucose: (Double) -> String,
    val time: (Long) -> String,
    val dateTime: (Long) -> String
)

/** What the buttons do. */
class Libre3StatusActions(
    /** Opens the wizard for a new sensor. */
    val onStart: () -> Unit,
    /** Opens the wizard for the sensor on the body, that needs a scan to be connected again. */
    val onScan: () -> Unit,
    val onForget: () -> Unit,
    val onOpenLog: () -> Unit,
    /** Opens the wizard for a second sensor, that soaks while this one feeds the loop. */
    val onStartSecond: () -> Unit = {}
)

/** Turns a [Libre3StatusInput] into the shared pump overview, as the other CGM drivers show theirs. Pure: no clock, no driver. */
object Libre3StatusState {

    /** The end row turns orange this long before the end. */
    const val ENDING_SOON_MS = Libre3AlertRules.ENDING_LEAD_MS

    fun phase(input: Libre3StatusInput): Libre3Phase {
        val identity = input.identity ?: return Libre3Phase.NO_SENSOR
        val end = Libre3AlertRules.endOfLifeMs(identity)
        return when {
            input.stoppedReason != null                     -> Libre3Phase.NEEDS_SCAN
            end != null && input.nowMs >= end               -> Libre3Phase.ENDED
            input.sensorState.warmup != null                -> Libre3Phase.WARMING_UP
            input.sensorError || input.sensorState.problemSinceMs != null -> Libre3Phase.PROBLEM
            else                                            -> Libre3Phase.ACTIVE
        }
    }

    fun build(input: Libre3StatusInput, format: Libre3StatusFormat, actions: Libre3StatusActions): PumpOverviewUiState {
        val rh = format.rh
        val phase = phase(input)
        return PumpOverviewUiState(
            statusBanner = banner(input, phase, format),
            infoRows = rows(input, phase, format),
            primaryActions = listOfNotNull(
                ScreenAction(label = rh.gs(Libre3Strings.libre3_scan), onClick = actions.onScan).takeIf { phase == Libre3Phase.NEEDS_SCAN },
                ScreenAction(label = rh.gs(Libre3Strings.libre3_start), onClick = actions.onStart),
                // A second sensor soaks while a working one feeds the loop; with none in use, a new sensor is started instead.
                ScreenAction(label = rh.gs(Libre3Strings.libre3_start_second), onClick = actions.onStartSecond)
                    .takeIf { input.identity != null && !input.hasSecondSensor && phase != Libre3Phase.ENDED }
            ),
            managementActions = listOfNotNull(
                ScreenAction(label = rh.gs(Libre3Strings.libre3_log), onClick = actions.onOpenLog),
                ScreenAction(label = rh.gs(Libre3Strings.libre3_forget_sensor), onClick = actions.onForget).takeIf { input.identity != null }
            )
        )
    }

    private fun banner(input: Libre3StatusInput, phase: Libre3Phase, format: Libre3StatusFormat): StatusBanner {
        val rh = format.rh
        if (input.bluetoothOff && phase != Libre3Phase.NO_SENSOR && phase != Libre3Phase.ENDED)
            return StatusBanner(rh.gs(Libre3Strings.libre3_banner_bluetooth_off), StatusLevel.WARNING)
        return when (phase) {
            Libre3Phase.NO_SENSOR  -> StatusBanner(rh.gs(Libre3Strings.libre3_banner_no_sensor))
            Libre3Phase.NEEDS_SCAN -> StatusBanner(rh.gs(Libre3Strings.libre3_banner_needs_scan), StatusLevel.WARNING)
            Libre3Phase.ENDED      -> StatusBanner(rh.gs(Libre3Strings.libre3_banner_ended), StatusLevel.CRITICAL)
            Libre3Phase.PROBLEM    -> StatusBanner(rh.gs(Libre3Strings.libre3_banner_problem), StatusLevel.WARNING)

            Libre3Phase.WARMING_UP -> {
                val warmup = input.sensorState.warmup
                val left = warmup?.endsAtMs?.let { ((it - input.nowMs).coerceAtLeast(0) + MINUTE_MS - 1) / MINUTE_MS } ?: 0
                val progress = warmup?.let { w ->
                    val total = w.totalMs ?: return@let null
                    val end = w.endsAtMs ?: return@let null
                    (1f - (end - input.nowMs).toFloat() / total).coerceIn(0f, 1f)
                }
                StatusBanner(rh.gs(Libre3Strings.libre3_banner_warmup, formatMinutesAsDuration(left.toInt(), rh)), progress = progress)
            }

            Libre3Phase.ACTIVE     ->
                if (input.linkState == Libre3LinkState.STREAMING) StatusBanner(rh.gs(Libre3Strings.libre3_banner_active), StatusLevel.NORMAL)
                else StatusBanner(rh.gs(Libre3Strings.libre3_banner_connecting))
        }
    }

    private fun rows(input: Libre3StatusInput, phase: Libre3Phase, format: Libre3StatusFormat): List<PumpInfoRow> {
        val rh = format.rh
        val identity = input.identity
        val end = identity?.let { Libre3AlertRules.endOfLifeMs(it) }
        val reading = input.lastReading
        return listOfNotNull(
            PumpInfoRow(
                label = rh.gs(Libre3Strings.libre3_row_last_reading),
                value = reading?.let { rh.gs(Libre3Strings.libre3_reading_at, format.glucose(it.value), format.time(it.timestamp)) }
                    ?: rh.gs(Libre3Strings.libre3_no_reading_yet)
            ),
            PumpInfoRow(
                label = rh.gs(Libre3Strings.libre3_row_bluetooth),
                value = rh.gs(if (input.bluetoothOff) Libre3Strings.libre3_state_bluetooth_off else connectionText(input.linkState)),
                level = when {
                    phase == Libre3Phase.NO_SENSOR || phase == Libre3Phase.ENDED -> StatusLevel.UNSPECIFIED
                    input.bluetoothOff                                           -> StatusLevel.WARNING
                    input.linkState == Libre3LinkState.STREAMING                 -> StatusLevel.NORMAL
                    else                                                         -> StatusLevel.UNSPECIFIED
                }
            ),
            identity?.let { PumpInfoRow(label = rh.gs(Libre3Strings.libre3_row_serial), value = it.serialNumber) },
            identity?.activatedAtMs?.takeIf { it > 0 }?.let { PumpInfoRow(label = rh.gs(Libre3Strings.libre3_row_started), value = format.dateTime(it)) },
            end?.let {
                PumpInfoRow(
                    label = rh.gs(Libre3Strings.libre3_row_ends),
                    value = format.dateTime(it),
                    level = when {
                        input.nowMs >= it                  -> StatusLevel.CRITICAL
                        it - input.nowMs <= ENDING_SOON_MS -> StatusLevel.WARNING
                        else                               -> StatusLevel.UNSPECIFIED
                    }
                )
            }
        )
    }

    private fun connectionText(state: Libre3LinkState): TextRef = when (state) {
        Libre3LinkState.IDLE       -> Libre3Strings.libre3_state_idle
        Libre3LinkState.WAITING    -> Libre3Strings.libre3_state_waiting
        Libre3LinkState.CONNECTING -> Libre3Strings.libre3_state_connecting
        Libre3LinkState.STREAMING  -> Libre3Strings.libre3_state_streaming
    }

    private const val MINUTE_MS = 60_000L
}
