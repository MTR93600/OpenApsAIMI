// Plugin ML AIMI - MTRDIAB
//! The run configuration buffer given by the Kotlin shell to `aimi_ml_train_start`
//! (spec 2, "Formats d'échange"). Layout in SPEC_NOTES.md, point 19.
//!
//! The constants of steps 2, 3, 5, 6 and 8 travel in the buffer as named fields, and the
//! values of spec 2 are the only accepted ones in V1: any other value makes the buffer
//! invalid (`INVALID_ARGUMENT`), nothing is ever trained with another constant.

pub const CONFIG_VERSION: u16 = 1;
pub const CONFIG_LEN: usize = 128;
pub const PARENT_MODEL_ID_LEN: usize = 32;

/// Offsets in the configuration buffer.
pub mod offset {
    pub const VERSION: usize = 0;
    pub const LEN: usize = 2;
    pub const BASELINE_FORMULA_VERSION: usize = 4;
    // 6..8 reserved
    pub const MASTER_SEED: usize = 8;
    pub const T_END_MS: usize = 16;
    pub const TEACHER_MODEL_VERSION: usize = 24;
    pub const CREATED_AT_MS: usize = 32;
    pub const PARENT_MODEL_ID: usize = 40;
    pub const WINDOW_DAYS: usize = 72;
    pub const WASHOUT_HOURS: usize = 74;
    pub const RECONSTRUCTED_CAP_PERCENT: usize = 76;
    pub const HELDOUT_DAYS: usize = 78;
    pub const PURGE_ROWS: usize = 80;
    pub const BLOCK_ROWS: usize = 82;
    pub const VALIDATION_BLOCK_MODULO: usize = 84;
    // 86..88 reserved
    pub const MIN_LABELLED_ROWS: usize = 88;
    pub const MIN_TRAIN_ROWS: usize = 92;
    pub const MIN_VALIDATION_ROWS: usize = 96;
    pub const LABEL_OUTLIER_MILLI_UNITS: usize = 100;
    pub const MIN_NATIVE_FOR_NATIVE_VALIDATION: usize = 104;
    // 108..128 reserved
}

/// The constants of spec 2 that travel in the configuration.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Constants {
    /// Step 1: sliding window, days.
    pub window_days: u16,
    /// Step 2: washout after a regime event, hours.
    pub washout_hours: u16,
    /// Step 3: largest share of reconstructed rows, percent.
    pub reconstructed_cap_percent: u16,
    /// Step 8: promotion held-out, days.
    pub heldout_days: u16,
    /// Step 8: purge before the held-out, rows.
    pub purge_rows: u16,
    /// Step 8: block size, rows.
    pub block_rows: u16,
    /// Step 8: block `k` goes to validation when `k mod this = this - 1`.
    pub validation_block_modulo: u16,
    /// Step 6.
    pub min_labelled_rows: u32,
    /// Step 8.
    pub min_train_rows: u32,
    /// Step 8.
    pub min_validation_rows: u32,
    /// Step 5 (RESIDUAL head): `|y|` above this is an outlier, in 1/1000 U.
    pub label_outlier_milli_units: u32,
    /// Step 3: from this many native labelled rows, validation is native only.
    pub min_native_for_native_validation: u32,
}

impl Constants {
    /// The values of spec 2, the only ones accepted in V1.
    pub const SPEC_V1: Constants = Constants {
        window_days: 90,
        washout_hours: 6,
        reconstructed_cap_percent: 50,
        heldout_days: 7,
        purge_rows: 12,
        block_rows: 12,
        validation_block_modulo: 5,
        min_labelled_rows: 2_000,
        min_train_rows: 1_500,
        min_validation_rows: 400,
        label_outlier_milli_units: 1_000,
        min_native_for_native_validation: 500,
    };
}

/// A parsed run configuration.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RunConfig {
    /// The patient master seed (spec 2 step 11). Never written in the journal.
    pub master_seed: u64,
    /// End of the window, ms since epoch (spec 2 step 1).
    pub t_end_ms: i64,
    /// Monotone production counter of the registry, written in the artifact header.
    pub teacher_model_version: u64,
    /// Written in TRAINING_META. Given by the shell, so that the artifact does not depend
    /// on the clock (same corpus and same config give the same bytes).
    pub created_at_ms: i64,
    /// ASCII, padded with 0x00; all zero at bootstrap.
    pub parent_model_id: [u8; PARENT_MODEL_ID_LEN],
    /// The single `baselineFormulaVersion` of the run (spec 2 step 5, homogeneity).
    pub baseline_formula_version: u16,
    pub constants: Constants,
}

impl RunConfig {
    /// The parent model id without padding (empty at bootstrap).
    pub fn parent_model_id(&self) -> &[u8] {
        let n = self.parent_model_id.iter().position(|&b| b == 0).unwrap_or(PARENT_MODEL_ID_LEN);
        &self.parent_model_id[..n]
    }

    /// The configuration buffer: the reference for the Kotlin writer, and test support.
    pub fn encode(&self) -> Vec<u8> {
        let mut b = vec![0u8; CONFIG_LEN];
        let mut put = |o: usize, v: &[u8]| b[o..o + v.len()].copy_from_slice(v);
        let c = &self.constants;
        put(offset::VERSION, &CONFIG_VERSION.to_le_bytes());
        put(offset::LEN, &(CONFIG_LEN as u16).to_le_bytes());
        put(offset::BASELINE_FORMULA_VERSION, &self.baseline_formula_version.to_le_bytes());
        put(offset::MASTER_SEED, &self.master_seed.to_le_bytes());
        put(offset::T_END_MS, &self.t_end_ms.to_le_bytes());
        put(offset::TEACHER_MODEL_VERSION, &self.teacher_model_version.to_le_bytes());
        put(offset::CREATED_AT_MS, &self.created_at_ms.to_le_bytes());
        put(offset::PARENT_MODEL_ID, &self.parent_model_id);
        put(offset::WINDOW_DAYS, &c.window_days.to_le_bytes());
        put(offset::WASHOUT_HOURS, &c.washout_hours.to_le_bytes());
        put(offset::RECONSTRUCTED_CAP_PERCENT, &c.reconstructed_cap_percent.to_le_bytes());
        put(offset::HELDOUT_DAYS, &c.heldout_days.to_le_bytes());
        put(offset::PURGE_ROWS, &c.purge_rows.to_le_bytes());
        put(offset::BLOCK_ROWS, &c.block_rows.to_le_bytes());
        put(offset::VALIDATION_BLOCK_MODULO, &c.validation_block_modulo.to_le_bytes());
        put(offset::MIN_LABELLED_ROWS, &c.min_labelled_rows.to_le_bytes());
        put(offset::MIN_TRAIN_ROWS, &c.min_train_rows.to_le_bytes());
        put(offset::MIN_VALIDATION_ROWS, &c.min_validation_rows.to_le_bytes());
        put(offset::LABEL_OUTLIER_MILLI_UNITS, &c.label_outlier_milli_units.to_le_bytes());
        put(offset::MIN_NATIVE_FOR_NATIVE_VALIDATION, &c.min_native_for_native_validation.to_le_bytes());
        b
    }
}

/// Why a configuration buffer is refused. The text never holds the master seed.
pub type ConfigError = &'static str;

fn u16_at(b: &[u8], o: usize) -> u16 {
    u16::from_le_bytes([b[o], b[o + 1]])
}
fn u32_at(b: &[u8], o: usize) -> u32 {
    u32::from_le_bytes([b[o], b[o + 1], b[o + 2], b[o + 3]])
}
fn u64_at(b: &[u8], o: usize) -> u64 {
    let mut a = [0u8; 8];
    a.copy_from_slice(&b[o..o + 8]);
    u64::from_le_bytes(a)
}

/// Reads and checks a configuration buffer.
pub fn parse(bytes: &[u8]) -> Result<RunConfig, ConfigError> {
    if bytes.len() != CONFIG_LEN {
        return Err("configuration is not 128 bytes");
    }
    if u16_at(bytes, offset::VERSION) != CONFIG_VERSION || usize::from(u16_at(bytes, offset::LEN)) != CONFIG_LEN {
        return Err("unknown configuration version");
    }
    let constants = Constants {
        window_days: u16_at(bytes, offset::WINDOW_DAYS),
        washout_hours: u16_at(bytes, offset::WASHOUT_HOURS),
        reconstructed_cap_percent: u16_at(bytes, offset::RECONSTRUCTED_CAP_PERCENT),
        heldout_days: u16_at(bytes, offset::HELDOUT_DAYS),
        purge_rows: u16_at(bytes, offset::PURGE_ROWS),
        block_rows: u16_at(bytes, offset::BLOCK_ROWS),
        validation_block_modulo: u16_at(bytes, offset::VALIDATION_BLOCK_MODULO),
        min_labelled_rows: u32_at(bytes, offset::MIN_LABELLED_ROWS),
        min_train_rows: u32_at(bytes, offset::MIN_TRAIN_ROWS),
        min_validation_rows: u32_at(bytes, offset::MIN_VALIDATION_ROWS),
        label_outlier_milli_units: u32_at(bytes, offset::LABEL_OUTLIER_MILLI_UNITS),
        min_native_for_native_validation: u32_at(bytes, offset::MIN_NATIVE_FOR_NATIVE_VALIDATION),
    };
    if constants != Constants::SPEC_V1 {
        return Err("a constant is not the spec 2 value");
    }
    let mut parent_model_id = [0u8; PARENT_MODEL_ID_LEN];
    parent_model_id.copy_from_slice(&bytes[offset::PARENT_MODEL_ID..offset::PARENT_MODEL_ID + PARENT_MODEL_ID_LEN]);
    let n = parent_model_id.iter().position(|&b| b == 0).unwrap_or(PARENT_MODEL_ID_LEN);
    let (text, padding) = parent_model_id.split_at(n);
    if !text.iter().all(|&b| (0x21..=0x7E).contains(&b)) || padding.iter().any(|&b| b != 0) {
        return Err("bad parent model id");
    }
    let t_end_ms = u64_at(bytes, offset::T_END_MS) as i64;
    if t_end_ms <= 0 {
        return Err("t_end must be positive");
    }
    Ok(RunConfig {
        master_seed: u64_at(bytes, offset::MASTER_SEED),
        t_end_ms,
        teacher_model_version: u64_at(bytes, offset::TEACHER_MODEL_VERSION),
        created_at_ms: u64_at(bytes, offset::CREATED_AT_MS) as i64,
        parent_model_id,
        baseline_formula_version: u16_at(bytes, offset::BASELINE_FORMULA_VERSION),
        constants,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> RunConfig {
        let mut parent = [0u8; PARENT_MODEL_ID_LEN];
        parent[..4].copy_from_slice(b"m-41");
        RunConfig {
            master_seed: 20_260_822,
            t_end_ms: 1_800_000_000_000,
            teacher_model_version: 42,
            created_at_ms: 1_800_000_100_000,
            parent_model_id: parent,
            baseline_formula_version: 3,
            constants: Constants::SPEC_V1,
        }
    }

    #[test]
    fn round_trip() {
        let c = sample();
        let b = c.encode();
        assert_eq!(b.len(), 128);
        assert_eq!(parse(&b).unwrap(), c);
        assert_eq!(parse(&b).unwrap().parent_model_id(), b"m-41");
    }

    #[test]
    fn only_the_spec_values_are_accepted() {
        let mut c = sample();
        c.constants.min_labelled_rows = 10;
        assert!(parse(&c.encode()).is_err());
        let mut c = sample();
        c.constants.window_days = 30;
        assert!(parse(&c.encode()).is_err());
        let b = sample().encode();
        assert!(parse(&b[..127]).is_err());
        let mut b2 = b.clone();
        b2[0] = 2;
        assert!(parse(&b2).is_err());
        let mut b3 = b;
        b3[offset::PARENT_MODEL_ID + 10] = b'x'; // a byte after the padding started
        assert!(parse(&b3).is_err());
    }
}
