// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.plugins.aimilearning.registry.ModelFileStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject

/** The desktop has no ML folder and no native kernel: every read fails, nothing is written. */
internal actual fun platformModelFileStore(location: MlModelLocation): ModelFileStore = FailingModelFileStore("no AIMI ML folder on the desktop")

/** The desktop has no ML folder. */
@ContributesBinding(AppScope::class)
@Inject
class DesktopMlModelFolder : MlModelFolder {

    override fun location(): MlModelLocation = MlModelLocation(anchor = null, rootRelative = RootedModelFileStore.ML_ROOT)

    override fun chosenFolder(): String? = null
}
