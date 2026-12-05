// Plugin ML AIMI - MTRDIAB
//! AIMI ML training pipeline (spec 2 section 1, steps 1 to 12; lot L8), for the two head
//! modes of spec 7: RESIDUAL (OpenAPS SMB host) and VALUE (AIMI host, the model that replaces
//! `modelUAM.tflite`).
//!
//! - [corpus]: the corpus buffer written by the Kotlin shell (labels included, spec 7 section 7).
//! - [config]: the run configuration buffer (master seed, end of window, spec 2 constants).
//! - [pipeline]: the steps, the outcomes and the journal; the output is a `.aimi` teacher
//!   written by the core writer and read back by the core reader.
//! - [runner]: one asynchronous run at a time, with cancel and status.
//!
//! The layouts are in `SPEC_NOTES.md` (points 18 to 22). This crate produces candidates only:
//! promotion and activation belong to spec 4 and to an explicit gesture of the user.

#![forbid(unsafe_code)]
// Numeric code over small fixed arrays reads more clearly with index loops.
#![allow(clippy::needless_range_loop)]

pub mod config;
pub mod corpus;
pub mod journal;
pub mod net;
pub mod pipeline;
pub mod runner;
pub mod seeds;
pub mod sha256;
pub mod steps;
/// Synthetic corpora for the tests of this crate and of `aimi-ml-ffi`. Never patient data.
pub mod synthetic;

pub use pipeline::{run, Outcome, RunControl, RunResult};
pub use runner::{RunError, Runner, StartError};

/// Version of the core crate this pipeline is built with (for the training journal).
pub const CORE_ENGINE_VERSION: u32 = aimi_ml_core::ENGINE_VERSION_PACKED;

/// Version of the C ABI of `aimi-ml-ffi` (written in the journal; the FFI crate uses this
/// constant, so there is one value).
pub const FFI_ABI_VERSION: u32 = 2;

/// The `libm` version pinned in `Cargo.lock` (journal, spec 2 section 4 point 10). A test
/// reads `Cargo.lock` and fails when they differ.
pub const LIBM_VERSION: &str = "0.2.16";

#[cfg(test)]
mod tests {
    #[test]
    fn libm_version_is_the_one_of_cargo_lock() {
        let lock = include_str!("../../Cargo.lock");
        let expected = format!("name = \"libm\"\nversion = \"{}\"", super::LIBM_VERSION);
        assert!(lock.contains(&expected), "update LIBM_VERSION");
    }
}
