// Medtrum driver core - MTRDIAB
//! No reader and no builder of this crate may panic, whatever it is given. A panic on the watch
//! is a reset in the middle of a pump command.
//!
//! Every reader gets any bytes, messages cut at every length, and good messages with one byte
//! changed. Every builder and every conversion gets the edge values of its input types, and
//! every command that is built goes through the packet cutter. The results are not compared
//! with anything here (the vector files do that); the test is that each call comes back.
//!
//! The pump state gets any bytes through every reader and every update, with any time, any
//! minute of the day and any handover, and the rate reader of a profile gets any bytes.
//!
//! A reader of an answer takes a `Message`, which only `ReadData::message` makes. So the bytes
//! of an answer go through `ReadData` here too, as packets with good checksums
//! (`common::through_read_data`). Bytes that no packets can carry (fewer than 3, more than 255)
//! cannot reach these readers at all; the two readers of a status still get them raw.

mod common;

use common::through_read_data;

use medtrum_core::bytes::le_uint;
use medtrum_core::num::{kotlin_round_to_int, kotlin_to_int, steps_to_units};
use medtrum_core::{
    activate, authorize, basal_rate_at, cancel_bolus, cancel_temp_basal, clear_alarm, get_device_type, get_record, get_time,
    parse_notification, parse_status, prime, pump_seconds_from_unix_millis, pump_seconds_to_unix_millis, resume_pump, set_basal_profile,
    set_bolus, set_patch, set_temp_basal, set_time, set_time_zone, stop_patch, subscribe, synchronize, AlarmSetting, AlarmState,
    BasalContext, BasalEntry, BasalProfile, CommandPackets, Handover, Link, Message, Minutes, OpCode, PatchId, PatchSettings, PumpState,
    ReadData, RecordIndex, Request, SessionToken, State, Steps, StepsPerHour, StoredProfile, Units, UnitsPerHour, UnixMillis,
    MAX_BASAL_ENTRIES, MAX_COMMAND_LEN, MAX_EFFECTS, MAX_PROFILE_BYTES,
};
use std::num::NonZeroU16;

/// The op code of every command that this crate can build.
const OP_CODES: [OpCode; 19] = [
    OpCode::Synchronize,
    OpCode::Subscribe,
    OpCode::Authorize,
    OpCode::GetDeviceType,
    OpCode::SetTime,
    OpCode::GetTime,
    OpCode::SetTimeZone,
    OpCode::Prime,
    OpCode::Activate,
    OpCode::SetBolus,
    OpCode::CancelBolus,
    OpCode::SetBasalProfile,
    OpCode::SetTempBasal,
    OpCode::CancelTempBasal,
    OpCode::ResumePump,
    OpCode::StopPatch,
    OpCode::SetPatch,
    OpCode::GetRecord,
    OpCode::ClearAlarm,
];

fn any_settings() -> PatchSettings {
    PatchSettings { expiration: true, alarm_setting: AlarmSetting::None, hourly_max: Steps::new(800), daily_max: Steps::new(3600) }
}

fn any_profile() -> BasalProfile {
    BasalProfile::from_entries(&[BasalEntry { rate: StepsPerHour::new(20), start: Minutes::new(0) }]).unwrap()
}

/// A small fixed generator; the point is only that nothing panics.
struct Random(u64);

impl Random {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }

    fn fill(&mut self, buffer: &mut [u8]) {
        for slot in buffer.iter_mut() {
            *slot = self.next() as u8;
        }
    }
}

/// Gives `message` to every reader of the crate: the `decode` of the `Expected` value of every
/// command, and the two readers of a status. Returns how many readers took it, and checks that
/// the readers together cover the op code of every command.
fn read_with_everything(bytes: &[u8], patch_id: Option<NonZeroU16>) -> usize {
    let mut taken = through_read_data(bytes, |message| read_answer_with_everything(message, patch_id)).unwrap_or(0);
    taken += usize::from(parse_status(bytes, patch_id).is_ok());
    taken += usize::from(parse_notification(bytes, patch_id).is_ok());
    for at in [0usize, 1, 5, 300, usize::MAX - 1, usize::MAX] {
        for count in [0usize, 1, 4, 8, 9, usize::MAX] {
            taken += usize::from(le_uint(bytes, at, count).is_some());
        }
    }
    taken
}

/// Gives one message to the `decode` of the `Expected` value of every command.
fn read_answer_with_everything(message: Message<'_>, patch_id: Option<NonZeroU16>) -> usize {
    let mut taken = 0usize;
    let mut seen: Vec<OpCode> = Vec::new();
    macro_rules! read {
        ($request:expr) => {{
            let (_, expected) = $request.into_parts();
            seen.push(expected.op_code());
            taken += usize::from(expected.decode(message).is_ok());
        }};
    }
    read!(authorize(1, 2));
    read!(get_device_type());
    read!(get_time());
    read!(set_time(0));
    read!(set_time_zone(60, 0).unwrap());
    read!(subscribe());
    read!(prime());
    read!(activate(&any_settings(), Steps::new(0), &any_profile()).unwrap());
    read!(set_bolus(Steps::new(1)).unwrap());
    read!(cancel_bolus());
    read!(set_basal_profile(&any_profile()).unwrap());
    read!(set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).unwrap());
    read!(cancel_temp_basal());
    read!(resume_pump());
    read!(stop_patch());
    read!(set_patch(&any_settings()).unwrap());
    read!(get_record(RecordIndex::new(0), None));
    read!(clear_alarm(0));
    let (_, expected) = synchronize().into_parts();
    seen.push(expected.op_code());
    taken += usize::from(expected.decode(message, patch_id).is_ok());
    for op_code in OP_CODES {
        assert!(seen.contains(&op_code), "no reader was run for {op_code:?}");
    }
    assert_eq!(seen.len(), OP_CODES.len());
    taken
}

/// A message that says "good" for `op_code`, with any bytes after the response code.
fn shaped(random: &mut Random, op_code: OpCode, len: usize) -> Vec<u8> {
    let mut message = vec![0u8; len];
    random.fill(&mut message);
    for (at, byte) in [(1usize, op_code.code()), (4, 0), (5, 0)] {
        if let Some(slot) = message.get_mut(at) {
            *slot = byte;
        }
    }
    message
}

#[test]
fn any_bytes_are_read_without_panic() {
    let mut random = Random(0x0123_4567_89ab_cdef);
    let mut taken = 0usize;
    for round in 0..20_000 {
        let mut buffer = [0u8; 320];
        random.fill(&mut buffer);
        let len = (random.next() % 321) as usize;
        let patch_id = match round % 4 {
            0 => None,
            1 => NonZeroU16::new(random.next() as u16),
            2 => NonZeroU16::new(1),
            _ => NonZeroU16::new(u16::MAX),
        };
        taken += read_with_everything(&buffer[..len], patch_id);
    }
    // Some of these calls must have gone all the way through a reader.
    assert!(taken > 0);
}

#[test]
fn good_answers_cut_at_every_length_are_read_without_panic() {
    let mut random = Random(0xfeed_f00d_dead_beef);
    let mut taken = 0usize;
    for op_code in OP_CODES {
        for _ in 0..40 {
            let full = shaped(&mut random, op_code, 100);
            for len in 0..=full.len() {
                taken += read_with_everything(&full[..len], None);
            }
            // One byte changed at every position of the first 30 bytes.
            for at in 0..30 {
                let mut changed = full.clone();
                changed[at] ^= 1 << (random.next() % 8);
                taken += read_with_everything(&changed, None);
            }
        }
    }
    assert!(taken > 0);
}

#[test]
fn the_checked_door_takes_any_packets_without_panic() {
    let mut random = Random(0x1357_9bdf_0246_8ace);
    let (mut ready, mut not_ready) = (0usize, 0usize);
    for _ in 0..20_000 {
        let mut buffer = [0u8; 40];
        random.fill(&mut buffer);
        let len = (random.next() % 41) as usize;
        let Ok(mut data) = ReadData::new(&buffer[..len]) else { continue };
        for _ in 0..=(random.next() % 4) {
            match data.message() {
                // Whatever came through is read by every reader.
                Ok(message) => ready += 1 + read_answer_with_everything(message, None),
                Err(_) => not_ready += 1,
            }
            random.fill(&mut buffer);
            let _ = data.add_data(&buffer[..(random.next() % 41) as usize]);
        }
    }
    // Random packets have a good checksum once in 256.
    assert!(ready > 0 && not_ready > ready);
}

#[test]
fn every_status_mask_is_read_without_panic_at_every_length() {
    let mut random = Random(0x5555_aaaa_1234_8765);
    let mut taken = 0usize;
    // Every field mask, with enough bytes for all fields (57), and cut at a few lengths.
    for mask in 0..=u16::MAX {
        let mut message = [0u8; 2 + 57 + 3];
        random.fill(&mut message);
        message[0] = mask as u8;
        message[1] = (mask >> 8) as u8;
        let cut = (random.next() % 63) as usize;
        // With no known patch and with one, so that the patch id check runs too.
        for (len, patch_id) in [(message.len(), None), (cut, None), (message.len(), NonZeroU16::new(0x1234))] {
            taken += usize::from(parse_status(&message[..len], patch_id).is_ok());
            // The same fields in a notification and in the answer of synchronize.
            let mut notification = vec![32u8];
            notification.extend_from_slice(&message[..len]);
            taken += usize::from(parse_notification(&notification, patch_id).is_ok());
            let mut answer = vec![0, OpCode::Synchronize.code(), 0, 0, 0, 0, 32];
            answer.extend_from_slice(&message[..len]);
            let read = through_read_data(&answer, |message| synchronize().into_parts().1.decode(message, patch_id).is_ok());
            taken += usize::from(read == Some(true));
        }
    }
    assert!(taken > 0);
}

#[test]
fn every_record_type_is_read_without_panic_at_every_length() {
    let mut random = Random(0x0f0f_f0f0_1357_2468);
    let mut taken = 0usize;
    for record_type in 0..=u8::MAX {
        for header in [170u8, 0, 255] {
            let mut message = shaped(&mut random, OpCode::GetRecord, 90);
            message[6] = header;
            message[8] = record_type;
            for len in 0..=message.len() {
                let read = through_read_data(&message[..len], |m| get_record(RecordIndex::new(0), None).into_parts().1.decode(m).is_ok());
                taken += usize::from(read == Some(true));
            }
        }
    }
    assert!(taken > 0);
}

/// Sends a request the way a caller does: the command goes to the packet cutter for good, and
/// every packet is taken. Returns the number of packets.
fn send<A>(request: Request<A>) -> usize {
    let (command, expected) = request.into_parts();
    assert_eq!(expected.op_code().code(), command.op_code());
    assert!((1..=MAX_COMMAND_LEN).contains(&command.as_bytes().len()));
    let mut packets = CommandPackets::new(command, 255);
    let mut given = 0usize;
    while let Some(packet) = packets.next_packet() {
        assert!((6..=20).contains(&packet.as_bytes().len()));
        given += 1;
    }
    assert_eq!(given, packets.packet_count());
    assert!(packets.all_packets_consumed());
    given
}

#[test]
fn the_conversions_take_every_edge_value_without_panic() {
    let doubles = [
        0.0,
        -0.0,
        0.05,
        -0.05,
        0.025,
        -0.025,
        0.075,
        -f64::MIN_POSITIVE,
        3276.75,
        3276.8,
        204.75,
        204.8,
        1e300,
        -1e300,
        f64::MIN_POSITIVE,
        f64::MAX,
        f64::MIN,
        f64::INFINITY,
        f64::NEG_INFINITY,
        f64::NAN,
        4_503_599_627_370_495.5,
        4_503_599_627_370_496.0,
        -4_503_599_627_370_496.0,
        2_147_483_647.5,
        -2_147_483_648.5,
        9.3e18,
        -9.3e18,
    ];
    let mut made = 0usize;
    for &value in &doubles {
        let _ = (kotlin_to_int(value), kotlin_round_to_int(value), Units::new(value).get(), UnitsPerHour::new(value).get());
        for steps in [Units::new(value).to_steps(), Units::new(value).to_steps_cut()].into_iter().flatten() {
            made += 1;
            // What came out is a whole number of steps, and it tells its units.
            assert!(steps.units().get() >= 0.0);
        }
        if let Ok(rate) = UnitsPerHour::new(value).to_steps() {
            made += 1;
            assert!(rate.units_per_hour().get() >= 0.0);
        }
    }
    for seconds in [0u32, 59, 60, 86_399, 86_400, 65_535 * 60 + 59, 65_536 * 60, u32::MAX] {
        made += usize::from(Minutes::from_seconds_cut(seconds).is_some());
    }
    for value in [0u32, 1, u32::MAX] {
        let _ = steps_to_units(value);
    }
    assert!(made > 0);
}

#[test]
fn the_builders_take_every_edge_value_without_panic() {
    let steps = [0u16, 1, 2, 20, 800, 0xfff, 0x1000, 0x7fff, 0x8000, u16::MAX];
    let minutes = [0u16, 1, 30, 1439, 1440, 4095, 4096, u16::MAX];
    let mut built = 0usize;
    for &amount in &steps {
        built += set_bolus(Steps::new(amount)).map(send).unwrap_or(0);
        for &duration in &minutes {
            built += set_temp_basal(StepsPerHour::new(amount), Minutes::new(duration)).map(send).unwrap_or(0);
        }
        for alarm_setting in AlarmSetting::ALL {
            for &other in &steps {
                let settings =
                    PatchSettings { expiration: amount % 2 == 0, alarm_setting, hourly_max: Steps::new(amount), daily_max: Steps::new(other) };
                built += set_patch(&settings).map(send).unwrap_or(0);
                built += activate(&settings, Steps::new(other), &any_profile()).map(send).unwrap_or(0);
            }
        }
    }
    // Profiles of every size, with every edge of a rate and of a start, in a good and in a bad
    // shape.
    for &rate in &steps {
        for &first_start in &minutes {
            for &step in &[0u16, 1, 10, 17, 30, 1000] {
                for count in [0, 1, 2, 24, 48, 78, 79, MAX_BASAL_ENTRIES, MAX_BASAL_ENTRIES + 1, 300] {
                    let entries: Vec<BasalEntry> = (0..count)
                        .map(|index| BasalEntry {
                            rate: StepsPerHour::new(rate),
                            start: Minutes::new(first_start.wrapping_add((index as u16).wrapping_mul(step))),
                        })
                        .collect();
                    let Ok(profile) = BasalProfile::from_entries(&entries) else { continue };
                    built += set_basal_profile(&profile).map(send).unwrap_or(0);
                    built += activate(&any_settings(), Steps::new(rate), &profile).map(send).unwrap_or(0);
                }
            }
        }
    }
    let ints = [0, 1, -1, 40, 720, 721, 3276, 3277, 65535, 65536, i32::MAX, i32::MIN];
    for &offset in &ints {
        for seconds in [0, 1, u32::MAX] {
            built += set_time_zone(offset, seconds).map(send).unwrap_or(0);
            built += send(set_time(seconds));
            let _ = pump_seconds_to_unix_millis(seconds);
        }
    }
    for millis in [i64::MIN, i64::MIN + 1, -1, 0, 1_388_534_399_999, 1_388_534_400_000, 1_781_000_000_123, i64::MAX - 1, i64::MAX] {
        built += usize::from(pump_seconds_from_unix_millis(millis).is_ok());
    }
    for value in [0u16, 1, 255, 256, u16::MAX] {
        built += send(clear_alarm(value)) + send(get_record(RecordIndex::new(value), NonZeroU16::new(value)));
    }
    for value in [0u32, 1, u32::MAX] {
        built += send(authorize(value, i64::MIN)) + send(authorize(value, i64::MAX));
    }
    built += send(synchronize()) + send(subscribe()) + send(get_device_type()) + send(get_time()) + send(prime());
    built += send(cancel_bolus()) + send(cancel_temp_basal()) + send(resume_pump()) + send(stop_patch());
    assert!(built > 0);
}

#[test]
fn the_longest_commands_fit_the_packet_cutter() {
    // One entry every 10 minutes from 00:00 on.
    let entries: Vec<BasalEntry> =
        (0..MAX_BASAL_ENTRIES as u16 + 1).map(|index| BasalEntry { rate: StepsPerHour::new(20), start: Minutes::new(index * 10) }).collect();
    // The longest basal profile: 82 entries. It fits in set basal profile, not in activate.
    let longest = BasalProfile::from_entries(&entries[..MAX_BASAL_ENTRIES]).unwrap();
    let request = set_basal_profile(&longest).unwrap();
    assert_eq!(request.command().as_bytes().len(), 2 + 1 + 3 * MAX_BASAL_ENTRIES);
    assert_eq!(send(request), 17);
    assert!(activate(&any_settings(), Steps::new(0), &longest).is_err());
    // The longest activate: 78 entries, 250 bytes.
    let request = activate(&any_settings(), Steps::new(0), &BasalProfile::from_entries(&entries[..78]).unwrap()).unwrap();
    assert_eq!(request.command().as_bytes().len(), 15 + 1 + 3 * 78);
    assert_eq!(send(request), 17);
    assert!(activate(&any_settings(), Steps::new(0), &BasalProfile::from_entries(&entries[..79]).unwrap()).is_err());
    assert!(BasalProfile::from_entries(&entries).is_err());
}

/// Reads every value of the state. Returns a number so that the calls are not dropped.
fn look_at(state: &State) -> usize {
    let basal = state.last_basal();
    let bolus = state.last_bolus();
    let progress = state.bolus_progress();
    let floats = [state.battery_voltage_a(), state.battery_voltage_b(), state.reservoir().units().get(), bolus.units.unwrap_or(0.0)];
    let numbers = [
        state.serial(),
        state.patch_start_time().get(),
        state.suspend_time().get(),
        state.last_time_from_pump().get(),
        basal.start_time.get(),
        progress.last_time.get(),
        bolus.time.map_or(0, UnixMillis::get),
        i64::from(state.device_type()),
        i64::from(state.patch_id().get()),
        i64::from(state.session_token().get()),
        i64::from(state.current_sequence().get()),
        i64::from(state.synced_sequence().get()),
        i64::from(state.time_zone_offset_minutes()),
        i64::from(state.pump_state().byte()),
        i64::from(state.active_alarms().bits()),
        i64::from(state.pump_warning().index()),
        i64::from(state.prime_progress()),
        i64::from(state.battery_a_raw()) + i64::from(state.battery_b_raw()),
        i64::from(basal.rate.get()) + i64::from(basal.sequence.get()) + i64::from(basal.patch_id) + i64::from(basal.duration_minutes),
        i64::from(basal.basal_type.index()),
        i64::from(state.temp_basal_rate().get()),
        i64::from(state.last_stop_sequence().get()) + i64::from(state.last_stop_patch_id()),
        i64::from(state.patch_age()),
        i64::from(progress.delivered.get()),
    ];
    let flags = [state.patch_primed(), state.temp_basal_in_progress(), progress.done, state.sw_version().is_some(), state.patch_id().is_none()];
    floats.len() + numbers.len() + flags.len() + state.basal_profile().as_bytes().len()
}

/// Gives one answer to the reader of each command that changes the state, and the result to
/// the state. Returns how many updates the state took.
fn update_with_everything(state: &mut State, bytes: &[u8], now: UnixMillis, context: BasalContext, profile: &BasalProfile) -> usize {
    // The answer of synchronize is read and stored in one call.
    let (_, sync) = synchronize().into_parts();
    let mut taken = match through_read_data(bytes, |message| state.apply_synchronize(&sync, message, now, context)) {
        Some(result) => usize::from(result.is_ok_and(|effects| effects.len() <= MAX_EFFECTS)),
        None => return 0,
    };
    let state_only = &*state;
    let Some(read) = through_read_data(bytes, |message| {
        (
            state_only.authorize().into_parts().1.decode(message).ok(),
            get_time().into_parts().1.decode(message).ok(),
            set_time_zone(context.duration_minutes, 0).ok().and_then(|request| request.into_parts().1.decode(message).ok()),
            activate(&any_settings(), Steps::new(0), profile).ok().and_then(|request| request.into_parts().1.decode(message).ok()),
            set_basal_profile(profile).ok().and_then(|request| request.into_parts().1.decode(message).ok()),
            set_temp_basal(StepsPerHour::new(0), Minutes::new(30)).ok().and_then(|request| request.into_parts().1.decode(message).ok()),
            cancel_temp_basal().into_parts().1.decode(message).ok(),
            stop_patch().into_parts().1.decode(message).ok(),
            state_only.get_record(RecordIndex::new(0)).into_parts().1.decode(message).ok(),
        )
    }) else {
        return 0;
    };
    let (authorized, time, time_zone, activated, profile_set, temp_basal, cancelled, stopped, record) = read;
    if let Some(answer) = authorized {
        state.apply_authorize(&answer);
        taken += 1;
    }
    if let Some(answer) = time {
        state.apply_time(&answer);
        taken += 1;
    }
    if let Some(ack) = time_zone {
        state.apply_time_zone(ack);
        taken += 1;
    }
    if let Some(answer) = activated {
        let effects = state.apply_activate(&answer, profile, now, context);
        taken += usize::from(effects.is_ok_and(|effects| effects.len() <= MAX_EFFECTS));
    }
    if let Some(answer) = profile_set {
        taken += usize::from(state.apply_basal_profile(&answer, profile, context).is_ok());
    }
    for answer in [temp_basal, cancelled].into_iter().flatten() {
        taken += usize::from(state.apply_temp_basal(&answer, context).is_ok());
    }
    if let Some(answer) = stopped {
        taken += state.apply_stop_patch(&answer).len() + 1;
    }
    if let Some(answer) = record {
        taken += usize::from(state.apply_record(&answer, context.duration_minutes % 2 == 0, context).is_ok());
    }
    taken
}

/// A handover with any values, also ones that no pump and no phone would give.
fn any_handover(random: &mut Random) -> Handover {
    let mut profile = [0u8; MAX_PROFILE_BYTES];
    random.fill(&mut profile);
    // Often a small count byte, so that the rate reader walks the entries.
    if random.next() % 2 == 0 {
        profile[0] = (random.next() % 30) as u8;
    }
    let len = match random.next() % 4 {
        0 => (random.next() % (MAX_PROFILE_BYTES as u64 + 1)) as usize,
        _ => 1 + 3 * (random.next() % 30) as usize,
    };
    Handover {
        serial: random.next() as i64 >> (random.next() % 64),
        device_type: random.next() as u8,
        sw_version: (random.next() % 2 == 0).then_some([random.next() as u8, 1, 2]),
        patch_id: PatchId::new(random.next() as u32 >> (random.next() % 32)),
        session_token: SessionToken::new(random.next() as u32),
        patch_start_time: UnixMillis::new(random.next() as i64),
        current_sequence: RecordIndex::new(random.next() as u16),
        synced_sequence: RecordIndex::new(random.next() as u16),
        basal_profile: StoredProfile::from_bytes(&profile[..len]).unwrap(),
        time_zone_offset_minutes: random.next() as i32,
        pump_state_byte: if random.next() % 4 == 0 { random.next() as u8 } else { 32 },
        last_bolus_time: (random.next() % 2 == 0).then_some(UnixMillis::new(random.next() as i64)),
        last_bolus_units: (random.next() % 2 == 0).then_some(f64::from_bits(random.next())),
    }
}

#[test]
fn the_state_takes_any_bytes_and_any_values_without_panic() {
    let mut random = Random(0x2468_ace0_1357_9bdf);
    let mut state = State::new();
    let mut link = Link::new();
    let longest: Vec<BasalEntry> =
        (0..MAX_BASAL_ENTRIES as u16).map(|index| BasalEntry { rate: StepsPerHour::new(index), start: Minutes::new(index * 10) }).collect();
    let profiles = [any_profile(), BasalProfile::from_entries(&longest).unwrap()];
    let (mut taken, mut imported, mut seen) = (0usize, 0usize, 0usize);
    for round in 0..30_000usize {
        let mut buffer = [0u8; 120];
        random.fill(&mut buffer);
        let len = (random.next() % 121) as usize;
        let now = UnixMillis::new(random.next() as i64);
        let minute_of_day = Minutes::new(random.next() as u16 >> (random.next() % 16));
        let context = BasalContext { minute_of_day, duration_minutes: random.next() as i32 };

        // What a caller writes, in any order.
        match random.next() % 24 {
            0 => state = State::new(),
            1 | 2 => imported += usize::from(state.import_handover(&any_handover(&mut random)).is_ok()),
            3 => state.reset_patch_parameters(),
            4 => state.set_pump_state(PumpState::ALL[(random.next() % 25) as usize]),
            5 => state.add_alarm(AlarmState::ALL[(random.next() % 19) as usize]),
            6 => state.remove_alarm(AlarmState::ALL[(random.next() % 19) as usize]),
            7 => state.clear_alarms(),
            8 => state.set_serial(random.next() as i64),
            9 => state.set_session_token(SessionToken::new(random.next() as u32)),
            10 => state.set_last_basal_duration(random.next() as i32),
            _ => {}
        }

        // A notification: any bytes, and bytes with a state byte of the list, a small field
        // mask and the patch id of the state where a field holds one.
        if round % 2 == 0 {
            buffer[0] = PumpState::ALL[(random.next() % 25) as usize].byte();
            let mask = (random.next() & random.next() & random.next()) as u16;
            buffer[1] = mask as u8;
            buffer[2] = (mask >> 8) as u8;
            let [low, high, ..] = state.patch_id().get().to_le_bytes();
            for at in (3..buffer.len() - 1).step_by(2) {
                if random.next() % 3 == 0 {
                    (buffer[at], buffer[at + 1]) = (low, high);
                }
            }
        }
        let result = state.apply_notification(&buffer[..len], now, context);
        taken += usize::from(result.is_ok_and(|effects| effects.len() <= MAX_EFFECTS && effects.iter().count() == effects.len()));

        // An answer that says "good" for one of the commands, with any fields.
        let op_code = OP_CODES[round % OP_CODES.len()];
        let message_len = 3 + (random.next() % 100) as usize;
        let mut message = shaped(&mut random, op_code, message_len);
        if op_code == OpCode::GetRecord && message.len() > 8 && random.next() % 4 != 0 {
            message[6] = 170;
            message[8] = [1, 2, 9, 65, 66][(random.next() % 5) as usize];
        }
        taken += update_with_everything(&mut state, &message, now, context, &profiles[round % 2]);

        // What a caller reads and builds from the state.
        seen += look_at(&state);
        seen += usize::from(state.export_handover().is_some_and(|handover| handover.serial == state.serial()));
        let _ = state.basal_profile().rate_at(context.minute_of_day);
        let _ = basal_rate_at(&buffer[..len], context.minute_of_day);
        let sequence = link.next_sequence();
        let sent = link.send(state.authorize());
        assert_eq!(sent.sequence, sequence);
        assert_eq!(link.send(state.get_record(RecordIndex::new(round as u16))).sequence, sequence.wrapping_add(1));
    }
    // Some of these calls must have gone all the way through.
    assert!(taken > 1000 && imported > 100 && seen > 0, "taken {taken}, imported {imported}");
}

#[test]
fn the_rate_reader_takes_every_count_byte_at_every_length_without_panic() {
    let mut random = Random(0x0bad_cafe_f00d_1234);
    let (mut rates, mut cut) = (0usize, 0usize);
    for count in 0..=u8::MAX {
        for len in 0..=40usize {
            let mut profile = [0u8; 40];
            random.fill(&mut profile);
            profile[0] = count;
            for minute in [0u16, 1, 599, 1439, 1440, 4095, 4096, u16::MAX, random.next() as u16 % 1440] {
                match basal_rate_at(&profile[..len], Minutes::new(minute)) {
                    // A rate of a profile has 12 bits.
                    Ok(rate) => rates += usize::from(rate.get() <= 0xfff),
                    Err(_) => cut += 1,
                }
            }
        }
    }
    assert_eq!(rates + cut, 256 * 41 * 9);
    assert!(cut > 0);
}
