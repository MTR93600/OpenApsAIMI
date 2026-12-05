// Plugin ML AIMI - MTRDIAB
//! AIMI ML kernel core (spec 2, section 2 (b); spec 3).
//!
//! `no_std` + `alloc`: the shared core of the phone and, later, the Pebble watch.
//! No I/O, no clock, no OS access, no threads.
//!
//! - [reader]: validation of a model artifact (spec 3 (c)), in place, zero allocation.
//! - [forward]: the reference f32 forward pass (spec 3 (e)), zero allocation.
//! - [writer]: builds artifacts (training output, tests).
//! - [rng]: SplitMix64. [math]: the approved maths functions. [crc32c]: integrity.
//!
//! No input can make this crate panic: reads are bounds-checked, sizes are checked for
//! overflow, and the clippy lints below forbid indexing, `unwrap`, `expect` and `panic!`
//! outside tests.

#![no_std]
#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::indexing_slicing, clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::todo, clippy::unimplemented)
)]

extern crate alloc;

pub mod bytes;
pub mod crc32c;
pub mod error;
pub mod format;
pub mod forward;
pub mod math;
pub mod norm;
pub mod reader;
pub mod rng;
pub mod schema;
pub mod writer;

pub use error::{FormatError, KernelError};
pub use format::HeadMode;
pub use forward::{predict_residual, predict_value};
pub use reader::{read_teacher, validate_teacher, TeacherModel};

/// Version of this crate, packed as spec 3 B.6 asks: `major << 16 | minor << 8 | patch`.
pub const ENGINE_VERSION_PACKED: u32 = pack_version(env!("CARGO_PKG_VERSION"));

#[allow(clippy::indexing_slicing)] // const evaluation of a compile-time constant: a panic is a build error
const fn parse_part(bytes: &[u8], mut i: usize) -> (u32, usize) {
    let mut v = 0u32;
    while i < bytes.len() && bytes[i] != b'.' {
        let d = bytes[i];
        if d >= b'0' && d <= b'9' {
            v = v * 10 + (d - b'0') as u32;
        }
        i += 1;
    }
    (v, i + 1)
}

#[allow(clippy::indexing_slicing)] // const evaluation of a compile-time constant: a panic is a build error
const fn pack_version(s: &str) -> u32 {
    let b = s.as_bytes();
    let (major, i) = parse_part(b, 0);
    let (minor, i) = parse_part(b, i);
    let (patch, _) = parse_part(b, i);
    (major << 16) | ((minor & 0xFF) << 8) | (patch & 0xFF)
}
