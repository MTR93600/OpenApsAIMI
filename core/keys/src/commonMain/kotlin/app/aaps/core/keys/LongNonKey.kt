package app.aaps.core.keys

import app.aaps.core.keys.interfaces.LongNonPreferenceKey

enum class LongNonKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = true
) : LongNonPreferenceKey {

    LocalProfileLastChange("local_profile_last_change", 0L),

    /**
     * When the user completed every objective at once, declaring they had run AAPS before.
     * 0 means it never happened. Kept for good: it is a fact about this setup that whoever reads a
     * settings export or helps the user later has to be able to see, so it is exported like the
     * objectives themselves and it survives a reset of the objectives.
     */
    ObjectivesCompletedManuallyOn("objectives_completed_manually_on", 0L),

    BtWatchdogLastBark("bt_watchdog_last", 0L),
    /**
     * When this phone registered its current pump. NOT exportable, and it is the third of the trio
     * with `StringNonKey.ActivePumpType` and `ActivePumpSerialNumber` - see the note there.
     *
     * It is the "accept nothing older than this" line for pump history: `confirmActivePump` rejects
     * records stamped before it. Another phone's value would silently drop a stretch of this pump's
     * history, or accept a stretch that belongs to a different one.
     */
    ActivePumpChangeTimestamp("active_pump_change_timestamp", 0L, exportable = false),
    LastCleanupRun("last_cleanup_run", 0L),
    /**
     * The time before which the last automatic cleanup deleted records. `PeriodicMaintenance` lets
     * it move forward only a little per pass, so a forward clock jump cannot delete the whole
     * history at once (#5210).
     */
    LastCleanupCutoff("last_cleanup_cutoff", 0L),

    /**
     * When the notice "this Nightscout is older than the supported version" was last shown. The
     * status of the server is read on every poll, so without this the notice came back on every
     * read, and right after every dismissal. It is shown once a day instead. Not exported: it says
     * nothing about the user, and a restore must not hide the notice for a day.
     */
    NsClientOldVersionNoticeAt("nsclient_old_version_notice_at", 0L, exportable = false),

    // NSCv3 client-control pairing (excluded from export — replay protection regresses if restored)
    NsClientControlCounterSent("nsclient_control_counter_sent", 0L, exportable = false),

    // When this client paired with master. Used by OrphanDetector to suppress false-positive
    // orphan signals on settings/aaps docs whose srvModified predates the pairing (master
    // hasn't republished the roster yet). Not exported — re-pair regenerates this.
    NsClientControlPairedAt("nsclient_control_paired_at", 0L, exportable = false),
    // When the client sent the hello of its last key exchange. No new one is started for a while after it, so the
    // master's answer is not overtaken by a second exchange (see ClientPairingRepository.needsKeyExchange).
    NsClientControlKeyExchangeAt("nsclient_control_key_exchange_at", 0L, exportable = false),
    // Master: the "signed at" of its last signed settings doc; the next is always later, also after the clock went back.
    NsClientControlSignedAt("nsclient_control_signed_at", 0L, exportable = false),
    // Client: the "signed at" of the last cold and hot doc it took. An older one is a replay and is refused.
    NsClientControlColdSignedAt("nsclient_control_cold_signed_at", 0L, exportable = false),
    NsClientControlHotSignedAt("nsclient_control_hot_signed_at", 0L, exportable = false),
    // Client: when it last warned that its AAPS version differs from the master's; 0 while they match.
    // The warning comes at most once a day. Not exported: it is about this phone's notice only.
    NsClientVersionWarnedAt("nsclient_version_warned_at", 0L, exportable = false),
    LastVacuumRun("last_vacuum_run", 0L),

    // Bumped whenever the PK/PD learned state (aimi_pkpd_state_dia_h / _peak_min) is written from
    // outside the learner (a profile insulin change or reset, a backup restore). Long-lived PkPdIntegration instances cache
    // that state in memory; they compare this counter on each tick to know they must re-seed from
    // prefs. Any change is a signal, up or down. So an overflow or a restore from backup are
    // both safe.
    OApsAIMIPkpdLearnedStateGeneration("aimi_pkpd_learned_state_generation", 0L),

    // DIA (in minutes) and peak (in minutes) of the profile insulin the PK/PD learner last started
    // from. Internal state, not a setting. When the running profile insulin differs, the learner
    // starts again from the profile values. 0 = never seen (first start after the update), -1 = the
    // user asked for a reset.
    OApsAIMIPkpdProfileInsulinDiaMin("aimi_pkpd_profile_insulin_dia_min", 0L),
    OApsAIMIPkpdProfileInsulinPeakMin("aimi_pkpd_profile_insulin_peak_min", 0L),

    /**
     * When the physiological pipeline last finished a run. Runtime state, not a setting, and not
     * exportable: it describes this phone's last run and means nothing on another one.
     */
    AimiPhysioLastUpdate("aimi_physio_last_update_ms", 0L, exportable = false),

    /**
     * When Health Connect steps were last synced. Runtime state, not a setting, and not exportable:
     * it describes this phone's last sync and means nothing on another one.
     */
    AimiHealthConnectLastSync("aimi_health_connect_last_sync_ms", 0L, exportable = false),
}

