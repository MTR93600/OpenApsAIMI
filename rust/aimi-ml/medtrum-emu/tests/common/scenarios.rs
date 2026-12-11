// Medtrum patch emulator for tests - MTRDIAB
//! The scenarios that both sides play: the Rust test driver here, and the real Kotlin
//! `MedtrumSession` in `MedtrumEmuTranscriptTest`, which replays the transcript of each one.
//!
//! Each scenario only uses calls that the Kotlin session has, and only failures that the Kotlin
//! session meets in one known way. Each `check` compares the state of the driver with what the
//! emulated patch holds.

use super::{profile, Driver, TOKEN};
use medtrum_core::{BasalProfile, PumpState};
use medtrum_emu::Config;

/// 1.0 U/h from 00:00 and 0.8 U/h from 06:00, in steps of 0.05 U/h.
pub fn day_profile() -> BasalProfile {
    profile(&[(0, 20), (360, 16)])
}

/// A driver with a patch that was paired, primed and activated.
pub fn activated(name: &str) -> Driver {
    let mut driver = Driver::new(name, Config::default(), 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&day_profile()));
    driver.check(&["pump", "patch", "seq", "basal_type", "basal_rate"]);
    driver
}

pub fn pair_and_activate() -> Driver {
    let mut driver = Driver::new("pair_and_activate", Config::default(), 0);
    assert!(driver.connect());
    driver.check(&["pump", "patch", "reservoir", "battery_b"]);
    assert!(driver.prime());
    driver.check(&["pump"]);
    driver.wait(11_000);
    driver.check(&["pump", "reservoir"]);
    assert!(driver.activate(&day_profile()));
    driver.check(&["pump", "patch", "seq", "synced", "basal_type", "basal_rate", "basal_seq", "basal_start", "patch_start", "reservoir", "tbr"]);
    driver.disconnect();
    driver
}

pub fn set_time_on_connect() -> Driver {
    let config = Config { pump_clock_error_seconds: 120, ..Config::default() };
    let mut driver = Driver::new("set_time_on_connect", config, 60);
    assert!(driver.connect());
    driver.check(&["pump", "tz"]);
    driver
}

pub fn bolus_to_the_end() -> Driver {
    let mut driver = activated("bolus_to_the_end");
    assert_eq!(driver.bolus(20, None), "DELIVERED");
    driver.check(&["pump", "delivered", "bolus_done", "reservoir", "seq"]);
    assert!(driver.sync_records());
    driver.check(&["synced", "last_bolus"]);
    driver
}

pub fn bolus_stopped() -> Driver {
    let mut driver = activated("bolus_stopped");
    assert_eq!(driver.bolus(40, Some(30_000)), "STOPPED");
    driver.check(&["pump", "delivered", "bolus_done", "seq"]);
    assert!(driver.sync_records());
    driver.check(&["synced", "last_bolus"]);
    driver
}

pub fn temp_basal_ends_by_itself() -> Driver {
    let mut driver = activated("temp_basal_ends_by_itself");
    assert!(driver.temp_basal(25, 30));
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "basal_start", "seq"]);
    driver.wait(31 * 60_000);
    driver.check(&["pump", "tbr", "basal_type", "basal_rate", "basal_seq", "basal_start", "seq"]);
    assert!(driver.sync_records());
    driver.check(&["synced"]);
    driver
}

pub fn temp_basal_replaced_and_cancelled() -> Driver {
    let mut driver = activated("temp_basal_replaced_and_cancelled");
    assert!(driver.temp_basal(25, 30));
    driver.wait(5 * 60_000);
    assert!(driver.temp_basal(0, 60));
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    assert!(driver.cancel_temp_basal());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    driver
}

pub fn profile_change() -> Driver {
    let mut driver = activated("profile_change");
    assert!(driver.temp_basal(30, 60));
    assert!(driver.basal_profile(&profile(&[(0, 24), (720, 30)])));
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    assert!(driver.user_settings());
    driver
}

pub fn suspend_and_resume() -> Driver {
    let mut driver = activated("suspend_and_resume");
    let events = driver.emu.suspend_by_patch(PumpState::HourlyMaxSuspended);
    driver.happened(events);
    driver.check(&["pump", "basal_type", "basal_rate", "basal_seq", "seq", "reservoir"]);
    assert!(driver.clear_alarm(4));
    assert!(driver.resume());
    driver.check(&["pump", "tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    driver
}

pub fn record_sync_after_a_gap() -> Driver {
    let mut driver = activated("record_sync_after_a_gap");
    assert_eq!(driver.bolus(10, None), "DELIVERED");
    assert!(driver.temp_basal(25, 30));
    driver.disconnect();
    // Nobody listens: the temporary basal ends, and the patch writes a daily total.
    driver.wait(45 * 60_000);
    let events = driver.emu.close_day();
    driver.happened(events);
    assert!(driver.connect());
    driver.check(&["pump", "tbr", "basal_type", "basal_rate", "basal_seq", "seq", "delivered"]);
    assert!(driver.sync_records());
    driver.check(&["synced", "last_bolus"]);
    driver
}

pub fn deactivate() -> Driver {
    let mut driver = activated("deactivate");
    assert!(driver.temp_basal(25, 30));
    assert!(driver.deactivate());
    driver.check(&["pump", "seq"]);
    driver
}

pub fn wait_answer() -> Driver {
    let mut driver = activated("wait_answer");
    driver.emu.faults().wait_before_next_answer(0);
    assert!(driver.temp_basal(25, 30));
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    driver
}

/// The answer of set bolus is lost. The patch gives the whole bolus; the driver cannot know.
/// After a new connect the status and the record tell what was given.
pub fn lost_bolus_ack() -> Driver {
    let mut driver = activated("lost_bolus_ack");
    driver.emu.faults().lose_bolus_ack();
    assert_eq!(driver.bolus(10, None), "SEND_FAILED");
    assert!(driver.connect());
    driver.check(&["pump", "delivered", "bolus_done", "seq"]);
    assert!(driver.sync_records());
    driver.check(&["synced", "last_bolus"]);
    driver
}

pub fn dropped_write() -> Driver {
    let mut driver = activated("dropped_write");
    assert!(driver.temp_basal(25, 30));
    driver.emu.faults().drop_next_writes(1);
    assert!(!driver.cancel_temp_basal());
    assert!(driver.connect());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    assert!(driver.cancel_temp_basal());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq"]);
    driver
}

/// The answer of set temp basal has a wrong checksum. The patch runs the temporary basal; the
/// driver drops the link and reads the truth back after a new connect.
pub fn corrupt_answer() -> Driver {
    let mut driver = activated("corrupt_answer");
    driver.emu.faults().corrupt_next_answer();
    assert!(!driver.temp_basal(25, 30));
    assert!(driver.connect());
    driver.check(&["tbr", "basal_type", "basal_rate", "basal_seq", "seq"]);
    driver
}

pub fn link_drop_in_record_answer() -> Driver {
    let mut driver = activated("link_drop_in_record_answer");
    assert_eq!(driver.bolus(10, None), "DELIVERED");
    driver.emu.faults().drop_link_in_answer_after(1);
    assert!(!driver.sync_records());
    assert!(driver.connect());
    assert!(driver.sync_records());
    driver.check(&["synced", "last_bolus", "seq"]);
    driver
}

pub fn repeated_notification() -> Driver {
    let mut driver = activated("repeated_notification");
    driver.emu.faults().repeat_next_notification();
    assert_eq!(driver.bolus(4, None), "DELIVERED");
    driver.check(&["delivered", "bolus_done", "seq"]);
    driver
}

pub fn wrong_token() -> Driver {
    let mut driver = activated("wrong_token");
    driver.disconnect();
    driver.set_token(99);
    assert!(!driver.connect());
    driver.set_token(TOKEN);
    assert!(driver.connect());
    driver.check(&["pump", "patch", "seq"]);
    driver
}

/// Every scenario of the transcript file, in the order of the file.
pub fn all() -> Vec<fn() -> Driver> {
    vec![
        pair_and_activate,
        set_time_on_connect,
        bolus_to_the_end,
        bolus_stopped,
        temp_basal_ends_by_itself,
        temp_basal_replaced_and_cancelled,
        profile_change,
        suspend_and_resume,
        record_sync_after_a_gap,
        deactivate,
        wait_answer,
        lost_bolus_ack,
        dropped_write,
        corrupt_answer,
        link_drop_in_record_answer,
        repeated_notification,
        wrong_token,
    ]
}
