// Medtrum driver core - MTRDIAB
//! The history records of the pump: bolus, basal, daily total.
//! Kotlin: `GetRecordPacket`, and the data classes of `comm/MedtrumRecordSync.kt`.
//!
//! The answer of get record:
//!
//! ```text
//! byte 6      record header, 170 for a good record
//! byte 7      not known
//! byte 8      record type
//! byte 9      not known
//! byte 10-13  serial number of the pump
//! byte 14-15  patch id
//! byte 16-17  sequence number of the record
//! byte 18...  the record
//! ```
//!
//! The Kotlin code hands each record to the history of the app as it reads it. Here the result
//! is a plain value; what to do with it is the work of the caller.

use crate::bytes::{u16_at, u32_at, u8_at};
use crate::command::{check_answer, AnswerError, Expected, Request};
use crate::enums::{BasalEndReason, BasalType, BolusType, OpCode};
use crate::num::steps_to_units;
use crate::read::Message;
use crate::time::pump_seconds_to_unix_millis;
use core::num::NonZeroU16;

/// The header byte of a good record. Kotlin: `VALID_HEADER`.
pub const RECORD_VALID_HEADER: u8 = 170;

/// Where the record starts in the answer. Kotlin: `RESP_RECORD_DATA_START`.
const DATA_START: usize = 18;

const BOLUS_RECORD: u8 = 1;
const BOLUS_RECORD_ALT: u8 = 65;
const BASAL_RECORD: u8 = 2;
const BASAL_RECORD_ALT: u8 = 66;
const TDD_RECORD: u8 = 9;

/// Kotlin: `GetRecordPacket.getRequest()`: `[99, record index (2 bytes), patch id (2 bytes)]`.
///
/// Kotlin takes the index as an `Int` and the patch id as a `Long` and writes the low 2 bytes
/// of each; here both are 2 bytes from the start, and each has a type of its own, so the two
/// cannot be given in the wrong order.
///
/// `patch_id` is the known patch id, as [`crate::parse_status`] takes it. `None` writes 0,
/// which is what Kotlin writes when it holds no patch id.
pub fn get_record(record_index: RecordIndex, patch_id: Option<NonZeroU16>) -> Request<RecordAnswer> {
    let [i0, i1] = record_index.get().to_le_bytes();
    let [p0, p1] = patch_id.map_or(0, NonZeroU16::get).to_le_bytes();
    Request::fixed(OpCode::GetRecord, [i0, i1, p0, p1])
}

/// The number of a history record of the pump: its sequence number, in 2 bytes.
///
/// A type of its own, so that a record index cannot be given where a patch id is wanted.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct RecordIndex(u16);

impl RecordIndex {
    /// A record index.
    pub const fn new(index: u16) -> Self {
        Self(index)
    }

    /// The number.
    #[must_use]
    pub const fn get(self) -> u16 {
        self.0
    }
}

/// A bolus record. Kotlin: `MedtrumBolusRecord`, before its conversions.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BolusRecord {
    /// The start of the bolus, in pump seconds (since 2014). Kotlin: `timestamp`, in
    /// milliseconds since 1970.
    pub start_seconds: u32,
    /// The normal part that was asked, in steps of 0.05 U.
    pub normal_amount_steps: u16,
    /// The normal part that was given, in steps of 0.05 U.
    pub normal_delivered_steps: u16,
    /// The extended part that was asked, in steps of 0.05 U.
    pub extended_amount_steps: u16,
    /// The length of the extended part, in minutes. Kotlin: `extendedDurationMs`, times 60000.
    pub extended_duration_minutes: u16,
    /// The extended part that was given, in steps of 0.05 U.
    pub extended_delivered_steps: u16,
    /// The carbs, as the pump tells them.
    pub carbs: u16,
    /// The glucose, as the pump tells it.
    pub glucose: u16,
    /// The kind of bolus: the low 4 bits of the first byte.
    pub bolus_type: BolusType,
    /// True when one of the high 4 bits of the first byte is set. Kotlin: `bolusWizard`.
    pub wizard: bool,
}

impl BolusRecord {
    /// Kotlin: `timestamp`.
    #[must_use]
    pub fn start_unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.start_seconds)
    }

    /// Kotlin: `normalAmount`, in units.
    #[must_use]
    pub fn normal_amount_units(&self) -> f64 {
        steps_to_units(u32::from(self.normal_amount_steps))
    }

    /// Kotlin: `normalDelivered`, in units.
    #[must_use]
    pub fn normal_delivered_units(&self) -> f64 {
        steps_to_units(u32::from(self.normal_delivered_steps))
    }

    /// Kotlin: `extendedAmount`, in units.
    #[must_use]
    pub fn extended_amount_units(&self) -> f64 {
        steps_to_units(u32::from(self.extended_amount_steps))
    }

    /// Kotlin: `extendedDurationMs`.
    #[must_use]
    pub fn extended_duration_millis(&self) -> i64 {
        i64::from(self.extended_duration_minutes) * 60_000
    }

    /// Kotlin: `extendedDelivered`, in units.
    #[must_use]
    pub fn extended_delivered_units(&self) -> f64 {
        steps_to_units(u32::from(self.extended_delivered_steps))
    }
}

/// A basal record. Kotlin: `MedtrumBasalRecord`, before its conversions.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalRecord {
    /// The kind of basal.
    pub basal_type: BasalType,
    /// The rate, in steps of 0.05 U/h.
    pub rate_steps: u16,
    /// What was given, in steps of 0.05 U.
    pub delivered_steps: u16,
    /// The percent of a relative temporary basal, as the pump tells it.
    pub percent: u16,
    /// The sequence number of the record (from the head of the answer).
    pub sequence: u16,
    /// The patch id (from the head of the answer).
    pub patch_id: u16,
    /// The start of the basal, in pump seconds.
    pub start_seconds: u32,
    /// The end of the basal, in pump seconds.
    pub end_seconds: u32,
    /// Why it ended. `None` for a number that is not in the list, as in Kotlin (`getOrNull`).
    pub end_reason: Option<BasalEndReason>,
    /// The number of the end reason as it came.
    pub end_reason_raw: u8,
}

impl BasalRecord {
    /// Kotlin: `basalRate`, in units per hour.
    #[must_use]
    pub fn units_per_hour(&self) -> f64 {
        steps_to_units(u32::from(self.rate_steps))
    }

    /// Kotlin: `basalDelivered`, in units.
    #[must_use]
    pub fn delivered_units(&self) -> f64 {
        steps_to_units(u32::from(self.delivered_steps))
    }

    /// Kotlin: `basalStartTime`.
    #[must_use]
    pub fn start_unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.start_seconds)
    }

    /// Kotlin: `basalEndTime`.
    #[must_use]
    pub fn end_unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.end_seconds)
    }
}

/// A daily total record. Kotlin: `MedtrumTddRecord`, before its conversions.
///
/// The pump sends 32-bit floating point numbers. They are kept as they came.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TddRecord {
    /// The time of the record, in pump seconds.
    pub pump_seconds: u32,
    /// All insulin of the day, in units.
    pub tdd: f32,
    /// The basal insulin of the day, in units.
    pub basal_tdd: f32,
}

impl TddRecord {
    /// Kotlin: `timestamp`.
    #[must_use]
    pub fn unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.pump_seconds)
    }

    /// The bolus insulin of the day. Kotlin: `(tdd - basalTdd).toDouble()`: the subtraction is
    /// done with 32 bits, and so it is here.
    #[must_use]
    pub fn bolus_tdd(&self) -> f32 {
        self.tdd - self.basal_tdd
    }
}

/// What one answer of get record holds after its head.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Record {
    /// Record type 1 or 65.
    Bolus(BolusRecord),
    /// Record type 2 or 66.
    Basal(BasalRecord),
    /// Record type 9.
    Tdd(TddRecord),
    /// Any other type, or a header that is not 170. Kotlin reads nothing more of it.
    NotRead,
}

/// One answer of get record.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RecordAnswer {
    /// Byte 6. [`RECORD_VALID_HEADER`] for a good record.
    pub header: u8,
    /// Byte 8.
    pub record_type: u8,
    /// The serial number of the pump, bytes 10 to 13. Kotlin reads it for its log only.
    pub serial: u32,
    /// The patch id.
    pub patch_id: u16,
    /// The sequence number of the record. Kotlin stores it as `syncedSequenceNumber`, also for
    /// a record that it does not read.
    pub sequence: u16,
    /// The record.
    pub record: Record,
}

impl Expected<RecordAnswer> {
    /// Kotlin: `GetRecordPacket.handleResponse`.
    ///
    /// A record that is cut short gives [`AnswerError::Truncated`], and a bolus type or a basal
    /// type that is not in the list gives its own error. Kotlin throws in these cases, and it
    /// has not stored the sequence number then.
    pub fn decode(&self, message: Message<'_>) -> Result<RecordAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), DATA_START, message)?;
        let header = u8_at(message, 6).ok_or(AnswerError::TooShort)?;
        let record_type = u8_at(message, 8).ok_or(AnswerError::TooShort)?;
        let serial = u32_at(message, 10).ok_or(AnswerError::TooShort)?;
        let patch_id = u16_at(message, 14).ok_or(AnswerError::TooShort)?;
        let sequence = u16_at(message, 16).ok_or(AnswerError::TooShort)?;
        let record = if header != RECORD_VALID_HEADER {
            Record::NotRead
        } else {
            match record_type {
                BOLUS_RECORD | BOLUS_RECORD_ALT => Record::Bolus(bolus_record(message)?),
                BASAL_RECORD | BASAL_RECORD_ALT => Record::Basal(basal_record(message, sequence, patch_id)?),
                TDD_RECORD => Record::Tdd(tdd_record(message)?),
                _ => Record::NotRead,
            }
        };
        Ok(RecordAnswer { header, record_type, serial, patch_id, sequence, record })
    }
}

/// Kotlin: `handleBolusRecord`. It reads 28 bytes; a shorter record throws.
fn bolus_record(message: &[u8]) -> Result<BolusRecord, AnswerError> {
    let data = message.get(DATA_START..DATA_START + 28).ok_or(AnswerError::Truncated)?;
    let u16_in = |at| u16_at(data, at).ok_or(AnswerError::Truncated);
    let type_and_wizard = u8_at(data, 0).ok_or(AnswerError::Truncated)?;
    let type_index = type_and_wizard & 0x0f;
    Ok(BolusRecord {
        start_seconds: u32_at(data, 4).ok_or(AnswerError::Truncated)?,
        normal_amount_steps: u16_in(8)?,
        normal_delivered_steps: u16_in(10)?,
        extended_amount_steps: u16_in(12)?,
        extended_duration_minutes: u16_in(14)?,
        extended_delivered_steps: u16_in(16)?,
        carbs: u16_in(18)?,
        glucose: u16_in(20)?,
        bolus_type: BolusType::from_index(type_index).ok_or(AnswerError::UnknownBolusType(type_index))?,
        wizard: type_and_wizard & 0xf0 != 0,
    })
}

/// Kotlin: `handleBasalRecord`. It reads 16 bytes; a shorter record throws.
fn basal_record(message: &[u8], sequence: u16, patch_id: u16) -> Result<BasalRecord, AnswerError> {
    let data = message.get(DATA_START..DATA_START + 16).ok_or(AnswerError::Truncated)?;
    let u16_in = |at| u16_at(data, at).ok_or(AnswerError::Truncated);
    let type_byte = u8_at(data, 8).ok_or(AnswerError::Truncated)?;
    let end_reason_raw = u8_at(data, 9).ok_or(AnswerError::Truncated)?;
    Ok(BasalRecord {
        basal_type: BasalType::from_index(type_byte).ok_or(AnswerError::UnknownBasalType(type_byte))?,
        rate_steps: u16_in(10)?,
        delivered_steps: u16_in(12)?,
        percent: u16_in(14)?,
        sequence,
        patch_id,
        start_seconds: u32_at(data, 0).ok_or(AnswerError::Truncated)?,
        end_seconds: u32_at(data, 4).ok_or(AnswerError::Truncated)?,
        end_reason: BasalEndReason::from_index(end_reason_raw),
        end_reason_raw,
    })
}

/// Kotlin: `handleTddRecord`. It reads 64 bytes; a shorter record throws.
fn tdd_record(message: &[u8]) -> Result<TddRecord, AnswerError> {
    let data = message.get(DATA_START..DATA_START + 64).ok_or(AnswerError::Truncated)?;
    Ok(TddRecord {
        pump_seconds: u32_at(data, 0).ok_or(AnswerError::Truncated)?,
        // Kotlin: `toFloat()`, which is `Float.fromBits` of the 4 bytes, lowest byte first.
        tdd: f32::from_bits(u32_at(data, 12).ok_or(AnswerError::Truncated)?),
        basal_tdd: f32::from_bits(u32_at(data, 16).ok_or(AnswerError::Truncated)?),
    })
}
