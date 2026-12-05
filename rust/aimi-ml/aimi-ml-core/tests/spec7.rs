// Plugin ML AIMI - MTRDIAB
//! Spec 7: the `aimi-uam-v1` feature schema, the STEPS unit code and the head mode of
//! TRAINING_META.

mod common;

use aimi_ml_core::format::{self, meta, HeadMode};
use aimi_ml_core::schema::{self, unit, KnownSchema, AIMI_UAM_SCHEMA_V1, SMB_FEATURE_SCHEMA_V1};
use aimi_ml_core::writer::{find_section, registry_features, reseal, sample_teacher, TeacherOut};
use aimi_ml_core::{predict_residual, predict_value, read_teacher, validate_teacher, FormatError, KernelError};
use common::{assert_rejected, v1, HOST};

const AIMI: &str = "AIMI";

fn uam_value() -> TeacherOut {
    sample_teacher(AIMI, 31, KnownSchema::AimiUamV1, HeadMode::Value)
}

fn neutral(known: KnownSchema) -> Vec<f32> {
    known.features().iter().map(|f| f.neutral).collect()
}

#[test]
fn uam_schema_is_spec_7_section_4() {
    assert_eq!(unit::STEPS, 13);
    assert_eq!(AIMI_UAM_SCHEMA_V1.len(), 28);
    // F01 to F20 are aimi-smb-core-v1, entry by entry.
    for (a, b) in SMB_FEATURE_SCHEMA_V1.iter().zip(AIMI_UAM_SCHEMA_V1.iter()) {
        assert_eq!(a, b);
    }
    // id, name, unit, min, max, neutral, required (spec 7 section 4 table).
    type Row = (u16, &'static str, u8, f64, f64, f32, bool);
    let expected: [Row; 8] = [
        (21, "steps5m", unit::STEPS, 0.0, 2_000.0, 0.0, false),
        (22, "steps10m", unit::STEPS, 0.0, 4_000.0, 0.0, false),
        (23, "steps15m", unit::STEPS, 0.0, 6_000.0, 0.0, false),
        (24, "steps30m", unit::STEPS, 0.0, 12_000.0, 0.0, false),
        (25, "steps60m", unit::STEPS, 0.0, 20_000.0, 0.0, false),
        (26, "steps180m", unit::STEPS, 0.0, 40_000.0, 0.0, false),
        (27, "stepsAvailable", unit::NONE, 0.0, 1.0, 0.0, true),
        (28, "mealSignalAgeMin", unit::MINUTES, 0.0, 120.0, 120.0, false),
    ];
    for (r, e) in AIMI_UAM_SCHEMA_V1[20..].iter().zip(expected.iter()) {
        assert_eq!((r.id, r.name, r.unit_code, r.min, r.max, r.neutral, r.required), *e);
        assert_eq!(r.group, schema::group::CORE_V1);
        assert!(schema::encode_name(r.name).is_some());
    }
    for (i, r) in AIMI_UAM_SCHEMA_V1.iter().enumerate() {
        assert_eq!(usize::from(r.id), i + 1, "position = id - 1");
        assert!(r.min <= f64::from(r.neutral) && f64::from(r.neutral) <= r.max, "neutral of {} in its domain", r.name);
    }
    assert_eq!(KnownSchema::AimiUamV1.id(), "aimi-uam-v1");
    assert_eq!(KnownSchema::SmbCoreV1.id(), "aimi-smb-core-v1");
}

#[test]
fn both_known_schemas_are_read() {
    let smb = v1().encode();
    let m = read_teacher(&smb, HeadMode::Residual).unwrap();
    assert_eq!(m.schema(), KnownSchema::SmbCoreV1);
    assert_eq!(m.head_mode(), HeadMode::Residual);

    let uam = uam_value().encode();
    let m = read_teacher(&uam, HeadMode::Value).unwrap();
    assert_eq!(m.schema(), KnownSchema::AimiUamV1);
    assert_eq!(m.feature_count(), 28);
    assert_eq!(m.head_mode(), HeadMode::Value);
    assert!(predict_value(&uam, AIMI.as_bytes(), &neutral(KnownSchema::AimiUamV1)).unwrap().is_finite());
}

#[test]
fn a_cut_inside_the_uam_schema_is_not_a_known_schema() {
    for count in 21..28 {
        let mut out = uam_value();
        out.features = registry_features(count);
        out.normalization.truncate(count);
        out.layers[0].in_dim = count as u16;
        out.layers[0].weights.truncate(16 * count);
        assert_rejected(&out.encode(), FormatError::FeatureUnknownId);
    }
}

#[test]
fn a_29th_feature_is_unknown() {
    let mut out = uam_value();
    let mut extra = out.features[27].clone();
    extra.id = 29;
    extra.position = 28;
    out.features.push(extra);
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);
}

#[test]
fn uam_descriptor_with_another_meaning_is_rejected() {
    let mut out = uam_value();
    out.features[20].unit_code = unit::NONE; // steps5m is STEPS
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    let mut out = uam_value();
    out.features[26].flags = 0; // stepsAvailable is required
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    let mut out = uam_value();
    out.features[27].neutral = 0.0; // mealSignalAgeMin neutral is 120
    assert_rejected(&out.encode(), FormatError::FeatureNeutralInvalid);
}

#[test]
fn head_mode_byte_is_written_at_124_and_read_back() {
    let bytes = uam_value().encode();
    let (p, len) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    assert_eq!(len, format::TRAINING_META_LEN);
    assert_eq!(bytes[p + meta::HEAD_MODE], 1);
    let bytes = v1().encode();
    let (p, _) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    assert_eq!(bytes[p + meta::HEAD_MODE], 0);
    assert_eq!(HeadMode::from_code(0), Some(HeadMode::Residual));
    assert_eq!(HeadMode::from_code(1), Some(HeadMode::Value));
    assert_eq!(HeadMode::from_code(2), None);
}

#[test]
fn unknown_head_mode_is_meta_inconsistent() {
    for byte in [2u8, 0x80, 0xFF] {
        let mut out = v1();
        out.meta.head_mode = byte;
        assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    }
    // Same with the byte changed in place and a fresh CRC.
    let mut bytes = v1().encode();
    let (p, _) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    bytes[p + meta::HEAD_MODE] = 7;
    assert!(reseal(&mut bytes));
    assert_rejected(&bytes, FormatError::MetaInconsistent);
}

#[test]
fn a_model_is_only_run_in_its_own_mode() {
    let residual = v1().encode();
    let value = uam_value().encode();
    let smb_in = neutral(KnownSchema::SmbCoreV1);
    let uam_in = neutral(KnownSchema::AimiUamV1);

    assert!(predict_residual(&residual, HOST.as_bytes(), &smb_in).is_ok());
    assert_eq!(
        predict_value(&residual, HOST.as_bytes(), &smb_in),
        Err(KernelError::Format(FormatError::HeadModeMismatch))
    );
    assert!(predict_value(&value, AIMI.as_bytes(), &uam_in).is_ok());
    assert_eq!(
        predict_residual(&value, AIMI.as_bytes(), &uam_in),
        Err(KernelError::Format(FormatError::HeadModeMismatch))
    );
    // The host is checked before the mode.
    assert_eq!(
        validate_teacher(&value, HOST.as_bytes(), HeadMode::Residual).unwrap_err(),
        FormatError::HostMismatch
    );
    // Every public reading call takes the mode and refuses the other one.
    assert_eq!(
        validate_teacher(&value, AIMI.as_bytes(), HeadMode::Residual).unwrap_err(),
        FormatError::HeadModeMismatch
    );
    assert_eq!(read_teacher(&value, HeadMode::Residual).unwrap_err(), FormatError::HeadModeMismatch);
    assert_eq!(read_teacher(&residual, HeadMode::Value).unwrap_err(), FormatError::HeadModeMismatch);
    // The model methods refuse too.
    let m = read_teacher(&value, HeadMode::Value).unwrap();
    assert_eq!(m.predict_residual(&uam_in), Err(KernelError::Format(FormatError::HeadModeMismatch)));
    assert_eq!(m.predict(HeadMode::Residual, &uam_in), Err(KernelError::Format(FormatError::HeadModeMismatch)));
    let direct = predict_value(&value, AIMI.as_bytes(), &uam_in).unwrap().to_bits();
    assert_eq!(m.predict(HeadMode::Value, &uam_in).unwrap().to_bits(), direct);
    assert_eq!(m.predict_value(&uam_in).unwrap().to_bits(), direct);
    assert_eq!(FormatError::HeadModeMismatch.code(), 0x1D);
    assert_eq!(FormatError::HeadModeMismatch.to_string(), "E_HEAD_MODE_MISMATCH (0x1D)");
}

#[test]
fn residual_model_with_the_uam_schema_is_allowed_by_the_reader() {
    // The reader does not tie a schema to a mode (see SPEC_NOTES.md, point 16).
    let out = sample_teacher(AIMI, 3, KnownSchema::AimiUamV1, HeadMode::Residual);
    let bytes = out.encode();
    assert!(predict_residual(&bytes, AIMI.as_bytes(), &neutral(KnownSchema::AimiUamV1)).is_ok());
}

// ---------------------------------------------------------------- spec 7 section 4.1

use format::block_mask::{STEPS_BLOCK_KEPT_GATED, STEPS_BLOCK_MASKED};

fn uam_masked() -> TeacherOut {
    let mut out = uam_value();
    out.meta.block_mask = STEPS_BLOCK_MASKED;
    out
}

/// Writes `mask` and `permille` in place in the bytes of `out`, with a fresh CRC.
fn patched(out: &TeacherOut, mask: u8, permille: u16) -> Vec<u8> {
    let mut bytes = out.encode();
    let (p, _) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    bytes[p + meta::BLOCK_MASK] = mask;
    bytes[p + meta::STEPS_MISSING_PERMILLE..p + meta::STEPS_MISSING_PERMILLE + 2].copy_from_slice(&permille.to_le_bytes());
    assert!(reseal(&mut bytes));
    bytes
}

#[test]
fn block_fields_are_written_at_125_and_126_and_read_back() {
    assert_eq!((STEPS_BLOCK_MASKED, STEPS_BLOCK_KEPT_GATED, format::block_mask::KNOWN), (1, 2, 3));
    // Kept behind the gate (the sample VALUE teacher of aimi-uam-v1).
    let mut out = uam_value();
    assert_eq!(out.meta.block_mask, STEPS_BLOCK_KEPT_GATED);
    out.meta.steps_missing_permille = 306;
    let bytes = out.encode();
    let (p, _) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    assert_eq!(meta::BLOCK_MASK, meta::HEAD_MODE + 1);
    assert_eq!(meta::STEPS_MISSING_PERMILLE + 2, format::TRAINING_META_LEN);
    assert_eq!(bytes[p + meta::BLOCK_MASK], 2);
    assert_eq!(&bytes[p + meta::STEPS_MISSING_PERMILLE..p + meta::STEPS_MISSING_PERMILLE + 2], &306u16.to_le_bytes());
    let t = read_teacher(&bytes, HeadMode::Value).unwrap();
    assert_eq!(t.block_mask(), STEPS_BLOCK_KEPT_GATED);
    assert!(!t.steps_block_masked());
    assert!(t.steps_block_kept_gated());
    assert_eq!(t.steps_missing_permille(), 306);

    // Masked.
    let bytes = uam_masked().encode();
    let (p, _) = find_section(&bytes, format::SECTION_TRAINING_META).unwrap();
    assert_eq!(bytes[p + meta::BLOCK_MASK], 1);
    let t = validate_teacher(&bytes, AIMI.as_bytes(), HeadMode::Value).unwrap();
    assert!(t.steps_block_masked());
    assert!(!t.steps_block_kept_gated());
    assert_eq!(t.steps_missing_permille(), 0);

    // The full range of the missing rate is accepted on a kept block.
    for permille in [0u16, 1, 49, 50, 999, 1000] {
        let mut out = uam_value();
        out.meta.steps_missing_permille = permille;
        assert_eq!(read_teacher(&out.encode(), HeadMode::Value).unwrap().steps_missing_permille(), permille);
    }
}

#[test]
fn a_value_file_with_a_zero_block_byte_is_refused() {
    // A VALUE file of aimi-uam-v1 with 0x00 in bytes 125 to 127, like a file written before
    // the block field. No such file can be on a phone (no binding yet), and a guessed default
    // could run a model that never went through the monotonic gate: refused.
    let mut out = uam_value();
    out.meta.block_mask = 0;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    assert_rejected(&patched(&uam_value(), 0, 0), FormatError::MetaInconsistent);
    assert_rejected(&patched(&uam_value(), 0, 120), FormatError::MetaInconsistent);
    // A RESIDUAL file of the 20-feature schema (the common case before spec 7) still reads,
    // with 0 in both fields.
    let old = v1().encode();
    let t = read_teacher(&old, HeadMode::Residual).unwrap();
    assert_eq!((t.block_mask(), t.steps_missing_permille()), (0, 0));
    assert!(!t.steps_block_masked() && !t.steps_block_kept_gated());
}

#[test]
fn bad_block_fields_are_meta_inconsistent() {
    // Both STEPS bits: masked and kept at once.
    let mut out = uam_value();
    out.meta.block_mask = STEPS_BLOCK_MASKED | STEPS_BLOCK_KEPT_GATED;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    assert_rejected(&patched(&uam_value(), 3, 0), FormatError::MetaInconsistent);
    // An unknown block bit, alone or next to a valid one: the reader cannot tell the shell
    // what to do with a block it does not know.
    for mask in [4u8, 0x80, 0xFF, STEPS_BLOCK_MASKED | 4, STEPS_BLOCK_KEPT_GATED | 0x40] {
        let mut out = uam_value();
        out.meta.block_mask = mask;
        assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    }
    // A missing rate above 1000 per mille.
    let mut out = uam_value();
    out.meta.steps_missing_permille = 1001;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    assert_rejected(&patched(&uam_value(), STEPS_BLOCK_KEPT_GATED, 5000), FormatError::MetaInconsistent);
    // A masked block has no missing rate.
    let mut out = uam_masked();
    out.meta.steps_missing_permille = 10;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    // A schema without the STEPS block: the byte and the rate must be 0.
    for (mask, permille) in [(STEPS_BLOCK_MASKED, 0u16), (STEPS_BLOCK_KEPT_GATED, 0), (0, 1)] {
        let mut out = v1();
        out.meta.block_mask = mask;
        out.meta.steps_missing_permille = permille;
        assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    }
    // A RESIDUAL head on aimi-uam-v1: no step rules, the byte and the rate must be 0.
    let residual = sample_teacher(AIMI, 31, KnownSchema::AimiUamV1, HeadMode::Residual);
    assert!(read_teacher(&residual.encode(), HeadMode::Residual).is_ok());
    for (mask, permille) in [(STEPS_BLOCK_MASKED, 0u16), (STEPS_BLOCK_KEPT_GATED, 0), (0, 7)] {
        let mut out = residual.clone();
        out.meta.block_mask = mask;
        out.meta.steps_missing_permille = permille;
        assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    }
}

#[test]
fn a_masked_value_model_ignores_the_step_inputs() {
    // Defence in depth: the kernel sets features 21 to 27 to neutral for a masked artifact,
    // whatever the caller gives.
    let bytes = uam_masked().encode();
    let base = neutral(KnownSchema::AimiUamV1);
    let mut wild = base.clone();
    let wild_steps = [2_000.0f32, -50.0, 1e6, 12_000.0, 3.0e30, 40_000.0, 1.0];
    wild[schema::AIMI_UAM_STEPS_BLOCK].copy_from_slice(&wild_steps);
    let a = predict_value(&bytes, AIMI.as_bytes(), &base).unwrap();
    let b = predict_value(&bytes, AIMI.as_bytes(), &wild).unwrap();
    assert_eq!(a.to_bits(), b.to_bits());
    // Same with another base row (not all neutral outside the block).
    let mut other = base.clone();
    other[0] = 210.0;
    other[4] = 3.5;
    let mut other_wild = other.clone();
    other_wild[schema::AIMI_UAM_STEPS_BLOCK].copy_from_slice(&wild_steps);
    let t = read_teacher(&bytes, HeadMode::Value).unwrap();
    assert_eq!(t.predict_value(&other).unwrap().to_bits(), t.predict_value(&other_wild).unwrap().to_bits());
    // A non-finite value is still refused, even in the masked block.
    let mut nan = base.clone();
    nan[24] = f32::NAN;
    assert_eq!(t.predict_value(&nan), Err(KernelError::InputNonFinite { position: 24 }));
    // The same weights with the block kept do see the steps.
    let kept = uam_value().encode();
    let a = predict_value(&kept, AIMI.as_bytes(), &base).unwrap();
    let b = predict_value(&kept, AIMI.as_bytes(), &wild).unwrap();
    assert_ne!(a.to_bits(), b.to_bits());
}
