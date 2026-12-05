package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.keys.interfaces.PreferenceItem
import app.aaps.plugins.sync.nsclientV3.keys.NsclientIosBooleanKey

/** The iPhone suspends a client in the background: the switch that keeps it running. */
internal actual val nsClientPlatformConnectionItems: List<PreferenceItem> = listOf(NsclientIosBooleanKey.KeepAwake)
