// Medtrum driver core - MTRDIAB
//! The pump status: what a notification and the answer of synchronize tell.
//! Kotlin: `NotificationPacket` and `SynchronizePacket.handleResponse`.
//!
//! A status is a field mask of 2 bytes, then the fields that the mask names, one after the
//! other, in the order of the bits:
//!
//! ```text
//! bit      field                 bytes
//! 0x0001   suspend time          4
//! 0x0002   normal bolus          3
//! 0x0004   extended bolus        3
//! 0x0008   basal                 12
//! 0x0010   setup (prime)         1
//! 0x0020   reservoir             2
//! 0x0040   patch start time      4
//! 0x0080   battery               3
//! 0x0100   storage               4
//! 0x0200   alarm                 4
//! 0x0400   patch age             4
//! 0x0800   magneto place         2
//! 0x1000   CGM (not used)        5
//! 0x2000   command confirm       2
//! 0x4000   auto status           2
//! 0x8000   legacy                2
//! ```
//!
//! The Kotlin code reads the fields and writes them into the pump state object as it goes.
//! Here the result is a plain value, [`StatusFields`]; what to do with it is the work of the
//! caller. Nothing is kept between two calls.

use crate::bytes::{le_uint, u16_at};
use crate::command::{check_answer, AnswerError, Expected};
use crate::enums::{BasalType, PumpState};
use crate::num::steps_to_units;
use crate::read::Message;
use crate::time::pump_seconds_to_unix_millis;
use core::num::NonZeroU16;

const MASK_SUSPEND: u16 = 0x0001;
const MASK_NORMAL_BOLUS: u16 = 0x0002;
const MASK_EXTENDED_BOLUS: u16 = 0x0004;
const MASK_BASAL: u16 = 0x0008;
const MASK_SETUP: u16 = 0x0010;
const MASK_RESERVOIR: u16 = 0x0020;
const MASK_START_TIME: u16 = 0x0040;
const MASK_BATTERY: u16 = 0x0080;
const MASK_STORAGE: u16 = 0x0100;
const MASK_ALARM: u16 = 0x0200;
const MASK_AGE: u16 = 0x0400;
const MASK_MAGNETO_PLACE: u16 = 0x0800;
const MASK_UNUSED_CGM: u16 = 0x1000;
const MASK_UNUSED_COMMAND_CONFIRM: u16 = 0x2000;
const MASK_UNUSED_AUTO_STATUS: u16 = 0x4000;
const MASK_UNUSED_LEGACY: u16 = 0x8000;

/// The size of the field of each bit, from bit 0 to bit 15. Kotlin: `sizeMap`.
const FIELD_SIZES: [usize; 16] = [4, 3, 3, 12, 1, 2, 4, 3, 4, 4, 4, 2, 5, 2, 2, 2];

/// The most bolus that a status may tell, in units. Kotlin: `bolusDelivered > 50`.
const MAX_BOLUS_UNITS: f64 = 50.0;
/// The highest basal rate that a status may tell, in U/h. Kotlin: `basalRate > 40`.
const MAX_BASAL_UNITS_PER_HOUR: f64 = 40.0;
/// The most insulin in the reservoir that a status may tell. Kotlin: `reservoirValue > 400`.
const MAX_RESERVOIR_UNITS: f64 = 400.0;

/// Why a status was not taken.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StatusError {
    /// Fewer than 2 bytes: no field mask. Kotlin throws (`copyOfRange(0, 2)`).
    NoFieldMask,
    /// Fewer bytes than the fields of the mask need. Kotlin: `handleMaskedMessage` gives false.
    TooShort,
    /// The bolus field tells more than 50 U. Kotlin: false.
    BolusOutOfRange,
    /// The patch id of the basal field or of the storage field is not the known one.
    /// Kotlin: false.
    PatchIdMismatch { got: u16 },
    /// The basal field tells more than 40 U/h. Kotlin: false.
    BasalRateOutOfRange,
    /// The reservoir field tells more than 400 U. Kotlin: false.
    ReservoirOutOfRange,
    /// The basal type is not in the list. Kotlin throws (`enumValues<BasalType>()[...]`), and
    /// by then it has already written the pump state, the suspend time and the bolus fields
    /// of the same message into its state object.
    UnknownBasalType(u8),
    /// Only in the answer of synchronize: the message ends before the end of the extended bolus
    /// field that the mask names. Kotlin throws (`copyOfRange`), after it has written the pump
    /// state.
    ExtendedBolusCut,
}

impl StatusError {
    /// True where the Kotlin code throws an exception; false where it gives `false`.
    #[must_use]
    pub fn kotlin_throws(self) -> bool {
        matches!(self, StatusError::NoFieldMask | StatusError::UnknownBasalType(_) | StatusError::ExtendedBolusCut)
    }
}

/// The bolus field of a status.
///
/// Only a reader of a status makes this value: it cannot be written or changed by hand outside
/// this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BolusStatus {
    pub(crate) bolus_type: u8,
    pub(crate) completed: bool,
    pub(crate) delivered_steps: u16,
}

impl BolusStatus {
    /// The low 7 bits of the first byte. Kotlin: `bolusType`.
    #[must_use]
    pub const fn bolus_type(&self) -> u8 {
        self.bolus_type
    }

    /// The high bit of the first byte: the bolus is done. Kotlin: `bolusCompleted`.
    #[must_use]
    pub const fn completed(&self) -> bool {
        self.completed
    }

    /// The insulin given so far, in steps of 0.05 U.
    #[must_use]
    pub const fn delivered_steps(&self) -> u16 {
        self.delivered_steps
    }

    /// The insulin given so far, in units. Kotlin: `toInt() * 0.05`.
    #[must_use]
    pub fn delivered_units(&self) -> f64 {
        steps_to_units(u32::from(self.delivered_steps))
    }
}

/// The basal field of a status.
///
/// Only a reader of a status makes this value: it cannot be written or changed by hand outside
/// this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalStatus {
    pub(crate) basal_type: BasalType,
    pub(crate) sequence: u16,
    pub(crate) patch_id: u16,
    pub(crate) start_seconds: u32,
    pub(crate) rate_steps: u16,
    pub(crate) delivered_steps: u16,
}

impl BasalStatus {
    /// The kind of basal.
    #[must_use]
    pub const fn basal_type(&self) -> BasalType {
        self.basal_type
    }

    /// The sequence number of the basal.
    #[must_use]
    pub const fn sequence(&self) -> u16 {
        self.sequence
    }

    /// The patch id.
    #[must_use]
    pub const fn patch_id(&self) -> u16 {
        self.patch_id
    }

    /// The start of the basal, in pump seconds (since 2014).
    #[must_use]
    pub const fn start_seconds(&self) -> u32 {
        self.start_seconds
    }

    /// The rate, in steps of 0.05 U/h: the low 12 bits of the last 3 bytes.
    #[must_use]
    pub const fn rate_steps(&self) -> u16 {
        self.rate_steps
    }

    /// What was given, in steps of 0.05 U: the high 12 bits. Kotlin reads it for its log only.
    #[must_use]
    pub const fn delivered_steps(&self) -> u16 {
        self.delivered_steps
    }

    /// The rate in units per hour. Kotlin: `(value and 0xFFF) * 0.05`.
    #[must_use]
    pub fn units_per_hour(&self) -> f64 {
        steps_to_units(u32::from(self.rate_steps))
    }

    /// What was given, in units. Kotlin: `(value shr 12) * 0.05`.
    #[must_use]
    pub fn delivered_units(&self) -> f64 {
        steps_to_units(u32::from(self.delivered_steps))
    }

    /// The start in milliseconds since 1970.
    #[must_use]
    pub fn start_unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.start_seconds)
    }
}

/// The battery field of a status: two numbers of 12 bits.
///
/// Only a reader of a status makes this value: it cannot be written or changed by hand outside
/// this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BatteryStatus {
    pub(crate) voltage_a_raw: u16,
    pub(crate) voltage_b_raw: u16,
}

impl BatteryStatus {
    /// The low 12 bits. Kotlin: `batteryVoltage_A` before the division.
    #[must_use]
    pub const fn voltage_a_raw(&self) -> u16 {
        self.voltage_a_raw
    }

    /// The high 12 bits. Kotlin: `batteryVoltage_B` before the division.
    #[must_use]
    pub const fn voltage_b_raw(&self) -> u16 {
        self.voltage_b_raw
    }

    /// Kotlin: `(parameter and 0xFFF) / 512.0`.
    #[must_use]
    pub fn voltage_a(&self) -> f64 {
        f64::from(self.voltage_a_raw) / 512.0
    }

    /// Kotlin: `(parameter shr 12) / 512.0`.
    #[must_use]
    pub fn voltage_b(&self) -> f64 {
        f64::from(self.voltage_b_raw) / 512.0
    }
}

/// The storage field of a status.
///
/// Only a reader of a status makes this value: it cannot be written or changed by hand outside
/// this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StorageStatus {
    pub(crate) sequence: u16,
    pub(crate) patch_id: u16,
}

impl StorageStatus {
    /// The newest sequence number in the history of the pump.
    #[must_use]
    pub const fn sequence(&self) -> u16 {
        self.sequence
    }

    /// The patch id.
    #[must_use]
    pub const fn patch_id(&self) -> u16 {
        self.patch_id
    }
}

/// The alarm field of a status.
///
/// Only a reader of a status makes this value: it cannot be written or changed by hand outside
/// this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AlarmStatus {
    pub(crate) flags: u16,
    pub(crate) parameter: u16,
}

impl AlarmStatus {
    /// One bit per alarm. Kotlin looks at bits 0 to 3 (the first four entries of `AlarmState`).
    #[must_use]
    pub const fn flags(&self) -> u16 {
        self.flags
    }

    /// Kotlin reads it for its log only.
    #[must_use]
    pub const fn parameter(&self) -> u16 {
        self.parameter
    }
}

/// The fields of one status. A field that the mask does not name is `None`.
///
/// Only a reader of a status makes this value ([`parse_status`], [`parse_notification`] and the
/// `decode` of a synchronize request): it cannot be written or changed by hand outside this
/// crate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StatusFields {
    pub(crate) field_mask: u16,
    pub(crate) suspend_seconds: Option<u32>,
    pub(crate) normal_bolus: Option<BolusStatus>,
    pub(crate) extended_bolus_raw: Option<u32>,
    pub(crate) basal: Option<BasalStatus>,
    pub(crate) prime_progress: Option<u8>,
    pub(crate) reservoir_steps: Option<u16>,
    pub(crate) patch_start_seconds: Option<u32>,
    pub(crate) battery: Option<BatteryStatus>,
    pub(crate) storage: Option<StorageStatus>,
    pub(crate) alarm: Option<AlarmStatus>,
    pub(crate) patch_age: Option<u32>,
    pub(crate) magneto_place: Option<u16>,
    pub(crate) unused_cgm_raw: Option<u64>,
    pub(crate) unused_command_confirm: Option<u16>,
    pub(crate) unused_auto_status: Option<u16>,
    pub(crate) unused_legacy: Option<u16>,
}

impl StatusFields {
    /// The field mask as it came (for the answer of synchronize: after the extended bolus bit
    /// was taken out, as Kotlin does).
    #[must_use]
    pub const fn field_mask(&self) -> u16 {
        self.field_mask
    }

    /// When the pump was suspended, in pump seconds. Kotlin: `suspendTime`.
    #[must_use]
    pub const fn suspend_seconds(&self) -> Option<u32> {
        self.suspend_seconds
    }

    /// The bolus that runs or just ended.
    #[must_use]
    pub const fn normal_bolus(&self) -> Option<BolusStatus> {
        self.normal_bolus
    }

    /// The 3 bytes of an extended bolus as one number. Kotlin logs them and does no more.
    #[must_use]
    pub const fn extended_bolus_raw(&self) -> Option<u32> {
        self.extended_bolus_raw
    }

    /// The basal that runs.
    #[must_use]
    pub const fn basal(&self) -> Option<BasalStatus> {
        self.basal
    }

    /// How far priming is. Kotlin: `primeProgress`.
    #[must_use]
    pub const fn prime_progress(&self) -> Option<u8> {
        self.prime_progress
    }

    /// The insulin left, in steps of 0.05 U. Kotlin: `reservoir` before `* 0.05`.
    #[must_use]
    pub const fn reservoir_steps(&self) -> Option<u16> {
        self.reservoir_steps
    }

    /// When the patch was started, in pump seconds. Kotlin: `patchStartTime`.
    #[must_use]
    pub const fn patch_start_seconds(&self) -> Option<u32> {
        self.patch_start_seconds
    }

    /// The battery.
    #[must_use]
    pub const fn battery(&self) -> Option<BatteryStatus> {
        self.battery
    }

    /// The history position and the patch id.
    #[must_use]
    pub const fn storage(&self) -> Option<StorageStatus> {
        self.storage
    }

    /// The alarm flags.
    #[must_use]
    pub const fn alarm(&self) -> Option<AlarmStatus> {
        self.alarm
    }

    /// The age of the patch as the pump tells it. Kotlin: `patchAge`, not converted.
    #[must_use]
    pub const fn patch_age(&self) -> Option<u32> {
        self.patch_age
    }

    /// Kotlin logs it and does no more.
    #[must_use]
    pub const fn magneto_place(&self) -> Option<u16> {
        self.magneto_place
    }

    /// The 5 bytes of the CGM field as one number. Kotlin logs them and does no more.
    #[must_use]
    pub const fn unused_cgm_raw(&self) -> Option<u64> {
        self.unused_cgm_raw
    }

    /// Kotlin logs it and does no more.
    #[must_use]
    pub const fn unused_command_confirm(&self) -> Option<u16> {
        self.unused_command_confirm
    }

    /// Kotlin logs it and does no more.
    #[must_use]
    pub const fn unused_auto_status(&self) -> Option<u16> {
        self.unused_auto_status
    }

    /// Kotlin logs it and does no more.
    #[must_use]
    pub const fn unused_legacy(&self) -> Option<u16> {
        self.unused_legacy
    }

    /// The insulin left in units. Kotlin: `toInt() * 0.05`.
    #[must_use]
    pub fn reservoir_units(&self) -> Option<f64> {
        self.reservoir_steps.map(|steps| steps_to_units(u32::from(steps)))
    }
}

/// The bytes of all fields together: 57. No status needs more.
const ALL_FIELDS_LEN: usize = 57;

/// The known patch id as the Kotlin state holds it: a number where 0 means "none".
///
/// The public readers take `Option<NonZeroU16>`. The pump state object ([`crate::State`]) can
/// hold an id of 4 bytes, which the answer of activate gave; no status is of such a patch, and
/// with this number the check refuses every one, as in Kotlin.
pub(crate) fn known_number(known_patch_id: Option<NonZeroU16>) -> u32 {
    known_patch_id.map_or(0, |known| u32::from(known.get()))
}

/// True when a basal field or a storage field is of another patch than the known one.
/// Kotlin: `state.patchId != 0L && patchId != state.patchId`.
fn other_patch(known_patch_id: u32, patch_id: u16) -> bool {
    known_patch_id != 0 && known_patch_id != u32::from(patch_id)
}

/// Reads the fields that `mask` names from `data`.
/// Kotlin: `handleMaskedMessage` after its first line.
fn parse_fields(mask: u16, data: &[u8], known_patch_id: u32) -> Result<StatusFields, StatusError> {
    // Where each field starts, in the order of the bits. Kotlin: `calculateOffset` and the
    // `offset` that each handler gives back.
    let mut starts: [Option<usize>; 16] = [None; 16];
    let mut needed = 0usize;
    for (bit, (start, &size)) in starts.iter_mut().zip(FIELD_SIZES.iter()).enumerate() {
        if mask & (1u16 << bit) != 0 {
            *start = Some(needed);
            needed += size;
        }
    }
    // Kotlin: `data.size < expectedLength`. More bytes than needed are fine.
    if data.len() < needed {
        return Err(StatusError::TooShort);
    }
    let start_of = |field: u16| -> Option<usize> { starts.get(field.trailing_zeros() as usize).copied().flatten() };
    // The length was checked, so every read below is inside the data. `TooShort` on a read
    // that fails keeps this free of panics if that is ever wrong.
    let number = |at: usize, count: usize| le_uint(data, at, count).ok_or(StatusError::TooShort);

    // The checks of Kotlin `checkDataValidity`, in its order. A notification has no checksum.
    if let Some(at) = start_of(MASK_NORMAL_BOLUS) {
        let delivered = number(at + 1, 2)? as u32;
        if steps_to_units(delivered) > MAX_BOLUS_UNITS {
            return Err(StatusError::BolusOutOfRange);
        }
    }
    if let Some(at) = start_of(MASK_BASAL) {
        let patch_id = number(at + 3, 2)? as u16;
        let rate = (number(at + 9, 3)? & 0xfff) as u32;
        if other_patch(known_patch_id, patch_id) {
            return Err(StatusError::PatchIdMismatch { got: patch_id });
        }
        if steps_to_units(rate) > MAX_BASAL_UNITS_PER_HOUR {
            return Err(StatusError::BasalRateOutOfRange);
        }
    }
    if let Some(at) = start_of(MASK_RESERVOIR) {
        if steps_to_units(number(at, 2)? as u32) > MAX_RESERVOIR_UNITS {
            return Err(StatusError::ReservoirOutOfRange);
        }
    }
    if let Some(at) = start_of(MASK_STORAGE) {
        let patch_id = number(at + 2, 2)? as u16;
        if other_patch(known_patch_id, patch_id) {
            return Err(StatusError::PatchIdMismatch { got: patch_id });
        }
    }

    // The handlers, in the order of the bits.
    let mut fields = StatusFields {
        field_mask: mask,
        suspend_seconds: None,
        normal_bolus: None,
        extended_bolus_raw: None,
        basal: None,
        prime_progress: None,
        reservoir_steps: None,
        patch_start_seconds: None,
        battery: None,
        storage: None,
        alarm: None,
        patch_age: None,
        magneto_place: None,
        unused_cgm_raw: None,
        unused_command_confirm: None,
        unused_auto_status: None,
        unused_legacy: None,
    };
    if let Some(at) = start_of(MASK_SUSPEND) {
        fields.suspend_seconds = Some(number(at, 4)? as u32);
    }
    if let Some(at) = start_of(MASK_NORMAL_BOLUS) {
        let first = number(at, 1)? as u8;
        fields.normal_bolus =
            Some(BolusStatus { bolus_type: first & 0x7f, completed: first & 0x80 != 0, delivered_steps: number(at + 1, 2)? as u16 });
    }
    if let Some(at) = start_of(MASK_EXTENDED_BOLUS) {
        fields.extended_bolus_raw = Some(number(at, 3)? as u32);
    }
    if let Some(at) = start_of(MASK_BASAL) {
        let type_byte = number(at, 1)? as u8;
        let rate_and_delivery = number(at + 9, 3)? as u32;
        fields.basal = Some(BasalStatus {
            basal_type: BasalType::from_index(type_byte).ok_or(StatusError::UnknownBasalType(type_byte))?,
            sequence: number(at + 1, 2)? as u16,
            patch_id: number(at + 3, 2)? as u16,
            start_seconds: number(at + 5, 4)? as u32,
            rate_steps: (rate_and_delivery & 0xfff) as u16,
            delivered_steps: (rate_and_delivery >> 12) as u16,
        });
    }
    if let Some(at) = start_of(MASK_SETUP) {
        fields.prime_progress = Some(number(at, 1)? as u8);
    }
    if let Some(at) = start_of(MASK_RESERVOIR) {
        fields.reservoir_steps = Some(number(at, 2)? as u16);
    }
    if let Some(at) = start_of(MASK_START_TIME) {
        fields.patch_start_seconds = Some(number(at, 4)? as u32);
    }
    if let Some(at) = start_of(MASK_BATTERY) {
        let parameter = number(at, 3)? as u32;
        fields.battery = Some(BatteryStatus { voltage_a_raw: (parameter & 0xfff) as u16, voltage_b_raw: (parameter >> 12) as u16 });
    }
    if let Some(at) = start_of(MASK_STORAGE) {
        fields.storage = Some(StorageStatus { sequence: number(at, 2)? as u16, patch_id: number(at + 2, 2)? as u16 });
    }
    if let Some(at) = start_of(MASK_ALARM) {
        fields.alarm = Some(AlarmStatus { flags: number(at, 2)? as u16, parameter: number(at + 2, 2)? as u16 });
    }
    if let Some(at) = start_of(MASK_AGE) {
        fields.patch_age = Some(number(at, 4)? as u32);
    }
    if let Some(at) = start_of(MASK_MAGNETO_PLACE) {
        fields.magneto_place = Some(number(at, 2)? as u16);
    }
    if let Some(at) = start_of(MASK_UNUSED_CGM) {
        fields.unused_cgm_raw = Some(number(at, 5)?);
    }
    if let Some(at) = start_of(MASK_UNUSED_COMMAND_CONFIRM) {
        fields.unused_command_confirm = Some(number(at, 2)? as u16);
    }
    if let Some(at) = start_of(MASK_UNUSED_AUTO_STATUS) {
        fields.unused_auto_status = Some(number(at, 2)? as u16);
    }
    if let Some(at) = start_of(MASK_UNUSED_LEGACY) {
        fields.unused_legacy = Some(number(at, 2)? as u16);
    }
    Ok(fields)
}

/// Reads one status: the field mask (2 bytes), then the fields.
/// Kotlin: `NotificationPacket.handleMaskedMessage`.
///
/// This takes raw bytes, because a status comes in a notification, which has no frame and no
/// checksum. Do not give it the bytes of an answer: the status of the answer of synchronize is
/// read by its own `decode`.
///
/// `known_patch_id` is the patch id that the caller holds, or `None` when it holds none
/// (Kotlin: `state.patchId`, a `Long`, where 0 means none). With a known id, a basal field or a
/// storage field of another patch is refused, as in Kotlin. The pump sends 2 bytes, so the id
/// is 2 bytes here; the type cannot hold 0, so "none" has one form only.
///
/// The checks, in the Kotlin order: the length, the bolus amount, the patch id and the rate of
/// the basal field, the reservoir, the patch id of the storage field, then the basal type.
pub fn parse_status(data: &[u8], known_patch_id: Option<NonZeroU16>) -> Result<StatusFields, StatusError> {
    parse_status_for(data, known_number(known_patch_id))
}

/// [`parse_status`] with the known patch id as a number, where 0 means "none".
pub(crate) fn parse_status_for(data: &[u8], known_patch_id: u32) -> Result<StatusFields, StatusError> {
    let mask = u16_at(data, 0).ok_or(StatusError::NoFieldMask)?;
    let fields = data.get(2..).ok_or(StatusError::NoFieldMask)?;
    parse_fields(mask, fields, known_patch_id)
}

/// One notification of the pump.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Notification {
    pub(crate) pump_state: PumpState,
    /// The rest. Private, so that a refusal is read through [`Notification::status`].
    status: Result<Option<StatusFields>, StatusError>,
}

impl Notification {
    /// The state of the pump: the first byte. It cannot be changed by hand outside this crate.
    #[must_use]
    pub const fn pump_state(&self) -> PumpState {
        self.pump_state
    }

    /// The part of the notification after the state byte:
    /// - `Ok(None)`: the notification has 3 bytes or fewer in all, only the state byte counts
    ///   (Kotlin: `notification.size > 3` is false, nothing more is read);
    /// - `Ok(Some(fields))`: the fields were read;
    /// - `Err(error)`: the fields were refused. Kotlin keeps the new pump state all the same,
    ///   and so [`Notification::pump_state`] is there. The fields of a refused status do not
    ///   exist: nothing of them may be used.
    #[must_use = "a refused status must not be taken for a status without fields"]
    pub fn status(&self) -> Result<Option<StatusFields>, StatusError> {
        self.status
    }
}

/// Why a notification gives nothing at all. Kotlin throws in both cases.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NotificationError {
    /// No byte. Kotlin throws (`notification[0]`).
    Empty,
    /// The state byte is not in the list. Kotlin throws (`MedtrumPumpState.fromByte`).
    UnknownPumpState(u8),
}

/// Reads one notification: the state byte, then a status when there are more than 3 bytes.
/// Kotlin: `NotificationPacket.handleNotification`.
///
/// This takes raw bytes and not a [`Message`]: a notification has no frame (no size byte, no
/// op code, no packet index) and no checksum, so there is nothing that [`crate::ReadData`]
/// could check. The checks of the fields ([`StatusError`]) are all the protection there is.
///
/// `known_patch_id`: see [`parse_status`].
pub fn parse_notification(data: &[u8], known_patch_id: Option<NonZeroU16>) -> Result<Notification, NotificationError> {
    parse_notification_for(data, known_number(known_patch_id))
}

/// [`parse_notification`] with the known patch id as a number, where 0 means "none".
pub(crate) fn parse_notification_for(data: &[u8], known_patch_id: u32) -> Result<Notification, NotificationError> {
    let (&state_byte, rest) = data.split_first().ok_or(NotificationError::Empty)?;
    let pump_state = PumpState::from_byte(state_byte).ok_or(NotificationError::UnknownPumpState(state_byte))?;
    // Kotlin: `notification.size > NOTIF_STATE_END + SIZE_FIELD_MASK`, which is more than 3
    // bytes: a field mask alone, with no field byte, is not read.
    let status = if data.len() > 3 { parse_status_for(rest, known_patch_id).map(Some) } else { Ok(None) };
    Ok(Notification { pump_state, status })
}

/// The answer of synchronize.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SynchronizeAnswer {
    pub(crate) pump_state: PumpState,
    /// The status. Private, so that a refusal is read through [`SynchronizeAnswer::status`].
    status: Result<StatusFields, StatusError>,
}

impl SynchronizeAnswer {
    /// The state of the pump: byte 6. It cannot be changed by hand outside this crate.
    #[must_use]
    pub const fn pump_state(&self) -> PumpState {
        self.pump_state
    }

    /// The status of the answer. On `Err`, Kotlin `handleResponse` gives false and `failed`
    /// stays false (or it throws, see [`StatusError::kotlin_throws`]), and the new pump state
    /// is kept all the same, and so [`SynchronizeAnswer::pump_state`] is there. The fields of a
    /// refused status do not exist: nothing of them may be used.
    #[must_use = "a refused status must not be ignored"]
    pub fn status(&self) -> Result<StatusFields, StatusError> {
        self.status
    }
}

impl Expected<SynchronizeAnswer> {
    /// Kotlin: `SynchronizePacket.handleResponse`.
    ///
    /// Byte 6 is the pump state, bytes 7 and 8 the field mask, the fields start at byte 9. As
    /// in Kotlin, an extended bolus field is taken out (its bit from the mask, its 3 bytes from
    /// the data) before the status is read, so `extended_bolus_raw` is always `None` here.
    ///
    /// `known_patch_id`: see [`parse_status`].
    pub fn decode(&self, message: Message<'_>, known_patch_id: Option<NonZeroU16>) -> Result<SynchronizeAnswer, AnswerError> {
        self.decode_for(message, known_number(known_patch_id))
    }

    /// [`Expected::decode`] with the known patch id as a number, where 0 means "none".
    pub(crate) fn decode_for(&self, message: Message<'_>, known_patch_id: u32) -> Result<SynchronizeAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 10, message)?;
        let state_byte = message.get(6).copied().ok_or(AnswerError::TooShort)?;
        let pump_state = PumpState::from_byte(state_byte).ok_or(AnswerError::UnknownPumpState(state_byte))?;
        let mask = u16_at(message, 7).ok_or(AnswerError::TooShort)?;
        let data = message.get(9..).ok_or(AnswerError::TooShort)?;
        if mask & MASK_EXTENDED_BOLUS == 0 {
            return Ok(SynchronizeAnswer { pump_state, status: parse_fields(mask, data, known_patch_id) });
        }
        let mut offset = 0usize;
        if mask & MASK_SUSPEND != 0 {
            offset += 4;
        }
        if mask & MASK_NORMAL_BOLUS != 0 {
            offset += 3;
        }
        // Kotlin: `syncData.copyOfRange(0, offset) + syncData.copyOfRange(offset + 3, size)`,
        // which throws when the data ends before the end of the extended bolus field.
        let (Some(head), Some(tail)) = (data.get(..offset), data.get(offset + 3..)) else {
            return Ok(SynchronizeAnswer { pump_state, status: Err(StatusError::ExtendedBolusCut) });
        };
        // The two parts joined. No status reads past the bytes of all fields, so a longer
        // rest is left out; the length check of the fields gives the same result without it.
        let mut joined = [0u8; ALL_FIELDS_LEN];
        let mut len = 0usize;
        for (slot, &byte) in joined.iter_mut().zip(head.iter().chain(tail.iter())) {
            *slot = byte;
            len += 1;
        }
        let fields = joined.get(..len).unwrap_or(&[]);
        Ok(SynchronizeAnswer { pump_state, status: parse_fields(mask & !MASK_EXTENDED_BOLUS, fields, known_patch_id) })
    }
}
