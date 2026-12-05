// Plugin ML AIMI - MTRDIAB
//! Lot L8 through the C ABI: training start, status, collect, cancel, and the value
//! inference export. SYNTHETIC corpora only (no value comes from a person).
//!
//! The process has one run slot, so these tests take a lock and run one after the other.
//! Tests that check a running run hold it before step 1 (`test_hooks`), so the run cannot end
//! before the test has looked at it.

use std::ptr;
use std::sync::atomic::Ordering;
use std::sync::{Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

use aimi_kernel::{
    aimi_ml_last_error, aimi_ml_predict_residual, aimi_ml_predict_value, aimi_ml_train_cancel, aimi_ml_train_collect,
    aimi_ml_train_start, aimi_ml_train_status, code,
};
use aimi_ml_core::format::HeadMode;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_train::corpus;
use aimi_ml_train::runner::state;
use aimi_ml_train::runner::test_hooks::HOLD_NEW_RUNS;
use aimi_ml_train::synthetic::{self, TEST_MASTER_SEED};

static ONE_RUN_AT_A_TIME: Mutex<()> = Mutex::new(());

fn serial() -> MutexGuard<'static, ()> {
    ONE_RUN_AT_A_TIME.lock().unwrap_or_else(PoisonError::into_inner)
}

/// While it lives, new runs wait before step 1 until they are cancelled.
struct Hold;

impl Hold {
    fn new() -> Hold {
        HOLD_NEW_RUNS.store(true, Ordering::SeqCst);
        Hold
    }
}

impl Drop for Hold {
    fn drop(&mut self) {
        HOLD_NEW_RUNS.store(false, Ordering::SeqCst);
    }
}

fn last_error() -> String {
    let n = unsafe { aimi_ml_last_error(ptr::null_mut(), 0) };
    let mut buf = vec![0u8; n as usize];
    unsafe { aimi_ml_last_error(buf.as_mut_ptr(), buf.len()) };
    String::from_utf8(buf).unwrap()
}

fn value_inputs() -> (Vec<u8>, Vec<u8>) {
    let c = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, 15 * 288, 21, "AIMI");
    (corpus::encode(&c), synthetic::config(HeadMode::Value, TEST_MASTER_SEED).encode())
}

fn start(corpus: &[u8], config: &[u8]) -> (i32, [u8; 16]) {
    let mut id = [0u8; 16];
    let rc = unsafe { aimi_ml_train_start(corpus.as_ptr(), corpus.len(), config.as_ptr(), config.len(), id.as_mut_ptr()) };
    (rc, id)
}

fn status(id: &[u8; 16]) -> (i32, [u8; 16]) {
    let mut s = [0u8; 16];
    let rc = unsafe { aimi_ml_train_status(id.as_ptr(), s.as_mut_ptr(), s.len()) };
    (rc, s)
}

fn wait_finished(id: &[u8; 16]) -> [u8; 16] {
    let t = Instant::now();
    loop {
        let (rc, s) = status(id);
        assert_eq!(rc, code::OK);
        if s[0] == state::FINISHED {
            return s;
        }
        assert!(t.elapsed() < Duration::from_secs(120), "run did not finish");
        std::thread::sleep(Duration::from_millis(5));
    }
}

/// Size query, then copy. Returns (rc, model, journal).
fn collect(id: &[u8; 16]) -> (i32, Vec<u8>, String) {
    let (mut model_len, mut journal_len) = (0usize, 0usize);
    let rc = unsafe { aimi_ml_train_collect(id.as_ptr(), ptr::null_mut(), &mut model_len, ptr::null_mut(), &mut journal_len) };
    assert_eq!(rc, code::OK, "size query");
    assert!(journal_len > 0);
    let mut model = vec![0u8; model_len];
    let mut journal = vec![0u8; journal_len];
    let rc = unsafe {
        aimi_ml_train_collect(id.as_ptr(), model.as_mut_ptr(), &mut model_len, journal.as_mut_ptr(), &mut journal_len)
    };
    (rc, model, String::from_utf8(journal).unwrap())
}

#[test]
fn value_model_trained_through_the_abi_is_used_by_predict_value_only() {
    let _guard = serial();
    let (corpus, config) = value_inputs();
    let (rc, id) = start(&corpus, &config);
    assert_eq!(rc, code::OK);
    let s = wait_finished(&id);
    assert_eq!(s[2], aimi_ml_train::Outcome::CandidateProduced.code());
    let (rc, model, journal) = collect(&id);
    assert_eq!(rc, code::OK, "journal: {journal}");
    assert!(journal.contains("\"outcome\":\"CANDIDAT_PRODUIT\""));
    // The model reads back as an AIMI value model.
    let teacher = aimi_ml_core::read_teacher(&model, HeadMode::Value).unwrap();
    assert_eq!(teacher.head_mode(), HeadMode::Value);

    let features: Vec<f32> = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, 1, 5, "AIMI").rows[0].features.clone();
    let mut out = 0f32;
    let rc = unsafe {
        aimi_ml_predict_value(model.as_ptr(), model.len(), b"AIMI".as_ptr(), 4, features.as_ptr(), features.len(), &mut out)
    };
    assert_eq!(rc, code::OK);
    assert!(out.is_finite());
    let rc = unsafe {
        aimi_ml_predict_residual(model.as_ptr(), model.len(), b"AIMI".as_ptr(), 4, features.as_ptr(), features.len(), &mut out)
    };
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert!(out.is_nan());
    assert_eq!(last_error(), "model rejected: E_HEAD_MODE_MISMATCH (0x1D)");

    // The run is freed after collect.
    assert_eq!(status(&id).0, code::INVALID_ARGUMENT);
}

#[test]
fn second_start_is_busy_and_cancel_ends_in_budget_exceeded() {
    let _guard = serial();
    let _hold = Hold::new();
    let (corpus, config) = value_inputs();
    let (rc, id) = start(&corpus, &config);
    assert_eq!(rc, code::OK);
    let (rc, s) = status(&id);
    assert_eq!(rc, code::OK);
    assert_eq!(s[0], state::RUNNING);
    let (rc2, _) = start(&corpus, &config);
    assert_eq!(rc2, code::BUSY);
    assert_eq!(last_error(), "a training run is already running");
    // Collect while running: BUSY, nothing freed.
    let (mut m, mut j) = (0usize, 0usize);
    let rc = unsafe { aimi_ml_train_collect(id.as_ptr(), ptr::null_mut(), &mut m, ptr::null_mut(), &mut j) };
    assert_eq!(rc, code::BUSY);
    // A copy request while running: BUSY, nothing copied, both lengths 0.
    let (mut model, mut journal) = ([0xEEu8; 8], [0xEEu8; 8]);
    let (mut m, mut j) = (model.len(), journal.len());
    let rc = unsafe { aimi_ml_train_collect(id.as_ptr(), model.as_mut_ptr(), &mut m, journal.as_mut_ptr(), &mut j) };
    assert_eq!(rc, code::BUSY);
    assert_eq!((m, j), (0, 0));
    assert_eq!((model, journal), ([0xEEu8; 8], [0xEEu8; 8]));
    let (rc, s) = status(&id);
    assert_eq!(rc, code::OK, "the run is still there");
    assert_eq!(s[0], state::RUNNING);
    assert_eq!(unsafe { aimi_ml_train_cancel(id.as_ptr()) }, code::OK);
    let s = wait_finished(&id);
    assert_eq!(s[2], aimi_ml_train::Outcome::BudgetAborted.code());
    let (rc, model, journal) = collect(&id);
    assert_eq!(rc, code::BUDGET_EXCEEDED);
    assert!(model.is_empty());
    assert!(journal.contains("\"outcome\":\"AVORTE_BUDGET\""));
    assert_eq!(last_error(), "training run ended: AVORTE_BUDGET");
}

#[test]
fn insufficient_data_and_unreadable_corpus_still_give_a_journal() {
    let _guard = serial();
    let c = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, 500, 1, "AIMI");
    let config = synthetic::config(HeadMode::Value, TEST_MASTER_SEED).encode();
    let (rc, id) = start(&corpus::encode(&c), &config);
    assert_eq!(rc, code::OK);
    wait_finished(&id);
    let (rc, model, journal) = collect(&id);
    assert_eq!(rc, code::INSUFFICIENT_DATA);
    assert!(model.is_empty());
    assert!(journal.contains("\"outcome\":\"DONNEES_INSUFFISANTES\""));

    let (rc, id) = start(b"garbage", &config);
    assert_eq!(rc, code::OK);
    wait_finished(&id);
    let (rc, _, journal) = collect(&id);
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert!(journal.contains("\"outcome\":\"CORPUS_ILLISIBLE\""));
}

#[test]
fn bad_arguments_are_refused() {
    let _guard = serial();
    let (corpus, config) = value_inputs();
    let mut id = [0u8; 16];
    unsafe {
        assert_eq!(aimi_ml_train_start(ptr::null(), 0, config.as_ptr(), config.len(), id.as_mut_ptr()), code::INVALID_ARGUMENT);
        assert_eq!(aimi_ml_train_start(corpus.as_ptr(), corpus.len(), config.as_ptr(), 127, id.as_mut_ptr()), code::INVALID_ARGUMENT);
        assert_eq!(aimi_ml_train_start(corpus.as_ptr(), corpus.len(), config.as_ptr(), config.len(), ptr::null_mut()), code::INVALID_ARGUMENT);
    }
    // A configuration with a constant that is not the spec value.
    let mut bad = synthetic::config(HeadMode::Value, TEST_MASTER_SEED);
    bad.constants.heldout_days = 1;
    let (rc, _) = start(&corpus, &bad.encode());
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert_eq!(last_error(), "a constant is not the spec 2 value");

    // Unknown run id.
    let unknown = [9u8; 16];
    assert_eq!(status(&unknown).0, code::INVALID_ARGUMENT);
    assert_eq!(unsafe { aimi_ml_train_cancel(unknown.as_ptr()) }, code::INVALID_ARGUMENT);
    assert_eq!(unsafe { aimi_ml_train_cancel(ptr::null()) }, code::INVALID_ARGUMENT);
    let mut short = [0u8; 8];
    assert_eq!(unsafe { aimi_ml_train_status(unknown.as_ptr(), short.as_mut_ptr(), short.len()) }, code::INVALID_ARGUMENT);

    // Collect with a buffer too small keeps the run. The run is held, so the cancel always
    // comes before its end.
    let hold = Hold::new();
    let (rc, id) = start(&corpus, &config);
    assert_eq!(rc, code::OK);
    assert_eq!(status(&id).1[0], state::RUNNING);
    assert_eq!(unsafe { aimi_ml_train_cancel(id.as_ptr()) }, code::OK);
    let s = wait_finished(&id);
    drop(hold);
    assert_eq!(s[2], aimi_ml_train::Outcome::BudgetAborted.code());
    let mut journal = [0u8; 4];
    let (mut m, mut j) = (0usize, journal.len());
    let rc = unsafe { aimi_ml_train_collect(id.as_ptr(), ptr::null_mut(), &mut m, journal.as_mut_ptr(), &mut j) };
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert!(j > 4);
    let (rc, _, _) = collect(&id);
    assert_eq!(rc, code::BUDGET_EXCEEDED);
    assert_eq!(unsafe { aimi_ml_train_collect(id.as_ptr(), ptr::null_mut(), &mut m, ptr::null_mut(), &mut j) }, code::INVALID_ARGUMENT);
    assert_eq!((m, j), (0, 0), "a collected run is unknown: no size is given");
}

#[test]
fn a_collect_that_copies_nothing_sets_both_lengths_to_0() {
    // Unknown run id with real buffers: nothing is copied, and the caller cannot mistake the
    // capacities it passed for the sizes of a journal.
    let unknown = [0x5Au8; 16];
    let (mut model, mut journal) = ([0xEEu8; 8], [0xEEu8; 16]);
    let (mut m, mut j) = (model.len(), journal.len());
    let rc = unsafe { aimi_ml_train_collect(unknown.as_ptr(), model.as_mut_ptr(), &mut m, journal.as_mut_ptr(), &mut j) };
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert_eq!((m, j), (0, 0));
    assert_eq!(model, [0xEEu8; 8]);
    assert_eq!(journal, [0xEEu8; 16]);
    assert_eq!(last_error(), "unknown training run id");
    // Null run id: the same.
    let (mut m, mut j) = (model.len(), journal.len());
    let rc = unsafe { aimi_ml_train_collect(ptr::null(), model.as_mut_ptr(), &mut m, journal.as_mut_ptr(), &mut j) };
    assert_eq!(rc, code::INVALID_ARGUMENT);
    assert_eq!((m, j), (0, 0));
    assert_eq!(last_error(), "run_id is null");
}

#[test]
fn a_model_refused_by_the_monotonic_steps_gate_gives_model_refused_and_no_model() {
    // Spec 7 section 7.1. Labels that rise strongly with steps60m on rows with a step source
    // (up to 20 U): the trained model rises with steps, the gate refuses it.
    let _guard = serial();
    let mut c = synthetic::corpus(KnownSchema::AimiUamV1, HeadMode::Value, 15 * 288, 49, "AIMI");
    for r in &mut c.rows {
        let lift = if r.features[26] >= 0.5 { 0.004 * f64::from(r.features[24]) } else { 0.0 };
        r.label = (synthetic::value_label(&r.features) + lift) as f32;
    }
    let config = synthetic::config(HeadMode::Value, TEST_MASTER_SEED).encode();
    let (rc, id) = start(&corpus::encode(&c), &config);
    assert_eq!(rc, code::OK);
    let s = wait_finished(&id);
    assert_eq!(s[2], aimi_ml_train::Outcome::MonotonicStepsViolation.code());
    assert_eq!(s[2], 8);
    let (rc, model, journal) = collect(&id);
    assert_eq!(rc, code::MODEL_REFUSED);
    assert_eq!(code::MODEL_REFUSED, 9);
    assert!(model.is_empty(), "no model file for a refused run");
    assert!(journal.contains("\"outcome\":\"MONOTONIC_STEPS_VIOLATION\""));
    assert!(journal.contains("\"monotonic_steps_gate\":\"FAILED\""));
    assert_eq!(last_error(), "training run ended: MONOTONIC_STEPS_VIOLATION");
}
