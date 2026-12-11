// Medtrum driver core - MTRDIAB
//! The types of a dose: units of insulin, pump steps, minutes.
//!
//! The pump counts insulin in steps of 0.05 U, and a rate in steps of 0.05 U/h. A command
//! carries steps, never units. So the functions that build a dose command take [`Steps`] or
//! [`StepsPerHour`], and the way from units to steps is a call of its own that can fail:
//! [`Units::to_steps`] and [`UnitsPerHour::to_steps`]. The caller holds the steps in its hand
//! before it builds the command, and it can look at them: 0.075 U is 1 step, which is 0.05 U.
//!
//! The rounding is the one of the Kotlin driver, bit for bit: `round(units / 0.05)` in 64-bit
//! floating point, where a middle value goes to the EVEN step.
//!
//! This module has no dose ceiling. A type only says what its field can hold. Whether a dose is
//! wanted, and how large it may be, is the work of a safety layer above this crate.

use crate::num::{kotlin_round_to_int, kotlin_to_int, steps_to_units, UNITS_PER_STEP};

/// Why units of insulin did not become steps.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StepsError {
    /// The value is not a number (NaN). Kotlin writes 0 steps.
    NotANumber,
    /// The value is under zero, by however little. Kotlin writes the low bits of a negative
    /// number, which the pump reads as a large dose; for a value from -0.025 to 0 it writes 0
    /// steps.
    Negative,
    /// The value is more than 65535 steps (3276.75 U), the most that 2 bytes hold. Kotlin drops
    /// the high bits.
    TooLarge,
}

/// Units to a step count. `round`: true for the Kotlin `round(x / 0.05).toInt()`, false for
/// `(x / 0.05).toInt()`, which cuts.
fn step_count(value: f64, round: bool) -> Result<u16, StepsError> {
    if value.is_nan() {
        return Err(StepsError::NotANumber);
    }
    // Every value under zero is refused, also the small ones that would round to 0 steps.
    // Negative zero is equal to zero, so it is taken as zero: see `Units::to_steps`.
    if value < 0.0 {
        return Err(StepsError::Negative);
    }
    let steps = if round { kotlin_round_to_int(value / UNITS_PER_STEP) } else { kotlin_to_int(value / UNITS_PER_STEP) };
    // `steps` is 0 or more here. Plus infinity gives the end of `i32`, which is too large.
    u16::try_from(steps).map_err(|_| StepsError::TooLarge)
}

/// An amount of insulin in units, as a person tells it.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, PartialOrd)]
pub struct Units(f64);

impl Units {
    /// Any number can be held. It is checked when it becomes steps.
    pub const fn new(units: f64) -> Self {
        Self(units)
    }

    /// The number of units.
    #[must_use]
    pub const fn get(self) -> f64 {
        self.0
    }

    /// The steps that the pump gets for this amount. Kotlin: `round(units / 0.05).toInt()`,
    /// with a middle value going to the even step: 0.025 U gives 0 steps, 0.075 U gives 1 step
    /// (0.075 / 0.05 is just under 1.5 in floating point), 0.125 U gives 2.
    ///
    /// The result can be 0 steps, and it can be less insulin than was asked. Look at it, with
    /// [`Steps::units`], before you build a command.
    ///
    /// Refused: NaN, every value under zero, and more than 65535 steps. Negative zero (`-0.0`)
    /// is equal to zero and gives 0 steps: refusing it would refuse a zero that some arithmetic
    /// wrote with a sign bit.
    pub fn to_steps(self) -> Result<Steps, StepsError> {
        step_count(self.0, true).map(Steps)
    }

    /// The steps for an amount that is cut, not rounded. Kotlin: `(units / 0.05).toInt()`. The
    /// Kotlin driver does this in one place only: the insulin of today in the activate command.
    ///
    /// The same values are refused as in [`Units::to_steps`].
    pub fn to_steps_cut(self) -> Result<Steps, StepsError> {
        step_count(self.0, false).map(Steps)
    }
}

/// A rate of insulin in units per hour, as a person tells it.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, PartialOrd)]
pub struct UnitsPerHour(f64);

impl UnitsPerHour {
    /// Any number can be held. It is checked when it becomes steps.
    pub const fn new(units_per_hour: f64) -> Self {
        Self(units_per_hour)
    }

    /// The number of units per hour.
    #[must_use]
    pub const fn get(self) -> f64 {
        self.0
    }

    /// The steps that the pump gets for this rate. The rule and the refusals are the ones of
    /// [`Units::to_steps`]. A rate of zero gives 0 steps, which is a legal rate.
    pub fn to_steps(self) -> Result<StepsPerHour, StepsError> {
        step_count(self.0, true).map(StepsPerHour)
    }
}

/// An amount of insulin as the pump counts it: steps of 0.05 U, in 2 bytes.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct Steps(u16);

impl Steps {
    /// A step count that the caller already holds.
    pub const fn new(steps: u16) -> Self {
        Self(steps)
    }

    /// The number of steps.
    #[must_use]
    pub const fn get(self) -> u16 {
        self.0
    }

    /// What these steps are in units. Kotlin: `steps * 0.05`.
    pub fn units(self) -> Units {
        Units(steps_to_units(u32::from(self.0)))
    }
}

/// A rate of insulin as the pump counts it: steps of 0.05 U/h, in 2 bytes.
///
/// A type of its own, so that the steps of a bolus cannot be given as a rate.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct StepsPerHour(u16);

impl StepsPerHour {
    /// A step count that the caller already holds.
    pub const fn new(steps_per_hour: u16) -> Self {
        Self(steps_per_hour)
    }

    /// The number of steps per hour.
    #[must_use]
    pub const fn get(self) -> u16 {
        self.0
    }

    /// What these steps are in units per hour. Kotlin: `steps * 0.05`.
    pub fn units_per_hour(self) -> UnitsPerHour {
        UnitsPerHour(steps_to_units(u32::from(self.0)))
    }
}

/// A number of whole minutes, in 2 bytes: the length of a temporary basal, or a time of day
/// counted from midnight.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct Minutes(u16);

impl Minutes {
    /// A number of minutes.
    pub const fn new(minutes: u16) -> Self {
        Self(minutes)
    }

    /// The number of minutes.
    #[must_use]
    pub const fn get(self) -> u16 {
        self.0
    }

    /// The whole minutes in `seconds`; the seconds over a minute are dropped. Kotlin:
    /// `timeAsSeconds / 60` for the start of a basal profile entry.
    ///
    /// `None` when the result does not fit in 2 bytes (more than 65535 minutes).
    #[must_use]
    pub fn from_seconds_cut(seconds: u32) -> Option<Self> {
        u16::try_from(seconds / 60).ok().map(Self)
    }
}
