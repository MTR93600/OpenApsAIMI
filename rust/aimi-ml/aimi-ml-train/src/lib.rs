// Plugin ML AIMI - MTRDIAB
//! AIMI ML training pipeline (spec 2, section 1, steps 1 to 12).
//!
//! Lot L2 only creates this crate so that the workspace has its three crates and the
//! dependency rule core <- train <- ffi holds. The training itself is lot L8: until then,
//! every entry point says "not implemented" and nothing is trained.

#![forbid(unsafe_code)]

/// Result of a training entry point while lot L8 is not done.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TrainError {
    NotImplemented,
}

/// Starts a training run. Not implemented before lot L8.
pub fn start_run(_corpus: &[u8], _config: &[u8]) -> Result<[u8; 16], TrainError> {
    Err(TrainError::NotImplemented)
}

/// Version of the core crate this pipeline is built with (for the training journal).
pub const CORE_ENGINE_VERSION: u32 = aimi_ml_core::ENGINE_VERSION_PACKED;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn training_is_not_implemented_yet() {
        assert_eq!(start_run(&[], &[]), Err(TrainError::NotImplemented));
    }
}
