// Plugin ML AIMI - MTRDIAB
//! Cross-language parity of the corpus buffer: the Kotlin writer (`CorpusEncoder` in
//! `plugins/aimi-learning`) and `corpus::encode` must give the same bytes.
//!
//! - The golden file `tests/data/value_corpus_golden.bin` is the reference encoding of three
//!   SYNTHETIC VALUE rows (no value comes from a person). It is written only when
//!   `AIMI_ML_UPDATE_GOLDEN=1`; otherwise the test compares with it, and a missing file fails
//!   (a lost file must never be rewritten silently from the code it is meant to check).
//! - The Kotlin test `CorpusGoldenTest` holds the same bytes as hex between the lines
//!   `// GOLDEN_HEX_BEGIN` and `// GOLDEN_HEX_END`; this test reads that Kotlin file and compares,
//!   so a change on one side alone fails here or there.
//!
//! The three rows are the ones of `CorpusGoldenFixtures` in the Kotlin tests (first built by the
//! VALUE corpus builder, removed by spec 7 D7-18):
//! 1. a day row, every value present, steps available, label 1.0 U;
//! 2. a night row with six measured zeros (`stepsAvailable = 1`), no baseline, SMB shadow
//!    marker, label bounded to maxSMB 1.25 U;
//! 3. a partial steps answer (one window unknown: windows neutral, `stepsAvailable = 0`), IOB
//!    missing (neutral, no `REQUIRED_FEATURES` bit), COB 520 g outside its domain and kept raw,
//!    ML influenced, label bounded to 0.

use std::path::PathBuf;

use aimi_ml_core::format::HeadMode;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::writer::encode_host_id;
use aimi_ml_train::corpus::{self, marker, presence, Corpus, Provenance, Row};

const T0: i64 = 1_700_000_000_000;

fn f32s(values: &[f64]) -> Vec<f32> {
    values.iter().map(|&v| v as f32).collect()
}

fn golden_corpus() -> Corpus {
    let day = Row {
        ts_ms: T0,
        row_id: 101,
        features: f32s(&[
            150.0, 3.0, 2.5, 1.5, 2.2, 15.0, 105.0, 44.0, 1.1, 1.8, //
            1.9, 2.0, 2.1, 14.0, 0.0, 90.0, 48.0, 9.0, 0.9, 6.0, //
            120.0, 260.0, 410.0, 800.0, 1500.0, 3900.0, 1.0, 45.0,
        ]),
        label: 1.0,
        baseline: 0.75,
        presence: presence::LABEL | presence::BASELINE | presence::REQUIRED_FEATURES,
        regime_id: 7,
        markers: 0,
        baseline_formula_version: 1,
        provenance: Provenance::Native,
    };
    let night = Row {
        ts_ms: T0 + 300_000,
        row_id: 102,
        features: f32s(&[
            95.0, -1.0, -0.5, -0.25, 0.5, 0.0, 100.0, 50.0, 1.0, 1.5, //
            1.5, 1.5, 1.5, 3.0, 1.0, 360.0, 50.0, 10.0, 0.75, 5.0, //
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 120.0,
        ]),
        label: 1.25,
        baseline: 0.0,
        presence: presence::LABEL | presence::REQUIRED_FEATURES,
        regime_id: 7,
        markers: marker::SHADOW,
        baseline_formula_version: 1,
        provenance: Provenance::ReconstructedBdd,
    };
    let partial = Row {
        ts_ms: T0 + 600_000,
        row_id: 103,
        features: f32s(&[
            210.0, 6.0, 5.0, 4.0, 0.0, 520.0, 110.0, 40.0, 0.875, 2.0, //
            2.0, 2.0, 2.0, 18.0, 0.0, 30.0, 40.0, 8.0, 1.25, 4.5, //
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 120.0,
        ]),
        label: 0.0,
        baseline: 0.5,
        presence: presence::LABEL | presence::BASELINE,
        regime_id: 8,
        markers: marker::ML_INFLUENCED,
        baseline_formula_version: 1,
        provenance: Provenance::Native,
    };
    Corpus {
        schema: KnownSchema::AimiUamV1,
        head_mode: HeadMode::Value,
        host_id: encode_host_id("AIMI").unwrap(),
        rows_in_table: 5,
        rows: vec![day, night, partial],
    }
}

fn golden_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/data/value_corpus_golden.bin")
}

fn kotlin_test_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join(
        "../../../plugins/aimi-learning/src/commonTest/kotlin/app/aaps/plugins/aimilearning/corpus/CorpusGoldenTest.kt",
    )
}

/// The hex strings between the two marker lines of the Kotlin test, joined.
fn kotlin_golden_hex() -> String {
    let path = kotlin_test_path();
    let src = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()));
    let begin = src.find("// GOLDEN_HEX_BEGIN").expect("GOLDEN_HEX_BEGIN marker");
    let end = src.find("// GOLDEN_HEX_END").expect("GOLDEN_HEX_END marker");
    src[begin..end]
        .lines()
        .skip(1)
        .filter_map(|l| {
            let l = l.trim();
            let open = l.find('"')?;
            let close = l.rfind('"')?;
            (close > open).then(|| l[open + 1..close].to_string())
        })
        .collect()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[test]
fn golden_corpus_round_trips() {
    let c = golden_corpus();
    let bytes = corpus::encode(&c);
    assert_eq!(bytes.len(), 64 + 3 * (40 + 4 * 28));
    assert_eq!(corpus::parse(&bytes).unwrap(), c);
}

#[test]
fn golden_file_matches_the_encoder() {
    let bytes = corpus::encode(&golden_corpus());
    let path = golden_path();
    if std::env::var("AIMI_ML_UPDATE_GOLDEN").as_deref() == Ok("1") {
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, &bytes).unwrap();
    }
    let golden = std::fs::read(&path).unwrap_or_else(|e| {
        panic!(
            "cannot read the golden file {}: {e}. Run once with AIMI_ML_UPDATE_GOLDEN=1 to write it, then check it in.",
            path.display()
        )
    });
    assert_eq!(hex(&golden), hex(&bytes), "golden file differs from corpus::encode");
}

#[test]
fn kotlin_golden_hex_matches_the_encoder() {
    let bytes = corpus::encode(&golden_corpus());
    assert_eq!(kotlin_golden_hex(), hex(&bytes), "CorpusGoldenTest.kt holds other bytes than corpus::encode");
}
