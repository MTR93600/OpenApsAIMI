// AIMI dose core - MTRDIAB
//! The steps around the model call: what happens to the inputs before it and to the raw output
//! after it. A port of the Kotlin `AimiUamInference` and of the number steps of
//! `UamPurePredictor` (package `openAPSAIMI` of `plugins/aps`), with the same names.
//!
//! The shared file `plugins/aps/src/tfliteParity/uam_dose_steps.txt` is written by the Kotlin
//! code and read by the test `dose_steps.rs`: both sides must give the same words.
//!
//! The rounding of [`round4`] is a CUT toward zero (the Kotlin `Float.toInt()`), not a rounding to
//! the nearest value. The Rust cast `as i32` follows the same rules as `Float.toInt()`: toward
//! zero, a value past the limits of `i32` gives the nearest limit, and a NaN gives 0.

use crate::{predict, INPUTS};

/// True for a number that is finite. False for an infinity and for a NaN.
#[inline]
pub fn is_usable(v: f32) -> bool {
    v.is_finite()
}

/// The largest answer of the model that is believed, in units of insulin. The Kotlin twin is
/// `AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U`.
///
/// Why 30: no cap of the loop is above 30 U, and real inputs stay below (the largest answer
/// in 20 million plausible input rows was 23.74 U). An answer above it comes from an input far
/// from real life, so it is not believed and the dose is 0, as for an answer that is not finite.
/// Exactly 30 U is still accepted.
///
/// This is a plausibility check, NOT a safety limit. The safety limits are the caps of the tick
/// of the Kotlin code (max SMB, max IOB), applied after the model.
pub const UAM_MAX_PLAUSIBLE_ANSWER_U: f32 = 30.0;

/// True when the raw output of the model can become a dose: it is finite and it is not above
/// [`UAM_MAX_PLAUSIBLE_ANSWER_U`]. The raw output itself is compared, before [`round4`]: one
/// float32 comparison with no arithmetic, so both languages always agree.
#[inline]
pub fn is_plausible_answer(raw: f32) -> bool {
    is_usable(raw) && raw <= UAM_MAX_PLAUSIBLE_ANSWER_U
}

/// A non-finite input becomes 0. Returns the inputs and how many were replaced.
pub fn sanitize_with_count<const N: usize>(values: &[f32; N]) -> ([f32; N], usize) {
    let mut replaced = 0usize;
    let mut out = [0f32; N];
    for (slot, &v) in out.iter_mut().zip(values) {
        if is_usable(v) {
            *slot = v;
        } else {
            replaced += 1;
        }
    }
    (out, replaced)
}

/// Cuts to four decimals toward zero, as the Android TensorFlow Lite handler always did.
///
/// Three float32 steps: `v * 10000` (rounded), the cut to `i32`, and the division of that whole
/// number (as float32) by 10000 (rounded). The result is never above 214748.36 and never a NaN.
#[inline]
pub fn round4(v: f32) -> f32 {
    let scaled = v * 10000.0;
    let whole = scaled as i32;
    whole as f32 / 10000.0
}

/// The dose the engine gets from a raw model output: 4 decimals, never negative, 0 when unusable.
///
/// A raw output that is not finite gives 0, and so does a raw output above
/// [`UAM_MAX_PLAUSIBLE_ANSWER_U`]: it is not believed, see [`is_plausible_answer`]. So the dose is
/// never above 30 U. This bound is a plausibility check, NOT a safety limit: the safety limits
/// are the caps of the tick of the Kotlin code.
pub fn dose_from_raw(raw: f32) -> f32 {
    let result = if is_plausible_answer(raw) { round4(raw) } else { 0.0 };
    // `result > 0.0` is false for a NaN and for both zeros, so the answer is then `+0.0`, as
    // the Kotlin `maxOf(0f, result)` gives for a usable value.
    if is_usable(result) && result > 0.0 {
        result
    } else {
        0.0
    }
}

/// The dose of the shipped model for `features`, the number the Kotlin `UamPurePredictor` gives:
/// [`sanitize_with_count`], then [`predict`], then [`dose_from_raw`]. It writes no text.
///
/// The model has no upper limit: a finite input far outside real life gives a very large answer.
/// An answer above [`UAM_MAX_PLAUSIBLE_ANSWER_U`] (30 U) is not believed and the dose is 0, as
/// for an answer that is not finite (a sum inside the model past the largest float32: an input
/// near 1e38, for 5 of the 18 inputs). This bound is a plausibility check, NOT a safety limit.
/// The safety limits are in the tick of the Kotlin code: the max SMB and max IOB caps applied
/// after the model.
///
/// A row where every input is infinite or not a number gives the dose of the all-zero row, about
/// 1.24 U, not 0. See "Inputs far from real life" in the crate documentation.
pub fn predict_dose(features: &[f32; INPUTS]) -> f32 {
    let (inputs, _replaced) = sanitize_with_count(features);
    dose_of_raw_output(predict(&inputs))
}

/// The last step of [`predict_dose`]: the dose for the raw output of the model. It is
/// [`dose_from_raw`] and nothing else. It is a function of its own so that a test can give it the
/// raw outputs that the model itself does not reach easily (a negative value, an infinity, a value
/// right at the 30 U bound).
#[inline]
fn dose_of_raw_output(raw: f32) -> f32 {
    dose_from_raw(raw)
}

#[cfg(test)]
mod tests {
    use super::dose_of_raw_output;

    /// The last step of `predict_dose` never gives a negative dose, an infinity or a NaN, and it
    /// cuts to 4 decimals. With `round4` alone in that step, three of these six lines fail (the two
    /// infinities and the negative value).
    #[test]
    fn the_last_step_of_predict_dose_is_dose_from_raw() {
        assert_eq!(dose_of_raw_output(f32::INFINITY).to_bits(), 0);
        assert_eq!(dose_of_raw_output(f32::NEG_INFINITY).to_bits(), 0);
        assert_eq!(dose_of_raw_output(f32::NAN).to_bits(), 0);
        assert_eq!(dose_of_raw_output(-1.0).to_bits(), 0);
        assert_eq!(dose_of_raw_output(0.00009).to_bits(), 0);
        assert_eq!(dose_of_raw_output(0.8).to_bits(), 0.8f32.to_bits());
    }

    /// The last step of `predict_dose` does not believe an answer above 30 U: the dose is 0, not
    /// 30. Exactly 30 U and the float just under it are still a dose.
    #[test]
    fn the_last_step_of_predict_dose_gives_zero_above_30_u() {
        let just_under = f32::from_bits(30f32.to_bits() - 1);
        let just_over = f32::from_bits(30f32.to_bits() + 1);
        assert_eq!(dose_of_raw_output(just_under).to_bits(), 29.9999f32.to_bits());
        assert_eq!(dose_of_raw_output(30.0).to_bits(), 30f32.to_bits());
        assert_eq!(dose_of_raw_output(just_over).to_bits(), 0);
        assert_eq!(dose_of_raw_output(31.0).to_bits(), 0);
        assert_eq!(dose_of_raw_output(12082.292).to_bits(), 0);
        assert_eq!(dose_of_raw_output(f32::MAX).to_bits(), 0);
    }
}
