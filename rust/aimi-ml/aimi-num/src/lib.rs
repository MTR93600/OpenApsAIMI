// AIMI dose core - MTRDIAB
//! Number rules of the AIMI dose core.
//!
//! The dose core must give the same bits on Android, iOS and the watch. This crate is the one
//! place that says how a number is rounded, clamped, cast and passed to a maths function. Every
//! rule here copies a rule of the Kotlin dose path, named in the doc of each function.
//!
//! `no_std`, no `alloc`, no `unsafe`, no I/O. No input can make this crate panic: where the
//! Kotlin code throws, the function here returns [NumError]. The dose core turns that error into
//! a tick error, as the Kotlin loop does with the exception.
//!
//! - [round]: the rounding rules.
//! - [step]: rounding to a pump step (`Round.roundTo`, `floorTo`, `ceilTo`).
//! - [clamp]: `coerceIn`, `coerceAtLeast`, `coerceAtMost`.
//! - [cast]: number conversions.
//! - [math]: the approved maths functions, from the `libm` crate only.

#![no_std]
#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::indexing_slicing, clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::todo, clippy::unimplemented)
)]

pub mod cast;
pub mod clamp;
pub mod error;
pub mod math;
pub mod round;
pub mod step;

pub use error::NumError;
