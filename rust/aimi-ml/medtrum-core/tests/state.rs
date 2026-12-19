// Medtrum driver core - MTRDIAB
//! The rules and the limits of the pump state, the handover and the link that a caller must be
//! able to trust. The shared vector file of slice P5 compares the state with the Kotlin state
//! step by step; these tests say the main rules in plain words, and they hold the limits that
//! Kotlin does not have.

mod common;

use common::through_read_data;
use medtrum_core::{
    activate, basal_rate_at, get_time, set_bolus, set_time_zone, stop_patch, synchronize, AlarmSet, AlarmSetting, AlarmState,
    ApplyError, BasalContext, BasalEntry, BasalProfile, BasalType, Effect, Handover, HandoverError, Link, Minutes, PatchId, PatchSettings, ProfileCut,
    ProfileTooLong, PumpState, RecordIndex, SessionToken, State, StatusError, Steps, StepsPerHour, StoredProfile, UnixMillis,
    MAX_BASAL_ENTRIES, MAX_EFFECTS, MAX_PROFILE_BYTES,
};

/// 2026-01-01 00:00:00 UTC in pump seconds. A round date, not a moment of a pump.
const FIXED_TIME: u32 = 378_691_200;
const EPOCH: i64 = 1_388_534_400_000;

/// A patch id and a serial number that are plainly made up.
const PATCH: u16 = 0x1234;
const SERIAL: i64 = 0x0a0b_0c0d;

fn context(minute: u16, duration: i32) -> BasalContext {
    BasalContext { minute_of_day: Minutes::new(minute), duration_minutes: duration }
}

fn three_entries() -> BasalProfile {
    let entry = |start, rate| BasalEntry { rate: StepsPerHour::new(rate), start: Minutes::new(start) };
    BasalProfile::from_entries(&[entry(0, 20), entry(360, 12), entry(1080, 30)]).unwrap()
}

fn handover() -> Handover {
    Handover {
        serial: SERIAL,
        device_type: 80,
        sw_version: Some([1, 2, 3]),
        patch_id: PatchId::new(u32::from(PATCH)),
        session_token: SessionToken::new(0x1122_3344),
        patch_start_time: UnixMillis::new(EPOCH + i64::from(FIXED_TIME) * 1000),
        current_sequence: RecordIndex::new(100),
        synced_sequence: RecordIndex::new(90),
        basal_profile: StoredProfile::from(&three_entries()),
        time_zone_offset_minutes: 60,
        pump_state_byte: PumpState::Active.byte(),
        last_bolus_time: None,
        last_bolus_units: None,
    }
}

fn paired() -> State {
    let mut state = State::new();
    state.import_handover(&handover()).unwrap();
    state
}

fn le(value: u32, count: usize) -> Vec<u8> {
    value.to_le_bytes()[..count].to_vec()
}

/// A basal field of a status: type, sequence, patch id, start, rate.
fn basal_field(basal_type: u8, sequence: u16, patch: u16, start: u32, rate: u16) -> Vec<u8> {
    [vec![basal_type], le(sequence.into(), 2), le(patch.into(), 2), le(start, 4), le(rate.into(), 3)].concat()
}

/// A notification of an active pump with the given field mask and field bytes.
fn notification(mask: u16, fields: &[u8]) -> Vec<u8> {
    [vec![32], le(mask.into(), 2), fields.to_vec()].concat()
}

#[test]
fn a_new_state_is_the_kotlin_one() {
    let state = State::new();
    assert_eq!(state, State::default());
    assert_eq!((state.serial(), state.device_type(), state.sw_version()), (0, 0, None));
    assert!(state.patch_id().is_none());
    assert_eq!((state.current_sequence().get(), state.synced_sequence().get()), (0, 0));
    assert_eq!(state.basal_profile().as_bytes(), [0]);
    assert_eq!(state.pump_state(), PumpState::None);
    assert!(!state.patch_primed());
    assert!(state.active_alarms().is_empty());
    assert_eq!(state.active_alarms(), AlarmSet::empty());
    assert_eq!(state.pump_warning(), AlarmState::None);
    assert_eq!(state.last_basal().basal_type, BasalType::None);
    assert_eq!((state.last_bolus().time, state.last_bolus().units), (None, None));
    // Kotlin: `bolusDone` starts as true.
    assert!(state.bolus_progress().done);
    assert!(state.export_handover().is_none());
}

#[test]
fn the_patch_is_primed_from_priming_until_stopped() {
    let mut state = State::new();
    for (pump_state, primed) in [
        (PumpState::Idle, false),
        (PumpState::Filled, false),
        (PumpState::Priming, true),
        (PumpState::Filled, true),
        (PumpState::None, true),
        (PumpState::NoCalibration, true),
        (PumpState::Stopped, false),
        (PumpState::Ejected, true),
        (PumpState::Stopped, false),
        (PumpState::Active, true),
    ] {
        state.set_pump_state(pump_state);
        assert_eq!((state.pump_state(), state.patch_primed()), (pump_state, primed));
    }
}

#[test]
fn a_refused_status_stores_the_pump_state_and_nothing_else() {
    let mut state = paired();
    // A reservoir of 8001 steps (more than 400 U), then a reservoir of 100 steps.
    let refused = Err(ApplyError::Status(StatusError::ReservoirOutOfRange));
    for (bytes, wanted) in [([69u8, 0x20, 0x00, 0x41, 0x1f], refused), ([33, 0x20, 0x00, 100, 0], Ok(true))] {
        let result = state.apply_notification(&bytes, UnixMillis::new(1), context(0, 0)).map(|effects| effects.is_empty());
        assert_eq!(result, wanted);
        assert_eq!(state.pump_state().byte(), bytes[0]);
    }
    assert_eq!(state.reservoir().get(), 100);
}

#[test]
fn a_state_refuses_the_status_of_another_patch_also_with_a_patch_id_of_4_bytes() {
    let storage = |patch: u16| notification(0x0100, &[le(101, 2), le(patch.into(), 2)].concat());
    let take = |state: &mut State, patch: u16| state.apply_notification(&storage(patch), UnixMillis::new(1), context(0, 0)).map(|_| ());
    let other_patch = |got| Err(ApplyError::Status(StatusError::PatchIdMismatch { got }));
    let mut state = paired();
    assert_eq!(take(&mut state, PATCH), Ok(()));
    assert_eq!(take(&mut state, PATCH + 1), other_patch(PATCH + 1));
    // The patch of the state is still its own: a status of another patch was not stored.
    assert_eq!(state.patch_id().get(), u32::from(PATCH));

    // A patch id of 4 bytes whose low 2 bytes are the id of the status. Kotlin stores the 4
    // bytes of the answer of activate and then no status is of that patch.
    let mut wide = handover();
    wide.patch_id = PatchId::new(0x0001_0000 + u32::from(PATCH));
    state.import_handover(&wide).unwrap();
    assert_eq!(take(&mut state, PATCH), other_patch(PATCH));
    // The get record command writes the low 2 bytes, as Kotlin does.
    assert_eq!(state.get_record(RecordIndex::new(7)).command().as_bytes(), [99, 7, 0, 0x34, 0x12]);

    // No patch: every status is taken.
    wide.patch_id = PatchId::NONE;
    state.import_handover(&wide).unwrap();
    assert_eq!(take(&mut state, PATCH), Ok(()));
}

#[test]
fn one_status_can_give_the_most_effects_in_the_kotlin_order() {
    let mut no_patch = handover();
    no_patch.patch_id = PatchId::NONE;
    let mut state = State::new();
    state.import_handover(&no_patch).unwrap();
    // Bolus, basal, patch start time and storage, for a state that knows no patch.
    let basal = basal_field(1, 130, PATCH, FIXED_TIME + 110, 20);
    let fields = [vec![0x81, 40, 0], basal, le(FIXED_TIME + 60, 4), le(60, 2), le(PATCH.into(), 2)].concat();
    let effects = state.apply_notification(&notification(0x014a, &fields), UnixMillis::new(5), context(600, 0)).unwrap();
    assert_eq!(effects.len(), MAX_EFFECTS);
    let start_time = UnixMillis::new(EPOCH + i64::from(FIXED_TIME + 60) * 1000);
    let list: Vec<Effect> = effects.iter().collect();
    assert_eq!(list[0], Effect::BolusUpdate);
    assert!(matches!(list[1], Effect::BasalStatus(basal) if basal.base_rate.get() == 12 && basal.rate.get() == 20));
    assert_eq!(list[2..], [Effect::BasalOfOtherPatch { got: PATCH }, Effect::StorageOfOtherPatch { got: PATCH }, Effect::NewPatch { start_time }]);
    // The patch of the status is the patch now, and its sequence number is the current one,
    // though the basal had told a higher one.
    assert_eq!(state.patch_id().get(), u32::from(PATCH));
    assert_eq!((state.current_sequence().get(), state.synced_sequence().get()), (60, 1));
    assert_eq!(state.patch_start_time(), start_time);
}

#[test]
fn the_answer_of_activate_makes_a_new_patch() {
    let mut state = paired();
    let profile = three_entries();
    let settings =
        PatchSettings { expiration: true, alarm_setting: AlarmSetting::BeepOnly, hourly_max: Steps::new(500), daily_max: Steps::new(1600) };
    let (_, expected) = activate(&settings, Steps::new(0), &profile).unwrap().into_parts();
    // Patch id 0x2345 in 4 bytes, the pump time, then a standard basal with sequence 3.
    let message = [vec![0, 18, 0, 0, 0, 0], le(0x2345, 4), le(FIXED_TIME, 4), vec![1, 12, 0, 3, 0, 0x45, 0x23], le(FIXED_TIME, 4)].concat();
    let answer = through_read_data(&message, |message| expected.decode(message)).unwrap().unwrap();
    // 77 is the time of the phone and is no longer used: the patch is dated by the time it gives.
    let effects = state.apply_activate(&answer, &profile, UnixMillis::new(77), context(0, 0)).unwrap();
    let from_pump = EPOCH + i64::from(FIXED_TIME) * 1000;
    assert_eq!(effects.iter().next(), Some(Effect::NewPatch { start_time: UnixMillis::new(from_pump) }));
    assert_eq!(effects.len(), 2);
    assert_eq!(state.patch_id().get(), 0x2345);
    assert_eq!(state.patch_start_time().get(), from_pump);
    // The sequence number went down from 100 to the one of the answer.
    assert_eq!((state.current_sequence().get(), state.synced_sequence().get()), (3, 1));
    assert_eq!(state.last_time_from_pump().get(), EPOCH + i64::from(FIXED_TIME) * 1000);
    assert_eq!(state.last_basal().rate.get(), 12);
}

#[test]
fn the_other_answers_store_their_values() {
    let mut state = paired();
    let (_, time) = get_time().into_parts();
    let message = [vec![0, 11, 0, 0, 0, 0], le(FIXED_TIME, 4)].concat();
    state.apply_time(&through_read_data(&message, |message| time.decode(message)).unwrap().unwrap());
    assert_eq!(state.last_time_from_pump().get(), EPOCH + i64::from(FIXED_TIME) * 1000);

    // The answer of stop patch for another patch: told, and stored all the same.
    let (_, stop) = stop_patch().into_parts();
    let message = [vec![0, 31, 0, 0, 0, 0], le(105, 2), le(0x4321, 2)].concat();
    let effects = state.apply_stop_patch(&through_read_data(&message, |message| stop.decode(message)).unwrap().unwrap());
    assert_eq!(effects.iter().collect::<Vec<_>>(), [Effect::StopOfOtherPatch { got: 0x4321 }]);
    assert_eq!((state.last_stop_sequence().get(), state.last_stop_patch_id(), state.current_sequence().get()), (105, 0x4321, 105));

    // The answer of synchronize is read with the patch id of the state.
    let (_, sync) = synchronize().into_parts();
    let message = [vec![0, 3, 0, 0, 0, 0, 69], le(0x0100, 2), le(200, 2), le(PATCH.into(), 2)].concat();
    let result = through_read_data(&message, |message| state.apply_synchronize(&sync, message, UnixMillis::new(1), context(0, 0)));
    assert!(result.unwrap().unwrap().is_empty());
    assert_eq!((state.pump_state(), state.current_sequence().get()), (PumpState::Suspended, 200));

    state.reset_patch_parameters();
    assert!(state.patch_id().is_none());
    assert_eq!((state.current_sequence().get(), state.synced_sequence().get(), state.patch_start_time().get()), (1, 1, 0));
    // The serial number and the session token stay.
    assert_eq!((state.serial(), state.session_token().get()), (SERIAL, 0x1122_3344));
}

#[test]
fn a_handover_is_taken_whole_or_not_at_all() {
    let mut first = paired();
    first.set_pump_state(PumpState::Suspended);
    let exported = first.export_handover().unwrap();
    let mut second = State::new();
    second.import_handover(&exported).unwrap();
    assert_eq!(second.export_handover().unwrap(), exported);
    // The rule of the pump state setter ran.
    assert!(second.patch_primed());

    for (change, wanted) in [
        ((0i64, 32u8), HandoverError::NoSerial),
        ((-1, 32), HandoverError::NoSerial),
        ((i64::MIN, 32), HandoverError::NoSerial),
        ((SERIAL, 7), HandoverError::UnknownPumpState(7)),
        ((SERIAL, 255), HandoverError::UnknownPumpState(255)),
        // The serial number is looked at first.
        ((0, 7), HandoverError::NoSerial),
    ] {
        let mut bad = exported.clone();
        (bad.serial, bad.pump_state_byte) = change;
        // Every other value is new, so a partly taken handover would be seen.
        bad.device_type = 1;
        bad.patch_id = PatchId::new(9);
        bad.session_token = SessionToken::new(9);
        bad.current_sequence = RecordIndex::new(9);
        bad.basal_profile = StoredProfile::unset();
        let before = second.clone();
        assert_eq!(second.import_handover(&bad), Err(wanted));
        assert_eq!(second, before);
    }
    // No pump paired: nothing to hand over. A serial number under 0 is handed over, as in
    // Kotlin, and no state takes it.
    assert!(State::new().export_handover().is_none());
    let mut negative = State::new();
    negative.set_serial(-5);
    assert_eq!(State::new().import_handover(&negative.export_handover().unwrap()), Err(HandoverError::NoSerial));
}

#[test]
fn a_stored_profile_holds_what_a_command_profile_holds_and_no_more() {
    assert_eq!(MAX_PROFILE_BYTES, 1 + 3 * MAX_BASAL_ENTRIES);
    assert_eq!(StoredProfile::unset().as_bytes(), [0]);
    assert_eq!(StoredProfile::from_bytes(&[]).unwrap().as_bytes(), []);
    assert!(StoredProfile::from_bytes(&[1; MAX_PROFILE_BYTES]).is_ok());
    assert_eq!(StoredProfile::from_bytes(&[1; MAX_PROFILE_BYTES + 1]), Err(ProfileTooLong));
    assert_eq!(StoredProfile::from_bytes(&[0; 4096]), Err(ProfileTooLong));
    // The longest profile of a command fits.
    let entries: Vec<BasalEntry> =
        (0..MAX_BASAL_ENTRIES as u16).map(|index| BasalEntry { rate: StepsPerHour::new(20), start: Minutes::new(index * 10) }).collect();
    let longest = BasalProfile::from_entries(&entries).unwrap();
    assert_eq!(StoredProfile::from(&longest).as_bytes(), longest.as_bytes());
}

#[test]
fn the_rate_of_a_profile_at_a_time_of_day() {
    let profile = three_entries();
    for (minute, steps) in [(0, 20), (359, 20), (360, 12), (1079, 12), (1080, 30), (1439, 30), (1440, 0), (u16::MAX, 0)] {
        assert_eq!(basal_rate_at(profile.as_bytes(), Minutes::new(minute)), Ok(StepsPerHour::new(steps)), "minute {minute}");
    }
    // No profile, and a count byte that tells more entries than there are.
    assert_eq!(basal_rate_at(&[], Minutes::new(0)), Ok(StepsPerHour::new(0)));
    assert_eq!(basal_rate_at(&[0], Minutes::new(0)), Ok(StepsPerHour::new(0)));
    let cut = [5, 0x58, 0x42, 0x01];
    assert_eq!(basal_rate_at(&cut, Minutes::new(600)), Ok(StepsPerHour::new(20)));
    assert_eq!(basal_rate_at(&cut, Minutes::new(599)), Err(ProfileCut));
}

#[test]
fn a_link_counts_from_0_and_starts_again_after_255() {
    let mut link = Link::new();
    for round in 0..600u32 {
        let wanted = (round % 256) as u8;
        assert_eq!(link.next_sequence(), wanted);
        let mut sent = link.send(set_bolus(Steps::new(1)).unwrap());
        assert_eq!(sent.sequence, wanted);
        // The number is the third byte of the packet.
        assert_eq!(sent.packets.next_packet().unwrap().as_bytes()[2], wanted);
        assert_eq!(sent.expected.op_code().code(), 19);
    }
    assert_eq!(Link::default().next_sequence(), 0);
}

#[test]
fn a_handover_with_a_last_bolus_that_is_not_an_amount_is_refused() {
    for units in [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, -0.05, -f64::MIN_POSITIVE] {
        let mut bad = handover();
        bad.last_bolus_units = Some(units);
        let mut state = State::new();
        assert_eq!(state.import_handover(&bad), Err(HandoverError::BadLastBolus), "{units}");
        assert_eq!(state, State::new());
    }
    // Zero, also with a sign bit, and any amount above it are taken. There is no ceiling here.
    for units in [0.0, -0.0, 0.05, 1.25, f64::MAX] {
        let mut good = handover();
        good.last_bolus_units = Some(units);
        let mut state = State::new();
        assert_eq!(state.import_handover(&good), Ok(()), "{units}");
        // A state never holds "not a number", so two states can always be compared.
        assert_eq!(state, state.clone());
    }
}

#[test]
fn the_answer_of_set_time_zone_brings_the_offset_that_was_sent() {
    let mut state = paired();
    // Over 12 hours the command carries the offset minus one day; the state stores the offset
    // that was asked, as in Kotlin.
    for offset in [-720, 0, 60, 780, 840] {
        let (_, expected) = set_time_zone(offset, FIXED_TIME).unwrap().into_parts();
        let ack = through_read_data(&[7, 12, 0, 0, 0, 0], |message| expected.decode(message)).unwrap().unwrap();
        assert_eq!(ack.utc_offset_minutes(), offset);
        state.apply_time_zone(ack);
        assert_eq!(state.time_zone_offset_minutes(), offset);
    }
}
