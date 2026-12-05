package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.keys.interfaces.PreferenceItem

/**
 * Settings of the Nightscout connection that exist on one platform only. They are shown with the
 * connection settings. Empty on Android and the desktop.
 */
internal expect val nsClientPlatformConnectionItems: List<PreferenceItem>
