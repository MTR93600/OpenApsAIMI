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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_constant_column_gets_a_safe_scale() {
        // Spec 7 section 4.1: a masked STEPS block is a constant column (std 0). It must give
        // a finite scale, never a division by zero, NaN or infinity.
        let (mean, std) = guard_normalization(0.0, 0.0);
        assert_eq!((mean, std), (0.0, 1.0));
        let (mean, std) = guard_normalization(120.0, 0.0);
        assert_eq!((mean, std), (120.0, 1.0));
        assert_eq!(guard_normalization(5.0, 1e-7), (5.0, 1.0));
        assert_eq!(guard_normalization(5.0, MIN_STD), (5.0, 1.0));
        assert_eq!(guard_normalization(f32::NAN, f32::NAN), (0.0, 1.0));
        assert_eq!(guard_normalization(f32::INFINITY, f32::INFINITY), (0.0, 1.0));
        assert_eq!(guard_normalization(1.0, -2.0), (1.0, 1.0));
        // A normal column is kept as it is.
        assert_eq!(guard_normalization(3.5, 2.0), (3.5, 2.0));
        // The z-score of a constant column is then finite (0 at the mean).
        let (m, s) = guard_normalization(0.0, 0.0);
        let z = (0.0f32 - m) / s;
        assert!(z.is_finite() && z == 0.0);
    }
}
