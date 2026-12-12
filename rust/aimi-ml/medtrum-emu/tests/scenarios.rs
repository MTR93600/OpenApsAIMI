// Medtrum patch emulator for tests - MTRDIAB
//! Whole scenarios: the driver core (`Link`, `State`, the commands, `ReadData`) talks to the
//! emulator. At the end the state of the driver must hold what the emulated patch holds, or the
//! scenario has a `differs` line for the value.
//!
//! What these tests show: the driver core and the emulator agree, in both directions, over
//! whole sequences, and the emulator does what its README says. What they do not show: that a
//! real patch behaves like the emulator. A test name that tells what "the emulator" does names a
//! rule that is a guess.

mod common;

use common::scenarios::{self, activated, activated_with, day_profile};
use common::{profile, Driver, Got, COMMAND_PATIENCE_MS};
use medtrum_core::{
    cancel_temp_basal, get_record, get_time, prime, set_bolus, set_temp_basal, stop_patch, Ack, AlarmState, AnswerError, BasalEndReason, BasalType,
    Effect, Minutes, PumpState, Record, RecordIndex, Request, Steps, StepsPerHour,
};
use medtrum_emu::{
    Config, Firmware, Out, Record as PatchRecord, Timing, EMU_ERROR_BAD_PARAMETER, EMU_ERROR_HISTORY_FULL, EMU_ERROR_NOT_AUTHORIZED,
    ERROR_WRONG_STATE,
};
use std::num::NonZeroU16;

/// No scenario may leave a notification that the state of the driver refused, but the ones
/// with a basal field of one byte, which are counted apart.
fn clean(driver: &Driver) {
    assert_eq!(driver.refused_notifications, 0, "the state refused a notification of the emulator");
}

fn ack(driver: &mut Driver, request: Request<Ack>) -> Got<()> {
    driver.exchange(request, 1_000, |_, expected, message| expected.decode(message).map(|_| ()))
}

fn quiet() -> Config {
    Config { timing: Timing::Quiet, ..Config::default() }
}

const WRONG_STATE: Got<()> = Got::Refused(AnswerError::PumpError { code: ERROR_WRONG_STATE });
const BAD_PARAMETER: Got<()> = Got::Refused(AnswerError::PumpError { code: EMU_ERROR_BAD_PARAMETER });

/// Every notification of the transcript of a driver: its moment, its state byte, its field
/// mask (0 when it has none) and its number of bytes.
fn notes(driver: &Driver) -> Vec<(u64, u8, u16, usize)> {
    let mut now = 0;
    let mut found = Vec::new();
    for line in &driver.log {
        if let Some(time) = line.strip_prefix("t ") {
            now = time.parse().expect("a time line");
        } else if let Some(text) = line.strip_prefix("n ") {
            let byte = |at: usize| u8::from_str_radix(text.get(2 * at..2 * at + 2).unwrap_or("00"), 16).expect("hex");
            found.push((now, byte(0), u16::from_le_bytes([byte(1), byte(2)]), text.len() / 2));
        }
    }
    found
}

fn masks(driver: &Driver) -> Vec<u16> {
    notes(driver).into_iter().map(|(_, _, mask, _)| mask).collect()
}

/// The lines of the transcript of a driver that start with `lead`.
fn lines<'a>(driver: &'a Driver, lead: &str) -> Vec<&'a str> {
    driver.log.iter().filter(|line| line.starts_with(lead)).map(String::as_str).collect()
}

fn basal_records(driver: &Driver) -> Vec<(u16, BasalType, u16, Option<BasalEndReason>)> {
    driver
        .records
        .iter()
        .filter_map(|answer| match answer.record() {
            Record::Basal(basal) => Some((basal.sequence(), basal.basal_type(), basal.rate_steps(), basal.end_reason())),
            _ => None,
        })
        .collect()
}

// ---- the scenarios of the transcript file ----

#[test]
fn a_new_patch_is_paired_primed_and_activated() {
    let driver = scenarios::pair_and_activate();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Active);
    assert_eq!(patch.patch_id(), Some(0x1234));
    assert_eq!(patch.session_token(), Some(common::TOKEN));
    assert_eq!(patch.settings().map(|settings| (settings.hourly_max_steps, settings.daily_max_steps)), Some((500, 1600)));
    assert_eq!(patch.settings().map(|settings| (settings.expiration, settings.alarm_setting)), Some((true, 6)));
    assert_eq!(patch.profile().bytes, day_profile().as_bytes());
    // The basal of the profile runs and is told with the number 1. Record 1 is what the
    // emulator puts there: a basal of the type "prime" that starts and ends at the activation.
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((1, 18, 1)));
    let start = patch.patch_start_seconds();
    assert_eq!(
        patch.records(),
        [PatchRecord::Basal { basal_type: 30, rate_steps: 0, start_seconds: start, end_seconds: start, end_reason: 0, delivered_steps: 0 }]
    );
    assert!(driver.state.patch_primed());
    assert_eq!((driver.state.device_type(), driver.state.sw_version()), (77, Some([1, 2, 3])));
    assert_eq!(driver.state.prime_progress(), 135, "the last progress that was told before the end");
    assert!(!driver.emu.link_up());
    assert_eq!(driver.verified_syncs, 1);
    assert!(driver.verified_notifications >= 2, "{} notifications were compared", driver.verified_notifications);
    // A patch that is not activated tells no status at the start of a link.
    assert_eq!(driver.log[2], "call connect > true");
    assert!(driver.log[3].starts_with("w "));
}

#[test]
fn a_clock_that_is_off_is_set_and_the_emulator_picks_the_rate_by_the_time_zone() {
    let driver = scenarios::set_time_on_connect();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.tz_offset_minutes(), 60);
    // The clock of the patch is the clock of the world again.
    assert_eq!(medtrum_core::pump_seconds_to_unix_millis(patch.pump_seconds()), patch.unix_millis() / 1000 * 1000);
    // 00:00 UTC is 01:00 on the patch, where the profile gives 26 steps and not 18.
    assert_eq!(patch.minute_of_day(), 60);
    assert_eq!(patch.basal().map(|basal| basal.rate_steps), Some(26));
}

#[test]
fn a_bolus_runs_to_its_end_with_progress() {
    let driver = scenarios::bolus_to_the_end();
    clean(&driver);
    assert_eq!(driver.bolus_records(), [(20, 20)]);
    assert_eq!(driver.emu.patch().bolus_steps_today(), 20);
    assert_eq!(driver.emu.patch().reservoir_steps(), 4000 - 20);
    // 9 progress notifications (every 2 steps) and one at the end, each compared with the patch.
    assert_eq!(driver.effects.iter().filter(|effect| **effect == Effect::BolusUpdate).count(), 10);
    assert_eq!(driver.verified_records, 1);
    // The progress has the bolus, the reservoir and the CGM field; the end adds the storage
    // field.
    let all = masks(&driver);
    assert_eq!(all.iter().filter(|mask| **mask == 0x1022).count(), 9);
    assert_eq!(all.iter().filter(|mask| **mask == 0x1122).count(), 1);
    assert!(!all.contains(&0x002a));
    // Two steps take 4 seconds, and the first progress comes 2 seconds after the command.
    let progress: Vec<u64> = notes(&driver).into_iter().filter(|note| note.2 == 0x1022).map(|note| note.0).collect();
    let command = progress[0] - 2_000;
    assert!(driver.log.contains(&format!("t {command}")), "the command of the bolus was written 2 seconds before the first progress");
    assert!(progress.windows(2).all(|pair| pair[1] - pair[0] == 4_000), "{progress:?}");
    // The bolus is record 2: the number that the answer of set bolus told.
    assert_eq!(driver.emu.patch().records()[1], PatchRecord::Bolus { start_seconds: driver.emu.patch().patch_start_seconds(), amount_steps: 20, delivered_steps: 20 });
}

#[test]
fn the_emulator_ends_a_stopped_bolus_with_what_was_given() {
    let driver = scenarios::bolus_stopped();
    clean(&driver);
    // 2 steps after 2 seconds and one more every 2 seconds: 16 steps in 30 seconds.
    assert_eq!(driver.bolus_records(), [(40, 16)]);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 16));
    assert_eq!(driver.emu.patch().reservoir_steps(), 4000 - 16);
}

#[test]
fn the_end_of_a_bolus_can_come_without_the_storage_field() {
    let driver = scenarios::bolus_end_with_storage_later();
    clean(&driver);
    assert_eq!(driver.bolus_records(), [(7, 7)]);
    // An odd bolus: progress at 2, 4 and 6 steps, and the end one step later.
    assert_eq!(driver.effects.iter().filter(|effect| **effect == Effect::BolusUpdate).count(), 4);
    let all = notes(&driver);
    assert!(!all.iter().any(|note| note.2 == 0x1122));
    let end = all.iter().position(|note| note.2 == 0x002a).expect("the end with the bolus, the basal and the reservoir");
    let last_progress = all.iter().rposition(|note| note.2 == 0x1022).expect("a progress");
    assert_eq!(all[end].0 - all[last_progress].0, 2_000, "the last step of an odd bolus");
    // The storage field follows 1.2 seconds later, with the CGM field.
    let storage = all.iter().skip(end).find(|note| note.2 == 0x1100).expect("the storage field after the end");
    assert_eq!(storage.0 - all[end].0, 1_200);
}

#[test]
fn a_temp_basal_ends_by_itself_and_the_patch_tells_the_basal_of_the_profile() {
    let driver = scenarios::temp_basal_ends_by_itself();
    clean(&driver);
    let patch = driver.emu.patch();
    let start = patch.patch_start_seconds();
    // Record 2 is the basal of the profile that the temporary basal ended. Record 3 is the
    // temporary basal: 27 steps an hour for 30 minutes is 13.5 steps, so 13. The basal that
    // runs now has no record.
    assert_eq!(patch.sequence(), 3);
    assert_eq!(patch.records()[1], PatchRecord::Basal { basal_type: 1, rate_steps: 18, start_seconds: start, end_seconds: start, end_reason: 0, delivered_steps: 0 });
    assert_eq!(
        patch.records()[2],
        PatchRecord::Basal { basal_type: 6, rate_steps: 27, start_seconds: start, end_seconds: start + 1800, end_reason: 0, delivered_steps: 13 }
    );
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence, basal.start_seconds)), Some((1, 18, 3, start + 1800)));
    assert_eq!(basal_records(&driver), [(2, BasalType::Standard, 18, Some(BasalEndReason::Success)), (3, BasalType::AbsoluteTemp, 27, Some(BasalEndReason::Success))]);
    assert_eq!(driver.verified_records, 2);
    // The patch told the end with the basal and the storage field, at the moment of the end.
    let told: Vec<_> = notes(&driver).into_iter().filter(|note| note.2 == 0x0108).collect();
    assert_eq!(told.len(), 1);
    let set_at: u64 = notes(&driver).into_iter().find(|note| note.2 == 0x1100).expect("the storage field after set temp basal").0 - 200;
    assert_eq!(told[0].0, set_at + 30 * 60_000);
}

#[test]
fn a_temp_basal_that_ended_with_the_link_down_is_seen_on_the_next_link() {
    let driver = scenarios::temp_basal_ends_with_the_link_down();
    clean(&driver);
    assert_eq!(driver.emu.notifications_lost(), 2, "the storage field after the command and the end of the temporary basal were not heard");
    assert!(!masks(&driver).contains(&0x0108));
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.basal_type, basal.sequence)), Some((1, 3)));
    assert_eq!(basal_records(&driver).last(), Some(&(3, BasalType::AbsoluteTemp, 27, Some(BasalEndReason::Success))));
}

#[test]
fn a_temp_basal_is_replaced_and_cancelled() {
    let driver = scenarios::temp_basal_replaced_and_cancelled();
    clean(&driver);
    // Each basal command ends one basal, and that basal gets the next record: the basal of
    // the profile 2, the temporary basal 3 (the cancel before the second one), the basal of
    // the profile 4, the second temporary basal 5.
    let patch = driver.emu.patch();
    assert_eq!(patch.sequence(), 5);
    assert!(!patch.temp_basal_runs());
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.sequence)), Some((1, 5)));
    assert_eq!(
        basal_records(&driver),
        [
            (2, BasalType::Standard, 18, Some(BasalEndReason::Success)),
            (3, BasalType::AbsoluteTemp, 27, Some(BasalEndReason::Success)),
            (4, BasalType::Standard, 18, Some(BasalEndReason::Success)),
            (5, BasalType::AbsoluteTemp, 0, Some(BasalEndReason::Success)),
        ]
    );
    // The start of each basal record is the end of the one before.
    let ends: Vec<(u32, u32)> = patch
        .records()
        .iter()
        .filter_map(|record| match record {
            PatchRecord::Basal { start_seconds, end_seconds, .. } => Some((*start_seconds, *end_seconds)),
            _ => None,
        })
        .collect();
    assert!(ends.windows(2).all(|pair| pair[0].1 == pair[1].0), "{ends:?}");
    // The storage field follows a basal command once: after the first set temp basal, and
    // after the last of the three commands that came in a row.
    assert_eq!(masks(&driver).iter().filter(|mask| **mask == 0x1100).count(), 2);
}

#[test]
fn the_emulator_cuts_the_basal_of_the_profile_at_the_full_hour() {
    let driver = scenarios::basal_split_at_the_full_hour();
    clean(&driver);
    let patch = driver.emu.patch();
    let start = patch.patch_start_seconds();
    let hour = (start / 3600 + 1) * 3600;
    // The rate does not change, and still one basal ends and one starts.
    assert_eq!(patch.records()[1], PatchRecord::Basal { basal_type: 1, rate_steps: 18, start_seconds: start, end_seconds: hour, end_reason: 0, delivered_steps: 17 });
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence, basal.start_seconds)), Some((1, 18, 2, hour)));
    assert_eq!(masks(&driver).iter().filter(|mask| **mask == 0x0108).count(), 1);
    assert_eq!(basal_records(&driver), [(2, BasalType::Standard, 18, Some(BasalEndReason::Success))]);
}

#[test]
fn a_new_profile_runs_after_the_temp_basal_was_cancelled() {
    let driver = scenarios::profile_change();
    clean(&driver);
    assert_eq!(driver.emu.patch().profile().entries, [(0, 23), (690, 29)]);
    assert_eq!(driver.state.basal_profile().as_bytes(), profile(&[(0, 23), (690, 29)]).as_bytes());
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((1, 23, 4)));
}

#[test]
fn the_emulator_suspends_with_the_hourly_reason_and_is_resumed() {
    let driver = scenarios::suspend_and_resume();
    clean(&driver);
    assert_eq!(driver.refused_shapes, 1, "the notification of the suspend");
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Active);
    assert_eq!(patch.suspend_seconds(), None, "a patch that runs again is not suspended");
    assert!(driver.state.suspend_time().get() > 0);
    // Record 3 is the temporary basal that the suspend ended. No basal ran while the patch was
    // suspended, so the resume wrote no record.
    assert_eq!(basal_records(&driver), [(2, BasalType::Standard, 18, Some(BasalEndReason::Success)), (3, BasalType::AbsoluteTemp, 27, Some(BasalEndReason::SuspendMoreThanMaxPerHour))]);
    assert_eq!(patch.sequence(), 3);
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((1, 18, 3)));
    // The notification of the suspend: the suspend time, a basal field of one byte, the
    // reservoir, the storage field, the alarm field and the auto status, in 20 bytes.
    assert!(notes(&driver).contains(&(driver_time_of(&driver, "refused"), 67, 0x4329, 20)));
    // The driver core takes a suspend from the end reason of record 3, as the Kotlin reader does.
    assert!(driver.effects.iter().any(|effect| matches!(effect, Effect::BasalStatus(sync) if sync.basal_type == BasalType::SuspendMoreThanMaxPerHour)));
    assert_eq!(driver.verified_syncs, 2);
}

/// The moment of the first line `what` in the transcript of a driver.
fn driver_time_of(driver: &Driver, what: &str) -> u64 {
    let at = driver.log.iter().position(|line| line == what).unwrap_or_else(|| panic!("no line '{what}'"));
    driver.log[..at].iter().rev().find_map(|line| line.strip_prefix("t ")).expect("a time line").parse().expect("a time")
}

#[test]
fn an_occlusion_in_a_temp_basal_has_the_shapes_of_the_field_logs() {
    let driver = scenarios::occlusion_in_a_temp_basal();
    clean(&driver);
    assert_eq!(driver.refused_shapes, 2, "the notification of the fault, and the same one on the next link");
    let patch = driver.emu.patch();
    let start = patch.patch_start_seconds();
    assert_eq!(patch.pump_state(), PumpState::Occlusion);
    assert_eq!(patch.basal(), None, "no basal starts after the fault");
    assert_eq!(patch.alarm_flags(), 0x40);
    // The temporary basal ends with the reason 7, then the record of kind 10 of this firmware,
    // then the alarm record.
    assert_eq!(
        patch.records()[2..],
        [
            PatchRecord::Basal { basal_type: 6, rate_steps: 27, start_seconds: start, end_seconds: start + 600, end_reason: 7, delivered_steps: 4 },
            PatchRecord::Other { kind: 10 },
            PatchRecord::Other { kind: 3 },
        ]
    );
    // The notification of the fault (19 bytes, a basal field of one byte) and then the alarm.
    let at = driver_time_of(&driver, "refused");
    let told: Vec<_> = notes(&driver).into_iter().filter(|note| note.0 == at).collect();
    assert_eq!(told, [(at, 96, 0x1328, 19), (at, 96, 0x5200, 14)]);
    // The two commands that the driver sent after it were answered with the code 8.
    let refusals = lines(&driver, "i 0719").into_iter().filter(|line| &line[10..14] == "0800").count();
    assert_eq!(refusals, 2);
    assert_eq!(lines(&driver, "passed "), ["passed seq=4 kind=10", "passed seq=5 kind=3"]);
    assert_eq!(basal_records(&driver).last(), Some(&(3, BasalType::AbsoluteTemp, 27, Some(BasalEndReason::StopOcclusion))));
    assert_eq!(driver.verified_syncs, 2, "an active patch, and a patch in the fault state");
}

#[test]
fn the_records_of_a_gap_are_read_after_a_new_connect() {
    let driver = scenarios::record_sync_after_a_gap();
    clean(&driver);
    assert_eq!(driver.emu.notifications_lost(), 3, "the storage field after the command, the end of the temporary basal and the daily total were not heard");
    assert_eq!(driver.records.len(), 4, "bolus, basal of the profile, temporary basal, daily total");
    assert_eq!(driver.verified_records, 4);
    let Record::Tdd(total) = driver.records[3].record() else {
        panic!("the last record is the daily total");
    };
    assert!((total.bolus_tdd() - 0.5).abs() < 1e-4, "10 bolus steps");
    assert!(total.basal_tdd() > 0.0);
    // The patch age is the time since the patch start and 300 seconds more.
    let patch = driver.emu.patch();
    assert_eq!(patch.patch_age(), patch.pump_seconds() - patch.patch_start_seconds() + 300);
    let read_at = patch.pump_seconds() - patch.patch_start_seconds();
    assert!((read_at - 5..=read_at).contains(&(driver.state.patch_age() - 300)), "the age that the driver read: {}", driver.state.patch_age());
}

#[test]
fn records_of_the_kinds_3_10_and_12_are_passed_over() {
    let driver = scenarios::records_of_other_kinds();
    clean(&driver);
    assert_eq!(lines(&driver, "passed "), ["passed seq=2 kind=12", "passed seq=3 kind=3", "passed seq=4 kind=10", "passed seq=6 kind=12"]);
    assert_eq!(driver.bolus_records(), [(4, 4)]);
    assert_eq!(basal_records(&driver), [(7, BasalType::Standard, 18, Some(BasalEndReason::Success))]);
    assert_eq!(driver.verified_records, 6);
    assert_eq!(driver.records.iter().filter(|answer| matches!(answer.record(), Record::NotRead)).count(), 4);
}

#[test]
fn the_records_of_each_firmware_are_read() {
    // (bolus, basal, alarm, kind 12) data bytes, and the field bytes of the answer of authorize.
    for (firmware, lengths, authorize) in [(Firmware::Old, [28, 16, 16, 12], 7), (Firmware::Middle, [32, 20, 20, 16], 7), (Firmware::New, [32, 20, 20, 16], 9)] {
        let mut driver = match firmware {
            Firmware::Old => scenarios::records_of_the_old_firmware(),
            Firmware::New => scenarios::records_of_the_new_firmware(),
            Firmware::Middle => {
                let mut driver = activated("records_of_the_middle_firmware");
                assert_eq!(driver.bolus(4, None), "DELIVERED");
                assert!(driver.temp_basal(27, 30));
                for kind in [12, 3] {
                    let events = driver.emu.write_other_record(kind);
                    driver.happened(events);
                }
                assert!(driver.sync_records());
                driver
            }
        };
        clean(&driver);
        for (kind, length) in [1u8, 2, 3, 12].into_iter().zip(lengths) {
            assert_eq!(firmware.record_len(kind), Some(length), "{firmware:?}, kind {kind}");
            assert!(driver.records.iter().any(|answer| answer.record_type() == kind), "{firmware:?}: a record of kind {kind} was read");
        }
        assert_eq!(firmware.record_len(10), Some(24));
        assert_eq!(firmware.record_len(9), Some(68));
        assert_eq!(firmware.authorize_len(), authorize);
        // The answer of authorize is the first answer of the transcript: 4 header bytes, the
        // response code, the fields, the checksum and a 0.
        let first = lines(&driver, "i ")[0];
        assert_eq!((first.len() - 2) / 2, 4 + 2 + authorize + 2, "{firmware:?}: {first}");
        assert_eq!(driver.bolus_records(), [(4, 4)]);
        // A basal command still works after it.
        assert!(driver.temp_basal(10, 30));
        driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    }
}

#[test]
fn an_active_patch_tells_its_status_before_authorize() {
    let driver = scenarios::status_before_authorize();
    clean(&driver);
    let connect = driver.log.iter().rposition(|line| line == "call connect > true").expect("the second connect");
    // The basal, the reservoir and the auto status, and then the first packet of authorize.
    assert!(driver.log[connect + 1].starts_with("n 202840"), "{}", driver.log[connect + 1]);
    assert!(driver.log[connect + 2].starts_with("w 0e05"), "{}", driver.log[connect + 2]);
}

#[test]
fn a_regular_notification_comes_between_two_packets_of_an_answer() {
    let driver = scenarios::regular_notification_in_an_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().notifications_in_answers, 0, "no failure switch was used");
    let call = driver.log.iter().position(|line| line.starts_with("call sync_records")).expect("the record sync");
    let inside: Vec<&str> = driver.log[call..].iter().filter(|line| !line.starts_with("t ")).map(|line| &line[..1]).collect();
    // The command, the first packet, the notification, the other packets, the record.
    assert_eq!(inside[..7], ["c", "w", "i", "n", "i", "i", "i"], "{:?}", &driver.log[call..]);
    assert_eq!(driver.bolus_records(), [(6, 6)]);
}

#[test]
fn a_patch_is_stopped_after_its_records_were_read() {
    let mut driver = scenarios::deactivate();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Stopped);
    // The cancel wrote record 3 (the temporary basal). The stop wrote record 4: the basal of
    // the profile, with the end reason "discard". No basal runs after the stop.
    assert_eq!(driver.state.last_stop_sequence().get(), 4);
    assert_eq!(driver.state.last_stop_patch_id(), 0x1234);
    assert!(!driver.state.patch_primed());
    assert!(matches!(patch.records()[3], PatchRecord::Basal { basal_type: 1, end_reason: 20, .. }));
    assert_eq!(patch.basal(), None);
    let read = driver.exchange(driver.state.get_record(RecordIndex::new(4)), 5_000, |driver, expected, message| {
        let answer = expected.decode(message)?;
        driver.verify_record(&answer, message.as_bytes());
        Ok(answer)
    });
    let Got::Answer(answer) = read else {
        panic!("record 4 can be read after the stop: {read:?}");
    };
    let Record::Basal(ended) = answer.record() else {
        panic!("record 4 is a basal record");
    };
    assert_eq!(ended.end_reason(), Some(BasalEndReason::StopDiscard));
    // A patch that is stopped stays stopped, and takes no second stop.
    let again = driver.exchange(stop_patch(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(again, WRONG_STATE);
}

#[test]
fn the_emulator_takes_a_stop_before_the_activation() {
    let driver = scenarios::stop_before_activation();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!((patch.pump_state(), patch.patch_id(), patch.sequence()), (PumpState::Stopped, None, 0));
    assert_eq!((driver.state.last_stop_sequence().get(), driver.state.last_stop_patch_id()), (0, 0));

    // While it primes: priming ends there, and the patch does not go on to "primed".
    let mut driver = Driver::new("stop_while_priming", Config::default(), 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(3_000);
    assert!(driver.emu.patch().is_priming());
    assert!(driver.deactivate());
    assert!(!driver.emu.patch().is_priming());
    driver.wait(20_000);
    driver.check(&["pump", "stop_seq", "stop_patch"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Stopped);
    // A stopped patch takes no prime.
    assert_eq!(ack(&mut driver, prime()), WRONG_STATE);
    clean(&driver);

    // A filled patch that was never primed: the driver does not send stop there, and the
    // emulator refuses it.
    let mut driver = Driver::new("stop_while_filled", Config::default(), 0);
    assert!(driver.connect());
    assert!(!driver.deactivate());
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Filled);
}

#[test]
fn the_emulator_takes_a_stop_while_it_tells_ejecting() {
    let config = Config { eject_millis: 5_000, ..Config::default() };
    let mut driver = Driver::new("stop_while_ejecting", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Ejecting);
    assert!(driver.deactivate());
    driver.wait(10_000);
    driver.check(&["pump", "seq", "stop_seq", "stop_patch"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Stopped, "the patch does not become active after the stop");
    clean(&driver);
}

#[test]
fn every_failure_switch_fires_and_the_state_ends_at_the_truth() {
    let driver = scenarios::wait_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().waits_sent, 1);

    let driver = scenarios::late_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().answers_late, 1);
    // Connect 250 ms, prime 50 ms, 11 seconds, activate 50 ms, and the late answer.
    assert_eq!(driver.now_ms(), 11_350 + 50 + 5_000);

    let driver = scenarios::lost_bolus_ack();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().bolus_acks_lost, 1);
    assert_eq!(driver.bolus_records(), [(10, 10)], "the bolus whose answer was lost was given in full");

    let driver = scenarios::dropped_write();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().writes_dropped, 1);

    let driver = scenarios::corrupt_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().answers_corrupted, 1);
    assert!(driver.emu.patch().temp_basal_runs(), "the patch did what the driver could not read");

    let driver = scenarios::link_drop_in_record_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().links_dropped, 1);
    assert_eq!(driver.bolus_records(), [(10, 10)]);

    let driver = scenarios::notification_in_an_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().notifications_in_answers, 1);
    assert_eq!(driver.bolus_records(), [(6, 6)]);

    let driver = scenarios::repeated_notification();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().notifications_repeated, 1);

    let driver = scenarios::wrong_token();
    clean(&driver);
}

#[test]
fn a_new_connect_in_a_bolus_reads_a_bolus_that_is_not_done() {
    let driver = scenarios::reconnect_in_a_bolus();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().bolus_acks_lost, 1);
    assert_eq!(driver.bolus_records(), [(60, 60)]);
    // The answer of synchronize in the middle of the bolus told "not done, 31 steps" (60
    // seconds after the command): the driver core handed a bolus update with these values on.
    let scenario = driver.log.join("\n");
    assert!(scenario.contains("state pump=32,delivered=31,bolus_done=0,seq=1,reservoir=3969"), "{scenario}");
    assert!(scenario.contains("state pump=32,delivered=60,bolus_done=1,seq=2,reservoir=3940"), "{scenario}");
    assert_eq!(driver.verified_syncs, 2);
}

// ---- scenarios that only the Rust side plays ----

#[test]
fn a_link_lost_in_a_bolus_is_made_again_and_the_bolus_is_followed_to_its_end() {
    let mut driver = activated("link_lost_in_a_bolus");
    assert_eq!(driver.bolus_with_link_loss(40, 20_000), "DELIVERED");
    clean(&driver);
    assert!(driver.connected);
    // The handshake in the middle of the bolus read a status of a bolus that runs.
    assert_eq!(driver.verified_syncs, 2);
    assert!(driver.emu.notifications_lost() >= 3, "the progress while the link was down was not heard");
    driver.check(&["pump", "delivered", "bolus_done", "seq"]);
    assert!(driver.sync_records());
    assert_eq!(driver.bolus_records(), [(40, 40)]);
}

#[test]
fn a_dropped_answer_leaves_the_patch_changed_and_a_new_connect_tells_it() {
    let mut driver = activated("dropped_answer");
    driver.emu.faults().drop_next_answer();
    assert!(!driver.temp_basal(27, 30));
    assert!(!driver.connected, "the driver dropped the link after {COMMAND_PATIENCE_MS} ms");
    assert!(driver.emu.patch().temp_basal_runs());
    assert!(!driver.state.temp_basal_in_progress(), "the driver does not know yet");
    assert!(driver.connect());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    clean(&driver);
}

#[test]
fn a_bolus_whose_answer_was_lost_is_read_back_after_the_patch_was_out_of_range() {
    let mut driver = activated("out_of_range_in_bolus");
    assert!(driver.temp_basal(27, 30));
    // First a bolus that the driver follows to its end.
    assert_eq!(driver.bolus(4, None), "DELIVERED");
    // A second bolus, and the patch goes out of range while it runs.
    driver.emu.faults().lose_bolus_ack();
    assert_eq!(driver.bolus(6, None), "SEND_FAILED");
    assert!(!driver.emu.set_out_of_range(true), "the driver had dropped the link already");
    assert!(!driver.connect());
    driver.wait(60_000);
    driver.emu.set_out_of_range(false);
    assert!(driver.connect());
    driver.check(&["pump", "delivered", "bolus_done", "seq", "tbr"]);
    assert!(driver.sync_records());
    assert_eq!(driver.bolus_records(), [(4, 4), (6, 6)]);
    driver.check(&["synced", "last_bolus"]);
    clean(&driver);
}

#[test]
fn a_patch_that_goes_out_of_range_is_silent() {
    let mut driver = activated("out_of_range");
    assert!(driver.emu.set_out_of_range(true), "a link was up and it ended");
    assert!(!driver.emu.link_up());
    // The emulator tells nothing: the packets of the driver reach nothing and are counted.
    let before = driver.emu.patch().commands();
    assert_eq!(driver.emu.write(&[5, 11, 0, 0, 0x8d, 0]), []);
    assert_eq!(driver.emu.write(&[1, 2, 3]), []);
    assert_eq!(driver.emu.writes_without_link(), 2);
    assert_eq!(driver.emu.patch().commands(), before);
    assert_eq!(driver.emu.advance(600_000), [], "no notification without a link");
    driver.connected = false;
    assert!(!driver.connect());
    driver.emu.set_out_of_range(false);
    assert!(driver.connect());
    clean(&driver);

    let mut driver = Driver::new("never_in_range", Config::default(), 0);
    assert!(!driver.emu.set_out_of_range(true), "no link was up");
    assert!(!driver.connect());
    assert!(!driver.prime());
    assert_eq!(driver.emu.patch().commands(), 0);
}

#[test]
fn a_connect_can_fail_once() {
    let mut driver = Driver::new("connect_fails_once", Config::default(), 0);
    driver.emu.faults().fail_next_connects(1);
    assert!(!driver.connect());
    assert_eq!(driver.emu.faults_fired().connects_failed, 1);
    assert!(driver.connect());
    driver.check(&["pump"]);
}

#[test]
fn the_emulator_refuses_a_command_on_a_link_that_is_not_authorized() {
    let mut driver = Driver::new("not_authorized", Config::default(), 0);
    assert!(driver.emu.connect());
    let got = driver.exchange(get_time(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(got, Got::Refused(AnswerError::PumpError { code: EMU_ERROR_NOT_AUTHORIZED }));
    assert_eq!(driver.emu.patch().commands(), 1);
}

#[test]
fn notifications_come_on_a_link_that_did_not_subscribe() {
    let mut driver = Driver::new("not_subscribed", Config::default(), 0);
    assert!(driver.emu.connect());
    let authorize = driver.state.authorize();
    assert!(driver.exchange(authorize, 1_000, |_, expected, message| expected.decode(message).map(|_| ())).is_answer());
    assert!(ack(&mut driver, prime()).is_answer());
    driver.wait(12_000);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Primed);
    // The start of priming, nine steps of progress, the end, and one regular notification.
    assert_eq!(driver.notifications, 12);
    assert_eq!(driver.emu.notifications_lost(), 0);
    assert_eq!(driver.state.pump_state(), PumpState::Primed);

    // And on a link that is not even authorized: the regular ones, every 8 seconds and at
    // each minute of the pump clock.
    let mut driver = Driver::new("not_authorized_and_listening", Config::default(), 0);
    assert!(driver.emu.connect());
    driver.wait(60_000);
    let all = notes(&driver);
    let regular: Vec<u64> = all.iter().filter(|note| note.2 == 0x1000).map(|note| note.0).collect();
    assert_eq!(regular, [8_000, 16_000, 24_000, 32_000, 40_000, 48_000, 56_000]);
    assert_eq!(all.iter().filter(|note| note.2 == 0x5000).map(|note| note.0).collect::<Vec<_>>(), [60_000]);
    // The CGM field alone has 8 bytes, and with the auto status 10.
    assert!(all.iter().all(|note| note.3 == if note.2 == 0x1000 { 8 } else { 10 }));
}

#[test]
fn the_minute_notification_follows_the_clock_of_the_patch() {
    // The clock of the patch is 20 seconds ahead, and nothing sets it: this link is not the
    // handshake of a driver.
    let config = Config { pump_clock_error_seconds: 20, ..Config::default() };
    let mut driver = Driver::new("minute_of_the_patch", config, 0);
    assert!(driver.emu.connect());
    driver.wait(130_000);
    let minutes: Vec<u64> = notes(&driver).iter().filter(|note| note.2 == 0x5000).map(|note| note.0).collect();
    assert_eq!(minutes, [40_000, 100_000]);
    // A second link counts its 8 seconds from its own start.
    driver.emu.disconnect();
    driver.wait(3_000);
    assert!(driver.emu.connect());
    let before = notes(&driver).len();
    driver.wait(10_000);
    assert_eq!(notes(&driver)[before..], [(141_000, 2, 0x1000, 8)]);
}

#[test]
fn with_the_quiet_timing_an_answer_comes_at_once_and_nothing_comes_by_itself() {
    let mut driver = activated_with("quiet", quiet());
    assert_eq!(driver.now_ms(), 11_000, "no command took any time");
    assert!(driver.temp_basal(27, 30));
    driver.disconnect();
    assert!(driver.connect());
    driver.wait(5 * 60_000);
    // No status at the start of the link, no regular notification; the storage field after
    // the basal command still comes, since something changed.
    assert_eq!(masks(&driver).into_iter().filter(|mask| matches!(mask, 0x1000 | 0x5000 | 0x4028)).count(), 0);
    assert_eq!(masks(&driver).into_iter().filter(|mask| *mask == 0x1100).count(), 1);
    assert_eq!(driver.bolus(4, None), "DELIVERED");
    assert!(driver.sync_records());
    clean(&driver);
}

#[test]
fn with_the_field_timing_an_answer_takes_a_moment_and_some_record_answers_are_slow() {
    let mut driver = activated("field_timing");
    assert_eq!(driver.now_ms(), 11_350, "5 commands of the handshake, prime and activate, 50 ms each");
    assert_eq!(driver.bolus(4, None), "DELIVERED");
    assert!(driver.temp_basal(27, 30));
    // Record 2 (the bolus) has an even number: 1200 ms to the first packet and 300 ms between
    // two packets. Record 3 comes after 50 ms, whole.
    let before = driver.now_ms();
    assert!(driver.sync_records());
    let call = driver.log.iter().rposition(|line| line.starts_with("call sync_records")).expect("the record sync");
    let mut now = before;
    let mut packets = Vec::new();
    for line in &driver.log[call..] {
        if let Some(time) = line.strip_prefix("t ") {
            now = time.parse().expect("a time");
        } else if line.starts_with("i ") {
            packets.push(now - before);
        }
    }
    assert_eq!(packets, [1_200, 1_500, 1_800, 2_100, 2_150, 2_150, 2_150]);
    clean(&driver);
}

#[test]
fn the_answer_of_set_bolus_tells_the_number_of_the_record_to_come() {
    let mut driver = activated("bolus_answer");
    assert!(driver.temp_basal(27, 30));
    let before = driver.emu.patch().sequence();
    let at = driver.emu.patch().pump_seconds();
    assert!(ack(&mut driver, set_bolus(Steps::new(6)).unwrap()).is_answer());
    // 4 header bytes, the response code, and 8 field bytes: the number, the patch id, the start.
    let answer = driver.last_answer.clone();
    assert_eq!(answer.len(), 4 + 2 + 8 + 1);
    assert_eq!(u16::from_le_bytes([answer[6], answer[7]]), before + 1);
    assert_eq!(u16::from_le_bytes([answer[8], answer[9]]), 0x1234);
    assert_eq!(u32::from_le_bytes([answer[10], answer[11], answer[12], answer[13]]), at);
    assert_eq!(driver.emu.patch().bolus().map(|bolus| bolus.told_sequence), Some(before + 1));
    // The storage field does not move while the bolus runs.
    driver.wait(5_000);
    assert_eq!(driver.emu.patch().sequence(), before);
    driver.wait(10_000);
    assert_eq!(driver.emu.patch().sequence(), before + 1);
    assert_eq!(driver.emu.patch().records()[usize::from(before)], PatchRecord::Bolus { start_seconds: at, amount_steps: 6, delivered_steps: 6 });
    clean(&driver);
}

#[test]
fn in_the_emulator_a_record_written_in_a_bolus_moves_the_number_of_the_bolus() {
    let mut driver = activated("record_in_a_bolus");
    assert!(ack(&mut driver, set_bolus(Steps::new(6)).unwrap()).is_answer());
    let told = driver.emu.patch().bolus().map(|bolus| bolus.told_sequence);
    assert_eq!(told, Some(2));
    // The temporary basal ends the basal of the profile, which gets record 2.
    assert!(driver.temp_basal(27, 30));
    driver.wait(15_000);
    assert!(matches!(driver.emu.patch().records()[1], PatchRecord::Basal { .. }));
    assert!(matches!(driver.emu.patch().records()[2], PatchRecord::Bolus { delivered_steps: 6, .. }));
    assert!(driver.sync_records());
    assert_eq!(driver.bolus_records(), [(6, 6)]);
    clean(&driver);
}

#[test]
fn the_storage_field_follows_a_basal_command() {
    let mut driver = activated("storage_after_basal");
    let command = driver.now_ms();
    assert!(driver.temp_basal(27, 30));
    assert_eq!(driver.now_ms(), command + 50, "the answer");
    assert!(!masks(&driver).contains(&0x1100));
    driver.wait(150);
    // The storage field and the CGM field, 200 ms after the command.
    assert_eq!(notes(&driver).last(), Some(&(command + 200, 32, 0x1100, 12)));
    // After a cancel too, and once.
    assert!(driver.cancel_temp_basal());
    driver.wait(1_000);
    assert_eq!(masks(&driver).iter().filter(|mask| **mask == 0x1100).count(), 2);
    // A cancel with no temporary basal changes nothing, and no notification follows.
    assert!(driver.cancel_temp_basal());
    driver.wait(1_000);
    assert_eq!(masks(&driver).iter().filter(|mask| **mask == 0x1100).count(), 2);
    clean(&driver);
}

#[test]
fn the_one_error_code_of_the_field_logs_is_8() {
    for firmware in Firmware::ALL {
        let mut driver = activated_with("code_8", Config { firmware, ..Config::default() });
        assert!(driver.temp_basal(27, 30));
        let events = driver.emu.fault(PumpState::Occlusion);
        driver.happened(events);
        let got = driver.exchange(cancel_temp_basal(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
        assert_eq!(got, Got::Refused(AnswerError::PumpError { code: 8 }));
        // The answer has no fields: 4 header bytes, the code, and the checksum.
        assert_eq!(driver.last_answer.len(), 7);
        // The record of kind 10 is written by one firmware only.
        let kinds: Vec<u8> = driver
            .emu
            .patch()
            .records()
            .iter()
            .filter_map(|record| match record {
                PatchRecord::Other { kind } => Some(*kind),
                _ => None,
            })
            .collect();
        assert_eq!(kinds, if firmware == Firmware::Middle { vec![10, 3] } else { vec![3] }, "{firmware:?}");
        assert_eq!(driver.refused_shapes, 1);
        clean(&driver);
    }
}

#[test]
fn a_temp_basal_runs_across_the_full_hour_in_one_piece() {
    let mut driver = activated_with("temp_across_the_hour", quiet());
    driver.wait(50 * 60_000 - driver.now_ms());
    assert!(driver.temp_basal(27, 30));
    driver.wait(25 * 60_000);
    // 01:15: the temporary basal runs since 00:50, and the hour wrote no record.
    assert_eq!(driver.emu.patch().sequence(), 2);
    assert!(driver.emu.patch().temp_basal_runs());
    driver.wait(10 * 60_000);
    // It ended at 01:20. The basal of the profile runs since then, and is cut at 02:00.
    assert_eq!(driver.emu.patch().sequence(), 3);
    driver.wait(40 * 60_000);
    assert_eq!(driver.emu.patch().sequence(), 4);
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    clean(&driver);
}

#[test]
fn the_emulator_refuses_a_command_that_does_not_fit_the_state() {
    // A filled patch that is not primed: no bolus, no activate, no stop, no settings.
    let mut driver = Driver::new("wrong_state", Config::default(), 0);
    assert!(driver.connect());
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()), WRONG_STATE);
    assert!(!driver.activate(&day_profile()));
    assert_eq!(driver.exchange(stop_patch(), 1_000, |_, expected, message| expected.decode(message).map(|_| ())), WRONG_STATE);
    assert!(!driver.user_settings(), "no settings before the activation");
    assert_eq!(driver.emu.patch().settings(), None);
    assert!(!driver.resume());
    assert!(driver.prime());
    assert!(!driver.prime(), "a patch that primes is not primed again");
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Priming);

    // An active patch: one bolus at a time, and never more than the reservoir holds.
    let mut driver = activated("wrong_state_active");
    assert!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()).is_answer());
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()), WRONG_STATE);
    driver.wait(40_000);
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(5000)).unwrap()), BAD_PARAMETER);
    assert_eq!(driver.emu.patch().bolus_steps_today(), 10);

    // Resume is for a patch that suspended: an active patch refuses it and nothing changes.
    let before = driver.emu.patch().sequence();
    assert!(!driver.resume());
    assert_eq!((driver.emu.patch().sequence(), driver.emu.patch().pump_state()), (before, PumpState::Active));

    // A cancel with no temporary basal changes nothing and answers the basal that runs.
    assert!(driver.cancel_temp_basal());
    assert_eq!(driver.emu.patch().sequence(), before);
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);

    // A temporary basal of 0 minutes. The driver core does not build it, so the bytes are
    // written by hand: type 6, rate 27, length 0.
    assert_eq!(driver.raw_command(24, &[6, 27, 0, 0, 0]), Some(EMU_ERROR_BAD_PARAMETER));
    assert!(!driver.emu.patch().temp_basal_runs());
    assert_eq!(driver.emu.patch().sequence(), before);

    // A record of another patch, and a record that is not there.
    let other = driver.exchange(get_record(RecordIndex::new(1), NonZeroU16::new(0x4321)), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(other, BAD_PARAMETER);
    let missing = driver.exchange(driver.state.get_record(RecordIndex::new(900)), 5_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(missing, BAD_PARAMETER);

    // After a stop: no settings.
    assert!(driver.deactivate());
    assert!(!driver.user_settings());
    clean(&driver);
}

#[test]
fn the_emulator_ends_a_temp_basal_when_a_new_profile_comes() {
    let mut driver = activated_with("profile_over_temp_basal", quiet());
    assert!(driver.temp_basal(27, 30));
    // The Kotlin session cancels first. Here the profile is sent with the temporary basal running.
    assert!(driver.send_basal_profile(&profile(&[(0, 21)])));
    assert!(!driver.emu.patch().temp_basal_runs());
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((1, 21, 3)));
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    // The time of the temporary basal passes and nothing more happens.
    driver.wait(31 * 60_000);
    assert_eq!(driver.emu.patch().sequence(), 3);
    clean(&driver);
}

#[test]
fn the_switch_for_a_lost_bolus_answer_waits_for_a_bolus_that_starts() {
    let mut driver = Driver::new("refused_bolus", Config::default(), 0);
    assert!(driver.connect());
    driver.emu.faults().lose_bolus_ack();
    // The patch is not active: it refuses the bolus, and the refusal is answered.
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()), WRONG_STATE);
    assert_eq!(driver.emu.faults_fired().bolus_acks_lost, 0);
    assert_eq!(driver.emu.patch().bolus(), None);
    // The switch is still set: the first bolus that starts gets no answer.
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    assert_eq!(driver.bolus(4, None), "SEND_FAILED");
    assert_eq!(driver.emu.faults_fired().bolus_acks_lost, 1);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 4));
}

#[test]
fn in_the_emulator_a_fault_in_a_bolus_ends_it_and_stops_the_patch() {
    let mut driver = activated("fault_in_bolus");
    let events = driver.emu.set_alarm_flags(0b0010);
    driver.happened(Some(events));
    assert!(driver.state.active_alarms().contains(AlarmState::PumpLowBattery));
    let sent = driver.exchange(set_bolus(Steps::new(20)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert!(sent.is_answer());
    driver.wait(15_000);
    let events = driver.emu.fault(PumpState::Occlusion);
    driver.happened(events);
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Occlusion);
    // 2 steps after 2 seconds, one more every 2 seconds.
    assert_eq!(patch.last_bolus(), (true, 8));
    assert_eq!(patch.suspend_seconds(), None, "a fault is not a suspend");
    assert_eq!(patch.alarm_flags(), 0x40, "the flags of the fault take the place of the ones before");
    // The bolus record, the basal of the profile with the reason of the fault, the two
    // records of the fault.
    assert!(matches!(
        patch.records()[1..],
        [
            PatchRecord::Bolus { amount_steps: 20, delivered_steps: 8, .. },
            PatchRecord::Basal { basal_type: 1, end_reason: 7, .. },
            PatchRecord::Other { kind: 10 },
            PatchRecord::Other { kind: 3 }
        ]
    ));
    // The end of the bolus was told before the fault, in a notification that the reader takes.
    assert_eq!((driver.state.bolus_progress().done, driver.state.bolus_progress().delivered.get()), (true, 8));
    driver.check(&["pump", "alarms", "bolus_done", "delivered"]);
    // The end of the bolus told the number of the bolus record. Three more records follow.
    driver.differs(&[("seq", 2), ("basal_type", 1), ("basal_rate", 18), ("basal_seq", 1)]);
    assert_eq!(driver.refused_shapes, 1);
    // No dose command and no stop command in a fault state.
    let temp = driver.exchange(set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(temp, WRONG_STATE);
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(2)).unwrap()), WRONG_STATE);
    assert!(!driver.deactivate());
    assert_eq!(driver.bolus_records(), [(20, 8)]);
    // The fault is not a suspend: no hook of the emulator can do one now.
    assert!(driver.emu.suspend_by_patch(PumpState::HourlyMaxSuspended).is_none());
    assert!(driver.emu.fault(PumpState::Active).is_none());
    clean(&driver);
}

#[test]
fn the_emulator_ends_a_suspend_of_each_kind_with_its_own_reason() {
    for (state, basal_type, reason) in [
        (PumpState::HourlyMaxSuspended, BasalType::SuspendMoreThanMaxPerHour, BasalEndReason::SuspendMoreThanMaxPerHour),
        (PumpState::DailyMaxSuspended, BasalType::SuspendMoreThanMaxPerDay, BasalEndReason::SuspendMoreThanMaxPerDay),
        (PumpState::Suspended, BasalType::SuspendManual, BasalEndReason::SuspendManual),
    ] {
        let mut driver = activated("suspend_kinds");
        driver.wait(7_000);
        let at = driver.emu.patch().pump_seconds();
        let events = driver.emu.suspend_by_patch(state);
        driver.happened(events);
        driver.wait(4_000);
        assert_eq!(driver.emu.patch().pump_state(), state);
        assert_eq!(driver.emu.patch().suspend_seconds(), Some(at), "the suspend time is the moment of the suspend");
        assert_eq!(driver.emu.patch().basal(), None, "no basal runs while the patch is suspended");
        assert_eq!(driver.refused_shapes, 1);
        // A status while the patch is suspended tells the suspend time.
        assert!(driver.read_status());
        driver.check(&["pump", "suspend", "seq"]);
        assert_eq!(driver.state.suspend_time().get(), medtrum_core::pump_seconds_to_unix_millis(at));
        assert!(driver.sync_records());
        assert_eq!(basal_records(&driver), [(2, BasalType::Standard, 18, Some(reason))], "{state:?}");
        // From that record the driver keeps a basal of the type of the suspend.
        assert_eq!(driver.state.last_basal().basal_type, basal_type, "{state:?}");
        // No dose while the patch is suspended.
        assert_eq!(ack(&mut driver, set_bolus(Steps::new(2)).unwrap()), WRONG_STATE);
        assert_eq!(driver.exchange(cancel_temp_basal(), 1_000, |_, expected, message| expected.decode(message).map(|_| ())), WRONG_STATE);
        assert!(driver.resume());
        // After a resume the status does not tell a suspend time, and no record was written.
        assert!(driver.read_status());
        driver.check(&["pump", "tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
        assert_eq!(driver.emu.patch().sequence(), 2);
        assert_eq!(driver.verified_syncs, 3);
        clean(&driver);
    }
}

#[test]
fn in_the_emulator_an_empty_reservoir_stops_the_patch() {
    let config = Config { reservoir_steps: 6, ..Config::default() };
    let mut driver = Driver::new("empty_reservoir", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    assert_eq!(driver.bolus(6, None), "DELIVERED");
    driver.check(&["pump", "delivered", "bolus_done"]);
    // The end of the bolus told 0.
    driver.check(&["reservoir"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::ReservoirEmpty);
    assert_eq!(driver.emu.patch().reservoir_steps(), 0);
    assert_eq!(driver.refused_shapes, 1);
    assert!(matches!(driver.emu.patch().records()[2], PatchRecord::Basal { basal_type: 1, end_reason: 9, .. }));
    clean(&driver);
}

#[test]
fn in_the_emulator_the_basal_follows_the_profile_and_the_reservoir_goes_down() {
    let mut driver = activated_with("profile_through_the_day", quiet());
    let start = driver.emu.patch().reservoir_steps();
    // To 07:30: 7 hours at 18 steps an hour, then half an hour at 14.
    driver.wait(7 * 3_600_000 + 1_800_000 - driver.now_ms());
    driver.check(&["pump", "basal_type", "basal_rate", "basal_seq", "seq"]);
    // One record at each full hour, and the one of 07:00 is also the change of the rate.
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.rate_steps, basal.sequence)), Some((14, 8)));
    assert_eq!(masks(&driver).iter().filter(|mask| **mask == 0x0108).count(), 7);
    let given = start - driver.emu.patch().reservoir_steps();
    assert!((130..=133).contains(&given), "{given} steps were given");
    assert_eq!(u32::from(given), driver.emu.patch().basal_steps_today());
    clean(&driver);

    // A profile that changes its rate at a half hour: the basal is cut there too.
    let mut driver = Driver::new("half_hour_profile", quiet(), 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&profile(&[(0, 18), (30, 22)])));
    driver.wait(45 * 60_000);
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.rate_steps, basal.sequence)), Some((22, 2)));
    driver.wait(30 * 60_000);
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.rate_steps, basal.sequence)), Some((22, 3)));
    driver.check(&["basal_type", "basal_rate", "basal_seq", "seq"]);
    clean(&driver);
}

#[test]
fn an_alarm_flag_is_told_and_the_emulator_clears_it() {
    let mut driver = activated("alarm");
    let events = driver.emu.set_alarm_flags(0b0100);
    driver.happened(Some(events));
    assert!(driver.state.active_alarms().contains(AlarmState::PumpLowReservoir));
    // The alarm field, the CGM field and the auto status.
    assert_eq!(notes(&driver).last().map(|note| (note.2, note.3)), Some((0x5200, 14)));
    // A status with a flag set holds the alarm field.
    assert!(driver.read_status());
    driver.check(&["alarms"]);
    assert!(driver.clear_alarm(1));
    assert_eq!(driver.emu.patch().alarm_flags(), 0);
    driver.emu.set_battery(2000, 1300);
    driver.disconnect();
    assert!(driver.connect());
    driver.check(&["battery_a", "battery_b", "pump"]);
    assert_eq!((driver.state.battery_a_raw(), driver.state.battery_b_raw()), (2000, 1300));
    clean(&driver);
}

#[test]
fn a_patch_that_tells_ejecting_is_active_after_it() {
    let config = Config { eject_millis: 2_000, ..Config::default() };
    let mut driver = Driver::new("ejecting", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Ejecting);
    driver.wait(2_000);
    driver.check(&["pump", "patch", "seq", "basal_type", "basal_rate"]);
    clean(&driver);
}

#[test]
fn an_answer_carries_the_sequence_byte_of_its_command() {
    let mut driver = Driver::new("sequence_echo", Config::default(), 0);
    assert!(driver.connect());
    let writes: Vec<&str> = lines(&driver, "w ").into_iter().map(|line| &line[6..8]).collect();
    let answers: Vec<&str> = lines(&driver, "i ").into_iter().map(|line| &line[6..8]).collect();
    assert_eq!(writes, ["00", "01", "02", "03", "04"]);
    assert_eq!(answers, writes);
    // And the op code.
    let codes = |lead: &str| lines(&driver, lead).into_iter().map(|line| line[4..6].to_string()).collect::<Vec<_>>();
    assert_eq!(codes("w "), codes("i "));
    // The count starts at 0 again on a new link.
    driver.disconnect();
    assert!(driver.connect());
    assert_eq!(lines(&driver, "i ").into_iter().map(|line| &line[6..8]).collect::<Vec<_>>()[5..], ["00", "01", "02", "03", "04"]);

    // The driver core does not look at the sequence byte of an answer, so the other form is
    // read as well.
    let config = Config { echo_sequence: false, ..Config::default() };
    let mut driver = Driver::new("sequence_zero", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    assert!(lines(&driver, "i ").into_iter().all(|line| &line[6..8] == "00"));
}

#[test]
fn get_time_has_two_more_bytes_and_they_are_not_zero() {
    let mut driver = Driver::new("get_time", Config::default(), 0);
    assert!(driver.connect());
    let answer = lines(&driver, "i 0d0b")[0];
    // 4 header bytes, the code, 4 bytes of time, 2 more bytes, the checksum and a 0.
    assert_eq!((answer.len() - 2) / 2, 4 + 2 + 4 + 2 + 2);
    assert_eq!(&answer[22..26], "0102");
    // An event that the emulator sends has the moment of the emulator.
    let events = driver.emu.advance(8_000);
    assert!(events.iter().all(|event| matches!(event.out, Out::Notification(_)) && event.at_millis == 8_000), "{events:?}");
}

#[test]
fn the_emulator_stops_for_good_when_its_history_is_full() {
    let mut driver = activated_with("history_full", quiet());
    // Each temporary basal is one record. The bytes are written by hand, to keep the test short.
    let mut commands = 0u32;
    while !driver.emu.patch().history_full() {
        let code = driver.raw_command(24, &[6, 27, 0, 30, 0]);
        commands += 1;
        assert!(commands <= 70_000, "the history never got full");
        if code != Some(0) {
            break;
        }
    }
    assert!(driver.emu.patch().history_full());
    assert_eq!(driver.emu.patch().sequence(), u16::MAX);
    assert_eq!(commands, 65_535, "65534 records after the one of the activation, and the command that did not fit");
    // Nothing runs any more and every command is refused with the code of the emulator.
    assert_eq!(driver.raw_command(11, &[]), Some(EMU_ERROR_HISTORY_FULL));
    assert_eq!(driver.raw_command(24, &[6, 27, 0, 30, 0]), Some(EMU_ERROR_HISTORY_FULL));
    let reservoir = driver.emu.patch().reservoir_steps();
    assert_eq!(driver.emu.advance(86_400_000), []);
    assert_eq!(driver.emu.patch().reservoir_steps(), reservoir);
    assert!(driver.emu.close_day().is_none());
    assert!(driver.emu.fault(PumpState::Occlusion).is_none());
    assert!(driver.emu.write_other_record(12).is_none());
}

#[test]
fn the_hook_for_other_records_takes_three_kinds() {
    let mut driver = Driver::new("other_records", Config::default(), 0);
    assert!(driver.emu.write_other_record(12).is_none(), "no record before the activation");
    let mut driver = activated("other_records_active");
    for kind in [0u8, 1, 2, 4, 9, 11, 13, 255] {
        assert!(driver.emu.write_other_record(kind).is_none(), "kind {kind}");
    }
    assert_eq!(driver.emu.patch().sequence(), 1);
    let events = driver.emu.write_other_record(12);
    driver.happened(events);
    // The patch told the new number.
    driver.check(&["seq"]);
    assert_eq!(driver.emu.patch().records()[1], PatchRecord::Other { kind: 12 });
}
