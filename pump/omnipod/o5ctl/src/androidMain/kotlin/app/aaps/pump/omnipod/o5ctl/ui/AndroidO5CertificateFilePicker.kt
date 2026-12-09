package app.aaps.pump.omnipod.o5ctl.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * The certificate file picker on Android: the system document picker, the counterpart of the iPhone
 * Files app picker (`O5CertificateFilePicker`). Returns the function that opens it. The text of the
 * chosen file goes to [onText]; a file that cannot be read, or is larger than [MAX_BYTES], calls
 * [onFailure]. Cancelling the picker calls nothing.
 */
@Composable
fun rememberO5CertificateFilePicker(onText: (String) -> Unit, onFailure: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnText by rememberUpdatedState(onText)
    val currentOnFailure by rememberUpdatedState(onFailure)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytes(MAX_BYTES + 1)
                if (bytes.size > MAX_BYTES) null else bytes.decodeToString(throwOnInvalidSequence = true)
            }
        } catch (e: Exception) {
            null
        }
        if (text == null) currentOnFailure() else currentOnText(text)
    }
    return { launcher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }
}

/** A certificate file is a few kB; anything larger is not one. */
private const val MAX_BYTES = 256 * 1024
