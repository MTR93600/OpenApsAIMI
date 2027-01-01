package app.aaps.plugins.source.libre3.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpPicture

/** The Status tab: the sensor in the shared pump overview, as the other CGM drivers and the pumps show theirs. */
@Composable
fun Libre3StatusOverview(input: Libre3StatusInput, format: Libre3StatusFormat, actions: Libre3StatusActions, modifier: Modifier = Modifier) {
    PumpOverviewScreen(
        state = Libre3StatusState.build(input, format, actions),
        modifier = modifier,
        customContent = { PumpPicture(IcPluginLibre3, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    )
}
