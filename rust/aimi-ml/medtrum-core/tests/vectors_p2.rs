// Medtrum driver core - MTRDIAB
//! Slice P2: every line of the command vector file that the Kotlin code wrote must be what this
//! crate gives.

mod common;

use common::{bits, bits32, bytes, check_file, double, hex, outcome_word, same, through_read_data, MIN_FRAMED_LEN};
use medtrum_core::bytes::le_uint;
use medtrum_core::num::{kotlin_round_to_int, kotlin_to_int, steps_to_units, UNITS_PER_STEP};
use medtrum_core::{
    activate, authorize, cancel_bolus, cancel_temp_basal, clear_alarm, get_device_type, get_record, get_time, parse_status, prime,
    pump_seconds_from_unix_millis, pump_seconds_to_unix_millis, resume_pump, set_basal_profile, set_bolus, set_patch, set_temp_basal,
    set_time, set_time_zone, stop_patch, subscribe, synchronize, AlarmSetting, AnswerError, BasalAnswer, BasalEndReason, BasalEntry,
    BasalProfile, BasalType, BolusType, CommandPackets, EncodeError, Message, Minutes, PatchSettings, ProfileError, PumpState,
    RecordIndex, Request, Steps, StepsError, StepsPerHour, TimeError, Units, UnitsPerHour, PUMP_EPOCH_MILLIS,
};
use std::cell::Cell;
use std::num::NonZeroU16;

/// One copy in git, in the Kotlin module. The Kotlin test `MedtrumCoreVectorsTest` builds the
/// same lines from the Kotlin code and compares them with this file. The format is in its header.
const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p2.txt");

/// The number of case lines of each kind. The same numbers are in `MedtrumCoreVectorsTest`.
const EXPECTED_COUNTS: &[(&str, usize)] = &[
    ("dec activate", 149),
    ("dec authorize", 81),
    ("dec cancel_bolus", 67),
    ("dec cancel_temp_basal", 141),
    ("dec clear_alarm", 67),
    ("dec get_device_type", 81),
    ("dec get_time", 80),
    ("dec prime", 67),
    ("dec resume_pump", 67),
    ("dec set_basal_profile", 141),
    ("dec set_bolus", 67),
    ("dec set_patch", 67),
    ("dec set_temp_basal", 141),
    ("dec set_time", 67),
    ("dec set_time_zone", 67),
    ("dec stop_patch", 80),
    ("dec subscribe", 67),
    ("enc activate", 259),
    ("enc authorize", 30),
    ("enc cancel_bolus", 1),
    ("enc cancel_temp_basal", 1),
    ("enc clear_alarm", 24),
    ("enc get_device_type", 1),
    ("enc get_record", 52),
    ("enc get_time", 1),
    ("enc prime", 1),
    ("enc profile", 96),
    ("enc resume_pump", 1),
    ("enc set_basal_profile", 96),
    ("enc set_bolus", 1151),
    ("enc set_patch", 99),
    ("enc set_temp_basal", 1194),
    ("enc set_time", 61),
    ("enc set_time_zone", 128),
    ("enc stop_patch", 1),
    ("enc subscribe", 1),
    ("enc synchronize", 1),
    ("le float", 50),
    ("le int", 75),
    ("le long", 135),
    ("list alarm_setting", 8),
    ("list basal_type", 256),
    ("list bolus_type", 256),
    ("list end_reason", 256),
    ("list pump_state", 256),
    ("num cut", 1151),
    ("num round", 492),
    ("num steps", 1151),
    ("num toint", 492),
    ("num units", 4538),
    ("num volt", 272),
    ("time from_millis", 61),
    ("time to_millis", 68),
];

fn flag(value: bool) -> &'static str {
    if value {
        "1"
    } else {
        "0"
    }
}

/// The checked way from units to steps against the number that the Kotlin code gives.
/// `kotlin_steps` is the Kotlin `Int`; this crate gives it where it is 0 to 65535 and `x` is
/// not under zero, and refuses the rest.
fn check_steps(x: f64, kotlin_steps: i32, got: Result<Steps, StepsError>) -> Result<(), String> {
    let want = if x.is_nan() {
        Err(StepsError::NotANumber)
    } else if x < 0.0 {
        Err(StepsError::Negative)
    } else {
        u16::try_from(kotlin_steps).map(Steps::new).map_err(|_| StepsError::TooLarge)
    };
    if got == want {
        Ok(())
    } else {
        Err(format!("this crate gives {got:?} and must give {want:?}"))
    }
}

fn check_num(words: &[&str]) -> Result<(), String> {
    match words {
        ["round", x, want] => same(&kotlin_round_to_int(double(x)).to_string(), want),
        ["toint", x, want] => same(&kotlin_to_int(double(x)).to_string(), want),
        ["steps", x, want] => {
            let x = double(x);
            let steps = kotlin_round_to_int(x / UNITS_PER_STEP);
            same(&steps.to_string(), want)?;
            check_steps(x, steps, Units::new(x).to_steps())?;
            // A rate goes the same way.
            match (Units::new(x).to_steps(), UnitsPerHour::new(x).to_steps()) {
                (Ok(amount), Ok(rate)) if amount.get() == rate.get() => Ok(()),
                (Err(amount), Err(rate)) if amount == rate => Ok(()),
                other => Err(format!("an amount and a rate differ: {other:?}")),
            }
        }
        ["cut", x, want] => {
            let x = double(x);
            let steps = kotlin_to_int(x / UNITS_PER_STEP);
            same(&steps.to_string(), want)?;
            check_steps(x, steps, Units::new(x).to_steps_cut())
        }
        ["units", steps, want] => {
            let steps: u32 = steps.parse().unwrap();
            same(&bits(steps_to_units(steps)), want)?;
            // The typed way back gives the same number.
            match u16::try_from(steps) {
                Ok(steps) => {
                    same(&bits(Steps::new(steps).units().get()), want)?;
                    same(&bits(StepsPerHour::new(steps).units_per_hour().get()), want)
                }
                Err(_) => Err("a step count over 2 bytes".into()),
            }
        }
        ["volt", raw, want] => {
            let raw: u16 = raw.parse().unwrap();
            if raw > 0xfff {
                return Err("a battery number over 12 bits".into());
            }
            // A battery value comes only from a status. This status has the battery field alone
            // (mask 0x0080): 3 bytes that hold the number twice, in the low and the high 12 bits.
            let [b0, b1, b2, _] = (u32::from(raw) | u32::from(raw) << 12).to_le_bytes();
            let status = parse_status(&[0x80, 0x00, b0, b1, b2], None).map_err(|error| format!("the status is refused: {error:?}"))?;
            let battery = status.battery().ok_or("the status has no battery field")?;
            if (battery.voltage_a_raw(), battery.voltage_b_raw()) != (raw, raw) {
                return Err(format!("the battery field reads as {battery:?}"));
            }
            same(&bits(battery.voltage_a()), want)?;
            same(&bits(battery.voltage_b()), want)
        }
        _ => Err("unknown num line".into()),
    }
}

fn check_le(words: &[&str]) -> Result<(), String> {
    match words {
        ["long", data, want] => {
            let data = bytes(data);
            // Kotlin sign: the Long of 8 bytes can be negative. As bits it is the same number.
            let got = le_uint(&data, 0, data.len()).ok_or("le_uint gives None")? as i64;
            same(&got.to_string(), want)
        }
        ["int", data, want] => {
            let data = bytes(data);
            // Kotlin sign: the Int of 4 bytes can be negative. As bits it is the same number.
            let got = le_uint(&data, 0, data.len()).ok_or("le_uint gives None")? as u32 as i32;
            same(&got.to_string(), want)
        }
        ["float", data, want] => {
            let data = bytes(data);
            let got = f32::from_bits(le_uint(&data, 0, 4).ok_or("le_uint gives None")? as u32);
            same(&bits32(got), want)
        }
        _ => Err("unknown le line".into()),
    }
}

fn check_time(words: &[&str]) -> Result<(), String> {
    match words {
        ["to_millis", seconds, want] => same(&pump_seconds_to_unix_millis(seconds.parse().unwrap()).to_string(), want),
        ["from_millis", millis, want] => {
            let millis: i64 = millis.parse().unwrap();
            let kotlin: i64 = want.parse().unwrap();
            // The true result, in a type where the subtraction cannot wrap. The Kotlin `Long`
            // wraps for a time near the lowest `Long`; everywhere else both are the same.
            let truth = (i128::from(millis) - i128::from(PUMP_EPOCH_MILLIS)) / 1000;
            let wrapped = millis.checked_sub(PUMP_EPOCH_MILLIS).is_none();
            if !wrapped && truth != i128::from(kotlin) {
                return Err(format!("the Kotlin code gives {kotlin} and the true result is {truth}"));
            }
            match pump_seconds_from_unix_millis(millis) {
                Ok(seconds) if i128::from(seconds) == truth => Ok(()),
                Err(TimeError::BeforePumpEpoch) if truth < 0 => Ok(()),
                Err(TimeError::TooLate) if truth > i128::from(u32::MAX) => Ok(()),
                other => Err(format!("this crate gives {other:?}")),
            }
        }
        _ => Err("unknown time line".into()),
    }
}

fn position<T: PartialEq>(all: &[T], value: T) -> String {
    all.iter().position(|entry| *entry == value).unwrap().to_string()
}

fn check_list(words: &[&str]) -> Result<(), String> {
    let got = match words {
        ["pump_state", byte, ..] => match PumpState::from_byte(byte.parse().unwrap()) {
            Some(state) => format!("{} {}", position(&PumpState::ALL, state), flag(state.is_suspended_by_pump())),
            None => "throw 0".into(),
        },
        ["basal_type", number, ..] => match BasalType::from_index(number.parse().unwrap()) {
            Some(basal) => {
                assert_eq!(position(&BasalType::ALL, basal), basal.index().to_string());
                format!("{} {} {}", basal.index(), flag(basal.is_temp_basal()), flag(basal.is_suspended_by_pump()))
            }
            None => "throw 0 0".into(),
        },
        ["end_reason", number, ..] => match BasalEndReason::from_index(number.parse().unwrap()) {
            Some(reason) => {
                assert_eq!(position(&BasalEndReason::ALL, reason), reason.index().to_string());
                format!("{} {} {}", reason.index(), flag(reason.is_suspended_by_pump()), BasalType::from_end_reason(reason).index())
            }
            None => "- 0 0".into(),
        },
        ["bolus_type", number, ..] => match BolusType::from_index(number.parse().unwrap()) {
            Some(bolus) => bolus.index().to_string(),
            None => "throw".into(),
        },
        ["alarm_setting", place, ..] => AlarmSetting::ALL[place.parse::<usize>().unwrap()].code().to_string(),
        _ => return Err("unknown list line".into()),
    };
    same(&got, &words[2..].join(" "))
}

// ---- commands ----

/// The word of the file for a value that did not become steps.
fn steps_refusal(error: StepsError, field: &str) -> String {
    match error {
        StepsError::NotANumber => format!("nan:{field}"),
        StepsError::Negative => format!("negative:{field}"),
        StepsError::TooLarge => format!("too_large:{field}"),
    }
}

fn refusal(error: EncodeError) -> String {
    match error {
        EncodeError::ZeroBolus => "zero_bolus".into(),
        EncodeError::ZeroDuration => "zero_duration".into(),
        EncodeError::ZeroHourlyMax => "zero_hourly_max".into(),
        EncodeError::ZeroDailyMax => "zero_daily_max".into(),
        EncodeError::UtcOffsetTooLow => "negative:utc_offset".into(),
        EncodeError::UtcOffsetTooHigh => "too_large:utc_offset".into(),
        EncodeError::TooLong => "too_long".into(),
    }
}

fn profile_refusal(error: ProfileError) -> String {
    match error {
        ProfileError::TooManyEntries => "too_many".into(),
        ProfileError::Empty => "empty".into(),
        ProfileError::FirstStartNotMidnight => "first_not_midnight".into(),
        ProfileError::StartPastDay => "past_day".into(),
        ProfileError::StartNotIncreasing => "not_increasing".into(),
        ProfileError::RateTooLarge => "too_large:basal_rate".into(),
    }
}

/// The bytes of a command, or the word of the file for why this crate does not build it.
type Built = Result<Vec<u8>, String>;

/// The bytes of a command, after it went through the packet cutter of slice P1: the command is
/// given away to `CommandPackets`, as a caller does it.
fn built<A>(request: Request<A>) -> Built {
    let bytes = request.command().as_bytes().to_vec();
    let (command, expected) = request.into_parts();
    if expected.op_code().code() != bytes[0] {
        return Err("the expected answer has another op code than the command".into());
    }
    let mut packets = CommandPackets::new(command, 0);
    let mut given = 0usize;
    while packets.next_packet().is_some() {
        given += 1;
    }
    if given != packets.packet_count() || given == 0 {
        return Err("the packet cutter gives a wrong number of packets".into());
    }
    Ok(bytes)
}

fn built_or_refused<A>(request: Result<Request<A>, EncodeError>) -> Built {
    request.map_err(refusal).and_then(built)
}

/// A number of the Kotlin code as the narrower type that the Rust function takes. `wrap` when it
/// does not fit: such an input cannot be given to this crate at all.
fn narrow<T: TryFrom<i64>>(text: &str) -> Result<T, String> {
    T::try_from(text.parse::<i64>().unwrap()).map_err(|_| "wrap".to_string())
}

fn pump_seconds(now_millis: &str) -> Result<u32, String> {
    pump_seconds_from_unix_millis(now_millis.parse().unwrap()).map_err(|error| match error {
        TimeError::BeforePumpEpoch => "before_epoch".to_string(),
        TimeError::TooLate => "too_late".to_string(),
    })
}

/// The entries of a profile as this crate takes them. The order of the refusals is the one that
/// the header of the file tells: first the types (`wrap`), then the rate of every entry.
fn entries(text: &str) -> Result<Vec<BasalEntry>, String> {
    if text == "-" {
        return Ok(Vec::new());
    }
    let pairs: Vec<(f64, &str)> =
        text.split(',').map(|entry| entry.split_once('@').unwrap()).map(|(rate, seconds)| (double(rate), seconds)).collect();
    let mut starts = Vec::new();
    for (_, seconds) in &pairs {
        // Kotlin: `timeAsSeconds / 60`.
        starts.push(narrow::<u32>(seconds).and_then(|seconds| Minutes::from_seconds_cut(seconds).ok_or("wrap".to_string()))?);
    }
    let mut list = Vec::new();
    for ((rate, _), start) in pairs.iter().zip(starts) {
        let rate = UnitsPerHour::new(*rate).to_steps().map_err(|error| steps_refusal(error, "basal_rate"))?;
        list.push(BasalEntry { rate, start });
    }
    Ok(list)
}

fn profile(text: &str) -> Result<BasalProfile, String> {
    BasalProfile::from_entries(&entries(text)?).map_err(profile_refusal)
}

/// The Kotlin limits are whole units in an `Int`, written as `round(units / 0.05)`.
fn settings(expiration: &str, alarm: &str, hourly: &str, daily: &str) -> Result<PatchSettings, String> {
    let limit = |text: &str, field: &str| Units::new(f64::from(text.parse::<i32>().unwrap())).to_steps().map_err(|error| steps_refusal(error, field));
    Ok(PatchSettings {
        expiration: expiration == "1",
        alarm_setting: AlarmSetting::ALL[alarm.parse::<usize>().unwrap()],
        hourly_max: limit(hourly, "hourly_max")?,
        daily_max: limit(daily, "daily_max")?,
    })
}

fn check_enc(words: &[&str]) -> Result<(), String> {
    let (&name, rest) = words.split_first().ok_or("no command")?;
    let (&expect, rest) = rest.split_first().ok_or("no expectation")?;
    let (&kotlin_bytes, inputs) = rest.split_last().ok_or("no bytes")?;
    let got: Built = match (name, inputs) {
        ("synchronize", []) => built(synchronize()),
        ("subscribe", []) => built(subscribe()),
        ("get_device_type", []) => built(get_device_type()),
        ("get_time", []) => built(get_time()),
        ("prime", []) => built(prime()),
        ("cancel_temp_basal", []) => built(cancel_temp_basal()),
        ("cancel_bolus", []) => built(cancel_bolus()),
        ("stop_patch", []) => built(stop_patch()),
        ("resume_pump", []) => built(resume_pump()),
        ("authorize", [token, serial]) => narrow::<u32>(token).and_then(|token| built(authorize(token, serial.parse().unwrap()))),
        ("set_time", [now]) => pump_seconds(now).and_then(|seconds| built(set_time(seconds))),
        ("set_time_zone", [offset, now]) => {
            pump_seconds(now).and_then(|seconds| built_or_refused(set_time_zone(offset.parse().unwrap(), seconds)))
        }
        ("set_bolus", [units]) => Units::new(double(units))
            .to_steps()
            .map_err(|error| steps_refusal(error, "bolus"))
            .and_then(|steps| built_or_refused(set_bolus(steps))),
        ("set_temp_basal", [rate, minutes]) => narrow::<u16>(minutes).and_then(|minutes| {
            let rate = UnitsPerHour::new(double(rate)).to_steps().map_err(|error| steps_refusal(error, "temp_basal_rate"))?;
            built_or_refused(set_temp_basal(rate, Minutes::new(minutes)))
        }),
        ("profile", [list]) => profile(list).map(|profile| profile.as_bytes().to_vec()),
        ("set_basal_profile", [list]) => profile(list).and_then(|profile| built_or_refused(set_basal_profile(&profile))),
        ("activate", [expiration, alarm, hourly, daily, tdd, list]) => settings(expiration, alarm, hourly, daily).and_then(|settings| {
            // Two different things, and the Kotlin side does both. Whether the line is refused at
            // all comes from the cut bound, which is what the vector labels carry. What the command
            // then holds is the rounded value, held in the two-byte field
            // (`ActivatePacket.twoByteSteps`): rounding can give 65536 where cutting gives 65535,
            // and wrapping that to a small number told the patch that nothing had been given today.
            let units = double(tdd);
            Units::new(units).to_steps_cut().map_err(|error| steps_refusal(error, "tdd_today"))?;
            let tdd = Steps::new((units / 0.05).round().clamp(0.0, 65535.0) as u16);
            built_or_refused(activate(&settings, tdd, &profile(list)?))
        }),
        ("set_patch", [expiration, alarm, hourly, daily]) => {
            settings(expiration, alarm, hourly, daily).and_then(|settings| built_or_refused(set_patch(&settings)))
        }
        ("clear_alarm", [kind]) => narrow::<u16>(kind).and_then(|kind| built(clear_alarm(kind))),
        ("get_record", [index, patch_id]) => {
            // A patch id of 0 is "no patch id": `None`, which writes 0 as Kotlin does.
            narrow::<u16>(index).and_then(|index| {
                narrow::<u16>(patch_id).and_then(|patch_id| built(get_record(RecordIndex::new(index), NonZeroU16::new(patch_id))))
            })
        }
        _ => return Err("unknown enc line".into()),
    };
    match got {
        Ok(command) => {
            if expect != "ok" {
                return Err(format!("this crate builds {} and must refuse", hex(&command)));
            }
            same(&hex(&command), kotlin_bytes)
        }
        Err(refused) => same(&refused, expect),
    }
}

// ---- answers ----

fn basal_text(basal: &BasalAnswer) -> String {
    format!(
        "{} {} {} {} {}",
        basal.basal_type().index(),
        bits(basal.units_per_hour()),
        basal.sequence(),
        basal.patch_id(),
        basal.start_unix_millis()
    )
}

/// Any settings and any profile: an answer is read with the `Expected` value of a request, and
/// what the request carried does not matter for that.
fn any_settings() -> PatchSettings {
    PatchSettings { expiration: true, alarm_setting: AlarmSetting::None, hourly_max: Steps::new(800), daily_max: Steps::new(3600) }
}

fn any_profile() -> BasalProfile {
    BasalProfile::from_entries(&[BasalEntry { rate: StepsPerHour::new(20), start: Minutes::new(0) }]).unwrap()
}

/// Reads `message` as the answer of the command `name`, the way a caller does it: with the
/// `Expected` value that came with the request.
fn decode(name: &str, message: Message<'_>) -> Result<Result<String, AnswerError>, String> {
    let ack = |request: Request<medtrum_core::Ack>| request.into_parts().1.decode(message).map(|_| "ok".to_string());
    Ok(match name {
        "authorize" => authorize(0, 0)
            .into_parts()
            .1
            .decode(message)
            .map(|a| format!("ok {} {}.{}.{}", a.device_type(), a.version()[0], a.version()[1], a.version()[2])),
        "get_device_type" => get_device_type().into_parts().1.decode(message).map(|a| format!("ok {} {}", a.device_type(), a.serial())),
        "get_time" => get_time().into_parts().1.decode(message).map(|a| format!("ok {}", a.unix_millis())),
        // The answers of the profile command and of the two temporary basal commands have two
        // types; both are read as the values of a `BasalAnswer`.
        "set_basal_profile" => set_basal_profile(&any_profile()).unwrap().into_parts().1.decode(message).map(|a| format!("ok {}", basal_text(&a))),
        "set_temp_basal" => {
            let (_, expected) = set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap().into_parts();
            expected.decode(message).map(|a| format!("ok {}", basal_text(&a)))
        }
        "cancel_temp_basal" => cancel_temp_basal().into_parts().1.decode(message).map(|a| format!("ok {}", basal_text(&a))),
        "activate" => activate(&any_settings(), Steps::new(0), &any_profile())
            .unwrap()
            .into_parts()
            .1
            .decode(message)
            .map(|a| format!("ok {} {} {}", a.raw_patch_id(), pump_seconds_to_unix_millis(a.pump_seconds()), basal_text(&a.basal()))),
        "stop_patch" => stop_patch().into_parts().1.decode(message).map(|a| format!("ok {} {}", a.sequence(), a.patch_id())),
        "subscribe" => ack(subscribe()),
        "set_time" => ack(set_time(0)),
        "set_time_zone" => set_time_zone(60, 0).unwrap().into_parts().1.decode(message).map(|_| "ok".to_string()),
        "prime" => ack(prime()),
        "set_bolus" => ack(set_bolus(Steps::new(20)).unwrap()),
        "cancel_bolus" => ack(cancel_bolus()),
        "set_patch" => ack(set_patch(&any_settings()).unwrap()),
        "clear_alarm" => ack(clear_alarm(4)),
        "resume_pump" => ack(resume_pump()),
        _ => return Err("unknown dec line".into()),
    })
}

/// The `dec` lines whose message has fewer than 3 bytes. No packets can carry such a message,
/// so it cannot reach a reader of this crate from outside; the unit tests of `src/command.rs`
/// give these lengths to the reader. Here the lines are counted, and each must be one that the
/// Kotlin code marks as failed.
const DEC_LINES_NOT_RUN: usize = 77;

fn check_dec(words: &[&str], not_run: &Cell<usize>) -> Result<(), String> {
    let [name, kind, message, want @ ..] = words else { return Err("dec needs 4 fields or more".into()) };
    let message = bytes(message);
    // The answer goes through `ReadData` as packets with good checksums, as for a caller.
    let Some(got) = through_read_data(&message, |message| decode(name, message)) else {
        not_run.set(not_run.get() + 1);
        return if message.len() < MIN_FRAMED_LEN && *want == ["fail"] {
            Ok(())
        } else {
            Err("a message that no packets can carry, and that Kotlin does not mark as failed".into())
        };
    };
    let got = got?;
    // The kind of the case names the error that this crate must give.
    let right_error = match (*kind, &got) {
        ("good", Ok(_)) => true,
        ("short", Err(AnswerError::TooShort)) => true,
        ("wrong_opcode", Err(AnswerError::WrongOpCode { got })) => message.get(1) == Some(got),
        ("waiting", Err(AnswerError::Waiting)) => true,
        ("pump_error", Err(AnswerError::PumpError { code })) => message.get(4..6) == Some(&code.to_le_bytes()[..]),
        ("bad_basal_type", Err(AnswerError::UnknownBasalType(_))) => true,
        ("random", _) => true,
        _ => false,
    };
    if !right_error {
        return Err(format!("this crate gives {got:?}, which is not the error of a '{kind}' case"));
    }
    let got = got.unwrap_or_else(|error| outcome_word(error).to_string());
    same(&got, &want.join(" "))
}

#[test]
fn every_line_of_the_kotlin_command_vector_file_matches() {
    let not_run = Cell::new(0usize);
    check_file("P2", VECTORS, EXPECTED_COUNTS, |words| match words[0] {
        "num" => check_num(&words[1..]),
        "le" => check_le(&words[1..]),
        "time" => check_time(&words[1..]),
        "list" => check_list(&words[1..]),
        "enc" => check_enc(&words[1..]),
        "dec" => check_dec(&words[1..], &not_run),
        _ => Err("unknown kind of line".into()),
    });
    assert_eq!(not_run.get(), DEC_LINES_NOT_RUN, "the number of dec lines with a message under 3 bytes");
}
