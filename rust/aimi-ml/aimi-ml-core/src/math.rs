// Plugin ML AIMI - MTRDIAB
//! The approved maths functions (spec 2, "Déterminisme et arithmétique"): `sqrt` and `exp`
//! from the `libm` crate, and nothing else. Any other transcendental function (ln, powf,
//! tanh, sin, ...) needs a new spec first.
//!
//! The f32 forward pass uses none of them: only `+`, `-`, `*`, `/` and comparisons.
//! These are for the training crate (lot L8).

/// Square root, from `libm` (approved).
#[inline]
pub fn sqrt(x: f64) -> f64 {
    libm::sqrt(x)
}

/// Exponential, from `libm` (approved).
#[inline]
pub fn exp(x: f64) -> f64 {
    libm::exp(x)
}
