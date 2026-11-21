// Plugin ML AIMI - MTRDIAB
//! Model writer: builds artifacts in the format of spec 3.
//!
//! The writer serialises what it is given. It does NOT validate: tests use it to build
//! broken artifacts on purpose. A producer (the training crate, lot L8) must run
//! [crate::reader::read_teacher] on the bytes it wrote before it saves them.

use alloc::vec::Vec;

use crate::bytes::align4;
use crate::crc32c::crc32c;
use crate::format::{self, meta};
use crate::schema::{self, feature_flag, RegistryFeature};

/// Values of the fixed header (spec 3 B.0). `total_len` is computed by the writer.
#[derive(Debug, Clone, PartialEq)]
pub struct HeaderOut {
    pub format_version: u16,
    pub header_len: u16,
    pub inference_spec_version: u16,
    pub feature_schema_version: u16,
    pub artifact_kind: u8,
    pub precision: u8,
    pub flags: u16,
    pub teacher_model_version: u64,
    pub student_spec_version: u16,
    pub artifact_id: u64,
}

impl HeaderOut {
    /// A V1 teacher header.
    pub fn teacher_v1(teacher_model_version: u64, artifact_id: u64) -> Self {
        HeaderOut {
            format_version: format::FORMAT_VERSION,
            header_len: format::HEADER_LEN as u16,
            inference_spec_version: format::INFERENCE_SPEC_VERSION,
            feature_schema_version: schema::FEATURE_SCHEMA_VERSION,
            artifact_kind: format::KIND_TEACHER,
            precision: format::PRECISION_FLOAT32,
            flags: 0,
            teacher_model_version,
            student_spec_version: 0,
            artifact_id,
        }
    }
}

/// One raw section: type, flags and payload (without padding).
#[derive(Debug, Clone, PartialEq)]
pub struct RawSection {
    pub kind: u16,
    pub flags: u16,
    pub payload: Vec<u8>,
}

impl RawSection {
    pub fn critical(kind: u16, payload: Vec<u8>) -> Self {
        RawSection { kind, flags: format::SECTION_FLAG_CRITICAL, payload }
    }
}

/// One feature descriptor (spec 3 B.2). The position is the index in the list.
#[derive(Debug, Clone, PartialEq)]
pub struct FeatureOut {
    pub id: u16,
    /// Normally the index; tests may set another value.
    pub position: u16,
    pub group: u8,
    pub flags: u8,
    pub unit_code: u8,
    pub neutral: f32,
    pub name: [u8; schema::NAME_LEN],
}

impl FeatureOut {
    /// The descriptor of a registry feature, at its own position.
    pub fn from_registry(position: u16, r: &RegistryFeature) -> Self {
        FeatureOut {
            id: r.id,
            position,
            group: r.group,
            flags: if r.required { feature_flag::REQUIRED } else { 0 },
            unit_code: r.unit_code,
            neutral: r.neutral,
            name: schema::encode_name(r.name).unwrap_or([0u8; schema::NAME_LEN]),
        }
    }
}

/// The first `count` features of the registry (`aimi-uam-v1`, whose first 20 features are
/// `aimi-smb-core-v1`), as descriptors.
pub fn registry_features(count: usize) -> Vec<FeatureOut> {
    schema::AIMI_UAM_SCHEMA_V1
        .iter()
        .take(count)
        .enumerate()
        .map(|(i, r)| FeatureOut::from_registry(i as u16, r))
        .collect()
}

/// One dense layer. `weights` is `W[o][i]`, o major, `out_dim * in_dim` values.
#[derive(Debug, Clone, PartialEq)]
pub struct LayerOut {
    pub in_dim: u16,
    pub out_dim: u16,
    pub activation: u8,
    pub weights: Vec<f32>,
    pub bias: Vec<f32>,
    /// PRELU only: `out_dim` alphas, or 1 shared alpha.
    pub alphas: Vec<f32>,
}

/// TRAINING_META (spec 3 B.6 with `host_id` of spec 6 section 5.3).
/// `teacher_model_version` is copied from the header unless `teacher_model_version_override`
/// is set (tests).
#[derive(Debug, Clone, PartialEq, Default)]
pub struct TrainingMetaOut {
    pub dataset_fingerprint: [u8; 32],
    pub train_window_start_ms: i64,
    pub train_window_end_ms: i64,
    pub training_journal_id: [u8; 16],
    pub gate_p99_error: f32,
    pub gate_max_error: f32,
    pub gate_passed: u8,
    pub training_seed: u64,
    pub rust_engine_version: u32,
    pub rust_engine_build: u32,
    pub created_at_ms: i64,
    pub host_id: [u8; format::HOST_ID_LEN],
    /// Spec 7 section 3: the [crate::format::HeadMode] code (0 RESIDUAL, 1 VALUE). Tests may
    /// write another value on purpose.
    pub head_mode: u8,
    /// Spec 7 section 4.1: the [crate::format::block_mask] bits. A VALUE head on
    /// `aimi-uam-v1` needs exactly one STEPS bit; every other file needs 0.
    pub block_mask: u8,
    /// Spec 7 section 4.1: rows with `stepsAvailable = 0`, in 1/1000 rounded down (0 when
    /// masked, and 0 for every file that is not a VALUE head on `aimi-uam-v1`).
    pub steps_missing_permille: u16,
    pub teacher_model_version_override: Option<u64>,
}

/// Encodes a host id: ASCII, at most 16 bytes, padded with 0x00.
pub fn encode_host_id(host: &str) -> Option<[u8; format::HOST_ID_LEN]> {
    let b = host.as_bytes();
    if b.len() > format::HOST_ID_LEN || !host.is_ascii() {
        return None;
    }
    let mut out = [0u8; format::HOST_ID_LEN];
    out.get_mut(..b.len())?.copy_from_slice(b);
    Some(out)
}

/// A whole teacher artifact.
#[derive(Debug, Clone, PartialEq)]
pub struct TeacherOut {
    pub header: HeaderOut,
    pub features: Vec<FeatureOut>,
    /// Written in the FEATURE_SCHEMA payload header; normally the header value.
    pub schema_payload_version: u16,
    pub layers: Vec<LayerOut>,
    /// `(mean, std)` per feature, in schema order.
    pub normalization: Vec<(f32, f32)>,
    pub meta: TrainingMetaOut,
    /// Extra sections, written after TRAINING_META and before INTEGRITY.
    pub extra_sections: Vec<RawSection>,
}

fn put_u16(out: &mut Vec<u8>, v: u16) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put_u32(out: &mut Vec<u8>, v: u32) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put_u64(out: &mut Vec<u8>, v: u64) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put_i64(out: &mut Vec<u8>, v: i64) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put_f32(out: &mut Vec<u8>, v: f32) {
    out.extend_from_slice(&v.to_le_bytes());
}

/// FEATURE_SCHEMA payload.
pub fn feature_schema_payload(features: &[FeatureOut], schema_version: u16) -> Vec<u8> {
    let mut p = Vec::new();
    put_u16(&mut p, features.len() as u16);
    put_u16(&mut p, format::FEATURE_DESCRIPTOR_LEN as u16);
    put_u16(&mut p, schema_version);
    put_u16(&mut p, 0);
    for f in features {
        put_u16(&mut p, f.id);
        put_u16(&mut p, f.position);
        p.push(f.group);
        p.push(f.flags);
        p.push(f.unit_code);
        p.push(0);
        put_f32(&mut p, f.neutral);
        p.extend_from_slice(&f.name);
        p.extend_from_slice(&[0u8; 4]);
    }
    p
}

fn layer_param_count(l: &LayerOut) -> u32 {
    let (i, o) = (u32::from(l.in_dim), u32::from(l.out_dim));
    i.saturating_mul(o).saturating_add(o).saturating_add(l.alphas.len() as u32)
}

/// ARCHITECTURE payload. Parameter counts are computed from the dimensions and alphas.
pub fn architecture_payload(layers: &[LayerOut]) -> Vec<u8> {
    let mut p = Vec::new();
    put_u16(&mut p, layers.len() as u16);
    put_u16(&mut p, 0);
    let total = layers.iter().map(layer_param_count).fold(0u32, u32::saturating_add);
    put_u32(&mut p, total);
    for l in layers {
        put_u16(&mut p, l.in_dim);
        put_u16(&mut p, l.out_dim);
        p.push(l.activation);
        p.push(1); // has_bias
        put_u16(&mut p, l.alphas.len() as u16);
        put_u32(&mut p, layer_param_count(l));
        put_u32(&mut p, 0);
    }
    p
}

/// NORMALIZATION payload.
pub fn normalization_payload(normalization: &[(f32, f32)]) -> Vec<u8> {
    let mut p = Vec::new();
    put_u16(&mut p, normalization.len() as u16);
    put_u16(&mut p, 0);
    for &(mean, std) in normalization {
        put_f32(&mut p, mean);
        put_f32(&mut p, std);
    }
    p
}

/// WEIGHTS payload, FLOAT32: per layer, weights, then biases, then PRELU alphas.
pub fn weights_payload(layers: &[LayerOut]) -> Vec<u8> {
    let mut p = Vec::new();
    p.push(format::PRECISION_FLOAT32);
    p.push(layers.len() as u8);
    put_u16(&mut p, 0);
    let w: usize = layers.iter().map(|l| l.weights.len()).sum();
    let b: usize = layers.iter().map(|l| l.bias.len()).sum();
    put_u32(&mut p, w as u32);
    put_u32(&mut p, b as u32);
    put_u32(&mut p, 0);
    for l in layers {
        l.weights.iter().for_each(|&v| put_f32(&mut p, v));
        l.bias.iter().for_each(|&v| put_f32(&mut p, v));
        l.alphas.iter().for_each(|&v| put_f32(&mut p, v));
    }
    p
}

/// TRAINING_META payload, exactly 128 bytes.
pub fn training_meta_payload(m: &TrainingMetaOut, header_teacher_model_version: u64) -> Vec<u8> {
    let mut p = Vec::new();
    p.extend_from_slice(&m.dataset_fingerprint);
    put_i64(&mut p, m.train_window_start_ms);
    put_i64(&mut p, m.train_window_end_ms);
    p.extend_from_slice(&m.training_journal_id);
    put_f32(&mut p, m.gate_p99_error);
    put_f32(&mut p, m.gate_max_error);
    p.push(m.gate_passed);
    p.extend_from_slice(&[0u8; 3]);
    put_u64(&mut p, m.training_seed);
    put_u32(&mut p, m.rust_engine_version);
    put_u32(&mut p, m.rust_engine_build);
    put_i64(&mut p, m.created_at_ms);
    put_u64(&mut p, m.teacher_model_version_override.unwrap_or(header_teacher_model_version));
    // Here p.len() == meta::HOST_ID (108): host_id goes in the reserved tail (spec 6 5.3).
    p.resize(meta::HOST_ID, 0);
    p.extend_from_slice(&m.host_id);
    // Here p.len() == meta::HEAD_MODE (124): the head mode of spec 7 section 3.
    p.push(m.head_mode);
    // Here p.len() == meta::BLOCK_MASK (125), then the u16 at meta::STEPS_MISSING_PERMILLE
    // (126): spec 7 section 4.1. The payload is then exactly 128 bytes.
    p.push(m.block_mask);
    put_u16(&mut p, m.steps_missing_permille);
    p.resize(format::TRAINING_META_LEN, 0);
    p
}

/// Writes the header, the sections (each padded to 4 bytes) and the INTEGRITY section with
/// a correct CRC-32C. `total_len` is set to the real length.
pub fn assemble(header: &HeaderOut, sections: &[RawSection]) -> Vec<u8> {
    let mut out = Vec::new();
    out.extend_from_slice(&format::MAGIC);
    put_u16(&mut out, header.format_version);
    put_u16(&mut out, header.header_len);
    put_u32(&mut out, 0); // total_len, set below
    put_u16(&mut out, header.inference_spec_version);
    put_u16(&mut out, header.feature_schema_version);
    out.push(header.artifact_kind);
    out.push(header.precision);
    put_u16(&mut out, header.flags);
    put_u64(&mut out, header.teacher_model_version);
    put_u16(&mut out, header.student_spec_version);
    out.extend_from_slice(&[0u8; 6]);
    put_u64(&mut out, header.artifact_id);
    for s in sections {
        put_u16(&mut out, s.kind);
        put_u16(&mut out, s.flags);
        put_u32(&mut out, s.payload.len() as u32);
        out.extend_from_slice(&s.payload);
        let padded = align4(s.payload.len()).unwrap_or(s.payload.len());
        out.resize(out.len().saturating_add(padded.saturating_sub(s.payload.len())), 0);
    }
    let covered = out.len();
    put_u16(&mut out, format::SECTION_INTEGRITY);
    put_u16(&mut out, format::SECTION_FLAG_CRITICAL);
    put_u32(&mut out, format::INTEGRITY_LEN as u32);
    out.push(format::INTEGRITY_ALGORITHM_CRC32C);
    out.extend_from_slice(&[0u8; 3]);
    put_u32(&mut out, 0); // crc, set by reseal
    put_u32(&mut out, covered as u32);
    put_u32(&mut out, 0);
    let total = out.len() as u32;
    if let Some(slot) = out.get_mut(format::header::TOTAL_LEN..format::header::TOTAL_LEN + 4) {
        slot.copy_from_slice(&total.to_le_bytes());
    }
    reseal(&mut out);
    out
}

/// Recomputes the CRC-32C of an artifact whose last 24 bytes are the INTEGRITY section.
/// Tests use it after they change a byte on purpose, so that the change reaches the check
/// they want to test instead of `E_CRC_MISMATCH`. Returns false when the layout is not the
/// expected one.
pub fn reseal(bytes: &mut [u8]) -> bool {
    let integrity_frame = format::SECTION_HEADER_LEN + format::INTEGRITY_LEN;
    let Some(start) = bytes.len().checked_sub(integrity_frame) else {
        return false;
    };
    let Some(covered) = bytes.get(..start) else {
        return false;
    };
    let crc = crc32c(covered);
    // INTEGRITY payload: algorithm u8, 3 reserved, crc32c u32, covered_len u32, reserved u32.
    let crc_offset = start + format::SECTION_HEADER_LEN + 4;
    let Some(slot) = bytes.get_mut(crc_offset..crc_offset + 8) else {
        return false;
    };
    let (crc_slot, covered_slot) = slot.split_at_mut(4);
    crc_slot.copy_from_slice(&crc.to_le_bytes());
    covered_slot.copy_from_slice(&(start as u32).to_le_bytes());
    true
}

/// Offset and length of the first payload of the given section type, or `None`.
pub fn find_section(bytes: &[u8], kind: u16) -> Option<(usize, usize)> {
    let mut offset = format::HEADER_LEN;
    while offset.checked_add(format::SECTION_HEADER_LEN)? <= bytes.len() {
        let k = crate::bytes::u16_at(bytes, offset)?;
        let len = crate::bytes::u32_at(bytes, offset + 4)? as usize;
        let payload = offset + format::SECTION_HEADER_LEN;
        if k == kind {
            return Some((payload, len));
        }
        offset = payload.checked_add(align4(len)?)?;
    }
    None
}

/// Test support: a V1 teacher with the reference architecture of spec 2
/// (20 -> 16 -> 8 -> 1, LeakyReLU encoded as PRELU with one shared alpha 0.01 per hidden
/// layer, see H-B), weights drawn from SplitMix64(`seed`) in [-0.5, 0.5), mean = the neutral
/// value of each feature and std = 10. It is NOT a trained model and must never be used to
/// dose.
pub fn sample_teacher_v1(host: &str, seed: u64) -> TeacherOut {
    sample_teacher(host, seed, schema::KnownSchema::SmbCoreV1, crate::format::HeadMode::Residual)
}

/// Test support: like [sample_teacher_v1], for any known schema and head mode
/// (`N -> 16 -> 8 -> 1`). It is NOT a trained model and must never be used to dose.
pub fn sample_teacher(host: &str, seed: u64, known: schema::KnownSchema, mode: crate::format::HeadMode) -> TeacherOut {
    let registry = known.features();
    let n = registry.len() as u16;
    let mut rng = crate::rng::SplitMix64::new(seed);
    let mut draw = |n: usize| -> Vec<f32> { (0..n).map(|_| (rng.next_f64() - 0.5) as f32).collect() };
    let dims: [(u16, u16, u8); 3] = [
        (n, 16, format::ACTIVATION_PRELU),
        (16, 8, format::ACTIVATION_PRELU),
        (8, 1, format::ACTIVATION_LINEAR),
    ];
    let layers = dims
        .iter()
        .map(|&(i, o, act)| LayerOut {
            in_dim: i,
            out_dim: o,
            activation: act,
            weights: draw(usize::from(i) * usize::from(o)),
            bias: draw(usize::from(o)),
            alphas: if act == format::ACTIVATION_PRELU { alloc::vec![0.01] } else { Vec::new() },
        })
        .collect();
    let features = registry_features(registry.len());
    let normalization = registry.iter().map(|r| (r.neutral, 10.0)).collect();
    TeacherOut {
        header: HeaderOut::teacher_v1(7, 0x1234_5678_9ABC_DEF0),
        features,
        schema_payload_version: schema::FEATURE_SCHEMA_VERSION,
        layers,
        normalization,
        meta: TrainingMetaOut {
            train_window_start_ms: 1_700_000_000_000,
            train_window_end_ms: 1_700_600_000_000,
            gate_passed: 1,
            training_seed: seed,
            rust_engine_version: crate::ENGINE_VERSION_PACKED,
            created_at_ms: 1_700_700_000_000,
            host_id: encode_host_id(host).unwrap_or([0u8; format::HOST_ID_LEN]),
            head_mode: mode.code(),
            // A VALUE head on aimi-uam-v1 needs one STEPS bit (spec 7 section 4.1): the
            // sample says "kept", as most trained files will.
            block_mask: if known == schema::KnownSchema::AimiUamV1 && mode == crate::format::HeadMode::Value {
                format::block_mask::STEPS_BLOCK_KEPT_GATED
            } else {
                0
            },
            ..TrainingMetaOut::default()
        },
        extra_sections: Vec::new(),
    }
}

impl TeacherOut {
    /// The list of sections of this artifact, before INTEGRITY.
    pub fn sections(&self) -> Vec<RawSection> {
        let mut s = alloc::vec![
            RawSection::critical(
                format::SECTION_FEATURE_SCHEMA,
                feature_schema_payload(&self.features, self.schema_payload_version),
            ),
            RawSection::critical(format::SECTION_ARCHITECTURE, architecture_payload(&self.layers)),
            RawSection::critical(format::SECTION_NORMALIZATION, normalization_payload(&self.normalization)),
            RawSection::critical(format::SECTION_WEIGHTS, weights_payload(&self.layers)),
            RawSection::critical(
                format::SECTION_TRAINING_META,
                training_meta_payload(&self.meta, self.header.teacher_model_version),
            ),
        ];
        s.extend(self.extra_sections.iter().cloned());
        s
    }

    /// The artifact bytes.
    pub fn encode(&self) -> Vec<u8> {
        assemble(&self.header, &self.sections())
    }
}
