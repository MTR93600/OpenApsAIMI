package app.aaps.plugins.source.libre3.compose

import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.StatusBanner
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.staging.Libre3StagingRules

/** What the tab of the second sensor shows, at one moment. */
data class Libre3SecondSensorInput(
    val identity: Libre3SensorIdentity,
    /** What the overview shows of it, from `CgmSensorState.secondSensor`. */
    val shown: CgmSecondSensor,
    /** It said that it has failed or ended. */
    val failed: Boolean
)

/** What the buttons of the tab of the second sensor do. */
class Libre3SecondSensorActions(
    val onSwitch: () -> Unit,
    val onGiveUp: () -> Unit
)

/** Turns a [Libre3SecondSensorInput] into the shared pump overview. Pure: no clock, no driver. */
object Libre3SecondSensorState {

    fun build(input: Libre3SecondSensorInput, format: Libre3StatusFormat, actions: Libre3SecondSensorActions): PumpOverviewUiState {
        val rh = format.rh
        val shown = input.shown
        val readings = shown.readings ?: 0
        return PumpOverviewUiState(
            statusBanner = when {
                input.failed                                   -> StatusBanner(rh.gs(Libre3Strings.libre3_second_banner_failed), StatusLevel.CRITICAL)
                shown.phase == CgmSecondSensor.Phase.WARMUP    -> StatusBanner(rh.gs(Libre3Strings.libre3_second_banner_waiting))
                shown.phase == CgmSecondSensor.Phase.SETTLING  ->
                    StatusBanner(
                        rh.gs(Libre3Strings.libre3_second_banner_collecting, readings, Libre3StagingRules.MIN_VALID_READINGS),
                        progress = readings.toFloat() / Libre3StagingRules.MIN_VALID_READINGS
                    )

                else                                           -> StatusBanner(rh.gs(Libre3Strings.libre3_second_banner_ready), StatusLevel.NORMAL)
            },
            infoRows = listOfNotNull(
                PumpInfoRow(label = rh.gs(Libre3Strings.libre3_row_serial), value = input.identity.serialNumber),
                shown.startedAtMs?.let { PumpInfoRow(label = rh.gs(Libre3Strings.libre3_row_started), value = format.dateTime(it)) },
                PumpInfoRow(
                    label = rh.gs(Libre3Strings.libre3_row_last_reading),
                    value = shown.lastValueMgdl?.let { value -> rh.gs(Libre3Strings.libre3_reading_at, format.glucose(value), format.time(shown.lastValueAtMs ?: 0L)) }
                        ?: rh.gs(Libre3Strings.libre3_no_reading_yet)
                )
            ),
            primaryActions = listOfNotNull(
                shown.switchOffer?.let { offer ->
                    ScreenAction(
                        label = rh.gs(if (offer == CgmSecondSensor.SwitchOffer.EARLY) Libre3Strings.libre3_switch_early else Libre3Strings.libre3_switch),
                        onClick = actions.onSwitch
                    )
                }
            ),
            managementActions = listOf(ScreenAction(label = rh.gs(Libre3Strings.libre3_second_give_up), onClick = actions.onGiveUp))
        )
    }
}
