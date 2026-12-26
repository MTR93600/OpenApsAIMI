package app.aaps.core.keys

import app.aaps.core.keys.interfaces.AppPlatform
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.ElementVisibility
import app.aaps.core.keys.interfaces.PreferenceEnabledCondition
import app.aaps.core.keys.interfaces.SyncChannel
import app.aaps.core.keys.interfaces.SyncDirection
import app.aaps.core.keys.interfaces.SyncSpec
import app.aaps.core.keys.interfaces.TextRef

enum class BooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val preferenceType: PreferenceType = PreferenceType.SWITCH,
    override val calculatedDefaultValue: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val platforms: Set<AppPlatform> = AppPlatform.ALL,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val visibility: ElementVisibility = ElementVisibility.ALWAYS,
    override val enabledCondition: PreferenceEnabledCondition = PreferenceEnabledCondition.ALWAYS,
    override val sync: SyncSpec? = null
) : BooleanPreferenceKey {

    GeneralSimpleMode(key = "simple_mode", defaultValue = true, title = KeysStrings.pref_title_simple_mode, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    // Local to this phone, like on dev_OAPSAIMI: it only makes the status lights refresh less often,
    // to lower the load on a slow phone. Not synced, a client phone decides for itself.
    GeneralLowEndStabilityMode(key = "general_low_end_stability_mode", defaultValue = false, title = KeysStrings.pref_title_low_end_stability_mode),
    GeneralInsulinConcentration(
        key = "insulin_concentration_enabled", defaultValue = false, title = KeysStrings.pref_title_insulin_concentration, summary = KeysStrings.pref_summary_insulin_concentration,
        defaultedBySM = true,
        enabledCondition = PreferenceEnabledCondition { it.isConcentrationEnabled },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    // Not on desktop: a desktop screen is the machine's business, not the app's. Android holds the
    // `FLAG_KEEP_SCREEN_ON` window flag in ComposeMainActivity and iOS sets `idleTimerDisabled` in
    // `KeepScreenOnEffect`. Both only reach as far as the app being on screen - the window flag is no
    // more able to light the screen from the background than iOS is, which is what this comment used
    // to claim set them apart.
    OverviewKeepScreenOn(
        key = "keep_screen_on", defaultValue = false, title = KeysStrings.pref_title_keep_screen_on, summary = KeysStrings.pref_summary_keep_screen_on,
        calculatedDefaultValue = true, platforms = setOf(AppPlatform.Android, AppPlatform.Ios)
    ),
    OverviewShowTreatmentButton(key = "show_treatment_button", defaultValue = false, title = KeysStrings.pref_title_show_treatment_button, defaultedBySM = true),
    OverviewShowWizardButton(key = "show_wizard_button", defaultValue = true, title = KeysStrings.pref_title_show_wizard_button, defaultedBySM = true),
    OverviewShowInsulinButton(key = "show_insulin_button", defaultValue = true, title = KeysStrings.pref_title_show_insulin_button, defaultedBySM = true),
    OverviewShowCarbsButton(key = "show_carbs_button", defaultValue = true, title = KeysStrings.pref_title_show_carbs_button, defaultedBySM = true),
    OverviewShowCgmButton(key = "show_cgm_button", defaultValue = false, title = KeysStrings.pref_title_show_cgm_button, summary = KeysStrings.pref_summary_show_cgm_button, defaultedBySM = true, showInNsClientMode = false),
    OverviewShowCalibrationButton(
        key = "show_calibration_button",
        defaultValue = false,
        title = KeysStrings.pref_title_show_calibration_button,
        summary = KeysStrings.pref_summary_show_calibration_button,
        defaultedBySM = true,
        showInNsClientMode = false
    ),
    OverviewShowNotesInDialogs(key = "show_notes_entry_dialogs", defaultValue = false, title = KeysStrings.pref_title_show_notes_in_dialogs, defaultedBySM = true),
    OverviewUseBolusAdvisor("use_bolus_advisor", true, KeysStrings.pref_title_use_bolus_advisor, KeysStrings.pref_summary_use_bolus_advisor, defaultedBySM = true, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    OverviewUseBolusReminder("use_bolus_reminder", true, KeysStrings.pref_title_use_bolus_reminder, KeysStrings.pref_summary_use_bolus_reminder, defaultedBySM = true, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),

    @Deprecated("Remove support")
    OverviewUseSuperBolus("key_usersuperbolus", false, KeysStrings.pref_title_use_super_bolus, KeysStrings.pref_summary_use_super_bolus, defaultedBySM = true, hideParentScreenIfHidden = true),

    PumpBtWatchdog(
        "bt_watchdog", false, KeysStrings.pref_title_bt_watchdog, KeysStrings.pref_summary_bt_watchdog,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),

    AlertMissedBgReading("enable_missed_bg_readings", false, KeysStrings.pref_title_alert_missed_bg_reading),
    AlertPumpUnreachable("enable_pump_unreachable_alert", true, KeysStrings.pref_title_alert_pump_unreachable),
    AlertCarbsRequired("enable_carbs_required_alert_local", true, KeysStrings.pref_title_alert_carbs_required),
    // Android only: it decides whether AAPS raises an OS notification at all. iOS gives an app no say
    // in that - the user grants or denies notifications in Settings - so there is nothing here for
    // the switch to do, and a switch that does nothing reads as a promise.
    AlertUrgentAsAndroidNotification(
        "raise_urgent_alarms_as_android_notification", true, KeysStrings.pref_title_alert_urgent_as_android_notification,
        platforms = AppPlatform.ANDROID_ONLY
    ),
    AlertIncreaseVolume("gradually_increase_notification_volume", true, KeysStrings.pref_title_alert_increase_volume),
    AlertOverrideDoNotDisturb("alert_override_dnd", true, KeysStrings.pref_title_alert_override_dnd, KeysStrings.pref_summary_alert_override_dnd, defaultedBySM = true),
    AlertHypo("enable_hypo_alert", false, KeysStrings.pref_title_alert_hypo, KeysStrings.pref_summary_alert_hypo),
    AlertHyper("enable_hyper_alert", false, KeysStrings.pref_title_alert_hyper, KeysStrings.pref_summary_alert_hyper),
    AlertRapidFall("enable_rapid_fall_alert", false, KeysStrings.pref_title_alert_rapid_fall, KeysStrings.pref_summary_alert_rapid_fall),
    // CGM alarms (see CgmAlarmType). The new glucose alarms are off by default: the user opts in.
    AlertUrgentLow("enable_cgm_urgent_low_alert", false, KeysStrings.pref_title_alert_urgent_low, KeysStrings.pref_summary_alert_urgent_low),
    AlertUrgentLowSoon("enable_cgm_urgent_low_soon_alert", false, KeysStrings.pref_title_alert_urgent_low_soon, KeysStrings.pref_summary_alert_urgent_low_soon),
    AlertRapidRise("enable_cgm_rise_rate_alert", false, KeysStrings.pref_title_alert_rapid_rise, KeysStrings.pref_summary_alert_rapid_rise),
    // Sensor state alarms. They are raised only for a BG source that reports its sensor state
    // (CgmSensorAlertProvider); for every other source they do nothing, so they can default to on.
    AlertCgmSensorFailed("enable_cgm_sensor_failed_alert", true, KeysStrings.pref_title_alert_cgm_sensor_failed, KeysStrings.pref_summary_alert_cgm_sensor_failed),
    AlertCgmSensorExpired("enable_cgm_sensor_expired_alert", true, KeysStrings.pref_title_alert_cgm_sensor_expired, KeysStrings.pref_summary_alert_cgm_sensor_expired),
    AlertCgmSensorExpiring("enable_cgm_sensor_expiring_alert", true, KeysStrings.pref_title_alert_cgm_sensor_expiring, KeysStrings.pref_summary_alert_cgm_sensor_expiring),
    AlertCgmSignalLost("enable_cgm_signal_lost_alert", true, KeysStrings.pref_title_alert_cgm_signal_lost, KeysStrings.pref_summary_alert_cgm_signal_lost),
    AlertCgmSensorIssue("enable_cgm_sensor_issue_alert", true, KeysStrings.pref_title_alert_cgm_sensor_issue, KeysStrings.pref_summary_alert_cgm_sensor_issue),
    AlertCgmWarmupDone("enable_cgm_warmup_done_alert", true, KeysStrings.pref_title_alert_cgm_warmup_done, KeysStrings.pref_summary_alert_cgm_warmup_done),
    AlertCgmSecondSensorReady("enable_cgm_second_sensor_ready_alert", true, KeysStrings.pref_title_alert_cgm_second_sensor_ready, KeysStrings.pref_summary_alert_cgm_second_sensor_ready),

    BgSourceCreateSensorChange("dexcom_lognssensorchange", true, KeysStrings.pref_title_bg_source_create_sensor_change, KeysStrings.pref_summary_bg_source_create_sensor_change, defaultedBySM = true),
    BgSourceRandomBgRandomize("randombg_randomize", true, KeysStrings.pref_title_random_bg_randomize, KeysStrings.pref_summary_random_bg_randomize, defaultedBySM = true),

    ApsUseDynamicSensitivity("use_dynamic_sensitivity", false, KeysStrings.pref_title_aps_use_dynamic_sensitivity, KeysStrings.pref_summary_aps_use_dynamic_sensitivity, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    ApsUseAutosens(
        "openapsama_useautosens", true, KeysStrings.pref_title_aps_use_autosens, defaultedBySM = true,
        // Hidden only while the active APS both offers dynamic sensitivity and has it enabled.
        // A plain negativeDependency on ApsUseDynamicSensitivity would also hide it on algorithms
        // whose screens never show that toggle (AMA, AutoISF), with no way to reveal it (issue #4482).
        visibility = ElementVisibility { !(it.apsOffersDynamicSensitivity && it.preferences.get(ApsUseDynamicSensitivity)) },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseSmb("use_smb", true, KeysStrings.pref_title_aps_use_smb, KeysStrings.pref_summary_aps_use_smb, defaultedBySM = true, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    ApsUseSmbWithHighTt(
        "enableSMB_with_high_temptarget",
        false,
        KeysStrings.pref_title_aps_use_smb_with_high_tt,
        KeysStrings.pref_summary_aps_use_smb_with_high_tt,
        defaultedBySM = true,
        dependency = ApsUseSmb,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseSmbAlways(
        "enableSMB_always", true, KeysStrings.pref_title_aps_use_smb_always, KeysStrings.pref_summary_aps_use_smb_always, defaultedBySM = true, dependency = ApsUseSmb,
        visibility = ElementVisibility.ADVANCED_FILTERING,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseSmbWithCob(
        "enableSMB_with_COB", true, KeysStrings.pref_title_aps_use_smb_with_cob, KeysStrings.pref_summary_aps_use_smb_with_cob, defaultedBySM = true, dependency = ApsUseSmb,
        visibility = ElementVisibility { !it.preferences.get(ApsUseSmbAlways) || !it.advancedFilteringSupported },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseSmbWithLowTt(
        "enableSMB_with_temptarget", true, KeysStrings.pref_title_aps_use_smb_with_low_tt, KeysStrings.pref_summary_aps_use_smb_with_low_tt, defaultedBySM = true, dependency = ApsUseSmb,
        visibility = ElementVisibility { !it.preferences.get(ApsUseSmbAlways) || !it.advancedFilteringSupported },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseSmbAfterCarbs(
        "enableSMB_after_carbs", true, KeysStrings.pref_title_aps_use_smb_after_carbs, KeysStrings.pref_summary_aps_use_smb_after_carbs, defaultedBySM = true, dependency = ApsUseSmb,
        visibility = ElementVisibility { !it.preferences.get(ApsUseSmbAlways) && it.advancedFilteringSupported },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseUam("use_uam", true, KeysStrings.pref_title_aps_use_uam, KeysStrings.pref_summary_aps_use_uam, defaultedBySM = true, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    ApsSensitivityRaisesTarget(
        "sensitivity_raises_target", true, KeysStrings.pref_title_aps_sensitivity_raises_target, KeysStrings.pref_summary_aps_sensitivity_raises_target, defaultedBySM = true,
        visibility = ElementVisibility {
            if (it.preferences.get(ApsUseDynamicSensitivity)) {
                it.preferences.get(ApsDynIsfAdjustSensitivity)
            } else {
                it.preferences.get(ApsUseAutosens)
            }
        },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsResistanceLowersTarget(
        "resistance_lowers_target", true, KeysStrings.pref_title_aps_resistance_lowers_target, KeysStrings.pref_summary_aps_resistance_lowers_target, defaultedBySM = true,
        visibility = ElementVisibility {
            if (it.preferences.get(ApsUseDynamicSensitivity)) {
                it.preferences.get(ApsDynIsfAdjustSensitivity)
            } else {
                it.preferences.get(ApsUseAutosens)
            }
        },
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsAlwaysUseShortDeltas(
        "always_use_shortavg",
        false,
        KeysStrings.pref_title_aps_always_use_short_deltas,
        KeysStrings.pref_summary_aps_always_use_short_deltas,
        defaultedBySM = true,
        hideParentScreenIfHidden = true,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsDynIsfAdjustSensitivity(
        "dynisf_adjust_sensitivity",
        false,
        KeysStrings.pref_title_aps_dynisf_adjust_sensitivity,
        KeysStrings.pref_summary_aps_dynisf_adjust_sensitivity,
        defaultedBySM = true,
        dependency = ApsUseDynamicSensitivity,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsAmaAutosensAdjustTargets(
        "autosens_adjust_targets",
        true,
        KeysStrings.pref_title_aps_autosens_adjust_targets,
        KeysStrings.pref_summary_aps_autosens_adjust_targets,
        defaultedBySM = true,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsAutoIsfHighTtRaisesSens(
        "high_temptarget_raises_sensitivity",
        false,
        KeysStrings.pref_title_aps_high_tt_raises_sensitivity,
        KeysStrings.pref_summary_aps_high_tt_raises_sensitivity,
        defaultedBySM = true,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsAutoIsfLowTtLowersSens(
        "low_temptarget_lowers_sensitivity",
        false,
        KeysStrings.pref_title_aps_low_tt_lowers_sensitivity,
        KeysStrings.pref_summary_aps_low_tt_lowers_sensitivity,
        defaultedBySM = true,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    ApsUseAutoIsfWeights("openapsama_enable_autoISF", false, KeysStrings.pref_title_aps_use_autoisf_weights, KeysStrings.pref_summary_aps_use_autoisf_weights, defaultedBySM = true, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    ApsAutoIsfSmbOnEvenTarget(
        "Enable alternative activation of SMB always",
        false,
        KeysStrings.pref_title_aps_smb_on_even_target,
        KeysStrings.pref_summary_aps_smb_on_even_target,
        defaultedBySM = true,
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),

    // Off until the user turns it on. A client does not publish a device status, so the switch is hidden there.
    ApsPublishDisplayedIob(
        "aps_publish_displayed_iob",
        false,
        KeysStrings.pref_title_aps_publish_displayed_iob,
        KeysStrings.pref_summary_aps_publish_displayed_iob,
        showInNsClientMode = false,
    ),

    // Simple Mode uploads with no switch, and that is the decision, not an oversight: `defaultedBySM`
    // hides the row and `hideParentScreenIfHidden` takes the whole Data choices screen with it. Two
    // separate reviews have read this as a bug and proposed dropping the flags - please do not.
    // The stored value is still honoured: both FabricPrivacyImpl classes read the raw KeyValueStore,
    // not `Preferences.get`, so an opt-out made in Advanced mode keeps working back in Simple Mode.
    MaintenanceEnableFabric("enable_fabric2", true, KeysStrings.pref_title_maintenance_enable_fabric, defaultedBySM = true, hideParentScreenIfHidden = true),

    // Master-only (not a follower client): unattended settings export backs up the local config, which on a
    // client is derived from the master. showInNsClientMode=false hides it in apsMode + pumpControlMode only;
    // hideParentScreenIfHidden collapses the now-empty "Unattended Settings Export" subscreen on a client.
    MaintenanceEnableExportSettingsAutomation("enable_unattended_export", false, KeysStrings.pref_title_maintenance_enable_export_automation, defaultedBySM = false, showInNsClientMode = false, hideParentScreenIfHidden = true),

    AutotuneAutoSwitchProfile("autotune_auto", false, KeysStrings.pref_title_autotune_auto_switch_profile, KeysStrings.pref_summary_autotune_auto_switch_profile),
    AutotuneCategorizeUamAsBasal("categorize_uam_as_basal", false, KeysStrings.pref_title_autotune_categorize_uam_as_basal, KeysStrings.pref_summary_autotune_categorize_uam_as_basal),
    AutotuneTuneInsulinCurve("autotune_tune_insulin_curve", false, KeysStrings.pref_title_autotune_tune_insulin_curve),
    AutotuneCircadianIcIsf("autotune_circadian_ic_isf", false, KeysStrings.pref_title_autotune_circadian_ic_isf, KeysStrings.pref_summary_autotune_circadian_ic_isf),
    AutotuneAdditionalLog("autotune_additional_log", false, KeysStrings.pref_title_autotune_additional_log),

    SmsAllowRemoteCommands("smscommunicator_remotecommandsallowed", false, KeysStrings.pref_title_sms_allow_remote_commands),
    SmsReportPumpUnreachable("smscommunicator_report_pump_unreachable", true, KeysStrings.pref_title_sms_report_pump_unreachable, KeysStrings.pref_summary_sms_report_pump_unreachable),

    // The Synchronization options: what this phone sends to Nightscout and what it takes from it. They are
    // hidden on a client, which always follows its master. While an accept switch is on, the phone keeps a
    // WebSocket to Nightscout, so the data reaches the loop at once (see NSClientV3Plugin.websocketNeeded).
    BgSourceUploadToNs("dexcomg5_nsupload", true, KeysStrings.pref_title_bg_source_upload_to_ns, defaultedBySM = true, hideParentScreenIfHidden = true),
    NsClientUploadData("ns_upload", true, KeysStrings.pref_title_ns_upload_data, KeysStrings.pref_summary_ns_upload_data, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptCgmData("ns_receive_cgm", false, KeysStrings.pref_title_ns_receive_cgm, KeysStrings.pref_summary_ns_receive_cgm, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptProfileStore("ns_receive_profile_store", false, KeysStrings.pref_title_ns_receive_profile_store, KeysStrings.pref_summary_ns_receive_profile_store, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptTempTarget("ns_receive_temp_target", false, KeysStrings.pref_title_ns_receive_temp_target, KeysStrings.pref_summary_ns_receive_temp_target, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptProfileSwitch("ns_receive_profile_switch", false, KeysStrings.pref_title_ns_receive_profile_switch, KeysStrings.pref_summary_ns_receive_profile_switch, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptInsulin("ns_receive_insulin", false, KeysStrings.pref_title_ns_receive_insulin, KeysStrings.pref_summary_ns_receive_insulin, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptCarbs("ns_receive_carbs", false, KeysStrings.pref_title_ns_receive_carbs, KeysStrings.pref_summary_ns_receive_carbs, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptTherapyEvent("ns_receive_therapy_events", false, KeysStrings.pref_title_ns_receive_therapy_event, KeysStrings.pref_summary_ns_receive_therapy_event, showInNsClientMode = false, hideParentScreenIfHidden = true),
    NsClientAcceptRunningMode("ns_receive_running_mode", false, KeysStrings.pref_title_ns_receive_running_mode, KeysStrings.pref_summary_ns_receive_running_mode, showInNsClientMode = false, hideParentScreenIfHidden = true),
    // Off by default: health data. Sends one physiology summary a day (night heart rate, steps, sleep, HRV).
    NsClientUploadDailyPhysio("ns_upload_daily_physio", false, KeysStrings.pref_title_ns_upload_daily_physio, KeysStrings.pref_summary_ns_upload_daily_physio, showInNsClientMode = false),
    NsClientAcceptTbrEb("ns_receive_tbr_eb", false, KeysStrings.pref_title_ns_receive_tbr_eb, KeysStrings.pref_summary_ns_receive_tbr_eb, showInNsClientMode = false, engineeringModeOnly = true),
    // Follower only, off by default; start time never moved.
    NsClientAcceptTreatmentCorrections(
        "ns_accept_treatment_corrections",
        false,
        KeysStrings.pref_title_ns_accept_treatment_corrections,
        KeysStrings.pref_summary_ns_accept_treatment_corrections,
        showInApsMode = false,
        showInPumpControlMode = false
    ),
    NsClientNotificationsFromAlarms("ns_alarms", false, KeysStrings.pref_title_ns_notifications_from_alarms, calculatedDefaultValue = true),
    NsClientNotificationsFromAnnouncements("ns_announcements", false, KeysStrings.pref_title_ns_notifications_from_announcements, calculatedDefaultValue = true),
    NsClientUseCellular("ns_cellular", true, KeysStrings.pref_title_ns_use_cellular),
    // Android only. `ReceiverDelegate` reads this in shared code, but the clause it sits in also
    // needs `ev.roaming`, and neither other shell can ever report that: iOS publishes no roaming
    // state at all, and desktop calls every link wifi on purpose so these preferences stay out of
    // the decision. Both say so in their own KDoc. So the row is a control with nothing behind it.
    NsClientUseRoaming("ns_allow_roaming", true, KeysStrings.pref_title_ns_use_roaming, dependency = NsClientUseCellular, platforms = AppPlatform.ANDROID_ONLY),
    NsClientUseWifi("ns_wifi", true, KeysStrings.pref_title_ns_use_wifi),
    NsClientUseOnBattery("ns_battery", true, KeysStrings.pref_title_ns_use_on_battery),
    NsClientUseOnCharging("ns_charging", true, KeysStrings.pref_title_ns_use_on_charging),
    NsClientLogAppStart("ns_log_app_started_event", false, KeysStrings.pref_title_ns_log_app_start, calculatedDefaultValue = true),
    NsClientCreateAnnouncementsFromErrors("ns_create_announcements_from_errors", false, KeysStrings.pref_title_ns_create_announcements_from_errors, calculatedDefaultValue = true, showInNsClientMode = false),
    NsClientCreateAnnouncementsFromCarbsReq("ns_create_announcements_from_carbs_req", false, KeysStrings.pref_title_ns_create_announcements_from_carbs_req, calculatedDefaultValue = true, showInNsClientMode = false),
    NsClientSlowSync("ns_sync_slow", false, KeysStrings.pref_title_ns_slow_sync),
    // The master's "Allow client control" switch: off, the master takes no commands from paired clients.
    // Off by default, also in simple mode: while it is on, the master keeps a WebSocket to Nightscout open
    // (NSClientV3Plugin.websocketNeeded), which uses battery. 4.0 turned it on in simple mode but stored the
    // value when a client was paired, so a master with paired clients keeps it on.
    AllowClientControl(
        "ns_allow_client_control", false,
        KeysStrings.pref_title_ns_allow_client_control, KeysStrings.pref_summary_ns_allow_client_control,
        // The rich switch lives on the Authorized clients screen; it is ALSO in a "Remote control" category on the
        // NSCv3 settings screen (NSClientV3Plugin.getPreferenceScreenContent), so search finds it. Hidden on a client.
        showInNsClientMode = false,
        // Hide the single-item "Remote control" parent category with the toggle on a client, so the category never
        // shows empty.
        hideParentScreenIfHidden = true,
        // Synced master→client (MasterOnly — the client mirrors, never pushes back) so a paired client knows
        // whether the master is accepting commands and can gate its UI.
        sync = SyncSpec(SyncChannel.Cold, SyncDirection.MasterOnly)
    ),
    OpenHumansWifiOnly("oh_wifi_only", true, KeysStrings.pref_title_openhumans_wifi_only),
    OpenHumansChargingOnly("oh_charging_only", false, KeysStrings.pref_title_openhumans_charging_only),
    XdripSendStatus("xdrip_send_status", false, KeysStrings.pref_title_xdrip_send_status),
    XdripSendDetailedIob("xdripstatus_detailediob", true, KeysStrings.pref_title_xdrip_send_detailed_iob, KeysStrings.pref_summary_xdrip_send_detailed_iob, defaultedBySM = true, hideParentScreenIfHidden = true),
    XdripSendBgi("xdripstatus_showbgi", true, KeysStrings.pref_title_xdrip_send_bgi, KeysStrings.pref_summary_xdrip_send_bgi, defaultedBySM = true, hideParentScreenIfHidden = true),
    WearControl(key = "wearcontrol", defaultValue = false, title = KeysStrings.pref_title_wear_control, summary = KeysStrings.pref_summary_wear_control),
    WearWizardBg(key = "wearwizard_bg", defaultValue = true, title = KeysStrings.pref_title_wear_wizard_bg, dependency = WearControl, hideParentScreenIfHidden = true),
    WearWizardTt(key = "wearwizard_tt", defaultValue = false, title = KeysStrings.pref_title_wear_wizard_tt, dependency = WearControl, hideParentScreenIfHidden = true),
    WearWizardTrend(key = "wearwizard_trend", defaultValue = false, title = KeysStrings.pref_title_wear_wizard_trend, dependency = WearControl, hideParentScreenIfHidden = true),
    WearWizardCob(key = "wearwizard_cob", defaultValue = true, title = KeysStrings.pref_title_wear_wizard_cob, dependency = WearControl, hideParentScreenIfHidden = true),
    WearWizardIob(key = "wearwizard_iob", defaultValue = true, title = KeysStrings.pref_title_wear_wizard_iob, dependency = WearControl, hideParentScreenIfHidden = true),
    WearCustomWatchfaceAuthorization(key = "wear_custom_watchface_autorization", defaultValue = false, title = KeysStrings.pref_title_wear_custom_watchface_authorization),
    WearNotifyOnSmb(key = "wear_notifySMB", defaultValue = true, title = KeysStrings.pref_title_wear_notify_on_smb, summary = KeysStrings.pref_summary_wear_notify_on_smb),
    WearBroadcastData(key = "wear_broadcast_data", defaultValue = false, title = KeysStrings.pref_title_wear_broadcast_data, summary = KeysStrings.pref_summary_wear_broadcast_data, showInApsMode = false, showInPumpControlMode = false),

    // The native Eversense driver is Android only, and these keys are not synced, so they are not
    // offered on iOS or on the desktop.
    EversenseCloudUploadEnabled("eversense_cloud_upload_enabled", true, KeysStrings.eversense_cloud_upload_enabled, platforms = AppPlatform.ANDROID_ONLY),
    EversenseCloudUploadToast("eversense_notif_cloud_upload_toast", false, KeysStrings.eversense_cloud_upload_toast, KeysStrings.eversense_cloud_upload_toast_summary, platforms = AppPlatform.ANDROID_ONLY),
    EversenseEuropeanRegion("eversense_european_region", false, KeysStrings.eversense_european_region, KeysStrings.eversense_european_region_summary, platforms = AppPlatform.ANDROID_ONLY),

    SiteRotationManagePump("site_rotation_manage_pump", defaultValue = false, title = KeysStrings.pref_title_site_rotation_manage_pump, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),
    SiteRotationManageCgm("site_rotation_manage_cgm", defaultValue = false, title = KeysStrings.pref_title_site_rotation_manage_cgm, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)),

    // AIMI keys ported from freeze aimi-baseline-2026-08-26
    /** "Last AIMI run" summary card on the hybrid dashboard (Compose + classic). */
    OverviewShowHybridDashboardAimiPulse(
        "overview_show_hybrid_aimi_pulse", false,
        KeysStrings.pref_title_overview_show_hybrid_aimi_pulse,
        KeysStrings.pref_summary_overview_show_hybrid_aimi_pulse,
        defaultedBySM = true
    ),
    /**
     * AIMI dashboard: true shows the extended metrics (TIR bar, AIMI insights, adaptation card), false the
     * compact row (steps, IOB, heart rate, TBR). Switched from the dashboard itself. No [defaultedBySM]: in
     * simple mode the stored value would then be ignored, as on `dev_OAPSAIMI`.
     */
    OverviewDashboardExtendedMetrics(
        "overview_dashboard_extended_metrics", false,
        KeysStrings.pref_title_overview_dashboard_extended_metrics,
        KeysStrings.pref_summary_overview_dashboard_extended_metrics
    ),
    OApsAIMIMLtraining("key_enable_ML_training", false, title = KeysStrings.pref_title_oaps_aimi_m_ltraining),
    OApsAIMISmbTrainingRelaxedFilter(
        "aimi_smb_training_relaxed_filter", true,
        title = KeysStrings.pref_title_aimi_smb_training_relaxed_filter,
        summary = KeysStrings.pref_summary_aimi_smb_training_relaxed_filter,
    ),
    OApsAIMIEnableStepsFromWatch("count_steps_watch", false, title = KeysStrings.pref_title_oaps_aimi_enable_steps_from_watch),
    OApsAIMIpregnancy("key_use_AimiPregnancy",false, title = KeysStrings.pref_title_oaps_aimi_pregnancy),
    OApsAIMInight("OApsAIMI_Enable_night",false, title = KeysStrings.pref_title_oaps_aimi_night),
    OApsAIMIhoneymoon("key_use_Aimi_honeymoon",false, title = KeysStrings.pref_title_oaps_aimi_honeymoon),
    OApsAIMIT3cAdaptiveBasalEnabled("key_use_aimi_t3c_adaptive_basal", true, title = KeysStrings.pref_title_oaps_aimi_t3c_adaptive_basal_enabled),
    /** T3C basal-first: let the physiological tree (risk gate) + activity belief shape the BASAL aggressiveness.
     *  Raises the aggressiveness ceiling toward the configured value only when the tree says risk is LOW/MODERATE
     *  and BG is clearly high; reduces (bounded) on exertion. Never enables SMB. Fail-safe when tree unavailable. */
    OApsAIMIT3cPhysioInformedEnabled("key_aimi_t3c_physio_informed", true, title = KeysStrings.pref_title_oaps_aimi_t3c_physio_informed_enabled),
    OApsAIMIautoDriveActive(key = "key_use_aimi_autodrive_active", defaultValue = true, title = KeysStrings.pref_title_oaps_aimi_auto_drive_active),
    /**
     * Opt-in: on an aggressive rise, let Autodrive V3 deliver at least the user-defined prebolus
     * amount ([DoubleKey.OApsAIMIautodrivePrebolus] / [DoubleKey.OApsAIMIautodrivesmallPrebolus]),
     * as a floor on top of the model SMB. Always re-bounded by V3 safety (post-hypo, maxSMB, IOB,
     * correction aggression). Absorbs the former classic-autodrive aggressive-rise SMB.
     */
    /**
     * Opt-in: propose a conventional correction when the producer of the tick has no opinion and
     * glucose is above 180 mg/dL. See `HyperFallbackCorrection`.
     *
     * Off by default. With the key off the proposal is still computed and exported, so its size can
     * be read from real data before anyone arms it.
     */
    OApsAIMIHyperFallbackCorrection(
        "key_aimi_hyper_fallback_correction", false,
        title = KeysStrings.pref_title_oaps_aimi_hyper_fallback_correction,
        summary = KeysStrings.pref_summary_oaps_aimi_hyper_fallback_correction,
    ),
    /**
     * Opt-in: while a stress signature holds, forbid the commanded insulin sensitivity from falling
     * under the profile sensitivity of this time of day.
     *
     * The signature is heart rate at least 20 bpm over resting, fewer than 100 steps in the last
     * 15 min, held without a break for at least 10 min. It is evaluated 24 hours a day, with no time
     * window. The gesture only ever **raises** the commanded sensitivity, which makes every prediction
     * attribute a larger effect to the insulin already on board, so it can only make a dose smaller.
     *
     * The verdict is computed and exported on every tick even when this key is false, so the effect can
     * be measured before the gesture is armed. See `StressIsfFloor`. Default **false** (shadow /
     * observation), matching `origin/dev_OAPSAIMI` @ `f61474bb73`.
     */
    OApsAIMIStressIsfFloor(
        key = "key_aimi_stress_isf_floor",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_stress_isf_floor,
        summary = KeysStrings.pref_summary_aimi_stress_isf_floor,
    ),
    /**
     * Opt-in: spend a bounded budget of insulin as a basal floor once a meal has been **declared**.
     *
     * The person writes a note holding "anticip" with a duration; while that note is open and the
     * declaration still looks true, the basal is held at profile plus
     * `OApsAIMIAnticipBudgetU` spread over the 30-minute window of `AnticipationBasalFloor`. No
     * prebolus is attached, unlike the meal modes, and the target is not touched.
     *
     * ⚠️ This is the one AIMI gesture that **raises** a dose. It is bounded three ways — the budget,
     * the window, and the pump ceiling — it stands down under 80 mg/dL or on a fall of 3 mg/dL per
     * 5 min, and deleting the note ends it at once. Default OFF.
     */
    OApsAIMIAnticipBasalFloor(
        key = "key_aimi_anticip_basal_floor",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_anticip_basal_floor,
        summary = KeysStrings.pref_summary_aimi_anticip_basal_floor,
    ),
    /**
     * Opt-in: let a declared meal count as tree meal evidence.
     *
     * Separate from `OApsAIMIAnticipBasalFloor` on purpose. Tree meal evidence is one of the
     * disjuncts of the early release's `strongMealConfirmed` gate, so switching this on arms that
     * release on demand — a much wider effect than the basal floor. Two keys keep the two effects
     * measurable apart. Default OFF.
     */
    OApsAIMIAnticipMealEvidence(
        key = "key_aimi_anticip_meal_evidence",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_anticip_meal_evidence,
        summary = KeysStrings.pref_summary_aimi_anticip_meal_evidence,
    ),
    /**
     * Opt-in: refuse a **bolus** that repeats the ceiling dose during a fast rise.
     *
     * Refuses only when both conditions of `RiseCeilingGuard` hold: the bolus has come out exactly
     * at a configured ceiling for 3 ticks in a row, and glucose is rising by at least 8 mg/dL per
     * 5 min. The first doses of a rise are never touched, only the ones sent while the earlier ones
     * cannot yet be seen.
     *
     * Bolus channel only: the temporary basal command is untouched. The verdict is computed and
     * exported on every tick even when this key is false, so the effect can be measured before the
     * gesture is armed — the thresholds were chosen after seeing the data and still need a
     * measurement made in advance. Default **false** (shadow / observation), matching
     * `origin/dev_OAPSAIMI` @ `9a234151c7` (unchanged on tip `acdc2b118e` / `f61474bb73`).
     */
    OApsAIMIRiseCeilingGuard(
        key = "key_aimi_rise_ceiling_guard",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_rise_ceiling_guard,
        summary = KeysStrings.pref_summary_aimi_rise_ceiling_guard,
    ),
    /**
     * Opt-in: sensor-driven effort protection. Caps SMB when steps/HR indicate current or recent
     * physical effort, independent of any declared AIMI Context activity intent. Reduction-only
     * (fail-safe); never reduces under a stress posture. See docs/AIMI_ARCHITECTURE_MAP.md §11.
     */
    OApsAIMIEffortActivityProtection(
        key = "key_aimi_effort_activity_protection",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_effort_activity_protection,
        summary = KeysStrings.pref_summary_aimi_effort_activity_protection,
    ),
    /**
     * When Autodrive V3 applies a safe command, skip the legacy MPC/PI blender so V3 safety
     * (night cap, post-hypo, weight-aware limits) is not overwritten.
     */
    OApsAIMIautoDriveAuthoritative(
        key = "key_aimi_autodrive_v3_authoritative",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_autodrive_v3_authoritative,
        summary = KeysStrings.pref_summary_aimi_autodrive_v3_authoritative,
        dependency = OApsAIMIautoDriveActive,
    ),
    OApsAIMIwcycle(key = "key_use_Aimi_wcycle",defaultValue = false, title = KeysStrings.pref_title_oaps_aimi_wcycle),
    OApsAIMIWCycleShadow("key_use_Aimi_wcycle_shadow", false, title = KeysStrings.pref_title_oaps_aimi_w_cycle_shadow),
    OApsAIMIWCycleRequireConfirm("key_use_Aimi_wcycle_require_confirm", false, title = KeysStrings.pref_title_oaps_aimi_w_cycle_require_confirm),
    OApsAIMINightGrowthEnabled("key_oaps_aimi_ngr_enabled", false, title = KeysStrings.pref_title_oaps_aimi_night_growth_enabled),
    OApsAIMIPkpdEnabled("key_aimi_pkpd_enabled", false, title = KeysStrings.pref_title_oaps_aimi_pkpd_enabled),
    /**
     * TAP-G: blend the profile insulin peak with the learned PK/PD peak. Also the field off switch of
     * the causal context path for the peak: off = no causal peak shift (and no trajectory nudge).
     * Keep it a real key, not a constant.
     */
    OApsAIMIPeakGovernorEnabled(
        key = "key_aimi_peak_governor_enabled",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_peak_governor_enabled,
        summary = KeysStrings.pref_summary_aimi_peak_governor_enabled,
    ),
    /** Intelligence snapshot export in AIMI_Decisions.jsonl (intelligence_snapshot_v1). */
    OApsAIMIIntelligenceSnapshotExport("key_aimi_intelligence_snapshot_export", true, title = KeysStrings.pref_title_oaps_aimi_intelligence_snapshot_export),
    /**
     * TAP-D: blend profile DIA with learned structural DIA for effective runtime kinetics. Also the
     * field off switch of the causal context path for the DIA: off = no causal DIA shift. Keep it a
     * real key, not a constant.
     */
    OApsAIMIDiaGovernorEnabled(
        key = "key_aimi_dia_governor_enabled",
        defaultValue = true,
        title = KeysStrings.pref_title_oaps_aimi_dia_governor_enabled,
        summary = KeysStrings.pref_summary_oaps_aimi_dia_governor_enabled,
    ),
    /**
     * C1 shadow: log authority vs PKPD deltas without applying to dose path. It only acts while
     * [OApsAIMIPredictionAuthorityEnabled] is off (`shadowOnly = shadow && !enabled`), so the row is shown
     * only then: shown next to the enabled switch it read as "the authority is only a test".
     */
    OApsAIMIPredictionAuthorityShadow(
        key = "key_aimi_prediction_authority_shadow",
        defaultValue = true,
        title = KeysStrings.pref_title_oaps_aimi_prediction_authority_shadow,
        summary = KeysStrings.pref_summary_oaps_aimi_prediction_authority_shadow,
        visibility = ElementVisibility { !it.preferences.get(OApsAIMIPredictionAuthorityEnabled) },
    ),
    /** C1 prod: apply DecisionPredictionAuthority to eventualBG, predBGs, stacking, SafetyNet. Default ON (harmonized
     *  in production 2026-07-12): one authoritative, physio-enriched prediction feeds the tree/Harmonia/SMB/UI/safety.
     *  Fail-safe in PredictionAuthorityApplier falls back to raw PKPD if the authority terminal is invalid. */
    OApsAIMIPredictionAuthorityEnabled(
        key = "key_aimi_prediction_authority_enabled",
        defaultValue = true,
        dependency = OApsAIMIIntelligenceSnapshotExport,
        title = KeysStrings.pref_title_oaps_aimi_prediction_authority_enabled,
    ),
    /** Meal / hyper authority retention in a *suppressed* predictive-hypo (A1 + A1b). The
     *  predictive-hypo flag means the LGS halt was SUPPRESSED (BG rising / clearly hyper), not that a
     *  hypo is imminent — so the RBT authority gate must not deny correction in that state.
     *  A1: meal-rise bypass fires on strong meal corroboration even without `safety.mealRiseConfirmed`.
     *  A1b: "clear-hyper hold" keeps SOFT (not NONE) when BG is well above the hypo threshold and not
     *  falling hard. Both only soften HARD→SOFT (never grant HARD, never bypass real hypo); all
     *  downstream vetoes (sensor, post-hypo, false-meal, protective mode) still apply. Fail-safe: false
     *  → legacy behaviour. See docs/AIMI_HARMONIA_SMB_ARBITRATION.md and undeclared-meal 3-gate analysis. */
    OApsAIMIMealHyperBypassEnabled("key_aimi_meal_hyper_bypass_enabled", true, title = KeysStrings.pref_title_oaps_aimi_meal_hyper_bypass_enabled),
    /** Tree meal-rise front-loader — lets the physiological tree's deployed `NEED_MORE_INSULIN` intent
     *  RE-OPEN a `NONE` authority that a *soft-overridable* veto (`SENSOR_LOW` / `PREDICTIVE_HYPO` /
     *  `PHYSIO_CAP`) posted, so Harmonia can apply the early SMB lift on a corroborated meal rise
     *  instead of waiting for established hyper. Restores **SOFT only** (never HARD), and only when: a
     *  real meal is corroborated (mode/causal/latent/hypothesis), BG ≥ target+45, rising (Δ≥1.2) and
     *  NOT free-falling (shared `HyperInstalledDroppingExemption` predicate). Genuine hypo vetoes stay
     *  sovereign — never overrides `PRED_MISSING` / `CHAOS_BLOCK` / `POST_HYPO_BLOCK` / real low BG.
     *  ⚠️ Overrides the sensor-confidence safety gate → **default OFF (opt-in)**. Fail-safe: false →
     *  legacy behaviour. See docs/AIMI_HARMONIA_SMB_ARBITRATION.md §8. */
    OApsAIMITreeMealRiseFrontLoad(
        key = "key_aimi_tree_meal_rise_frontload",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_tree_meal_rise_frontload,
        summary = KeysStrings.pref_summary_aimi_tree_meal_rise_frontload,
    ),
    /** CGM-first sensor confidence (root fix): base `sensor_confidence` on the CGM SOURCE (a
     *  signal-quality proxy) instead of the wearable/health-context freshness snapshot. The legacy
     *  formula weighted the watch data at 70%, so CGM trust collapsed (~0.32) without a wearable and
     *  forced Harmonia/RBT authority to NONE all day even with a perfect CGM. When on, a native/filtered
     *  CGM is trusted and a null/unknown source stays cautious (SOFT-eligible) instead of blocking.
     *  Raises dosing authority → default OFF (opt-in). Fail-safe: false → legacy wearable-weighted
     *  formula. See memory sensor-confidence-gates-harmonia. */
    OApsAIMISensorConfidenceCgmFirst(
        key = "key_aimi_sensor_confidence_cgm_first",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_sensor_confidence_cgm_first,
        summary = KeysStrings.pref_summary_aimi_sensor_confidence_cgm_first,
    ),
    /** Meal-confirmed early release (MCER) — root fix for the carb-blind dose-governing floor. On an
     *  undeclared meal (COB=0) the dose-governing terminal (`predTerminalMgdl`) is the PKPD insulin-only
     *  floor, which predicts a phantom descent while the meal/UAM path is climbing; it structurally
     *  throttles the SMB cap (tube `minPred`), holds RBT authority at SOFT and lets the PKPD safety
     *  zero the SMB — so a confirmed meal runs uncorrected for hours. When on, once a meal is
     *  corroborated (mode/causal/UAM/tree) AND rising (Δ≥1.2, not free-falling) AND BG ≥ target+20, the
     *  floor is released toward the best/UAM path (`scenarioBest.pathMin`) so the loop can dose to the
     *  configured maxima early. It only ever RAISES the floor, never lowers it, and stays bounded by
     *  maxSMB/maxSMBHB/maxBasal/maxIOB downstream. Tail circuit-breaker: reverts to the insulin-only
     *  floor as soon as the post-peak tail risk appears — absorption phase `PEAK_CORRECTION` (NOT
     *  `LATE_FAT`, which is a late rise still needing insulin), IOB headroom consumed, or the rise
     *  breaks (Δ<0) — so it cannot set up a post-peak hypo. It is also self-limiting: the release
     *  target is the best/UAM path minimum, which still contains insulin action, so stacked IOB pulls
     *  that trough (and the cap) back down automatically. Genuine hypo
     *  stays sovereign: never engages under false-meal suppression or post-hypo delivery guard.
     *  ⚠️ Raises early dosing authority on the safety floor → **default OFF (opt-in)**. Fail-safe:
     *  false → legacy insulin-only floor. See memory release-authority-channel-mutex-deadend. */
    OApsAIMIMealConfirmedEarlyRelease(
        key = "key_aimi_meal_confirmed_early_release",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_meal_confirmed_early_release,
        summary = KeysStrings.pref_summary_aimi_meal_confirmed_early_release,
    ),
    /**
     * Lever 1 — hyper-installed dropping exemption: when BG ≫ target on a meal/deep-hyper
     * plateau, do not hard-zero SMB solely because the 5‑min delta is negative
     * (`droppingFast` / `droppingFastAtHigh` / `droppingVeryFast`). Projection-gated
     * (10‑min linear must stay above hypo+buffer); freefall delta below -15 still vetoes.
     * Fail-safe: false → legacy critical-safety behaviour.
     */
    OApsAIMIHyperDroppingExemptEnabled("key_aimi_hyper_dropping_exempt_enabled", true, title = KeysStrings.pref_title_oaps_aimi_hyper_dropping_exempt_enabled),
    OApsAIMIPkpdPragmaticReliefEnabled("key_aimi_pkpd_pragmatic_relief_enabled", true, title = KeysStrings.pref_title_oaps_aimi_pkpd_pragmatic_relief_enabled),
    /** When false, AIMI stops writing loop_blackbox_v1.jsonl only; hormonitor event/daily streams unchanged. */
    OApsAIMILoopBlackboxFileEnabled("key_aimi_loop_blackbox_file_enabled", true, title = KeysStrings.pref_title_oaps_aimi_loop_blackbox_file_enabled),
    /**
     * When true, AIMI determine_basal runs under a ReentrantLock so overlapping invocations cannot corrupt state.
     * Disable only for isolated tests/benchmarks that intentionally nest calls.
     */
    OApsAIMILoopExclusiveInvocationEnabled("key_aimi_loop_exclusive_invocation", true, title = KeysStrings.pref_title_oaps_aimi_loop_exclusive_invocation_enabled),
    /**
     * When true, runs the AIMI vs OpenAPS SMB counterfactual comparator (extra SMB pass + CSV).
     * Default off to avoid cost on hot paths; enable for R&D or divergence analysis.
     */
    OApsAIMIAimiSmbComparatorEnabled("key_aimi_smb_comparator_enabled", false, title = KeysStrings.pref_title_oaps_aimi_aimi_smb_comparator_enabled),
    /** Plateau + meaningful IOB + falling prediction → throttle SMB, bias TBR, no Red Carpet restore. */
    OApsAIMIIobSurveillanceGuard("key_aimi_iob_surveillance_guard", true, title = KeysStrings.pref_title_oaps_aimi_iob_surveillance_guard),
    /** AIMI-local effective-IOB release: lets the maxIOB production gate compare against a hypo-governed partial
     *  release of the ledger→effective IOB gap (fast insulin → gate stops over-blocking corrections). Release-only,
     *  θ ≤ 0.5, retracts fully to the ledger on any hypo signal. See EffectiveIobReleaseAuthority. */
    OApsAIMIEffectiveIobReleaseEnabled("key_aimi_effective_iob_release_enabled", true, title = KeysStrings.pref_title_oaps_aimi_effective_iob_release_enabled),
    /**
     * When true, scenario projection + trajectory can lift Autodrive V3 SMB on credible hyper rise
     * (see docs/AIMI_HYPER_TRAJECTORY_RELEASE.md).
     */
    OApsAIMIHyperTrajectoryRelease(
        key = "key_aimi_hyper_trajectory_release",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_hyper_trajectory_release,
        summary = KeysStrings.pref_summary_aimi_hyper_trajectory_release,
        dependency = OApsAIMIautoDriveActive,
    ),
    OApsAIMIHyperTrajectoryReleaseAggressive(
        key = "key_aimi_hyper_trajectory_release_aggressive",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_hyper_trajectory_release_aggressive,
        summary = KeysStrings.pref_summary_aimi_hyper_trajectory_release_aggressive,
        dependency = OApsAIMIHyperTrajectoryRelease,
    ),
    /**
     * When on (requires autodrive active), RBT `DoseChannelResolution` drives SMB floor / Traj-Bridge suppression live.
     * The tree itself is always built, with its SHADOW_* leaves (the old shadow switch was removed on 2026-12-06).
     */
    OApsAIMIRecursiveBeliefAuthority(
        key = "key_aimi_recursive_belief_authority",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_recursive_belief_authority,
        summary = KeysStrings.pref_summary_aimi_recursive_belief_authority,
        dependency = OApsAIMIautoDriveActive,
    ),
    /**
     * Runs one telemetry retention pass now, then turns itself off again.
     *
     * The daily pass is scheduled by `AimiRetentionWorker` on Android and by
     * `IosRetentionScheduler` on iOS. The iOS one asks the system for a `BGProcessingTask`, and iOS
     * is free to never run it - on a device that keeps a Bluetooth link alive it may never fire at
     * all, which is how a decision journal reached 511 MB with no archive ever written. This switch
     * is the hand crank for that case.
     *
     * It is not a setting: nothing reads it as state, and the pass clears it as soon as it starts.
     *
     * It is exported with every other key, because `BooleanKey` has no way to say otherwise. That is
     * accepted rather than unnoticed: the switch is off again within a second of being turned on, so
     * an export almost always carries `false`, and the worst an import can do is one extra tidy-up,
     * which is safe to repeat.
     */
    OApsAIMIRetentionRunNow(
        key = "key_aimi_retention_run_now",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_retention_run_now,
        summary = KeysStrings.pref_summary_aimi_retention_run_now,
    ),
    OApsAIMIRecursiveBeliefWavelet(
        key = "key_aimi_recursive_belief_wavelet",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_recursive_belief_wavelet,
        summary = KeysStrings.pref_summary_aimi_recursive_belief_wavelet,
        dependency = OApsAIMIautoDriveActive,
    ),
    /**
     * Trajectory-informed bounded tweak to DynISF (AutoISF-style CGM geometry). Requires dynamic sensitivity.
     * Default off: enable after monitoring shadow logs.
     */
    OApsAIMIDynIsfTrajectoryTuningEnabled(
        key = "aimi_dyn_isf_trajectory_tuning_enabled",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_dyn_isf_trajectory_tuning,
        summary = KeysStrings.pref_summary_aimi_dyn_isf_trajectory_tuning,
        dependency = ApsUseDynamicSensitivity,
    ),
    /**
     * When trajectory tuning is enabled: log the would-be ISF multiplier but do not apply it.
     * Default on for safe rollout; set false to apply the bounded adjustment.
     */
    OApsAIMIDynIsfTrajectoryShadowOnly(
        key = "aimi_dyn_isf_trajectory_shadow_only",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_dyn_isf_trajectory_shadow,
        summary = KeysStrings.pref_summary_aimi_dyn_isf_trajectory_shadow,
        dependency = OApsAIMIDynIsfTrajectoryTuningEnabled,
    ),
    OApsAIMIUnifiedReactivityEnabled("key_use_unified_reactivity", true, title = KeysStrings.pref_title_oaps_aimi_unified_reactivity_enabled), // 🎯 NEW: Enable UnifiedReactivityLearner
    AimiAuditorEnabled("aimi_auditor_enabled", false, title = KeysStrings.pref_title_aimi_auditor_enabled), // 🧠 AI Decision Auditor
    /**
     * Opt-in: let the AI auditor move the ISF and the glucose target by at most 15 %, up or down.
     *
     * The factor comes from a separate LLM request made after each external audit. Kotlin checks
     * every number the LLM quotes against the last 30 minutes, refuses more insulin in any
     * low-glucose context, keeps the ISF above its profile floor, and caps ISF + target together at
     * the effect of a single 15 % change. A factor for more insulin lives 15 minutes, a factor for
     * less insulin 30 minutes. All dose limits still apply after it.
     *
     * With this key off nothing changes: the auditor gets the fields it has always been sent, and
     * the ISF and target levels of every tick are written to AIMI_Decisions.jsonl
     * (`adjustments.auditor_profile_factors`) for study only.
     */
    OApsAIMIAuditorProfileFactors(
        key = "key_aimi_auditor_profile_factors",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_auditor_profile_factors,
        summary = KeysStrings.pref_summary_aimi_auditor_profile_factors,
        dependency = AimiAuditorEnabled,
    ),
    /**
     * Opt-in: a button on the AIMI report asks the AI provider of the AI settings for an interpretation of the report.
     *
     * Nothing is sent unless the user presses the button. What is sent is the aggregated numbers of the report only
     * (`ReportLlmInput`): no dates, no age, no weight, no names, no notes. The answer is shown only after checks of its
     * numbers and of treatment advice. It never reaches the loop: it changes no dose and no setting.
     */
    OApsAIMIReportAiInterpretation(
        key = "key_aimi_report_ai_interpretation",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_report_ai_interpretation,
        summary = KeysStrings.pref_summary_aimi_report_ai_interpretation,
    ),
    /**
     * Opt-in, apart from [OApsAIMIReportAiInterpretation]: the AI reading of the report also gets the numbers per
     * menstrual cycle phase and per inflammatory or thyroid condition status. Off by default. Never a date or the start
     * of a cycle. The screen and the PDF always show these numbers; this key is only about what is sent to the AI. Set
     * from a check box on the AI card of the report. Read only by the report: it changes no dose and no setting.
     */
    OApsAIMIReportAiConditions(
        key = "key_aimi_report_ai_conditions",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_report_ai_conditions,
        summary = KeysStrings.pref_summary_aimi_report_ai_conditions,
        dependency = OApsAIMIReportAiInterpretation,
    ),
    OApsAIMITrajectoryGuardEnabled("key_aimi_trajectory_guard_enabled", false, title = KeysStrings.pref_title_oaps_aimi_trajectory_guard_enabled), // 🌀 Phase-Space Trajectory Control
    OApsAIMIContextEnabled("key_aimi_context_enabled", false, title = KeysStrings.pref_title_oaps_aimi_context_enabled), // 🎯 Context Module
    // 🩸 Anti-whiplash: limit upward basal rate-of-change per tick
    OApsAIMIBasalSlewLimitEnabled(
        "key_aimi_basal_slew_limit", true,
        title = KeysStrings.pref_title_aimi_basal_slew_limit,
        summary = KeysStrings.pref_summary_aimi_basal_slew_limit,
    ),
    // 🩸 pkpd hybrid/eventual: EGP reversion off the absorbing 39 floor
    OApsAIMIPkpdEndogenousReversion(
        "key_aimi_pkpd_endo_reversion", true,
        title = KeysStrings.pref_title_aimi_pkpd_endo_reversion,
        summary = KeysStrings.pref_summary_aimi_pkpd_endo_reversion,
    ),
    /** 🩸 pkpd hyper-reversion (root fix, undeclared-meal false-hypo): when BG is clearly hyper (≥160),
     *  let the EGP reversion lift the insulin-only path off the absorbing 39 floor even while insulin is
     *  still active — otherwise, with high IOB + long learned DIA, the path never reverts and predicts a
     *  false hypo at BG ~200 (COB=0). Guard A (baseline ≤ 80 ≤ currentBG) and Guard B (falling-hard
     *  suspend) stay in force, so it never predicts a rise and never touches euglycemic/low BG.
     *  Fail-safe: false → legacy EGP behaviour. Requires [OApsAIMIPkpdEndogenousReversion]. */
    OApsAIMIPkpdHyperReversion(
        key = "key_aimi_pkpd_hyper_reversion",
        defaultValue = true,
        dependency = OApsAIMIPkpdEndogenousReversion,
        title = KeysStrings.pref_title_oaps_aimi_pkpd_hyper_reversion,
        summary = KeysStrings.pref_summary_oaps_aimi_pkpd_hyper_reversion,
    ),
    /** 🩸 pkpd Guard B — stack-aware floor suspension (F1-B, opt-in). The hyper floor (BG ≥ 160) holds every
     *  prediction curve at ≥ 80; legacy Guard B only releases it on delta ≤ -3, ignoring IOB — so a large
     *  active stack keeps the basal whipsawing on CGM noise during a hyper descent. When ON, also suspend the
     *  floor once the stack can physiologically breach it (IOB×ISF > BG − floor) AND BG is no longer rising
     *  (delta < 0), letting the true low surface so the basal cuts and holds. Fail-safe: false → legacy
     *  delta-only Guard B. Requires [OApsAIMIPkpdHyperReversion]. */
    OApsAIMIPkpdStackAwareGuardB(
        key = "key_aimi_pkpd_stack_aware_guardb",
        defaultValue = false,
        dependency = OApsAIMIPkpdHyperReversion,
        title = KeysStrings.pref_title_oaps_aimi_pkpd_stack_aware_guard_b,
        summary = KeysStrings.pref_summary_oaps_aimi_pkpd_stack_aware_guard_b,
    ),
    /** Trial (2026-12, to remove if it does not help): during an FCL meal (< 120 min) the hybrid
     *  prediction momentum decays by 0.97 per 5 min instead of 0.85, because FCL gives the curve no meal
     *  size. Raises the eventual BG during FCL, so it can give more insulin. See `FclMealMomentum`. */
    OApsAIMIPkpdFclMealMomentum(
        key = "key_aimi_pkpd_fcl_meal_momentum",
        defaultValue = false,
        title = KeysStrings.pref_title_oaps_aimi_pkpd_fcl_meal_momentum,
        summary = KeysStrings.pref_summary_oaps_aimi_pkpd_fcl_meal_momentum,
    ),
    /** 🩸 pkpd DIA/peak learning gate read from the glucose curve (opt-in). The causal learning score
     *  rewards a confident meal guess, so on UAM days 65–77 % of the ticks that trained DIA/peak were
     *  inside a meal, where unannounced carbs make insulin look slower. When ON, learning needs no rise
     *  for 60 min, no rise now and no clear meal belief, and the causal score minimum drops to 0.30.
     *  Learning gets rarer, never faster. Off: legacy score gate; the curve verdict is still exported
     *  as a shadow (`dia_curve_gate_would_block`). See `PkpdLearningWindowGate`. */
    OApsAIMIPkpdCurveLearningGate(
        key = "key_aimi_pkpd_curve_learning_gate",
        defaultValue = false,
        title = TextRef.Literal("Learn insulin timing only on quiet glucose"),
    ),
    /** 🛡️ Basal-channel safety guards (lot 3, opt-in). Two authority leaks let the automatic basal channel
     *  dose while the SMB channel was deliberately held back:
     *  1. the basal-first mutex only asks "was an SMB requested?", so an SMB **zeroed by a safety rule**
     *     (`isCriticalSafetyCondition`, `HypoRecovery` context) *unlocks* the T3C/Harmonia basal-first
     *     production channels instead of blocking them;
     *  2. when those channels own the rate they force the adaptive multiplier to 1.0, discarding the
     *     learners' protective reduction — the only damper that was still binding.
     *  When ON, a safety-zeroed SMB blocks those channels, and their rate keeps any learner reduction
     *  (`min(adaptiveMult, 1.0)`; amplifications above 1.0 are still discarded, so the rate can only be
     *  lower than today, never higher). Does not touch the manual meal modes, whose TBR stays the
     *  user-configured `DoubleKey.meal_modes_MaxBasal` setpoint.
     *  Default ON: on in production, can be turned off. */
    OApsAIMIBasalChannelSafetyGuards(
        "key_aimi_basal_channel_safety_guards", true,
        title = KeysStrings.pref_title_aimi_basal_channel_safety_guards,
        summary = KeysStrings.pref_summary_aimi_basal_channel_safety_guards,
    ),
    /** 🔒 Invariants terminaux du canal basal (lot 2, opt-in). Les protections du TBR étaient posées en
     *  amont de multiplicateurs pouvant élever le taux ×10 (`DynamicBasalController`, `AdaptiveBasal`,
     *  ampli endocrine) : un plafond placé avant un multiplicateur ne borne pas la valeur finale. Quand ON,
     *  trois invariants s'évaluent **après le dernier multiplicateur**, juste avant l'écriture du taux —
     *  prédiction sous la cible, verrou post-hypo, IOB négatif sans montée — chacun en réduction seule
     *  (`coerceAtMost` au basal profil). Les modes repas manuels sont exempts. Défaut ON : actif en production,
     *  désactivable si besoin ; chaque verdict est exporté dans `adjustments.basal_terminal`. */
    /** 🎯 Contrôleur basal en erreur projetée (lot 1). Le couple (P, D) historique combinait un gain de
     *  0,05 par mg/dL d'écart avec un gain de 1,8 par mg/dL/5min de pente — un rapport de 36:1 qui rendait
     *  le terme proportionnel incapable de freiner le terme dérivé : le moteur demandait 5 à 8× le basal
     *  profil alors que la glycémie était sous la cible. Quand ON, la glycémie est projetée sur l'horizon
     *  d'action de l'insuline et un **seul** écart est mesuré ; le gain dérivé devient `gain_P × horizon`.
     *  À glycémie stable le résultat est inchangé. Default ON: on in production. */
    OApsAIMIBasalProjectedError(
        "key_aimi_basal_projected_error", true,
        title = KeysStrings.pref_title_aimi_basal_projected_error,
        summary = KeysStrings.pref_summary_aimi_basal_projected_error,
    ),
    /**
     * Dynamic basal: hold the rate at the profile basal while the engine's own prediction of this
     * tick ends under target and the controller asks for more than 2x the profile basal.
     *
     * The dynamic basal controller reads glucose and speed only, so the prediction the same tick had
     * already computed never reached the part that sets the dose. Read from a device log on
     * 2026-12-25: `eventualBG 88, targetBG 96` with a multiplier of 5.13, which the ceiling turned
     * into 4.00 U/h, and a low followed ninety minutes later.
     *
     * This is a consistency rule, not a forecast rule: it refuses a tick that contradicts itself,
     * and does NOT assume the prediction is right. Measured over 18 h and 91 ticks that commanded a
     * rate: arms on 22 %, removes 1.86 U of 20.26 U. Not measured: whether it reduces lows. With the
     * key off the controller still reports what it would do. See
     * `DynamicBasalController.predictionContradictionCap`.
     */
    /**
     * Adaptive basal: the pull back to a neutral multiplier only acts upward, never downward.
     *
     * `BasalLearner.converge` moves a multiplier toward 1.0 by 0.02 on every update, in both
     * directions. Every upward step the learner can make is smaller than that - short
     * `0.75 + 0.25 x 1.05 = 1.0125`, medium `0.85 + 0.15 x 1.12 = 1.018` - so a value above 1.0 is
     * pulled straight back and the gradual path can never raise the basal above the profile. Its own
     * KDoc says it was added so that a cut made after a low would not last for ever, which is a rule
     * about coming back UP; holding the ceiling down is a side effect.
     *
     * Measured on a 44.9-day corpus with the real learner: the applied multiplier rises from 0.950 to
     * 0.993 (+4.56 %), ticks above the profile basal go from 9 % to 41 %, and on 18 289 samples the
     * change NEVER lowers a multiplier. Not measured: any effect on glucose. Default on, decided by
     * the owner after seeing those numbers. See `BasalLearner.oneSidedConverge`.
     */
    OApsAIMIBasalConvergeOneSided(
        "key_aimi_basal_converge_one_sided", true,
        title = KeysStrings.pref_title_aimi_basal_converge_one_sided,
        summary = KeysStrings.pref_summary_aimi_basal_converge_one_sided,
    ),
    OApsAIMIBasalPredictionBrake(
        "key_aimi_basal_prediction_brake", true,
        title = KeysStrings.pref_title_aimi_basal_prediction_brake,
        summary = KeysStrings.pref_summary_aimi_basal_prediction_brake,
    ),
    /** 🩸 Dynamic basal: no up-multiplier (held at ×1.0) when IOB × ISF ≥ BG − 70, never during a declared meal.
     *  Field data 2026-09-01..10-15: multiplier > ×1.05 with that stack → 23 % lows within 3 h vs 3 %.
     *  ON by default; exported in `dynamic_basal_stack_cap`. See `DynamicBasalStackCap`. */
    OApsAIMIDynamicBasalStackCap(
        "key_aimi_dynamic_basal_stack_cap", true,
        title = KeysStrings.pref_title_aimi_dynamic_basal_stack_cap,
        summary = KeysStrings.pref_summary_aimi_dynamic_basal_stack_cap,
    ),

    /** 🩸 Forced early-meal TBR: give the meal-onset detector a real predicted delta instead of the same
     *  5-min delta twice, so one noisy step cannot trigger it alone. Undeclared meals only. ON by default. */
    OApsAIMIForcedTbrRealPredDelta(
        "key_aimi_forced_tbr_real_pred_delta", true,
        title = KeysStrings.pref_title_aimi_forced_tbr_real_pred_delta,
        summary = KeysStrings.pref_summary_aimi_forced_tbr_real_pred_delta,
    ),
    /** 🩸 Same stack rule as [OApsAIMIDynamicBasalStackCap], on the final rate at the end of setTempBasal:
     *  back to the profile basal when IOB × ISF ≥ BG − 70, outside a declared meal. OFF by default (shadow):
     *  on 2026-09-02..10-20 it marks risk (lows 28 % vs 13 %) but does not discriminate (1.34). See `BasalStackTerminalCap`. */
    OApsAIMIBasalStackTerminalCap(
        "key_aimi_basal_stack_terminal_cap", false,
        title = KeysStrings.pref_title_aimi_basal_stack_terminal_cap,
        summary = KeysStrings.pref_summary_aimi_basal_stack_terminal_cap,
    ),
    /** 🩸 Basal engine rules with no limit of their own: bound to profile × one glucose factor (0.5–5),
     *  above 120 mg/dL only, and only downwards. OFF by default (shadow). `EngineHyperRateBound` holds
     *  the list of the branches it is wired to, and of the ones left out with the reason for each. */
    OApsAIMIEngineHyperRateBound(
        "key_aimi_engine_hyper_rate_bound", false,
        title = KeysStrings.pref_title_aimi_engine_hyper_rate_bound,
        summary = KeysStrings.pref_summary_aimi_engine_hyper_rate_bound,
    ),
    OApsAIMIBasalTerminalInvariants(
        "key_aimi_basal_terminal_invariants", true,
        title = KeysStrings.pref_title_aimi_basal_terminal_invariants,
        summary = KeysStrings.pref_summary_aimi_basal_terminal_invariants,
    ),
    /**
     * Let the Traj-Bridge basal reduction survive the basal schedule (opt-in, off by default).
     *
     * The trajectory safety bridge asks for a lower basal rate, but the basal schedule runs after it
     * and writes its own rate over the request. Measured on 2026-10-02: the bridge asked 0.13 U/h and
     * the pump got 4.84 U/h; 30 of 34 bridge ticks ended far above the request.
     *
     * When ON, the request is applied again at the last point where the rate can still be bound,
     * just before the terminal invariants, and only as `min(scheduled, request)`. It can only lower
     * the rate, never raise it, and it does nothing on a tick where the bridge did not fire.
     * When OFF, the behaviour is exactly as before; the request is still written to
     * `AIMI_Decisions.jsonl` (`adjustments.traj_bridge`) so the effect can be counted first.
     */
    OApsAIMITrajBridgeBasalSurvives(
        "key_aimi_traj_bridge_basal_survives", false,
        title = KeysStrings.pref_title_aimi_traj_bridge_basal_survives,
        summary = KeysStrings.pref_summary_aimi_traj_bridge_basal_survives,
    ),
    OApsAIMIContextLLMEnabled("key_aimi_context_llm_enabled", false, title = KeysStrings.pref_title_oaps_aimi_context_llm_enabled), // 🤖 LLM-powered context parsing
    OApsAIMIT3cBrittleMode("key_aimi_t3c_brittle_mode", false, title = KeysStrings.pref_title_oaps_aimi_t3c_brittle_mode),
    /**
     * T3C: fuse Autodrive V3 TBR demand into the brittle PI basal (basal-only).
     * SMB from Autodrive is stripped (optionally converted to a bounded TBR boost). Tree unlocks ceiling + ramp.
     * Depends on T3C brittle mode. Never enables pump SMB.
     */
    OApsAIMIT3cAutodriveBasalAuthority(
        key = "key_aimi_t3c_autodrive_basal_authority",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_t3c_autodrive_basal_authority,
        summary = KeysStrings.pref_summary_aimi_t3c_autodrive_basal_authority,
        dependency = OApsAIMIT3cBrittleMode,
    ),
    /**
     * T3C: hyper basal floor. When BG has stayed at/above the hyper level (160 mg/dL) for a sustained
     * window (20 min), hold the basal at the user's configured Max basal (profile max_basal) instead of
     * letting CGM noise collapse it to zero. Basal-only (TBR). Releases automatically when BG falls back
     * below the level. Depends on T3C brittle mode. On by default (opt-out) — gated behind T3C brittle mode
     * plus a sustained-dwell requirement, so a single CGM noise spike cannot trigger it.
     */
    OApsAIMIT3cHyperBasalFloor(
        key = "key_aimi_t3c_hyper_basal_floor",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_t3c_hyper_basal_floor,
        summary = KeysStrings.pref_summary_aimi_t3c_hyper_basal_floor,
        dependency = OApsAIMIT3cBrittleMode,
    ),
    /**
     * T3C Safety Guard 2 (resistance to sensitivity transition): after glucose stayed high and stable
     * for more than 20 minutes, cut the T3C basal as soon as glucose starts to fall (to zero at
     * -1.2 mg/dL per 5 min). Off by default: it never acted before its input was wired (2026-11), so
     * it runs in shadow first. With the key off the decision log (`AIMI_Decisions.jsonl`, block
     * `adjustments.t3c_guard2`) still records what it would do (`would_fire`, `would_mult`).
     * Depends on T3C brittle mode.
     */
    OApsAIMIT3cTransitionGuard(
        key = "key_aimi_t3c_transition_guard",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_t3c_transition_guard,
        summary = KeysStrings.pref_summary_aimi_t3c_transition_guard,
        dependency = OApsAIMIT3cBrittleMode,
    ),
    /** Cystic fibrosis-related diabetes (CFRD) adaptations in T3C mode:
     *  higher LGS safety floor, COB absorption delay, exacerbation support.
     *  Default ON: T3C brittle is the intended basal-only path for CFRD; prefs are visible under T3C. */
    OApsAIMIT3cCfrdMode(
        key = "key_aimi_t3c_cfrd_mode",
        defaultValue = true,
        title = KeysStrings.pref_title_aimi_t3c_cfrd_mode,
        summary = KeysStrings.pref_summary_aimi_t3c_cfrd_mode,
        dependency = OApsAIMIT3cBrittleMode,
    ),
    /** CFRD manual exacerbation flag: raises the T3C aggressiveness ceiling during
     *  active pulmonary exacerbations or corticosteroid (steroid) treatment. */
    OApsAIMIT3cCfrdExacerbationMode(
        key = "key_aimi_t3c_cfrd_exacerbation",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_t3c_cfrd_exacerbation,
        summary = KeysStrings.pref_summary_aimi_t3c_cfrd_exacerbation,
        dependency = OApsAIMIT3cCfrdMode,
    ),
    /** Undeclared-meal COB estimation: derives a bounded virtual COB (grams) from the glucose
     *  appearance rate, BG dynamics, weight/TDD ceiling and rest/activity context, then injects it
     *  into the prediction path so basal (TBR) anticipates a meal that was not declared. TBR-only:
     *  it never adds autonomous SMB, and is muted by exercise / hypo / exacerbation / false-meal
     *  suppression. Off by default. */
    OApsAIMIUndeclaredCobEnabled(
        "key_aimi_undeclared_cob_enabled", false,
        title = KeysStrings.pref_title_aimi_undeclared_cob,
        summary = KeysStrings.pref_summary_aimi_undeclared_cob,
    ),
    // 🦋 Thyroid / Basedow Module (MTR)
    OApsAIMIThyroidEnabled("key_aimi_thyroid_enabled", false, title = KeysStrings.pref_title_oaps_aimi_thyroid_enabled),
    OApsAIMIThyroidLogVerbosity("key_aimi_thyroid_debug", false, title = KeysStrings.pref_title_oaps_aimi_thyroid_log_verbosity),
    // 🏥 AIMI Physiological Assistant (MTR) — vitals multipliers / assistant extras only.
    // Does NOT gate PhysiologicalTree / Harmonia (cascade native always-on since 2026-07-18).
    AimiPhysioAssistantEnable("aimi_physio_assistant_enable", false, title = KeysStrings.pref_title_aimi_physio_assistant_enable),
    /** Off: AIMI ignores sleep data everywhere (physio run, live snapshot, stored context). See `PhysioDataSwitches`. */
    AimiPhysioSleepDataEnable(
        "aimi_physio_sleep_enable", true,
        title = KeysStrings.pref_title_aimi_physio_sleep_data_enable,
        summary = KeysStrings.pref_summary_aimi_physio_sleep_data_enable,
    ),
    /** Off: AIMI ignores heart rate variability everywhere. See `PhysioDataSwitches`. */
    AimiPhysioHRVDataEnable(
        "aimi_physio_hrv_enable", true,
        title = KeysStrings.pref_title_aimi_physio_hrv_data_enable,
        summary = KeysStrings.pref_summary_aimi_physio_hrv_data_enable,
    ),
    /**
     * On: after a night whose heart rate is clearly above the usual night, the short-term part of the
     * reactivity learner weighs more for the day, so AIMI follows the glucose more closely, up or down.
     * Off: the night heart rate is shown and logged only. See `NocturnalHeartRate`.
     */
    AimiPhysioNightHrEnable(
        "aimi_physio_night_hr_enable", true,
        title = KeysStrings.pref_title_aimi_physio_night_hr_enable,
        summary = KeysStrings.pref_summary_aimi_physio_night_hr_enable,
    ),
    AimiPhysioLLMAnalysisEnable("aimi_physio_llm_enable", false, title = KeysStrings.pref_title_aimi_physio_llm_analysis_enable),

    /**
     * Build the HRV baseline from one value per night instead of one per pipeline run.
     *
     * The pipeline runs every 15 minutes while HRV itself arrives a few times a night, so counting
     * runs collapses the spread, and `HrvDepression` divides by that spread to reach an insulin
     * multiplier. Off by default: the night path is newer and has not been measured on real days yet.
     */
    AimiHrvBaselinePerNight("aimi_hrv_baseline_per_night", false, title = KeysStrings.pref_title_aimi_hrv_baseline_per_night),

    /**
     * Record the inputs and the result of each loop tick to files, for comparing two runs of the engine.
     *
     * Used to check that the iPhone and the Android phone make the same decisions. Expert only. It writes
     * files and changes no dosing. The recorder stops by itself after a fixed number of ticks. The Android
     * app follows this switch at every tick, so a change needs no restart.
     */
    AimiParityCaptureEnable("aimi_parity_capture_enable", false, title = KeysStrings.pref_title_aimi_parity_capture_enable),

    /** Sync step counts from the phone's own sensor. */
    AimiPhoneStepsSyncEnable("aimi_phone_steps_sync_enable", true, title = KeysStrings.pref_title_aimi_phone_steps_sync_enable),

    /** Sync step counts from Health Connect. */
    AimiHealthConnectStepsEnable("aimi_health_connect_steps_enable", true, title = KeysStrings.pref_title_aimi_health_connect_steps_enable),
    // 🌸 Endometriosis & Cycle Management (MTR)
    AimiEndometriosisEnable("aimi_endo_enable", false, title = KeysStrings.pref_title_aimi_endometriosis_enable),
    /** Ends by itself after [IntKey.AimiEndometriosisFlareDuration] hours (`EndometriosisFlareClock`). */
    AimiEndometriosisPainFlare(
        "aimi_endo_flare", false,
        title = KeysStrings.pref_title_aimi_endometriosis_pain_flare,
        summary = KeysStrings.pref_summary_aimi_endometriosis_pain_flare,
    ),
    OApsAIMIMealAdvisorTrigger("aimi_meal_advisor_trigger", false, title = KeysStrings.pref_title_oaps_aimi_meal_advisor_trigger), // Trigger for one-shot MAX-SMB bypass
    // 🌀 Adaptive Kernel Bank (Cosine Gate)
    AimiCosineGateEnabled("aimi_cosine_gate_enabled", true, title = KeysStrings.pref_title_aimi_cosine_gate_enabled),
    // Emergency SOS (Hypo) — SMS-only advanced manager
    AimiEmergencySosEnable(
        key = "aimi_emergency_sos_enable",
        defaultValue = false,
        title = KeysStrings.pref_title_aimi_sos_enable,
        summary = KeysStrings.pref_summary_aimi_sos_enable,
    ),
    /** On-device MLP risk models for AIMI Advisor (OREF features); trains when Advisor runs if enough rows. */
    OApsAIMIAdvisorPersonalOrefMl(
        "key_aimi_advisor_personal_oref_ml",
        false,
        KeysStrings.pref_title_aimi_advisor_personal_oref_ml,
        KeysStrings.pref_summary_aimi_advisor_personal_oref_ml,
    ),
    /** When true, AI Coach prompt includes structured user-insight block from OREF (easier plain-language coaching). */
    OApsAIMIAdvisorLlmRichOref(
        "key_aimi_advisor_llm_rich_oref",
        true,
        KeysStrings.pref_title_aimi_advisor_llm_rich_oref,
        KeysStrings.pref_summary_aimi_advisor_llm_rich_oref,
    ),
    /** Transient Preference Overlay — temporary protection prefs (45 min). */
    OApsAIMITpoEnabled(
        "key_aimi_tpo_enabled",
        true,
        KeysStrings.pref_title_aimi_tpo_enabled,
        KeysStrings.pref_summary_aimi_tpo_enabled,
    ),
    /** Require LLM confirmation before TPO apply (when API key available). */
    OApsAIMITpoLlmConfirmEnabled(
        "key_aimi_tpo_llm_confirm_enabled",
        true,
        KeysStrings.pref_title_aimi_tpo_llm_confirm_enabled,
        KeysStrings.pref_summary_aimi_tpo_llm_confirm_enabled,
        dependency = OApsAIMITpoEnabled,
    ),
    /** Show notification when a TPO session starts (reserved for notification UX). */
    OApsAIMITpoNotifyOnApply(
        "key_aimi_tpo_notify_on_apply",
        true,
        KeysStrings.pref_title_aimi_tpo_notify_on_apply,
        KeysStrings.pref_summary_aimi_tpo_notify_on_apply,
        dependency = OApsAIMITpoEnabled,
    ),

    ;

}
