package app.aaps.plugins.source.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.R

enum class AnytimeIntentKey(
    override val key: String,
    private val titleResId: Int,
    private val summaryResId: Int? = null,
    override val preferenceType: PreferenceType = PreferenceType.CLICK,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = false,
) : IntentPreferenceKey {

    Status(
        key = "anytime_status_screen_action",
        titleResId = R.string.anytime,
        summaryResId = R.string.description_source_anytime,
    ),
    Connect(
        key = "anytime_connect_action",
        titleResId = R.string.anytime_connect,
    ),
    Reconnect(
        key = "anytime_reconnect_action",
        titleResId = R.string.anytime_reconnect,
    ),
    ScanQr(
        key = "anytime_scan_qr_action",
        titleResId = R.string.anytime_save_qr,
    ),
    SaveQr(
        key = "anytime_save_qr_action",
        titleResId = R.string.anytime_save_qr,
    ),
    Calibrate(
        key = "anytime_calibrate_action",
        titleResId = R.string.anytime_send_calibration,
    ),
    HistoryBackfill(
        key = "anytime_history_backfill_action",
        titleResId = R.string.anytime_history_backfill,
    ),
    ResetSession(
        key = "anytime_reset_session_action",
        titleResId = R.string.anytime_reset_session,
    ),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = summaryResId?.let { TextRef.AndroidRes(it) }
}
