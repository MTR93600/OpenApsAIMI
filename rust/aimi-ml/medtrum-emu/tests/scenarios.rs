// Medtrum patch emulator for tests - MTRDIAB
//! Whole scenarios: the driver core (`Link`, `State`, the commands, `ReadData`) talks to the
//! emulator, and at the end the state of the driver must hold what the emulated patch holds.
//!
//! What these tests show: the driver core and the emulator agree, in both directions, over
//! whole sequences, and the emulator does what its README says. What they do not show: that a
//! real patch behaves like the emulator. A test name that tells what "the emulator" does names a
//! rule that is a guess.

mod common;

use common::scenarios::{self, activated, day_profile};
use common::{profile, Driver, Got, COMMAND_PATIENCE_MS};
use medtrum_core::{
    get_record, get_time, prime, set_bolus, set_temp_basal, stop_patch, Ack, AlarmState, AnswerError, BasalEndReason, BasalType, Effect, Minutes,
    PumpState, Record, RecordIndex, Request, Steps, StepsPerHour,
};
use medtrum_emu::{
    Config, Record as PatchRecord, EMU_ERROR_BAD_PARAMETER, EMU_ERROR_HISTORY_FULL, EMU_ERROR_NOT_AUTHORIZED, EMU_ERROR_WRONG_STATE,
};
use std::num::NonZeroU16;

/// No scenario may leave a notification that the state of the driver refused.
fn clean(driver: &Driver) {
    assert_eq!(driver.refused_notifications, 0, "the state refused a notification of the emulator");
}

fn ack(driver: &mut Driver, request: Request<Ack>) -> Got<()> {
    driver.exchange(request, 1_000, |_, expected, message| expected.decode(message).map(|_| ()))
}

const WRONG_STATE: Got<()> = Got::Refused(AnswerError::PumpError { code: EMU_ERROR_WRONG_STATE });
const BAD_PARAMETER: Got<()> = Got::Refused(AnswerError::PumpError { code: EMU_ERROR_BAD_PARAMETER });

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
    assert_eq!(patch.basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((1, 18, 1)));
    assert!(driver.state.patch_primed());
    assert_eq!((driver.state.device_type(), driver.state.sw_version()), (77, Some([1, 2, 3])));
    assert_eq!(driver.state.prime_progress(), 135, "the last progress that was told before the end");
    assert!(!driver.emu.link_up());
    // One answer of synchronize, and the notifications at the two moments the test looked.
    assert_eq!(driver.verified_syncs, 1);
    assert!(driver.verified_notifications >= 3, "{} notifications were compared", driver.verified_notifications);
}

#[test]
fn a_clock_that_is_off_is_set_and_the_emulator_picks_the_rate_by_the_time_zone() {
    let driver = scenarios::set_time_on_connect();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.tz_offset_minutes(), 60);
    // The clock of the patch is the clock of the world again.
    assert_eq!(medtrum_core::pump_seconds_to_unix_millis(patch.pump_seconds()), patch.unix_millis());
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
    assert!(driver.verified_notifications >= 10, "{} notifications were compared", driver.verified_notifications);
    assert_eq!(driver.verified_records, 1);
}

#[test]
fn the_emulator_ends_a_stopped_bolus_with_what_was_given() {
    let driver = scenarios::bolus_stopped();
    clean(&driver);
    assert_eq!(driver.bolus_records(), [(40, 10)]);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 10));
    assert_eq!(driver.emu.patch().reservoir_steps(), 4000 - 10);
}

#[test]
fn the_emulator_ends_a_temp_basal_by_itself() {
    let driver = scenarios::temp_basal_ends_by_itself();
    clean(&driver);
    let start = driver.emu.patch().patch_start_seconds();
    // Record 2 is the temporary basal: 27 steps an hour for 30 minutes is 13.5 steps, so 13.
    assert_eq!(
        driver.emu.patch().records()[1],
        PatchRecord::Basal { basal_type: 6, rate_steps: 27, start_seconds: start, end_seconds: Some(start + 1800), end_reason: 0, delivered_steps: 13 }
    );
    let read: Vec<_> = driver
        .records
        .iter()
        .filter_map(|answer| match answer.record() {
            Record::Basal(basal) => Some((basal.sequence(), basal.basal_type(), basal.rate_steps(), basal.delivered_steps(), basal.percent(), basal.end_reason())),
            _ => None,
        })
        .collect();
    assert_eq!(read[0], (2, BasalType::AbsoluteTemp, 27, 13, 27, Some(BasalEndReason::Success)));
    // Record 3 is the standard basal that runs: its end is the moment of the read.
    assert_eq!((read[1].0, read[1].1, read[1].2, read[1].4), (3, BasalType::Standard, 18, 0));
    assert_eq!(driver.verified_records, 2);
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
fn a_new_profile_runs_after_the_temp_basal_was_cancelled() {
    let driver = scenarios::profile_change();
    clean(&driver);
    assert_eq!(driver.emu.patch().profile().entries, [(0, 23), (690, 29)]);
    assert_eq!(driver.state.basal_profile().as_bytes(), profile(&[(0, 23), (690, 29)]).as_bytes());
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.basal_type, basal.rate_steps)), Some((1, 23)));
}

#[test]
fn the_emulator_suspends_with_the_hourly_reason_and_is_resumed() {
    let driver = scenarios::suspend_and_resume();
    clean(&driver);
    let patch = driver.emu.patch();
    assert_eq!(patch.pump_state(), PumpState::Active);
    assert_eq!(patch.suspend_seconds(), None, "a patch that runs again is not suspended");
    assert!(driver.state.suspend_time().get() > 0);
    // Record 2 is the temporary basal that the suspend ended, record 3 the suspend itself.
    let read: Vec<_> = driver
        .records
        .iter()
        .filter_map(|answer| match answer.record() {
            Record::Basal(basal) => Some((basal.sequence(), basal.basal_type(), basal.end_reason())),
            _ => None,
        })
        .collect();
    assert_eq!(read[0], (2, BasalType::AbsoluteTemp, Some(BasalEndReason::SuspendMoreThanMaxPerHour)));
    assert_eq!((read[1].0, read[1].1), (3, BasalType::SuspendMoreThanMaxPerHour));
    assert!(matches!(patch.records()[2], PatchRecord::Basal { basal_type: 16, rate_steps: 0, end_reason: 0, end_seconds: Some(_), .. }));
    // The driver core takes a suspend from the end reason of record 2, as the Kotlin reader does.
    assert!(driver.effects.iter().any(|effect| matches!(effect, Effect::BasalStatus(sync) if sync.basal_type == BasalType::SuspendMoreThanMaxPerHour)));
}

#[test]
fn the_emulator_ends_a_suspend_of_each_kind_with_its_own_reason() {
    for (state, basal_type, reason) in [
        (PumpState::HourlyMaxSuspended, BasalType::SuspendMoreThanMaxPerHour, BasalEndReason::SuspendMoreThanMaxPerHour),
        (PumpState::DailyMaxSuspended, BasalType::SuspendMoreThanMaxPerDay, BasalEndReason::SuspendMoreThanMaxPerDay),
        (PumpState::Suspended, BasalType::SuspendManual, BasalEndReason::SuspendManual),
    ] {
        let mut driver = activated("suspend_kinds");
        assert!(driver.temp_basal(27, 30));
        driver.wait(7_000);
        let at = driver.emu.patch().pump_seconds();
        let events = driver.emu.suspend_by_patch(state);
        driver.happened(events);
        driver.wait(4_000);
        driver.check(&["pump", "suspend", "basal_type", "basal_rate", "basal_seq", "seq"]);
        assert_eq!(driver.emu.patch().pump_state(), state);
        assert_eq!(driver.emu.patch().suspend_seconds(), Some(at), "the suspend time is the moment of the suspend");
        assert_eq!(driver.state.suspend_time().get(), medtrum_core::pump_seconds_to_unix_millis(at));
        assert!(driver.sync_records());
        let Record::Basal(ended) = driver.records[0].record() else {
            panic!("record 2 is a basal record");
        };
        assert_eq!(ended.end_reason(), Some(reason), "{state:?}");
        let Record::Basal(suspend) = driver.records[1].record() else {
            panic!("record 3 is a basal record");
        };
        assert_eq!((suspend.basal_type(), suspend.rate_steps()), (basal_type, 0), "{state:?}");
        // A status while the patch is suspended tells the suspend time; after a resume it does not.
        assert!(driver.read_status());
        assert!(driver.resume());
        assert!(driver.read_status());
        assert_eq!(driver.verified_syncs, 3);
        clean(&driver);
    }
}

#[test]
fn the_records_of_a_gap_are_read_after_a_new_connect() {
    let driver = scenarios::record_sync_after_a_gap();
    clean(&driver);
    assert!(driver.emu.notifications_lost() >= 2, "the end of the temporary basal and the daily total were not heard");
    assert_eq!(driver.records.len(), 4, "bolus, temporary basal, standard basal, daily total");
    assert_eq!(driver.verified_records, 4);
    let Record::Tdd(total) = driver.records[3].record() else {
        panic!("the last record is the daily total");
    };
    assert!((total.bolus_tdd() - 0.5).abs() < 1e-4, "10 bolus steps");
    assert!(total.basal_tdd() > 0.0);
    // 45 minutes after the activation.
    assert_eq!(driver.state.patch_age(), 45 * 60 + 30 + 2);
}

#[test]
fn a_patch_is_stopped_after_its_records_were_read() {
    let mut driver = scenarios::deactivate();
    clean(&driver);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Stopped);
    assert_eq!(driver.state.last_stop_sequence().get(), 4);
    assert_eq!(driver.state.last_stop_patch_id(), 0x1234);
    assert!(!driver.state.patch_primed());
    // The emulator ends the basal before the stop with the reason "discard", and the stop
    // itself is a basal of the type "stop" with the rate 0.
    assert!(matches!(driver.emu.patch().records()[2], PatchRecord::Basal { basal_type: 1, end_reason: 20, end_seconds: Some(_), .. }));
    let read = driver.exchange(driver.state.get_record(RecordIndex::new(3)), 1_000, |driver, expected, message| {
        let answer = expected.decode(message)?;
        driver.verify_record(&answer, message.as_bytes());
        Ok(answer)
    });
    let Got::Answer(answer) = read else {
        panic!("record 3 can be read after the stop: {read:?}");
    };
    let Record::Basal(ended) = answer.record() else {
        panic!("record 3 is a basal record");
    };
    assert_eq!(ended.end_reason(), Some(BasalEndReason::StopDiscard));
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.basal_type, basal.rate_steps, basal.sequence)), Some((28, 0, 4)));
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
    assert_eq!(driver.now_ms(), 11_000 + 5_000);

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
    assert_eq!(driver.bolus_records(), [(40, 40)]);
    // The answer of synchronize in the middle of the bolus told "not done, 20 steps": the
    // driver core handed a bolus update with these values on.
    let scenario = driver.log.join("\n");
    assert!(scenario.contains("state pump=32,delivered=20,bolus_done=0,seq=1,reservoir=3980"), "{scenario}");
    assert!(scenario.contains("state pump=32,delivered=40,bolus_done=1,seq=2,reservoir=3960"), "{scenario}");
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
fn the_emulator_sends_no_notification_on_a_link_that_did_not_subscribe() {
    let mut driver = Driver::new("not_subscribed", Config::default(), 0);
    assert!(driver.emu.connect());
    let authorize = driver.state.authorize();
    assert!(driver.exchange(authorize, 1_000, |_, expected, message| expected.decode(message).map(|_| ())).is_answer());
    assert!(ack(&mut driver, prime()).is_answer());
    driver.wait(12_000);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Primed);
    assert_eq!(driver.notifications, 0, "the driver heard nothing");
    assert_eq!(driver.emu.notifications_lost(), 11, "the start of priming, nine steps of progress and the end");
    assert_eq!(driver.state.pump_state(), PumpState::None);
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
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);

    // A temporary basal of 0 minutes. The driver core does not build it, so the bytes are
    // written by hand: type 6, rate 27, length 0.
    assert_eq!(driver.raw_command(24, &[6, 27, 0, 0, 0]), Some(EMU_ERROR_BAD_PARAMETER));
    assert!(!driver.emu.patch().temp_basal_runs());
    assert_eq!(driver.emu.patch().sequence(), before);

    // A record of another patch, and a record that is not there.
    let other = driver.exchange(get_record(RecordIndex::new(1), NonZeroU16::new(0x4321)), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(other, BAD_PARAMETER);
    let missing = driver.exchange(driver.state.get_record(RecordIndex::new(900)), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(missing, BAD_PARAMETER);

    // After a stop: no settings.
    assert!(driver.deactivate());
    assert!(!driver.user_settings());
    clean(&driver);
}

#[test]
fn the_emulator_ends_a_temp_basal_when_a_new_profile_comes() {
    let mut driver = activated("profile_over_temp_basal");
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
    let sent = driver.exchange(set_bolus(Steps::new(20)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert!(sent.is_answer());
    driver.wait(15_000);
    let events = driver.emu.fault(PumpState::Occlusion);
    driver.happened(events);
    driver.check(&["pump", "basal_type", "basal_rate", "basal_seq", "seq", "alarms", "reservoir"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Occlusion);
    assert_eq!(driver.emu.patch().last_bolus(), (true, 5));
    assert_eq!(driver.emu.patch().suspend_seconds(), None, "a fault is not a suspend");
    assert_eq!((driver.state.bolus_progress().done, driver.state.bolus_progress().delivered.get()), (true, 5));
    assert!(driver.state.active_alarms().contains(AlarmState::PumpLowBattery), "the notification of the fault tells the alarm flags");
    // No dose command and no stop command in a fault state.
    let temp = driver.exchange(set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap(), 1_000, |_, expected, message| expected.decode(message).map(|_| ()));
    assert_eq!(temp, WRONG_STATE);
    assert!(!driver.deactivate());
    assert_eq!(driver.bolus_records(), [(20, 5)]);
    // The fault is not a suspend: no hook of the emulator can do one now.
    assert!(driver.emu.suspend_by_patch(PumpState::HourlyMaxSuspended).is_none());
    assert!(driver.emu.fault(PumpState::Active).is_none());
    clean(&driver);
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
    driver.check(&["pump", "reservoir", "delivered", "basal_type"]);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::ReservoirEmpty);
    assert_eq!(driver.emu.patch().reservoir_steps(), 0);
    clean(&driver);
}

#[test]
fn in_the_emulator_the_basal_follows_the_profile_and_the_reservoir_goes_down() {
    let mut driver = activated("profile_through_the_day");
    let start = driver.emu.patch().reservoir_steps();
    // To 07:30: 7 hours at 18 steps an hour, then half an hour at 14.
    driver.wait(7 * 3_600_000 + 1_800_000 - driver.now_ms());
    driver.check(&["pump", "basal_type", "basal_rate", "basal_seq", "seq"]);
    assert_eq!(driver.emu.patch().basal().map(|basal| (basal.rate_steps, basal.sequence)), Some((14, 2)));
    let given = start - driver.emu.patch().reservoir_steps();
    assert!((131..=133).contains(&given), "{given} steps were given");
    assert_eq!(u32::from(given), driver.emu.patch().basal_steps_today());
    clean(&driver);
}

#[test]
fn an_alarm_flag_is_told_and_the_emulator_clears_it() {
    let mut driver = activated("alarm");
    let events = driver.emu.set_alarm_flags(0b0100);
    driver.happened(Some(events));
    assert!(driver.state.active_alarms().contains(AlarmState::PumpLowReservoir));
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
fn the_emulator_stops_for_good_when_its_history_is_full() {
    let mut driver = activated("history_full");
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
}
