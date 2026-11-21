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
