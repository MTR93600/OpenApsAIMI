// Medtrum driver core - MTRDIAB
//! The clock of the pump: seconds since 2014-01-01 00:00:00 UTC.
//! Kotlin: `util/MedtrumTimeUtil.kt`.
//!
//! This crate has no clock. The caller gives the time.

/// 2014-01-01T00:00:00Z in milliseconds since 1970. Kotlin: `PUMP_EPOCH_MILLIS`.
pub const PUMP_EPOCH_MILLIS: i64 = 1_388_534_400_000;

/// Why a time cannot be sent to the pump.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TimeError {
    /// The time is a second or more before 2014. Kotlin writes the low 4 bytes of a negative
    /// number.
    BeforePumpEpoch,
    /// The time does not fit in the 4 bytes of the pump (after the year 2150). Kotlin drops the
    /// high bytes.
    TooLate,
}

/// A pump time as milliseconds since 1970.
/// Kotlin: `convertPumpTimeToSystemTimeMillis`, which is `PUMP_EPOCH_MILLIS + pumpTime * 1000`.
#[must_use]
pub fn pump_seconds_to_unix_millis(pump_seconds: u32) -> i64 {
    // At most 1388534400000 + 4294967295000: far inside i64.
    PUMP_EPOCH_MILLIS + i64::from(pump_seconds) * 1000
}

/// Milliseconds since 1970 as a pump time.
/// Kotlin: `getCurrentTimePumpSeconds`, which is `(nowMillis - PUMP_EPOCH_MILLIS) / 1000` with
/// the division of `Long` (toward zero). So the last 999 milliseconds before 2014 give second 0,
/// as in Kotlin.
///
/// Kotlin then writes the low 4 bytes of the result. This function refuses a result that these
/// 4 bytes cannot hold.
///
/// Kotlin sign: the subtraction of two `Long` wraps in Kotlin. For a time near the lowest `Long`
/// it gives a large positive number there. Here such a time is what it is: too early.
pub fn pump_seconds_from_unix_millis(unix_millis: i64) -> Result<u32, TimeError> {
    // The epoch is above zero, so the subtraction can only leave `i64` at the low end.
    let Some(millis) = unix_millis.checked_sub(PUMP_EPOCH_MILLIS) else {
        return Err(TimeError::BeforePumpEpoch);
    };
    let seconds = millis / 1000;
    if seconds < 0 {
        return Err(TimeError::BeforePumpEpoch);
    }
    u32::try_from(seconds).map_err(|_| TimeError::TooLate)
}
