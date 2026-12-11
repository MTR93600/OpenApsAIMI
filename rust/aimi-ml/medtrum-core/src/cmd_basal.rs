// Medtrum driver core - MTRDIAB
//! The basal commands: the basal profile, a temporary basal, and its end.
//! Kotlin: `SetBasalProfilePacket`, `SetTempBasalPacket`, `CancelTempBasalPacket`, and
//! `buildMedtrumProfileArray` of `session/MedtrumSessionState.kt`.
//!
//! These commands carry insulin rates. They take rates in pump steps ([`StepsPerHour`]) and
//! give an error for a value that the bytes cannot hold, and for a profile or a temporary basal
//! that has no sense. They do not decide whether a rate is wanted, and they have no ceiling.

use crate::bytes::{u16_at, u32_at, u8_at};
use crate::command::{check_answer, AnswerError, EncodeError, Expected, Request};
use crate::dose::{Minutes, StepsPerHour};
use crate::enums::{BasalType, OpCode};
use crate::num::steps_to_units;
use crate::read::Message;
use crate::time::pump_seconds_to_unix_millis;
use core::ops::Deref;

/// The most entries of one [`BasalProfile`]: what fits in a set basal profile command
/// (2 + 1 + 3 * 82 = 249 bytes of at most 251). Kotlin has no such limit; its count byte would
/// wrap after 255 entries. A day in half hours has 48.
///
/// This is the size of the buffer of this crate. It is NOT a limit that the pump was shown to
/// have: how many entries a pump takes is not known here.
pub const MAX_BASAL_ENTRIES: usize = 82;

/// The most steps of one rate of a profile: 12 bits, 204.75 U/h. Kotlin: `rate > 0xFFF`. This
/// is the size of the field, not a dose limit.
pub const MAX_PROFILE_RATE_STEPS: u16 = 0xfff;

/// The minutes of one day. Every entry of a profile starts before this.
pub const MINUTES_PER_DAY: u16 = 1440;

/// One entry of a basal profile: a rate from a time of day on.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalEntry {
    /// The rate, in steps of 0.05 U/h. A rate of 0 is legal, as in Kotlin.
    pub rate: StepsPerHour,
    /// The start, in minutes after midnight. Kotlin takes seconds and drops the seconds over a
    /// minute (`timeAsSeconds / 60`): [`Minutes::from_seconds_cut`] does the same.
    pub start: Minutes,
}

/// Why a list of entries is not a basal profile. Each reason is for the first entry that has
/// it; an entry is checked for its start first and for its rate after that.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProfileError {
    /// More than [`MAX_BASAL_ENTRIES`] entries. Kotlin builds the bytes; its count byte wraps
    /// after 255.
    TooManyEntries,
    /// No entry. Kotlin builds a profile of 0 entries.
    Empty,
    /// The first entry does not start at 00:00, so the start of the day has no rate. Kotlin
    /// builds the bytes.
    FirstStartNotMidnight,
    /// An entry starts at 24:00 or later. Kotlin builds the bytes up to 4095 minutes and gives
    /// `null` above.
    StartPastDay,
    /// An entry does not start after the entry before it. Kotlin builds the bytes.
    StartNotIncreasing,
    /// A rate is more than [`MAX_PROFILE_RATE_STEPS`]. Kotlin gives `null`.
    RateTooLarge,
}

/// A basal profile in the bytes of the pump: the number of entries, then 3 bytes per entry
/// (`rate steps << 12 | start minutes`, lowest byte first).
///
/// It holds 247 bytes, so it is not `Copy`: it is given by reference, and a copy is a `clone()`
/// that the code shows.
#[must_use]
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BasalProfile {
    bytes: [u8; 1 + 3 * MAX_BASAL_ENTRIES],
    len: usize,
}

impl BasalProfile {
    /// Kotlin: `MedtrumSessionState.buildMedtrumProfileArray`.
    ///
    /// The entries are taken in the order given and nothing is sorted. The Kotlin function
    /// checks only the size of the two numbers. Here the shape of the profile is checked too:
    /// it is not empty, the first entry starts at 00:00, each next entry starts later than the
    /// one before, and every entry starts before 24:00. See [`ProfileError`].
    ///
    /// Whether the rates are wanted is not checked: a rate of 0 is legal, and there is no
    /// ceiling but the 12 bits of the field.
    pub fn from_entries(entries: &[BasalEntry]) -> Result<Self, ProfileError> {
        if entries.len() > MAX_BASAL_ENTRIES {
            return Err(ProfileError::TooManyEntries);
        }
        if entries.is_empty() {
            return Err(ProfileError::Empty);
        }
        let mut bytes = [0u8; 1 + 3 * MAX_BASAL_ENTRIES];
        let mut len = 0usize;
        let mut push = |byte: u8| -> Result<(), ProfileError> {
            *bytes.get_mut(len).ok_or(ProfileError::TooManyEntries)? = byte;
            len += 1;
            Ok(())
        };
        // At most 82, so it fits in the byte. Kotlin: `basals.size.toByteArray(1)`.
        push(entries.len() as u8)?;
        let mut previous_start: Option<u16> = None;
        for entry in entries {
            let start = entry.start.get();
            match previous_start {
                None if start != 0 => return Err(ProfileError::FirstStartNotMidnight),
                _ if start >= MINUTES_PER_DAY => return Err(ProfileError::StartPastDay),
                Some(previous) if start <= previous => return Err(ProfileError::StartNotIncreasing),
                _ => {}
            }
            previous_start = Some(start);
            let rate = entry.rate.get();
            if rate > MAX_PROFILE_RATE_STEPS {
                return Err(ProfileError::RateTooLarge);
            }
            // Kotlin: `((rate shl 12) + time).toByteArray(3)`. Both parts have 12 bits or fewer.
            let [b0, b1, b2, _] = ((u32::from(rate) << 12) + u32::from(start)).to_le_bytes();
            push(b0)?;
            push(b1)?;
            push(b2)?;
        }
        Ok(Self { bytes, len })
    }

    /// The bytes of the profile: what Kotlin `buildMedtrumProfileArray` gives.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        self.bytes.get(..self.len).unwrap_or(&[])
    }
}

/// Kotlin: `SetBasalProfilePacket.getRequest()`: `[21, 1, profile bytes]`. 1 is the type
/// "standard basal".
///
/// Every [`BasalProfile`] fits in this command, so [`EncodeError::TooLong`] is not expected
/// here; it is kept so that a wrong size can never panic.
pub fn set_basal_profile(profile: &BasalProfile) -> Result<Request<ProfileAnswer>, EncodeError> {
    Request::joined(OpCode::SetBasalProfile, &[1], profile.as_bytes()).ok_or(EncodeError::TooLong)
}

/// Kotlin: `SetTempBasalPacket.getRequest()`:
/// `[24, 6, rate steps (2 bytes), duration in minutes (2 bytes)]`. 6 is the type "absolute
/// temporary basal".
///
/// The rate is in steps of 0.05 U/h, which the caller makes with
/// [`crate::UnitsPerHour::to_steps`]. A rate of 0 is legal: a zero temporary basal is a safety
/// action. A duration of 0 minutes is refused: [`EncodeError::ZeroDuration`]. There is no upper
/// limit here but the 2 bytes of each field: a duration of 1 to 65535 minutes is built. That
/// range is the size of the field, NOT a range that the pump was shown to take.
pub fn set_temp_basal(rate: StepsPerHour, duration: Minutes) -> Result<Request<TempBasalAnswer>, EncodeError> {
    if duration.get() == 0 {
        return Err(EncodeError::ZeroDuration);
    }
    let [r0, r1] = rate.get().to_le_bytes();
    let [d0, d1] = duration.get().to_le_bytes();
    Ok(Request::fixed(OpCode::SetTempBasal, [6, r0, r1, d0, d1]))
}

/// Kotlin: `CancelTempBasalPacket.getRequest()`: `[25]`.
pub fn cancel_temp_basal() -> Request<TempBasalAnswer> {
    Request::fixed(OpCode::CancelTempBasal, [])
}

/// The basal that runs, as the pump tells it in the answer of a basal command. It is a part of
/// [`ProfileAnswer`], [`TempBasalAnswer`] and [`crate::ActivateAnswer`].
///
/// Only a `decode` function makes this value: it cannot be written or changed by hand outside
/// this crate. Its values are read with the functions below.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BasalAnswer {
    pub(crate) basal_type: BasalType,
    pub(crate) rate_steps: u16,
    pub(crate) sequence: u16,
    pub(crate) patch_id: u16,
    pub(crate) start_seconds: u32,
}

impl BasalAnswer {
    /// The kind of basal.
    #[must_use]
    pub const fn basal_type(&self) -> BasalType {
        self.basal_type
    }

    /// The rate in steps of 0.05 U/h, 2 bytes.
    #[must_use]
    pub const fn rate_steps(&self) -> u16 {
        self.rate_steps
    }

    /// The sequence number of the basal, 2 bytes.
    #[must_use]
    pub const fn sequence(&self) -> u16 {
        self.sequence
    }

    /// The patch id, 2 bytes.
    #[must_use]
    pub const fn patch_id(&self) -> u16 {
        self.patch_id
    }

    /// The start of the basal, in pump seconds (since 2014).
    #[must_use]
    pub const fn start_seconds(&self) -> u32 {
        self.start_seconds
    }

    /// The rate in units per hour. Kotlin: `toInt() * 0.05`.
    #[must_use]
    pub fn units_per_hour(&self) -> f64 {
        steps_to_units(u32::from(self.rate_steps))
    }

    /// The start in milliseconds since 1970, which is what Kotlin hands on.
    #[must_use]
    pub fn start_unix_millis(&self) -> i64 {
        pump_seconds_to_unix_millis(self.start_seconds)
    }
}

/// The 11 bytes of a basal status in an answer, from position `at`: type (1), rate (2),
/// sequence (2), patch id (2), start time (4). The caller has checked the length.
pub(crate) fn basal_block(message: &[u8], at: usize) -> Result<BasalAnswer, AnswerError> {
    let type_byte = u8_at(message, at).ok_or(AnswerError::TooShort)?;
    Ok(BasalAnswer {
        basal_type: BasalType::from_index(type_byte).ok_or(AnswerError::UnknownBasalType(type_byte))?,
        rate_steps: u16_at(message, at + 1).ok_or(AnswerError::TooShort)?,
        sequence: u16_at(message, at + 3).ok_or(AnswerError::TooShort)?,
        patch_id: u16_at(message, at + 5).ok_or(AnswerError::TooShort)?,
        start_seconds: u32_at(message, at + 7).ok_or(AnswerError::TooShort)?,
    })
}

/// The answer of set basal profile: the basal that runs now.
///
/// A type of its own, so that the answer of a temporary basal command cannot be given where
/// the answer of set basal profile is wanted. Only `decode` makes it. Its values are read as
/// the ones of a [`BasalAnswer`].
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ProfileAnswer(BasalAnswer);

impl Deref for ProfileAnswer {
    type Target = BasalAnswer;

    fn deref(&self) -> &BasalAnswer {
        &self.0
    }
}

/// The answer of set temp basal and of cancel temp basal: the basal that runs now.
///
/// A type of its own, see [`ProfileAnswer`]. Only `decode` makes it.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TempBasalAnswer(BasalAnswer);

impl Deref for TempBasalAnswer {
    type Target = BasalAnswer;

    fn deref(&self) -> &BasalAnswer {
        &self.0
    }
}

impl Expected<ProfileAnswer> {
    /// Reads the answer of set basal profile. Kotlin: `SetBasalProfilePacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<ProfileAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 17, message)?;
        basal_block(message, 6).map(ProfileAnswer)
    }
}

impl Expected<TempBasalAnswer> {
    /// Reads the answer of set temp basal or of cancel temp basal.
    /// Kotlin: `SetTempBasalPacket.handleResponse` and `CancelTempBasalPacket.handleResponse`.
    pub fn decode(&self, message: Message<'_>) -> Result<TempBasalAnswer, AnswerError> {
        let message = message.as_bytes();
        check_answer(self.op_code(), 17, message)?;
        basal_block(message, 6).map(TempBasalAnswer)
    }
}
