// Plugin ML AIMI - MTRDIAB
//! The reference f32 forward pass (spec 3 (e), `inference_spec_version` 1).
//!
//! Rules, and only these, define a conforming engine:
//! - everything in f32 IEEE-754, round to nearest even; no f64 in the forward;
//! - z-score by division: `z = (x - mean) / std` (never a multiplication by 1/std);
//! - per output neuron: `acc = bias; for i ascending: acc = acc + W[o][i] * z[i]`, with the
//!   multiplication and the addition rounded separately (no FMA contraction, no fast-math);
//! - RELU = `max(x, 0)`, PRELU = `x >= 0 ? x : alpha * x`.
//!
//! Rust never fuses `a * b + c` into an FMA unless `mul_add` is called, and this file never
//! calls it. The test `no_fma_contraction` checks this on every target the tests run on.
//!
//! No heap allocation: two stack buffers of 128 f32.

use crate::bytes::f32_index;
use crate::error::{FormatError, KernelError};
use crate::format::{self, HeadMode, ACTIVATION_LINEAR, ACTIVATION_PRELU, ACTIVATION_RELU};
use crate::reader::TeacherModel;
use crate::schema::{KnownSchema, AIMI_UAM_SCHEMA_V1, AIMI_UAM_STEPS_BLOCK};

/// Data that should be there after validation. If it is not, the artifact is treated as
/// broken, never read "as well as possible".
fn at(bytes: &[u8], base: usize, index: usize) -> Result<f32, KernelError> {
    f32_index(bytes, base, index).ok_or(KernelError::Format(FormatError::Truncated))
}

impl TeacherModel<'_> {
    /// The residual predicted by a RESIDUAL model, in insulin units, before any cap.
    /// A VALUE model is refused (`E_HEAD_MODE_MISMATCH`, spec 7 section 3).
    ///
    /// `features` are the raw (not normalized) values, in the positions of the model's
    /// feature schema, all finite. The caller (the plugin, then the host) applies the
    /// caps; the kernel never caps.
    pub fn predict_residual(&self, features: &[f32]) -> Result<f32, KernelError> {
        self.predict(HeadMode::Residual, features)
    }

    /// The SMB dose predicted by a VALUE model, in insulin units, before any cap
    /// (spec 7 section 2). A RESIDUAL model is refused (`E_HEAD_MODE_MISMATCH`).
    pub fn predict_value(&self, features: &[f32]) -> Result<f32, KernelError> {
        self.predict(HeadMode::Value, features)
    }

    /// The output of the model in the head mode the caller expects, before any cap. A model of
    /// the other mode is refused (`E_HEAD_MODE_MISMATCH`, spec 7 section 3). The training uses
    /// it for its f32 check, with the mode of the run.
    pub fn predict(&self, mode: HeadMode, features: &[f32]) -> Result<f32, KernelError> {
        self.check_head_mode(mode)?;
        self.forward(features)
    }

    /// The raw output of the network, with no head mode check. Private to this crate: every
    /// public call checks the mode first.
    pub(crate) fn forward(&self, features: &[f32]) -> Result<f32, KernelError> {
        if features.len() != self.feature_count {
            return Err(KernelError::InputLength { expected: self.feature_count, actual: features.len() });
        }
        if let Some(position) = features.iter().position(|x| !x.is_finite()) {
            return Err(KernelError::InputNonFinite { position });
        }

        let mut buf_a = [0f32; format::MAX_LAYER_WIDTH];
        let mut buf_b = [0f32; format::MAX_LAYER_WIDTH];
        let mut current: &mut [f32; format::MAX_LAYER_WIDTH] = &mut buf_a;
        let mut next: &mut [f32; format::MAX_LAYER_WIDTH] = &mut buf_b;

        // Spec 7 section 4.1, defence in depth: a VALUE model of `aimi-uam-v1` trained with
        // the STEPS block masked never saw a step value. Features 21 to 27 are set to their
        // neutral value here, whatever the caller gives (the shell should already do it). A
        // non-finite value is still refused above: it means the caller is broken.
        let neutral_steps =
            self.head_mode() == HeadMode::Value && self.schema() == KnownSchema::AimiUamV1 && self.steps_block_masked();

        for (i, (&x, z)) in features.iter().zip(current.iter_mut()).enumerate() {
            let x = if neutral_steps && AIMI_UAM_STEPS_BLOCK.contains(&i) {
                AIMI_UAM_SCHEMA_V1.get(i).map_or(x, |f| f.neutral)
            } else {
                x
            };
            let mean = at(self.bytes, self.norm_offset, i.wrapping_mul(2))?;
            let std = at(self.bytes, self.norm_offset, i.wrapping_mul(2).wrapping_add(1))?;
            *z = (x - mean) / std;
        }

        for layer in self.layers() {
            let inputs = current.get(..layer.in_dim).ok_or(KernelError::Format(FormatError::ArchInconsistent))?;
            let outputs = next.get_mut(..layer.out_dim).ok_or(KernelError::Format(FormatError::ArchInconsistent))?;
            for (o, out) in outputs.iter_mut().enumerate() {
                let mut acc = at(self.bytes, layer.bias_offset, o)?;
                let row = o.wrapping_mul(layer.in_dim);
                for (i, &z) in inputs.iter().enumerate() {
                    let w = at(self.bytes, layer.weights_offset, row.wrapping_add(i))?;
                    // Multiplication rounded first, then the addition: never one fused step.
                    acc += w * z;
                }
                *out = match layer.activation {
                    ACTIVATION_LINEAR => acc,
                    ACTIVATION_RELU => relu(acc),
                    ACTIVATION_PRELU => {
                        // One alpha per output, or one shared alpha (alpha_count = 1).
                        let alpha_index = if layer.alpha_count == 1 { 0 } else { o };
                        let alpha = at(self.bytes, layer.alpha_offset, alpha_index)?;
                        if acc >= 0.0 {
                            acc
                        } else {
                            alpha * acc
                        }
                    }
                    _ => return Err(KernelError::Format(FormatError::ArchInconsistent)),
                };
            }
            core::mem::swap(&mut current, &mut next);
        }

        let y = current.first().copied().ok_or(KernelError::Format(FormatError::ArchInconsistent))?;
        if !y.is_finite() {
            return Err(KernelError::OutputNonFinite);
        }
        Ok(y)
    }
}

/// `max(x, 0)`. A NaN stays NaN, so that the final finite check rejects it.
#[inline]
fn relu(x: f32) -> f32 {
    if x < 0.0 {
        0.0
    } else {
        x
    }
}

/// Validates the artifact (spec 3 (c), full), checks the host (spec 6 section 5.3) and the
/// RESIDUAL head mode (spec 7 section 3), and runs the forward pass. The tick call of the
/// OpenAPS SMB host.
pub fn predict_residual(artifact: &[u8], expected_host: &[u8], features: &[f32]) -> Result<f32, KernelError> {
    let model = crate::reader::validate_teacher(artifact, expected_host, HeadMode::Residual)?;
    model.forward(features)
}

/// Same checks with the VALUE head mode (spec 7 section 2): the tick call of the AIMI host.
/// The result is a dose in insulin units before any cap; the host caps it.
pub fn predict_value(artifact: &[u8], expected_host: &[u8], features: &[f32]) -> Result<f32, KernelError> {
    let model = crate::reader::validate_teacher(artifact, expected_host, HeadMode::Value)?;
    model.forward(features)
}
