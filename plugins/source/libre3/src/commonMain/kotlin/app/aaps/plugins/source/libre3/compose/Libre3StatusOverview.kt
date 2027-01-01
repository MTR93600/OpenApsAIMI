package app.aaps.plugins.source.libre3.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpPicture
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.source.libre3.Libre3Strings

/** The Status tab: the sensor in the shared pump overview, as the other CGM drivers and the pumps show theirs. */
@Composable
fun Libre3StatusOverview(input: Libre3StatusInput, format: Libre3StatusFormat, actions: Libre3StatusActions, modifier: Modifier = Modifier) {
    PumpOverviewScreen(
        state = Libre3StatusState.build(input, format, actions),
        modifier = modifier,
        customContent = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                PumpPicture(IcPluginLibre3, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                // The pairing goes with a settings export: two phones with it would take the sensor from each other.
                if (input.identity != null) {
                    Text(
                        text = stringResource(Libre3Strings.libre3_one_phone_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}
