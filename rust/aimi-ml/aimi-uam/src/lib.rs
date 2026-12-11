// AIMI dose core - MTRDIAB
//! The shipped UAM model of the AIMI dose path (`modelUAM.tflite`) as a pure function.
//!
//! [`predict`] gives the same float32 BITS as TensorFlow Lite 2.4.0 on arm64 (Android
//! `arm64-v8a` and the iOS build of the repo), for the 67 reference vectors of
//! `plugins/aps/src/tfliteParity/vectors.txt`. TensorFlow Lite on x86_64 uses another order and
//! gives other bits; this crate follows arm64, which is what a phone runs.
//!
//! The Kotlin twin is `UamPureModel` in `plugins/aps` (package `openAPSAIMI.uam`): the same
//! tables, the same order, the same tests.
//!
//! The model (read from the flatbuffer):
//! - `z[i] = (x[i] - NORM_SUB[i]) * NORM_MUL[i]` (SUB then MUL, two rounded steps);
//! - dense 18 -> 9, RELU; dense 9 -> 5, RELU; dense 5 -> 2, RELU; dense 2 -> 1, no activation;
//! - PRELU with one slope: `y >= 0 ? y : y * alpha`.
//!
//! There is no `tanh`, `exp` or other libm function in this model.
//!
//! The order of the float operations is the one TFLite uses on arm64. It is part of the
//! contract, because float addition is not associative:
//! - a layer with at least 4 outputs and at least 4 inputs (layers 1 and 2) runs in the NEON
//!   "custom gemv" of TFLite: 4 lane sums with a fused multiply-add, see [`dot_gemv`];
//! - a smaller layer (layers 3 and 4) runs in the Ruy NEON kernel: one running sum with a
//!   fused multiply-add, then the bias, see [`dot_ruy`].
//!
//! The fused multiply-add is [`fma_f32`]. It uses `f64` and integer steps only, so it gives the
//! same bits on every target, with or without an FMA instruction, and it does not need `std`
//! or libm. No other place of this file has a multiply followed by an add, so a compiler that
//! fuses such pairs cannot change a result here.
//!
//! No heap, no I/O, no clock. Inputs must be finite; the caller replaces a non-finite input by
//! 0 before the call, as it did before TFLite ([`sanitize_with_count`]).
//!
//! Inputs far from real life. The model has no upper limit: the answer of [`predict`] grows with
//! the size of an input, and a finite input far outside real life gives an answer of thousands of
//! units. Such an answer is not believed: [`dose_from_raw`] gives 0 for a raw output above
//! [`UAM_MAX_PLAUSIBLE_ANSWER_U`] (30 U; exactly 30 U is still accepted), the same as for a raw
//! output that is not finite. So the dose is never above 30 U. Why 30: no cap of the loop is
//! above 30 U, and real inputs stay below. This bound is a plausibility check, NOT a safety
//! limit. The safety limits are in the tick of the Kotlin code: the max SMB and max IOB caps
//! applied after the model.
//!
//! When a sum inside the model goes past the largest float32, the answer of [`predict`] is not
//! finite (an infinity, then a NaN), and [`dose_from_raw`] gives 0. That needs an input near 1e38
//! and happens for 5 of the 18 inputs.
//!
//! An input that is infinite or not a number is replaced by 0 before the call. A row where every
//! input is replaced gives the answer of the all-zero row, about 1.24 U, not 0.
//!
//! TensorFlow Lite gave the same large raw answers for large finite inputs. It differed only at
//! the overflow, where it cut the sum to the largest float32.
//!
//! The lines of `plugins/aps/src/tfliteParity/uam_dose_steps.txt` hold all of this for both
//! languages.
//!
//! The steps from the inputs to the dose (the Kotlin `AimiUamInference`) are in the module
//! `dose`: [`sanitize_with_count`], [`round4`], [`is_plausible_answer`], [`dose_from_raw`] and
//! [`predict_dose`].

#![no_std]
#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::indexing_slicing, clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::todo, clippy::unimplemented)
)]

mod dose;
mod weights;

pub use dose::{
    dose_from_raw, is_plausible_answer, is_usable, predict_dose, round4, sanitize_with_count, UAM_MAX_PLAUSIBLE_ANSWER_U,
};
use weights::{B1, B2, B3, B4, NORM_MUL, NORM_SUB, PRELU_ALPHA, W1, W2, W3, W4};

/// The number of input features.
pub const INPUTS: usize = 18;

/// `a * b + c` in float32 with ONE rounding (round to nearest, ties to even).
///
/// Steps:
/// - `p = a * b` in `f64` is exact: two 24-bit numbers give at most 48 bits, `f64` holds 53;
/// - `s = p + c` is rounded to `f64`; `err` is the exact error of that sum (the 2Sum steps);
/// - if the sum was not exact and the last bit of `s` is 0, `s` moves one step toward the true
///   value. This is "round to odd". A value rounded to odd in 53 bits and then rounded to
///   nearest in 24 bits gives the same result as one rounding of the true value.
///
/// If a compiler fuses `a * b + c` of the first two lines into one `f64` fma, `s` is the same,
/// because `p` is exact.
#[inline]
pub fn fma_f32(a: f32, b: f32, c: f32) -> f32 {
    let p = f64::from(a) * f64::from(b);
    let c = f64::from(c);
    let s = p + c;
    if !s.is_finite() {
        return s as f32;
    }
    let bv = s - p;
    let err = (p - (s - bv)) + (c - bv);
    if err != 0.0 {
        let bits = s.to_bits();
        if bits & 1 == 0 {
            // The true value is further from zero when `err` and `s` have the same sign.
            let away = (err > 0.0) == (s > 0.0);
            let moved = if away { bits.wrapping_add(1) } else { bits.wrapping_sub(1) };
            return f64::from_bits(moved) as f32;
        }
    }
    s as f32
}

/// One output of a layer, the TFLite NEON "custom gemv" order
/// (`cpu_backend_gemm_custom_gemv.h`, float). `inputs.len()` must be 4 or more.
///
/// - 4 lane sums start at 0. For the full groups of 4, value `i` goes to lane `i % 4`:
///   `lane = fma(w[i], x[i], lane)`.
/// - The 1 to 3 values left go to the LAST lanes: value `i` goes to lane `i - (n - 4)`.
///   (TFLite loads the last 4 values again and sets the already used inputs to 0.)
/// - Then `(lane0 + lane1) + (lane2 + lane3)`, then `+ bias`.
fn dot_gemv(row: &[u32], inputs: &[f32], bias: f32) -> f32 {
    let n = inputs.len();
    let left = n % 4;
    let full = n - left;
    let mut lanes = [0f32; 4];
    for (i, (&w, &x)) in row.iter().zip(inputs).enumerate() {
        let lane = if i < full { i % 4 } else { i - full + 4 - left };
        if let Some(acc) = lanes.get_mut(lane) {
            *acc = fma_f32(f32::from_bits(w), x, *acc);
        }
    }
    let [l0, l1, l2, l3] = lanes;
    ((l0 + l1) + (l2 + l3)) + bias
}

/// One output of a layer, the Ruy NEON kernel order:
/// `acc = 0; acc = fma(w[i], x[i], acc)` for `i` ascending, then `+ bias`.
fn dot_ruy(row: &[u32], inputs: &[f32], bias: f32) -> f32 {
    let mut acc = 0f32;
    for (&w, &x) in row.iter().zip(inputs) {
        acc = fma_f32(f32::from_bits(w), x, acc);
    }
    acc + bias
}

/// `max(x, 0)` as the NEON `fmax` does it: `-0.0` becomes `+0.0`. A NaN stays a NaN.
#[inline]
fn relu(x: f32) -> f32 {
    if x <= 0.0 {
        0.0
    } else {
        x
    }
}

/// One dense layer. `weights` holds `outputs.len()` rows of `inputs.len()` values.
/// TFLite picks the kernel from the shape: the custom gemv needs 4 rows and 4 columns.
fn dense(weights: &[u32], bias: &[u32], inputs: &[f32], outputs: &mut [f32], with_relu: bool) {
    let gemv = outputs.len() >= 4 && inputs.len() >= 4;
    let rows = weights.chunks_exact(inputs.len());
    for ((out, row), &b) in outputs.iter_mut().zip(rows).zip(bias) {
        let b = f32::from_bits(b);
        let acc = if gemv { dot_gemv(row, inputs, b) } else { dot_ruy(row, inputs, b) };
        *out = if with_relu { relu(acc) } else { acc };
    }
}

/// The raw output of the model, the float TFLite returns before any rounding by the caller.
pub fn predict(features: &[f32; INPUTS]) -> f32 {
    let mut z = [0f32; INPUTS];
    for (((out, &x), &mean), &scale) in z.iter_mut().zip(features).zip(&NORM_SUB).zip(&NORM_MUL) {
        // Two steps: the subtraction is rounded, then the multiplication is rounded.
        let centred = x - f32::from_bits(mean);
        *out = centred * f32::from_bits(scale);
    }

    let mut h1 = [0f32; 9];
    dense(&W1, &B1, &z, &mut h1, true);
    let mut h2 = [0f32; 5];
    dense(&W2, &B2, &h1, &mut h2, true);
    let mut h3 = [0f32; 2];
    dense(&W3, &B3, &h2, &mut h3, true);
    let mut h4 = [0f32; 1];
    dense(&W4, &B4, &h3, &mut h4, false);

    let [y] = h4;
    if y >= 0.0 {
        y
    } else {
        y * f32::from_bits(PRELU_ALPHA)
    }
}

#[cfg(test)]
mod tests {
    use super::weights::{B1, B2, B3, B4, NORM_MUL, NORM_SUB, PRELU_ALPHA, W1, W2, W3, W4};

    /// The model file the app ships. One copy in git, in the Kotlin module.
    const MODEL: &[u8] = include_bytes!("../../../../plugins/aps/src/tfliteParity/modelUAM.tflite");

    fn holds(table: &[u32]) -> bool {
        let mut bytes = [0u8; 162 * 4];
        let wanted = &mut bytes[..table.len() * 4];
        for (slot, word) in wanted.chunks_exact_mut(4).zip(table) {
            slot.copy_from_slice(&word.to_le_bytes());
        }
        MODEL.windows(wanted.len()).any(|window| window == wanted)
    }

    /// Every table is a run of bytes of the shipped model file, in the same order.
    #[test]
    fn every_weight_table_is_in_the_model_file() {
        assert_eq!(MODEL.len(), 4504);
        let tables: [(&str, &[u32]); 11] = [
            ("NORM_SUB", &NORM_SUB),
            ("NORM_MUL", &NORM_MUL),
            ("W1", &W1),
            ("B1", &B1),
            ("W2", &W2),
            ("B2", &B2),
            ("W3", &W3),
            ("B3", &B3),
            ("W4", &W4),
            ("B4", &B4),
            ("PRELU_ALPHA", &[PRELU_ALPHA]),
        ];
        for (name, table) in tables {
            assert!(holds(table), "{name} is not in the model file");
        }
    }
}
