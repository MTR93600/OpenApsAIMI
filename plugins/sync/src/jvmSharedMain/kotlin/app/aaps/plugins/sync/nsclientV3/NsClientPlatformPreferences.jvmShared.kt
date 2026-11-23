package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.keys.interfaces.PreferenceItem

/** Android and the desktop keep a client running without help: no extra setting. */
internal actual val nsClientPlatformConnectionItems: List<PreferenceItem> = emptyList()
