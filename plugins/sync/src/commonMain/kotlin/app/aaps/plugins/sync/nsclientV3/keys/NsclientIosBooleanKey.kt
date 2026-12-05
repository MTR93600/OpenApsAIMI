package app.aaps.plugins.sync.nsclientV3.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.sync.SyncStrings

/**
 * Nightscout client settings that only the iPhone reads. Android registers them with the other
 * Nightscout keys and never shows or reads them.
 */
enum class NsclientIosBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val showInApsMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val exportable: Boolean = true,
) : BooleanPreferenceKey {

    /**
     * iPhone, client role only: keep AAPSClient running with the screen off, so new data and the
     * alarms of the followed person still arrive. See `IosKeepAwake`.
     *
     * iOS suspends an app in the background. The master is woken by its sensor and pump over
     * Bluetooth, but a client has no Bluetooth link, so without this it stops updating as soon as
     * the screen is off. On by default for that reason, although it costs battery.
     *
     * Hidden on a master, which does not need it. Not exported: it describes this phone, not the
     * therapy.
     */
    KeepAwake(
        key = "ns_client_keep_awake_ios",
        defaultValue = true,
        title = SyncStrings.ns_client_keep_awake_ios,
        summary = SyncStrings.ns_client_keep_awake_ios_summary,
        showInApsMode = false,
        showInPumpControlMode = false,
        exportable = false,
    ),
}
