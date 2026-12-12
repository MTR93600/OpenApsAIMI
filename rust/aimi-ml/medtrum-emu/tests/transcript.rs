// Medtrum patch emulator for tests - MTRDIAB
//! The transcript file of slice P6: every scenario of `common/scenarios.rs`, as the packets that
//! went over the link and the moments they went.
//!
//! This test writes nothing in a normal run: it plays the scenarios again and compares them with
//! the file in git. The Kotlin test `MedtrumEmuTranscriptTest` (`pump/medtrum`, commonTest)
//! replays the same file into the real Kotlin `MedtrumSession`: the session must write the `w`
//! packets, it gets the `i` and `n` lines, and its state must hold the `state` lines.
//!
//! To write the file again after a wanted change, run this test with the environment variable
//! `MEDTRUM_EMU_WRITE=1`. That run fails by design, so it can never be taken for a green run.
//! Then run it again without the variable, and run the Kotlin test.

mod common;

use common::scenarios;
use std::collections::BTreeMap;
use std::path::PathBuf;

const WRITE_VARIABLE: &str = "MEDTRUM_EMU_WRITE";

/// The number of lines of each kind. The same numbers are in `MedtrumEmuTranscriptTest.kt`.
const EXPECTED_COUNTS: &[(&str, usize)] = &[
    ("call", 174),
    ("differs", 9),
    ("i", 517),
    ("n", 1075),
    ("passed", 10),
    ("record", 35),
    ("refused", 3),
    ("scenario", 30),
    ("state", 91),
    ("t", 1471),
    ("w", 393),
    ("x", 1),
];

/// The number of `name=value` pairs in the `state` lines. The same number is in `MedtrumEmuTranscriptTest.kt`.
const EXPECTED_STATE_VALUES: usize = 371;

/// The number of `name=patch/driver` pairs in the `differs` lines. The same number is in
/// `MedtrumEmuTranscriptTest.kt`.
const EXPECTED_DIFFERENCES: usize = 32;

fn file_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../../pump/medtrum/src/commonTest/vectors/medtrum_emu_p6.txt")
}

fn counts(lines: &[String]) -> BTreeMap<String, usize> {
    let mut counts = BTreeMap::new();
    for line in lines.iter().filter(|line| !line.starts_with('#') && !line.trim().is_empty()) {
        *counts.entry(line.split(' ').next().unwrap_or("").to_string()).or_default() += 1;
    }
    counts
}

fn header(cases: &[String]) -> Vec<String> {
    let count_text: Vec<String> = counts(cases).iter().map(|(kind, count)| format!("{kind} {count}")).collect();
    let text = "\
# Medtrum patch emulator, slice P6: transcripts of whole scenarios. Shared by Rust and Kotlin.
#
# Written by the Rust test tests/transcript.rs of rust/aimi-ml/medtrum-emu: the driver core
# (medtrum-core) talks to the emulator (medtrum-emu), and every packet is written down. Do not
# edit by hand. To write it again, run that test with the environment variable
# MEDTRUM_EMU_WRITE=1; that run fails by design, run it again without the variable.
# Read by that Rust test and by the Kotlin test MedtrumEmuTranscriptTest (pump/medtrum,
# commonTest; JVM, Android host, iOS simulator), which replays every scenario into the real
# Kotlin MedtrumSession.
#
# The patch side of this file is an EMULATOR. No line was taken from a pump or from a person:
# the serial number 0x0A0B0C0D, the session token, the patch id 0x1234, the time 2026-01-01
# 00:00 UTC and every dose are made up. What the file proves: in these scenarios the Kotlin
# session and the Rust driver core write the same packets, each call gives the same result,
# both read the same history records, at each state line the named values of both states
# are the values of the emulated patch, and at each differs line both states hold the same
# value, which is not the one of the patch. Values that are not named in such a line are not
# compared. It proves nothing about a real patch.
#
# One line per event, in order. Bytes are hex.
#
# scenario <name> serial=<n> token=<n> start=<millis since 1970> tz=<minutes>
#     A new scenario: a new patch, a new driver state with this serial number and session
#     token, a clock that starts at <start> and tells the offset <tz> from UTC.
# t <millis>
#     The clock is now <start> + <millis>. The lines after it happen at that moment.
# call <operation> > <result>
#     The test calls the session. The w, i, n, x, refused, record and passed lines after it,
#     up to the next call, state or differs line of the same level, happen inside the call.
#     The operations:
#       connect, prime, activate <profile bytes>, user_settings,
#       temp_basal <rate steps> <minutes>, cancel_temp_basal, profile <profile bytes>,
#       clear_alarm <type>, resume, sync_records, deactivate   result true or false
#       bolus <steps>           result the name of the Kotlin BolusResult
#       stop_bolus              called by the test while a bolus call waits; result true or false
#       disconnect              no result
#       token <n>               the driver state gets another session token; no result
# w <packet>
#     The driver writes this packet. The Kotlin session must write these very bytes.
# i <packet>
#     The patch sends this packet of an answer.
# n <notification>
#     The patch sends this notification. A patch sends notifications on every link, also
#     before the driver wrote authorize.
# refused
#     The reader of the driver refused the notification of the line before. The Kotlin reader
#     must refuse it too.
# x
#     The link drops.
# record bolus start=<millis> asked=<steps> given=<steps>
# record basal seq=<n> type=<position> rate=<steps> start=<millis> end=<millis> reason=<position> given=<steps> percent=<n>
# record tdd time=<millis> total=<bits of a Float> basal=<bits of a Float>
#     One history record as the emulated patch holds it, written after the answer that carries
#     it. The record that the driver read must be this one. A basal that runs has no record:
#     its record is written when it ends.
# passed seq=<n> kind=<n>
#     The answer carried a history record of the kind 3, 10 or 12, which the reader passes
#     over. The Kotlin reader must hand on nothing for it.
# state <name>=<value>,...
#     What the emulated patch holds now; the state of the driver must hold the same. Only the
#     named values are compared. The names:
#       pump (state byte), patch (id), seq (newest sequence number), synced (the synced
#       sequence number must be the newest one), reservoir (steps), basal_type (position),
#       basal_rate (steps), basal_seq, basal_start (millis), tbr (0 or 1), bolus_done (0 or 1),
#       delivered (bolus steps), last_bolus (steps of the last bolus record, -1 for none),
#       tz (minutes), battery_a and battery_b (the two battery numbers), patch_start (millis),
#       age (the patch age that the patch tells, in seconds), suspend (millis), prime (prime progress),
#       alarms (the low 4 alarm flags), stop_seq and stop_patch (the answer of stop patch),
#       device (device type), sw (the three version numbers as one number)
#     For a basal value, 0 means that the patch runs no basal.
# differs <name>=<patch>/<driver>,...
#     The emulated patch holds the first value and the state of the driver holds the second
#     one. The Kotlin state must hold the second value too. The names are the ones of a state
#     line.
#";
    let mut lines: Vec<String> = text.lines().map(str::to_string).collect();
    lines.push(format!("# Lines: {} ({})", cases.len(), count_text.join(", ")));
    lines
}

fn file_lines() -> Vec<String> {
    let cases: Vec<String> = scenarios::all().into_iter().flat_map(|scenario| scenario().log).collect();
    let mut lines = header(&cases);
    lines.extend(cases);
    lines
}

#[test]
fn the_transcript_file_is_what_the_emulator_gives() {
    let now = file_lines();
    let path = file_path();
    if std::env::var(WRITE_VARIABLE).as_deref() == Ok("1") {
        std::fs::write(&path, now.join("\n") + "\n").expect("the transcript file can be written");
        panic!("{WRITE_VARIABLE} is set: {} was written again with {} lines. This run is not a check. Run the test again without the variable.", path.display(), now.len());
    }
    let text = std::fs::read_to_string(&path).unwrap_or_else(|why| panic!("no file {}: {why}. Run this test once with {WRITE_VARIABLE}=1.", path.display()));
    let locked: Vec<String> = text.lines().map(str::to_string).collect();
    let found = counts(&locked);
    println!("Medtrum emulator transcript: {} lines compared, {found:?}", found.values().sum::<usize>());
    let expected: BTreeMap<String, usize> = EXPECTED_COUNTS.iter().map(|&(kind, count)| (kind.to_string(), count)).collect();
    assert_eq!(found, expected, "the number of lines of each kind in the transcript file");
    let values: usize = locked.iter().filter_map(|line| line.strip_prefix("state ")).map(|line| line.split(',').count()).sum();
    let differences: usize = locked.iter().filter_map(|line| line.strip_prefix("differs ")).map(|line| line.split(',').count()).sum();
    println!("Medtrum emulator transcript: {values} state values, {differences} expected differences");
    assert_eq!(values, EXPECTED_STATE_VALUES, "the number of state values in the transcript file");
    assert_eq!(differences, EXPECTED_DIFFERENCES, "the number of expected differences in the transcript file");
    // A `refused` line tells about the notification of the line before it.
    for (line, next) in locked.iter().zip(locked.iter().skip(1)) {
        assert!(next != "refused" || line.starts_with("n "), "a 'refused' line follows its notification");
    }
    for (number, (file, now)) in locked.iter().zip(now.iter()).enumerate() {
        assert_eq!(file, now, "line {} of the transcript file is not what the emulator gives now", number + 1);
    }
    assert_eq!(locked.len(), now.len(), "the number of lines of the transcript file");
}

#[test]
fn a_scenario_gives_the_same_transcript_every_time() {
    for scenario in scenarios::all() {
        assert_eq!(scenario().log, scenario().log);
    }
}
