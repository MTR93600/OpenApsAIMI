// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.ModelFileStore

/**
 * The folder of the model files: [anchor] (an absolute folder of the platform, null when there is
 * none) and [rootRelative] under it. The store walks from [anchor] down, so "missing" and "failed"
 * are never mixed (see [RootedModelFileStore]).
 *
 * [isFallback]: true when this is not the preferred folder of the platform, because the preferred
 * one cannot be used by this install (Android: the app folder in place of `Documents/AAPS/ml/aimi`).
 */
data class MlModelLocation(val anchor: String?, val rootRelative: String, val isFallback: Boolean = false) {

    /** The full folder, for the status screen and the log. Null when there is no anchor. */
    val shownPath: String? get() = anchor?.let { "$it/$rootRelative" }
}

/**
 * Where the model files are on this phone (spec 7 section 3). One implementation per platform, from
 * the graph:
 * - Android: `Documents/AAPS/ml/aimi`, or the app folder on the external storage when this install
 *   cannot read or write Documents (see `AndroidMlModelFolder`);
 * - iOS: the Documents folder of the app, `Documents/AAPS/ml/aimi`;
 * - desktop: no folder, so no model is ever served there.
 *
 * Its types are from this module only: the graph cannot name the types of `:plugins:aimi-learning`.
 */
interface MlModelFolder {

    /**
     * The folder to use. The first call chooses it and may touch the disk: call it off the tick and
     * off the main thread. The status screen calls it too.
     */
    fun location(): MlModelLocation
}

/** The model file store of this platform on [location]. The desktop gives [FailingModelFileStore]. */
internal expect fun platformModelFileStore(location: MlModelLocation): ModelFileStore
