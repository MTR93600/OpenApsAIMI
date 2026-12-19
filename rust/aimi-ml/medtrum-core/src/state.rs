// Medtrum driver core - MTRDIAB
//! The pump state: what the driver knows about the pump and the patch, and how each answer and
//! each notification changes it.
//! Kotlin: `session/MedtrumSessionState.kt`, and the lines of the packet classes of
//! `comm/packets` that write into it.
//!
//! The Kotlin packet classes read a message and write into the state object as they go. Here
//! the two steps are apart: a reader of slices P2 to P4 gives a plain value, and one function
//! of [`State`] takes that value and changes the state. After that function the state holds
//! what the Kotlin state holds after the Kotlin packet class ran over the same message.
//!
//! No I/O, no clock, no callback:
//! - the time comes in as an argument ([`UnixMillis`], and the minute of the day in
//!   [`BasalContext`]);
//! - what Kotlin does through a callback or writes into its error log comes out as a list of
//!   [`Effect`] values, in the Kotlin order;
//! - what Kotlin gets back from a callback comes in as an argument (the length of a temporary
//!   basal in [`BasalContext`], and the `should_sync_pump_suspend` flag of
//!   [`State::apply_record`]).
//!
//! This module decides nothing. It copies the Kotlin rules as they are. Three of them, as
//! examples: a patch id that does not match is told as an effect and the values are stored all
//! the same; a sequence number can go down when a new patch is taken; `bolus_done` starts as
//! true.

use crate::cmd_basal::{BasalAnswer, BasalProfile, ProfileAnswer, TempBasalAnswer};
use crate::cmd_link::{authorize, AuthorizeAnswer, TimeAnswer};
use crate::cmd_patch::{ActivateAnswer, StopPatchAnswer};
use crate::command::{AnswerError, Expected, KotlinOutcome, Request, TimeZoneAck};
use crate::dose::{Minutes, Steps, StepsPerHour};
use crate::enums::{AlarmSet, AlarmState, BasalType, PumpState};
use crate::read::Message;
use crate::record::{get_record, Record, RecordAnswer, RecordIndex};
use crate::status::{parse_notification_for, NotificationError, StatusError, StatusFields, SynchronizeAnswer};
use crate::stored_profile::{ProfileCut, StoredProfile};
use crate::time::pump_seconds_to_unix_millis;
use core::num::NonZeroU16;

/// A moment in milliseconds since 1970. Kotlin: a `Long` from the clock or from
/// `convertPumpTimeToSystemTimeMillis`.
///
/// A type of its own, so that a moment cannot be given where a minute of the day, a length or
/// a pump time in seconds is wanted.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct UnixMillis(i64);

impl UnixMillis {
    /// A moment that the caller holds.
    pub const fn new(millis: i64) -> Self {
        Self(millis)
    }

    /// The milliseconds since 1970.
    #[must_use]
    pub const fn get(self) -> i64 {
        self.0
    }
}

/// The id of a patch as the pump state holds it. Kotlin: `patchId`, a `Long` where 0 means
/// "no patch".
///
/// The answer of activate gives 4 bytes, and Kotlin stores them as they come; every other
/// message holds 2 bytes. So this type holds 4 bytes. An id over 65535 is of no status and of
/// no record: with such an id the state refuses every basal field and every storage field, as
/// in Kotlin.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PatchId(u32);

impl PatchId {
    /// No patch. Kotlin: 0.
    pub const NONE: PatchId = PatchId(0);

    /// A patch id that the caller holds. 0 is "no patch".
    pub const fn new(id: u32) -> Self {
        Self(id)
    }

    /// The number. 0 is "no patch".
    #[must_use]
    pub const fn get(self) -> u32 {
        self.0
    }

    /// True for "no patch".
    #[must_use]
    pub const fn is_none(self) -> bool {
        self.0 == 0
    }

    /// The low 2 bytes, as [`crate::get_record`] takes them. Kotlin: `patchId.toByteArray(2)`.
    /// `None` when these 2 bytes are 0. Only for the get record command of the state: this is
    /// the plain cast that must not be used as the known patch id of a status reader.
    pub(crate) const fn low_two_bytes(self) -> Option<NonZeroU16> {
        NonZeroU16::new(self.0 as u16)
    }
}

/// The session token of a patch: the number that the phone made up when it activated the
/// patch, and that the pump wants in every authorize command. Kotlin: `patchSessionToken`, a
/// `Long` of which 4 bytes are sent.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SessionToken(u32);

impl SessionToken {
    /// A session token that the caller holds.
    pub const fn new(token: u32) -> Self {
        Self(token)
    }

    /// The number.
    #[must_use]
    pub const fn get(self) -> u32 {
        self.0
    }
}

/// What a basal status update needs from outside the state.
///
/// Kotlin `handleBasalStatusUpdate` asks its clock for the minute of the day, reads the rate
/// of the basal profile at that minute, hands the new basal to the history of the app
/// (`recordSync.syncBasalStatus`) and stores what the history gives back as
/// `lastBasalDuration`. Here both come in:
/// - `minute_of_day`: the minutes after local midnight now;
/// - `duration_minutes`: what the history of the caller gives for the basal of this update
///   (the length of the temporary basal, 0 when none was started). It is stored as it is, and
///   only when the update tells a basal. A caller that knows the length only after it saw the
///   [`Effect::BasalStatus`] of the update gives 0 here and then calls
///   [`State::set_last_basal_duration`].
///
/// This is an open point for the session slice: nothing here forces that second call. A caller
/// that gives 0 and forgets it leaves a length of 0 in the state.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalContext {
    /// The minutes after local midnight now. Kotlin: `clock.minuteOfDay(clock.nowMillis())`.
    pub minute_of_day: Minutes,
    /// Kotlin: the return value of `recordSync.syncBasalStatus`.
    pub duration_minutes: i32,
}

/// The basal that an update told, for the history of the caller.
/// Kotlin: the arguments of `recordSync.syncBasalStatus`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalStatusSync {
    /// The kind of basal.
    pub basal_type: BasalType,
    /// The rate, in steps of 0.05 U/h.
    pub rate: StepsPerHour,
    /// The start of the basal.
    pub start_time: UnixMillis,
    /// The rate of the stored basal profile at the minute of the day of the update.
    /// Kotlin: `baseBasalRate`.
    pub base_rate: StepsPerHour,
}

/// One thing that the Kotlin code does outside its state during an update: a call of a
/// callback, or a line in its error log.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Effect {
    /// A bolus status was stored. Kotlin: `onBolusUpdate` is called.
    BolusUpdate,
    /// A basal status was stored. Kotlin: `recordSync.syncBasalStatus` is called, before the
    /// state is written.
    BasalStatus(BasalStatusSync),
    /// The basal status is of another patch than the stored one. Kotlin writes an error line
    /// ("PatchId in status update does not match current patchId!") and stores the values all
    /// the same.
    BasalOfOtherPatch { got: u16 },
    /// The answer of stop patch is of another patch than the stored one. Kotlin writes an
    /// error line and stores the values all the same.
    StopOfOtherPatch { got: u16 },
    /// The storage field of a status is of another patch than the stored one. The state reads
    /// a status with its own patch id and refuses such a field when it holds a patch, so this
    /// comes when the state holds no patch. Kotlin writes a warning ("We got wrong patch id!").
    StorageOfOtherPatch { got: u16 },
    /// A new patch was taken: its id, its start time and its sequence number were stored.
    /// Kotlin: `recordSync.syncNewPatch` is called.
    NewPatch { start_time: UnixMillis },
}

/// The most effects of one update: bolus, basal, basal of another patch, storage of another
/// patch, new patch.
pub const MAX_EFFECTS: usize = 5;

/// The effects of one update, in the order in which Kotlin does them.
#[must_use = "the effects tell what the caller must hand on"]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Effects {
    list: [Option<Effect>; MAX_EFFECTS],
    len: usize,
}

impl Effects {
    const fn none() -> Self {
        Self { list: [None; MAX_EFFECTS], len: 0 }
    }

    /// Adds one effect. No update has more than [`MAX_EFFECTS`]; one more would be dropped.
    fn push(&mut self, effect: Effect) {
        if let Some(slot) = self.list.get_mut(self.len) {
            *slot = Some(effect);
            self.len += 1;
        }
    }

    /// The number of effects.
    #[must_use]
    pub const fn len(&self) -> usize {
        self.len
    }

    /// True when the update did nothing outside the state.
    #[must_use]
    pub const fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// The effects, the first one first.
    pub fn iter(&self) -> impl Iterator<Item = Effect> + '_ {
        self.list.iter().flatten().copied()
    }
}

/// Why an update did not take a value.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ApplyError {
    /// The notification could not be read at all. Nothing was stored.
    Notification(NotificationError),
    /// The answer of synchronize was refused before its pump state was read. Nothing was
    /// stored.
    Answer(AnswerError),
    /// The status was refused when it was read. The pump state byte was stored, as in Kotlin;
    /// nothing else was.
    Status(StatusError),
    /// The update tells a basal, and the stored basal profile tells more entries than it
    /// holds. Kotlin throws; this crate returns this error. Nothing of the value was stored
    /// (for a notification and for the answer of synchronize: nothing but the pump state
    /// byte).
    ProfileCut,
}

impl ApplyError {
    /// True where the Kotlin code throws an exception; false where it gives `false`.
    #[must_use]
    pub fn kotlin_throws(self) -> bool {
        match self {
            ApplyError::Notification(_) => true,
            ApplyError::Answer(error) => error.kotlin_outcome() == KotlinOutcome::Throws,
            ApplyError::Status(error) => error.kotlin_throws(),
            ApplyError::ProfileCut => true,
        }
    }
}

impl From<ProfileCut> for ApplyError {
    fn from(_: ProfileCut) -> Self {
        ApplyError::ProfileCut
    }
}

/// The last bolus that a bolus record told. Kotlin: `lastBolusTime` and `lastBolusAmount`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LastBolus {
    /// The start of the bolus. `None` when no bolus is known.
    pub time: Option<UnixMillis>,
    /// The insulin that was given, in units. `None` when no bolus is known. It is a floating
    /// point number because a handover can bring any number; from a record it is
    /// `steps * 0.05`.
    pub units: Option<f64>,
}

/// The basal that the pump told last. Kotlin: the `lastBasal...` values.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LastBasal {
    /// The kind of basal. Kotlin: `lastBasalType`.
    pub basal_type: BasalType,
    /// The rate, in steps of 0.05 U/h. Kotlin: `lastBasalRate`, in U/h.
    pub rate: StepsPerHour,
    /// The sequence number. Kotlin: `lastBasalSequence`.
    pub sequence: RecordIndex,
    /// The patch id that came with it. Kotlin: `lastBasalPatchId`.
    pub patch_id: u16,
    /// The start. Kotlin: `lastBasalStartTime`.
    pub start_time: UnixMillis,
    /// Kotlin: `lastBasalDuration`. See [`BasalContext`].
    pub duration_minutes: i32,
}

/// The bolus progress that a status told last. Kotlin: `bolusProgressLastTimeStamp`,
/// `bolusAmountDelivered` and `bolusDone`.
///
/// These three values are written here by a bolus field of a status only. In Kotlin the
/// session writes them too when it sends a bolus (`MedtrumSession.setBolus` sets "done" to
/// false, the amount to 0 and the time to now), and it reads "done" to refuse a second bolus.
/// **This slice has no writer for the start of a bolus.** So `done` stays true after a bolus
/// command was sent, until the first status with a bolus field comes. The session slice must
/// add that writer. Until then nothing may use `done` to decide whether a bolus runs.
///
/// The other bolus values of the Kotlin state (the start time, the amount to give, "stopped",
/// the error text) are written by the session only and are not here.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BolusProgress {
    /// When the last bolus status came. 0 before the first one.
    pub last_time: UnixMillis,
    /// The insulin given so far.
    pub delivered: Steps,
    /// True when the pump told that the bolus is done. It is TRUE in a new state, as in
    /// Kotlin: "no bolus runs" and "the bolus is done" are one value there.
    pub done: bool,
}

/// What the driver knows about the pump and the patch. Kotlin: `MedtrumSessionState`, without
/// the user settings, the link state and the bolus values that the session writes.
///
/// A new state is the Kotlin one: all numbers 0, the profile is the one byte 0, the pump state
/// is `None`, no alarm, and [`BolusProgress::done`] is true.
///
/// Kotlin holds wider numbers in some places (an `Int` for a sequence number, a `Long` for a
/// patch id). Here each value has the size of what the pump sends.
#[must_use]
#[derive(Debug, Clone, PartialEq)]
pub struct State {
    serial: i64,
    device_type: u8,
    sw_version: Option<[u8; 3]>,
    patch_id: u32,
    session_token: u32,
    patch_start_time: i64,
    current_sequence: u16,
    synced_sequence: u16,
    basal_profile: StoredProfile,
    time_zone_offset_minutes: i32,
    pump_state: PumpState,
    patch_primed: bool,
    active_alarms: AlarmSet,
    pump_warning: AlarmState,
    prime_progress: u8,
    reservoir_steps: u16,
    battery_a_raw: u16,
    battery_b_raw: u16,
    last_bolus_time: Option<i64>,
    last_bolus_units: Option<f64>,
    last_basal_type: BasalType,
    last_basal_rate_steps: u16,
    last_basal_sequence: u16,
    last_basal_patch_id: u16,
    last_basal_start_time: i64,
    last_basal_duration_minutes: i32,
    last_stop_sequence: u16,
    last_stop_patch_id: u16,
    suspend_time: i64,
    patch_age: u32,
    last_time_from_pump: i64,
    bolus_last_time: i64,
    bolus_delivered_steps: u16,
    bolus_done: bool,
}

impl Default for State {
    fn default() -> Self {
        Self::new()
    }
}

impl State {
    /// The state of a driver that knows no pump. Kotlin: a new `MedtrumSessionState`.
    pub const fn new() -> Self {
        Self {
            serial: 0,
            device_type: 0,
            sw_version: None,
            patch_id: 0,
            session_token: 0,
            patch_start_time: 0,
            current_sequence: 0,
            synced_sequence: 0,
            basal_profile: StoredProfile::unset(),
            time_zone_offset_minutes: 0,
            pump_state: PumpState::None,
            patch_primed: false,
            active_alarms: AlarmSet::empty(),
            pump_warning: AlarmState::None,
            prime_progress: 0,
            reservoir_steps: 0,
            battery_a_raw: 0,
            battery_b_raw: 0,
            last_bolus_time: None,
            last_bolus_units: None,
            last_basal_type: BasalType::None,
            last_basal_rate_steps: 0,
            last_basal_sequence: 0,
            last_basal_patch_id: 0,
            last_basal_start_time: 0,
            last_basal_duration_minutes: 0,
            last_stop_sequence: 0,
            last_stop_patch_id: 0,
            suspend_time: 0,
            patch_age: 0,
            last_time_from_pump: 0,
            bolus_last_time: 0,
            bolus_delivered_steps: 0,
            bolus_done: true,
        }
    }

    // ---- what the state holds ----

    /// The serial number of the pump. 0 means "no pump". Kotlin: `pumpSN`.
    #[must_use]
    pub const fn serial(&self) -> i64 {
        self.serial
    }

    /// The device type that the pump told in the answer of authorize. Kotlin: `deviceType`.
    #[must_use]
    pub const fn device_type(&self) -> u8 {
        self.device_type
    }

    /// The three numbers of the software version of the pump, or `None` before the first
    /// answer of authorize. Kotlin: `swVersion`, the text `"x.y.z"`, empty at the start.
    #[must_use]
    pub const fn sw_version(&self) -> Option<[u8; 3]> {
        self.sw_version
    }

    /// The id of the patch. Kotlin: `patchId`.
    pub const fn patch_id(&self) -> PatchId {
        PatchId(self.patch_id)
    }

    /// The session token of the patch. Kotlin: `patchSessionToken`.
    pub const fn session_token(&self) -> SessionToken {
        SessionToken(self.session_token)
    }

    /// When the patch was started. 0 when no patch is known. Kotlin: `patchStartTime`.
    pub const fn patch_start_time(&self) -> UnixMillis {
        UnixMillis(self.patch_start_time)
    }

    /// The newest sequence number that the pump told. Kotlin: `currentSequenceNumber`.
    pub const fn current_sequence(&self) -> RecordIndex {
        RecordIndex::new(self.current_sequence)
    }

    /// The sequence number of the last history record that was read.
    /// Kotlin: `syncedSequenceNumber`.
    pub const fn synced_sequence(&self) -> RecordIndex {
        RecordIndex::new(self.synced_sequence)
    }

    /// The basal profile that the pump runs, as its bytes. Kotlin: `actualBasalProfile`.
    pub const fn basal_profile(&self) -> &StoredProfile {
        &self.basal_profile
    }

    /// The offset from UTC that was sent to the pump last, in minutes.
    /// Kotlin: `pumpTimeZoneOffset`.
    #[must_use]
    pub const fn time_zone_offset_minutes(&self) -> i32 {
        self.time_zone_offset_minutes
    }

    /// The state of the pump. Kotlin: `pumpState`.
    #[must_use]
    pub const fn pump_state(&self) -> PumpState {
        self.pump_state
    }

    /// True from the moment the pump state was `Priming` or a later state, until it is
    /// `Stopped`. Kotlin: `patchPrimed`.
    #[must_use]
    pub const fn patch_primed(&self) -> bool {
        self.patch_primed
    }

    /// The alarms that are active. Kotlin: `activeAlarms`.
    pub const fn active_alarms(&self) -> AlarmSet {
        self.active_alarms
    }

    /// The alarm that the alarm field of a status added last. Kotlin: `pumpWarning`. No update
    /// puts it back to `None`.
    #[must_use]
    pub const fn pump_warning(&self) -> AlarmState {
        self.pump_warning
    }

    /// How far priming is. Kotlin: `primeProgress`.
    #[must_use]
    pub const fn prime_progress(&self) -> u8 {
        self.prime_progress
    }

    /// The insulin left. Kotlin: `reservoir`, in units.
    pub const fn reservoir(&self) -> Steps {
        Steps::new(self.reservoir_steps)
    }

    /// The first battery number as it came (12 bits). See [`State::battery_voltage_a`].
    #[must_use]
    pub const fn battery_a_raw(&self) -> u16 {
        self.battery_a_raw
    }

    /// The second battery number as it came (12 bits). See [`State::battery_voltage_b`].
    #[must_use]
    pub const fn battery_b_raw(&self) -> u16 {
        self.battery_b_raw
    }

    /// Kotlin: `batteryVoltage_A`, which is the number divided by 512.
    #[must_use]
    pub fn battery_voltage_a(&self) -> f64 {
        f64::from(self.battery_a_raw) / 512.0
    }

    /// Kotlin: `batteryVoltage_B`, which is the number divided by 512.
    #[must_use]
    pub fn battery_voltage_b(&self) -> f64 {
        f64::from(self.battery_b_raw) / 512.0
    }

    /// The last bolus that a bolus record told.
    #[must_use]
    pub fn last_bolus(&self) -> LastBolus {
        LastBolus { time: self.last_bolus_time.map(UnixMillis), units: self.last_bolus_units }
    }

    /// The basal that the pump told last.
    #[must_use]
    pub const fn last_basal(&self) -> LastBasal {
        LastBasal {
            basal_type: self.last_basal_type,
            rate: StepsPerHour::new(self.last_basal_rate_steps),
            sequence: RecordIndex::new(self.last_basal_sequence),
            patch_id: self.last_basal_patch_id,
            start_time: UnixMillis(self.last_basal_start_time),
            duration_minutes: self.last_basal_duration_minutes,
        }
    }

    /// Kotlin: `tempBasalInProgress`: the last basal is an absolute or a relative temporary
    /// basal.
    #[must_use]
    pub fn temp_basal_in_progress(&self) -> bool {
        self.last_basal_type.is_temp_basal()
    }

    /// Kotlin: `tempBasalAbsoluteRate`: the rate of the last basal when it is a temporary
    /// basal, 0 when it is not.
    pub fn temp_basal_rate(&self) -> StepsPerHour {
        StepsPerHour::new(if self.temp_basal_in_progress() { self.last_basal_rate_steps } else { 0 })
    }

    /// The sequence number of the last answer of stop patch. Kotlin: `lastStopSequence`.
    pub const fn last_stop_sequence(&self) -> RecordIndex {
        RecordIndex::new(self.last_stop_sequence)
    }

    /// The patch id of the last answer of stop patch. Kotlin: `lastStopPatchId`.
    #[must_use]
    pub const fn last_stop_patch_id(&self) -> u16 {
        self.last_stop_patch_id
    }

    /// When the pump was suspended, as a status told it. 0 before. Kotlin: `suspendTime`.
    pub const fn suspend_time(&self) -> UnixMillis {
        UnixMillis(self.suspend_time)
    }

    /// The age of the patch as the pump told it, not converted. Kotlin: `patchAge`.
    #[must_use]
    pub const fn patch_age(&self) -> u32 {
        self.patch_age
    }

    /// The time of the pump, from the last answer of get time or of activate.
    /// Kotlin: `lastTimeReceivedFromPump`.
    pub const fn last_time_from_pump(&self) -> UnixMillis {
        UnixMillis(self.last_time_from_pump)
    }

    /// The bolus progress that a status told last.
    #[must_use]
    pub const fn bolus_progress(&self) -> BolusProgress {
        BolusProgress {
            last_time: UnixMillis(self.bolus_last_time),
            delivered: Steps::new(self.bolus_delivered_steps),
            done: self.bolus_done,
        }
    }

    // ---- what a caller writes ----

    /// Stores the serial number of the pump. Kotlin: the driver writes `pumpSN`.
    pub fn set_serial(&mut self, serial: i64) {
        self.serial = serial;
    }

    /// Stores the session token of the patch. Kotlin: the patch session writes
    /// `patchSessionToken` before it activates a patch.
    pub fn set_session_token(&mut self, token: SessionToken) {
        self.session_token = token.0;
    }

    /// Stores the pump state. Kotlin: the setter of `pumpState`.
    ///
    /// The rule of `patchPrimed` is here: a state from `Priming` up to the last one before
    /// `Stopped` sets it, `Stopped` clears it, and a state before `Priming` leaves it.
    pub fn set_pump_state(&mut self, pump_state: PumpState) {
        if pump_state >= PumpState::Priming && pump_state < PumpState::Stopped {
            self.patch_primed = true;
        } else if pump_state == PumpState::Stopped {
            self.patch_primed = false;
        }
        self.pump_state = pump_state;
    }

    /// Kotlin: `addAlarm`.
    pub fn add_alarm(&mut self, alarm: AlarmState) {
        self.active_alarms.insert(alarm);
    }

    /// Kotlin: `removeAlarm`.
    pub fn remove_alarm(&mut self, alarm: AlarmState) {
        self.active_alarms.remove(alarm);
    }

    /// Kotlin: `clearAlarmState`.
    pub fn clear_alarms(&mut self) {
        self.active_alarms = AlarmSet::empty();
    }

    /// Stores the length of the last basal. Kotlin: a driver writes `lastBasalDuration`. See
    /// [`BasalContext`].
    pub fn set_last_basal_duration(&mut self, minutes: i32) {
        self.last_basal_duration_minutes = minutes;
    }

    /// Kotlin: `resetPatchParameters`, for a patch that was taken off or a new serial number:
    /// no patch id, no start time, both sequence numbers 1, reservoir 0, second battery
    /// number 0. Nothing else changes.
    pub fn reset_patch_parameters(&mut self) {
        self.patch_id = 0;
        self.synced_sequence = 1;
        self.current_sequence = 1;
        self.reservoir_steps = 0;
        self.battery_b_raw = 0;
        self.patch_start_time = 0;
    }

    // ---- commands that need a value of the state ----

    /// The authorize command for the pump and the patch of this state.
    /// Kotlin: `AuthorizePacket(state).getRequest()`.
    pub fn authorize(&self) -> Request<AuthorizeAnswer> {
        authorize(self.session_token, self.serial)
    }

    /// The get record command for one history record of the patch of this state.
    /// Kotlin: `GetRecordPacket(state, recordIndex).getRequest()`, which writes the low 2 bytes
    /// of the patch id.
    pub fn get_record(&self, record_index: RecordIndex) -> Request<RecordAnswer> {
        get_record(record_index, self.patch_id().low_two_bytes())
    }

    // ---- what an answer or a notification changes ----

    /// Reads one notification with the patch id of this state and stores what it tells.
    /// Kotlin: `NotificationPacket(state).handleNotification(bytes)`.
    ///
    /// Reading and storing are one call, as in Kotlin, so a status can never be checked
    /// against one patch id and stored in a state that holds another. `data` is the
    /// notification as it came: raw bytes, see [`crate::parse_notification`].
    ///
    /// The pump state byte is stored first, as in Kotlin. Then the fields of the status, when
    /// the notification has a status and it was not refused.
    ///
    /// `now` is the time of the caller's clock: it becomes the time of the bolus progress.
    ///
    /// On [`ApplyError::Notification`] nothing was stored. On every other error only the pump
    /// state byte was stored.
    pub fn apply_notification(&mut self, data: &[u8], now: UnixMillis, basal: BasalContext) -> Result<Effects, ApplyError> {
        let notification = parse_notification_for(data, self.patch_id).map_err(ApplyError::Notification)?;
        self.take_pump_state(notification.pump_state);
        match notification.status() {
            Ok(None) => Ok(Effects::none()),
            Ok(Some(fields)) => self.apply_status(&fields, now, basal),
            Err(error) => Err(ApplyError::Status(error)),
        }
    }

    /// Reads the answer of synchronize with the patch id of this state and stores what it
    /// tells. Kotlin: `SynchronizePacket(state).handleResponse(message)`.
    ///
    /// Reading and storing are one call, see [`State::apply_notification`]. `expected` is the
    /// value that came with the synchronize request.
    ///
    /// On [`ApplyError::Answer`] nothing was stored. On every other error only the pump state
    /// byte was stored.
    pub fn apply_synchronize(
        &mut self,
        expected: &Expected<SynchronizeAnswer>,
        message: Message<'_>,
        now: UnixMillis,
        basal: BasalContext,
    ) -> Result<Effects, ApplyError> {
        let answer = expected.decode_for(message, self.patch_id).map_err(ApplyError::Answer)?;
        self.take_pump_state(answer.pump_state);
        match answer.status() {
            Ok(fields) => self.apply_status(&fields, now, basal),
            Err(error) => Err(ApplyError::Status(error)),
        }
    }

    /// Stores the device type and the software version. Kotlin: `AuthorizePacket.handleResponse`.
    pub fn apply_authorize(&mut self, answer: &AuthorizeAnswer) {
        self.device_type = answer.device_type;
        self.sw_version = Some(answer.version);
    }

    /// Stores the time of the pump. Kotlin: `GetTimePacket.handleResponse`.
    pub fn apply_time(&mut self, answer: &TimeAnswer) {
        self.last_time_from_pump = answer.unix_millis();
    }

    /// Stores the time zone offset that the pump took.
    /// Kotlin: `SetTimeZonePacket.handleResponse`, which stores the offset that the packet was
    /// built with: the offset of the phone, before the "minus one day" change of the command.
    ///
    /// The offset comes with `ack`: it is the number that was given to
    /// [`crate::set_time_zone`] for the command that `ack` answers.
    pub fn apply_time_zone(&mut self, ack: TimeZoneAck) {
        self.time_zone_offset_minutes = ack.utc_offset_minutes();
    }

    /// Stores what the answer of activate tells: a new patch.
    /// Kotlin: `ActivatePacket.handleResponse`.
    ///
    /// In the Kotlin order: the time of the pump; the new patch (its id as it came, 4 bytes;
    /// `now` as its start time; the sequence number of the basal as the current one, also when
    /// it is lower than before; the synced sequence number 1); `profile` as the basal profile;
    /// then the basal of the answer.
    ///
    /// `profile` must be the profile that was given to [`crate::activate`] for the command
    /// that this answers. The types do not check that: this is an open point for the session
    /// slice. `now` is the time of the caller's clock.
    ///
    /// The id is stored as it came, also 0 and an id over 65535, as in Kotlin. See
    /// [`PatchId`] and [`ActivateAnswer::known_patch_id`].
    ///
    /// An error is not expected: a [`BasalProfile`] always has the entries that it tells. It
    /// is kept so that a wrong profile can never panic; nothing is stored then.
    pub fn apply_activate(
        &mut self,
        answer: &ActivateAnswer,
        profile: &BasalProfile,
        // Kept: the recorded vectors carry it, and every other answer is applied with the time of
        // the phone. Activation no longer uses it: it takes the time the patch gives.
        _now: UnixMillis,
        basal: BasalContext,
    ) -> Result<Effects, ApplyError> {
        let stored = StoredProfile::from(profile);
        let base_rate = stored.rate_at(basal.minute_of_day)?;
        let mut effects = Effects::none();
        self.last_time_from_pump = pump_seconds_to_unix_millis(answer.pump_seconds);
        // The time of the patch, not of the phone. The answer comes in several BLE frames, so the
        // phone was some milliseconds after the start of the patch and the site and insulin changes
        // were stored with a time the patch never gives back.
        //
        // A notification can register the patch with that same start time before this answer is
        // complete. Then do not register it again, or the two changes are stored twice.
        let patch_id = answer.raw_patch_id();
        if self.patch_id != patch_id {
            self.take_new_patch(patch_id, answer.basal.sequence, self.last_time_from_pump, &mut effects);
        }
        self.basal_profile = stored;
        self.take_basal(&answer.basal, base_rate, basal.duration_minutes, &mut effects);
        Ok(effects)
    }

    /// Stores what the answer of set basal profile tells: `profile` as the basal profile, then
    /// the basal of the answer. Kotlin: `SetBasalProfilePacket.handleResponse`.
    ///
    /// `profile` must be the profile that was given to [`crate::set_basal_profile`] for the
    /// command that this answers. The types do not check that: this is an open point for the
    /// session slice. The answer of a temporary basal command has another type and is refused
    /// by the compiler here.
    ///
    /// An error is not expected, see [`State::apply_activate`].
    pub fn apply_basal_profile(&mut self, answer: &ProfileAnswer, profile: &BasalProfile, basal: BasalContext) -> Result<Effects, ApplyError> {
        let stored = StoredProfile::from(profile);
        let base_rate = stored.rate_at(basal.minute_of_day)?;
        let mut effects = Effects::none();
        self.basal_profile = stored;
        self.take_basal(answer, base_rate, basal.duration_minutes, &mut effects);
        Ok(effects)
    }

    /// Stores what the answer of set temp basal or of cancel temp basal tells: the basal that
    /// runs now. Kotlin: `SetTempBasalPacket.handleResponse` and
    /// `CancelTempBasalPacket.handleResponse`.
    ///
    /// On [`ApplyError::ProfileCut`] nothing was stored, as in Kotlin.
    pub fn apply_temp_basal(&mut self, answer: &TempBasalAnswer, basal: BasalContext) -> Result<Effects, ApplyError> {
        let base_rate = self.basal_profile.rate_at(basal.minute_of_day)?;
        let mut effects = Effects::none();
        self.take_basal(answer, base_rate, basal.duration_minutes, &mut effects);
        Ok(effects)
    }

    /// Stores what the answer of stop patch tells. Kotlin: `StopPatchPacket.handleResponse`.
    ///
    /// The current sequence number goes up to the one of the answer when that one is higher.
    /// A patch id that is not the stored one is told as an effect and stored all the same.
    pub fn apply_stop_patch(&mut self, answer: &StopPatchAnswer) -> Effects {
        let mut effects = Effects::none();
        self.last_stop_sequence = answer.sequence;
        if answer.sequence > self.current_sequence {
            self.current_sequence = answer.sequence;
        }
        self.last_stop_patch_id = answer.patch_id;
        if u32::from(answer.patch_id) != self.patch_id {
            effects.push(Effect::StopOfOtherPatch { got: answer.patch_id });
        }
        effects
    }

    /// Stores what one answer of get record tells. Kotlin: `GetRecordPacket.handleResponse`.
    ///
    /// - A bolus record that started after the last known bolus becomes the last bolus.
    /// - A basal record that the pump ended with a suspend or a stop becomes the last basal
    ///   (rate 0, started at the end of the record), when `should_sync_pump_suspend` is true.
    /// - In every case the sequence number of the record becomes the synced sequence number,
    ///   also when it is lower than before and also for a record that was not read.
    ///
    /// `should_sync_pump_suspend` is what Kotlin gets from
    /// `recordSync.shouldSyncPumpSuspend(basalEndTime)`: false when the history of the caller
    /// holds a newer temporary basal. It is looked at for such a basal record only. The caller
    /// has the end time in the record ([`crate::BasalRecord::end_unix_millis`]).
    ///
    /// Kotlin also hands every record to the history of the app; here the caller has the
    /// record in `answer`.
    ///
    /// On [`ApplyError::ProfileCut`] nothing was stored, as in Kotlin.
    pub fn apply_record(&mut self, answer: &RecordAnswer, should_sync_pump_suspend: bool, basal: BasalContext) -> Result<Effects, ApplyError> {
        let mut effects = Effects::none();
        match answer.record {
            Record::Bolus(bolus) => {
                let start = bolus.start_unix_millis();
                if start > self.last_bolus_time.unwrap_or(0) {
                    self.last_bolus_time = Some(start);
                    self.last_bolus_units = Some(bolus.normal_delivered_units());
                }
            }
            Record::Basal(record) => {
                if let Some(reason) = record.end_reason.filter(|reason| reason.is_suspended_by_pump() && should_sync_pump_suspend) {
                    let base_rate = self.basal_profile.rate_at(basal.minute_of_day)?;
                    let suspended = BasalAnswer {
                        basal_type: BasalType::from_end_reason(reason),
                        rate_steps: 0,
                        sequence: record.sequence,
                        patch_id: record.patch_id,
                        start_seconds: record.end_seconds,
                    };
                    self.take_basal(&suspended, base_rate, basal.duration_minutes, &mut effects);
                }
            }
            Record::Tdd(_) | Record::NotRead => {}
        }
        self.synced_sequence = answer.sequence;
        Ok(effects)
    }

    // ---- the Kotlin rules, one function each ----

    /// Kotlin: `if (newState != state.pumpState) state.pumpState = newState`.
    fn take_pump_state(&mut self, pump_state: PumpState) {
        if pump_state != self.pump_state {
            self.set_pump_state(pump_state);
        }
    }

    /// Kotlin: `NotificationPacket.handleMaskedMessage` after its checks: one handler per
    /// field, in the order of the bits.
    fn apply_status(&mut self, fields: &StatusFields, now: UnixMillis, basal: BasalContext) -> Result<Effects, ApplyError> {
        // Kotlin hands a basal on only when its rate or its start is new. No field before the
        // basal field changes these two values or the profile, so the rate of the profile can
        // be read first: when that fails, nothing of the status is stored.
        let new_basal = fields
            .basal
            .filter(|basal| self.last_basal_rate_steps != basal.rate_steps || self.last_basal_start_time != basal.start_unix_millis());
        let base_rate = match new_basal {
            Some(_) => Some(self.basal_profile.rate_at(basal.minute_of_day)?),
            None => None,
        };
        let mut effects = Effects::none();

        if let Some(seconds) = fields.suspend_seconds {
            self.suspend_time = pump_seconds_to_unix_millis(seconds);
        }
        if let Some(bolus) = fields.normal_bolus {
            // Kotlin: `handleBolusStatusUpdate`.
            self.bolus_last_time = now.0;
            self.bolus_delivered_steps = bolus.delivered_steps;
            self.bolus_done = bolus.completed;
            effects.push(Effect::BolusUpdate);
        }
        if let (Some(status), Some(base_rate)) = (new_basal, base_rate) {
            let answer = BasalAnswer {
                basal_type: status.basal_type,
                rate_steps: status.rate_steps,
                sequence: status.sequence,
                patch_id: status.patch_id,
                start_seconds: status.start_seconds,
            };
            self.take_basal(&answer, base_rate, basal.duration_minutes, &mut effects);
        }
        if let Some(progress) = fields.prime_progress {
            self.prime_progress = progress;
        }
        if let Some(steps) = fields.reservoir_steps {
            self.reservoir_steps = steps;
        }
        if let Some(seconds) = fields.patch_start_seconds {
            self.patch_start_time = pump_seconds_to_unix_millis(seconds);
        }
        if let Some(battery) = fields.battery {
            self.battery_a_raw = battery.voltage_a_raw;
            self.battery_b_raw = battery.voltage_b_raw;
        }
        if let Some(storage) = fields.storage {
            if storage.sequence > self.current_sequence {
                self.current_sequence = storage.sequence;
            }
            if u32::from(storage.patch_id) != self.patch_id {
                effects.push(Effect::StorageOfOtherPatch { got: storage.patch_id });
                // Kotlin: the fallback for an activate command whose answer was lost. It needs
                // the patch start time in the same status.
                if let Some(seconds) = fields.patch_start_seconds {
                    self.take_new_patch(u32::from(storage.patch_id), storage.sequence, pump_seconds_to_unix_millis(seconds), &mut effects);
                }
            }
        }
        if let Some(alarm) = fields.alarm {
            self.take_alarm_flags(alarm.flags);
        }
        if let Some(age) = fields.patch_age {
            self.patch_age = age;
        }
        Ok(effects)
    }

    /// Kotlin: `handleAlarm` of `NotificationPacket`.
    ///
    /// No flag at all clears every alarm. With a flag set, bits 0 to 3 are looked at, and bit
    /// `n` is the alarm at position `n` of the Kotlin list: a set bit adds its alarm and makes
    /// it the pump warning, a clear bit removes its alarm. The other alarms stay.
    fn take_alarm_flags(&mut self, flags: u16) {
        if flags == 0 {
            if !self.active_alarms.is_empty() {
                self.clear_alarms();
            }
            return;
        }
        for (bit, &alarm) in AlarmState::ALL.iter().take(4).enumerate() {
            if (flags >> bit) & 1 != 0 {
                if !self.active_alarms.contains(alarm) {
                    self.add_alarm(alarm);
                    self.pump_warning = alarm;
                }
            } else if self.active_alarms.contains(alarm) {
                self.remove_alarm(alarm);
            }
        }
    }

    /// Kotlin: `handleNewPatch`.
    fn take_new_patch(&mut self, patch_id: u32, sequence: u16, start_time: i64, effects: &mut Effects) {
        self.patch_id = patch_id;
        self.patch_start_time = start_time;
        self.current_sequence = sequence;
        self.synced_sequence = 1;
        effects.push(Effect::NewPatch { start_time: UnixMillis(start_time) });
    }

    /// Kotlin: `handleBasalStatusUpdate`. `base_rate` is the rate of the basal profile now,
    /// and `duration_minutes` is what the history of the caller gives back.
    fn take_basal(&mut self, basal: &BasalAnswer, base_rate: StepsPerHour, duration_minutes: i32, effects: &mut Effects) {
        let start_time = basal.start_unix_millis();
        effects.push(Effect::BasalStatus(BasalStatusSync {
            basal_type: basal.basal_type,
            rate: StepsPerHour::new(basal.rate_steps),
            start_time: UnixMillis(start_time),
            base_rate,
        }));
        self.last_basal_type = basal.basal_type;
        self.last_basal_rate_steps = basal.rate_steps;
        self.last_basal_sequence = basal.sequence;
        if basal.sequence > self.current_sequence {
            self.current_sequence = basal.sequence;
        }
        self.last_basal_patch_id = basal.patch_id;
        if u32::from(basal.patch_id) != self.patch_id {
            effects.push(Effect::BasalOfOtherPatch { got: basal.patch_id });
        }
        self.last_basal_start_time = start_time;
        self.last_basal_duration_minutes = duration_minutes;
    }

    // ---- handover ----

    /// The pairing of this state, for another device that goes on with the same patch.
    /// Kotlin: `MedtrumHandover.export`. `None` when no pump is paired (the serial number is
    /// 0).
    #[must_use]
    pub fn export_handover(&self) -> Option<Handover> {
        if self.serial == 0 {
            return None;
        }
        Some(Handover {
            serial: self.serial,
            device_type: self.device_type,
            sw_version: self.sw_version,
            patch_id: PatchId(self.patch_id),
            session_token: SessionToken(self.session_token),
            patch_start_time: UnixMillis(self.patch_start_time),
            current_sequence: RecordIndex::new(self.current_sequence),
            synced_sequence: RecordIndex::new(self.synced_sequence),
            basal_profile: self.basal_profile.clone(),
            time_zone_offset_minutes: self.time_zone_offset_minutes,
            pump_state_byte: self.pump_state.byte(),
            last_bolus_time: self.last_bolus_time.map(UnixMillis),
            last_bolus_units: self.last_bolus_units,
        })
    }

    /// Takes the pairing of another device. Kotlin: `MedtrumHandover.import`.
    ///
    /// All or nothing: on an error the state is not changed. Three things are checked, in this
    /// order: the serial number is above 0, the pump state byte is in the list, and the last
    /// bolus amount, when there is one, is a number that is not under zero and not infinite.
    /// Nothing else is checked, as in Kotlin (the types hold only values of the right size). So
    /// these are taken as they come: profile bytes of any shape, a session token of 0, a
    /// synced sequence number above the current one.
    ///
    /// The pump state goes through [`State::set_pump_state`], so the rule of `patchPrimed`
    /// runs, as in Kotlin. The values that a handover does not hold (alarms, reservoir, last
    /// basal, bolus progress, ...) stay as they are, as in Kotlin: a handover that is taken
    /// into a state that was used with another pump leaves the values of that pump there.
    /// Take a handover into a new state.
    pub fn import_handover(&mut self, handover: &Handover) -> Result<(), HandoverError> {
        if handover.serial <= 0 {
            return Err(HandoverError::NoSerial);
        }
        let pump_state = PumpState::from_byte(handover.pump_state_byte).ok_or(HandoverError::UnknownPumpState(handover.pump_state_byte))?;
        if handover.last_bolus_units.is_some_and(|units| units.is_nan() || units < 0.0 || units.is_infinite()) {
            return Err(HandoverError::BadLastBolus);
        }
        self.serial = handover.serial;
        self.device_type = handover.device_type;
        self.sw_version = handover.sw_version;
        self.patch_id = handover.patch_id.0;
        self.session_token = handover.session_token.0;
        self.patch_start_time = handover.patch_start_time.0;
        self.current_sequence = handover.current_sequence.get();
        self.synced_sequence = handover.synced_sequence.get();
        self.basal_profile = handover.basal_profile.clone();
        self.time_zone_offset_minutes = handover.time_zone_offset_minutes;
        self.set_pump_state(pump_state);
        self.last_bolus_time = handover.last_bolus_time.map(UnixMillis::get);
        self.last_bolus_units = handover.last_bolus_units;
        Ok(())
    }
}

/// The pairing with a pump and its patch, as one device hands it to the next.
/// Kotlin: the fields of `MedtrumHandover`.
///
/// The patch only answers a device that sends its session token. So the serial number, the
/// token and the sequence numbers are what lets the next device go on with the patch that is
/// on the body. The synced sequence number keeps the pump history from being read twice.
///
/// This is a value in memory. How it travels from a phone to a watch (its bytes or its text)
/// is not decided here.
///
/// Kotlin writes each field as text, so it can hold wider numbers in some fields. Here each
/// field has the type of the state. The software version is the three numbers of the answer of
/// authorize (`None` for the empty Kotlin text), not a text.
#[must_use]
#[derive(Debug, Clone, PartialEq)]
pub struct Handover {
    /// The serial number of the pump. [`State::import_handover`] refuses 0 and less.
    pub serial: i64,
    /// Kotlin: `deviceType`.
    pub device_type: u8,
    /// Kotlin: `swVersion`.
    pub sw_version: Option<[u8; 3]>,
    /// Kotlin: `patchId`.
    pub patch_id: PatchId,
    /// Kotlin: `sessionToken`.
    pub session_token: SessionToken,
    /// Kotlin: `patchStartTime`.
    pub patch_start_time: UnixMillis,
    /// Kotlin: `currentSequenceNumber`.
    pub current_sequence: RecordIndex,
    /// Kotlin: `syncedSequenceNumber`.
    pub synced_sequence: RecordIndex,
    /// Kotlin: `actualBasalProfile`. The bytes are stored as they come, as in Kotlin.
    pub basal_profile: StoredProfile,
    /// Kotlin: `pumpTimeZoneOffset`.
    pub time_zone_offset_minutes: i32,
    /// The byte of the pump state. Kotlin: `pumpState`, written as the number of the state.
    /// [`State::import_handover`] refuses a byte that is not in the list.
    pub pump_state_byte: u8,
    /// Kotlin: `lastBolusTime`, which may be absent.
    pub last_bolus_time: Option<UnixMillis>,
    /// Kotlin: `lastBolusAmount`, which may be absent. [`State::import_handover`] refuses a
    /// value that is not a number, is under zero or is infinite.
    pub last_bolus_units: Option<f64>,
}

/// Why a handover was not taken. The state is not changed then.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HandoverError {
    /// The serial number is 0 or under 0. Kotlin gives `null`: 0 means "no pump", and its
    /// reader of the serial text takes only a number above 0.
    NoSerial,
    /// The pump state byte is not in the list. Kotlin gives `null`.
    UnknownPumpState(u8),
    /// The last bolus amount is not a number, is under zero or is infinite. Kotlin takes it.
    BadLastBolus,
}
