// Plugin ML AIMI - MTRDIAB
//! The C ABI of the AIMI ML kernel (spec 2, section 2 (b), "Interface FFI").
//!
//! - The Kotlin shell calls; Rust never calls back. No callback. The only Rust thread is the
//!   training run started by [aimi_ml_train_start]; the shell polls it.
//! - Every export returns an `i32` code (see [code]); no exception and no panic crosses the
//!   border. Each export runs its body inside `catch_unwind`; a panic becomes
//!   [code::INTERNAL] and a short message (at most 256 bytes, never patient data) is kept
//!   in a thread-local buffer, read with [aimi_ml_last_error].
//! - All `unsafe` code of the kernel is in this file and, for Android, in `jni.rs` (cargo
//!   feature `jni`, the JNI glue that copies Java arrays to and from these exports).
//!
//! The C declarations are in `include/aimi_ml.h`.

use std::cell::RefCell;
use std::panic::{catch_unwind, AssertUnwindSafe};

use aimi_ml_core::error::KernelError;
use aimi_ml_core::format::{HOST_ID_LEN, MAX_FEATURES, MAX_TEACHER_FILE_LEN};
use aimi_ml_train::config::CONFIG_LEN;
use aimi_ml_train::runner::STATUS_LEN;
use aimi_ml_train::{Outcome, RunError, Runner, StartError};

#[cfg(feature = "jni")]
mod jni;

pub mod num;

/// ABI version. The shell refuses to go on if it differs from the one it expects.
/// Version 2 since lot L2b: the signatures changed (point 4 of SPEC_NOTES.md, and
/// `aimi_ml_predict_value`), and `aimi_ml_train_collect` sets both lengths to 0 when it copies
/// nothing (SPEC_NOTES.md, point 27).
pub const ABI_VERSION: u32 = aimi_ml_train::FFI_ABI_VERSION;

/// Return codes: 0 to 8 exactly as spec 2 lists them, then 9 added by spec 7 section 7.1
/// (SPEC_NOTES.md, point 25; accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained), point 27).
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
    /// Spec 7 section 7.1: the run trained a model, but a mandatory gate refused it (more
    /// steps raised the dose). No model is given back. Only `aimi_ml_train_collect` returns it.
    pub const MODEL_REFUSED: i32 = 9;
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

/// Version of the C ABI ([ABI_VERSION]).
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

type PredictFn = fn(&[u8], &[u8], &[f32]) -> Result<f32, KernelError>;

/// Shared body of the two inference exports.
///
/// # Safety
/// Same contract as [aimi_ml_predict_residual].
#[allow(clippy::too_many_arguments)] // the C arguments, passed through as they are
unsafe fn predict_with(
    predict: PredictFn,
    model_ptr: *const u8,
    model_len: usize,
    host_ptr: *const u8,
    host_len: usize,
    features_ptr: *const f32,
    features_len: usize,
    out: *mut f32,
) -> i32 {
    guarded(|| {
        if out.is_null() || !out.is_aligned() {
            set_error("output pointer is null or not aligned");
            return code::INVALID_ARGUMENT;
        }
        // SAFETY: checked non-null and aligned; the caller gives a writable f32.
        unsafe { out.write(f32::NAN) };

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

        match predict(model, host, features) {
            Ok(y) => {
                // SAFETY: checked above.
                unsafe { out.write(y) };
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

/// Inference of the SMB residual, for one tick (RESIDUAL head, OpenAPS SMB host).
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
/// A VALUE model (spec 7) is refused with `E_HEAD_MODE_MISMATCH`.
///
/// Returns OK, INVALID_ARGUMENT (bad pointer or length, artifact rejected, host or head mode
/// mismatch, bad feature), NUMERIC_FAILURE (non-finite output) or INTERNAL (panic). When the
/// artifact is rejected, [aimi_ml_last_error] gives the spec 3 code, for example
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
    // SAFETY: same contract, passed through.
    unsafe {
        predict_with(
            aimi_ml_core::predict_residual,
            model_ptr,
            model_len,
            host_ptr,
            host_len,
            features_ptr,
            features_len,
            out_residual,
        )
    }
}

/// Inference of the full SMB dose for one tick (VALUE head of spec 7, AIMI host), in insulin
/// units before any cap. The host uses it in place of the `modelUAM.tflite` output and caps
/// it (spec 7 section 2.1). Same arguments, checks and codes as [aimi_ml_predict_residual];
/// a RESIDUAL model is refused with `E_HEAD_MODE_MISMATCH`. **New in lot L8, not in the
/// spec 2 export list; accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained) (SPEC_NOTES.md, points 17 and 27).**
///
/// # Safety
/// Same as [aimi_ml_predict_residual].
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_predict_value(
    model_ptr: *const u8,
    model_len: usize,
    host_ptr: *const u8,
    host_len: usize,
    features_ptr: *const f32,
    features_len: usize,
    out_value: *mut f32,
) -> i32 {
    // SAFETY: same contract, passed through.
    unsafe {
        predict_with(aimi_ml_core::predict_value, model_ptr, model_len, host_ptr, host_len, features_ptr, features_len, out_value)
    }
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

/// Largest corpus buffer accepted by [aimi_ml_train_start]. 90 days of 1-minute ticks with
/// the 28 features of `aimi-uam-v1` is about 19.5 MB.
pub const MAX_CORPUS_LEN: usize = 64 * 1024 * 1024;

/// The single run slot of the process (spec 2: one run at a time).
static RUNNER: Runner = Runner::new();

/// The return code of a finished run, from its outcome (spec 2 section 4).
pub fn outcome_code(outcome: Outcome) -> i32 {
    match outcome {
        Outcome::CandidateProduced => code::OK,
        Outcome::InsufficientData => code::INSUFFICIENT_DATA,
        Outcome::UnreadableCorpus => code::INVALID_ARGUMENT,
        Outcome::NonConvergence | Outcome::NanTraining => code::NUMERIC_FAILURE,
        Outcome::BudgetAborted => code::BUDGET_EXCEEDED,
        Outcome::InternalError => code::INTERNAL,
        Outcome::MonotonicStepsViolation => code::MODEL_REFUSED,
    }
}

/// Reads the 16-byte run id.
///
/// # Safety
/// `run_id` must be null or point to 16 readable bytes.
unsafe fn read_run_id(run_id: *const u8) -> Option<[u8; 16]> {
    if run_id.is_null() {
        return None;
    }
    let mut id = [0u8; 16];
    // SAFETY: non-null; the caller gives 16 readable bytes.
    id.copy_from_slice(unsafe { std::slice::from_raw_parts(run_id, 16) });
    Some(id)
}

fn run_error(e: RunError) -> i32 {
    match e {
        RunError::UnknownRun => {
            set_error("unknown training run id");
            code::INVALID_ARGUMENT
        }
        RunError::NotFinished => {
            set_error("the training run is still running");
            code::BUSY
        }
    }
}

/// Starts a training run (spec 2, lot L8) on its own thread and returns at once.
///
/// - `corpus_ptr`/`corpus_len`: the corpus buffer (SPEC_NOTES.md, point 18). It is copied:
///   the caller may free it as soon as the call returns.
/// - `config_ptr`/`config_len`: the 128-byte configuration (SPEC_NOTES.md, point 19). Only
///   the spec 2 constants are accepted.
/// - `out_run_id`: receives the 16-byte run id.
///
/// Returns OK, BUSY (a run is still running), INVALID_ARGUMENT (bad pointer, length or
/// configuration) or INTERNAL. A corpus that cannot be read is not refused here: the run ends
/// with the outcome `CORPUS_ILLISIBLE` and a journal, as spec 2 section 4 asks.
///
/// # Safety
/// Each pointer must be null or valid for its length; `out_run_id` must have 16 writable bytes.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_start(
    corpus_ptr: *const u8,
    corpus_len: usize,
    config_ptr: *const u8,
    config_len: usize,
    out_run_id: *mut u8,
) -> i32 {
    guarded(|| {
        if out_run_id.is_null() {
            set_error("out_run_id is null");
            return code::INVALID_ARGUMENT;
        }
        if corpus_ptr.is_null() || corpus_len == 0 || corpus_len > MAX_CORPUS_LEN {
            set_error("corpus buffer is null, empty or too large");
            return code::INVALID_ARGUMENT;
        }
        if config_ptr.is_null() || config_len != CONFIG_LEN {
            set_error("configuration buffer is null or not 128 bytes");
            return code::INVALID_ARGUMENT;
        }
        // SAFETY: non-null, bounded lengths; validity is the caller's contract.
        let corpus = unsafe { std::slice::from_raw_parts(corpus_ptr, corpus_len) }.to_vec();
        let config = unsafe { std::slice::from_raw_parts(config_ptr, config_len) };
        match RUNNER.start(corpus, config) {
            Ok(id) => {
                // SAFETY: non-null; the caller gives 16 writable bytes.
                unsafe { std::slice::from_raw_parts_mut(out_run_id, 16) }.copy_from_slice(&id);
                code::OK
            }
            Err(StartError::Busy) => {
                set_error("a training run is already running");
                code::BUSY
            }
            Err(StartError::InvalidConfig(why)) => {
                set_error(why);
                code::INVALID_ARGUMENT
            }
            Err(StartError::Spawn) => {
                set_error("cannot start the training thread");
                code::INTERNAL
            }
        }
    })
}

/// Writes the 16-byte status record of a run (SPEC_NOTES.md, point 22): state, current
/// step, outcome code, epochs done, best epoch, maximum epochs.
///
/// Returns OK, or INVALID_ARGUMENT (null pointer, `out_status_len < 16`, unknown run).
///
/// # Safety
/// `run_id` must point to 16 readable bytes; `out_status_ptr` to `out_status_len` writable bytes.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_status(run_id: *const u8, out_status_ptr: *mut u8, out_status_len: usize) -> i32 {
    guarded(|| {
        // SAFETY: the caller's contract.
        let Some(id) = (unsafe { read_run_id(run_id) }) else {
            set_error("run_id is null");
            return code::INVALID_ARGUMENT;
        };
        if out_status_ptr.is_null() || out_status_len < STATUS_LEN {
            set_error("status buffer is null or shorter than 16 bytes");
            return code::INVALID_ARGUMENT;
        }
        match RUNNER.status(&id) {
            Ok(status) => {
                // SAFETY: non-null, at least 16 writable bytes.
                unsafe { std::slice::from_raw_parts_mut(out_status_ptr, STATUS_LEN) }.copy_from_slice(&status);
                code::OK
            }
            Err(e) => run_error(e),
        }
    })
}

/// What one collect call did. Shared by the C export and the JNI glue (`jni.rs`), so both follow
/// the same rule about what was written.
pub(crate) struct Collected {
    /// The return code of the call.
    pub(crate) rc: i32,
    /// The model size to give back to the caller.
    pub(crate) model_len: usize,
    /// The journal size to give back to the caller.
    pub(crate) journal_len: usize,
    /// True only when the run was taken and its journal (and model, if any) were copied.
    /// Read by the JNI glue; the C export does not need it (its lengths already say it).
    #[cfg_attr(not(feature = "jni"), allow(dead_code))]
    pub(crate) copied: bool,
}

impl Collected {
    /// Nothing was copied and no size is known: both lengths are given back as 0.
    fn nothing(rc: i32) -> Collected {
        Collected { rc, model_len: 0, journal_len: 0, copied: false }
    }
}

/// Copies `src` to the start of `out`. True when done (an empty `src` needs no buffer).
fn copy_to(src: &[u8], out: Option<&mut [u8]>) -> bool {
    if src.is_empty() {
        return true;
    }
    match out.and_then(|o| o.get_mut(..src.len())) {
        Some(dst) => {
            dst.copy_from_slice(src);
            true
        }
        None => false,
    }
}

/// The body of a collect call, on Rust slices. `model_out` and `journal_out` are the caller's
/// buffers (None for a null pointer); their length is the capacity. Must run inside `guarded`
/// (C) or `jni_guarded` (JNI).
pub(crate) fn collect_into(id: &[u8; 16], model_out: Option<&mut [u8]>, journal_out: Option<&mut [u8]>) -> Collected {
    let model_cap = model_out.as_ref().map_or(0, |b| b.len());
    let journal_cap = journal_out.as_ref().map_or(0, |b| b.len());
    let (model_size, journal_size) = match RUNNER.sizes(id) {
        Ok(s) => s,
        // Unknown run or still running: nothing is copied, no size is given.
        Err(e) => return Collected::nothing(run_error(e)),
    };
    if model_cap == 0 && journal_cap == 0 {
        return Collected { rc: code::OK, model_len: model_size, journal_len: journal_size, copied: false };
    }
    if model_cap < model_size || journal_cap < journal_size {
        set_error("a collect buffer is null or too small");
        return Collected { rc: code::INVALID_ARGUMENT, model_len: model_size, journal_len: journal_size, copied: false };
    }
    let result = match RUNNER.take(id) {
        Ok(r) => r,
        // The run went away between the two calls: nothing is copied, no size is given.
        Err(e) => return Collected::nothing(run_error(e)),
    };
    let model: &[u8] = result.model.as_deref().unwrap_or(&[]);
    let journal = result.journal.as_bytes();
    // The capacities were checked against the same finished result, so these never fail.
    if !copy_to(model, model_out) || !copy_to(journal, journal_out) {
        set_error("collect buffers changed during the call");
        return Collected::nothing(code::INTERNAL);
    }
    let rc = outcome_code(result.outcome);
    if rc != code::OK {
        set_error(&format!("training run ended: {}", result.outcome.name()));
    }
    Collected { rc, model_len: model.len(), journal_len: journal.len(), copied: true }
}

/// Collects the candidate model and the journal of a finished run, then frees the run.
///
/// `out_model_len` and `out_journal_len` are in/out: on input the capacity of each buffer.
///
/// - Size query: both capacities 0. The sizes are written, the run is kept, the result is OK.
/// - Copy: both capacities big enough. The model (if any) and the journal are copied, the run
///   is freed, the sizes copied are written, and the result is the code of the outcome: OK for
///   `CANDIDAT_PRODUIT`, INSUFFICIENT_DATA, INVALID_ARGUMENT (`CORPUS_ILLISIBLE`),
///   NUMERIC_FAILURE (`NON_CONVERGENCE`, `NAN_ENTRAINEMENT`), BUDGET_EXCEEDED (`AVORTE_BUDGET`),
///   INTERNAL, or MODEL_REFUSED (`MONOTONIC_STEPS_VIOLATION`, spec 7 section 7.1).
///   The journal is copied for every outcome; it is never empty (JSON).
/// - A capacity too small (not 0): INVALID_ARGUMENT, the sizes needed are written, the run is kept.
/// - Every other failure (null run id, unknown run id, still running = BUSY, the run went away):
///   nothing is copied and **both lengths are set to 0** (when the length pointers are valid).
///   So a caller never reads a journal that was not written: a journal length of 0 means "no copy".
///
/// # Safety
/// `run_id` must be null or point to 16 readable bytes; each length pointer must be null or
/// valid; each buffer must be null or valid for the capacity given.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_collect(
    run_id: *const u8,
    out_model_ptr: *mut u8,
    out_model_len: *mut usize,
    out_journal_ptr: *mut u8,
    out_journal_len: *mut usize,
) -> i32 {
    guarded(|| {
        if out_model_len.is_null() || out_journal_len.is_null() || !out_model_len.is_aligned() || !out_journal_len.is_aligned() {
            set_error("a length pointer is null or not aligned");
            return code::INVALID_ARGUMENT;
        }
        // SAFETY: checked non-null and aligned.
        let (model_cap, journal_cap) = unsafe { (out_model_len.read(), out_journal_len.read()) };
        // SAFETY: the caller's contract.
        let done = match unsafe { read_run_id(run_id) } {
            None => {
                set_error("run_id is null");
                Collected::nothing(code::INVALID_ARGUMENT)
            }
            Some(id) => {
                // SAFETY: a non-null buffer is valid for its capacity (the caller's contract).
                let model_out = (!out_model_ptr.is_null() && model_cap > 0)
                    .then(|| unsafe { std::slice::from_raw_parts_mut(out_model_ptr, model_cap) });
                let journal_out = (!out_journal_ptr.is_null() && journal_cap > 0)
                    .then(|| unsafe { std::slice::from_raw_parts_mut(out_journal_ptr, journal_cap) });
                // A null buffer with a capacity counts as capacity 0, so it is "too small" for
                // any content, never a size query (unless both capacities are 0).
                if (model_cap > 0 && model_out.is_none()) || (journal_cap > 0 && journal_out.is_none()) {
                    match RUNNER.sizes(&id) {
                        Ok((m, j)) => {
                            set_error("a collect buffer is null or too small");
                            Collected { rc: code::INVALID_ARGUMENT, model_len: m, journal_len: j, copied: false }
                        }
                        Err(e) => Collected::nothing(run_error(e)),
                    }
                } else {
                    collect_into(&id, model_out, journal_out)
                }
            }
        };
        // SAFETY: checked non-null and aligned.
        unsafe {
            out_model_len.write(done.model_len);
            out_journal_len.write(done.journal_len);
        }
        done.rc
    })
}

/// Asks a run to stop at its next epoch. The run then ends with the outcome `AVORTE_BUDGET`
/// (unless it had already finished) and must still be collected.
///
/// Returns OK, or INVALID_ARGUMENT (null pointer, unknown run).
///
/// # Safety
/// `run_id` must point to 16 readable bytes.
#[no_mangle]
pub unsafe extern "C" fn aimi_ml_train_cancel(run_id: *const u8) -> i32 {
    guarded(|| {
        // SAFETY: the caller's contract.
        let Some(id) = (unsafe { read_run_id(run_id) }) else {
            set_error("run_id is null");
            return code::INVALID_ARGUMENT;
        };
        match RUNNER.cancel(&id) {
            Ok(()) => code::OK,
            Err(e) => run_error(e),
        }
    })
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
