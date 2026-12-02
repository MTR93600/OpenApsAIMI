package app.aaps.pump.omnipod.o5ctl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.pump.omnipod.o5ctl.O5Strings

/**
 * The page that shows a certificate web page in a web view ([page]), waits for the page to send the
 * certificate JSON through the bridge, and imports it with [onImportCredential].
 *
 * Ported from milos/o5 `O5CredentialImportWebViewScreen`, same flow:
 * - a successful import calls [onImported];
 * - a failed import shows "Try again", which builds the web view again (loads [url] from the start);
 * - a network failure ([O5PageError.Network]) shows the text that explains the one-time internet need;
 *   any other failure also goes to [onFailed].
 *
 * [page] is the platform web view: on iOS `O5CertificateWebView` (iosMain). It must give only the
 * messages [O5CertificateBridge.acceptMessage] takes, and only the errors of
 * [O5CertificateBridge.mainFrameError].
 */
@Composable
fun O5CertificateImportPage(
    url: String,
    page: @Composable (url: String, onMessage: (String) -> Unit, onError: (O5PageError) -> Unit, modifier: Modifier) -> Unit,
    onImportCredential: (String) -> Boolean,
    onImported: () -> Unit,
    onFailed: (O5PageError) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var networkUnavailable by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.large)
    ) {
        if (failed) {
            Column(
                modifier = Modifier.padding(horizontal = AapsSpacing.extraLarge),
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.large)
            ) {
                Text(
                    text = stringResource(
                        if (networkUnavailable) O5Strings.omnipod_5_certificate_internet_required_message
                        else O5Strings.omnipod_5_certificate_import_failed
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = {
                        networkUnavailable = false
                        failed = false
                        attempt++
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(O5Strings.omnipod_5_certificate_import_try_again))
                }
            }
        } else {
            // key(attempt) builds the web view again, so "Try again" loads the page from the start.
            key(attempt) {
                page(
                    url,
                    { json -> if (onImportCredential(json)) onImported() else failed = true },
                    { error ->
                        failed = true
                        if (error is O5PageError.Network) networkUnavailable = true else onFailed(error)
                    },
                    Modifier.fillMaxWidth().weight(1f)
                )
            }
        }
    }
}
