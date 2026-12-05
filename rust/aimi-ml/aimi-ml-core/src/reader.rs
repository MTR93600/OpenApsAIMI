// Plugin ML AIMI - MTRDIAB
//! The reference reader of the model format (spec 3, D.1), for teacher (FLOAT32) artifacts.
//!
//! The validation is total and done first (spec 3 (c)): the whole artifact is checked
//! (structure, versions, integrity, schema, architecture, finite values) before the first
//! multiplication. Any failure rejects the whole artifact with one error code. Nothing is
//! kept from a rejected artifact and nothing is "read as well as possible".
//!
//! The reader works in place on the caller's bytes: no copy, no allocation.
//! No input can make it panic: every read is bounds-checked and every size computation is
//! checked for overflow.

use crate::bytes::{align4, f32_at, f32_index, slice, u16_at, u32_at, u64_at, u8_at};
use crate::crc32c::crc32c;
use crate::error::FormatError;
use crate::format::{self, header, meta, HeadMode};
use crate::schema::{self, feature_flag, KnownSchema, AIMI_UAM_SCHEMA_V1, FEATURE_SCHEMA_VERSION};

type R<T> = Result<T, FormatError>;

/// One dense layer of a validated teacher, with the byte offsets of its data.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct LayerInfo {
    pub in_dim: usize,
    pub out_dim: usize,
    pub activation: u8,
    pub alpha_count: usize,
    /// Offset of `W[0][0]`; `W[o][i]` is at `weights_offset + 4 * (o * in_dim + i)`.
    pub weights_offset: usize,
    pub bias_offset: usize,
    pub alpha_offset: usize,
}

/// A teacher artifact that passed the full validation. It borrows the artifact bytes.
#[derive(Debug, Clone)]
pub struct TeacherModel<'a> {
    pub(crate) bytes: &'a [u8],
    pub(crate) feature_count: usize,
    /// Offset of the first `mean`; `mean_i` at `+8 i`, `std_i` at `+8 i + 4`.
    pub(crate) norm_offset: usize,
    pub(crate) layers: [LayerInfo; format::MAX_LAYERS],
    pub(crate) layer_count: usize,
    teacher_model_version: u64,
    artifact_id: u64,
    host_id: [u8; format::HOST_ID_LEN],
    crc: u32,
    gate_passed: bool,
    schema: KnownSchema,
    head_mode: HeadMode,
    meta_blocks: MetaBlocks,
}

/// The block fields of TRAINING_META (spec 7 section 4.1), already checked.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct MetaBlocks {
    mask: u8,
    steps_missing_permille: u16,
}

impl<'a> TeacherModel<'a> {
    pub fn feature_count(&self) -> usize {
        self.feature_count
    }
    pub fn layer_count(&self) -> usize {
        self.layer_count
    }
    pub fn layers(&self) -> &[LayerInfo] {
        self.layers.get(..self.layer_count).unwrap_or(&[])
    }
    pub fn teacher_model_version(&self) -> u64 {
        self.teacher_model_version
    }
    pub fn artifact_id(&self) -> u64 {
        self.artifact_id
    }
    pub fn crc32c(&self) -> u32 {
        self.crc
    }
    pub fn gate_passed(&self) -> bool {
        self.gate_passed
    }
    /// The known feature schema of the artifact (spec 7 section 4).
    pub fn schema(&self) -> KnownSchema {
        self.schema
    }
    /// The head mode of TRAINING_META (spec 7 section 3).
    pub fn head_mode(&self) -> HeadMode {
        self.head_mode
    }

    /// The block mask byte of TRAINING_META (spec 7 section 4.1), bits of
    /// [format::block_mask]. For a VALUE head on `aimi-uam-v1` exactly one of the two STEPS
    /// bits is set (the reader refuses anything else); 0 for every other file.
    pub fn block_mask(&self) -> u8 {
        self.meta_blocks.mask
    }

    /// True when the STEPS block (features 21 to 27) was masked for the training. The shell
    /// must then set these features to their neutral value whatever the tick says; the kernel
    /// also does it itself at every call (defence in depth).
    pub fn steps_block_masked(&self) -> bool {
        self.meta_blocks.mask & format::block_mask::STEPS_BLOCK_MASKED != 0
    }

    /// True when the STEPS block was kept for the training. Such a file is only given back by
    /// the training after the monotonic steps gate of spec 7 section 7.1 passed on it.
    pub fn steps_block_kept_gated(&self) -> bool {
        self.meta_blocks.mask & format::block_mask::STEPS_BLOCK_KEPT_GATED != 0
    }

    /// Share of training rows with `stepsAvailable = 0`, in 1/1000 rounded down, when the
    /// STEPS block was kept (spec 7 section 4.1). 0 when the block was masked, and for every
    /// file that is not a VALUE head on `aimi-uam-v1`.
    pub fn steps_missing_permille(&self) -> u16 {
        self.meta_blocks.steps_missing_permille
    }

    /// Spec 7 section 3: a model is only run in its own head mode.
    pub fn check_head_mode(&self, expected: HeadMode) -> R<()> {
        if self.head_mode != expected {
            return Err(FormatError::HeadModeMismatch);
        }
        Ok(())
    }
    /// The host id of TRAINING_META, without the 0x00 padding.
    pub fn host_id(&self) -> &[u8] {
        let n = self.host_id.iter().position(|&b| b == 0).unwrap_or(format::HOST_ID_LEN);
        self.host_id.get(..n).unwrap_or(&[])
    }

    /// Spec 6 section 5.3: the artifact must belong to the calling host.
    /// An empty host id, in the artifact or from the caller, never matches.
    pub fn check_host(&self, expected_host: &[u8]) -> R<()> {
        let own = self.host_id();
        if own.is_empty() || expected_host.is_empty() || own != expected_host {
            return Err(FormatError::HostMismatch);
        }
        Ok(())
    }
}

/// Full validation of a teacher artifact, the host check of spec 6 section 5.3, then the head
/// mode check of spec 7 section 3. This is the call to use on the dose path. The host is
/// checked before the mode.
pub fn validate_teacher<'a>(bytes: &'a [u8], expected_host: &[u8], mode: HeadMode) -> R<TeacherModel<'a>> {
    let model = read_artifact(bytes)?;
    model.check_host(expected_host)?;
    model.check_head_mode(mode)?;
    Ok(model)
}

#[derive(Debug, Clone, Copy)]
struct Section {
    kind: u16,
    flags: u16,
    payload_offset: usize,
    payload_len: usize,
    /// Offset of the next section frame (payload end plus padding).
    next: usize,
}

fn section_at(bytes: &[u8], offset: usize, total_len: usize) -> R<Section> {
    let end_of_frame = offset.checked_add(format::SECTION_HEADER_LEN).ok_or(FormatError::Truncated)?;
    if end_of_frame > total_len {
        return Err(FormatError::Truncated);
    }
    let kind = u16_at(bytes, offset).ok_or(FormatError::Truncated)?;
    let flags = u16_at(bytes, offset.wrapping_add(2)).ok_or(FormatError::Truncated)?;
    let payload_len = u32_at(bytes, offset.wrapping_add(4)).ok_or(FormatError::Truncated)? as usize;
    let padded = align4(payload_len).ok_or(FormatError::Truncated)?;
    let next = end_of_frame.checked_add(padded).ok_or(FormatError::Truncated)?;
    if next > total_len {
        return Err(FormatError::Truncated);
    }
    Ok(Section { kind, flags, payload_offset: end_of_frame, payload_len, next })
}

/// Walks the section frames until INTEGRITY. Returns the offset of the INTEGRITY frame.
fn find_integrity(bytes: &[u8], total_len: usize) -> R<usize> {
    let mut offset = format::HEADER_LEN;
    loop {
        if offset >= total_len {
            return Err(FormatError::SectionMissing);
        }
        let s = section_at(bytes, offset, total_len)?;
        if s.kind == format::SECTION_INTEGRITY {
            if s.next != total_len {
                return Err(FormatError::TrailingBytes);
            }
            return Ok(offset);
        }
        offset = s.next;
    }
}

fn check_integrity(bytes: &[u8], integrity_offset: usize, total_len: usize) -> R<u32> {
    let s = section_at(bytes, integrity_offset, total_len)?;
    if s.payload_len != format::INTEGRITY_LEN {
        return Err(FormatError::CrcMismatch);
    }
    let p = s.payload_offset;
    let algorithm = u8_at(bytes, p).ok_or(FormatError::Truncated)?;
    let stored = u32_at(bytes, p.wrapping_add(4)).ok_or(FormatError::Truncated)?;
    let covered = u32_at(bytes, p.wrapping_add(8)).ok_or(FormatError::Truncated)? as usize;
    if algorithm != format::INTEGRITY_ALGORITHM_CRC32C || covered != integrity_offset {
        return Err(FormatError::CrcMismatch);
    }
    let data = slice(bytes, 0, covered).ok_or(FormatError::Truncated)?;
    if crc32c(data) != stored {
        return Err(FormatError::CrcMismatch);
    }
    Ok(stored)
}

/// Index of a known section in the mandatory order of spec 3 B.1.
fn order_index(kind: u16) -> Option<usize> {
    match kind {
        format::SECTION_FEATURE_SCHEMA => Some(0),
        format::SECTION_ARCHITECTURE => Some(1),
        format::SECTION_NORMALIZATION => Some(2),
        format::SECTION_WEIGHTS => Some(3),
        format::SECTION_TRAINING_META => Some(4),
        format::SECTION_STUDENT_LINK => Some(5),
        _ => None,
    }
}

const IDX_TRAINING_META: usize = 4;
const IDX_STUDENT_LINK: usize = 5;

/// Full validation of a teacher artifact and the head mode check (spec 7 section 3), without
/// the host check. Use [validate_teacher] on the dose path; this one is for diagnostics only.
pub fn read_teacher(bytes: &[u8], mode: HeadMode) -> R<TeacherModel<'_>> {
    let model = read_artifact(bytes)?;
    model.check_head_mode(mode)?;
    Ok(model)
}

/// Full validation of a teacher artifact (spec 3 (c)), with no host and no head mode check.
/// Private: every public call checks the head mode, so a model is never run in the wrong mode.
fn read_artifact(bytes: &[u8]) -> R<TeacherModel<'_>> {
    // 1. Magic and fixed header.
    let magic = slice(bytes, header::MAGIC, format::MAGIC.len()).ok_or(FormatError::Truncated)?;
    if magic != format::MAGIC {
        return Err(FormatError::Magic);
    }
    if bytes.len() < format::HEADER_LEN {
        return Err(FormatError::Truncated);
    }
    let rd16 = |o: usize| u16_at(bytes, o).ok_or(FormatError::Truncated);

    // 2. Format version first: a newer format may have another layout, CRC included.
    //    Version 0 never existed, so it is obsolete.
    let format_version = rd16(header::FORMAT_VERSION)?;
    if format_version > format::FORMAT_VERSION {
        return Err(FormatError::FormatVersionTooNew);
    }
    if format_version == 0 || format_version < format::FORMAT_VERSION.saturating_sub(2) {
        return Err(FormatError::FormatVersionObsolete);
    }
    if usize::from(rd16(header::HEADER_LEN)?) != format::HEADER_LEN {
        return Err(FormatError::MetaInconsistent);
    }

    // 3. Total length and size limit.
    let total_len = u32_at(bytes, header::TOTAL_LEN).ok_or(FormatError::Truncated)? as usize;
    if bytes.len() < total_len {
        return Err(FormatError::Truncated);
    }
    if bytes.len() > total_len {
        return Err(FormatError::TrailingBytes);
    }
    let kind = u8_at(bytes, header::ARTIFACT_KIND).ok_or(FormatError::Truncated)?;
    let max_len = if kind == format::KIND_STUDENT { format::MAX_STUDENT_FILE_LEN } else { format::MAX_TEACHER_FILE_LEN };
    if total_len > max_len {
        return Err(FormatError::SizeLimit);
    }

    // 4. Section frames and integrity, before any other field is trusted.
    let integrity_offset = find_integrity(bytes, total_len)?;
    let crc = check_integrity(bytes, integrity_offset, total_len)?;

    // 5. Versions of the forward and of the feature schema.
    let inference_spec = rd16(header::INFERENCE_SPEC_VERSION)?;
    if inference_spec > format::INFERENCE_SPEC_VERSION {
        return Err(FormatError::InferenceSpecTooNew);
    }
    if inference_spec == 0 || inference_spec < format::INFERENCE_SPEC_VERSION.saturating_sub(1) {
        return Err(FormatError::InferenceSpecObsolete);
    }
    let schema_version = rd16(header::FEATURE_SCHEMA_VERSION)?;
    if schema_version == 0 || schema_version > FEATURE_SCHEMA_VERSION {
        return Err(FormatError::FeatureSchemaVersion);
    }

    // 6. Kind and precision. This kernel runs teachers only: the int8 simulator is lot L9.
    let precision = u8_at(bytes, header::PRECISION).ok_or(FormatError::Truncated)?;
    match (kind, precision) {
        (format::KIND_TEACHER, format::PRECISION_FLOAT32) => {}
        (format::KIND_STUDENT, format::PRECISION_INT8) => return Err(FormatError::PrecisionNotSupported),
        _ => return Err(FormatError::KindPrecisionMismatch),
    }
    let flags = rd16(header::FLAGS)?;
    if flags & format::FLAG_HAS_STUDENT_LINK != 0 || rd16(header::STUDENT_SPEC_VERSION)? != 0 {
        return Err(FormatError::MetaInconsistent);
    }
    let teacher_model_version = u64_at(bytes, header::TEACHER_MODEL_VERSION).ok_or(FormatError::Truncated)?;
    let artifact_id = u64_at(bytes, header::ARTIFACT_ID).ok_or(FormatError::Truncated)?;

    // 7. Section order: known sections in the order of B.1, each at most once; unknown
    //    sections only when OPTIONAL and not CRITICAL, and only after TRAINING_META.
    let mut found: [Option<Section>; 6] = [None; 6];
    let mut last: Option<usize> = None;
    let mut extension_seen = false;
    let mut offset = format::HEADER_LEN;
    while offset < integrity_offset {
        let s = section_at(bytes, offset, total_len)?;
        match order_index(s.kind) {
            Some(idx) => {
                if idx == IDX_STUDENT_LINK {
                    // A teacher never carries a student link.
                    return Err(FormatError::MetaInconsistent);
                }
                let slot = found.get_mut(idx).ok_or(FormatError::SectionOrder)?;
                if slot.is_some() {
                    return Err(FormatError::SectionDuplicate);
                }
                if extension_seen || last.is_some_and(|l| l >= idx) {
                    return Err(FormatError::SectionOrder);
                }
                *slot = Some(s);
                last = Some(idx);
            }
            None => {
                // The CRITICAL bit wins over the OPTIONAL bit: a section that says both is refused.
                if s.flags & format::SECTION_FLAG_OPTIONAL == 0 || s.flags & format::SECTION_FLAG_CRITICAL != 0 {
                    return Err(FormatError::SectionUnknownCritical);
                }
                if last.is_none_or(|l| l < IDX_TRAINING_META) {
                    return Err(FormatError::SectionOrder);
                }
                extension_seen = true;
            }
        }
        offset = s.next;
    }
    let [Some(fs), Some(arch), Some(norm), Some(weights), Some(meta_sec), _] = found else {
        return Err(FormatError::SectionMissing);
    };

    // 8. Content of each section.
    let (feature_count, schema) = check_feature_schema(bytes, fs, schema_version)?;
    let (layers, layer_count) = check_architecture(bytes, arch, feature_count)?;
    let norm_offset = check_normalization(bytes, norm, feature_count)?;
    let mut layers = layers;
    check_weights(bytes, weights, &mut layers, layer_count)?;
    let (host_id, gate_passed, head_mode, meta_blocks) =
        check_training_meta(bytes, meta_sec, teacher_model_version, schema)?;

    Ok(TeacherModel {
        bytes,
        feature_count,
        norm_offset,
        layers,
        layer_count,
        teacher_model_version,
        artifact_id,
        host_id,
        crc,
        gate_passed,
        schema,
        head_mode,
        meta_blocks,
    })
}

/// Checks that `payload_len` is exactly `expected`; shorter is a truncation.
fn exact_len(s: Section, expected: usize, longer: FormatError) -> R<()> {
    if s.payload_len < expected {
        return Err(FormatError::Truncated);
    }
    if s.payload_len > expected {
        return Err(longer);
    }
    Ok(())
}

fn mul(a: usize, b: usize) -> R<usize> {
    a.checked_mul(b).ok_or(FormatError::SizeLimit)
}

fn add(a: usize, b: usize) -> R<usize> {
    a.checked_add(b).ok_or(FormatError::SizeLimit)
}

fn check_feature_schema(bytes: &[u8], s: Section, header_schema_version: u16) -> R<(usize, KnownSchema)> {
    if s.payload_len < format::FEATURE_SCHEMA_HEADER_LEN {
        return Err(FormatError::Truncated);
    }
    let p = s.payload_offset;
    let rd16 = |o: usize| u16_at(bytes, o).ok_or(FormatError::Truncated);
    let count = usize::from(rd16(p)?);
    let descriptor_len = usize::from(rd16(add(p, 2)?)?);
    let version = rd16(add(p, 4)?)?;
    if descriptor_len != format::FEATURE_DESCRIPTOR_LEN {
        return Err(FormatError::MetaInconsistent);
    }
    if version != header_schema_version {
        return Err(FormatError::FeatureSchemaVersion);
    }
    if count == 0 || count > format::MAX_FEATURES {
        return Err(FormatError::SizeLimit);
    }
    let expected = add(format::FEATURE_SCHEMA_HEADER_LEN, mul(count, format::FEATURE_DESCRIPTOR_LEN)?)?;
    exact_len(s, expected, FormatError::MetaInconsistent)?;

    for i in 0..count {
        let d = add(add(p, format::FEATURE_SCHEMA_HEADER_LEN)?, mul(i, format::FEATURE_DESCRIPTOR_LEN)?)?;
        let id = rd16(d)?;
        let position = usize::from(rd16(add(d, 2)?)?);
        let group = u8_at(bytes, add(d, 4)?).ok_or(FormatError::Truncated)?;
        let flags = u8_at(bytes, add(d, 5)?).ok_or(FormatError::Truncated)?;
        let unit = u8_at(bytes, add(d, 6)?).ok_or(FormatError::Truncated)?;
        let neutral = f32_at(bytes, add(d, 8)?).ok_or(FormatError::Truncated)?;
        let name = slice(bytes, add(d, 12)?, schema::NAME_LEN).ok_or(FormatError::Truncated)?;

        // PHYSIO (3) is forbidden in schema version 1; 4..255 are reserved.
        if group >= schema::group::PHYSIO {
            return Err(FormatError::FeatureGroupUnknown);
        }
        if !neutral.is_finite() {
            return Err(FormatError::FeatureNeutralInvalid);
        }
        if position != i {
            return Err(FormatError::FeatureOrder);
        }
        for j in 0..i {
            let other = add(add(p, format::FEATURE_SCHEMA_HEADER_LEN)?, mul(j, format::FEATURE_DESCRIPTOR_LEN)?)?;
            if rd16(other)? == id {
                return Err(FormatError::FeatureOrder);
            }
        }
        // Prefix rule (spec 3 (c)): descriptor i must be entry i of this reader's registry.
        // The registry is aimi-uam-v1, whose first 20 entries are aimi-smb-core-v1.
        let Some(reg) = AIMI_UAM_SCHEMA_V1.get(i) else {
            return Err(FormatError::FeatureUnknownId);
        };
        if reg.id != id {
            return if AIMI_UAM_SCHEMA_V1.iter().any(|r| r.id == id) {
                Err(FormatError::FeatureOrder)
            } else {
                Err(FormatError::FeatureUnknownId)
            };
        }
        // Same id with another unit, group, name or required flag is not the same feature
        // (spec 3 (f): such a change needs a new id).
        let required = flags & feature_flag::REQUIRED != 0;
        let reg_name = schema::encode_name(reg.name).ok_or(FormatError::FeatureUnknownId)?;
        if unit != reg.unit_code || group != reg.group || required != reg.required || name != reg_name {
            return Err(FormatError::FeatureUnknownId);
        }
        if neutral.to_bits() != reg.neutral.to_bits() {
            return Err(FormatError::FeatureNeutralInvalid);
        }
    }
    // Spec 7: the artifact must use one known schema, not any cut of the registry.
    let known = KnownSchema::for_feature_count(count).ok_or(FormatError::FeatureUnknownId)?;
    Ok((count, known))
}

fn check_architecture(bytes: &[u8], s: Section, feature_count: usize) -> R<([LayerInfo; format::MAX_LAYERS], usize)> {
    if s.payload_len < format::ARCH_HEADER_LEN {
        return Err(FormatError::Truncated);
    }
    let p = s.payload_offset;
    let rd16 = |o: usize| u16_at(bytes, o).map(usize::from).ok_or(FormatError::Truncated);
    let layer_count = rd16(p)?;
    let total_params = u32_at(bytes, add(p, 4)?).ok_or(FormatError::Truncated)? as usize;
    if layer_count == 0 {
        return Err(FormatError::ArchInconsistent);
    }
    if layer_count > format::MAX_LAYERS {
        return Err(FormatError::SizeLimit);
    }
    let expected = add(format::ARCH_HEADER_LEN, mul(layer_count, format::LAYER_DESCRIPTOR_LEN)?)?;
    exact_len(s, expected, FormatError::ArchInconsistent)?;

    let mut layers = [LayerInfo::default(); format::MAX_LAYERS];
    let mut previous_out = feature_count;
    let mut sum = 0usize;
    for (k, slot) in layers.iter_mut().enumerate().take(layer_count) {
        let d = add(add(p, format::ARCH_HEADER_LEN)?, mul(k, format::LAYER_DESCRIPTOR_LEN)?)?;
        let in_dim = rd16(d)?;
        let out_dim = rd16(add(d, 2)?)?;
        let activation = u8_at(bytes, add(d, 4)?).ok_or(FormatError::Truncated)?;
        let has_bias = u8_at(bytes, add(d, 5)?).ok_or(FormatError::Truncated)?;
        let alpha_count = rd16(add(d, 6)?)?;
        let param_count = u32_at(bytes, add(d, 8)?).ok_or(FormatError::Truncated)? as usize;

        if in_dim == 0 || out_dim == 0 {
            return Err(FormatError::ArchInconsistent);
        }
        if in_dim > format::MAX_LAYER_WIDTH || out_dim > format::MAX_LAYER_WIDTH {
            return Err(FormatError::SizeLimit);
        }
        if in_dim != previous_out || has_bias != 1 {
            return Err(FormatError::ArchInconsistent);
        }
        match activation {
            format::ACTIVATION_LINEAR | format::ACTIVATION_RELU => {
                if alpha_count != 0 {
                    return Err(FormatError::ArchInconsistent);
                }
            }
            // One alpha per output, or one shared alpha for the whole layer (H-B).
            format::ACTIVATION_PRELU => {
                if alpha_count != out_dim && alpha_count != 1 {
                    return Err(FormatError::ArchInconsistent);
                }
            }
            _ => return Err(FormatError::ArchInconsistent),
        }
        let layer_params = add(add(mul(in_dim, out_dim)?, out_dim)?, alpha_count)?;
        if param_count != layer_params {
            return Err(FormatError::ArchInconsistent);
        }
        sum = add(sum, layer_params)?;
        *slot = LayerInfo { in_dim, out_dim, activation, alpha_count, ..LayerInfo::default() };
        previous_out = out_dim;
    }
    let last = layers.get(layer_count.wrapping_sub(1)).ok_or(FormatError::ArchInconsistent)?;
    if last.out_dim != 1 || last.activation != format::ACTIVATION_LINEAR {
        return Err(FormatError::ArchInconsistent);
    }
    if sum > format::MAX_TOTAL_PARAMS {
        return Err(FormatError::SizeLimit);
    }
    if total_params != sum {
        return Err(FormatError::ArchInconsistent);
    }
    Ok((layers, layer_count))
}

fn check_normalization(bytes: &[u8], s: Section, feature_count: usize) -> R<usize> {
    if s.payload_len < format::NORM_HEADER_LEN {
        return Err(FormatError::Truncated);
    }
    let p = s.payload_offset;
    let count = usize::from(u16_at(bytes, p).ok_or(FormatError::Truncated)?);
    if count != feature_count {
        return Err(FormatError::NormInvalid);
    }
    let expected = add(format::NORM_HEADER_LEN, mul(count, 8)?)?;
    exact_len(s, expected, FormatError::NormInvalid)?;
    let base = add(p, format::NORM_HEADER_LEN)?;
    for i in 0..count {
        let mean = f32_index(bytes, base, mul(i, 2)?).ok_or(FormatError::Truncated)?;
        let std = f32_index(bytes, base, add(mul(i, 2)?, 1)?).ok_or(FormatError::Truncated)?;
        // The reader rejects, it never corrects (spec 3 B.4).
        if !mean.is_finite() || !std.is_finite() || std <= format::MIN_STD {
            return Err(FormatError::NormInvalid);
        }
    }
    Ok(base)
}

fn check_weights(bytes: &[u8], s: Section, layers: &mut [LayerInfo; format::MAX_LAYERS], layer_count: usize) -> R<()> {
    if s.payload_len < format::WEIGHTS_HEADER_LEN {
        return Err(FormatError::Truncated);
    }
    let p = s.payload_offset;
    let precision = u8_at(bytes, p).ok_or(FormatError::Truncated)?;
    let count = usize::from(u8_at(bytes, add(p, 1)?).ok_or(FormatError::Truncated)?);
    let weight_count = u32_at(bytes, add(p, 4)?).ok_or(FormatError::Truncated)? as usize;
    let bias_count = u32_at(bytes, add(p, 8)?).ok_or(FormatError::Truncated)? as usize;
    if precision != format::PRECISION_FLOAT32 {
        return Err(FormatError::MetaInconsistent);
    }
    if count != layer_count {
        return Err(FormatError::WeightsCount);
    }
    let mut w_total = 0usize;
    let mut b_total = 0usize;
    let mut a_total = 0usize;
    for l in layers.iter().take(layer_count) {
        w_total = add(w_total, mul(l.in_dim, l.out_dim)?)?;
        b_total = add(b_total, l.out_dim)?;
        a_total = add(a_total, l.alpha_count)?;
    }
    if weight_count != w_total || bias_count != b_total {
        return Err(FormatError::WeightsCount);
    }
    let floats = add(add(w_total, b_total)?, a_total)?;
    let expected = add(format::WEIGHTS_HEADER_LEN, mul(floats, 4)?)?;
    if s.payload_len != expected {
        return Err(FormatError::WeightsCount);
    }
    // Per layer: weights W[o][i] (o major), then biases, then PReLU alphas.
    let mut offset = add(p, format::WEIGHTS_HEADER_LEN)?;
    for l in layers.iter_mut().take(layer_count) {
        l.weights_offset = offset;
        l.bias_offset = add(offset, mul(mul(l.in_dim, l.out_dim)?, 4)?)?;
        l.alpha_offset = add(l.bias_offset, mul(l.out_dim, 4)?)?;
        offset = add(l.alpha_offset, mul(l.alpha_count, 4)?)?;
    }
    let data = slice(bytes, add(p, format::WEIGHTS_HEADER_LEN)?, mul(floats, 4)?).ok_or(FormatError::Truncated)?;
    for chunk in data.chunks_exact(4) {
        let mut b = [0u8; 4];
        b.copy_from_slice(chunk);
        if !f32::from_le_bytes(b).is_finite() {
            return Err(FormatError::WeightsNonFinite);
        }
    }
    Ok(())
}

fn check_training_meta(
    bytes: &[u8],
    s: Section,
    header_version: u64,
    schema: KnownSchema,
) -> R<([u8; format::HOST_ID_LEN], bool, HeadMode, MetaBlocks)> {
    exact_len(s, format::TRAINING_META_LEN, FormatError::MetaInconsistent)?;
    let p = s.payload_offset;
    let version = u64_at(bytes, add(p, meta::TEACHER_MODEL_VERSION)?).ok_or(FormatError::Truncated)?;
    if version != header_version {
        return Err(FormatError::MetaInconsistent);
    }
    let gate_passed = u8_at(bytes, add(p, meta::GATE_PASSED)?).ok_or(FormatError::Truncated)?;
    if gate_passed > 1 {
        return Err(FormatError::MetaInconsistent);
    }
    let raw = slice(bytes, add(p, meta::HOST_ID)?, format::HOST_ID_LEN).ok_or(FormatError::Truncated)?;
    let mut host = [0u8; format::HOST_ID_LEN];
    host.copy_from_slice(raw);
    // Printable ASCII, then only 0x00 padding.
    let n = host.iter().position(|&b| b == 0).unwrap_or(format::HOST_ID_LEN);
    let (text, padding) = host.split_at(n);
    if !text.iter().all(|&b| (0x21..=0x7E).contains(&b)) || padding.iter().any(|&b| b != 0) {
        return Err(FormatError::MetaInconsistent);
    }
    // Spec 7 section 3: 0 = RESIDUAL, 1 = VALUE; any other value is refused.
    let mode_byte = u8_at(bytes, add(p, meta::HEAD_MODE)?).ok_or(FormatError::Truncated)?;
    let head_mode = HeadMode::from_code(mode_byte).ok_or(FormatError::MetaInconsistent)?;
    // Spec 7 section 4.1: block mask and missing rate (SPEC_NOTES.md, point 24).
    let mask = u8_at(bytes, add(p, meta::BLOCK_MASK)?).ok_or(FormatError::Truncated)?;
    let permille = u16_at(bytes, add(p, meta::STEPS_MISSING_PERMILLE)?).ok_or(FormatError::Truncated)?;
    check_block_fields(mask, permille, schema, head_mode)?;
    Ok((host, gate_passed == 1, head_mode, MetaBlocks { mask, steps_missing_permille: permille }))
}

/// The block fields of spec 7 section 4.1 (SPEC_NOTES.md, point 24).
fn check_block_fields(mask: u8, permille: u16, schema: KnownSchema, head_mode: HeadMode) -> R<()> {
    use format::block_mask::{KNOWN, STEPS_BLOCK_KEPT_GATED, STEPS_BLOCK_MASKED};
    if mask & !KNOWN != 0 || permille > format::MAX_MISSING_PERMILLE {
        return Err(FormatError::MetaInconsistent);
    }
    if schema != KnownSchema::AimiUamV1 || head_mode != HeadMode::Value {
        // Only a VALUE head on `aimi-uam-v1` has the step rules: the same bytes as before.
        return if mask == 0 && permille == 0 { Ok(()) } else { Err(FormatError::MetaInconsistent) };
    }
    // Exactly one of "masked" and "kept behind the gate". A zero byte (a file this trainer
    // never writes) and both bits are refused.
    let masked = mask & STEPS_BLOCK_MASKED != 0;
    let kept = mask & STEPS_BLOCK_KEPT_GATED != 0;
    if masked == kept {
        return Err(FormatError::MetaInconsistent);
    }
    // A masked block has no missing rate: the model never saw steps at all.
    if masked && permille != 0 {
        return Err(FormatError::MetaInconsistent);
    }
    Ok(())
}
