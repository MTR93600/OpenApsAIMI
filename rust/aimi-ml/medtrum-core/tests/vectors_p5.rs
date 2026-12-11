// Medtrum driver core - MTRDIAB
//! Slice P5: every line of the state vector file that the Kotlin code wrote must be what this
//! crate gives.
//!
//! The `step` lines are scenarios: the steps of one scenario follow each other on one
//! [`State`], as they do on one `MedtrumSessionState` in the Kotlin generator. After each step
//! the values that changed and the effects must be the ones of the line.

mod common;

use common::{bits, bytes, check_file, hex, outcome_word, same, through_read_data};
use medtrum_core::{
    activate, basal_rate_at, cancel_temp_basal, get_record, get_time, set_basal_profile, set_bolus, set_temp_basal, set_time_zone,
    stop_patch, synchronize, AlarmSetting, AlarmState, ApplyError, BasalContext, BasalEntry, BasalProfile, Effect, Effects, Handover,
    HandoverError,
    Link, Minutes, PatchId, PatchSettings, PumpState, RecordIndex, Request, SessionToken, State, Steps, StepsPerHour, StoredProfile,
    UnixMillis, MAX_PROFILE_BYTES,
};
use std::cell::RefCell;
use std::num::NonZeroU16;

/// One copy in git, in the Kotlin module. The Kotlin test `MedtrumCoreVectorsTest` builds the
/// same lines from the Kotlin code and compares them with this file. The format is in its header.
const VECTORS: &str = include_str!("../../../../pump/medtrum/src/commonTest/vectors/medtrum_core_p5.txt");

/// The number of case lines of each kind. The same numbers are in `MedtrumCoreVectorsTest`.
const EXPECTED_COUNTS: &[(&str, usize)] = &[
    ("limit handover", 21),
    ("link new", 3),
    ("link send", 903),
    ("rate bad", 416),
    ("rate day", 820),
    ("rate random", 400),
    ("step activate", 189),
    ("step alarm_add", 53),
    ("step alarm_clear", 41),
    ("step alarm_remove", 40),
    ("step authorize", 130),
    ("step basal_duration", 41),
    ("step cancel_temp_basal", 147),
    ("step cmd_authorize", 47),
    ("step cmd_get_record", 41),
    ("step dump", 147),
    ("step export", 213),
    ("step get_time", 199),
    ("step import", 192),
    ("step new", 260),
    ("step notif", 1562),
    ("step pump_state", 72),
    ("step record", 568),
    ("step reset_patch", 47),
    ("step serial", 92),
    ("step set_basal_profile", 142),
    ("step set_temp_basal", 301),
    ("step set_time_zone", 50),
    ("step stop_patch", 84),
    ("step sync", 370),
    ("step token", 91),
];

/// The notif and sync lines with the outcome throw that show a value of
/// [`STORED_BEFORE_THE_THROW`]. They hold the Kotlin state at the point of the error; this crate
/// returns an error there and keeps only the pump state byte.
const PARTLY_WRITTEN_LINES: usize = 11;

/// The values that such a line may show and that this crate does not store.
const STORED_BEFORE_THE_THROW: [&str; 4] = ["suspend", "progress_at", "progress_units", "progress_done"];

/// What the lines of the file run on.
struct World {
    state: State,
    /// True after such a line: the next line must start a new scenario.
    diverged: bool,
    partly_written_lines: usize,
    link: Link,
}

fn flag(value: bool) -> String {
    u8::from(value).to_string()
}

/// Every value of the state, with the names and the text forms of the Kotlin generator.
fn values(state: &State) -> Vec<(&'static str, String)> {
    let basal = state.last_basal();
    let bolus = state.last_bolus();
    let progress = state.bolus_progress();
    vec![
        ("serial", state.serial().to_string()),
        ("device", state.device_type().to_string()),
        ("sw", state.sw_version().map_or("-".into(), |[x, y, z]| format!("{x}.{y}.{z}"))),
        ("patch", state.patch_id().get().to_string()),
        ("token", state.session_token().get().to_string()),
        ("patch_start", state.patch_start_time().get().to_string()),
        ("seq", state.current_sequence().get().to_string()),
        ("synced", state.synced_sequence().get().to_string()),
        ("profile", hex(state.basal_profile().as_bytes())),
        ("tz", state.time_zone_offset_minutes().to_string()),
        ("pump", state.pump_state().byte().to_string()),
        ("primed", flag(state.patch_primed())),
        ("alarms", state.active_alarms().bits().to_string()),
        ("warning", state.pump_warning().index().to_string()),
        ("prime", state.prime_progress().to_string()),
        ("reservoir", bits(state.reservoir().units().get())),
        ("volt_a", bits(state.battery_voltage_a())),
        ("volt_b", bits(state.battery_voltage_b())),
        ("bolus_at", bolus.time.map_or("-".into(), |time| time.get().to_string())),
        ("bolus_units", bolus.units.map_or("-".into(), bits)),
        ("basal_type", basal.basal_type.index().to_string()),
        ("basal_rate", bits(basal.rate.units_per_hour().get())),
        ("basal_seq", basal.sequence.get().to_string()),
        ("basal_patch", basal.patch_id.to_string()),
        ("basal_start", basal.start_time.get().to_string()),
        ("basal_min", basal.duration_minutes.to_string()),
        ("stop_seq", state.last_stop_sequence().get().to_string()),
        ("stop_patch", state.last_stop_patch_id().to_string()),
        ("suspend", state.suspend_time().get().to_string()),
        ("age", state.patch_age().to_string()),
        ("pump_time", state.last_time_from_pump().get().to_string()),
        ("progress_at", progress.last_time.get().to_string()),
        ("progress_units", bits(progress.delivered.units().get())),
        ("progress_done", flag(progress.done)),
        ("tbr", flag(state.temp_basal_in_progress())),
        ("tbr_rate", bits(state.temp_basal_rate().units_per_hour().get())),
    ]
}

fn effect_text(effect: Effect) -> String {
    match effect {
        Effect::BolusUpdate => "bolus_update".into(),
        Effect::BasalStatus(basal) => format!(
            "basal_status:{}:{}:{}:{}",
            basal.basal_type.index(),
            bits(basal.rate.units_per_hour().get()),
            basal.start_time.get(),
            bits(basal.base_rate.units_per_hour().get())
        ),
        Effect::BasalOfOtherPatch { got } => format!("basal_other_patch:{got}"),
        Effect::StopOfOtherPatch { got } => format!("stop_other_patch:{got}"),
        Effect::StorageOfOtherPatch { got } => format!("storage_other_patch:{got}"),
        Effect::NewPatch { start_time } => format!("new_patch:{}", start_time.get()),
    }
}

fn list_text(parts: Vec<String>) -> String {
    if parts.is_empty() {
        "-".into()
    } else {
        parts.join(",")
    }
}

fn told_text(effects: &Effects) -> String {
    assert_eq!(effects.iter().count(), effects.len());
    assert_eq!(effects.is_empty(), effects.iter().next().is_none());
    list_text(effects.iter().map(effect_text).collect())
}

/// The outcome word and the effects of an update. `refused` is the word for an error where the
/// Kotlin code does not throw.
fn applied(result: Result<Effects, ApplyError>, refused: &str) -> (String, String) {
    match result {
        Ok(effects) => ("ok".into(), told_text(&effects)),
        // The answer was refused before anything was read from it: fail, wait or throw.
        Err(ApplyError::Answer(error)) => (outcome_word(error).into(), "-".into()),
        Err(error) if error.kotlin_throws() => ("throw".into(), "-".into()),
        Err(_) => (refused.into(), "-".into()),
    }
}

fn number<T: std::str::FromStr>(text: &str) -> Result<T, String> {
    text.parse().map_err(|_| format!("'{text}' is not a number of the wanted type"))
}

fn context(minute: &str, duration: &str) -> Result<BasalContext, String> {
    Ok(BasalContext { minute_of_day: Minutes::new(number(minute)?), duration_minutes: number(duration)? })
}

/// The profile bytes of a line as the profile type of the commands. The Kotlin builder made the
/// bytes, so the entries are read back from them and built again.
fn command_profile(text: &str) -> Result<BasalProfile, String> {
    let bytes = bytes(text);
    let entries: Vec<BasalEntry> = bytes[1..]
        .chunks(3)
        .map(|entry| {
            let value = u32::from(entry[0]) | u32::from(entry[1]) << 8 | u32::from(entry[2]) << 16;
            BasalEntry { rate: StepsPerHour::new((value >> 12) as u16), start: Minutes::new((value & 0xfff) as u16) }
        })
        .collect();
    let profile = BasalProfile::from_entries(&entries).map_err(|error| format!("the profile of the line is refused: {error:?}"))?;
    if profile.as_bytes() != bytes {
        return Err("the profile built again does not have the bytes of the line".into());
    }
    Ok(profile)
}

fn any_settings() -> PatchSettings {
    PatchSettings { expiration: true, alarm_setting: AlarmSetting::None, hourly_max: Steps::new(800), daily_max: Steps::new(3600) }
}

fn handover_text(handover: &Handover) -> String {
    [
        handover.serial.to_string(),
        handover.device_type.to_string(),
        handover.sw_version.map_or("-".into(), |[x, y, z]| format!("{x}.{y}.{z}")),
        handover.patch_id.get().to_string(),
        handover.session_token.get().to_string(),
        handover.patch_start_time.get().to_string(),
        handover.current_sequence.get().to_string(),
        handover.synced_sequence.get().to_string(),
        hex(handover.basal_profile.as_bytes()),
        handover.time_zone_offset_minutes.to_string(),
        handover.pump_state_byte.to_string(),
        handover.last_bolus_time.map_or("-".into(), |time| time.get().to_string()),
        handover.last_bolus_units.map_or("-".into(), bits),
    ]
    .join(":")
}

/// The three numbers of a software version text, or `None` when the text is not three numbers
/// of one byte each.
fn version(text: &str) -> Option<[u8; 3]> {
    let parts: Vec<&str> = text.split('.').collect();
    let [x, y, z] = parts.as_slice() else { return None };
    Some([x.parse().ok()?, y.parse().ok()?, z.parse().ok()?])
}

fn handover_of(text: &str) -> Result<Handover, String> {
    let parts: Vec<&str> = text.split(':').collect();
    let [serial, device, sw, patch, token, patch_start, sequence, synced, profile, time_zone, pump, bolus_at, bolus_units] = parts.as_slice()
    else {
        return Err("a handover needs 13 values".into());
    };
    Ok(Handover {
        serial: number(serial)?,
        device_type: number(device)?,
        sw_version: if *sw == "-" { None } else { Some(version(sw).ok_or("bad software version")?) },
        patch_id: PatchId::new(number(patch)?),
        session_token: SessionToken::new(number(token)?),
        patch_start_time: UnixMillis::new(number(patch_start)?),
        current_sequence: RecordIndex::new(number(sequence)?),
        synced_sequence: RecordIndex::new(number(synced)?),
        basal_profile: StoredProfile::from_bytes(&bytes(profile)).map_err(|_| "the profile of the handover is too long")?,
        time_zone_offset_minutes: number(time_zone)?,
        pump_state_byte: number(pump)?,
        last_bolus_time: if *bolus_at == "-" { None } else { Some(UnixMillis::new(number(bolus_at)?)) },
        last_bolus_units: if *bolus_units == "-" { None } else { Some(common::double(bolus_units)) },
    })
}

const NO_PACKETS: &str = "an answer that no packets can carry";

/// Runs one event on the state. Gives the outcome word and the text in the place of what the
/// app was told.
fn run_event(state: &mut State, event: &str, inputs: &[&str]) -> Result<(String, String), String> {
    let done = || Ok(("ok".to_string(), "-".to_string()));
    match (event, inputs) {
        ("new", [_label]) => {
            *state = State::new();
            done()
        }
        ("dump", []) => done(),
        ("serial", [value]) => {
            state.set_serial(number(value)?);
            done()
        }
        ("token", [value]) => {
            state.set_session_token(SessionToken::new(number(value)?));
            done()
        }
        ("pump_state", [byte]) => {
            state.set_pump_state(PumpState::from_byte(number(byte)?).ok_or("unknown pump state")?);
            done()
        }
        ("alarm_add", [position]) => {
            state.add_alarm(AlarmState::from_index(number(position)?).ok_or("unknown alarm")?);
            done()
        }
        ("alarm_remove", [position]) => {
            state.remove_alarm(AlarmState::from_index(number(position)?).ok_or("unknown alarm")?);
            done()
        }
        ("alarm_clear", []) => {
            state.clear_alarms();
            done()
        }
        ("reset_patch", []) => {
            state.reset_patch_parameters();
            done()
        }
        ("basal_duration", [minutes]) => {
            state.set_last_basal_duration(number(minutes)?);
            done()
        }
        ("notif", [message, now, minute, duration]) => {
            Ok(applied(state.apply_notification(&bytes(message), UnixMillis::new(number(now)?), context(minute, duration)?), "refused"))
        }
        ("sync", [message, now, minute, duration]) => {
            let (_, expected) = synchronize().into_parts();
            let (now, context) = (UnixMillis::new(number(now)?), context(minute, duration)?);
            let result = through_read_data(&bytes(message), |message| state.apply_synchronize(&expected, message, now, context));
            Ok(applied(result.ok_or(NO_PACKETS)?, "wait"))
        }
        ("authorize", [message]) => {
            let (_, expected) = state.authorize().into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => {
                    state.apply_authorize(&answer);
                    done()
                }
            }
        }
        ("get_time", [message]) => {
            let (_, expected) = get_time().into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => {
                    state.apply_time(&answer);
                    done()
                }
            }
        }
        ("set_time_zone", [offset, message]) => {
            let offset: i32 = number(offset)?;
            let (_, expected) = set_time_zone(offset, 0).map_err(|error| format!("{error:?}"))?.into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(ack) => {
                    state.apply_time_zone(ack);
                    done()
                }
            }
        }
        ("activate", [profile, now, message, minute, duration]) => {
            let profile = command_profile(profile)?;
            let (_, expected) = activate(&any_settings(), Steps::new(0), &profile).map_err(|error| format!("{error:?}"))?.into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => Ok(applied(state.apply_activate(&answer, &profile, UnixMillis::new(number(now)?), context(minute, duration)?), "wait")),
            }
        }
        ("set_basal_profile", [profile, message, minute, duration]) => {
            let profile = command_profile(profile)?;
            let (_, expected) = set_basal_profile(&profile).map_err(|error| format!("{error:?}"))?.into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => Ok(applied(state.apply_basal_profile(&answer, &profile, context(minute, duration)?), "wait")),
            }
        }
        ("set_temp_basal" | "cancel_temp_basal", [message, minute, duration]) => {
            let (_, expected) = if event == "set_temp_basal" {
                set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).map_err(|error| format!("{error:?}"))?.into_parts()
            } else {
                cancel_temp_basal().into_parts()
            };
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => Ok(applied(state.apply_temp_basal(&answer, context(minute, duration)?), "wait")),
            }
        }
        ("stop_patch", [message]) => {
            let (_, expected) = stop_patch().into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => Ok(("ok".into(), told_text(&state.apply_stop_patch(&answer)))),
            }
        }
        ("record", [message, should_sync_suspend, minute, duration]) => {
            let (_, expected) = state.get_record(RecordIndex::new(0)).into_parts();
            match through_read_data(&bytes(message), |message| expected.decode(message)).ok_or(NO_PACKETS)? {
                Err(error) => Ok((outcome_word(error).into(), "-".into())),
                Ok(answer) => Ok(applied(state.apply_record(&answer, *should_sync_suspend == "1", context(minute, duration)?), "wait")),
            }
        }
        ("export", []) => Ok(match state.export_handover() {
            None => ("none".into(), "-".into()),
            Some(handover) => ("ok".into(), handover_text(&handover)),
        }),
        ("import", [handover]) => {
            let handover = handover_of(handover)?;
            let before = state.clone();
            match state.import_handover(&handover) {
                Ok(()) => done(),
                Err(_) => {
                    // All or nothing.
                    assert!(*state == before, "a refused handover changed the state");
                    Ok(("refused".into(), "-".into()))
                }
            }
        }
        ("cmd_authorize", []) => Ok(("ok".into(), hex(state.authorize().command().as_bytes()))),
        ("cmd_get_record", [index]) => Ok(("ok".into(), hex(state.get_record(RecordIndex::new(number(index)?)).command().as_bytes()))),
        _ => Err("unknown event or wrong number of inputs".into()),
    }
}

fn check_step(world: &mut World, words: &[&str]) -> Result<(), String> {
    let split = words.iter().position(|word| *word == ">").ok_or("no '>' in the line")?;
    let (event, inputs) = (words[1], &words[2..split]);
    let [want_outcome, want_told, want_changes] = &words[split + 1..] else { return Err("a step needs an outcome and two lists".into()) };
    let (want_outcome, want_told, want_changes) = (*want_outcome, *want_told, *want_changes);
    if world.diverged && event != "new" {
        return Err("this step follows a line that this crate does not follow in full: the generator must start a new scenario there".into());
    }
    world.diverged = false;

    let before = values(&world.state);
    let (outcome, told) = run_event(&mut world.state, event, inputs)?;
    let after = values(&world.state);
    let all = event == "new" || event == "dump";
    let changed = after.iter().zip(&before).filter(|(new, old)| all || new.1 != old.1);
    let changes = list_text(changed.map(|(new, _)| format!("{}={}", new.0, new.1)).collect());

    // A notif or sync line with the outcome throw holds the Kotlin state at the point of the
    // error. This crate keeps only the pump state byte there: the line may differ in the values
    // named above and in the bolus callback, and in nothing else.
    let mut want_told = want_told.to_string();
    let mut want_changes = want_changes.to_string();
    if (event == "notif" || event == "sync") && want_outcome == "throw" {
        let stored_before = |change: &&str| STORED_BEFORE_THE_THROW.iter().any(|name| change.starts_with(&format!("{name}=")));
        let kept: Vec<String> = want_changes.split(',').filter(|change| !stored_before(change)).map(String::from).collect();
        let kept = if kept.is_empty() { "-".to_string() } else { kept.join(",") };
        if kept != want_changes || want_told == "bolus_update" {
            world.diverged = true;
            world.partly_written_lines += 1;
            want_changes = kept;
            want_told = "-".into();
        }
    }
    same(&format!("{outcome} {told} {changes}"), &format!("{want_outcome} {want_told} {want_changes}"))
}

fn check_rate(words: &[&str]) -> Result<(), String> {
    let ["rate", _kind, profile, minute, ">", want] = words else { return Err("a rate line needs 6 words".into()) };
    let profile = bytes(profile);
    let minute = Minutes::new(number(minute)?);
    let text = |result: Result<StepsPerHour, _>| result.map_or("throw".to_string(), |rate| bits(rate.units_per_hour().get()));
    let got = text(basal_rate_at(&profile, minute));
    // The stored profile gives the same, when it can hold the bytes.
    match StoredProfile::from_bytes(&profile) {
        Ok(stored) => same(&text(stored.rate_at(minute)), &got)?,
        Err(_) => assert!(profile.len() > MAX_PROFILE_BYTES),
    }
    same(&got, want)
}

/// Gives `request` to the link and checks the number, the command bytes and the packets.
fn check_send<A>(link: &mut Link, request: Request<A>, number: u8, want_command: &str, want_packets: &str) -> Result<(), String> {
    same(&hex(request.command().as_bytes()), want_command)?;
    if link.next_sequence() != number {
        return Err(format!("the link would give the number {}", link.next_sequence()));
    }
    let mut sent = link.send(request);
    if sent.sequence != number {
        return Err(format!("the link gave the number {}", sent.sequence));
    }
    let mut packets = Vec::new();
    while let Some(packet) = sent.packets.next_packet() {
        packets.push(hex(packet.as_bytes()));
    }
    same(&packets.join(","), want_packets)
}

fn check_link(link: &mut Link, words: &[&str]) -> Result<(), String> {
    if words == ["link", "new"] {
        *link = Link::new();
        return Ok(());
    }
    let ["link", "send", sequence, command, ">", want_command, want_packets] = words else { return Err("a link line needs 7 words".into()) };
    let sequence: u8 = number(sequence)?;
    let parts: Vec<&str> = command.split(':').collect();
    let encode = |error| format!("{error:?}");
    match parts.as_slice() {
        ["synchronize"] => check_send(link, synchronize(), sequence, want_command, want_packets),
        ["get_time"] => check_send(link, get_time(), sequence, want_command, want_packets),
        ["cancel_temp_basal"] => check_send(link, cancel_temp_basal(), sequence, want_command, want_packets),
        ["set_bolus", steps] => check_send(link, set_bolus(Steps::new(number(steps)?)).map_err(encode)?, sequence, want_command, want_packets),
        ["set_temp_basal", rate, minutes] => {
            let request = set_temp_basal(StepsPerHour::new(number(rate)?), Minutes::new(number(minutes)?)).map_err(encode)?;
            check_send(link, request, sequence, want_command, want_packets)
        }
        ["get_record", index, patch] => {
            check_send(link, get_record(RecordIndex::new(number(index)?), NonZeroU16::new(number(patch)?)), sequence, want_command, want_packets)
        }
        ["set_basal_profile", count, seed] => {
            let (count, seed): (u16, u16) = (number(count)?, number(seed)?);
            let entries: Vec<BasalEntry> =
                (0..count).map(|index| BasalEntry { rate: StepsPerHour::new((seed + 7 * index) % 400), start: Minutes::new(30 * index) }).collect();
            let profile = BasalProfile::from_entries(&entries).map_err(|error| format!("{error:?}"))?;
            check_send(link, set_basal_profile(&profile).map_err(encode)?, sequence, want_command, want_packets)
        }
        _ => Err("unknown command".into()),
    }
}

/// A value that the Kotlin handover takes and that this crate does not take.
///
/// For the profile and the last bolus amount the crate is run: the value is given to it and it
/// must refuse. For the other fields no crate code can be run, because the type of the field
/// cannot hold the value: the check is only that the text does not parse as that type
/// (`u8`, `u16`, `u32`, or three `u8` for the version).
fn check_limit(words: &[&str]) -> Result<(), String> {
    let ["limit", "handover", field, value, ">", kotlin] = words else { return Err("a limit line needs 6 words".into()) };
    if *kotlin != "ok" {
        return Err("Kotlin is expected to take every value of the limit lines".into());
    }
    let held = match *field {
        "deviceType" => value.parse::<u8>().is_ok(),
        "swVersion" => version(value).is_some(),
        "patchId" | "sessionToken" => value.parse::<u32>().is_ok(),
        "currentSequenceNumber" | "syncedSequenceNumber" => value.parse::<u16>().is_ok(),
        "actualBasalProfile" => StoredProfile::from_bytes(&bytes(value)).is_ok(),
        "lastBolusAmount" => {
            let mut paired = State::new();
            paired.set_serial(1);
            let mut handover = paired.export_handover().ok_or("no handover")?;
            handover.last_bolus_units = Some(value.parse::<f64>().map_err(|_| "not a number text")?);
            match State::new().import_handover(&handover) {
                Ok(()) => true,
                Err(HandoverError::BadLastBolus) => false,
                Err(other) => return Err(format!("refused for another reason: {other:?}")),
            }
        }
        _ => return Err("unknown field".into()),
    };
    if held {
        return Err("this crate takes this value: the line belongs in a step".into());
    }
    Ok(())
}

#[test]
fn every_line_of_the_kotlin_state_vector_file_matches() {
    let world = RefCell::new(World { state: State::new(), diverged: false, partly_written_lines: 0, link: Link::new() });
    check_file("P5", VECTORS, EXPECTED_COUNTS, |words| {
        let world = &mut *world.borrow_mut();
        match words[0] {
            "step" => check_step(world, words),
            "rate" => check_rate(words),
            "link" => check_link(&mut world.link, words),
            "limit" => check_limit(words),
            _ => Err("unknown kind of line".into()),
        }
    });
    let world = world.into_inner();
    assert_eq!(world.partly_written_lines, PARTLY_WRITTEN_LINES, "the number of throw lines that show a value this crate does not store");
}
