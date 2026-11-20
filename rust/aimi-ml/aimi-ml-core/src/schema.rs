// Plugin ML AIMI - MTRDIAB
//! The feature registry of this reader: feature schema version 1 of the SMB head.
//!
//! It must match `SmbFeatureSchemaV1` in `plugins/aimi-learning` exactly: same ids, names,
//! order, units, groups, required flags and neutral values. A test
//! (`tests/kotlin_schema_parity.rs`) reads the Kotlin file and fails on any difference.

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
    pub neutral: f32,
}

const fn core(id: u16, name: &'static str, unit_code: u8, neutral: f32, required: bool) -> RegistryFeature {
    RegistryFeature { id, name, unit_code, group: group::CORE_V1, required, neutral }
}

/// Schema version that this reader knows (spec 3 (c): `C`).
pub const FEATURE_SCHEMA_VERSION: u16 = 1;

/// The V1 schema, F01 to F20, in position order (position = index).
pub const SMB_FEATURE_SCHEMA_V1: [RegistryFeature; 20] = [
    core(1, "bg", unit::MGDL, 120.0, true),
    core(2, "delta", unit::MGDL_PER_5MIN, 0.0, true),
    core(3, "shortAvgDelta", unit::MGDL_PER_5MIN, 0.0, true),
    core(4, "longAvgDelta", unit::MGDL_PER_5MIN, 0.0, true),
    core(5, "iob", unit::UNITS, 0.0, true),
    core(6, "cob", unit::GRAMS, 0.0, true),
    core(7, "targetBg", unit::MGDL, 100.0, true),
    core(8, "sensUsed", unit::MGDL_PER_UNIT, 50.0, true),
    core(9, "sensitivityRatio", unit::RATIO, 1.0, false),
    core(10, "tdd7dPerHour", unit::UNITS_PER_HOUR, 1.7, true),
    core(11, "tdd2dPerHour", unit::UNITS_PER_HOUR, 1.7, true),
    core(12, "tddDailyPerHour", unit::UNITS_PER_HOUR, 1.7, true),
    core(13, "tdd24hPerHour", unit::UNITS_PER_HOUR, 1.7, true),
    core(14, "hourOfDay", unit::NONE, 12.0, true),
    core(15, "isWeekend", unit::NONE, 0.0, true),
    core(16, "lastCarbAgeMin", unit::MINUTES, 360.0, false),
    core(17, "profileIsf", unit::MGDL_PER_UNIT, 50.0, true),
    core(18, "profileIc", unit::GRAMS_PER_UNIT, 10.0, true),
    core(19, "profileBasal", unit::UNITS_PER_HOUR, 1.0, true),
    core(20, "insulinEndHours", unit::HOURS, 5.0, true),
];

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
