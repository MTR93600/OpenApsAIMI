// Plugin ML AIMI - MTRDIAB
//! One training run at a time, on its own thread (spec 2 section 2, "Interface FFI", and
//! section 3, "Concurrence").
//!
//! - `start` returns at once; the run lives on one thread of this crate.
//! - A second `start` while a run is still running is refused (`Busy`). A run that has
//!   finished but was never collected is dropped by the next `start` (SPEC_NOTES.md, point 22).
//! - `cancel` sets a flag that the pipeline reads at each epoch.
//! - A panic in the run becomes an `ERREUR_INTERNE` outcome; it never leaves the thread.
//!
//! The shell polls; nothing here ever calls the shell.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread::JoinHandle;

use crate::config::{self, RunConfig};
use crate::journal::Journal;
use crate::pipeline::{self, Outcome, RunControl, RunResult};
use crate::sha256::{hex, sha256};

/// Size of the status record.
pub const STATUS_LEN: usize = 16;

/// `state` byte of the status record.
pub mod state {
    pub const RUNNING: u8 = 1;
    pub const FINISHED: u8 = 2;
}

/// Tests only (cargo feature `test-hooks`, never in a shipped library): hold new runs before
/// step 1, so that a test sees a run that is surely still running.
#[cfg(feature = "test-hooks")]
pub mod test_hooks {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::Duration;

    use crate::pipeline::RunControl;

    /// While this is true, a new run waits before step 1, until it is cancelled or this is
    /// false again. A cancelled run then goes on and stops at its first epoch.
    pub static HOLD_NEW_RUNS: AtomicBool = AtomicBool::new(false);

    pub(crate) fn wait_while_held(control: &RunControl) {
        while HOLD_NEW_RUNS.load(Ordering::SeqCst) && !control.cancel.load(Ordering::SeqCst) {
            std::thread::sleep(Duration::from_millis(1));
        }
    }
}

/// Why `start` refused.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StartError {
    /// A run is still running.
    Busy,
    /// The configuration buffer is refused (spec 2: only the spec values are accepted).
    InvalidConfig(&'static str),
    /// The thread could not be started.
    Spawn,
}

/// Why `take`, `sizes`, `status` or `cancel` failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RunError {
    /// No run with this id (never started, already collected, or replaced).
    UnknownRun,
    /// The run is still running.
    NotFinished,
}

struct Slot {
    run_id: [u8; 16],
    control: Arc<RunControl>,
    result: Arc<Mutex<Option<RunResult>>>,
    handle: Option<JoinHandle<()>>,
}

impl Slot {
    fn finished(&self) -> bool {
        lock(&self.result).is_some()
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The holder of the single run slot.
pub struct Runner {
    slot: Mutex<Option<Slot>>,
}

impl Default for Runner {
    fn default() -> Self {
        Self::new()
    }
}

/// The result of a run that panicked: no model, a short journal.
fn internal_error_result(run_id: [u8; 16]) -> RunResult {
    let mut j = Journal::default();
    j.set("run_id", hex(&run_id));
    j.set("outcome", Outcome::InternalError.name());
    j.set("outcome_detail", "panic in the training run");
    RunResult { run_id, outcome: Outcome::InternalError, model: None, journal: j.to_json() }
}

impl Runner {
    pub const fn new() -> Runner {
        Runner { slot: Mutex::new(None) }
    }

    /// Starts a run on a new thread and returns its id at once.
    pub fn start(&self, corpus: Vec<u8>, config_bytes: &[u8]) -> Result<[u8; 16], StartError> {
        let cfg: RunConfig = config::parse(config_bytes).map_err(StartError::InvalidConfig)?;
        let mut slot = lock(&self.slot);
        if let Some(old) = slot.as_mut() {
            if !old.finished() {
                return Err(StartError::Busy);
            }
            // Finished and never collected: drop it. The thread has ended, the join is quick.
            if let Some(h) = old.handle.take() {
                let _ = h.join();
            }
        }
        let run_id = pipeline::run_id(&sha256(&corpus), &cfg);
        let control = Arc::new(RunControl::default());
        let result = Arc::new(Mutex::new(None));
        let (thread_control, thread_result) = (Arc::clone(&control), Arc::clone(&result));
        let handle = std::thread::Builder::new()
            .name("aimi-ml-train".to_string())
            .spawn(move || {
                #[cfg(feature = "test-hooks")]
                test_hooks::wait_while_held(&thread_control);
                let r = catch_unwind(AssertUnwindSafe(|| pipeline::run(&corpus, &cfg, &thread_control)))
                    .unwrap_or_else(|_| internal_error_result(run_id));
                *lock(&thread_result) = Some(r);
            })
            .map_err(|_| StartError::Spawn)?;
        *slot = Some(Slot { run_id, control, result, handle: Some(handle) });
        Ok(run_id)
    }

    fn with_slot<T>(&self, run_id: &[u8; 16], f: impl FnOnce(&mut Slot) -> Result<T, RunError>) -> Result<T, RunError> {
        let mut slot = lock(&self.slot);
        match slot.as_mut() {
            Some(s) if &s.run_id == run_id => f(s),
            _ => Err(RunError::UnknownRun),
        }
    }

    /// The status record (layout in SPEC_NOTES.md, point 22).
    pub fn status(&self, run_id: &[u8; 16]) -> Result<[u8; STATUS_LEN], RunError> {
        self.with_slot(run_id, |s| {
            let mut out = [0u8; STATUS_LEN];
            let outcome = lock(&s.result).as_ref().map(|r| r.outcome);
            out[0] = if outcome.is_some() { state::FINISHED } else { state::RUNNING };
            out[1] = s.control.step.load(Ordering::Relaxed);
            out[2] = outcome.map_or(0, Outcome::code);
            out[4..8].copy_from_slice(&s.control.epochs_done.load(Ordering::Relaxed).to_le_bytes());
            out[8..12].copy_from_slice(&s.control.epochs_best.load(Ordering::Relaxed).to_le_bytes());
            out[12..16].copy_from_slice(&crate::net::hp::MAX_EPOCHS.to_le_bytes());
            Ok(out)
        })
    }

    /// Asks the run to stop at its next epoch. A finished run is not changed.
    pub fn cancel(&self, run_id: &[u8; 16]) -> Result<(), RunError> {
        self.with_slot(run_id, |s| {
            s.control.cancel.store(true, Ordering::Relaxed);
            Ok(())
        })
    }

    /// Sizes of the model (0 when there is none) and of the journal of a finished run.
    pub fn sizes(&self, run_id: &[u8; 16]) -> Result<(usize, usize), RunError> {
        self.with_slot(run_id, |s| {
            let guard = lock(&s.result);
            let r = guard.as_ref().ok_or(RunError::NotFinished)?;
            Ok((r.model.as_ref().map_or(0, Vec::len), r.journal.len()))
        })
    }

    /// Takes the result of a finished run and frees the slot.
    pub fn take(&self, run_id: &[u8; 16]) -> Result<RunResult, RunError> {
        let mut slot = lock(&self.slot);
        let s = match slot.as_mut() {
            Some(s) if &s.run_id == run_id => s,
            _ => return Err(RunError::UnknownRun),
        };
        let result = lock(&s.result).take().ok_or(RunError::NotFinished)?;
        if let Some(h) = s.handle.take() {
            let _ = h.join();
        }
        *slot = None;
        Ok(result)
    }
}
