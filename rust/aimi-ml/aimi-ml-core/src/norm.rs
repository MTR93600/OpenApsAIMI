// Plugin ML AIMI - MTRDIAB
//! z-score normalisation constants, producer side (spec 2 step 9, spec 3 B.4).

use crate::format::MIN_STD;

/// The guard that the producer applies before writing an artifact: a `std` that is not
/// finite or `<= 1e-6` becomes 1.0, a `mean` that is not finite becomes 0.0. A constant
/// column is then left as it is instead of being blown up.
///
/// The reader never applies this guard: it rejects such values (`E_NORM_INVALID`).
pub fn guard_normalization(mean: f32, std: f32) -> (f32, f32) {
    let mean = if mean.is_finite() { mean } else { 0.0 };
    let std = if std.is_finite() && std > MIN_STD { std } else { 1.0 };
    (mean, std)
}
