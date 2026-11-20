// Plugin ML AIMI - MTRDIAB
//! Tests of the C ABI, called the way the Kotlin shell will call it.

use std::ptr;

use aimi_kernel::{
    aimi_ml_abi_version, aimi_ml_last_error, aimi_ml_predict_residual, aimi_ml_simulate_int8, aimi_ml_train_cancel,
    aimi_ml_train_collect, aimi_ml_train_start, aimi_ml_train_status, code,
};
use aimi_ml_core::writer::sample_teacher_v1;

const HOST: &[u8] = b"OPENAPS_SMB";

fn last_error() -> String {
    let n = unsafe { aimi_ml_last_error(ptr::null_mut(), 0) };
    let mut buf = vec![0u8; n as usize];
    let m = unsafe { aimi_ml_last_error(buf.as_mut_ptr(), buf.len()) };
    assert_eq!(m, n);
    String::from_utf8(buf).unwrap()
}

fn predict(model: &[u8], host: &[u8], features: &[f32]) -> (i32, f32) {
    let mut out = 123.0f32;
    let rc = unsafe {
        aimi_ml_predict_residual(
            model.as_ptr(),
            model.len(),
            host.as_ptr(),
            host.len(),
            features.as_ptr(),
            features.len(),
            &mut out,
        )
    };
    (rc, out)
}

fn neutral_features() -> Vec<f32> {
    aimi_ml_core::schema::SMB_FEATURE_SCHEMA_V1.iter().map(|f| f.neutral).collect()
}

#[test]
fn abi_version_is_1() {
    assert_eq!(aimi_ml_abi_version(), 1);
}

#[test]
fn predict_ok_matches_the_core() {
    let model = sample_teacher_v1("OPENAPS_SMB", 5).encode();
    let features = neutral_features();
    let (rc, y) = predict(&model, HOST, &features);
    assert_eq!(rc, code::OK);
    let expected = aimi_ml_core::predict_residual(&model, HOST, &features).unwrap();
    assert_eq!(y.to_bits(), expected.to_bits());
    assert_eq!(last_error(), "");
}

#[test]
fn rejected_model_gives_invalid_argument_nan_and_the_spec_3_code() {
    let mut model = sample_teacher_v1("OPENAPS_SMB", 5).encode();
    model[200] ^= 1;
    let (rc, y) = predict(&model, HOST, &neutral_features());
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert!(y.is_nan());
    assert_eq!(last_error(), "model rejected: E_CRC_MISMATCH (0x0E)");
}

#[test]
fn host_mismatch() {
    let model = sample_teacher_v1("AIMI", 5).encode();
    let (rc, y) = predict(&model, HOST, &neutral_features());
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert!(y.is_nan());
    assert_eq!(last_error(), "model rejected: E_HOST_MISMATCH (0x1C)");
}

#[test]
fn bad_arguments() {
    let model = sample_teacher_v1("OPENAPS_SMB", 5).encode();
    let features = neutral_features();
    let mut out = 0f32;
    unsafe {
        // Null out pointer.
        let rc = aimi_ml_predict_residual(
            model.as_ptr(),
            model.len(),
            HOST.as_ptr(),
            HOST.len(),
            features.as_ptr(),
            features.len(),
            ptr::null_mut(),
        );
        assert_eq!(rc, code::INVALID_ARGUMENT);
        // Null model.
        let rc = aimi_ml_predict_residual(ptr::null(), 0, HOST.as_ptr(), HOST.len(), features.as_ptr(), 20, &mut out);
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert!(out.is_nan());
        // Null host.
        let rc = aimi_ml_predict_residual(model.as_ptr(), model.len(), ptr::null(), 0, features.as_ptr(), 20, &mut out);
        assert_eq!(rc, code::INVALID_ARGUMENT);
        // Null features.
        let rc = aimi_ml_predict_residual(model.as_ptr(), model.len(), HOST.as_ptr(), HOST.len(), ptr::null(), 20, &mut out);
        assert_eq!(rc, code::INVALID_ARGUMENT);
        // Misaligned features pointer.
        let raw = [0u8; 4 * 21];
        let misaligned = raw.as_ptr().wrapping_add(if (raw.as_ptr() as usize) % 4 == 0 { 1 } else { 0 }) as *const f32;
        let rc = aimi_ml_predict_residual(model.as_ptr(), model.len(), HOST.as_ptr(), HOST.len(), misaligned, 20, &mut out);
        assert_eq!(rc, code::INVALID_ARGUMENT);
        // Model larger than the teacher limit.
        let big = vec![0u8; 70_000];
        let rc = aimi_ml_predict_residual(big.as_ptr(), big.len(), HOST.as_ptr(), HOST.len(), features.as_ptr(), 20, &mut out);
        assert_eq!(rc, code::INVALID_ARGUMENT);
    }
    // Wrong feature count and NaN feature.
    let (rc, _) = predict(&model, HOST, &features[..19]);
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert_eq!(last_error(), "wrong feature count: expected 20, got 19");
    let mut nan = features.clone();
    nan[0] = f32::NAN;
    let (rc, _) = predict(&model, HOST, &nan);
    assert_eq!(rc, code::INVALID_ARGUMENT);
}

#[test]
fn non_finite_output_is_numeric_failure() {
    // Second hidden layer gives 1.0 on every unit; the output layer then sums
    // 3e38 + 8 * 3e38, which overflows f32 to infinity.
    let mut m = sample_teacher_v1("OPENAPS_SMB", 5);
    m.layers[1].weights = vec![0.0; 16 * 8];
    m.layers[1].bias = vec![1.0; 8];
    m.layers[2].weights = vec![3.0e38; 8];
    m.layers[2].bias = vec![3.0e38];
    let (rc, y) = predict(&m.encode(), HOST, &neutral_features());
    assert_eq!(rc, code::NUMERIC_FAILURE);
    assert!(y.is_nan());
    assert_eq!(last_error(), "model output is not finite");
}

#[test]
fn not_implemented_entry_points() {
    unsafe {
        let mut id = [0u8; 16];
        assert_eq!(aimi_ml_train_start(ptr::null(), 0, ptr::null(), 0, id.as_mut_ptr()), code::NOT_IMPLEMENTED);
        assert_eq!(aimi_ml_train_status(id.as_ptr(), ptr::null_mut(), 0), code::NOT_IMPLEMENTED);
        assert_eq!(
            aimi_ml_train_collect(id.as_ptr(), ptr::null_mut(), ptr::null_mut(), ptr::null_mut(), ptr::null_mut()),
            code::NOT_IMPLEMENTED
        );
        assert_eq!(aimi_ml_train_cancel(id.as_ptr()), code::NOT_IMPLEMENTED);
        assert_eq!(
            aimi_ml_simulate_int8(ptr::null(), 0, ptr::null(), 0, ptr::null(), 0, ptr::null_mut(), 0),
            code::NOT_IMPLEMENTED
        );
    }
    assert!(!last_error().is_empty());
}

#[test]
fn error_codes_are_the_ones_of_spec_2() {
    assert_eq!(
        [
            code::OK,
            code::INVALID_ARGUMENT,
            code::BUSY,
            code::INSUFFICIENT_DATA,
            code::IO_ERROR,
            code::NUMERIC_FAILURE,
            code::BUDGET_EXCEEDED,
            code::NOT_IMPLEMENTED,
            code::INTERNAL
        ],
        [0, 1, 2, 3, 4, 5, 6, 7, 8]
    );
}
