package app.aaps.plugins.source.libre3.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.plugins.source.libre3.logs.Libre3LogReader
import app.aaps.plugins.source.libre3.ports.Libre3AppLog
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.withContext

/** Gives the sensor log screen the Libre 3 lines of the app log. */
@Stable
@Inject
class Libre3LogViewModel(
    private val log: Libre3AppLog
) : ViewModel() {

    /** Reads the lines again from the file, oldest first. */
    suspend fun read(): List<String> = withContext(aapsIoDispatcher) {
        Libre3LogReader.read(log)
    }
}
