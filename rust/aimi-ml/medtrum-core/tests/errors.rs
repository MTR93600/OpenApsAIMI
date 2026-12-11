// Medtrum driver core - MTRDIAB
//! One case for every variant of every public error list of this crate, and the rules of the
//! dose types that a caller must be able to trust.
//!
//! For each error list there are two functions with a `match` that has no `_` arm: `after`,
//! which gives the variants one after the other, and `provoke`, which makes one variant happen.
//! A new variant does not build until it is in both, so it cannot be added without a case.

mod common;

use common::through_read_data;
use medtrum_core::{
    activate, cancel_temp_basal, crc8, get_record, get_time, parse_notification, parse_status, pump_seconds_from_unix_millis,
    set_basal_profile, set_bolus, set_patch, set_temp_basal, set_time_zone, synchronize, Ack, AlarmSetting, AnswerError, ApplyError,
    BasalContext, BasalEntry, BasalProfile, Command, CommandPackets, EncodeError, Handover, HandoverError, KotlinOutcome, Link, Message,
    Minutes, NotReady, NotificationError, Packet, PatchId, PatchIdError, PatchSettings, ProfileError, ReadData, ReadError, RecordIndex,
    Request, Sent, SessionToken, State, StatusError, Steps, StepsError, StepsPerHour, StoredProfile, TimeError, Units, UnitsPerHour,
    UnixMillis, MAX_MESSAGE_LEN,
};
use std::num::NonZeroU16;

/// Gives `bytes` to `read` as a complete answer: as packets with good checksums that went
/// through `ReadData` and its checked door. From outside the crate there is no other way to a
/// `Message`.
fn answer<R>(bytes: &[u8], read: impl FnOnce(Message<'_>) -> R) -> R {
    through_read_data(bytes, read).expect("a message of 3 to 255 bytes")
}

/// Runs `provoke` for every variant that `after` gives and checks that this very error comes.
/// Returns the number of variants.
fn every_variant<E: Copy + PartialEq + std::fmt::Debug>(after: fn(Option<E>) -> Option<E>, provoke: fn(E) -> Option<E>) -> usize {
    let mut count = 0usize;
    let mut wanted = after(None);
    while let Some(error) = wanted {
        assert_eq!(provoke(error), Some(error), "the case of {error:?} does not give this error");
        count += 1;
        wanted = after(wanted);
    }
    count
}

fn entry(rate: u16, start: u16) -> BasalEntry {
    BasalEntry { rate: StepsPerHour::new(rate), start: Minutes::new(start) }
}

fn any_settings() -> PatchSettings {
    PatchSettings { expiration: false, alarm_setting: AlarmSetting::LightOnly, hourly_max: Steps::new(800), daily_max: Steps::new(3600) }
}

/// A profile of `count` entries, one every 10 minutes from 00:00 on.
fn profile_of(count: u16) -> BasalProfile {
    let entries: Vec<BasalEntry> = (0..count).map(|index| entry(20, index * 10)).collect();
    BasalProfile::from_entries(&entries).unwrap()
}

// ---- StepsError ----

fn steps_after(error: Option<StepsError>) -> Option<StepsError> {
    match error {
        None => Some(StepsError::NotANumber),
        Some(StepsError::NotANumber) => Some(StepsError::Negative),
        Some(StepsError::Negative) => Some(StepsError::TooLarge),
        Some(StepsError::TooLarge) => None,
    }
}

fn steps_provoke(error: StepsError) -> Option<StepsError> {
    match error {
        StepsError::NotANumber => Units::new(f64::NAN).to_steps().err(),
        StepsError::Negative => Units::new(-0.01).to_steps().err(),
        StepsError::TooLarge => Units::new(3276.8).to_steps().err(),
    }
}

#[test]
fn every_steps_error_has_a_case() {
    assert_eq!(every_variant(steps_after, steps_provoke), 3);
}

#[test]
fn the_three_conversions_refuse_the_same_values() {
    for value in [f64::NAN, -0.01, -0.024, -0.025, -0.05, -1.0, -f64::MIN_POSITIVE, f64::NEG_INFINITY, 3276.8, 1e300, f64::INFINITY] {
        let rounded = Units::new(value).to_steps().unwrap_err();
        assert_eq!(Units::new(value).to_steps_cut().unwrap_err(), rounded, "{value}");
        assert_eq!(UnitsPerHour::new(value).to_steps().unwrap_err(), rounded, "{value}");
    }
}

#[test]
fn every_value_under_zero_is_refused_also_the_ones_that_round_to_zero() {
    // The Kotlin code gives 0 steps for these.
    for value in [-0.01, -0.02, -0.024, -0.025, -f64::MIN_POSITIVE, -5e-324] {
        assert_eq!(Units::new(value).to_steps(), Err(StepsError::Negative), "{value}");
        assert_eq!(Units::new(value).to_steps_cut(), Err(StepsError::Negative), "{value}");
        assert_eq!(UnitsPerHour::new(value).to_steps(), Err(StepsError::Negative), "{value}");
    }
}

#[test]
fn negative_zero_is_zero() {
    assert_eq!(Units::new(-0.0).to_steps(), Ok(Steps::new(0)));
    assert_eq!(Units::new(-0.0).to_steps_cut(), Ok(Steps::new(0)));
    assert_eq!(UnitsPerHour::new(-0.0).to_steps(), Ok(StepsPerHour::new(0)));
}

#[test]
fn the_caller_sees_the_steps_before_it_builds_a_bolus() {
    // 0.075 / 0.05 is just under 1.5 in floating point: 1 step, which is 0.05 U and not 0.075 U.
    let steps = Units::new(0.075).to_steps().unwrap();
    assert_eq!(steps, Steps::new(1));
    assert_eq!(steps.units().get(), 0.05);
    // A middle value goes to the even step.
    assert_eq!(Units::new(0.025).to_steps(), Ok(Steps::new(0)));
    assert_eq!(Units::new(0.125).to_steps(), Ok(Steps::new(2)));
    // Cut, not rounded: 0.09 U is 1 step and 0.049 U is none.
    assert_eq!(Units::new(0.09).to_steps_cut(), Ok(Steps::new(1)));
    assert_eq!(Units::new(0.049).to_steps_cut(), Ok(Steps::new(0)));
    // The ends of the 2 bytes.
    assert_eq!(Units::new(3276.75).to_steps(), Ok(Steps::new(u16::MAX)));
    assert_eq!(Units::new(3276.8).to_steps(), Err(StepsError::TooLarge));
}

// ---- EncodeError ----

fn encode_after(error: Option<EncodeError>) -> Option<EncodeError> {
    match error {
        None => Some(EncodeError::ZeroBolus),
        Some(EncodeError::ZeroBolus) => Some(EncodeError::ZeroDuration),
        Some(EncodeError::ZeroDuration) => Some(EncodeError::ZeroHourlyMax),
        Some(EncodeError::ZeroHourlyMax) => Some(EncodeError::ZeroDailyMax),
        Some(EncodeError::ZeroDailyMax) => Some(EncodeError::UtcOffsetTooLow),
        Some(EncodeError::UtcOffsetTooLow) => Some(EncodeError::UtcOffsetTooHigh),
        Some(EncodeError::UtcOffsetTooHigh) => Some(EncodeError::TooLong),
        Some(EncodeError::TooLong) => None,
    }
}

fn encode_provoke(error: EncodeError) -> Option<EncodeError> {
    match error {
        EncodeError::ZeroBolus => set_bolus(Steps::new(0)).err(),
        EncodeError::ZeroDuration => set_temp_basal(StepsPerHour::new(20), Minutes::new(0)).err(),
        EncodeError::ZeroHourlyMax => set_patch(&PatchSettings { hourly_max: Steps::new(0), ..any_settings() }).err(),
        EncodeError::ZeroDailyMax => set_patch(&PatchSettings { daily_max: Steps::new(0), ..any_settings() }).err(),
        EncodeError::UtcOffsetTooLow => set_time_zone(-32769, 0).err(),
        // 34208 - 1440 is 32768, one over 16 bits with a sign.
        EncodeError::UtcOffsetTooHigh => set_time_zone(34208, 0).err(),
        EncodeError::TooLong => activate(&any_settings(), Steps::new(0), &profile_of(79)).err(),
    }
}

#[test]
fn every_encode_error_has_a_case() {
    assert_eq!(every_variant(encode_after, encode_provoke), 7);
}

#[test]
fn a_pump_limit_of_zero_is_not_built_and_the_top_has_no_bound() {
    let with = |hourly: u16, daily: u16| PatchSettings { hourly_max: Steps::new(hourly), daily_max: Steps::new(daily), ..any_settings() };
    let profile = profile_of(3);
    // Set patch and activate refuse the same settings, the hourly limit first.
    for (hourly, daily, error) in
        [(0, 3600, EncodeError::ZeroHourlyMax), (800, 0, EncodeError::ZeroDailyMax), (0, 0, EncodeError::ZeroHourlyMax)]
    {
        assert_eq!(set_patch(&with(hourly, daily)).unwrap_err(), error, "set patch {hourly} {daily}");
        assert_eq!(activate(&with(hourly, daily), Steps::new(0), &profile).unwrap_err(), error, "activate {hourly} {daily}");
    }
    // In activate a limit of zero is told before a profile that is too long.
    assert_eq!(activate(&with(0, 3600), Steps::new(0), &profile_of(79)).unwrap_err(), EncodeError::ZeroHourlyMax);
    assert_eq!(activate(&with(800, 0), Steps::new(0), &profile_of(79)).unwrap_err(), EncodeError::ZeroDailyMax);
    // One step is the least limit that is built. 3 is the code of the alarm setting.
    assert_eq!(set_patch(&with(1, 1)).unwrap().command().as_bytes(), [35, 3, 1, 0, 1, 0, 0, 0, 12, 0, 0, 30]);
    assert!(activate(&with(1, 1), Steps::new(0), &profile).is_ok());
    // The top has no bound here: the most that the 2 bytes hold is built. A safety layer above
    // this crate must bound it.
    assert_eq!(set_patch(&with(u16::MAX, u16::MAX)).unwrap().command().as_bytes(), [35, 3, 255, 255, 255, 255, 0, 0, 12, 0, 0, 30]);
    assert!(activate(&with(u16::MAX, u16::MAX), Steps::new(0), &profile).is_ok());
    // The insulin of today may be zero: nothing was given yet.
    assert!(activate(&any_settings(), Steps::new(0), &profile).is_ok());
}

#[test]
fn a_bolus_that_rounds_to_nothing_is_not_built() {
    let steps = Units::new(0.02).to_steps().unwrap();
    assert_eq!(steps.get(), 0);
    assert_eq!(set_bolus(steps).unwrap_err(), EncodeError::ZeroBolus);
    assert_eq!(set_bolus(Steps::new(1)).unwrap().command().as_bytes(), [19, 1, 1, 0, 0]);
}

#[test]
fn a_zero_temp_basal_is_built_and_a_length_of_zero_is_not() {
    // A rate of 0 U/h is the command that stops the insulin. It must stay possible.
    let rate = UnitsPerHour::new(0.0).to_steps().unwrap();
    assert_eq!(set_temp_basal(rate, Minutes::new(30)).unwrap().command().as_bytes(), [24, 6, 0, 0, 30, 0]);
    assert_eq!(set_temp_basal(rate, Minutes::new(u16::MAX)).unwrap().command().as_bytes(), [24, 6, 0, 0, 255, 255]);
    assert_eq!(set_temp_basal(rate, Minutes::new(0)).unwrap_err(), EncodeError::ZeroDuration);
    assert_eq!(set_temp_basal(StepsPerHour::new(u16::MAX), Minutes::new(0)).unwrap_err(), EncodeError::ZeroDuration);
}

#[test]
fn this_crate_has_no_dose_ceiling() {
    // The most that each field holds is built. A ceiling is the work of a layer above.
    assert_eq!(set_bolus(Steps::new(u16::MAX)).unwrap().command().as_bytes(), [19, 1, 255, 255, 0]);
    assert_eq!(set_temp_basal(StepsPerHour::new(u16::MAX), Minutes::new(1)).unwrap().command().as_bytes(), [24, 6, 255, 255, 1, 0]);
    assert!(BasalProfile::from_entries(&[entry(0xfff, 0)]).is_ok());
}

// ---- ProfileError ----

fn profile_after(error: Option<ProfileError>) -> Option<ProfileError> {
    match error {
        None => Some(ProfileError::TooManyEntries),
        Some(ProfileError::TooManyEntries) => Some(ProfileError::Empty),
        Some(ProfileError::Empty) => Some(ProfileError::FirstStartNotMidnight),
        Some(ProfileError::FirstStartNotMidnight) => Some(ProfileError::StartPastDay),
        Some(ProfileError::StartPastDay) => Some(ProfileError::StartNotIncreasing),
        Some(ProfileError::StartNotIncreasing) => Some(ProfileError::RateTooLarge),
        Some(ProfileError::RateTooLarge) => None,
    }
}

fn profile_provoke(error: ProfileError) -> Option<ProfileError> {
    let entries: Vec<BasalEntry> = match error {
        ProfileError::TooManyEntries => (0..83).map(|index| entry(20, index * 10)).collect(),
        ProfileError::Empty => Vec::new(),
        ProfileError::FirstStartNotMidnight => vec![entry(20, 1), entry(20, 60)],
        ProfileError::StartPastDay => vec![entry(20, 0), entry(20, 1440)],
        ProfileError::StartNotIncreasing => vec![entry(20, 0), entry(20, 120), entry(20, 120)],
        ProfileError::RateTooLarge => vec![entry(20, 0), entry(0x1000, 60)],
    };
    BasalProfile::from_entries(&entries).err()
}

#[test]
fn every_profile_error_has_a_case() {
    assert_eq!(every_variant(profile_after, profile_provoke), 6);
}

#[test]
fn the_shape_of_a_profile_is_checked_at_its_edges() {
    // The last minute of the day is a legal start; a rate of zero is a legal rate.
    let profile = BasalProfile::from_entries(&[entry(0, 0), entry(0xfff, 1439)]).unwrap();
    assert_eq!(profile.as_bytes(), [2, 0, 0, 0, 0x9f, 0xf5, 0xff]);
    assert_eq!(BasalProfile::from_entries(&[entry(20, 0), entry(20, 60), entry(20, 59)]).unwrap_err(), ProfileError::StartNotIncreasing);
    assert_eq!(BasalProfile::from_entries(&[entry(20, 1440)]).unwrap_err(), ProfileError::FirstStartNotMidnight);
    assert_eq!(BasalProfile::from_entries(&[entry(20, 0), entry(20, u16::MAX)]).unwrap_err(), ProfileError::StartPastDay);
    // In one entry the start is looked at before the rate.
    assert_eq!(BasalProfile::from_entries(&[entry(20, 0), entry(0x1000, 0)]).unwrap_err(), ProfileError::StartNotIncreasing);
    // Every profile fits in set basal profile.
    assert!(set_basal_profile(&profile_of(82)).is_ok());
    // Seconds are cut to minutes the Kotlin way.
    assert_eq!(Minutes::from_seconds_cut(119), Some(Minutes::new(1)));
    assert_eq!(Minutes::from_seconds_cut(65_535 * 60 + 59), Some(Minutes::new(u16::MAX)));
    assert_eq!(Minutes::from_seconds_cut(65_536 * 60), None);
}

// ---- AnswerError ----

fn answer_after(error: Option<AnswerError>) -> Option<AnswerError> {
    match error {
        None => Some(AnswerError::TooShort),
        Some(AnswerError::TooShort) => Some(AnswerError::WrongOpCode { got: 4 }),
        Some(AnswerError::WrongOpCode { .. }) => Some(AnswerError::Waiting),
        Some(AnswerError::Waiting) => Some(AnswerError::PumpError { code: 1 }),
        Some(AnswerError::PumpError { .. }) => Some(AnswerError::UnknownPumpState(7)),
        Some(AnswerError::UnknownPumpState(_)) => Some(AnswerError::UnknownBasalType(42)),
        Some(AnswerError::UnknownBasalType(_)) => Some(AnswerError::UnknownBolusType(4)),
        Some(AnswerError::UnknownBolusType(_)) => Some(AnswerError::Truncated),
        Some(AnswerError::Truncated) => None,
    }
}

/// The head of a get record answer with a good header, for a record of type `record_type`.
fn record_head(record_type: u8) -> Vec<u8> {
    let mut message = vec![0, 99, 0, 0, 0, 0, 170, 0, record_type, 0];
    message.extend_from_slice(&[0x0d, 0x0c, 0x0b, 0x0a, 0x34, 0x12, 0x01, 0x00]);
    message
}

fn answer_provoke(error: AnswerError) -> Option<AnswerError> {
    let (_, time) = get_time().into_parts();
    match error {
        AnswerError::TooShort => answer(&[0, 11, 0, 0, 0], |m| time.decode(m)).err(),
        AnswerError::WrongOpCode { got } => answer(&[0, got, 0, 0, 0, 0, 1, 2, 3, 4], |m| time.decode(m)).err(),
        // 16384, lowest byte first.
        AnswerError::Waiting => answer(&[0, 11, 0, 0, 0x00, 0x40], |m| time.decode(m)).err(),
        AnswerError::PumpError { code } => answer(&[0, 11, 0, 0, code as u8, (code >> 8) as u8], |m| time.decode(m)).err(),
        AnswerError::UnknownPumpState(state) => {
            answer(&[0, 3, 0, 0, 0, 0, state, 0, 0, 0], |m| synchronize().into_parts().1.decode(m, None)).err()
        }
        AnswerError::UnknownBasalType(basal_type) => {
            let mut message = vec![0u8; 17];
            message[1] = 24;
            message[6] = basal_type;
            answer(&message, |m| set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap().into_parts().1.decode(m)).err()
        }
        AnswerError::UnknownBolusType(bolus_type) => {
            let mut message = record_head(1);
            message.push(bolus_type);
            message.extend_from_slice(&[0u8; 27]);
            answer(&message, |m| get_record(RecordIndex::new(1), NonZeroU16::new(0x1234)).into_parts().1.decode(m)).err()
        }
        AnswerError::Truncated => {
            // A bolus record needs 28 bytes; this one has 27.
            let mut message = record_head(1);
            message.extend_from_slice(&[1u8; 27]);
            answer(&message, |m| get_record(RecordIndex::new(1), NonZeroU16::new(0x1234)).into_parts().1.decode(m)).err()
        }
    }
}

#[test]
fn every_answer_error_has_a_case() {
    assert_eq!(every_variant(answer_after, answer_provoke), 8);
}

#[test]
fn every_answer_error_tells_what_kotlin_does() {
    let mut outcomes = Vec::new();
    let mut wanted = answer_after(None);
    while let Some(error) = wanted {
        outcomes.push(error.kotlin_outcome());
        wanted = answer_after(wanted);
    }
    use KotlinOutcome::{Failed, Throws, Waiting};
    assert_eq!(outcomes, [Failed, Failed, Waiting, Failed, Throws, Throws, Throws, Throws]);
}

#[test]
fn an_answer_to_another_command_is_refused_by_the_request() {
    // A good answer of cancel bolus (op code 20), given to the request of set bolus (19).
    let cancel_bolus_answer = [6, 20, 1, 0, 0, 0];
    let (_, expected): (Command, _) = set_bolus(Steps::new(20)).unwrap().into_parts();
    assert_eq!(answer(&cancel_bolus_answer, |m| expected.decode(m)), Err(AnswerError::WrongOpCode { got: 20 }));
    assert!(answer(&[6, 19, 1, 0, 0, 0], |m| expected.decode(m)).is_ok());
    // An answer can come twice ("wait", then "good"): the same value reads both.
    assert_eq!(answer(&[6, 19, 1, 0, 0x00, 0x40], |m| expected.decode(m)), Err(AnswerError::Waiting));
    assert!(answer(&[6, 19, 1, 0, 0, 0], |m| expected.decode(m)).is_ok());
}

// ---- NotReady: the checked way out of ReadData ----

fn not_ready_after(error: Option<NotReady>) -> Option<NotReady> {
    match error {
        None => Some(NotReady::Failed),
        Some(NotReady::Failed) => Some(NotReady::Incomplete),
        Some(NotReady::Incomplete) => None,
    }
}

/// The one packet of a short answer, as the pump sends it and as the write side of this crate
/// builds a short command: the header (size, op code, sequence number, packet index 0), the
/// data, the CRC8 of all bytes before, then one byte 0. The size byte is `size`.
fn one_packet(size: u8, op_code: u8, data: &[u8]) -> Vec<u8> {
    let mut packet = vec![size, op_code, 1, 0];
    packet.extend_from_slice(data);
    packet.push(crc8(&packet));
    packet.push(0);
    packet
}

/// The answer of the pump to a set bolus that it refuses with the error code 256 (bytes 0, 1).
fn refused_bolus_packet() -> Vec<u8> {
    one_packet(7, 19, &[0x00, 0x01])
}

fn not_ready_provoke(error: NotReady) -> Option<NotReady> {
    match error {
        NotReady::Failed => {
            let mut packet = refused_bolus_packet();
            packet[5] ^= 0x01;
            ReadData::new(&packet).ok()?.message().err()
        }
        // The size byte tells 20 bytes and 7 came. The checksum is good.
        NotReady::Incomplete => ReadData::new(&one_packet(20, 19, &[0, 0])).ok()?.message().err(),
    }
}

#[test]
fn every_not_ready_reason_has_a_case() {
    assert_eq!(every_variant(not_ready_after, not_ready_provoke), 2);
}

#[test]
fn a_refusal_of_the_pump_with_one_bit_flipped_is_not_read_as_good() {
    let (_, expected) = set_bolus(Steps::new(20)).unwrap().into_parts();
    // As the pump sent it: complete, not failed, and read as the refusal that it is.
    let sent = ReadData::new(&refused_bolus_packet()).unwrap();
    assert!(sent.all_data_received() && !sent.failed());
    assert_eq!(expected.decode(sent.message().unwrap()), Err(AnswerError::PumpError { code: 256 }));
    // One bit of the error code flipped on the wire: the bytes now say "good" (code 0) for the
    // right op code. Only the checksum tells that they are wrong.
    let mut packet = refused_bolus_packet();
    packet[5] ^= 0x01;
    let received = ReadData::new(&packet).unwrap();
    assert!(received.all_data_received());
    assert!(received.failed());
    assert_eq!(received.unchecked_data()[..6], [7, 19, 1, 0, 0, 0]);
    // There is no message, so there is nothing that `decode` could read as `Ack`.
    assert_eq!(received.message(), Err(NotReady::Failed));
    // The same for every single bit of the packet.
    let mut refused = 0usize;
    for at in 0..packet.len() {
        for bit in 0..8 {
            let mut changed = refused_bolus_packet();
            changed[at] ^= 1 << bit;
            let Ok(received) = ReadData::new(&changed) else { continue };
            match received.message() {
                Err(_) => refused += 1,
                Ok(message) => panic!("one bit flipped at byte {at} gives a message: {:?}", expected.decode(message)),
            }
        }
    }
    assert_eq!(refused, packet.len() * 8);
}

#[test]
fn an_answer_that_is_not_all_there_is_not_read() {
    let (_, expected) = set_bolus(Steps::new(20)).unwrap().into_parts();
    // A good "good" answer whose size byte tells that more bytes will come. Its checksum is good.
    let waiting = ReadData::new(&one_packet(20, 19, &[0, 0])).unwrap();
    assert!(!waiting.failed());
    assert!(!waiting.all_data_received());
    assert_eq!(waiting.unchecked_data()[..6], [20, 19, 1, 0, 0, 0]);
    assert_eq!(waiting.message(), Err(NotReady::Incomplete));
    // The first packet of a long answer alone, then all of it.
    let message: Vec<u8> = [30u8, 19, 1, 1, 0, 0].into_iter().chain(7..31).collect();
    let packets = common::packets_of(&message).unwrap();
    assert_eq!(packets.len(), 2);
    let mut long = ReadData::new(&packets[0]).unwrap();
    assert_eq!(long.message(), Err(NotReady::Incomplete));
    long.add_data(&packets[1]).unwrap();
    assert!(expected.decode(long.message().unwrap()).is_ok());
    assert_eq!(long.message().unwrap().as_bytes(), message);
    // A failure is told before a missing part: the size byte may be one of the wrong bytes.
    let mut first = packets[0].clone();
    first[7] ^= 0x10;
    assert_eq!(ReadData::new(&first).unwrap().message(), Err(NotReady::Failed));
    // A next packet with a wrong index fails the message for good.
    let mut wrong_index = ReadData::new(&packets[0]).unwrap();
    wrong_index.add_data(&common::packets_of(&message[..19]).unwrap()[0]).unwrap();
    assert_eq!(wrong_index.message(), Err(NotReady::Failed));
}

// ---- PatchIdError: the patch id of the activate answer ----

fn patch_id_after(error: Option<PatchIdError>) -> Option<PatchIdError> {
    match error {
        None => Some(PatchIdError::Zero),
        Some(PatchIdError::Zero) => Some(PatchIdError::TooLarge { got: 65536 }),
        Some(PatchIdError::TooLarge { .. }) => None,
    }
}

/// The known patch id that a good activate answer with the patch id `patch_id` gives.
fn activated_patch_id(patch_id: u32) -> Result<NonZeroU16, PatchIdError> {
    let mut message = vec![0, 18, 0, 0, 0, 0];
    message.extend_from_slice(&patch_id.to_le_bytes());
    // The pump time, then the basal that runs: type 1, 20 steps, sequence 1, patch 1, start 0.
    message.extend_from_slice(&[0, 0, 0, 0, 1, 20, 0, 1, 0, 1, 0, 0, 0, 0, 0]);
    let (_, expected) = activate(&any_settings(), Steps::new(0), &profile_of(1)).unwrap().into_parts();
    let activated = answer(&message, |m| expected.decode(m)).unwrap();
    assert_eq!(activated.raw_patch_id(), patch_id);
    activated.known_patch_id()
}

fn patch_id_provoke(error: PatchIdError) -> Option<PatchIdError> {
    match error {
        PatchIdError::Zero => activated_patch_id(0).err(),
        PatchIdError::TooLarge { got } => activated_patch_id(got).err(),
    }
}

#[test]
fn every_patch_id_error_has_a_case() {
    assert_eq!(every_variant(patch_id_after, patch_id_provoke), 2);
}

#[test]
fn the_patch_id_of_activate_is_known_only_when_it_fits_2_bytes_and_is_not_zero() {
    assert_eq!(activated_patch_id(0), Err(PatchIdError::Zero));
    assert_eq!(activated_patch_id(1), Ok(NonZeroU16::new(1).unwrap()));
    assert_eq!(activated_patch_id(0x1234), Ok(NonZeroU16::new(0x1234).unwrap()));
    assert_eq!(activated_patch_id(65535), Ok(NonZeroU16::new(65535).unwrap()));
    // A plain cast would give 0 ("no patch id"), 1 and 0x1234 for these three.
    assert_eq!(activated_patch_id(65536), Err(PatchIdError::TooLarge { got: 65536 }));
    assert_eq!(activated_patch_id(65537), Err(PatchIdError::TooLarge { got: 65537 }));
    assert_eq!(activated_patch_id(0x0001_1234), Err(PatchIdError::TooLarge { got: 0x0001_1234 }));
    assert_eq!(activated_patch_id(u32::MAX), Err(PatchIdError::TooLarge { got: u32::MAX }));
}

#[test]
fn get_record_writes_zero_for_no_patch_id() {
    // No patch id: the 2 bytes are 0, as Kotlin writes them.
    assert_eq!(get_record(RecordIndex::new(0x0102), None).command().as_bytes(), [99, 2, 1, 0, 0]);
    assert_eq!(get_record(RecordIndex::new(0x0102), NonZeroU16::new(0x1234)).command().as_bytes(), [99, 2, 1, 0x34, 0x12]);
    assert_eq!(get_record(RecordIndex::new(u16::MAX), NonZeroU16::new(u16::MAX)).command().as_bytes(), [99, 255, 255, 255, 255]);
}

// ---- StatusError ----

fn status_after(error: Option<StatusError>) -> Option<StatusError> {
    match error {
        None => Some(StatusError::NoFieldMask),
        Some(StatusError::NoFieldMask) => Some(StatusError::TooShort),
        Some(StatusError::TooShort) => Some(StatusError::BolusOutOfRange),
        Some(StatusError::BolusOutOfRange) => Some(StatusError::PatchIdMismatch { got: 0x1235 }),
        Some(StatusError::PatchIdMismatch { .. }) => Some(StatusError::BasalRateOutOfRange),
        Some(StatusError::BasalRateOutOfRange) => Some(StatusError::ReservoirOutOfRange),
        Some(StatusError::ReservoirOutOfRange) => Some(StatusError::UnknownBasalType(42)),
        Some(StatusError::UnknownBasalType(_)) => Some(StatusError::ExtendedBolusCut),
        Some(StatusError::ExtendedBolusCut) => None,
    }
}

/// A status with a basal field only: type, sequence 0, patch 0x1234, start 0, rate in steps.
fn basal_status(basal_type: u8, rate: u16) -> Vec<u8> {
    let [r0, r1] = rate.to_le_bytes();
    vec![0x08, 0x00, basal_type, 0, 0, 0x34, 0x12, 0, 0, 0, 0, r0, r1, 0]
}

fn status_provoke(error: StatusError) -> Option<StatusError> {
    let known = NonZeroU16::new(0x1234);
    match error {
        StatusError::NoFieldMask => parse_status(&[1], known).err(),
        // The mask names the suspend time and no byte follows.
        StatusError::TooShort => parse_status(&[0x01, 0x00], known).err(),
        // 1001 steps: more than 50 U.
        StatusError::BolusOutOfRange => parse_status(&[0x02, 0x00, 0x01, 0xe9, 0x03], known).err(),
        StatusError::PatchIdMismatch { got } => {
            let [g0, g1] = got.to_le_bytes();
            parse_status(&[0x00, 0x01, 0, 0, g0, g1], known).err()
        }
        // 801 steps: more than 40 U/h.
        StatusError::BasalRateOutOfRange => parse_status(&basal_status(1, 801), known).err(),
        // 8001 steps: more than 400 U.
        StatusError::ReservoirOutOfRange => parse_status(&[0x20, 0x00, 0x41, 0x1f], known).err(),
        StatusError::UnknownBasalType(basal_type) => parse_status(&basal_status(basal_type, 20), known).err(),
        // Only the answer of synchronize takes an extended bolus field out: here it has 1 of 3 bytes.
        StatusError::ExtendedBolusCut => {
            answer(&[0, 3, 0, 0, 0, 0, 32, 0x04, 0x00, 0], |m| synchronize().into_parts().1.decode(m, known)).unwrap().status().err()
        }
    }
}

#[test]
fn every_status_error_has_a_case() {
    assert_eq!(every_variant(status_after, status_provoke), 8);
}

#[test]
fn every_status_error_tells_whether_kotlin_throws() {
    let mut throws = Vec::new();
    let mut wanted = status_after(None);
    while let Some(error) = wanted {
        throws.push(error.kotlin_throws());
        wanted = status_after(wanted);
    }
    assert_eq!(throws, [true, false, false, false, false, false, true, true]);
}

#[test]
fn no_known_patch_id_takes_every_patch_and_a_known_one_takes_only_itself() {
    let storage_of_patch_1235 = [0x00, 0x01, 0x07, 0x00, 0x35, 0x12];
    assert_eq!(parse_status(&storage_of_patch_1235, None).unwrap().storage().unwrap().patch_id(), 0x1235);
    assert_eq!(parse_status(&storage_of_patch_1235, NonZeroU16::new(0x1235)).unwrap().storage().unwrap().patch_id(), 0x1235);
    assert_eq!(parse_status(&storage_of_patch_1235, NonZeroU16::new(0x1234)), Err(StatusError::PatchIdMismatch { got: 0x1235 }));
    // A storage field that tells patch 0 is another patch than a known one.
    assert_eq!(parse_status(&[0x00, 0x01, 0, 0, 0, 0], NonZeroU16::new(1)), Err(StatusError::PatchIdMismatch { got: 0 }));
    assert!(parse_status(&[0x00, 0x01, 0, 0, 0, 0], None).is_ok());
}

#[test]
fn the_bolus_type_is_the_low_7_bits_of_its_byte() {
    for first in 0..=u8::MAX {
        let bolus = parse_status(&[0x02, 0x00, first, 40, 0], None).unwrap().normal_bolus().unwrap();
        assert_eq!(bolus.bolus_type(), first & 0x7f, "first byte {first}");
        assert_eq!(bolus.completed(), first >= 0x80, "first byte {first}");
        assert_eq!(bolus.delivered_steps(), 40);
    }
}

// ---- NotificationError ----

fn notification_after(error: Option<NotificationError>) -> Option<NotificationError> {
    match error {
        None => Some(NotificationError::Empty),
        Some(NotificationError::Empty) => Some(NotificationError::UnknownPumpState(7)),
        Some(NotificationError::UnknownPumpState(_)) => None,
    }
}

fn notification_provoke(error: NotificationError) -> Option<NotificationError> {
    match error {
        NotificationError::Empty => parse_notification(&[], None).err(),
        NotificationError::UnknownPumpState(state) => parse_notification(&[state, 0x20, 0x00, 0xd0, 0x07], None).err(),
    }
}

#[test]
fn every_notification_error_has_a_case() {
    assert_eq!(every_variant(notification_after, notification_provoke), 2);
}

// ---- TimeError ----

fn time_after(error: Option<TimeError>) -> Option<TimeError> {
    match error {
        None => Some(TimeError::BeforePumpEpoch),
        Some(TimeError::BeforePumpEpoch) => Some(TimeError::TooLate),
        Some(TimeError::TooLate) => None,
    }
}

fn time_provoke(error: TimeError) -> Option<TimeError> {
    match error {
        TimeError::BeforePumpEpoch => pump_seconds_from_unix_millis(0).err(),
        TimeError::TooLate => pump_seconds_from_unix_millis(i64::MAX).err(),
    }
}

#[test]
fn every_time_error_has_a_case() {
    assert_eq!(every_variant(time_after, time_provoke), 2);
}

#[test]
fn a_time_at_each_end_of_i64_is_told_as_what_it_is() {
    const EPOCH: i64 = 1_388_534_400_000;
    // Near the lowest number the Kotlin subtraction wraps. Here the time is too early.
    for millis in [i64::MIN, i64::MIN + 1, i64::MIN + EPOCH - 1, i64::MIN + EPOCH, -1, 0, EPOCH - 1000] {
        assert_eq!(pump_seconds_from_unix_millis(millis), Err(TimeError::BeforePumpEpoch), "{millis}");
    }
    // The last 999 milliseconds before 2014 are second 0, as in Kotlin.
    assert_eq!(pump_seconds_from_unix_millis(EPOCH - 999), Ok(0));
    assert_eq!(pump_seconds_from_unix_millis(EPOCH), Ok(0));
    let last = EPOCH + i64::from(u32::MAX) * 1000;
    assert_eq!(pump_seconds_from_unix_millis(last + 999), Ok(u32::MAX));
    for millis in [last + 1000, i64::MAX - 1, i64::MAX] {
        assert_eq!(pump_seconds_from_unix_millis(millis), Err(TimeError::TooLate), "{millis}");
    }
}

// ---- ReadError ----

fn read_after(error: Option<ReadError>) -> Option<ReadError> {
    match error {
        None => Some(ReadError::FirstPacketTooShort),
        Some(ReadError::FirstPacketTooShort) => Some(ReadError::PacketTooShort),
        Some(ReadError::PacketTooShort) => Some(ReadError::TooLong),
        Some(ReadError::TooLong) => None,
    }
}

fn read_provoke(error: ReadError) -> Option<ReadError> {
    match error {
        ReadError::FirstPacketTooShort => ReadData::new(&[1, 2, 3]).err(),
        ReadError::PacketTooShort => ReadData::new(&[100, 1, 2, 0, 9]).ok()?.add_data(&[100, 1, 2, 1]).err(),
        ReadError::TooLong => ReadData::new(&[1u8; MAX_MESSAGE_LEN + 2]).err(),
    }
}

#[test]
fn every_read_error_has_a_case() {
    assert_eq!(every_variant(read_after, read_provoke), 3);
}

// ---- ApplyError and HandoverError ----

/// A handover with made-up values: a paired pump, a patch, and `profile` as the basal profile.
fn handover(profile: &[u8]) -> Handover {
    Handover {
        serial: 0x0a0b_0c0d,
        device_type: 80,
        sw_version: Some([1, 2, 3]),
        patch_id: PatchId::new(0x1234),
        session_token: SessionToken::new(0x1122_3344),
        patch_start_time: UnixMillis::new(1_767_139_200_000),
        current_sequence: RecordIndex::new(100),
        synced_sequence: RecordIndex::new(90),
        basal_profile: StoredProfile::from_bytes(profile).unwrap(),
        time_zone_offset_minutes: 60,
        pump_state_byte: 32,
        last_bolus_time: None,
        last_bolus_units: None,
    }
}

/// One entry of 1.0 U/h from 00:00.
const ONE_ENTRY: [u8; 4] = [1, 0x00, 0x40, 0x01];

fn context(minute: u16) -> BasalContext {
    BasalContext { minute_of_day: Minutes::new(minute), duration_minutes: 0 }
}

fn apply_after(error: Option<ApplyError>) -> Option<ApplyError> {
    match error {
        None => Some(ApplyError::Notification(NotificationError::UnknownPumpState(7))),
        Some(ApplyError::Notification(_)) => Some(ApplyError::Answer(AnswerError::PumpError { code: 5 })),
        Some(ApplyError::Answer(_)) => Some(ApplyError::Status(StatusError::ReservoirOutOfRange)),
        Some(ApplyError::Status(_)) => Some(ApplyError::ProfileCut),
        Some(ApplyError::ProfileCut) => None,
    }
}

fn apply_provoke(error: ApplyError) -> Option<ApplyError> {
    let mut state = State::new();
    match error {
        ApplyError::Notification(_) => {
            state.import_handover(&handover(&ONE_ENTRY)).ok()?;
            let before = state.clone();
            // A state byte that is not in the list, then a good reservoir field.
            let result = state.apply_notification(&[7, 0x20, 0x00, 100, 0], UnixMillis::new(0), context(0));
            assert_eq!(state, before, "a notification that cannot be read must change nothing");
            result.err()
        }
        ApplyError::Answer(_) => {
            state.import_handover(&handover(&ONE_ENTRY)).ok()?;
            let before = state.clone();
            // The pump answers synchronize with the error code 5.
            let message = [13u8, 3, 0, 0, 5, 0, 33, 0x20, 0x00, 100, 0, 0, 0];
            let (_, expected) = synchronize().into_parts();
            let result = answer(&message, |message| state.apply_synchronize(&expected, message, UnixMillis::new(0), context(0)));
            assert_eq!(state, before, "a refused answer must change nothing");
            result.err()
        }
        ApplyError::Status(_) => {
            state.import_handover(&handover(&ONE_ENTRY)).ok()?;
            // A reservoir of 8001 steps: more than 400 U.
            let result = state.apply_notification(&[33, 0x20, 0x00, 0x41, 0x1f], UnixMillis::new(0), context(0));
            // The pump state byte is stored all the same, and nothing else is.
            assert_eq!(state.pump_state().byte(), 33);
            assert_eq!(state.reservoir().get(), 0);
            result.err()
        }
        ApplyError::ProfileCut => {
            // The count byte tells 5 entries and one is there, from 10:00 on.
            state.import_handover(&handover(&[5, 0x58, 0x42, 0x01])).ok()?;
            let before = state.clone();
            let message = [17u8, 25, 0, 0, 0, 0, 1, 20, 0, 101, 0, 0x34, 0x12, 1, 2, 3, 4];
            let basal = answer(&message, |message| cancel_temp_basal().into_parts().1.decode(message)).ok()?;
            // At 10:00 the first entry gives the rate and the answer is taken.
            assert!(state.clone().apply_temp_basal(&basal, context(600)).is_ok());
            let result = state.apply_temp_basal(&basal, context(599));
            assert_eq!(state, before, "a refused answer must change nothing");
            result.err()
        }
    }
}

#[test]
fn every_apply_error_has_a_case() {
    assert_eq!(every_variant(apply_after, apply_provoke), 4);
    assert!(ApplyError::Notification(NotificationError::Empty).kotlin_throws());
    assert!(!ApplyError::Answer(AnswerError::Waiting).kotlin_throws());
    assert!(ApplyError::Answer(AnswerError::UnknownPumpState(7)).kotlin_throws());
    assert!(!ApplyError::Status(StatusError::ReservoirOutOfRange).kotlin_throws());
    assert!(ApplyError::Status(StatusError::UnknownBasalType(42)).kotlin_throws());
    assert!(ApplyError::ProfileCut.kotlin_throws());
}

fn handover_after(error: Option<HandoverError>) -> Option<HandoverError> {
    match error {
        None => Some(HandoverError::NoSerial),
        Some(HandoverError::NoSerial) => Some(HandoverError::UnknownPumpState(7)),
        Some(HandoverError::UnknownPumpState(_)) => Some(HandoverError::BadLastBolus),
        Some(HandoverError::BadLastBolus) => None,
    }
}

fn handover_provoke(error: HandoverError) -> Option<HandoverError> {
    let mut state = State::new();
    state.set_serial(77);
    let before = state.clone();
    let mut bad = handover(&ONE_ENTRY);
    match error {
        HandoverError::NoSerial => bad.serial = 0,
        HandoverError::UnknownPumpState(byte) => bad.pump_state_byte = byte,
        HandoverError::BadLastBolus => bad.last_bolus_units = Some(f64::NAN),
    }
    let result = state.import_handover(&bad);
    assert_eq!(state, before, "a refused handover must change nothing");
    result.err()
}

#[test]
fn every_handover_error_has_a_case() {
    assert_eq!(every_variant(handover_after, handover_provoke), 3);
}

// ---- one command is sent once ----

/// Does not build when `T` can be cloned: the two blanket rules below would both fit.
trait NotClone<Marker> {
    fn checked() {}
}
impl<T> NotClone<()> for T {}
impl<T: Clone> NotClone<u8> for T {}

#[test]
fn a_command_and_its_packets_cannot_be_copied() {
    <Command as NotClone<_>>::checked();
    <Request<Ack> as NotClone<_>>::checked();
    <CommandPackets as NotClone<_>>::checked();
    <Packet as NotClone<_>>::checked();
    // One link has one counter, and a command that got its number is given out once.
    <Link as NotClone<_>>::checked();
    <Sent<Ack> as NotClone<_>>::checked();
}

#[test]
fn the_packet_cutter_takes_the_command_for_good_and_gives_each_packet_once() {
    let (command, _expected) = set_bolus(Steps::new(20)).unwrap().into_parts();
    // `command` is moved here. Using it again does not build.
    let mut packets = CommandPackets::new(command, 5);
    assert_eq!(packets.packet_count(), 1);
    let packet = packets.next_packet().unwrap();
    assert_eq!(packet.as_bytes()[..7], [9, 19, 5, 0, 1, 20, 0]);
    assert!(packets.all_packets_consumed());
    assert!(packets.next_packet().is_none());
}
