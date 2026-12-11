// Medtrum driver core - MTRDIAB
//! The basal profile that the pump state holds, and the rate that it tells for a time of day.
//! Kotlin: `actualBasalProfile` and `getHourlyBasalFromMedtrumProfileArray` of
//! `session/MedtrumSessionState.kt`.
//!
//! The bytes are the ones of [`BasalProfile`]: the number of entries, then 3 bytes per entry.
//! The pump state stores them as they come, as in Kotlin. The reader, [`basal_rate_at`], takes
//! any bytes.

use crate::bytes::le_uint;
use crate::cmd_basal::{BasalProfile, MAX_BASAL_ENTRIES, MINUTES_PER_DAY};
use crate::dose::{Minutes, StepsPerHour};

/// The most bytes of a stored profile: the size of the longest [`BasalProfile`] (247).
///
/// Kotlin has no such limit. This is the size of the buffer of this crate.
pub const MAX_PROFILE_BYTES: usize = 1 + 3 * MAX_BASAL_ENTRIES;

/// The most entries that the rate reader takes. Kotlin: `basalCount > 24`.
const MAX_ENTRIES_READ: i32 = 24;

/// The profile bytes are more than [`MAX_PROFILE_BYTES`]. Kotlin stores any number of bytes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ProfileTooLong;

/// The stored profile tells more entries than it holds, and the time of day was not in an
/// entry that is there. Kotlin throws; this crate returns this error.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ProfileCut;

/// The bytes of a basal profile as the pump state keeps them. Kotlin: `actualBasalProfile`.
///
/// Any bytes can be held, up to [`MAX_PROFILE_BYTES`]. A profile that this crate built
/// ([`BasalProfile`]) always fits.
#[must_use]
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoredProfile {
    bytes: [u8; MAX_PROFILE_BYTES],
    len: usize,
}

impl StoredProfile {
    /// The profile of a pump state that never got one: the one byte 0.
    /// Kotlin: `byteArrayOf(0)`.
    pub const fn unset() -> Self {
        Self { bytes: [0; MAX_PROFILE_BYTES], len: 1 }
    }

    /// Any bytes as a stored profile. Nothing but the length is checked, as in Kotlin.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, ProfileTooLong> {
        let mut copy = [0u8; MAX_PROFILE_BYTES];
        copy.get_mut(..bytes.len()).ok_or(ProfileTooLong)?.copy_from_slice(bytes);
        Ok(Self { bytes: copy, len: bytes.len() })
    }

    /// The bytes of the profile.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        self.bytes.get(..self.len).unwrap_or(&[])
    }

    /// The rate of this profile at a time of day. See [`basal_rate_at`].
    pub fn rate_at(&self, minute_of_day: Minutes) -> Result<StepsPerHour, ProfileCut> {
        basal_rate_at(self.as_bytes(), minute_of_day)
    }
}

impl From<&BasalProfile> for StoredProfile {
    fn from(profile: &BasalProfile) -> Self {
        // A `BasalProfile` has at most `MAX_PROFILE_BYTES` bytes, so this always fits. A longer
        // one would give the unset profile and never a panic.
        Self::from_bytes(profile.as_bytes()).unwrap_or(Self::unset())
    }
}

/// The rate that the profile bytes tell for `minute_of_day` (minutes after midnight), in steps
/// of 0.05 U/h. Kotlin: `getHourlyBasalFromMedtrumProfileArray`, which gives `steps * 0.05`.
///
/// The time of day is an argument: this crate has no clock. Kotlin takes it from its clock as
/// an `Int`; here it is 2 bytes. A minute of 1440 or more is in no entry.
///
/// The rules are the Kotlin ones, also where they surprise:
/// - no byte, fewer than 4 bytes, a length that is not `1 + 3 * n`, or a count byte over 24:
///   the rate is 0;
/// - the count byte is read with a sign, as in Kotlin. A count of 128 or more is under zero
///   there and gives 0; read without a sign it would be over 24 and give 0 too;
/// - an entry runs from its start to the start of the entry that follows in the BYTES (also
///   when the count byte does not count that entry), and the last entry runs to 24:00;
/// - the first entry that holds the minute gives the rate; when none does, the rate is 0;
/// - a count byte that tells more entries than the bytes hold gives [`ProfileCut`] when the
///   reader gets to the first entry that is not there. Kotlin throws there.
pub fn basal_rate_at(profile: &[u8], minute_of_day: Minutes) -> Result<StepsPerHour, ProfileCut> {
    let none = StepsPerHour::new(0);
    let Some(&count_byte) = profile.first() else { return Ok(none) };
    // Kotlin sign: `Byte.toInt()` keeps the sign.
    let count = i32::from(count_byte as i8);
    if profile.len() < 4 || (profile.len() - 1) % 3 != 0 || count > MAX_ENTRIES_READ {
        return Ok(none);
    }
    let minute = u32::from(minute_of_day.get());
    let mut current = 1usize;
    for _ in 0..count {
        let next = current + 3;
        // Kotlin: `basalProfile.copyOfRange(currentIndex, nextIndex)`, which throws when the
        // entry is not there.
        let rate_and_time = le_uint(profile, current, 3).ok_or(ProfileCut)? as u32;
        let start = rate_and_time & 0xfff;
        // Kotlin: `if (nextIndex < basalProfile.size)`. The length is `1 + 3 * n`, so a next
        // entry that starts inside the bytes is there in full.
        let end = match le_uint(profile, next, 3) {
            Some(next_rate_and_time) => next_rate_and_time as u32 & 0xfff,
            None => u32::from(MINUTES_PER_DAY),
        };
        if start <= minute && minute < end {
            // The high 12 bits of 3 bytes: at most 4095.
            return Ok(StepsPerHour::new((rate_and_time >> 12) as u16));
        }
        current = next;
    }
    Ok(none)
}
