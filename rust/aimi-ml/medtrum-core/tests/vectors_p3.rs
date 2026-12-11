// Medtrum driver core - MTRDIAB
//! Slice P3: every line of the status vector file that the Kotlin code wrote must be what this
//! crate gives.

mod common;

use common::{bits, bytes, check_file, outcome_word, same, through_read_data, MIN_FRAMED_LEN};
use medtrum_core::{parse_notification, parse_status, pump_seconds_to_unix_millis, synchronize, StatusError, StatusFields};
use std::cell::Cell;
use std::num::NonZeroU16;

/// One copy in git, in the Kotlin module. The Kotlin test `MedtrumCoreVectorsTest` builds the
/// same lines from the Kotlin code and compares them with this file. The format is in its header.
const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p3.txt");

/// The number of case lines of each kind. The same numbers are in `MedtrumCoreVectorsTest`.
const EXPECTED_COUNTS: &[(&str, usize)] = &[
    ("notif bad_basal_type", 2),
    ("notif bad_state", 237),
    ("notif fixed", 24),
    ("notif limit", 1),
    ("notif mixed", 126),
    ("notif patch_id", 1),
    ("notif random", 80),
    ("notif short", 21),
    ("notif single", 1),
    ("notif state_only", 31),
    ("status alarm", 18),
    ("status all", 7),
    ("status bad_basal_type", 12),
    ("status bolus_type", 256),
    ("status extra", 13),
    ("status limit", 23),
    ("status mixed", 200),
    ("status order", 6),
    ("status patch_id", 30),
    ("status random", 80),
    ("status short", 52),
    ("status single", 48),
    ("sync all", 1),
    ("sync bad_basal_type", 4),
    ("sync bad_state", 6),
    ("sync base", 19),
    ("sync ext_bolus", 82),
    ("sync fixed", 8),
    ("sync limit", 3),
    ("sync mixed", 51),
    ("sync patch_id", 3),
    ("sync random", 60),
    ("sync short", 30),
];

/// The fields as the file lists them: one entry per field that is there, in the mask order.
fn fields_text(fields: &StatusFields) -> String {
    let mut parts: Vec<String> = Vec::new();
    if let Some(seconds) = fields.suspend_seconds() {
        parts.push(format!("sus:{}", pump_seconds_to_unix_millis(seconds)));
    }
    if let Some(bolus) = fields.normal_bolus() {
        parts.push(format!("bol:{}:{}:{}", bolus.bolus_type(), u8::from(bolus.completed()), bits(bolus.delivered_units())));
    }
    if let Some(raw) = fields.extended_bolus_raw() {
        parts.push(format!("ext:{raw}"));
    }
    if let Some(basal) = fields.basal() {
        parts.push(format!(
            "bas:{}:{}:{}:{}:{}:{}",
            basal.basal_type().index(),
            basal.sequence(),
            basal.patch_id(),
            basal.start_unix_millis(),
            bits(basal.units_per_hour()),
            bits(basal.delivered_units())
        ));
    }
    if let Some(progress) = fields.prime_progress() {
        parts.push(format!("pri:{progress}"));
    }
    if let Some(units) = fields.reservoir_units() {
        parts.push(format!("res:{}", bits(units)));
    }
    if let Some(seconds) = fields.patch_start_seconds() {
        parts.push(format!("st:{}", pump_seconds_to_unix_millis(seconds)));
    }
    if let Some(battery) = fields.battery() {
        parts.push(format!("bat:{}:{}", bits(battery.voltage_a()), bits(battery.voltage_b())));
    }
    if let Some(storage) = fields.storage() {
        parts.push(format!("sto:{}:{}", storage.sequence(), storage.patch_id()));
    }
    if let Some(alarm) = fields.alarm() {
        parts.push(format!("alm:{}:{}", alarm.flags(), alarm.parameter()));
    }
    if let Some(age) = fields.patch_age() {
        parts.push(format!("age:{age}"));
    }
    if let Some(value) = fields.magneto_place() {
        parts.push(format!("mag:{value}"));
    }
    if let Some(value) = fields.unused_cgm_raw() {
        parts.push(format!("cgm:{value}"));
    }
    if let Some(value) = fields.unused_command_confirm() {
        parts.push(format!("cc:{value}"));
    }
    if let Some(value) = fields.unused_auto_status() {
        parts.push(format!("as:{value}"));
    }
    if let Some(value) = fields.unused_legacy() {
        parts.push(format!("leg:{value}"));
    }
    if parts.is_empty() {
        "-".into()
    } else {
        parts.join(";")
    }
}

/// `ok <fields>`, `false <reason>` or `throw`, as the file writes the result of one status.
fn status_text(status: &Result<StatusFields, StatusError>) -> String {
    match status {
        Ok(fields) => format!("ok {}", fields_text(fields)),
        Err(error) => {
            let reason = match error {
                StatusError::TooShort => "length".to_string(),
                StatusError::BolusOutOfRange => "bolus".to_string(),
                StatusError::PatchIdMismatch { got } => format!("patch_id:{got}"),
                StatusError::BasalRateOutOfRange => "basal_rate".to_string(),
                StatusError::ReservoirOutOfRange => "reservoir".to_string(),
                StatusError::NoFieldMask | StatusError::UnknownBasalType(_) | StatusError::ExtendedBolusCut => {
                    assert!(error.kotlin_throws());
                    return "throw".into();
                }
            };
            assert!(!error.kotlin_throws());
            format!("false {reason}")
        }
    }
}

/// The lines with a patch id that this crate cannot be given: under 0 or over 65535. The Kotlin
/// code holds a `Long`; here the id has the 2 bytes that the pump sends.
const LINES_NOT_RUN: usize = 15;

/// The patch id of a line as this crate takes it: `None` for 0. `Err` when it does not fit.
fn known_patch_id(text: &str) -> Result<Option<NonZeroU16>, ()> {
    u16::try_from(text.parse::<i64>().unwrap()).map(NonZeroU16::new).map_err(|_| ())
}

/// The `sync` lines whose message has fewer than 3 bytes. No packets can carry such a message,
/// so it cannot reach the reader from outside the crate. Each must be one that Kotlin marks as
/// failed.
const SYNC_LINES_NOT_RUN: usize = 3;

fn check_line(words: &[&str], not_run: &Cell<usize>, sync_not_run: &Cell<usize>) -> Result<(), String> {
    let [line_kind, kind, patch_id, message, want @ ..] = words else { return Err("the line needs 5 fields or more".into()) };
    let Ok(patch_id) = known_patch_id(patch_id) else {
        // Only the cases that are made for this may be left out.
        not_run.set(not_run.get() + 1);
        return if *line_kind == "status" && *kind == "patch_id" {
            Ok(())
        } else {
            Err("a patch id that does not fit, outside the patch_id cases".into())
        };
    };
    let message = bytes(message);
    let got = match *line_kind {
        "status" => status_text(&parse_status(&message, patch_id)),
        "notif" => match parse_notification(&message, patch_id) {
            Err(_) => "throw".to_string(),
            Ok(notification) => {
                let rest = match notification.status() {
                    Ok(None) => "absent".to_string(),
                    Ok(Some(fields)) => status_text(&Ok(fields)),
                    Err(error) => status_text(&Err(error)),
                };
                format!("{} {rest}", notification.pump_state().byte())
            }
        },
        // The answer goes through `ReadData` as packets with good checksums, and it is read with
        // the `Expected` value of a synchronize request, as a caller does it.
        "sync" => match through_read_data(&message, |message| synchronize().into_parts().1.decode(message, patch_id)) {
            None => {
                sync_not_run.set(sync_not_run.get() + 1);
                return if message.len() < MIN_FRAMED_LEN && *want == ["fail"] {
                    Ok(())
                } else {
                    Err("a message that no packets can carry, and that Kotlin does not mark as failed".into())
                };
            }
            Some(Err(error)) => outcome_word(error).to_string(),
            Some(Ok(answer)) => format!("{} {}", answer.pump_state().byte(), status_text(&answer.status())),
        },
        _ => return Err("unknown kind of line".into()),
    };
    same(&got, &want.join(" "))
}

#[test]
fn every_line_of_the_kotlin_status_vector_file_matches() {
    let not_run = Cell::new(0usize);
    let sync_not_run = Cell::new(0usize);
    check_file("P3", VECTORS, EXPECTED_COUNTS, |words| check_line(words, &not_run, &sync_not_run));
    assert_eq!(sync_not_run.get(), SYNC_LINES_NOT_RUN, "the number of sync lines with a message under 3 bytes");
    assert_eq!(not_run.get(), LINES_NOT_RUN, "the number of lines with a patch id that this crate cannot be given");
}
