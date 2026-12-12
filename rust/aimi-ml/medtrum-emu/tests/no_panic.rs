// Medtrum patch emulator for tests - MTRDIAB
//! The emulator must not panic, whatever a driver writes and whenever. These runs give it random
//! packets, framed commands of every op code with random parameters, random time steps, hooks
//! and failure switches. They start from each of the four start states and from an activated
//! patch; the random commands and hooks then take the patch through the other states.

mod common;

use common::scenarios::{activated, activated_with};
use common::Driver;
use medtrum_core::{crc8, PumpState};
use medtrum_emu::{BolusEnd, Config, Emulator, Firmware, Out, StartState, Timing};

/// SplitMix64, written out so that the inputs never depend on a library.
struct Random(u64);

impl Random {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    }

    fn below(&mut self, bound: u64) -> u64 {
        self.next() % bound
    }

    fn bytes(&mut self, len: usize) -> Vec<u8> {
        (0..len).map(|_| self.next() as u8).collect()
    }
}

/// A packet of one command with any op code and any parameters, with good checksums, so that
/// it gets past the frame and into the command code.
fn framed(random: &mut Random, sequence: u8) -> Vec<u8> {
    let op_code = if random.below(4) == 0 { random.next() as u8 } else { [3u8, 4, 5, 6, 10, 11, 12, 16, 18, 19, 20, 21, 24, 25, 29, 31, 35, 99, 115][random.below(19) as usize] };
    let len = random.below(15) as usize;
    let parameters = random.bytes(len);
    let mut packet = vec![(parameters.len() + 5) as u8, op_code, sequence, 0];
    packet.extend_from_slice(&parameters);
    packet.push(crc8(&packet));
    packet.push(0);
    packet
}

fn storm(emulator: &mut Emulator, random: &mut Random, rounds: usize) -> usize {
    let mut seen = 0;
    for round in 0..rounds {
        let events = match random.below(10) {
            0 => {
                let len = random.below(24) as usize;
                emulator.write(&random.bytes(len))
            }
            1 => emulator.advance(random.below(4_000_000)),
            2 => emulator.advance(random.below(200)),
            3 => {
                if random.below(8) == 0 {
                    emulator.disconnect();
                }
                emulator.connect();
                Vec::new()
            }
            4 => match random.below(7) {
                0 => emulator.suspend_by_patch(PumpState::ALL[random.below(25) as usize]).unwrap_or_default(),
                1 => emulator.fault(PumpState::ALL[random.below(25) as usize]).unwrap_or_default(),
                2 => emulator.close_day().unwrap_or_default(),
                4 => emulator.write_other_record(random.below(14) as u8).unwrap_or_default(),
                3 => emulator.set_alarm_flags(random.next() as u16),
                _ => {
                    match random.below(9) {
                        0 => emulator.faults().drop_next_writes(random.below(3) as u32),
                        1 => emulator.faults().drop_next_answer(),
                        2 => emulator.faults().drop_link_in_answer_after(random.below(3) as usize),
                        3 => emulator.faults().late_next_answer(random.below(5_000)),
                        4 => emulator.faults().repeat_next_notification(),
                        5 => emulator.faults().corrupt_next_answer(),
                        6 => emulator.faults().notification_in_next_answer(),
                        7 => emulator.faults().fail_next_connects(random.below(3) as u32),
                        _ => emulator.faults().wait_before_next_answer(random.below(2_000)),
                    }
                    Vec::new()
                }
            },
            _ => emulator.write(&framed(random, round as u8)),
        };
        for event in &events {
            match &event.out {
                // Every answer packet has a header and a checksum; a notification has a state byte.
                Out::Indication(packet) => assert!(packet.len() >= 6 && packet.len() <= 20, "an answer packet of {} bytes", packet.len()),
                Out::Notification(bytes) => assert!(!bytes.is_empty()),
                Out::LinkDown => {}
            }
        }
        seen += events.len();
        // What the patch holds stays possible.
        let patch = emulator.patch();
        assert!(usize::from(patch.sequence()) == patch.records().len());
        assert!(patch.bolus().is_none_or(|bolus| bolus.delivered_steps < bolus.amount_steps));
    }
    seen
}

#[test]
fn random_packets_and_time_steps_never_panic() {
    let mut random = Random(0x6d65_6474_7275_6d36);
    let mut seen = 0;
    for start in [StartState::NoPatch, StartState::Idle, StartState::Filled, StartState::Primed] {
        for reservoir in [0u16, 3, 4000, u16::MAX] {
            let config = Config {
                initial_state: start,
                reservoir_steps: reservoir,
                prime_millis: random.below(3) * 500,
                bolus_step_millis: random.below(3),
                firmware: Firmware::ALL[random.below(3) as usize],
                timing: if random.below(2) == 0 { Timing::Field } else { Timing::Quiet },
                bolus_end: if random.below(2) == 0 { BolusEnd::WithStorage } else { BolusEnd::StorageLater },
                ..Config::default()
            };
            let mut emulator = Emulator::new(config);
            seen += storm(&mut emulator, &mut random, 3_000);
        }
    }
    assert!(seen > 1_000, "the storm made the emulator send {seen} things");
}

#[test]
fn random_packets_into_an_activated_patch_never_panic() {
    let mut random = Random(0x7036_656d_756c_6174);
    let mut seen = 0;
    for _ in 0..8 {
        let Driver { mut emu, .. } = activated("storm");
        seen += storm(&mut emu, &mut random, 6_000);
    }
    assert!(seen > 5_000, "the storm made the emulator send {seen} things");
}

/// The largest time steps and the largest lengths: no sum and no product may overflow, and a
/// step of any length must end.
///
/// These runs use the quiet timing. With the timing of the field logs and a link that is up,
/// the patch sends a notification every 8 seconds for as long as the time goes on, so the
/// number of events of a step has no bound but the length of the step.
#[test]
fn the_largest_time_steps_and_lengths_never_panic() {
    let quiet = || Config { timing: Timing::Quiet, ..Config::default() };
    // A clock that is set after a step near the largest number, and then the largest step.
    for step in [1u64 << 62, 1 << 63, u64::MAX] {
        let mut driver = activated_with("huge_step", quiet());
        driver.emu.advance(step);
        assert_eq!(driver.emu.patch().pump_state(), PumpState::ReservoirEmpty, "the basal ran until the reservoir was empty");
        // Set time (type 2, a time) and set time zone (an offset, a time), then a read of both.
        driver.raw_command(10, &[2, 0xff, 0xff, 0xff, 0xff]);
        driver.raw_command(12, &[0xff, 0x7f, 1, 0, 0, 0]);
        driver.raw_command(11, &[]);
        driver.raw_command(3, &[]);
        driver.emu.advance(u64::MAX);
        let _ = (driver.emu.patch().pump_seconds(), driver.emu.patch().unix_millis(), driver.emu.patch().minute_of_day());
    }

    // The longest priming, bolus step and "ejecting", each with a long step of time.
    let config = Config { prime_millis: u64::MAX / 2, bolus_step_millis: u64::MAX, eject_millis: u64::MAX, ..quiet() };
    let mut driver = Driver::new("huge_lengths", config, 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.emu.advance(u64::MAX / 4);
    // Half of the time: the fifth of ten steps, a little under half of 150.
    assert_eq!((driver.emu.patch().pump_state(), driver.emu.patch().prime_progress()), (PumpState::Priming, 74));
    driver.emu.advance(u64::MAX / 4 + 2);
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Primed);
    assert!(driver.activate(&common::scenarios::day_profile()));
    driver.emu.advance(u64::MAX);
    assert_eq!(driver.emu.patch().now_millis(), u64::MAX, "the time stands at the largest number");
    assert_eq!(driver.emu.patch().pump_state(), PumpState::Active);
    assert_eq!(driver.emu.advance(u64::MAX), [], "and a further step does nothing and ends");

    // A profile of 48 entries that all have the rate 0, and the longest temporary basal with
    // the rate 0: no insulin is given. The temporary basal runs across every full hour in one
    // piece, so a step to its end makes one notification.
    let flat: Vec<(u16, u16)> = (0..48).map(|entry| (entry * 30, 0)).collect();
    let mut driver = Driver::new("flat_profile", quiet(), 0);
    assert!(driver.connect());
    assert!(driver.prime());
    driver.wait(11_000);
    assert!(driver.activate(&common::profile(&flat)));
    assert!(driver.temp_basal(0, u16::MAX));
    driver.wait(1_000);
    assert_eq!(driver.emu.advance(u64::from(u16::MAX) * 60_000 - 1_000).len(), 1, "only the end of the temporary basal");
    assert_eq!(driver.emu.patch().sequence(), 3);
    // After it the basal of the profile is cut at each full hour. The emulator writes a
    // record each time until its history is full, and stops there: a step of any length ends.
    driver.emu.disconnect();
    assert_eq!(driver.emu.advance(1 << 62), [], "no link, so nothing is sent");
    assert!(driver.emu.patch().history_full());
    assert_eq!(driver.emu.patch().sequence(), u16::MAX);
    assert_eq!(driver.emu.patch().reservoir_steps(), 4000);
    assert_eq!(driver.emu.advance(u64::MAX), []);
}

#[test]
fn every_single_packet_of_one_or_two_bytes_and_every_op_code_is_taken() {
    let Driver { mut emu, .. } = activated("every_op_code");
    for first in 0..=255u8 {
        emu.write(&[first]);
        for second in [0u8, 1, 5, 255] {
            emu.write(&[first, second]);
        }
        // Every op code with no parameters, and with parameters that are too long.
        for parameters in [0usize, 1, 14] {
            let mut packet = vec![(parameters + 5) as u8, first, 0, 0];
            packet.extend(vec![first; parameters]);
            packet.push(crc8(&packet));
            packet.push(0);
            emu.write(&packet);
            emu.advance(50);
        }
    }
    assert!(emu.patch().commands() >= 3 * 256 - 3);
}
