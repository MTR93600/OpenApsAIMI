// Medtrum driver core - MTRDIAB
//! Slice P4: every line of the record vector file that the Kotlin code wrote must be what this
//! crate gives.

mod common;

use common::{bits, bytes, check_file, outcome_word, same, through_read_data, MIN_FRAMED_LEN};
use medtrum_core::{get_record, AnswerError, Record, RecordAnswer, RecordIndex};
use std::cell::Cell;

/// One copy in git, in the Kotlin module. The Kotlin test `MedtrumCoreVectorsTest` builds the
/// same lines from the Kotlin code and compares them with this file. The format is in its header.
const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p4.txt");

/// The number of case lines of each kind. The same numbers are in `MedtrumCoreVectorsTest`.
const EXPECTED_COUNTS: &[(&str, usize)] = &[
    ("record bad_basal_type", 5),
    ("record bad_bolus_type", 13),
    ("record bad_header", 31),
    ("record basal", 119),
    ("record base", 11),
    ("record bolus", 79),
    ("record fixed", 11),
    ("record not_read", 26),
    ("record random", 80),
    ("record short", 54),
    ("record tdd", 257),
    ("record truncated", 108),
];

fn record_text(record: &Record) -> String {
    match record {
        Record::NotRead => "none".into(),
        Record::Bolus(bolus) => format!(
            "bolus {} {} {} {} {} {} {} {} {} {}",
            bolus.start_unix_millis(),
            bits(bolus.normal_amount_units()),
            bits(bolus.normal_delivered_units()),
            bits(bolus.extended_amount_units()),
            bolus.extended_duration_millis(),
            bits(bolus.extended_delivered_units()),
            bolus.carbs,
            bolus.glucose,
            bolus.bolus_type.index(),
            u8::from(bolus.wizard)
        ),
        Record::Basal(basal) => {
            let reason = basal.end_reason.map(|reason| reason.index().to_string()).unwrap_or("-".into());
            // The raw number and the list entry must tell the same.
            assert_eq!(basal.end_reason.map(|reason| reason.index()), (basal.end_reason_raw < 26).then_some(basal.end_reason_raw));
            format!(
                "basal {} {} {} {} {} {} {} {} {reason}",
                basal.basal_type.index(),
                bits(basal.units_per_hour()),
                bits(basal.delivered_units()),
                basal.percent,
                basal.sequence,
                basal.patch_id,
                basal.start_unix_millis(),
                basal.end_unix_millis()
            )
        }
        // Kotlin: `tdd.toDouble()`, `basalTdd.toDouble()` and `(tdd - basalTdd).toDouble()`.
        Record::Tdd(tdd) => format!(
            "tdd {} {} {} {}",
            tdd.unix_millis(),
            bits(f64::from(tdd.tdd)),
            bits(f64::from(tdd.basal_tdd)),
            bits(f64::from(tdd.bolus_tdd()))
        ),
    }
}

fn answer_text(answer: &RecordAnswer) -> String {
    format!(
        "ok {} {} {} {} {} {}",
        answer.header,
        answer.record_type,
        answer.serial,
        answer.patch_id,
        answer.sequence,
        record_text(&answer.record)
    )
}

/// The lines whose message has fewer than 3 bytes. No packets can carry such a message, so it
/// cannot reach the reader from outside the crate. Each must be one that Kotlin marks as failed.
const LINES_NOT_RUN: usize = 9;

fn check_line(words: &[&str], not_run: &Cell<usize>) -> Result<(), String> {
    let ["record", kind, message, want @ ..] = words else { return Err("unknown kind of line".into()) };
    let message = bytes(message);
    // The answer goes through `ReadData` as packets with good checksums, and it is read with the
    // `Expected` value of a get record request, as a caller does it.
    let Some(got) = through_read_data(&message, |message| get_record(RecordIndex::new(0), None).into_parts().1.decode(message)) else {
        not_run.set(not_run.get() + 1);
        return if message.len() < MIN_FRAMED_LEN && *want == ["fail"] {
            Ok(())
        } else {
            Err("a message that no packets can carry, and that Kotlin does not mark as failed".into())
        };
    };
    // The kind of the case names the error that this crate must give.
    let right_error = match (*kind, &got) {
        ("truncated", Err(AnswerError::Truncated)) => true,
        ("truncated", _) => false,
        ("short", Err(AnswerError::TooShort)) => true,
        ("short", _) => false,
        ("bad_bolus_type", Err(AnswerError::UnknownBolusType(_))) => true,
        ("bad_bolus_type", _) => false,
        ("bad_basal_type", Err(AnswerError::UnknownBasalType(_))) => true,
        ("bad_basal_type", _) => false,
        ("bolus", Ok(RecordAnswer { record: Record::Bolus(_), .. })) => true,
        ("bolus", _) => false,
        ("basal", Ok(RecordAnswer { record: Record::Basal(_), .. })) => true,
        ("basal", _) => false,
        ("tdd", Ok(RecordAnswer { record: Record::Tdd(_), .. })) => true,
        ("tdd", _) => false,
        ("not_read" | "bad_header", Ok(RecordAnswer { record: Record::NotRead, .. })) => true,
        ("not_read" | "bad_header", _) => false,
        _ => true,
    };
    if !right_error {
        return Err(format!("this crate gives {got:?}, which is not the result of a '{kind}' case"));
    }
    let got = match &got {
        Ok(answer) => answer_text(answer),
        Err(error) => outcome_word(*error).to_string(),
    };
    same(&got, &want.join(" "))
}

#[test]
fn every_line_of_the_kotlin_record_vector_file_matches() {
    let not_run = Cell::new(0usize);
    check_file("P4", VECTORS, EXPECTED_COUNTS, |words| check_line(words, &not_run));
    assert_eq!(not_run.get(), LINES_NOT_RUN, "the number of lines with a message under 3 bytes");
}
