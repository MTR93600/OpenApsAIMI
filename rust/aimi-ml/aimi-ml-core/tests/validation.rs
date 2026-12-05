// Plugin ML AIMI - MTRDIAB
//! Conformance of the reader: round trip and every rejection code (spec 3 (c)).

mod common;

use aimi_ml_core::format::{self, header, HeadMode};
use aimi_ml_core::writer::{assemble, find_section, reseal, RawSection};
use aimi_ml_core::{read_teacher, validate_teacher, FormatError};
use common::{assert_rejected, put_u16, put_u32, tiny, v1, HOST};

// ---------------------------------------------------------------- round trip

#[test]
fn v1_teacher_round_trip() {
    let out = v1();
    let bytes = out.encode();
    let model = read_teacher(&bytes, HeadMode::Residual).expect("valid artifact");
    assert_eq!(model.feature_count(), 20);
    assert_eq!(model.layer_count(), 3);
    let dims: Vec<(usize, usize, u8, usize)> =
        model.layers().iter().map(|l| (l.in_dim, l.out_dim, l.activation, l.alpha_count)).collect();
    assert_eq!(
        dims,
        vec![
            (20, 16, format::ACTIVATION_PRELU, 1),
            (16, 8, format::ACTIVATION_PRELU, 1),
            (8, 1, format::ACTIVATION_LINEAR, 0)
        ]
    );
    assert_eq!(model.teacher_model_version(), 7);
    assert_eq!(model.artifact_id(), 0x1234_5678_9ABC_DEF0);
    assert_eq!(model.host_id(), HOST.as_bytes());
    assert!(model.gate_passed());
    // 481 parameters of spec 0 (H-A) + 2 shared PReLU alphas stored after the biases
    // (SPEC_NOTES.md point 2): 3 208 bytes of the consolidation table + 8.
    assert_eq!(bytes.len(), 3216);
    // Encoding is deterministic, byte for byte.
    assert_eq!(bytes, v1().encode());
}

#[test]
fn section_sizes_match_the_consolidation_table() {
    let bytes = v1().encode();
    let len = |kind| find_section(&bytes, kind).unwrap().1;
    assert_eq!(len(format::SECTION_FEATURE_SCHEMA) + 8, 816);
    assert_eq!(len(format::SECTION_ARCHITECTURE) + 8, 64);
    assert_eq!(len(format::SECTION_NORMALIZATION) + 8, 172);
    assert_eq!(len(format::SECTION_WEIGHTS) + 8, 1948 + 8);
    assert_eq!(len(format::SECTION_TRAINING_META) + 8, 136);
}

#[test]
fn optional_unknown_section_after_meta_is_skipped() {
    let mut out = v1();
    out.extra_sections.push(RawSection { kind: 0x0042, flags: format::SECTION_FLAG_OPTIONAL, payload: vec![1, 2, 3] });
    let bytes = out.encode();
    let model = read_teacher(&bytes, HeadMode::Residual).expect("optional extension accepted");
    let plain = v1().encode();
    let features: Vec<f32> = aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1.iter().map(|f| f.neutral + 1.0).collect();
    let a = model.predict_residual(&features).unwrap();
    let b = read_teacher(&plain, HeadMode::Residual).unwrap().predict_residual(&features).unwrap();
    assert_eq!(a.to_bits(), b.to_bits());
}

#[test]
fn prefix_of_the_registry_is_accepted() {
    // A schema with only the first 2 features is a prefix of the reader's registry.
    let bytes = tiny(format::ACTIVATION_RELU, vec![]).encode();
    assert_eq!(read_teacher(&bytes, HeadMode::Residual).unwrap().feature_count(), 2);
}

// ---------------------------------------------------------------- header

#[test]
fn bad_magic() {
    let mut bytes = v1().encode();
    bytes[3] = b'X';
    assert_rejected(&bytes, FormatError::Magic);
    assert_rejected(b"AIM", FormatError::Truncated);
    assert_rejected(&[], FormatError::Truncated);
}

#[test]
fn format_version_too_new_and_obsolete() {
    let mut bytes = v1().encode();
    put_u16(&mut bytes, header::FORMAT_VERSION, 2);
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::FormatVersionTooNew);
    put_u16(&mut bytes, header::FORMAT_VERSION, 0);
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::FormatVersionObsolete);
}

#[test]
fn inference_spec_version_too_new_is_rejected() {
    // The artifact asks for a forward semantics (inference_spec_version) newer than this
    // kernel: SPEC_NOTES.md point 1.
    let mut out = v1();
    out.header.inference_spec_version = format::INFERENCE_SPEC_VERSION + 1;
    assert_rejected(&out.encode(), FormatError::InferenceSpecTooNew);
    out.header.inference_spec_version = 0;
    assert_rejected(&out.encode(), FormatError::InferenceSpecObsolete);
}

#[test]
fn header_len_must_be_48() {
    let mut out = v1();
    out.header.header_len = 52;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
}

#[test]
fn kind_and_precision() {
    let mut out = v1();
    out.header.precision = format::PRECISION_INT8;
    assert_rejected(&out.encode(), FormatError::KindPrecisionMismatch);
    out.header.artifact_kind = format::KIND_STUDENT;
    // A real student (INT8): this kernel has no int8 path before lot L9.
    assert_rejected(&out.encode(), FormatError::PrecisionNotSupported);
    out.header.artifact_kind = 9;
    assert_rejected(&out.encode(), FormatError::KindPrecisionMismatch);
}

#[test]
fn teacher_with_student_link_flag_or_section() {
    let mut out = v1();
    out.header.flags = format::FLAG_HAS_STUDENT_LINK;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    let mut out = v1();
    out.header.student_spec_version = 1;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
    let mut out = v1();
    out.extra_sections.push(RawSection::critical(format::SECTION_STUDENT_LINK, vec![0; 64]));
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
}

// ---------------------------------------------------------------- lengths and integrity

#[test]
fn bad_checksum() {
    let mut bytes = v1().encode();
    let (w, _) = find_section(&bytes, format::SECTION_WEIGHTS).unwrap();
    bytes[w + 40] ^= 0x01; // one bit of one weight, CRC not updated
    assert_rejected(&bytes, FormatError::CrcMismatch);

    let mut bytes = v1().encode();
    let crc_offset = bytes.len() - 16 + 4;
    bytes[crc_offset] ^= 0xFF;
    assert_rejected(&bytes, FormatError::CrcMismatch);

    // Unknown integrity algorithm.
    let mut bytes = v1().encode();
    let algo = bytes.len() - 16;
    bytes[algo] = 2;
    assert_rejected(&bytes, FormatError::CrcMismatch);
}

#[test]
fn truncated_buffer() {
    let bytes = v1().encode();
    assert_rejected(&bytes[..bytes.len() - 1], FormatError::Truncated);
    assert_rejected(&bytes[..47], FormatError::Truncated);
    assert_rejected(&bytes[..100], FormatError::Truncated);
}

#[test]
fn truncated_section() {
    // WEIGHTS claims more bytes than the file has.
    let mut bytes = v1().encode();
    let (w, len) = find_section(&bytes, format::SECTION_WEIGHTS).unwrap();
    put_u32(&mut bytes, w - 4, (len + 4096) as u32);
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::Truncated);
    // A payload_len that would overflow.
    put_u32(&mut bytes, w - 4, u32::MAX);
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::Truncated);
}

#[test]
fn trailing_bytes() {
    let mut bytes = v1().encode();
    bytes.push(0);
    assert_rejected(&bytes, FormatError::TrailingBytes);
}

#[test]
fn bytes_after_integrity_inside_total_len() {
    let mut bytes = v1().encode();
    bytes.extend_from_slice(&[0u8; 8]);
    let total = bytes.len() as u32;
    put_u32(&mut bytes, header::TOTAL_LEN, total);
    assert_rejected(&bytes, FormatError::TrailingBytes);
}

#[test]
fn file_too_large() {
    let mut out = v1();
    out.extra_sections.push(RawSection { kind: 0x0042, flags: format::SECTION_FLAG_OPTIONAL, payload: vec![0; 70_000] });
    assert_rejected(&out.encode(), FormatError::SizeLimit);
}

// ---------------------------------------------------------------- sections

fn sections_without(kind: u16) -> Vec<RawSection> {
    v1().sections().into_iter().filter(|s| s.kind != kind).collect()
}

#[test]
fn unknown_critical_section() {
    let mut out = v1();
    out.extra_sections.push(RawSection::critical(0x0042, vec![0; 4]));
    assert_rejected(&out.encode(), FormatError::SectionUnknownCritical);
    // No flag at all is not "optional" either.
    let mut out = v1();
    out.extra_sections.push(RawSection { kind: 0x0042, flags: 0, payload: vec![] });
    assert_rejected(&out.encode(), FormatError::SectionUnknownCritical);
    // A section that says both OPTIONAL and CRITICAL is refused: the safer reading wins.
    let mut out = v1();
    out.extra_sections.push(RawSection {
        kind: 0x0042,
        flags: format::SECTION_FLAG_OPTIONAL | format::SECTION_FLAG_CRITICAL,
        payload: vec![],
    });
    assert_rejected(&out.encode(), FormatError::SectionUnknownCritical);
}

#[test]
fn missing_duplicate_and_misordered_sections() {
    let out = v1();
    for kind in [
        format::SECTION_FEATURE_SCHEMA,
        format::SECTION_ARCHITECTURE,
        format::SECTION_NORMALIZATION,
        format::SECTION_WEIGHTS,
        format::SECTION_TRAINING_META,
    ] {
        assert_rejected(&assemble(&out.header, &sections_without(kind)), FormatError::SectionMissing);
    }

    let mut s = out.sections();
    let arch = s[1].clone();
    s.insert(2, arch);
    assert_rejected(&assemble(&out.header, &s), FormatError::SectionDuplicate);

    let mut s = out.sections();
    s.swap(0, 1);
    assert_rejected(&assemble(&out.header, &s), FormatError::SectionOrder);

    // An optional extension before TRAINING_META is out of order.
    let mut s = out.sections();
    s.insert(2, RawSection { kind: 0x0042, flags: format::SECTION_FLAG_OPTIONAL, payload: vec![] });
    assert_rejected(&assemble(&out.header, &s), FormatError::SectionOrder);

    // No INTEGRITY at all: header and sections only.
    let full = out.encode();
    let mut no_integrity = full[..full.len() - 24].to_vec();
    let total = no_integrity.len() as u32;
    put_u32(&mut no_integrity, header::TOTAL_LEN, total);
    assert_rejected(&no_integrity, FormatError::SectionMissing);
}

// ---------------------------------------------------------------- feature schema

#[test]
fn schema_unknown_feature_id() {
    let mut out = v1();
    out.features[3].id = 99;
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    // 21 features: the 21st is not in the reader's registry.
    let mut out = v1();
    let mut extra = out.features[19].clone();
    extra.id = 21;
    extra.position = 20;
    out.features.push(extra);
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);
}

#[test]
fn schema_order() {
    let mut out = v1();
    out.features.swap(0, 1);
    out.features[0].position = 0;
    out.features[1].position = 1;
    assert_rejected(&out.encode(), FormatError::FeatureOrder);

    let mut out = v1();
    out.features[5].position = 6;
    assert_rejected(&out.encode(), FormatError::FeatureOrder);

    let mut out = v1();
    out.features[1].id = 1; // duplicate id
    assert_rejected(&out.encode(), FormatError::FeatureOrder);
}

#[test]
fn schema_same_id_but_different_meaning() {
    let mut out = v1();
    out.features[0].unit_code = aimi_ml_core::schema::unit::UNITS;
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    let mut out = v1();
    out.features[0].name[0] = b'B';
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    let mut out = v1();
    out.features[8].flags = aimi_ml_core::schema::feature_flag::REQUIRED; // sensitivityRatio is optional
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);

    let mut out = v1();
    out.features[2].group = aimi_ml_core::schema::group::CONTEXT_V1;
    assert_rejected(&out.encode(), FormatError::FeatureUnknownId);
}

#[test]
fn schema_group_physio_and_reserved() {
    let mut out = v1();
    out.features[4].group = aimi_ml_core::schema::group::PHYSIO;
    assert_rejected(&out.encode(), FormatError::FeatureGroupUnknown);
    out.features[4].group = 200;
    assert_rejected(&out.encode(), FormatError::FeatureGroupUnknown);
}

#[test]
fn schema_neutral_values() {
    let mut out = v1();
    out.features[0].neutral = 121.0;
    assert_rejected(&out.encode(), FormatError::FeatureNeutralInvalid);
    out.features[0].neutral = f32::NAN;
    assert_rejected(&out.encode(), FormatError::FeatureNeutralInvalid);
    out.features[0].neutral = f32::INFINITY;
    assert_rejected(&out.encode(), FormatError::FeatureNeutralInvalid);
}

#[test]
fn schema_version_mismatch() {
    let mut out = v1();
    out.header.feature_schema_version = 2;
    out.schema_payload_version = 2;
    assert_rejected(&out.encode(), FormatError::FeatureSchemaVersion);

    let mut out = v1();
    out.schema_payload_version = 2; // payload differs from the header
    assert_rejected(&out.encode(), FormatError::FeatureSchemaVersion);
}

#[test]
fn schema_size_limits() {
    let mut out = tiny(format::ACTIVATION_RELU, vec![]);
    out.features.clear();
    out.normalization.clear();
    assert_rejected(&out.encode(), FormatError::SizeLimit);
}

// ---------------------------------------------------------------- architecture

#[test]
fn architecture_inconsistent() {
    let mut out = v1();
    out.layers[2].activation = format::ACTIVATION_RELU; // output must be LINEAR
    assert_rejected(&out.encode(), FormatError::ArchInconsistent);

    let mut out = v1();
    out.layers[1].in_dim = 15; // chain broken
    assert_rejected(&out.encode(), FormatError::ArchInconsistent);

    let mut out = v1();
    out.layers[1].activation = 7; // unknown activation
    out.layers[1].alphas.clear();
    assert_rejected(&out.encode(), FormatError::ArchInconsistent);

    let mut out = v1();
    out.layers[0].alphas = vec![0.01; 3]; // neither 1 nor out_dim alphas
    assert_rejected(&out.encode(), FormatError::ArchInconsistent);

    let mut out = v1();
    out.layers[2].alphas = vec![0.01]; // alpha on a LINEAR layer
    assert_rejected(&out.encode(), FormatError::ArchInconsistent);

    // total_param_count does not match the layers.
    let mut bytes = v1().encode();
    let (a, _) = find_section(&bytes, format::SECTION_ARCHITECTURE).unwrap();
    put_u32(&mut bytes, a + 4, 480);
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::ArchInconsistent);

    // has_bias must be 1.
    let mut bytes = v1().encode();
    let (a, _) = find_section(&bytes, format::SECTION_ARCHITECTURE).unwrap();
    bytes[a + 8 + 5] = 0;
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::ArchInconsistent);
}

#[test]
fn architecture_size_limits() {
    // Layer wider than 128.
    let mut out = tiny(format::ACTIVATION_RELU, vec![]);
    out.layers[0].out_dim = 129;
    out.layers[1].in_dim = 129;
    assert_rejected(&out.encode(), FormatError::SizeLimit);

    // More than 8 layers.
    let mut out = tiny(format::ACTIVATION_RELU, vec![]);
    let hidden = out.layers[0].clone();
    let mut square = hidden.clone();
    square.in_dim = 2;
    square.weights = vec![1.0; 4];
    let last = out.layers[1].clone();
    out.layers = vec![hidden];
    for _ in 0..8 {
        out.layers.push(square.clone());
    }
    out.layers.push(last);
    assert_rejected(&out.encode(), FormatError::SizeLimit);
}

// ---------------------------------------------------------------- normalization

#[test]
fn normalization_invalid() {
    for (mean, std) in [(0.0, 0.0), (0.0, 1e-6), (0.0, -1.0), (f32::NAN, 1.0), (0.0, f32::NAN), (0.0, f32::INFINITY)] {
        let mut out = v1();
        out.normalization[3] = (mean, std);
        assert_rejected(&out.encode(), FormatError::NormInvalid);
    }
    let mut out = v1();
    out.normalization.pop();
    assert_rejected(&out.encode(), FormatError::NormInvalid);
}

// ---------------------------------------------------------------- weights

#[test]
fn nan_or_infinite_weight() {
    let mut out = v1();
    out.layers[1].weights[17] = f32::NAN;
    assert_rejected(&out.encode(), FormatError::WeightsNonFinite);

    let mut out = v1();
    out.layers[0].bias[3] = f32::NEG_INFINITY;
    assert_rejected(&out.encode(), FormatError::WeightsNonFinite);

    let mut out = v1();
    out.layers[0].alphas[0] = f32::NAN;
    assert_rejected(&out.encode(), FormatError::WeightsNonFinite);
}

#[test]
fn weights_count() {
    let mut out = v1();
    out.layers[0].weights.pop();
    assert_rejected(&out.encode(), FormatError::WeightsCount);

    let mut out = v1();
    out.layers[2].bias.push(0.0);
    assert_rejected(&out.encode(), FormatError::WeightsCount);

    // layer_count of WEIGHTS differs from ARCHITECTURE.
    let mut bytes = v1().encode();
    let (w, _) = find_section(&bytes, format::SECTION_WEIGHTS).unwrap();
    bytes[w + 1] = 2;
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::WeightsCount);

    // precision of WEIGHTS differs from the header.
    let mut bytes = v1().encode();
    bytes[w] = format::PRECISION_INT8;
    reseal(&mut bytes);
    assert_rejected(&bytes, FormatError::MetaInconsistent);
}

// ---------------------------------------------------------------- training meta and host

#[test]
fn meta_inconsistent() {
    let mut out = v1();
    out.meta.teacher_model_version_override = Some(8);
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);

    let mut out = v1();
    out.meta.gate_passed = 2;
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);

    // Host id with a byte after the padding.
    let mut out = v1();
    out.meta.host_id = *b"AIMI\0\0\0\0\0X\0\0\0\0\0\0";
    assert_rejected(&out.encode(), FormatError::MetaInconsistent);
}

#[test]
fn host_mismatch() {
    let bytes = v1().encode();
    assert!(validate_teacher(&bytes, HOST.as_bytes(), HeadMode::Residual).is_ok());
    assert_eq!(validate_teacher(&bytes, b"AIMI", HeadMode::Residual).unwrap_err(), FormatError::HostMismatch);
    assert_eq!(validate_teacher(&bytes, b"", HeadMode::Residual).unwrap_err(), FormatError::HostMismatch);
    assert_eq!(validate_teacher(&bytes, b"OPENAPS_SMB2", HeadMode::Residual).unwrap_err(), FormatError::HostMismatch);

    let mut out = v1();
    out.meta.host_id = [0; 16]; // a model that does not say its host is never used
    let bytes = out.encode();
    assert_eq!(validate_teacher(&bytes, HOST.as_bytes(), HeadMode::Residual).unwrap_err(), FormatError::HostMismatch);
}

// ---------------------------------------------------------------- no panic

#[test]
fn no_input_makes_the_reader_panic() {
    let bytes = v1().encode();
    // Every prefix.
    for n in 0..bytes.len() {
        assert!(read_teacher(&bytes[..n], HeadMode::Residual).is_err());
    }
    // Every single byte changed, with and without a fresh CRC.
    let features = vec![1.0f32; 20];
    for i in 0..bytes.len() {
        for flip in [0x01u8, 0x80, 0xFF] {
            let mut b = bytes.clone();
            b[i] ^= flip;
            let _ = aimi_ml_core::predict_residual(&b, HOST.as_bytes(), &features);
            if reseal(&mut b) {
                let _ = aimi_ml_core::predict_residual(&b, HOST.as_bytes(), &features);
            }
        }
    }
    // Random buffers.
    let mut rng = aimi_ml_core::rng::SplitMix64::new(1);
    for len in [0usize, 8, 48, 64, 200, 3216, 5000] {
        for _ in 0..50 {
            let mut b: Vec<u8> = (0..len).map(|_| rng.next_u64() as u8).collect();
            if len >= 8 {
                b[..8].copy_from_slice(&format::MAGIC);
            }
            let _ = read_teacher(&b, HeadMode::Residual);
        }
    }
}
