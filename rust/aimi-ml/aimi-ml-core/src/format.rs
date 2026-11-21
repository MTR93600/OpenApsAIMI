// Plugin ML AIMI - MTRDIAB
//! Constants of the model format (spec 3, sections (a) and (b), and spec 6 section 5.3).
//! Little-endian everywhere.

/// `AIMI\x1AMDL`.
pub const MAGIC: [u8; 8] = [0x41, 0x49, 0x4D, 0x49, 0x1A, 0x4D, 0x44, 0x4C];

/// Format version of this reader (`F` in spec 3 (c)).
pub const FORMAT_VERSION: u16 = 1;
/// Inference spec version of this kernel (`S` in spec 3 (c)). This is also the
/// "kernel min version" of an artifact: an artifact that needs a newer forward than this
/// kernel is rejected with `E_INFERENCE_SPEC_TOO_NEW` (see SPEC_NOTES.md, point 1).
pub const INFERENCE_SPEC_VERSION: u16 = 1;

pub const HEADER_LEN: usize = 48;

/// Offsets in the fixed header (spec 3 B.0).
pub mod header {
    pub const MAGIC: usize = 0;
    pub const FORMAT_VERSION: usize = 8;
    pub const HEADER_LEN: usize = 10;
    pub const TOTAL_LEN: usize = 12;
    pub const INFERENCE_SPEC_VERSION: usize = 16;
    pub const FEATURE_SCHEMA_VERSION: usize = 18;
    pub const ARTIFACT_KIND: usize = 20;
    pub const PRECISION: usize = 21;
    pub const FLAGS: usize = 22;
    pub const TEACHER_MODEL_VERSION: usize = 24;
    pub const STUDENT_SPEC_VERSION: usize = 32;
    pub const ARTIFACT_ID: usize = 40;
}

pub const KIND_TEACHER: u8 = 1;
pub const KIND_STUDENT: u8 = 2;
pub const PRECISION_FLOAT32: u8 = 1;
pub const PRECISION_INT8: u8 = 2;
pub const FLAG_HAS_STUDENT_LINK: u16 = 1 << 0;

/// Section frame (spec 3 B.1): type u16, flags u16, payload_len u32.
pub const SECTION_HEADER_LEN: usize = 8;
pub const SECTION_FLAG_OPTIONAL: u16 = 1 << 15;
pub const SECTION_FLAG_CRITICAL: u16 = 1 << 14;

pub const SECTION_FEATURE_SCHEMA: u16 = 0x0002;
pub const SECTION_ARCHITECTURE: u16 = 0x0003;
pub const SECTION_NORMALIZATION: u16 = 0x0004;
pub const SECTION_WEIGHTS: u16 = 0x0005;
pub const SECTION_TRAINING_META: u16 = 0x0006;
pub const SECTION_STUDENT_LINK: u16 = 0x0007;
pub const SECTION_INTEGRITY: u16 = 0x00FF;

/// FEATURE_SCHEMA (B.2).
pub const FEATURE_SCHEMA_HEADER_LEN: usize = 8;
pub const FEATURE_DESCRIPTOR_LEN: usize = 40;

/// ARCHITECTURE (B.3).
pub const ARCH_HEADER_LEN: usize = 8;
pub const LAYER_DESCRIPTOR_LEN: usize = 16;
pub const ACTIVATION_LINEAR: u8 = 0;
pub const ACTIVATION_RELU: u8 = 1;
pub const ACTIVATION_PRELU: u8 = 2;

/// NORMALIZATION (B.4).
pub const NORM_HEADER_LEN: usize = 4;
/// `std` must be strictly above this value (spec 2 step 9, spec 3 B.4).
pub const MIN_STD: f32 = 1e-6;

/// WEIGHTS (B.5).
pub const WEIGHTS_HEADER_LEN: usize = 16;

/// TRAINING_META (B.6, spec 6 section 5.3).
pub const TRAINING_META_LEN: usize = 128;
pub mod meta {
    pub const DATASET_FINGERPRINT: usize = 0;
    pub const TRAIN_WINDOW_START_MS: usize = 32;
    pub const TRAIN_WINDOW_END_MS: usize = 40;
    pub const TRAINING_JOURNAL_ID: usize = 48;
    pub const GATE_P99_ERROR: usize = 64;
    pub const GATE_MAX_ERROR: usize = 68;
    pub const GATE_PASSED: usize = 72;
    pub const TRAINING_SEED: usize = 76;
    pub const RUST_ENGINE_VERSION: usize = 84;
    pub const RUST_ENGINE_BUILD: usize = 88;
    pub const CREATED_AT_MS: usize = 92;
    pub const TEACHER_MODEL_VERSION: usize = 100;
    /// Spec 6 section 5.3: 16 ASCII bytes padded with 0x00, in the reserved tail.
    /// The first reserved byte after the last field of B.6 (see SPEC_NOTES.md, point 3).
    pub const HOST_ID: usize = 108;
    /// Spec 7 section 3: head mode, one byte in the reserved tail, after `host_id`
    /// (see SPEC_NOTES.md, point 16). Bytes 125 to 127 stay reserved.
    pub const HEAD_MODE: usize = 124;
}
pub const HOST_ID_LEN: usize = 16;

/// What the model output means (spec 7 section 2). Written in TRAINING_META at
/// [meta::HEAD_MODE]. Files written before spec 7 have 0 there, which is [HeadMode::Residual]:
/// that is what they are.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum HeadMode {
    /// A bounded adjustment of the host dose (spec 6), OpenAPS SMB host.
    Residual = 0,
    /// A full SMB dose in insulin units, in place of the `modelUAM.tflite` output (spec 7),
    /// AIMI host.
    Value = 1,
}

impl HeadMode {
    /// The byte written in the file.
    pub const fn code(self) -> u8 {
        self as u8
    }

    /// The mode of a file byte, or `None` for an unknown value.
    pub const fn from_code(code: u8) -> Option<HeadMode> {
        match code {
            0 => Some(HeadMode::Residual),
            1 => Some(HeadMode::Value),
            _ => None,
        }
    }

    /// The name used in spec 7 and in the training journal.
    pub const fn name(self) -> &'static str {
        match self {
            HeadMode::Residual => "RESIDUAL",
            HeadMode::Value => "VALUE",
        }
    }
}

/// STUDENT_LINK (B.7).
pub const STUDENT_LINK_LEN: usize = 64;

/// INTEGRITY (B.8).
pub const INTEGRITY_LEN: usize = 16;
pub const INTEGRITY_ALGORITHM_CRC32C: u8 = 1;

/// Hard limits (spec 3 (a)).
pub const MAX_TEACHER_FILE_LEN: usize = 65_536;
pub const MAX_STUDENT_FILE_LEN: usize = 8_192;
pub const MAX_FEATURES: usize = 64;
pub const MAX_LAYERS: usize = 8;
pub const MAX_LAYER_WIDTH: usize = 128;
pub const MAX_TOTAL_PARAMS: usize = 32_768;
