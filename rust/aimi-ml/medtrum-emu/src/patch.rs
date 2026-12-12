// Medtrum patch emulator for tests - MTRDIAB
//! The emulated patch: what it holds, what each command changes, and what time changes.
//!
//! Every rule has a mark that tells where it comes from:
//! - `SEEN`: a byte vector or a test of the Kotlin driver shows a patch doing it;
//! - `DRIVER`: the Kotlin driver relies on it (its code sends this, waits for this, or reads
//!   this), but no vector shows a patch doing it;
//! - `FIELD`: it was seen in field logs of real patches, which are private and not in the repo.
//!   The mark gives a count in square brackets. Only the rule is here: no byte, no number, no
//!   time and no dose of a log;
//! - `GUESS`: it is plausible and nothing shows it.
//!
//! Each mark has a number, and README.md lists every one. A test checks that the two agree.

use crate::wire::{BasalNow, Bytes, Firmware, Profile, Record, StatusFields, RECORD_TYPE_ALARM};
use medtrum_core::{key_gen, OpCode, PumpState, PUMP_EPOCH_MILLIS};

const OP_SYNCHRONIZE: u8 = OpCode::Synchronize as u8;
const OP_SUBSCRIBE: u8 = OpCode::Subscribe as u8;
const OP_AUTHORIZE: u8 = OpCode::Authorize as u8;
const OP_GET_DEVICE_TYPE: u8 = OpCode::GetDeviceType as u8;
const OP_SET_TIME: u8 = OpCode::SetTime as u8;
const OP_GET_TIME: u8 = OpCode::GetTime as u8;
const OP_SET_TIME_ZONE: u8 = OpCode::SetTimeZone as u8;
const OP_PRIME: u8 = OpCode::Prime as u8;
const OP_ACTIVATE: u8 = OpCode::Activate as u8;
const OP_SET_BOLUS: u8 = OpCode::SetBolus as u8;
const OP_CANCEL_BOLUS: u8 = OpCode::CancelBolus as u8;
const OP_SET_BASAL_PROFILE: u8 = OpCode::SetBasalProfile as u8;
const OP_SET_TEMP_BASAL: u8 = OpCode::SetTempBasal as u8;
const OP_CANCEL_TEMP_BASAL: u8 = OpCode::CancelTempBasal as u8;
const OP_RESUME_PUMP: u8 = OpCode::ResumePump as u8;
const OP_STOP_PATCH: u8 = OpCode::StopPatch as u8;
const OP_SET_PATCH: u8 = OpCode::SetPatch as u8;
const OP_GET_RECORD: u8 = OpCode::GetRecord as u8;
const OP_CLEAR_ALARM: u8 = OpCode::ClearAlarm as u8;

/// The command is not allowed in the state of the patch.
///
/// FIELD F15: a patch in the state "occlusion" answers cancel temp basal with the response code
/// 8 and no fields [3].
/// GUESS G03: every other refusal for the state of the patch uses the code 8 too, and the
/// numbers of the other error codes below are made up. The Kotlin driver takes every response
/// code that is not 0 and not 16384 as an error and does not use the number. No refusal but the
/// one of F15 is in the field logs.
pub const ERROR_WRONG_STATE: u16 = 8;
/// The link is not authorized, or the token or the key of authorize is wrong. An emulator
/// number, not a code of a real patch.
pub const EMU_ERROR_NOT_AUTHORIZED: u16 = 1;
/// A value of the command is wrong: the patch id, a record index, a length. An emulator number.
pub const EMU_ERROR_BAD_PARAMETER: u16 = 3;
/// The op code is not one that the emulator knows. An emulator number.
pub const EMU_ERROR_UNKNOWN_COMMAND: u16 = 4;
/// The history of the emulator is full (65535 records). This is a limit of the emulator, not a
/// rule of a patch: see [`Patch::history_full`]. An emulator number.
pub const EMU_ERROR_HISTORY_FULL: u16 = 5;

/// The most records of the history: the sequence number has 2 bytes.
const MAX_RECORDS: usize = u16::MAX as usize;

/// True for the states in which the patch suspended by itself: `LowBgSuspended` (64) to
/// `Suspended` (69). Kotlin: `MedtrumPumpState.isSuspendedByPump`.
///
/// The driver core has the same rule (`PumpState::is_suspended_by_pump`). It is written here a
/// second time, so that the two sides do not share a behaviour rule; a unit test compares them
/// for every state.
fn suspended_by_patch(state: PumpState) -> bool {
    (64..=69).contains(&state.byte())
}

/// True for the fault states: `Occlusion` (96) to `NoCalibration` (103).
fn fault_state(state: PumpState) -> bool {
    (96..=103).contains(&state.byte())
}

/// The state of a patch when the emulator starts. A patch that runs cannot be a start state: it
/// would have no patch id, no session token and no basal profile. A test gets a running patch
/// by activating one.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StartState {
    /// The pump base alone, with no patch. Kotlin: `NONE`.
    NoPatch,
    /// Kotlin: `IDLE`.
    Idle,
    /// A patch that was filled. Kotlin: `FILLED`.
    Filled,
    /// A patch that was primed. Kotlin: `PRIMED`.
    Primed,
}

impl StartState {
    fn pump_state(self) -> PumpState {
        match self {
            StartState::NoPatch => PumpState::None,
            StartState::Idle => PumpState::Idle,
            StartState::Filled => PumpState::Filled,
            StartState::Primed => PumpState::Primed,
        }
    }
}

/// When the patch sends what.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Timing {
    /// As the field logs show it: an answer comes a moment after its command, some record
    /// answers come slowly and packet by packet, and the patch sends a status on a new link and
    /// notifications at regular times.
    Field,
    /// The kind timing, for a test that wants no noise: every answer comes at once and whole,
    /// and the patch sends a notification only when something changes.
    Quiet,
}

/// How the patch tells the end of a bolus.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BolusEnd {
    /// One notification with the bolus, the reservoir and the storage field.
    WithStorage,
    /// One notification with the bolus, the basal and the reservoir, and the storage field in a
    /// notification of its own a little later.
    StorageLater,
}

/// The positions of the basal types that the emulator uses, in the Kotlin list `BasalType`.
const BASAL_STANDARD: u8 = 1;
const BASAL_ABSOLUTE_TEMP: u8 = 6;
const BASAL_PRIME: u8 = 30;

/// The end reason of a basal that ended and was not stopped by the patch: position 0 of the
/// Kotlin list `BasalEndReason`.
const END_SUCCESS: u8 = 0;
/// Position 20 of `BasalEndReason`: the patch was stopped by a command.
const END_STOP_DISCARD: u8 = 20;

/// The highest prime progress. Kotlin: `PRIME_MAX_PROGRESS` of the prime screen.
const PRIME_MAX_PROGRESS: u64 = 150;

/// The value of the auto status field.
///
/// FIELD F20: the auto status field always holds 4096 [87/87].
const AUTO_STATUS: u16 = 4096;

/// The alarm flags of a patch in a fault state.
///
/// FIELD F13 (a part): after an occlusion the alarm flags are 0x40 and the alarm parameter is 0
/// [2 events].
const FAULT_ALARM_FLAGS: u16 = 0x40;

/// FIELD F11: a notification with the CGM field alone comes about every 8 seconds, and one with
/// the CGM field and the auto status at second 0 to 1 of each minute of the pump clock [327
/// notifications on 68 links]. The emulator counts the 8 seconds from the start of the link.
const REGULAR_MILLIS: u64 = 8_000;

/// FIELD F12: after the answer of set temp basal a notification with the storage field follows
/// within 0.04 to 1.0 seconds [38/38]. After cancel temp basal it came in 16 of 35 cases; in the
/// others the next set temp basal came first. The emulator sends it 200 ms after the last basal
/// command (150 ms after its answer), once.
const STORAGE_NOTE_MILLIS: u64 = 200;

/// FIELD F19 (a part): when a bolus ends without the storage field, the storage field follows
/// 1.0 to 1.3 seconds later [4].
const BOLUS_STORAGE_MILLIS: u64 = 1_200;

/// What a test sets before the emulator starts. Every value is synthetic.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Config {
    /// The serial number of the pump base. The default is the synthetic number of the vector
    /// files of the driver core.
    pub serial: u32,
    /// The device type byte of the answers of authorize and get device type.
    pub device_type: u8,
    /// The three numbers of the software version.
    pub sw_version: [u8; 3],
    /// Which lengths the records and the answer of authorize have.
    pub firmware: Firmware,
    /// When the patch sends what.
    pub timing: Timing,
    /// How the patch tells the end of a bolus.
    pub bolus_end: BolusEnd,
    /// The time of the world when the emulator starts, in milliseconds since 1970.
    pub start_unix_millis: i64,
    /// How far the clock of the patch is off at the start, in seconds. A driver sets the time
    /// when this is more than 10 seconds.
    pub pump_clock_error_seconds: i32,
    /// The state at the start. A new patch that was filled is `Filled`.
    pub initial_state: StartState,
    /// The insulin in the reservoir at the start, in steps of 0.05 U.
    pub reservoir_steps: u16,
    /// The two battery numbers (12 bits each).
    pub battery_a_raw: u16,
    pub battery_b_raw: u16,
    /// The id that the patch tells when it is activated.
    pub new_patch_id: u16,
    /// How long priming takes.
    pub prime_millis: u64,
    /// How long the patch tells the state `Ejecting` after activate. 0: it is active at once.
    pub eject_millis: u64,
    /// The time of one bolus step of 0.05 U. The first two steps take one such time together.
    pub bolus_step_millis: u64,
    /// A bolus progress notification comes after this many steps.
    pub bolus_notify_steps: u16,
    /// How many seconds the patch age is ahead of the time since the patch start.
    pub age_lead_seconds: u32,
    /// True: an answer carries the sequence number of its command. False: it carries 0.
    pub echo_sequence: bool,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            serial: 0x0a0b_0c0d,
            device_type: 77,
            sw_version: [1, 2, 3],
            firmware: Firmware::Middle,
            timing: Timing::Field,
            bolus_end: BolusEnd::WithStorage,
            // 2026-01-01 00:00 UTC, the time of the hand-written vectors of the driver core.
            start_unix_millis: 1_767_225_600_000,
            pump_clock_error_seconds: 0,
            initial_state: StartState::Filled,
            reservoir_steps: 4000,
            battery_a_raw: 3000,
            battery_b_raw: 1450,
            new_patch_id: 0x1234,
            // GUESS G04: how long priming takes, and that its progress goes from 0 to 150 in
            // even steps. The Kotlin prime screen shows the progress as a part of 150. No prime
            // is in the field logs.
            prime_millis: 10_000,
            eject_millis: 0,
            // FIELD F19 (a part): a bolus gives 2 steps in 3.6 to 4.2 seconds, and the first
            // progress comes 1.1 to 2.8 seconds after the answer [10 boluses]. Here a step
            // takes 2 seconds and the first two steps take 2 seconds together.
            bolus_step_millis: 2_000,
            // FIELD F04: a bolus progress notification comes every 2 steps, and a bolus of an
            // odd number of steps ends one step after the last of them [10 boluses].
            bolus_notify_steps: 2,
            // FIELD F18: the patch age moves in seconds and is 299 to 604 seconds more than the
            // pump time minus the patch start [67/67]. The emulator uses 300.
            age_lead_seconds: 300,
            echo_sequence: true,
        }
    }
}

/// The settings of the patch, from activate and set patch.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Settings {
    pub expiration: bool,
    pub alarm_setting: u8,
    pub hourly_max_steps: u16,
    pub daily_max_steps: u16,
}

/// A bolus that runs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RunningBolus {
    pub amount_steps: u16,
    pub delivered_steps: u16,
    /// Pump seconds.
    pub start_seconds: u32,
    /// The sequence number that the answer of set bolus told for the record of this bolus.
    pub told_sequence: u16,
    next_step_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct RunningBasal {
    basal_type: u8,
    rate_steps: u16,
    /// The sequence number that the patch tells with this basal: the newest record when it
    /// started.
    sequence: u16,
    start_seconds: u32,
    start_ms: u64,
    delivered_steps: u16,
    /// The part of a step that was given and not yet counted: rate steps times milliseconds.
    micro: u64,
}

/// What one link holds. A new link starts with nothing.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) struct LinkState {
    pub authorized: bool,
    pub token: u32,
}

/// The answer of the patch to one command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Reply {
    pub code: u16,
    pub fields: Vec<u8>,
}

impl Reply {
    fn ok(fields: Vec<u8>) -> Self {
        Self { code: 0, fields }
    }

    fn ack() -> Self {
        Self { code: 0, fields: Vec::new() }
    }

    fn error(code: u16) -> Self {
        Self { code, fields: Vec::new() }
    }
}

/// The notifications that a step made, in order. Each is the bytes of one notification.
pub(crate) type Notes = Vec<Vec<u8>>;

/// The emulated patch. A test reads its values to know what "really" happened.
#[derive(Debug, Clone)]
pub struct Patch {
    config: Config,
    now_ms: u64,
    accrued_ms: u64,
    /// The pump time in milliseconds since 2014 is `now_ms + clock_offset_ms`.
    clock_offset_ms: i64,
    tz_offset_minutes: i16,
    state: PumpState,
    token: Option<u32>,
    patch_id: Option<u16>,
    patch_start_seconds: u32,
    settings: Option<Settings>,
    profile: Profile,
    reservoir: u16,
    battery_a: u16,
    battery_b: u16,
    alarm_flags: u16,
    suspend_seconds: Option<u32>,
    /// `records[n]` has the sequence number `n + 1`.
    records: Vec<Record>,
    basal: Option<RunningBasal>,
    temp_end_ms: Option<u64>,
    bolus: Option<RunningBolus>,
    last_bolus: (bool, u16),
    prime_start_ms: Option<u64>,
    prime_next_ms: u64,
    prime_progress: u8,
    eject_end_ms: Option<u64>,
    /// When the link that is up started.
    link_since_ms: Option<u64>,
    next_regular_ms: u64,
    next_minute_ms: u64,
    storage_note_ms: Option<u64>,
    bolus_steps_today: u32,
    basal_steps_today: u32,
    commands: u32,
    history_full: bool,
}

impl Patch {
    pub(crate) fn new(config: Config) -> Self {
        let clock_offset_ms =
            config.start_unix_millis.saturating_sub(PUMP_EPOCH_MILLIS).saturating_add(i64::from(config.pump_clock_error_seconds) * 1000);
        Self {
            now_ms: 0,
            accrued_ms: 0,
            clock_offset_ms,
            tz_offset_minutes: 0,
            state: config.initial_state.pump_state(),
            token: None,
            patch_id: None,
            patch_start_seconds: 0,
            settings: None,
            profile: Profile::default(),
            reservoir: config.reservoir_steps,
            battery_a: config.battery_a_raw,
            battery_b: config.battery_b_raw,
            alarm_flags: 0,
            suspend_seconds: None,
            records: Vec::new(),
            basal: None,
            temp_end_ms: None,
            bolus: None,
            last_bolus: (true, 0),
            prime_start_ms: None,
            prime_next_ms: 0,
            prime_progress: 0,
            eject_end_ms: None,
            link_since_ms: None,
            next_regular_ms: 0,
            next_minute_ms: 0,
            storage_note_ms: None,
            bolus_steps_today: 0,
            basal_steps_today: 0,
            commands: 0,
            history_full: false,
            config,
        }
    }

    // ---- the truth, for a test ----

    /// What the test set at the start.
    pub fn config(&self) -> &Config {
        &self.config
    }

    /// The milliseconds since the emulator started.
    pub fn now_millis(&self) -> u64 {
        self.now_ms
    }

    /// The time since the start as a number with a sign. It stops at the largest one.
    fn now_signed(&self) -> i64 {
        i64::try_from(self.now_ms).unwrap_or(i64::MAX)
    }

    /// The time of the world: milliseconds since 1970.
    pub fn unix_millis(&self) -> i64 {
        self.config.start_unix_millis.saturating_add(self.now_signed())
    }

    /// The clock of the patch, in seconds since 2014.
    pub fn pump_seconds(&self) -> u32 {
        (self.pump_millis() / 1000).clamp(0, i64::from(u32::MAX)) as u32
    }

    fn pump_millis(&self) -> i64 {
        self.now_signed().saturating_add(self.clock_offset_ms)
    }

    /// The milliseconds from now to the next time that the pump clock is a whole multiple of
    /// `period` milliseconds. 1 to `period`.
    fn millis_to_next(&self, period: i64) -> u64 {
        (period - self.pump_millis().rem_euclid(period)) as u64
    }

    /// The offset from UTC that the last set time zone command gave, in minutes.
    pub fn tz_offset_minutes(&self) -> i16 {
        self.tz_offset_minutes
    }

    /// The minute of the day on the clock of the patch, with its time zone offset.
    ///
    /// GUESS G37: the patch picks the rate of its basal profile by this minute: its clock in
    /// seconds since 2014-01-01 00:00 UTC, moved by the offset of the last set time zone. No
    /// set time zone and no profile change are in the field logs.
    pub fn minute_of_day(&self) -> u16 {
        (self.local_ms_of_day() / 60_000) as u16
    }

    fn local_ms_of_day(&self) -> i64 {
        self.pump_millis().saturating_add(i64::from(self.tz_offset_minutes) * 60_000).rem_euclid(86_400_000)
    }

    pub fn pump_state(&self) -> PumpState {
        self.state
    }

    /// The id of the patch, or `None` before it was activated.
    pub fn patch_id(&self) -> Option<u16> {
        self.patch_id
    }

    /// The session token that the patch is bound to, or `None` before it was activated.
    pub fn session_token(&self) -> Option<u32> {
        self.token
    }

    /// When the patch was activated, in pump seconds.
    pub fn patch_start_seconds(&self) -> u32 {
        self.patch_start_seconds
    }

    /// The patch age that a status tells, in seconds.
    pub fn patch_age(&self) -> u32 {
        self.pump_seconds().saturating_sub(self.patch_start_seconds).saturating_add(self.config.age_lead_seconds)
    }

    pub fn settings(&self) -> Option<Settings> {
        self.settings
    }

    /// The basal profile that the patch runs.
    pub fn profile(&self) -> &Profile {
        &self.profile
    }

    /// The insulin left, in steps of 0.05 U.
    pub fn reservoir_steps(&self) -> u16 {
        self.reservoir
    }

    pub fn battery_raw(&self) -> (u16, u16) {
        (self.battery_a, self.battery_b)
    }

    pub fn alarm_flags(&self) -> u16 {
        self.alarm_flags
    }

    /// When the patch suspended by itself, in pump seconds. `None` when it is not suspended.
    pub fn suspend_seconds(&self) -> Option<u32> {
        self.suspend_seconds.filter(|_| suspended_by_patch(self.state))
    }

    /// True while the patch primes.
    pub fn is_priming(&self) -> bool {
        self.prime_start_ms.is_some()
    }

    /// True when the history holds 65535 records. The sequence number of a record has 2 bytes,
    /// and nothing shows what a patch does after that. The emulator does not guess: it gives no
    /// more insulin, does nothing more by itself, and answers every command with
    /// [`EMU_ERROR_HISTORY_FULL`]. A test that gets here has left what the emulator models.
    pub fn history_full(&self) -> bool {
        self.history_full
    }

    /// The newest sequence number of the history.
    pub fn sequence(&self) -> u16 {
        self.records.len() as u16
    }

    /// The history. The record at position `n` has the sequence number `n + 1`. A basal that
    /// runs and a bolus that runs have no record yet.
    pub fn records(&self) -> &[Record] {
        &self.records
    }

    /// The basal that runs now. `None` when no basal runs: before the activation, after a
    /// suspend by the patch, after a fault and after a stop.
    pub fn basal(&self) -> Option<BasalNow> {
        let run = self.basal?;
        Some(BasalNow {
            basal_type: run.basal_type,
            sequence: run.sequence,
            patch_id: self.patch_id.unwrap_or(0),
            start_seconds: run.start_seconds,
            rate_steps: run.rate_steps,
            delivered_steps: run.delivered_steps,
        })
    }

    /// True while a temporary basal runs.
    pub fn temp_basal_runs(&self) -> bool {
        self.temp_end_ms.is_some()
    }

    /// The bolus that runs now.
    pub fn bolus(&self) -> Option<RunningBolus> {
        self.bolus
    }

    /// The last bolus that ended: "done", and the steps given. `(true, 0)` before the first
    /// bolus ended. A bolus that runs now is in [`Patch::bolus`].
    pub fn last_bolus(&self) -> (bool, u16) {
        self.last_bolus
    }

    /// All bolus steps given since the start or the last [`crate::Emulator::close_day`].
    pub fn bolus_steps_today(&self) -> u32 {
        self.bolus_steps_today
    }

    /// All basal steps given since the start or the last [`crate::Emulator::close_day`].
    pub fn basal_steps_today(&self) -> u32 {
        self.basal_steps_today
    }

    pub fn prime_progress(&self) -> u8 {
        self.prime_progress
    }

    /// How many commands the patch took (complete, with good checksums).
    pub fn commands(&self) -> u32 {
        self.commands
    }

    // ---- the link ----

    /// A link starts. The patch tells its status at once and starts its regular notifications.
    pub(crate) fn link_started(&mut self, notes: &mut Notes) {
        self.link_since_ms = Some(self.now_ms);
        self.next_regular_ms = self.now_ms.saturating_add(REGULAR_MILLIS);
        self.next_minute_ms = self.now_ms.saturating_add(self.millis_to_next(60_000));
        if self.config.timing != Timing::Field || self.history_full {
            return;
        }
        if self.delivers() && self.basal.is_some() {
            // FIELD F10: a patch sends notifications without a subscription. On a new link a
            // status comes at once; on 21 of 60 links it came before authorize was written. It
            // has the basal, the reservoir and the auto status, or the CGM field and the auto
            // status. The emulator sends the first form, always, at the start of the link.
            notes.push(self.note_basal());
        } else if fault_state(self.state) {
            // GUESS G55: on a new link a patch in a fault state sends the fault notification
            // again. The field logs hold such a notification before authorize, and do not
            // show that it comes on every link.
            notes.push(self.note_fault());
        }
    }

    pub(crate) fn link_ended(&mut self) {
        self.link_since_ms = None;
    }

    // ---- time ----

    fn delivers(&self) -> bool {
        !self.history_full && matches!(self.state, PumpState::Active | PumpState::ActiveAlt)
    }

    /// GUESS G58: the regular notifications (F11) come in every state of the patch. The field
    /// logs hold them for an active patch and for a patch with an occlusion only.
    fn regular_notes(&self) -> bool {
        self.config.timing == Timing::Field && self.link_since_ms.is_some()
    }

    /// The moment of the next thing that the patch does by itself.
    fn next_due(&self) -> Option<u64> {
        if self.history_full {
            return None;
        }
        let mut due: Option<u64> = None;
        let mut take = |at: Option<u64>| {
            if let Some(at) = at {
                due = Some(due.map_or(at, |so_far| so_far.min(at)));
            }
        };
        take(self.bolus.map(|bolus| bolus.next_step_ms));
        take(self.temp_end_ms);
        take(self.prime_start_ms.map(|_| self.prime_next_ms));
        take(self.eject_end_ms);
        take(self.storage_note_ms);
        if self.regular_notes() {
            take(Some(self.next_regular_ms));
            take(Some(self.next_minute_ms));
        }
        if let Some(run) = self.basal.filter(|run| self.delivers() && run.basal_type == BASAL_STANDARD) {
            let minute = self.minute_of_day();
            if self.profile.rate_at(minute) != run.rate_steps {
                // The clock was set, or the profile is new: the rate is put right at once.
                take(Some(self.now_ms));
            } else if let Some(minutes) = self.profile.minutes_to_rate_change(minute, run.rate_steps) {
                let change = (i64::from(minute) + i64::from(minutes)) * 60_000;
                take(Some(self.now_ms.saturating_add((change - self.local_ms_of_day()).max(1) as u64)));
            }
            // The next full hour of the pump clock, see the hour rule in `fire`.
            take(Some(self.now_ms.saturating_add(self.millis_to_next(3_600_000))));
        }
        due
    }

    /// Lets the time go on to `target_ms` and does what the patch does by itself on the way.
    /// Each notification comes with the moment it was made.
    pub(crate) fn advance_to(&mut self, target_ms: u64, timed: &mut Vec<(u64, Vec<u8>)>) {
        // One step may come due at a moment that is already here (a rate that is put right at
        // once). A second one in a row means that the time cannot go on, which only happens at
        // the largest number: the loop ends there.
        let mut stood_still = false;
        while let Some(due) = self.next_due().filter(|&due| due <= target_ms) {
            if due <= self.now_ms {
                if stood_still {
                    break;
                }
                stood_still = true;
            } else {
                stood_still = false;
            }
            let due = due.max(self.now_ms);
            let mut notes = Notes::new();
            self.accrue(due, &mut notes);
            self.now_ms = due;
            self.fire(&mut notes);
            timed.extend(notes.into_iter().map(|note| (due, note)));
        }
        let mut notes = Notes::new();
        self.accrue(target_ms, &mut notes);
        self.now_ms = self.now_ms.max(target_ms);
        timed.extend(notes.into_iter().map(|note| (target_ms, note)));
    }

    /// Counts the basal insulin up to `to_ms`.
    fn accrue(&mut self, to_ms: u64, notes: &mut Notes) {
        let elapsed = to_ms.saturating_sub(self.accrued_ms);
        self.accrued_ms = self.accrued_ms.max(to_ms);
        if !self.delivers() {
            return;
        }
        let Some(run) = self.basal.as_mut() else {
            return;
        };
        run.micro = run.micro.saturating_add(u64::from(run.rate_steps).saturating_mul(elapsed));
        let steps = (run.micro / 3_600_000).min(u64::from(self.reservoir)) as u16;
        run.micro %= 3_600_000;
        if steps > 0 {
            // DRIVER D03: the reservoir goes down with what is given (the Kotlin driver shows
            // the reservoir of the status as the insulin left).
            run.delivered_steps = run.delivered_steps.saturating_add(steps);
            self.reservoir -= steps;
            self.basal_steps_today = self.basal_steps_today.saturating_add(u32::from(steps));
        }
        if self.reservoir == 0 {
            self.reservoir_is_empty(notes);
        }
    }

    /// Does everything that is due now.
    fn fire(&mut self, notes: &mut Notes) {
        let now = self.now_ms;
        if self.regular_notes() {
            if self.next_regular_ms <= now {
                self.next_regular_ms = now.saturating_add(REGULAR_MILLIS);
                notes.push(self.note(StatusFields { cgm: true, ..Default::default() }));
            }
            if self.next_minute_ms <= now {
                self.next_minute_ms = now.saturating_add(self.millis_to_next(60_000));
                notes.push(self.note(StatusFields { cgm: true, auto_status: Some(AUTO_STATUS), ..Default::default() }));
            }
        }
        if self.storage_note_ms.is_some_and(|at| at <= now) {
            self.storage_note_ms = None;
            notes.push(self.note_storage());
        }
        if let Some(start) = self.prime_start_ms.filter(|_| self.prime_next_ms <= now) {
            let total = self.config.prime_millis.max(1);
            let elapsed = now.saturating_sub(start);
            if elapsed >= total {
                self.prime_start_ms = None;
                self.prime_progress = PRIME_MAX_PROGRESS as u8;
                // DRIVER D04: after priming the patch tells the state `Primed` (the Kotlin
                // patch session waits for it).
                self.state = PumpState::Primed;
                notes.push(self.note_plain());
            } else {
                // In 128 bits, so that no length of priming can overflow.
                self.prime_progress = (u128::from(PRIME_MAX_PROGRESS) * u128::from(elapsed) / u128::from(total)) as u8;
                // The next step of progress, and never later than the end of priming.
                self.prime_next_ms = now.saturating_add((total / 10).max(1)).min(start.saturating_add(total));
                notes.push(self.note_prime());
            }
        }
        if self.eject_end_ms.is_some_and(|end| end <= now) {
            self.eject_end_ms = None;
            self.state = PumpState::Active;
            notes.push(self.note_activated());
        }
        if let Some(mut bolus) = self.bolus.filter(|bolus| bolus.next_step_ms <= now) {
            // GUESS G43: what the patch runs goes on when the link is down: a bolus runs to
            // its end, a basal goes on. Nothing here asks whether a link is up. No bolus with
            // the link down is in the field logs.
            bolus.delivered_steps += 1;
            let step = self.config.bolus_step_millis.max(1);
            // The first two steps take one step time together, see `Config::bolus_step_millis`.
            bolus.next_step_ms = now.saturating_add(if bolus.delivered_steps == 1 { (step / 2).max(1) } else { step });
            self.reservoir = self.reservoir.saturating_sub(1);
            self.bolus_steps_today = self.bolus_steps_today.saturating_add(1);
            self.bolus = Some(bolus);
            if bolus.delivered_steps >= bolus.amount_steps {
                self.end_bolus(notes);
            } else if self.reservoir == 0 {
                self.reservoir_is_empty(notes);
            } else if bolus.delivered_steps % self.config.bolus_notify_steps.max(1) == 0 {
                notes.push(self.note_bolus_progress());
            }
        }
        if self.temp_end_ms.is_some_and(|end| end <= now) {
            // FIELD F16: a temporary basal of 30 minutes ends by itself on time, and the basal
            // of the profile starts with the next sequence number [3, one per firmware]. With
            // the link up the patch tells it in a notification with the basal and the storage
            // field. The record of the temporary basal has the end reason 0, as a cancelled
            // one. Three cases of one length are not a proof for every length and every state.
            self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, self.profile.rate_at(self.minute_of_day()))));
            notes.push(self.note_basal_change());
        }
        if let Some(run) = self.basal.filter(|run| self.delivers() && run.basal_type == BASAL_STANDARD) {
            let rate = self.profile.rate_at(self.minute_of_day());
            // FIELD F17: a standard basal ends and a new one starts exactly at a full hour of
            // the pump clock, also when the rate does not change [2]; a temporary basal runs
            // across a full hour in one piece [6].
            // GUESS G07: this happens at every full hour, the same happens when the profile
            // changes its rate at another minute, and the patch tells it as it tells the end of
            // a temporary basal.
            if (self.pump_millis().rem_euclid(3_600_000) == 0 && run.start_ms < now) || rate != run.rate_steps {
                self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, rate)));
                notes.push(self.note_basal_change());
            }
        }
    }

    // ---- the history, the basal and the bolus ----

    /// Adds a record to the history. False when the history is full; the emulator then stops
    /// for good, see [`Patch::history_full`].
    ///
    /// GUESS G48: the sequence number of the history never wraps. The field logs show no patch
    /// near 65535 records, so the emulator stops there, where a test can see it, and does not
    /// guess what comes after.
    fn push_record(&mut self, record: Record) -> bool {
        if self.records.len() >= MAX_RECORDS {
            self.history_full = true;
            self.bolus = None;
            self.temp_end_ms = None;
            self.storage_note_ms = None;
            return false;
        }
        self.records.push(record);
        true
    }

    /// Ends the basal that runs, with `reason`, and starts `next`.
    ///
    /// FIELD F05: a basal that runs has no record. Its record is written when it ends, with the
    /// next sequence number, and the basal that starts then is told with that same number: when
    /// a basal command answers with the sequence number B, record B is the basal that just
    /// ended, its end is the start of the new one, and its end reason is 0 [73/73]. The start of
    /// a basal record is the end of the one before [102/102], and the numbers have no gap.
    fn change_basal(&mut self, reason: u8, next: Option<(u8, u16)>) {
        self.temp_end_ms = None;
        let now = self.pump_seconds();
        if let Some(run) = self.basal.take() {
            self.push_record(Record::Basal {
                basal_type: run.basal_type,
                rate_steps: run.rate_steps,
                start_seconds: run.start_seconds,
                end_seconds: now,
                end_reason: reason,
                delivered_steps: run.delivered_steps,
            });
        }
        if let Some((basal_type, rate_steps)) = next.filter(|_| !self.history_full) {
            self.basal =
                Some(RunningBasal { basal_type, rate_steps, sequence: self.sequence(), start_seconds: now, start_ms: self.now_ms, delivered_steps: 0, micro: 0 });
        }
    }

    /// Ends the bolus that runs, with what was given so far, and writes its record.
    fn end_bolus(&mut self, notes: &mut Notes) {
        let Some(bolus) = self.bolus.take() else {
            return;
        };
        self.last_bolus = (true, bolus.delivered_steps);
        // DRIVER D05: a bolus that ended has a record in the history, with the amount that was
        // asked and the amount that was given. The Kotlin driver reads it after every bolus and
        // takes the given amount from it.
        // FIELD F06 (a part): the storage field moves when the bolus ends, not when it starts
        // [10/10].
        self.push_record(Record::Bolus { start_seconds: bolus.start_seconds, amount_steps: bolus.amount_steps, delivered_steps: bolus.delivered_steps });
        match self.config.bolus_end {
            // FIELD F19: the end of a bolus is told with the bolus (done), the reservoir, the
            // storage field and the CGM field [6], or with the bolus, the basal and the
            // reservoir and no storage field, and the storage field follows [4].
            BolusEnd::WithStorage => notes.push(self.note_bolus_done()),
            BolusEnd::StorageLater => {
                notes.push(self.note(StatusFields {
                    bolus: Some(self.last_bolus),
                    basal: self.basal(),
                    no_basal: self.basal.is_none(),
                    reservoir: Some(self.reservoir),
                    ..Default::default()
                }));
                self.storage_note_ms = Some(self.now_ms.saturating_add(BOLUS_STORAGE_MILLIS));
            }
        }
    }

    fn reservoir_is_empty(&mut self, notes: &mut Notes) {
        // GUESS G08: with an empty reservoir the patch stops by itself, tells the state
        // `ReservoirEmpty`, and does what it does at an occlusion (F13). Not in the field logs.
        self.stop_by_fault(PumpState::ReservoirEmpty, 9, notes);
    }

    /// The patch stops with a fault.
    ///
    /// FIELD F13: what a patch does at an occlusion [2 events]: the record of the temporary
    /// basal that ran ends with the reason 7, no other basal starts, and an alarm record (kind
    /// 3) follows; on one firmware a record of kind 10 comes between the two. The patch tells
    /// the fault in a notification with the basal bit, the reservoir, the storage field, the
    /// alarm field and the CGM field, in which the basal field is ONE byte 0 and not 12 bytes;
    /// and it tells the alarm in a notification with the alarm field (flags 0x40, parameter 0),
    /// the CGM field and the auto status.
    /// GUESS G10: every other fault has the shape of the occlusion with its own end reason; a
    /// bolus that runs ends with what was given, with its record and its notification first;
    /// and the two notifications come in this order, at once.
    fn stop_by_fault(&mut self, state: PumpState, end_reason: u8, notes: &mut Notes) {
        self.end_bolus(notes);
        self.eject_end_ms = None;
        self.storage_note_ms = None;
        self.change_basal(end_reason, None);
        if self.config.firmware == Firmware::Middle {
            self.push_record(Record::Other { kind: 10 });
        }
        self.push_record(Record::Other { kind: RECORD_TYPE_ALARM });
        self.state = state;
        self.alarm_flags = FAULT_ALARM_FLAGS;
        if self.history_full {
            return;
        }
        notes.push(self.note_fault());
        notes.push(self.note(StatusFields { alarm: Some((self.alarm_flags, 0)), cgm: true, auto_status: Some(AUTO_STATUS), ..Default::default() }));
    }

    // ---- what a test makes the patch do ----

    /// The patch suspends by itself, as when it gave more than its hourly or daily limit.
    /// False, and nothing changes, for a state that is not one of the three this emulator can
    /// do, or when the patch is not active.
    pub(crate) fn suspend_by_patch(&mut self, state: PumpState, notes: &mut Notes) -> bool {
        // The position in `BasalEndReason` of each suspend.
        let end_reason = match state {
            PumpState::HourlyMaxSuspended => 4,
            PumpState::DailyMaxSuspended => 5,
            PumpState::Suspended => 6,
            _ => return false,
        };
        if !self.delivers() {
            return false;
        }
        // SEEN S07: a basal record can end with the reason "more than the maximum per hour"
        // (`GetRecordPacketTest`, `handleResponseGivenBasalRecordWhenStandardAndSuspendEndReason...`
        // and `...WhenTempAndSuspendEndReason...`).
        // GUESS G09: at a suspend by the patch the basal that runs ends with the reason of the
        // suspend and no other basal starts, as at a fault (F13); a bolus that runs ends with
        // what was given. No suspend is in the field logs.
        self.end_bolus(notes);
        self.storage_note_ms = None;
        self.suspend_seconds = Some(self.pump_seconds());
        self.change_basal(end_reason, None);
        self.state = state;
        if !self.history_full {
            notes.push(self.note_suspended());
        }
        true
    }

    /// The patch stops with a fault. False for a state that is not a fault state, or when the
    /// patch is not activated.
    pub(crate) fn fault(&mut self, state: PumpState, notes: &mut Notes) -> bool {
        // The position in `BasalEndReason` of each fault.
        let end_reason = match state {
            PumpState::Occlusion => 7,
            PumpState::Expired => 8,
            PumpState::ReservoirEmpty => 9,
            PumpState::PatchFault => 10,
            PumpState::PatchFault2 => 11,
            PumpState::BaseFault => 12,
            PumpState::BatteryOut => 13,
            PumpState::NoCalibration => 14,
            _ => return false,
        };
        if self.patch_id.is_none() || self.state == PumpState::Stopped || self.history_full {
            return false;
        }
        self.stop_by_fault(state, end_reason, notes);
        true
    }

    /// Sets the alarm flags of the status and tells them.
    pub(crate) fn set_alarm_flags(&mut self, flags: u16, notes: &mut Notes) {
        // GUESS G11: an alarm flag that a test sets is told as the alarm of a fault is told
        // (F13): the alarm field, the CGM field and the auto status. The field logs hold the
        // flags 0x40 only.
        self.alarm_flags = flags;
        notes.push(self.note(StatusFields { alarm: Some((flags, 0)), cgm: true, auto_status: Some(AUTO_STATUS), ..Default::default() }));
    }

    pub(crate) fn set_battery(&mut self, a_raw: u16, b_raw: u16) {
        self.battery_a = a_raw & 0xfff;
        self.battery_b = b_raw & 0xfff;
    }

    /// Writes the daily total record of the insulin counted so far, and starts the count again.
    /// False before the patch is activated.
    pub(crate) fn close_day(&mut self, notes: &mut Notes) -> bool {
        if self.patch_id.is_none() || self.history_full {
            return false;
        }
        // GUESS G12: that a patch writes a daily total record, and when. Here a test asks for
        // it. The layout of the record is SEEN, see `Record::answer_fields`. No record of this
        // kind is in the field logs.
        let basal_units = self.basal_steps_today as f32 * 0.05;
        let total_units = self.basal_steps_today.saturating_add(self.bolus_steps_today) as f32 * 0.05;
        if !self.push_record(Record::Tdd { seconds: self.pump_seconds(), total_units, basal_units }) {
            return false;
        }
        self.basal_steps_today = 0;
        self.bolus_steps_today = 0;
        notes.push(self.note_storage());
        true
    }

    /// Writes a record of the kind 3, 10 or 12 and tells the new sequence number. False for
    /// another kind, and before the patch is activated.
    pub(crate) fn write_other_record(&mut self, kind: u8, notes: &mut Notes) -> bool {
        if !matches!(kind, 3 | 10 | 12) || self.patch_id.is_none() || self.history_full {
            return false;
        }
        // GUESS G57: when a patch writes a record of kind 12, and what it means. The field logs
        // hold 3 of them. Here a test asks for one.
        if !self.push_record(Record::Other { kind }) {
            return false;
        }
        notes.push(self.note_storage());
        true
    }

    // ---- the notifications ----

    fn storage(&self) -> Option<(u16, u16)> {
        self.patch_id.map(|id| (self.sequence(), id))
    }

    fn note(&self, fields: StatusFields) -> Vec<u8> {
        Bytes::default().u8(self.state.byte()).bytes(&fields.encode()).0
    }

    /// SEEN S08: while a bolus runs, a notification holds the bolus field (not done, the steps
    /// given), the reservoir and the CGM field (`NotificationPacketTest`,
    /// `handleNotificationGivenBolusInProgressThenDataSaved`).
    fn note_bolus_progress(&self) -> Vec<u8> {
        let delivered = self.bolus.map_or(self.last_bolus.1, |bolus| bolus.delivered_steps);
        self.note(StatusFields { bolus: Some((false, delivered)), reservoir: Some(self.reservoir), cgm: true, ..Default::default() })
    }

    /// SEEN S09: at the end of a bolus a notification holds the bolus field (done, the steps
    /// given), the reservoir, the storage field with the new sequence number, and the CGM field
    /// (`NotificationPacketTest`, `handleNotificationGivenBolusFinishedThenDataSaved`).
    fn note_bolus_done(&self) -> Vec<u8> {
        self.note(StatusFields { bolus: Some(self.last_bolus), reservoir: Some(self.reservoir), storage: self.storage(), cgm: true, ..Default::default() })
    }

    /// SEEN S10: a notification that tells the basal holds the basal field, the reservoir and
    /// the auto status field (`NotificationPacketTest`,
    /// `handleNotificationGivenBasalDataThenDataSaved`).
    fn note_basal(&self) -> Vec<u8> {
        self.note(StatusFields { basal: self.basal(), reservoir: Some(self.reservoir), auto_status: Some(AUTO_STATUS), ..Default::default() })
    }

    /// The notification of a basal that started by itself: the basal and the storage field
    /// (F16).
    fn note_basal_change(&self) -> Vec<u8> {
        self.note(StatusFields { basal: self.basal(), storage: self.storage(), ..Default::default() })
    }

    /// SEEN S11: a notification can hold the storage field and the CGM field alone
    /// (`NotificationPacketTest`, `handleNotificationGivenSequenceAndOtherDataThenDataSaved`).
    fn note_storage(&self) -> Vec<u8> {
        self.note(StatusFields { storage: self.storage(), cgm: true, ..Default::default() })
    }

    /// GUESS G13: while it primes, the patch tells its progress in a notification with the
    /// setup field alone. The Kotlin driver reads that field into `primeProgress`. No prime is
    /// in the field logs.
    fn note_prime(&self) -> Vec<u8> {
        self.note(StatusFields { prime_progress: Some(self.prime_progress), ..Default::default() })
    }

    /// GUESS G14: a change of state before activation is told with the reservoir and the
    /// battery. Not in the field logs.
    fn note_plain(&self) -> Vec<u8> {
        self.note(StatusFields { reservoir: Some(self.reservoir), battery: Some((self.battery_a, self.battery_b)), ..Default::default() })
    }

    /// DRIVER D06: after activate the patch tells the state `Active` in a notification (the
    /// Kotlin patch session waits for it), and a status of a new patch holds the patch start
    /// time and the storage field together (the Kotlin reader takes a new patch from these two
    /// when the answer of activate was lost).
    fn note_activated(&self) -> Vec<u8> {
        self.note(StatusFields {
            basal: self.basal(),
            reservoir: Some(self.reservoir),
            patch_start_seconds: Some(self.patch_start_seconds),
            storage: self.storage(),
            ..Default::default()
        })
    }

    /// The notification of a fault (F13): the basal bit with one byte 0, the reservoir, the
    /// storage field, the alarm field and the CGM field.
    fn note_fault(&self) -> Vec<u8> {
        self.note(StatusFields {
            no_basal: true,
            reservoir: Some(self.reservoir),
            storage: self.storage(),
            alarm: Some((self.alarm_flags, 0)),
            cgm: true,
            ..Default::default()
        })
    }

    /// SEEN S12: a notification with the state 67 ("more than the maximum per hour") has the
    /// field mask suspend time, basal, reservoir, storage, alarm, auto status, and 17 bytes
    /// after the mask: the lengths of these fields with a basal field of ONE byte
    /// (`NotificationPacketTest`,
    /// `handleNotificationGivenFieldMaskButMessageTooShortThenNothingSaved`). The Kotlin reader
    /// takes the basal field as 12 bytes, so it refuses this message.
    ///
    /// GUESS G40: the other two suspends that the emulator can do are told in the same shape.
    fn note_suspended(&self) -> Vec<u8> {
        self.note(StatusFields {
            suspend_seconds: self.suspend_seconds(),
            no_basal: true,
            reservoir: Some(self.reservoir),
            storage: self.storage(),
            alarm: Some((self.alarm_flags, 0)),
            auto_status: Some(AUTO_STATUS),
            ..Default::default()
        })
    }

    /// The status of the answer of synchronize.
    fn sync_fields(&self) -> StatusFields {
        if self.patch_id.is_none() {
            // GUESS G15: the status of a patch that is not activated: the prime progress while
            // it primes, the reservoir and the battery. Not in the field logs.
            return StatusFields {
                prime_progress: self.prime_start_ms.map(|_| self.prime_progress),
                reservoir: Some(self.reservoir),
                battery: Some((self.battery_a, self.battery_b)),
                ..Default::default()
            };
        }
        if !self.delivers() {
            // FIELD F14: the answer of synchronize of a patch in the state "occlusion" holds
            // the reservoir, the patch start, the battery, the storage field, the alarm field,
            // the patch age and the magneto place, and no bolus and no basal field [4/4].
            // GUESS G16: a patch in another fault state, a stopped patch and a patch that tells
            // `Ejecting` answer in the same shape, and a suspended patch adds the suspend time.
            return StatusFields {
                suspend_seconds: self.suspend_seconds(),
                reservoir: Some(self.reservoir),
                patch_start_seconds: Some(self.patch_start_seconds),
                battery: Some((self.battery_a, self.battery_b)),
                storage: self.storage(),
                alarm: Some((self.alarm_flags, 0)),
                patch_age: Some(self.patch_age()),
                magneto_place: Some(0),
                ..Default::default()
            };
        }
        // SEEN S13: the answer of synchronize of an active patch holds: normal bolus, extended
        // bolus, basal, reservoir, patch start time, battery, storage, patch age, magneto place
        // (`SynchronizePacketTest`, `handleResponseContainingSyncDataThenDataSaved`). With no
        // bolus running, the bolus field tells "done" and the steps of the last bolus. The
        // field logs show the same fields for every active patch [55 answers].
        // GUESS G53: an active patch with an alarm flag adds the alarm field. Not in the field
        // logs.
        StatusFields {
            bolus: Some(self.bolus.map_or(self.last_bolus, |bolus| (false, bolus.delivered_steps))),
            extended_bolus: true,
            basal: self.basal(),
            reservoir: Some(self.reservoir),
            patch_start_seconds: Some(self.patch_start_seconds),
            battery: Some((self.battery_a, self.battery_b)),
            storage: self.storage(),
            alarm: (self.alarm_flags != 0).then_some((self.alarm_flags, 0)),
            patch_age: Some(self.patch_age()),
            magneto_place: Some(0),
            ..Default::default()
        }
    }

    // ---- the commands ----

    /// Does one command and gives its answer. What the patch tells by itself because of the
    /// command goes to `notes`, to be sent after the answer.
    pub(crate) fn handle(&mut self, op_code: u8, parameters: &[u8], link: &mut LinkState, notes: &mut Notes) -> Reply {
        let was_full = self.history_full;
        let reply = self.handle_command(op_code, parameters, link, notes);
        if self.history_full && !was_full {
            // The command needed a record that did not fit. What it changed stays changed, and
            // the answer tells that the emulator has stopped.
            notes.clear();
            return Reply::error(EMU_ERROR_HISTORY_FULL);
        }
        reply
    }

    fn handle_command(&mut self, op_code: u8, parameters: &[u8], link: &mut LinkState, notes: &mut Notes) -> Reply {
        self.commands = self.commands.saturating_add(1);
        if op_code == OP_AUTHORIZE {
            return self.authorize(parameters, link);
        }
        if !link.authorized {
            // GUESS G17: a command on a link that is not authorized gets an error answer. Not
            // in the field logs.
            return Reply::error(EMU_ERROR_NOT_AUTHORIZED);
        }
        if self.history_full {
            return Reply::error(EMU_ERROR_HISTORY_FULL);
        }
        let activated = self.patch_id.is_some() && self.state != PumpState::Stopped;
        match op_code {
            // DRIVER D07: the answer of get device type is the device type and the serial
            // number (the offsets of Kotlin `GetDeviceTypePacket`).
            OP_GET_DEVICE_TYPE => Reply::ok(Bytes::default().u8(self.config.device_type).u32(self.config.serial).0),
            // DRIVER D08: the answer of get time is the clock of the patch in seconds since
            // 2014, and set time and set time zone set that clock (Kotlin `GetTimePacket`,
            // `SetTimePacket`, `SetTimeZonePacket`; the session sets the time when the clock is
            // more than 10 s off).
            // FIELD F21 (a part): the answer of get time has 2 more bytes after the time, and
            // they are not 0 [68/68]. What they mean is not known; the emulator writes 1 and 2.
            OP_GET_TIME => Reply::ok(Bytes::default().u32(self.pump_seconds()).u8(1).u8(2).0),
            OP_SET_TIME => match parameters {
                [2, time @ ..] if time.len() == 4 => {
                    self.set_clock(u32::from_le_bytes([time[0], time[1], time[2], time[3]]));
                    Reply::ack()
                }
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            // SEEN S14: the answer of set time zone has no fields (`SetTimeZonePacketTest`).
            OP_SET_TIME_ZONE => match parameters {
                [o0, o1, t0, t1, t2, t3] => {
                    self.tz_offset_minutes = i16::from_le_bytes([*o0, *o1]);
                    self.set_clock(u32::from_le_bytes([*t0, *t1, *t2, *t3]));
                    Reply::ack()
                }
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            // DRIVER D09: the answer of synchronize is the state byte and a status (Kotlin
            // `SynchronizePacket`).
            OP_SYNCHRONIZE => Reply::ok(Bytes::default().u8(self.state.byte()).bytes(&self.sync_fields().encode()).0),
            // DRIVER D21: the driver sends subscribe at the end of its handshake and waits for
            // an answer with no fields. The emulator takes it and changes nothing: the patch
            // sends its notifications with or without it (F10).
            OP_SUBSCRIBE => match parameters {
                [_, _] => Reply::ack(),
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            OP_PRIME => {
                // DRIVER D10: prime is sent to a filled patch, and while the driver waits for
                // the end of priming it takes the state `Priming` as "go on waiting" (Kotlin
                // `MedtrumPatchSession.prime` and `awaitPrimingFinished`).
                // GUESS G39: the patch tells the state `Priming` at once, in a notification
                // after the answer of prime.
                // GUESS G19: prime in any other state gets an error answer. No prime is in the
                // field logs.
                if self.state != PumpState::Filled {
                    return Reply::error(ERROR_WRONG_STATE);
                }
                self.state = PumpState::Priming;
                self.prime_start_ms = Some(self.now_ms);
                self.prime_progress = 0;
                self.prime_next_ms = self.now_ms.saturating_add((self.config.prime_millis.max(1) / 10).max(1));
                notes.push(self.note_prime());
                Reply::ack()
            }
            OP_ACTIVATE => self.activate(parameters, link, notes),
            OP_SET_PATCH => match parameters {
                // GUESS G51: set patch is taken only by a patch that was activated and is not
                // stopped; before that it gets an error answer. Not in the field logs.
                [..] if parameters.len() == 11 && !activated => Reply::error(ERROR_WRONG_STATE),
                [alarm, h0, h1, d0, d1, expiration, ..] if parameters.len() == 11 => {
                    self.settings = Some(Settings {
                        expiration: *expiration != 0,
                        alarm_setting: *alarm,
                        hourly_max_steps: u16::from_le_bytes([*h0, *h1]),
                        daily_max_steps: u16::from_le_bytes([*d0, *d1]),
                    });
                    Reply::ack()
                }
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            OP_SET_BOLUS => self.set_bolus(parameters),
            OP_CANCEL_BOLUS => {
                // DRIVER D11: cancel bolus stops the bolus that runs (Kotlin
                // `MedtrumSession.stopBolus`).
                // GUESS G20: the bolus then ends with what was given: a record is written and a
                // "bolus done" notification comes. A cancel with no bolus running is taken.
                // GUESS G44: the cancel works at once and between two steps: the patch gives
                // nothing more after it, and the answer comes before the notification. No
                // cancel bolus is in the field logs.
                if !activated {
                    return Reply::error(ERROR_WRONG_STATE);
                }
                self.end_bolus(notes);
                Reply::ack()
            }
            OP_SET_TEMP_BASAL => self.set_temp_basal(parameters),
            OP_CANCEL_TEMP_BASAL => {
                if !self.delivers() {
                    // F15: the code 8 in the state "occlusion".
                    return Reply::error(ERROR_WRONG_STATE);
                }
                // DRIVER D12: after cancel temp basal the answer tells a basal that is not a
                // temporary one (the Kotlin session reads `tempBasalInProgress` from it).
                // GUESS G21: a cancel with no temporary basal running changes nothing and
                // answers the basal that runs. Not in the field logs.
                if self.temp_end_ms.is_some() {
                    self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, self.profile.rate_at(self.minute_of_day()))));
                    self.storage_note_ms = Some(self.now_ms.saturating_add(STORAGE_NOTE_MILLIS));
                }
                self.basal_reply()
            }
            OP_SET_BASAL_PROFILE => match parameters {
                [1, profile @ ..] => {
                    if !self.delivers() {
                        return Reply::error(ERROR_WRONG_STATE);
                    }
                    let Some(profile) = Profile::parse(profile) else {
                        return Reply::error(EMU_ERROR_BAD_PARAMETER);
                    };
                    // GUESS G22: a new basal profile ends the basal that runs, also a temporary
                    // one, and starts a standard basal with a new sequence number. The Kotlin
                    // driver cancels a temporary basal first. No set basal profile is in the
                    // field logs.
                    self.profile = profile;
                    self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, self.profile.rate_at(self.minute_of_day()))));
                    self.storage_note_ms = Some(self.now_ms.saturating_add(STORAGE_NOTE_MILLIS));
                    self.basal_reply()
                }
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            OP_RESUME_PUMP => {
                // DRIVER D13: resume pump is sent to a patch that suspended by itself, and the
                // patch is active again after it (Kotlin `MedtrumSession.resumePump`).
                // GUESS G23: resume in a state that is not a suspend gets an error answer;
                // after a resume the standard basal starts and is told with the newest sequence
                // number, and no record is written, since no basal ran. No resume is in the
                // field logs.
                if !suspended_by_patch(self.state) {
                    return Reply::error(ERROR_WRONG_STATE);
                }
                self.state = PumpState::Active;
                self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, self.profile.rate_at(self.minute_of_day()))));
                notes.push(self.note_basal_change());
                Reply::ack()
            }
            OP_CLEAR_ALARM => match parameters {
                // GUESS G24: clear alarm is taken with any number and clears the alarm flags.
                // No clear alarm is in the field logs.
                [_, _] if activated => {
                    self.alarm_flags = 0;
                    Reply::ack()
                }
                [_, _] => Reply::error(ERROR_WRONG_STATE),
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            OP_STOP_PATCH => self.stop_patch(notes),
            OP_GET_RECORD => match parameters {
                [i0, i1, p0, p1] => {
                    let index = u16::from_le_bytes([*i0, *i1]);
                    let asked_patch = u16::from_le_bytes([*p0, *p1]);
                    // GUESS G26: get record with another patch id than the one of the patch, or
                    // with an index that has no record, gets an error answer. Not in the field
                    // logs.
                    let (Some(patch_id), Some(record)) = (self.patch_id, self.records.get(usize::from(index).wrapping_sub(1))) else {
                        return Reply::error(EMU_ERROR_BAD_PARAMETER);
                    };
                    if asked_patch != patch_id {
                        return Reply::error(EMU_ERROR_BAD_PARAMETER);
                    }
                    Reply::ok(record.answer_fields(self.config.serial, patch_id, index, self.config.firmware))
                }
                _ => Reply::error(EMU_ERROR_BAD_PARAMETER),
            },
            // GUESS G27: an op code that the emulator does not know gets an error answer.
            _ => Reply::error(EMU_ERROR_UNKNOWN_COMMAND),
        }
    }

    fn authorize(&mut self, parameters: &[u8], link: &mut LinkState) -> Reply {
        let [role, t0, t1, t2, t3, k0, k1, k2, k3] = *parameters else {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        };
        let token = u32::from_le_bytes([t0, t1, t2, t3]);
        let key = u32::from_le_bytes([k0, k1, k2, k3]);
        // DRIVER D16: the key of authorize is made from the serial number of the pump (Kotlin
        // `Crypt.keyGen`), and a patch that was activated answers only the session token it
        // was activated with (Kotlin `MedtrumHandover`: the token is what lets the next device
        // go on with the patch).
        // GUESS G28: a wrong key, a wrong token and a role byte that is not 2 get an error
        // answer, and the link stays not authorized. No refused authorize is in the field logs.
        let good_key = key_gen(i64::from(self.config.serial)) as u32;
        if role != 2 || key != good_key || self.token.is_some_and(|bound| bound != token) {
            link.authorized = false;
            return Reply::error(EMU_ERROR_NOT_AUTHORIZED);
        }
        link.authorized = true;
        link.token = token;
        // SEEN S16: the answer of authorize is one byte 2, the device type, the three numbers
        // of the software version and two more bytes (`ReadDataPacketTest`,
        // `givenCorrectBytesOneChunkExpectPacketNotFailed`). The bytes after the version are 0
        // here; what they mean is not known. Their number is the one of the firmware (F21).
        let [v0, v1, v2] = self.config.sw_version;
        let mut fields = Bytes::default().u8(2).u8(self.config.device_type).u8(v0).u8(v1).u8(v2).0;
        fields.resize(self.config.firmware.authorize_len(), 0);
        Reply::ok(fields)
    }

    fn set_clock(&mut self, pump_seconds: u32) {
        self.clock_offset_ms = (i64::from(pump_seconds) * 1000).saturating_sub(self.now_signed());
        if self.link_since_ms.is_some() {
            self.next_minute_ms = self.now_ms.saturating_add(self.millis_to_next(60_000));
        }
    }

    /// A notification with the state of the patch and a few values, for the failure switch that
    /// puts one more notification between two packets of an answer.
    pub(crate) fn status_note(&self) -> Vec<u8> {
        if self.patch_id.is_some() {
            self.note_storage()
        } else {
            self.note_plain()
        }
    }

    fn stop_patch(&mut self, notes: &mut Notes) -> Reply {
        // DRIVER D14: the Kotlin patch session sends stop patch in every state from `Priming`
        // on that is not a fault state, reads a sequence number and a patch id from the
        // answer, and then waits for the state `Stopped`. It does not send stop patch to a
        // patch in a fault state or in a state up to `Filled`
        // (`MedtrumPatchSession.deactivate` and `needsForcedEnd`).
        let activated = self.patch_id.is_some();
        let runs = self.delivers() || suspended_by_patch(self.state) || matches!(self.state, PumpState::Paused | PumpState::Ejecting);
        if activated && runs {
            // SEEN S15: the answer of stop patch is a sequence number and the patch id
            // (`StopPatchPacketTest`).
            // GUESS G25: the sequence number is the one of the record of the basal that the
            // stop ended, as for a basal command (F05), and that record has the end reason
            // "discard". A bolus that runs ends first. No stop patch is in the field logs.
            self.end_bolus(notes);
            self.eject_end_ms = None;
            self.storage_note_ms = None;
            self.change_basal(END_STOP_DISCARD, None);
            self.state = PumpState::Stopped;
            // DRIVER D15: after the answer the patch tells the state `Stopped` (the Kotlin
            // patch session waits 10 s for it).
            notes.push(self.note_storage());
            return Reply::ok(Bytes::default().u16(self.sequence()).u16(self.patch_id.unwrap_or(0)).0);
        }
        if !activated && matches!(self.state, PumpState::Priming | PumpState::Primed | PumpState::Ejecting | PumpState::Ejected) {
            // GUESS G41: a patch that primes or is primed, and is not activated, takes stop
            // patch, because the driver sends it there and waits for `Stopped`: priming ends,
            // the patch is stopped for good, and the answer tells the sequence number 0 and
            // the patch id 0, since the patch has neither.
            self.prime_start_ms = None;
            self.eject_end_ms = None;
            self.state = PumpState::Stopped;
            notes.push(self.note_plain());
            return Reply::ok(Bytes::default().u16(0).u16(0).0);
        }
        // GUESS G42: stop patch gets an error answer in a fault state and in a state up to
        // `Filled`, where the driver does not send it, and on a patch that is stopped already.
        Reply::error(ERROR_WRONG_STATE)
    }

    fn activate(&mut self, parameters: &[u8], link: &LinkState, notes: &mut Notes) -> Reply {
        // DRIVER D17: activate is sent to a primed patch (Kotlin `MedtrumPatchSession.activate`).
        // GUESS G29: activate in any other state gets an error answer. No activate is in the
        // field logs.
        if self.state != PumpState::Primed && self.state != PumpState::Ejected {
            return Reply::error(ERROR_WRONG_STATE);
        }
        let Some((head, profile)) = parameters.split_first_chunk::<14>() else {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        };
        let Some(profile) = Profile::parse(profile) else {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        };
        self.settings = Some(Settings {
            expiration: head[2] != 0,
            alarm_setting: head[3],
            hourly_max_steps: u16::from_le_bytes([head[7], head[8]]),
            daily_max_steps: u16::from_le_bytes([head[9], head[10]]),
        });
        self.profile = profile;
        self.patch_id = Some(self.config.new_patch_id);
        // GUESS G30: the patch takes the session token of the link at the moment it is
        // activated. Before that it answers an authorize with any token.
        self.token = Some(link.token);
        self.patch_start_seconds = self.pump_seconds();
        self.records.clear();
        self.accrued_ms = self.now_ms;
        // SEEN S17: the answer of activate is the patch id in 4 bytes, the time of the patch,
        // and a standard basal with the sequence number 1 (`ActivatePacketTest`).
        // GUESS G56: record 1, which that number names (F05), is a basal record of the type
        // "prime" with the rate 0 that starts and ends at the activation. The Kotlin driver
        // never reads record 1.
        let now = self.pump_seconds();
        self.basal = Some(RunningBasal { basal_type: BASAL_PRIME, rate_steps: 0, sequence: 0, start_seconds: now, start_ms: self.now_ms, delivered_steps: 0, micro: 0 });
        self.change_basal(END_SUCCESS, Some((BASAL_STANDARD, self.profile.rate_at(self.minute_of_day()))));
        if self.config.eject_millis == 0 {
            // DRIVER D18: after activate the Android wizard and the Kotlin patch session wait
            // for `Active` and go on waiting in `Primed`; `Ejecting` is not one of the states
            // they wait in. So the emulator goes from `Primed` to `Active` at once, and tells
            // `Ejecting` only when a test sets `eject_millis`.
            self.state = PumpState::Active;
            notes.push(self.note_activated());
        } else {
            self.state = PumpState::Ejecting;
            self.eject_end_ms = Some(self.now_ms.saturating_add(self.config.eject_millis));
        }
        let basal = self.basal().map(|basal| basal.answer_block()).unwrap_or_default();
        Reply::ok(Bytes::default().u32(u32::from(self.config.new_patch_id)).u32(self.pump_seconds()).bytes(&basal).0)
    }

    fn set_bolus(&mut self, parameters: &[u8]) -> Reply {
        let [1, s0, s1, 0] = *parameters else {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        };
        let amount_steps = u16::from_le_bytes([s0, s1]);
        // GUESS G31: a bolus is refused with an error answer when the patch is not active,
        // when a bolus already runs, when the amount is 0 and when the reservoir holds less
        // than the amount. No refused bolus is in the field logs.
        if !self.delivers() || self.bolus.is_some() {
            return Reply::error(ERROR_WRONG_STATE);
        }
        if amount_steps == 0 || amount_steps > self.reservoir {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        }
        // DRIVER D19: the answer of set bolus comes when the bolus starts, not when it ends:
        // the Kotlin session waits for the progress notifications after it.
        // FIELD F06: the answer of set bolus has 8 field bytes: the sequence number that the
        // record of the bolus will get (the newest one plus 1), the patch id and the start time
        // [10/10].
        // GUESS G54: when another record is written before the bolus ends, the record of the
        // bolus gets the next free number, which is then not the one that was told.
        let step = self.config.bolus_step_millis.max(1);
        let bolus = RunningBolus {
            amount_steps,
            delivered_steps: 0,
            start_seconds: self.pump_seconds(),
            told_sequence: self.sequence().saturating_add(1),
            next_step_ms: self.now_ms.saturating_add((step / 2).max(1)),
        };
        self.bolus = Some(bolus);
        Reply::ok(Bytes::default().u16(bolus.told_sequence).u16(self.patch_id.unwrap_or(0)).u32(bolus.start_seconds).0)
    }

    fn set_temp_basal(&mut self, parameters: &[u8]) -> Reply {
        let [6, r0, r1, d0, d1] = *parameters else {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        };
        let rate_steps = u16::from_le_bytes([r0, r1]);
        let minutes = u16::from_le_bytes([d0, d1]);
        // GUESS G32: a temporary basal is refused with an error answer when the patch is not
        // active and when its length is 0. A temporary basal set while one runs takes its
        // place; the Kotlin driver cancels the old one first. No refused set temp basal is in
        // the field logs.
        if !self.delivers() {
            return Reply::error(ERROR_WRONG_STATE);
        }
        if minutes == 0 {
            return Reply::error(EMU_ERROR_BAD_PARAMETER);
        }
        self.change_basal(END_SUCCESS, Some((BASAL_ABSOLUTE_TEMP, rate_steps)));
        self.temp_end_ms = Some(self.now_ms.saturating_add(u64::from(minutes) * 60_000));
        self.storage_note_ms = Some(self.now_ms.saturating_add(STORAGE_NOTE_MILLIS));
        self.basal_reply()
    }

    /// SEEN S18: the answer of set temp basal, cancel temp basal and set basal profile is the
    /// basal that runs now: type, rate, sequence number, patch id, start (`SetTempBasalPacketTest`,
    /// `CancelTempBasalPacketTest`, `SetBasalProfilePacketTest`). A new basal has a new sequence
    /// number.
    fn basal_reply(&self) -> Reply {
        Reply::ok(self.basal().map(|basal| basal.answer_block()).unwrap_or_default())
    }
}

#[cfg(test)]
mod tests {
    use super::{fault_state, suspended_by_patch};
    use medtrum_core::PumpState;

    /// The rule is written twice, here and in the driver core. They must agree for every state.
    #[test]
    fn the_suspend_rule_is_the_one_of_the_driver_core() {
        let mut suspended = 0;
        for state in PumpState::ALL {
            assert_eq!(suspended_by_patch(state), state.is_suspended_by_pump(), "{state:?}");
            suspended += usize::from(suspended_by_patch(state));
        }
        assert_eq!(suspended, 6);
        assert_eq!(PumpState::ALL.iter().filter(|state| fault_state(**state)).count(), 8);
    }
}
