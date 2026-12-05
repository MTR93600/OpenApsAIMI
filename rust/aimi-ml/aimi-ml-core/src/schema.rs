// Plugin ML AIMI - MTRDIAB
//! The feature registry of this reader. Two schemas are known:
//!
//! - `aimi-smb-core-v1` (F01 to F20), the SMB head of spec 1. It must match
//!   `SmbFeatureSchemaV1` in `plugins/aimi-learning` exactly: same ids, names, order, units,
//!   groups, required flags, domains and neutral values. A test
//!   (`tests/kotlin_schema_parity.rs`) reads the Kotlin file and fails on any difference.
//! - `aimi-uam-v1` (F01 to F28), the AIMI value head of spec 7 section 4: the 20 features of
//!   `aimi-smb-core-v1`, then 8 more (steps and meal signal).
//!
//! `aimi-smb-core-v1` is an exact prefix of `aimi-uam-v1`, so the reader checks the
//! descriptors of an artifact against [AIMI_UAM_SCHEMA_V1] with the prefix rule, then
//! decides which known schema the artifact uses with [KnownSchema::for_feature_count].

/// Unit codes of spec 3 B.2, with codes 10 to 12 added by spec 6 / lot L0.
/// The codes are written in model files: never change or reuse a code.
pub mod unit {
    pub const NONE: u8 = 0;
    pub const MGDL: u8 = 1;
    pub const MGDL_PER_5MIN: u8 = 2;
    pub const UNITS: u8 = 3;
    pub const UNITS_PER_HOUR: u8 = 4;
    pub const PROBABILITY: u8 = 5;
    pub const RATIO: u8 = 6;
    pub const MINUTES: u8 = 7;
    pub const CYCLIC: u8 = 8;
    pub const GRAMS: u8 = 9;
    pub const HOURS: u8 = 10;
    pub const MGDL_PER_UNIT: u8 = 11;
    pub const GRAMS_PER_UNIT: u8 = 12;
    /// Added by spec 7 section 4 (amendment of spec 3): a number of steps.
    pub const STEPS: u8 = 13;
}

/// Feature groups of spec 3 B.2.
pub mod group {
    pub const CORE_V1: u8 = 0;
    pub const CONTEXT_V1: u8 = 1;
    pub const WATCH_STATE_V1: u8 = 2;
    /// Forbidden in schema version 1 (spec 3 (f)).
    pub const PHYSIO: u8 = 3;
}

/// `feature_flags` bits of spec 3 B.2.
pub mod feature_flag {
    pub const WATCH_SUBSET: u8 = 1 << 0;
    pub const REQUIRED: u8 = 1 << 1;
}

/// One entry of the registry.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RegistryFeature {
    pub id: u16,
    pub name: &'static str,
    pub unit_code: u8,
    pub group: u8,
    pub required: bool,
    /// Plausible domain `[min, max]`. A training row outside it is excluded, never clamped
    /// (spec 2 step 4). The domain is not written in model files.
    pub min: f64,
    pub max: f64,
    pub neutral: f32,
}

const fn core(id: u16, name: &'static str, unit_code: u8, min: f64, max: f64, neutral: f32, required: bool) -> RegistryFeature {
    RegistryFeature { id, name, unit_code, group: group::CORE_V1, required, min, max, neutral }
}

/// Schema version that this reader knows (spec 3 (c): `C`).
pub const FEATURE_SCHEMA_VERSION: u16 = 1;

/// Schema id of the SMB head (spec 1, `SmbFeatureSchemaV1.SCHEMA_ID`).
pub const SMB_CORE_V1_ID: &str = "aimi-smb-core-v1";
/// Schema id of the AIMI value head (spec 7 section 4).
pub const AIMI_UAM_V1_ID: &str = "aimi-uam-v1";

/// Number of features of `aimi-smb-core-v1`.
pub const SMB_CORE_V1_FEATURE_COUNT: usize = 20;
/// Number of features of `aimi-uam-v1`.
pub const AIMI_UAM_V1_FEATURE_COUNT: usize = 28;

/// `aimi-uam-v1`, F01 to F28, in position order (position = index). The first 20 entries are
/// `aimi-smb-core-v1` (spec 1 section 1, domains from `SmbFeatureSchemaV1`), the last 8 come
/// from spec 7 section 4.
pub const AIMI_UAM_SCHEMA_V1: [RegistryFeature; AIMI_UAM_V1_FEATURE_COUNT] = [
    core(1, "bg", unit::MGDL, 39.0, 401.0, 120.0, true),
    core(2, "delta", unit::MGDL_PER_5MIN, -60.0, 60.0, 0.0, true),
    core(3, "shortAvgDelta", unit::MGDL_PER_5MIN, -60.0, 60.0, 0.0, true),
    core(4, "longAvgDelta", unit::MGDL_PER_5MIN, -60.0, 60.0, 0.0, true),
    core(5, "iob", unit::UNITS, -15.0, 60.0, 0.0, true),
    core(6, "cob", unit::GRAMS, 0.0, 500.0, 0.0, true),
    core(7, "targetBg", unit::MGDL, 60.0, 300.0, 100.0, true),
    core(8, "sensUsed", unit::MGDL_PER_UNIT, 2.0, 1000.0, 50.0, true),
    core(9, "sensitivityRatio", unit::RATIO, 0.1, 5.0, 1.0, false),
    core(10, "tdd7dPerHour", unit::UNITS_PER_HOUR, 0.0, 20.0, 1.7, true),
    core(11, "tdd2dPerHour", unit::UNITS_PER_HOUR, 0.0, 20.0, 1.7, true),
    core(12, "tddDailyPerHour", unit::UNITS_PER_HOUR, 0.0, 20.0, 1.7, true),
    core(13, "tdd24hPerHour", unit::UNITS_PER_HOUR, 0.0, 20.0, 1.7, true),
    core(14, "hourOfDay", unit::NONE, 0.0, 23.0, 12.0, true),
    core(15, "isWeekend", unit::NONE, 0.0, 1.0, 0.0, true),
    core(16, "lastCarbAgeMin", unit::MINUTES, 0.0, 360.0, 360.0, false),
    core(17, "profileIsf", unit::MGDL_PER_UNIT, 2.0, 1000.0, 50.0, true),
    core(18, "profileIc", unit::GRAMS_PER_UNIT, 1.0, 150.0, 10.0, true),
    core(19, "profileBasal", unit::UNITS_PER_HOUR, 0.0, 10.0, 1.0, true),
    core(20, "insulinEndHours", unit::HOURS, 2.0, 12.0, 5.0, true),
    // Spec 7 section 4. A missing step source is never "0 steps": the step features take
    // their neutral value and stepsAvailable is 0.
    core(21, "steps5m", unit::STEPS, 0.0, 2_000.0, 0.0, false),
    core(22, "steps10m", unit::STEPS, 0.0, 4_000.0, 0.0, false),
    core(23, "steps15m", unit::STEPS, 0.0, 6_000.0, 0.0, false),
    core(24, "steps30m", unit::STEPS, 0.0, 12_000.0, 0.0, false),
    core(25, "steps60m", unit::STEPS, 0.0, 20_000.0, 0.0, false),
    core(26, "steps180m", unit::STEPS, 0.0, 40_000.0, 0.0, false),
    core(27, "stepsAvailable", unit::NONE, 0.0, 1.0, 0.0, true),
    core(28, "mealSignalAgeMin", unit::MINUTES, 0.0, 120.0, 120.0, false),
];

/// Spec 7 section 4.1: the STEPS block of `aimi-uam-v1`, features 21 to 27, as positions
/// (0-based) in [AIMI_UAM_SCHEMA_V1]: `steps5m` to `steps180m`, then `stepsAvailable`.
pub const AIMI_UAM_STEPS_BLOCK: core::ops::RangeInclusive<usize> = 20..=26;

/// `aimi-smb-core-v1`, F01 to F20: the first 20 entries of [AIMI_UAM_SCHEMA_V1].
pub const SMB_FEATURE_SCHEMA_V1: [RegistryFeature; SMB_CORE_V1_FEATURE_COUNT] = smb_prefix();

#[allow(clippy::indexing_slicing)] // const evaluation with fixed bounds: a panic is a build error
const fn smb_prefix() -> [RegistryFeature; SMB_CORE_V1_FEATURE_COUNT] {
    let mut out = [AIMI_UAM_SCHEMA_V1[0]; SMB_CORE_V1_FEATURE_COUNT];
    let mut i = 0;
    while i < SMB_CORE_V1_FEATURE_COUNT {
        out[i] = AIMI_UAM_SCHEMA_V1[i];
        i += 1;
    }
    out
}

/// The feature schemas this reader knows.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KnownSchema {
    /// `aimi-smb-core-v1`, or a prefix of it (prefix rule of spec 3 (c)).
    SmbCoreV1,
    /// `aimi-uam-v1`, all 28 features.
    AimiUamV1,
}

impl KnownSchema {
    /// The schema id.
    pub const fn id(self) -> &'static str {
        match self {
            KnownSchema::SmbCoreV1 => SMB_CORE_V1_ID,
            KnownSchema::AimiUamV1 => AIMI_UAM_V1_ID,
        }
    }

    /// The full feature list of the schema.
    pub fn features(self) -> &'static [RegistryFeature] {
        match self {
            KnownSchema::SmbCoreV1 => &SMB_FEATURE_SCHEMA_V1,
            KnownSchema::AimiUamV1 => &AIMI_UAM_SCHEMA_V1,
        }
    }

    /// Which known schema an artifact with `count` features (already checked against the
    /// registry with the prefix rule) uses.
    ///
    /// - 1 to 20: `aimi-smb-core-v1` or a prefix of it (accepted before spec 7, kept).
    /// - 28: `aimi-uam-v1`.
    /// - 21 to 27: no known schema. Such a file was cut inside `aimi-uam-v1`: it is rejected
    ///   (see SPEC_NOTES.md, point 15).
    pub const fn for_feature_count(count: usize) -> Option<KnownSchema> {
        if count >= 1 && count <= SMB_CORE_V1_FEATURE_COUNT {
            Some(KnownSchema::SmbCoreV1)
        } else if count == AIMI_UAM_V1_FEATURE_COUNT {
            Some(KnownSchema::AimiUamV1)
        } else {
            None
        }
    }
}

/// Length of the `name` field of a descriptor (spec 3 B.2).
pub const NAME_LEN: usize = 24;

/// The name field as written in a model file: ASCII, padded with 0x00 to 24 bytes.
/// Returns `None` when the name is not ASCII or longer than 24 bytes.
pub fn encode_name(name: &str) -> Option<[u8; NAME_LEN]> {
    let b = name.as_bytes();
    if b.len() > NAME_LEN || !name.is_ascii() || b.contains(&0) {
        return None;
    }
    let mut out = [0u8; NAME_LEN];
    out.get_mut(..b.len())?.copy_from_slice(b);
    Some(out)
}
