package app.aaps.plugins.source.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.SourceStrings

enum class DexcomG6BooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val defaultedBySM: Boolean = false,
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = true,
    override val exportable: Boolean = false,
) : BooleanPreferenceKey {

    /**
     * Listen only, for a phone that also runs the official Dexcom app (Trio's passive mode).
     *
     * Off by default: AAPS then drives the transmitter itself, with backfill and commands. On, the
     * driver never writes and never touches the system bond; it reads what the transmitter sends
     * to the other app. Not exported: it describes the apps installed on this phone.
     */
    ListenOnly(
        key = "dexcom_g6_listen_only",
        defaultValue = false,
        title = SourceStrings.dexcom_g6_listen_only,
        summary = SourceStrings.dexcom_g6_listen_only_summary,
    ),
}
