// Medtrum patch emulator for tests - MTRDIAB
//! Whole scenarios: the driver core (`Link`, `State`, the commands, `ReadData`) talks to the
//! emulator, and at the end the state of the driver must hold what the emulated patch holds.
//!
//! What these tests show: the driver core and the emulator agree, in both directions, over
//! whole sequences. What they do not show: that a real patch behaves like the emulator.

mod common;

use common::scenarios::{self, activated, day_profile};
use common::{profile, Driver, Got, COMMAND_PATIENCE_MS};
use medtrum_core::{
    get_record, get_time, set_bolus, set_temp_basal, stop_patch, Ack, AlarmState, AnswerError, Minutes, PumpState, Record, RecordIndex,
    Request, Steps, StepsPerHour,
};
use medtrum_emu::{Config, Record as PatchRecord, EMU_ERROR_BAD_PARAMETER, EMU_ERROR_NOT_AUTHORIZED, EMU_ERROR_WRONG_STATE};
use std::num::NonZeroU16;

/// No scenario may leave a notification that the state of the driver refused.
fn clean(driver: &Driver) {
    assert_eq!(driver.refused_notifications, 0, "the state refused a notification of the emulator");
}

#[test]
fn a_new_patch_is_paired_primed_and_activated() {
    let driver = scenarios::pair_and_activate();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Active);
    assert_eq!(patch.patch_id(), Some(0x1234));
    assert_eq!(patch.session_token(), Some(common::TOKEN));
    assert_eq!(patch.settings().map(|settings| (settings.hourly_max_steps, settings.daily_max_steps)), Some((500, 1600)));
    assert_eq!(patch.profile().bytes, day_profile().as_bytes());
    assert!(driver.state.patch_primed());
    assert_eq!(driver.state.sw_version(), Some([1, 2, 3]));
    assert_eq!(driver.state.prime_progress(), 135, "the last progress that was told before the end");
    assert!(!driver.emu.link_up());
}

#[test]
fn a_clock_that_is_off_is_set_with_the_time_zone() {
    let driver = scenarios::set_time_on_connect();
    clean(&driver);
    assert_eq!(driver.emu.patch().tz_offset_minutes(), 60);
    // The clock of the patch is the clock of the world again.
    assert_eq!(medtrum_core::pump_seconds_to_unix_millis(driver.emu.patch().pump_seconds()), driver.emu.patch().unix_millis());
}

#[test]
fn a_bolus_runs_to_its_end_with_progress() {
    let driver = scenarios::bolus_to_the_end();
    clean(&driver);
    assert_eq!(driver.bolus_records(), [(20, 20)]);
    assert_eq!(driver.emu.patch().bolus_steps_today(), 20);
    // 9 progress notifications (every 2 steps) and one at the end.
    assert_eq!(driver.effects.iter().filter(|effect| **effect == medtrum_core::Effect::BolusUpdate).count(), 10);
}

#[test]
fn a_bolus_that_is_stopped_ends_with_what_was_given() {
    let driver = scenarios::bolus_stopped();
    clean(&driver);
    assert_eq!(driver.bolus_records(), [(40, 10)]);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 10));
}

#[test]
fn a_temp_basal_ends_by_itself_in_the_emulator() {
    let driver = scenarios::temp_basal_ends_by_itself();
    clean(&driver);
    // Record 2 is the temporary basal: 1.25 U/h for 30 minutes is 12.5 steps, so 12 were given.
    assert_eq!(
        driver.emu.patch().records()[1],
        PatchRecord::Basal {
            basal_type: 6,
            rate_steps: 25,
            start_seconds: driver.emu.patch().patch_start_seconds(),
            end_seconds: Some(driver.emu.patch().patch_start_seconds() + 1800),
            end_reason: 0,
            delivered_steps: 12
        }
    );
    let read: Vec<_> = driver
        .records
        .iter()
        .filter_map(|answer| match answer.record() {
            Record::Basal(basal) => Some((basal.sequence(), basal.basal_type().index(), basal.rate_steps(), basal.delivered_steps())),
            _ => None,
        })
        .collect();
    assert_eq!(read[0], (2, 6, 25, 12));
    assert_eq!(read[1].0, 3);
}

#[test]
fn a_temp_basal_is_replaced_and_cancelled() {
    let driver = scenarios::temp_basal_replaced_and_cancelled();
    clean(&driver);
    // Activation 1, temporary 2, standard 3 (the cancel before the second one), temporary 4,
    // standard 5.
    assert_eq!(driver.emu.patch().sequence(), 5);
    assert!(!driver.emu.patch().temp_basal_runs());
}

#[test]
fn a_new_profile_ends_the_temp_basal_and_runs() {
    let driver = scenarios::profile_change();
    clean(&driver);
    assert_eq!(driver.emu.patch().profile().entries, [(0, 24), (720, 30)]);
    assert_eq!(driver.state.basal_profile().as_bytes(), profile(&[(0, 24), (720, 30)]).as_bytes());
}

#[test]
fn a_patch_that_suspended_is_resumed() {
    let driver = scenarios::suspend_and_resume();
    clean(&driver);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Active);
    assert!(driver.state.suspend_time().get() > 0);
}

#[test]
fn the_records_of_a_gap_are_read_after_a_new_connect() {
    let driver = scenarios::record_sync_after_a_gap();
    clean(&driver);
    assert!(driver.emu.notifications_lost() >= 2, "the end of the temporary basal and the daily total were not heard");
    assert_eq!(driver.records.len(), 4, "bolus, temporary basal, standard basal, daily total");
    let Record::Tdd(total) = driver.records[3].record() else {
        panic!("the last record is the daily total");
    };
    assert!((total.bolus_tdd() - 0.5).abs() < 1e-4, "10 bolus steps");
    assert!(total.basal_tdd() > 0.0);
}

#[test]
fn a_patch_is_stopped_after_its_records_were_read() {
    let driver = scenarios::deactivate();
    clean(&driver);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Stopped);
    assert_eq!(driver.state.last_stop_sequence().get(), 4);
    assert_eq!(driver.state.last_stop_patch_id(), 0x1234);
    assert!(!driver.state.patch_primed());
}

#[test]
fn every_failure_switch_fires_and_the_state_ends_at_the_truth() {
    let driver = scenarios::wait_answer();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().waits_sent, 1);

    let driver = scenarios::lost_bolus_ack();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().answers_dropped, 1);
    assert_eq!(driver.bolus_records(), [(10, 10)], "the bolus that the driver was not sure about was given in full");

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

    let driver = scenarios::repeated_notification();
    clean(&driver);
    assert_eq!(driver.emu.faults_fired().notifications_repeated, 1);

    let driver = scenarios::wrong_token();
    clean(&driver);
}

#[test]
fn a_late_answer_is_read_when_it_comes() {
    let mut driver = activated("late_answer");
    driver.emu.faults().late_next_answer(5_000);
    let before = driver.now_ms();
    assert!(driver.temp_basal(25, 30));
    assert_eq!(driver.now_ms() - before, 5_000);
    assert_eq!(driver.emu.faults_fired().answers_late, 1);
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    clean(&driver);
}

#[test]
fn a_dropped_answer_leaves_the_patch_changed_and_a_new_connect_tells_it() {
    let mut driver = activated("dropped_answer");
    driver.emu.faults().drop_next_answer();
    assert!(!driver.temp_basal(25, 30));
    assert!(!driver.connected, "the driver dropped the link after {COMMAND_PATIENCE_MS} ms");
    assert!(driver.emu.patch().temp_basal_runs());
    assert!(!driver.state.temp_basal_in_progress(), "the driver does not know yet");
    assert!(driver.connect());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    clean(&driver);
}

#[test]
fn a_bolus_the_driver_is_not_sure_about_is_read_back_after_the_patch_was_out_of_range() {
    let mut driver = activated("out_of_range_in_bolus");
    assert!(driver.temp_basal(25, 30));
    // First a bolus that the driver follows to its end.
    assert_eq!(driver.bolus(4, None), "DELIVERED");
    // A second bolus, and the patch goes out of range while it runs.
    driver.emu.faults().lose_bolus_ack();
    assert_eq!(driver.bolus(6, None), "SEND_FAILED");
    driver.emu.set_out_of_range(true);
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
fn a_command_on_a_link_that_is_not_authorized_is_refused() {
    let mut driver = Driver::new("not_authorized", Config::default(), 0);
    assert!(driver.emu.connect());
    let got = driver.exchange(get_time(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(got, Got::Refused(AnswerError::PumpError { code: EMU_ERROR_NOT_AUTHORIZED }));
    assert_eq!(driver.emu.patch().commands(), 1);
}

#[test]
fn a_command_that_does_not_fit_the_state_is_refused() {
    let wrong_state = Got::Refused(AnswerError::PumpError { code: EMU_ERROR_WRONG_STATE });
    let bad_parameter = Got::Refused(AnswerError::PumpError { code: EMU_ERROR_BAD_PARAMETER });
    fn ack(driver: &mut Driver, request: Request<Ack>) -> Got<()> {
        driver.exchange(request, 1_000, |_, expected, message| expected.decode(message).map(|_| ()))
    }

    // A filled patch that is not primed: no bolus, no activate, no stop.
    let mut driver = Driver::new("wrong_state", Config::default(), 0);
    assert!(driver.connect());
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()), wrong_state);
    assert!(!driver.activate(&day_profile()));
    let stop = driver.exchange(stop_patch(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(stop, wrong_state);
    assert!(driver.prime());
    assert!(!driver.prime(), "a patch that primes is not primed again");
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Priming);

    // An active patch: one bolus at a time, and never more than the reservoir holds.
    let mut driver = activated("wrong_state_active");
    assert!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()).is_answer());
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(10)).unwrap()), wrong_state);
    driver.wait(40_000);
    assert_eq!(ack(&mut driver, set_bolus(Steps::new(5000)).unwrap()), bad_parameter);
    assert_eq!(driver.emu.patch().bolus_steps_today(), 10);

    // A record of another patch, and a record that is not there.
    let other = driver.exchange(get_record(RecordIndex::new(1), NonZeroU16::new(0x4321)), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(other, bad_parameter);
    let missing = driver.exchange(driver.state.get_record(RecordIndex::new(900)), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(missing, bad_parameter);
    clean(&driver);
}

#[test]
fn a_fault_in_a_bolus_ends_it_and_stops_the_patch() {
    let mut driver = activated("fault_in_bolus");
    let sent = driver.exchange(set_bolus(Steps::new(20)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert!(sent.is_answer());
    driver.wait(15_000);
    let events = driver.emu.fault(PumpState::Occlusion);
    driver.happened(events);
    driver.check(&["pump", "delivered", "basal_type", "basal_rate", "basal_seq", "seq"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Occlusion);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 5));
    assert!(driver.state.bolus_progress().done);
    // No dose command and no stop command in a fault state.
    let temp = driver.exchange(set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(temp, Got::Refused(AnswerError::PumpError { code: EMU_ERROR_WRONG_STATE }));
    assert!(!driver.deactivate());
    // The fault is not a suspend: no hook of the emulator can do one now.
    assert!(driver.emu.suspend_by_patch(PumpState::HourlyMaxSuspended).is_none());
    assert!(driver.emu.fault(PumpState::Active).is_none());
    clean(&driver);
}

#[test]
fn an_empty_reservoir_stops_the_patch() {
    let config = Config { reservoir_steps: 6, ..Config::default() };
    let mut driver = Driver::new("empty_reservoir", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    assert_eq!(driver.bolus(6, None), "DELIVERED");
    driver.check(&["pump", "reservoir", "delivered", "basal_type"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::ReservoirEmpty);
    assert_eq!(driver.emu.patch().reservoir_steps(), 0);
    clean(&driver);
}

#[test]
fn the_basal_follows_the_profile_through_the_day_and_the_reservoir_goes_down() {
    let mut driver = activated("profile_through_the_day");
    let start = driver.emu.patch().reservoir_steps();
    // To 06:30: 6 hours at 20 steps an hour, then half an hour at 16.
    driver.wait(6 * 3_600_000 + 1_800_000 - driver.now_ms());
    driver.check(&["pump", "basal_type", "basal_rate", "basal_seq", "seq"]);
    assert_eq!(driver.emu.patch().basal().map(|basal| basal.rate_steps), Some(16));
    let given = start - driver.emu.patch().reservoir_steps();
    assert!((126..=128).contains(&given), "{given} steps were given");
    assert_eq!(u32::from(given), driver.emu.patch().basal_steps_today());
    clean(&driver);
}

#[test]
fn an_alarm_flag_is_told_and_cleared() {
    let mut driver = activated("alarm");
    let events = driver.emu.set_alarm_flags(0b0100);
    driver.happened(Some(events));
    assert!(driver.state.active_alarms().contains(AlarmState::PumpLowReservoir));
    assert!(driver.clear_alarm(1));
    assert_eq!(driver.emu.patch().alarm_flags(), 0);
    driver.emu.set_battery(2000, 1300);
    driver.disconnect();
    assert!(driver.connect());
    driver.check(&["battery_b", "pump"]);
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
fn an_answer_with_sequence_zero_is_read_as_well() {
    // The driver core does not look at the sequence byte of an answer, so both forms work.
    let config = Config { echo_sequence: false, ..Config::default() };
    let mut driver = Driver::new("sequence_zero", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    assert!(driver.log.iter().filter(|line| line.starts_with("i ")).all(|line| &line[6..8] == "00"));

    let mut driver = Driver::new("sequence_echo", Config::default(), 0);
    assert!(driver.connect());
    let writes: Vec<&str> = driver.log.iter().filter(|line| line.starts_with("w ")).map(|line| &line[6..8]).collect();
    let answers: Vec<&str> = driver.log.iter().filter(|line| line.starts_with("i ")).map(|line| &line[6..8]).collect();
    assert_eq!(writes, ["00", "01", "02", "03", "04"]);
    assert_eq!(answers, writes);
}

#[test]
fn a_patch_out_of_range_cannot_be_connected() {
    let mut driver = Driver::new("out_of_range", Config::default(), 0);
    driver.emu.set_out_of_range(true);
    assert!(!driver.connect());
    assert!(!driver.prime());
    assert_eq!(driver.emu.patch().commands(), 0);
}
