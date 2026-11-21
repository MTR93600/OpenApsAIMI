// Plugin ML AIMI - MTRDIAB
//! Error codes of the model reader (spec 3, section (c)) and of the kernel.

use core::fmt;

/// Why a model artifact was rejected. The numeric values are written in spec 3 (c) and are
/// shared with the Kotlin read-only reader: never change or reuse a value.
///
/// A rejected artifact is never used, not even in part. The caller then uses the pure
/// baseline of the host.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum FormatError {
    Magic = 0x01,
    Truncated = 0x02,
    TrailingBytes = 0x03,
    FormatVersionTooNew = 0x04,
    FormatVersionObsolete = 0x05,
    InferenceSpecTooNew = 0x06,
    InferenceSpecObsolete = 0x07,
    KindPrecisionMismatch = 0x08,
    SectionMissing = 0x09,
    SectionDuplicate = 0x0A,
    SectionOrder = 0x0B,
    SectionUnknownCritical = 0x0C,
    SizeLimit = 0x0D,
    CrcMismatch = 0x0E,
    FeatureSchemaVersion = 0x0F,
    FeatureUnknownId = 0x10,
    FeatureOrder = 0x11,
    FeatureNeutralInvalid = 0x12,
    FeatureGroupUnknown = 0x13,
    ArchInconsistent = 0x14,
    NormInvalid = 0x15,
    WeightsNonFinite = 0x16,
    WeightsCount = 0x17,
    MetaInconsistent = 0x18,
    StudentLinkMissing = 0x19,
    TeacherTripleMismatch = 0x1A,
    PrecisionNotSupported = 0x1B,
    /// Added by spec 6, section 5.3: the artifact was trained for another host.
    HostMismatch = 0x1C,
    /// Added by spec 7 section 3: the artifact has the other head mode (a VALUE model called
    /// for a residual, or the other way). See SPEC_NOTES.md, point 16.
    HeadModeMismatch = 0x1D,
}

impl FormatError {
    /// The numeric code of spec 3 (c).
    pub const fn code(self) -> u8 {
        self as u8
    }

    /// The name used in spec 3 (c), for logs and for the status screen.
    pub const fn name(self) -> &'static str {
        match self {
            FormatError::Magic => "E_MAGIC",
            FormatError::Truncated => "E_TRUNCATED",
            FormatError::TrailingBytes => "E_TRAILING_BYTES",
            FormatError::FormatVersionTooNew => "E_FORMAT_VERSION_TOO_NEW",
            FormatError::FormatVersionObsolete => "E_FORMAT_VERSION_OBSOLETE",
            FormatError::InferenceSpecTooNew => "E_INFERENCE_SPEC_TOO_NEW",
            FormatError::InferenceSpecObsolete => "E_INFERENCE_SPEC_OBSOLETE",
            FormatError::KindPrecisionMismatch => "E_KIND_PRECISION_MISMATCH",
            FormatError::SectionMissing => "E_SECTION_MISSING",
            FormatError::SectionDuplicate => "E_SECTION_DUPLICATE",
            FormatError::SectionOrder => "E_SECTION_ORDER",
            FormatError::SectionUnknownCritical => "E_SECTION_UNKNOWN_CRITICAL",
            FormatError::SizeLimit => "E_SIZE_LIMIT",
            FormatError::CrcMismatch => "E_CRC_MISMATCH",
            FormatError::FeatureSchemaVersion => "E_FEATURE_SCHEMA_VERSION",
            FormatError::FeatureUnknownId => "E_FEATURE_UNKNOWN_ID",
            FormatError::FeatureOrder => "E_FEATURE_ORDER",
            FormatError::FeatureNeutralInvalid => "E_FEATURE_NEUTRAL_INVALID",
            FormatError::FeatureGroupUnknown => "E_FEATURE_GROUP_UNKNOWN",
            FormatError::ArchInconsistent => "E_ARCH_INCONSISTENT",
            FormatError::NormInvalid => "E_NORM_INVALID",
            FormatError::WeightsNonFinite => "E_WEIGHTS_NONFINITE",
            FormatError::WeightsCount => "E_WEIGHTS_COUNT",
            FormatError::MetaInconsistent => "E_META_INCONSISTENT",
            FormatError::StudentLinkMissing => "E_STUDENT_LINK_MISSING",
            FormatError::TeacherTripleMismatch => "E_TEACHER_TRIPLE_MISMATCH",
            FormatError::PrecisionNotSupported => "E_PRECISION_NOT_SUPPORTED",
            FormatError::HostMismatch => "E_HOST_MISMATCH",
            FormatError::HeadModeMismatch => "E_HEAD_MODE_MISMATCH",
        }
    }
}

impl fmt::Display for FormatError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{} (0x{:02X})", self.name(), self.code())
    }
}

/// Any failure of an inference call.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KernelError {
    /// The artifact was rejected by the reader.
    Format(FormatError),
    /// The number of input features is not the number the model declares.
    InputLength { expected: usize, actual: usize },
    /// An input feature is NaN or infinite. The host must replace a missing optional
    /// feature by its neutral value before the call; it never sends a non-finite value.
    InputNonFinite { position: usize },
    /// The forward pass gave a NaN or an infinite value. The result is not used.
    OutputNonFinite,
}

impl From<FormatError> for KernelError {
    fn from(e: FormatError) -> Self {
        KernelError::Format(e)
    }
}

impl fmt::Display for KernelError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            KernelError::Format(e) => write!(f, "model rejected: {e}"),
            KernelError::InputLength { expected, actual } => {
                write!(f, "wrong feature count: expected {expected}, got {actual}")
            }
            KernelError::InputNonFinite { position } => {
                write!(f, "feature at position {position} is not finite")
            }
            KernelError::OutputNonFinite => write!(f, "model output is not finite"),
        }
    }
}
