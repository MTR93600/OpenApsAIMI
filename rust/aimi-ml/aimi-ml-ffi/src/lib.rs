// Plugin ML AIMI - MTRDIAB
//! The C ABI of the AIMI ML kernel (spec 2, section 2 (b), "Interface FFI").
//!
//! - The Kotlin shell calls; Rust never calls back. No callback, no Rust thread.
//! - Every export returns an `i32` code (see [code]); no exception and no panic crosses the
//!   border. Each export runs its body inside `catch_unwind`; a panic becomes
//!   [code::INTERNAL] and a short message (at most 256 bytes, never patient data) is kept
//!   in a thread-local buffer, read with [aimi_ml_last_error].
//! - All `unsafe` code of the kernel is in this file.
//!
//! The C declarations are in `include/aimi_ml.h`.

use std::cell::RefCell;
use std::panic::{catch_unwind, AssertUnwindSafe};

use aimi_ml_core::error::KernelError;
use aimi_ml_core::format::{HOST_ID_LEN, MAX_FEATURES, MAX_TEACHER_FILE_LEN};

/// ABI version. The shell refuses to go on if it differs from the one it expects.
pub const ABI_VERSION: u32 = 1;

/// Return codes, exactly as spec 2 lists them.
pub mod code {
    pub const OK: i32 = 0;
    pub const INVALID_ARGUMENT: i32 = 1;
    pub const BUSY: i32 = 2;
    pub const INSUFFICIENT_DATA: i32 = 3;
    pub const IO_ERROR: i32 = 4;
    pub const NUMERIC_FAILURE: i32 = 5;
    pub const BUDGET_EXCEEDED: i32 = 6;
    pub const NOT_IMPLEMENTED: i32 = 7;
    pub const INTERNAL: i32 = 8;
}

/// Longest error message kept, in bytes of UTF-8.
pub const MAX_ERROR_LEN: usize = 256;

thread_local! {
    static LAST_ERROR: RefCell<String> = const { RefCell::new(String::new()) };
}

fn set_error(message: &str) {
    let mut end = message.len().min(MAX_ERROR_LEN);
    while end > 0 && !message.is_char_boundary(end) {
        end -= 1;
    }
    let text = message.get(..end).unwrap_or("");
    // try_with: never panic, even while the thread is being torn down.
    let _ = LAST_ERROR.try_with(|e| {
        if let Ok(mut e) = e.try_borrow_mut() {
            e.clear();
            e.push_str(text);
        }
    });
}

fn clear_error() {
    let _ = LAST_ERROR.try_with(|e| {
        if let Ok(mut e) = e.try_borrow_mut() {
            e.clear();
        }
    });
}

/// Runs `body` so that a panic never leaves this function.
fn guarded(body: impl FnOnce() -> i32) -> i32 {
    clear_error();
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(rc) => rc,
        Err(_) => {
            set_error("internal error");
            code::INTERNAL
        }
    }
}

/// Version of the C ABI (1 in V1).
#[no_mangle]
pub extern "C" fn aimi_ml_abi_version() -> u32 {
    catch_unwind(|| ABI_VERSION).unwrap_or(0)
}

/// Copies the message of the last failed call made on this thread into `buf`.
///
/// Returns the full length of the message in bytes (0 when the last call did not fail).
/// At most `len` bytes are copied; there is no terminating zero. Call it with `len = 0`
/// to learn the length first. The message is UTF-8 and never longer than 256 bytes.
///
/// # Safety
/// `buf` must be null or point to `len` writable bytes.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_last_error(buf: *mut u8, len: usize) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        LAST_ERROR
            .try_with(|e| {
                let Ok(e) = e.try_borrow() else { return 0 };
                let msg = e.as_bytes();
                if !buf.is_null() && len > 0 {
                    let n = msg.len().min(len);
                    // SAFETY: the caller gives `len` writable bytes at `buf`; n <= len.
                    let out = unsafe { std::slice::from_raw_parts_mut(buf, n) };
                    if let Some(src) = msg.get(..n) {
                        out.copy_from_slice(src);
                    }
                }
                i32::try_from(msg.len()).unwrap_or(i32::MAX)
            })
            .unwrap_or(0)
    }))
    .unwrap_or(0)
}

/// Inference of the SMB residual, for one tick.
///
/// - `model_ptr`/`model_len`: the bytes of a teacher artifact (spec 3). The whole artifact
///   is validated at each call (spec 3 (c)); the kernel keeps nothing between calls.
/// - `host_ptr`/`host_len`: the ASCII host id of the caller (`"OPENAPS_SMB"`, `"AIMI"`).
///   The artifact must carry the same host id (spec 6 section 5.3, `E_HOST_MISMATCH`).
/// - `features_ptr`/`features_len`: the raw feature values, `features_len` f32 in the order
///   of the model's schema; they must all be finite and their number must be the model's
///   feature count.
/// - `out_residual`: receives the residual in insulin units, before any cap. On any failure
///   it receives NaN, so a caller that forgets to check the return code still cannot use it.
///
/// Returns OK, INVALID_ARGUMENT (bad pointer or length, artifact rejected, host mismatch,
/// bad feature), NUMERIC_FAILURE (non-finite output) or INTERNAL (panic). When the artifact
/// is rejected, [aimi_ml_last_error] gives the spec 3 code, for example
/// `model rejected: E_CRC_MISMATCH (0x0E)`.
///
/// No heap allocation, no I/O.
///
/// # Safety
/// Each pointer must be null or valid for its length; `features_ptr` and `out_residual`
/// must be aligned for f32. The memory must not change during the call.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_predict_residual(
    model_ptr: *const u8,
    model_len: usize,
    host_ptr: *const u8,
    host_len: usize,
    features_ptr: *const f32,
    features_len: usize,
    out_residual: *mut f32,
) -> i32 {
    guarded(|| {
        if out_residual.is_null() || !out_residual.is_aligned() {
            set_error("out_residual is null or not aligned");
            return code::INVALID_ARGUMENT;
        }
        // SAFETY: checked non-null and aligned; the caller gives a writable f32.
        unsafe { out_residual.write(f32::NAN) };

        if model_ptr.is_null() || model_len == 0 || model_len > MAX_TEACHER_FILE_LEN {
            set_error("model buffer is null, empty or too large");
            return code::INVALID_ARGUMENT;
        }
        if host_ptr.is_null() || host_len == 0 || host_len > HOST_ID_LEN {
            set_error("host id is null, empty or too long");
            return code::INVALID_ARGUMENT;
        }
        if features_ptr.is_null() || !features_ptr.is_aligned() || features_len == 0 || features_len > MAX_FEATURES {
            set_error("features buffer is null, not aligned, empty or too long");
            return code::INVALID_ARGUMENT;
        }
        // SAFETY: non-null, lengths bounded above, validity for the length is the caller's
        // contract; f32 alignment checked.
        let model = unsafe { std::slice::from_raw_parts(model_ptr, model_len) };
        let host = unsafe { std::slice::from_raw_parts(host_ptr, host_len) };
        let features = unsafe { std::slice::from_raw_parts(features_ptr, features_len) };

        match aimi_ml_core::predict_residual(model, host, features) {
            Ok(y) => {
                // SAFETY: checked above.
                unsafe { out_residual.write(y) };
                code::OK
            }
            Err(e) => {
                set_error(&e.to_string());
                match e {
                    KernelError::OutputNonFinite => code::NUMERIC_FAILURE,
                    KernelError::Format(_) | KernelError::InputLength { .. } | KernelError::InputNonFinite { .. } => {
                        code::INVALID_ARGUMENT
                    }
                }
            }
        }
    })
}

/// int8 student simulator (spec 2 section 5). Signed in V1 so that the ABI never has to be
/// reopened; it always returns NOT_IMPLEMENTED in V1 (lot L9).
///
/// # Safety
/// Nothing is read or written.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_simulate_int8(
    _teacher_ptr: *const u8,
    _teacher_len: usize,
    _student_ptr: *const u8,
    _student_len: usize,
    _ticks_ptr: *const u8,
    _ticks_len: usize,
    _out_metrics_ptr: *mut u8,
    _out_metrics_len: usize,
) -> i32 {
    guarded(|| {
        set_error("int8 simulator is not implemented in V1");
        code::NOT_IMPLEMENTED
    })
}

fn training_not_implemented() -> i32 {
    set_error("training is not implemented yet (lot L8)");
    code::NOT_IMPLEMENTED
}

/// Starts a training run (spec 2). NOT_IMPLEMENTED until lot L8.
///
/// # Safety
/// Nothing is read or written.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_start(
    _corpus_ptr: *const u8,
    _corpus_len: usize,
    _config_ptr: *const u8,
    _config_len: usize,
    _out_run_id: *mut u8,
) -> i32 {
    guarded(|| match aimi_ml_train::start_run(&[], &[]) {
        Ok(_) | Err(aimi_ml_train::TrainError::NotImplemented) => training_not_implemented(),
    })
}

/// Status of a training run. NOT_IMPLEMENTED until lot L8.
///
/// # Safety
/// Nothing is read or written.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_status(_run_id: *const u8, _out_status_ptr: *mut u8, _out_status_len: usize) -> i32 {
    guarded(training_not_implemented)
}

/// Collects the candidate model and the journal of a finished run. NOT_IMPLEMENTED until
/// lot L8. The lengths are in/out: called with zero lengths, it will give the sizes.
///
/// # Safety
/// Nothing is read or written.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_collect(
    _run_id: *const u8,
    _out_model_ptr: *mut u8,
    _out_model_len: *mut usize,
    _out_journal_ptr: *mut u8,
    _out_journal_len: *mut usize,
) -> i32 {
    guarded(training_not_implemented)
}

/// Asks a training run to stop. NOT_IMPLEMENTED until lot L8.
///
/// # Safety
/// Nothing is read or written.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_cancel(_run_id: *const u8) -> i32 {
    guarded(training_not_implemented)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_panic_becomes_internal_and_a_message() {
        let rc = guarded(|| panic!("boom with private data"));
        assert_eq!(rc, code::INTERNAL);
        let mut buf = [0u8; 64];
        let n = unsafe { aimi_ml_last_error(buf.as_mut_ptr(), buf.len()) };
        assert_eq!(&buf[..n as usize], b"internal error");
    }

    #[test]
    fn long_messages_are_cut_at_256_bytes_on_a_char_boundary() {
        let long = "é".repeat(300); // 600 bytes
        set_error(&long);
        let n = unsafe { aimi_ml_last_error(std::ptr::null_mut(), 0) };
        assert_eq!(n, 256);
    }
}
