// Plugin ML AIMI - MTRDIAB
//! The Rust feature registry must be the Kotlin `SmbFeatureSchemaV1` exactly: same ids,
//! names, order, unit codes, required flags and neutral values. This test reads the Kotlin
//! source file of the repository and compares.

use std::collections::HashMap;
use std::path::PathBuf;

use aimi_ml_core::schema::{group, unit, SMB_FEATURE_SCHEMA_V1};

fn kotlin_file() -> String {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../../plugins/aimi-learning/src/commonMain/kotlin/app/aaps/plugins/aimilearning/schema/SmbFeatureSchemaV1.kt");
    std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()))
}

/// `NAME(code),` lines of `enum class FeatureUnit`.
fn unit_codes(src: &str) -> HashMap<String, u8> {
    let start = src.find("enum class FeatureUnit").expect("FeatureUnit enum");
    let body = &src[start..];
    let body = &body[..body.find("\n}").expect("end of enum")];
    body.lines()
        .filter_map(|l| {
            let l = l.trim();
            let open = l.find('(')?;
            let close = l.find(')')?;
            let name = &l[..open];
            if !name.chars().all(|c| c.is_ascii_uppercase() || c == '_' || c.is_ascii_digit()) || name.is_empty() {
                return None;
            }
            Some((name.to_string(), l[open + 1..close].parse().ok()?))
        })
        .collect()
}

struct KotlinFeature {
    id: u16,
    name: String,
    unit: String,
    min: f64,
    max: f64,
    neutral: f64,
    required: bool,
}

fn features(src: &str) -> Vec<KotlinFeature> {
    src.lines()
        .map(str::trim)
        .filter(|l| l.starts_with("core(") && l.ends_with("),"))
        .map(|l| {
            let inner = &l["core(".len()..l.len() - 2];
            let parts: Vec<&str> = inner.split(',').map(str::trim).collect();
            let named = |key: &str| {
                parts.iter().find_map(|p| p.strip_prefix(key).map(|v| v.trim_start_matches([' ', '=']).trim()))
            };
            KotlinFeature {
                id: parts[0].parse().expect("id"),
                name: parts[1].trim_matches('"').to_string(),
                unit: parts[2].strip_prefix("FeatureUnit.").expect("unit").to_string(),
                min: named("min").expect("min").parse().expect("min value"),
                max: named("max").expect("max").parse().expect("max value"),
                neutral: named("neutral").expect("neutral").parse().expect("neutral value"),
                required: named("required").map(|v| v == "true").unwrap_or(true),
            }
        })
        .collect()
}

#[test]
fn rust_registry_matches_kotlin_schema() {
    let src = kotlin_file();
    let units = unit_codes(&src);
    // Codes 0 to 12 must be there. Code 13 (STEPS, spec 7) may be added on the Kotlin side
    // later; when it is, it must be 13.
    assert!(units.len() >= 13, "unit codes 0 to 12");
    if let Some(&steps) = units.get("STEPS") {
        assert_eq!(steps, unit::STEPS);
    }
    for (name, code) in [
        ("NONE", unit::NONE),
        ("MGDL", unit::MGDL),
        ("MGDL_PER_5MIN", unit::MGDL_PER_5MIN),
        ("UNITS", unit::UNITS),
        ("UNITS_PER_HOUR", unit::UNITS_PER_HOUR),
        ("PROBABILITY", unit::PROBABILITY),
        ("RATIO", unit::RATIO),
        ("MINUTES", unit::MINUTES),
        ("CYCLIC", unit::CYCLIC),
        ("GRAMS", unit::GRAMS),
        ("HOURS", unit::HOURS),
        ("MGDL_PER_UNIT", unit::MGDL_PER_UNIT),
        ("GRAMS_PER_UNIT", unit::GRAMS_PER_UNIT),
    ] {
        assert_eq!(units[name], code, "unit code of {name}");
    }
    let kt = features(&src);
    assert!(src.contains("const val FEATURE_COUNT = 20"));
    assert!(src.contains("const val SCHEMA_VERSION = 1"));
    assert_eq!(kt.len(), SMB_FEATURE_SCHEMA_V1.len(), "feature count");
    for (position, (k, r)) in kt.iter().zip(SMB_FEATURE_SCHEMA_V1.iter()).enumerate() {
        assert_eq!(k.id, r.id, "id at position {position}");
        // Kotlin: position = id - 1.
        assert_eq!(usize::from(k.id) - 1, position);
        assert_eq!(k.name, r.name, "name of id {}", k.id);
        assert_eq!(units[&k.unit], r.unit_code, "unit of {}", k.name);
        assert_eq!(k.required, r.required, "required flag of {}", k.name);
        assert_eq!(k.min, r.min, "min of {}", k.name);
        assert_eq!(k.max, r.max, "max of {}", k.name);
        // The model file stores the neutral value as f32.
        assert_eq!((k.neutral as f32).to_bits(), r.neutral.to_bits(), "neutral of {}", k.name);
        assert_eq!(r.group, group::CORE_V1);
        assert!(r.name.len() <= 24 && r.name.is_ascii());
    }
}
