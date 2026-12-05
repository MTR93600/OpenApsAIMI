// Plugin ML AIMI - MTRDIAB
//! Cross-language golden of the kernel binding (lot L2b).
//!
//! The Kotlin file `plugins/ml/src/commonTest/kotlin/app/aaps/plugins/ml/kernel/KernelGoldenFixture.kt`
//! holds, between marker lines:
//! - `GOLDEN_MODEL_HEX`: the bytes of a SYNTHETIC VALUE teacher (`sample_teacher("AIMI", 2026,
//!   aimi-uam-v1, VALUE)`: random weights, NOT a trained model, never used to dose);
//! - `GOLDEN_FEATURE_BITS`: 28 f32 inputs, as raw bits (neutral value of each feature plus a
//!   small fixed offset, no value from a person);
//! - `GOLDEN_VALUE_BITS`: the bits of `aimi_ml_predict_value` on them.
//!
//! This test rebuilds the model, checks that the Kotlin bytes are the same, and calls the C ABI on
//! the Kotlin inputs. The iOS simulator test `IosAimiMlKernelTest` calls the same C ABI through
//! cinterop with the same fixture and must get the same bits, so both sides check one number.
//!
//! With `AIMI_ML_PRINT_GOLDEN=1` the test prints the Kotlin block to paste, and still fails if the
//! file differs: a fixture is never rewritten from the code it checks.

use std::path::PathBuf;

use aimi_kernel::{aimi_ml_predict_value, code};
use aimi_ml_core::format::HeadMode;
use aimi_ml_core::schema::KnownSchema;
use aimi_ml_core::writer::sample_teacher;

const HOST: &[u8] = b"AIMI";
const SEED: u64 = 2026;

fn golden_model() -> Vec<u8> {
    sample_teacher("AIMI", SEED, KnownSchema::AimiUamV1, HeadMode::Value).encode()
}

fn golden_features() -> Vec<f32> {
    KnownSchema::AimiUamV1
        .features()
        .iter()
        .enumerate()
        .map(|(i, f)| f.neutral + ((i % 7) as f32 - 3.0) * 0.5)
        .collect()
}

fn predict(model: &[u8], features: &[f32]) -> (i32, f32) {
    let mut out = 0.0f32;
    let rc = unsafe {
        aimi_ml_predict_value(model.as_ptr(), model.len(), HOST.as_ptr(), HOST.len(), features.as_ptr(), features.len(), &mut out)
    };
    (rc, out)
}

fn kotlin_fixture_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../../plugins/ml/src/commonTest/kotlin/app/aaps/plugins/ml/kernel/KernelGoldenFixture.kt")
}

/// The text between `// <name>_BEGIN` and `// <name>_END`.
fn block<'a>(text: &'a str, name: &str) -> &'a str {
    let begin = format!("// {name}_BEGIN");
    let end = format!("// {name}_END");
    let s = text.find(&begin).unwrap_or_else(|| panic!("{begin} not found")) + begin.len();
    let e = text[s..].find(&end).unwrap_or_else(|| panic!("{end} not found")) + s;
    &text[s..e]
}

/// Every `0x...` number of a block, in order.
fn hex_numbers(block: &str) -> Vec<u32> {
    block
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter_map(|t| t.strip_prefix("0x"))
        .map(|h| u32::from_str_radix(h.trim_end_matches('u').trim_end_matches('U'), 16).unwrap())
        .collect()
}

/// The hex digits inside the string literals of a block.
fn hex_bytes(block: &str) -> Vec<u8> {
    let digits: String = block
        .split('"')
        .enumerate()
        .filter(|(i, _)| i % 2 == 1)
        .map(|(_, s)| s)
        .collect();
    (0..digits.len()).step_by(2).map(|i| u8::from_str_radix(&digits[i..i + 2], 16).unwrap()).collect()
}

fn kotlin_block(model: &[u8], features: &[f32], value: f32) -> String {
    let mut s = String::from("    // GOLDEN_MODEL_HEX_BEGIN\n");
    for chunk in model.chunks(48) {
        let line: String = chunk.iter().map(|b| format!("{b:02x}")).collect();
        s.push_str(&format!("        \"{line}\" +\n"));
    }
    s.push_str("    // GOLDEN_MODEL_HEX_END\n    // GOLDEN_FEATURE_BITS_BEGIN\n");
    for f in features {
        s.push_str(&format!("        0x{:08x}.toInt(),\n", f.to_bits()));
    }
    s.push_str("    // GOLDEN_FEATURE_BITS_END\n    // GOLDEN_VALUE_BITS_BEGIN\n");
    s.push_str(&format!("    const val VALUE_BITS: Int = 0x{:08x}.toInt()\n", value.to_bits()));
    s.push_str("    // GOLDEN_VALUE_BITS_END\n");
    s
}

#[test]
fn kotlin_fixture_has_the_model_inputs_and_value_of_the_c_abi() {
    let model = golden_model();
    let features = golden_features();
    let (rc, value) = predict(&model, &features);
    assert_eq!(rc, code::OK);
    assert!(value.is_finite());
    if std::env::var("AIMI_ML_PRINT_GOLDEN").is_ok() {
        println!("{}", kotlin_block(&model, &features, value));
    }

    let text = std::fs::read_to_string(kotlin_fixture_path()).expect("KernelGoldenFixture.kt must exist");
    assert_eq!(hex_bytes(block(&text, "GOLDEN_MODEL_HEX")), model, "model bytes differ from the Kotlin fixture");

    let kotlin_features: Vec<f32> = hex_numbers(block(&text, "GOLDEN_FEATURE_BITS")).into_iter().map(f32::from_bits).collect();
    assert_eq!(kotlin_features.len(), 28);
    let (rc, from_kotlin_inputs) = predict(&model, &kotlin_features);
    assert_eq!(rc, code::OK);

    let kotlin_value = hex_numbers(block(&text, "GOLDEN_VALUE_BITS"));
    assert_eq!(kotlin_value, vec![from_kotlin_inputs.to_bits()], "value bits differ from the Kotlin fixture");
    assert_eq!(from_kotlin_inputs.to_bits(), value.to_bits());
}
