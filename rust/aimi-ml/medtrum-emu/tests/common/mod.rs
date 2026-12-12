// Medtrum patch emulator for tests - MTRDIAB
//! A small driver for the tests of the emulator, built from the driver core: one `Link`, one
//! `State`, the command functions and `ReadData`.
//!
//! It is test code and not the session of slice P7. It does what the Kotlin `MedtrumSession`
//! does, command by command, so that the same scenario can be played by the real Kotlin session
//! (see `tests/transcript.rs`): the handshake, the cancel before a temporary basal, the wait of
//! a bolus, the record loop. The lengths of its waits (30, 60 and 120 seconds for an answer, 20
//! seconds without bolus progress, the length of a bolus) are copied by hand from the Kotlin
//! session. The Kotlin replay does not check these numbers.
//!
//! While it runs it writes down every packet and every time step. That text is the transcript
//! file of slice P6.
//!
//! It also checks the meaning of what the emulator sends, each time, against what the emulated
//! patch holds: every answer of synchronize and every record field by field, and every
//! notification that is the last word of the patch at its moment. The bytes are read with the
//! readers of the driver core, which the vector files of slices P1 to P5 prove.

// Each test file uses a part of this module.
#![allow(dead_code)]

pub mod scenarios;

use medtrum_core::{
    activate, cancel_bolus, cancel_temp_basal, clear_alarm, get_device_type, get_time, parse_notification, prime, pump_seconds_from_unix_millis,
    pump_seconds_to_unix_millis, resume_pump, set_basal_profile, set_bolus, set_patch, set_temp_basal, set_time, set_time_zone, stop_patch,
    subscribe, synchronize, AlarmSetting, AnswerError, ApplyError, BasalContext, BasalEntry, BasalProfile, BolusType, Effect, Expected, Link,
    Message, Minutes, PatchSettings, PumpState, ReadData, Record, RecordAnswer, RecordIndex, Request, SessionToken, State, StatusFields, Steps,
    StepsPerHour, UnixMillis,
};
use medtrum_emu::{cut_answer, Config, Emulator, Event, Out, Record as PatchRecord};
use std::collections::VecDeque;
use std::num::NonZeroU16;

/// The session token of every scenario. A made-up number.
pub const TOKEN: u32 = 0x0102_0304;

/// How long the Kotlin session waits for the answer of a step of the handshake.
pub const CONNECT_PATIENCE_MS: u64 = 30_000;
/// How long the Kotlin session waits for the answer of a command.
pub const COMMAND_PATIENCE_MS: u64 = 60_000;
/// How long the Kotlin session waits for the answer of get record.
pub const RECORD_PATIENCE_MS: u64 = 120_000;

/// Bytes to hex, as the vector files write them.
pub fn hex(bytes: &[u8]) -> String {
    if bytes.is_empty() {
        return "-".into();
    }
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// What came back for one command.
#[derive(Debug, PartialEq)]
pub enum Got<T> {
    /// A good answer, read and stored.
    Answer(T),
    /// The patch answered with an error, or the answer was not the one of the command.
    Refused(AnswerError),
    /// Nothing came in the time the Kotlin session waits. The driver dropped the link.
    NoAnswer,
    /// The answer had a wrong checksum. The driver dropped the link, as the Kotlin transport
    /// and session do.
    BadAnswer,
    /// The link dropped before the answer was complete.
    LinkDown,
    /// The driver holds no link, so nothing was sent.
    NotSent,
}

impl<T> Got<T> {
    pub fn is_answer(&self) -> bool {
        matches!(self, Got::Answer(_))
    }
}

/// A basal profile from `(start minute, rate steps)` pairs.
pub fn profile(entries: &[(u16, u16)]) -> BasalProfile {
    let list: Vec<BasalEntry> = entries.iter().map(|&(start, rate)| BasalEntry { rate: StepsPerHour::new(rate), start: Minutes::new(start) }).collect();
    BasalProfile::from_entries(&list).expect("a good test profile")
}

/// The test driver, the emulator it talks to, and the transcript.
pub struct Driver {
    pub emu: Emulator,
    pub state: State,
    link: Link,
    /// True while the driver holds a link that passed the handshake. Kotlin: the phase `READY`.
    pub connected: bool,
    /// Kotlin `bolusDone` and `bolusAmountDelivered`, with the writes of
    /// `MedtrumSession.setBolus` at the start of a bolus. The pump state of the driver core has
    /// no writer for that start (an open point of slice P5), so the test driver keeps the two
    /// values.
    pub bolus_done: bool,
    pub bolus_delivered: u16,
    bolus_stopped: bool,
    /// The offset from UTC of the phone, in minutes.
    pub tz: i32,
    pub effects: Vec<Effect>,
    /// Notifications that the state refused.
    pub refused_notifications: usize,
    /// Notifications with a basal field of one byte: the transcript has a `refused` line for each.
    pub refused_shapes: usize,
    pub notifications: usize,
    pub records: Vec<RecordAnswer>,
    /// The joined bytes of the last complete answer.
    pub last_answer: Vec<u8>,
    /// How many answers of synchronize, notifications and records were compared with the
    /// emulated patch, field by field.
    pub verified_syncs: usize,
    pub verified_notifications: usize,
    pub verified_records: usize,
    pub log: Vec<String>,
    logged_ms: Option<u64>,
}

impl Driver {
    /// A driver that knows the serial number of the emulated pump and a session token, as a
    /// phone that picked the pump.
    pub fn new(name: &str, config: Config, tz: i32) -> Self {
        let mut state = State::new();
        state.set_serial(i64::from(config.serial));
        state.set_session_token(SessionToken::new(TOKEN));
        let log = vec![format!("scenario {name} serial={} token={TOKEN} start={} tz={tz}", config.serial, config.start_unix_millis)];
        Self {
            emu: Emulator::new(config),
            state,
            link: Link::new(),
            connected: false,
            bolus_done: true,
            bolus_delivered: 0,
            bolus_stopped: false,
            tz,
            effects: Vec::new(),
            refused_notifications: 0,
            refused_shapes: 0,
            notifications: 0,
            records: Vec::new(),
            last_answer: Vec::new(),
            verified_syncs: 0,
            verified_notifications: 0,
            verified_records: 0,
            log,
            logged_ms: None,
        }
    }

    // ---- time and the transcript ----

    pub fn now_ms(&self) -> u64 {
        self.emu.patch().now_millis()
    }

    fn unix_at(&self, at_ms: u64) -> UnixMillis {
        UnixMillis::new(self.emu.patch().config().start_unix_millis + at_ms as i64)
    }

    /// What the clock of the Kotlin test gives at `at_ms`: the minute of the day with the
    /// offset of the phone.
    fn context_at(&self, at_ms: u64) -> BasalContext {
        let minute = (self.unix_at(at_ms).get() / 60_000 + i64::from(self.tz)).rem_euclid(1440) as u16;
        BasalContext { minute_of_day: Minutes::new(minute), duration_minutes: 0 }
    }

    fn log_time(&mut self, at_ms: u64) {
        if self.logged_ms != Some(at_ms) {
            self.log.push(format!("t {at_ms}"));
            self.logged_ms = Some(at_ms);
        }
    }

    fn call(&mut self, text: &str) -> usize {
        self.log_time(self.now_ms());
        self.log.push(format!("call {text}"));
        self.log.len() - 1
    }

    fn result(&mut self, line: usize, result: &str) {
        self.log[line] = format!("{} > {result}", self.log[line]);
    }

    // ---- the meaning of what the patch sends ----

    fn known_patch(&self) -> Option<NonZeroU16> {
        self.emu.patch().patch_id().and_then(NonZeroU16::new)
    }

    /// Compares every field that a status holds with what the emulated patch holds now.
    fn verify_fields(&self, fields: &StatusFields, what: &str) {
        let patch = self.emu.patch();
        if let Some(bolus) = fields.normal_bolus() {
            let truth = patch.bolus().map_or(patch.last_bolus(), |running| (false, running.delivered_steps));
            assert_eq!((bolus.completed(), bolus.delivered_steps()), truth, "{what}: the bolus field (done, steps given)");
            assert_eq!(bolus.bolus_type(), 0, "{what}: the bolus type bits");
        }
        if let Some(basal) = fields.basal() {
            let truth = patch.basal().unwrap_or_else(|| panic!("{what}: a basal field, and the patch runs no basal"));
            assert_eq!(basal.basal_type().index(), truth.basal_type, "{what}: the basal type");
            assert_eq!(basal.sequence(), truth.sequence, "{what}: the basal sequence number");
            assert_eq!(basal.patch_id(), truth.patch_id, "{what}: the patch id of the basal");
            assert_eq!(basal.start_seconds(), truth.start_seconds, "{what}: the basal start");
            assert_eq!(basal.rate_steps(), truth.rate_steps, "{what}: the basal rate");
            assert_eq!(basal.delivered_steps(), truth.delivered_steps, "{what}: the steps given by the basal");
        }
        if let Some(progress) = fields.prime_progress() {
            assert_eq!(progress, patch.prime_progress(), "{what}: the prime progress");
        }
        if let Some(steps) = fields.reservoir_steps() {
            assert_eq!(steps, patch.reservoir_steps(), "{what}: the reservoir");
        }
        if let Some(seconds) = fields.patch_start_seconds() {
            assert_eq!(seconds, patch.patch_start_seconds(), "{what}: the patch start");
        }
        if let Some(battery) = fields.battery() {
            assert_eq!((battery.voltage_a_raw(), battery.voltage_b_raw()), patch.battery_raw(), "{what}: the battery");
        }
        if let Some(storage) = fields.storage() {
            assert_eq!(storage.sequence(), patch.sequence(), "{what}: the newest sequence number");
            assert_eq!(Some(storage.patch_id()), patch.patch_id(), "{what}: the patch id of the storage field");
        }
        if let Some(alarm) = fields.alarm() {
            assert_eq!(alarm.flags(), patch.alarm_flags(), "{what}: the alarm flags");
        }
        if let Some(age) = fields.patch_age() {
            assert_eq!(age, patch.patch_age(), "{what}: the patch age");
        }
        if let Some(auto) = fields.unused_auto_status() {
            assert_eq!(auto, 4096, "{what}: the auto status field");
        }
        if let Some(cgm) = fields.unused_cgm_raw() {
            assert_eq!(cgm, 0, "{what}: the CGM field");
        }
        if let Some(seconds) = fields.suspend_seconds() {
            assert_eq!(Some(seconds), patch.suspend_seconds(), "{what}: the suspend time");
        }
    }

    /// The two notifications with a basal field of ONE byte: the one of a fault (mask 0x1328,
    /// 19 bytes) and the one of a suspend by the patch (mask 0x4329, 20 bytes). The transcript
    /// has a `refused` line after each. The value is true for the suspend.
    fn one_byte_basal_shape(bytes: &[u8]) -> Option<bool> {
        match bytes {
            [_, 0x28, 0x13, ..] if bytes.len() == 19 => Some(false),
            [_, 0x29, 0x43, ..] if bytes.len() == 20 => Some(true),
            _ => None,
        }
    }

    /// One notification, when it is the last word of the patch at this moment.
    fn verify_notification(&mut self, bytes: &[u8]) {
        let notification = parse_notification(bytes, self.known_patch()).expect("a notification of the emulator has a state byte that is in the list");
        let patch = self.emu.patch();
        assert_eq!(notification.pump_state(), patch.pump_state(), "a notification: the state byte");
        if let Some(suspend) = Self::one_byte_basal_shape(bytes) {
            // The bytes of this message are looked at here.
            assert!(notification.status().is_err(), "a notification with a basal field of one byte");
            let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
            let at = if suspend { 7 } else { 3 };
            if suspend {
                let seconds = u32::from_le_bytes([bytes[3], bytes[4], bytes[5], bytes[6]]);
                assert_eq!(Some(seconds), patch.suspend_seconds(), "a suspend notification: the suspend time");
            }
            assert_eq!(bytes[at], 0, "the basal field of one byte");
            assert!(patch.basal().is_none(), "one byte for the basal, and a basal runs");
            assert_eq!(u16_at(at + 1), patch.reservoir_steps(), "the reservoir");
            assert_eq!((u16_at(at + 3), Some(u16_at(at + 5))), (patch.sequence(), patch.patch_id()), "the storage field");
            assert_eq!((u16_at(at + 7), u16_at(at + 9)), (patch.alarm_flags(), 0), "the alarm field");
            if suspend {
                assert_eq!(u16_at(at + 11), 4096, "the auto status field");
            } else {
                assert_eq!(&bytes[at + 11..], [0; 5], "the CGM field");
            }
            self.verified_notifications += 1;
            return;
        }
        let fields = notification.status().expect("the status of this notification is not refused").expect("a notification of the emulator has fields");
        self.verify_fields(&fields, "a notification");
        self.verified_notifications += 1;
    }

    /// The answer of synchronize: the fields that the state of the patch asks for, and the value
    /// of each.
    fn verify_sync(&mut self, expected: &Expected<medtrum_core::SynchronizeAnswer>, message: Message<'_>) {
        let Ok(answer) = expected.decode(message, self.known_patch()) else {
            return;
        };
        let patch = self.emu.patch();
        let state = patch.pump_state();
        assert_eq!(answer.pump_state(), state, "synchronize: the state byte");
        let fields = answer.status().expect("the status of the answer of synchronize is not refused");
        self.verify_fields(&fields, "synchronize");
        let bytes = message.as_bytes();
        let mask = u16::from_le_bytes([bytes[7], bytes[8]]);
        let wanted = if patch.patch_id().is_none() {
            // Reservoir and battery, and the prime progress while the patch primes.
            if patch.is_priming() {
                0x00b0
            } else {
                0x00a0
            }
        } else if matches!(state, PumpState::Active | PumpState::ActiveAlt) {
            // Bolus, extended bolus, basal, reservoir, start, battery, storage, age, magneto
            // place; and the alarm field when a flag is set.
            0x0dee | if patch.alarm_flags() != 0 { 0x0200 } else { 0 }
        } else {
            // No bolus and no basal: reservoir, start, battery, storage, alarm, age, magneto
            // place; and the suspend time while the patch is suspended.
            0x0fe0 | u16::from(patch.suspend_seconds().is_some())
        };
        assert_eq!(mask, wanted, "synchronize: the field mask in the state {state:?}");
        assert_eq!(fields.suspend_seconds(), patch.suspend_seconds(), "synchronize: the suspend time");
        if mask & 0x0800 != 0 {
            assert_eq!(fields.magneto_place(), Some(0), "synchronize: the magneto place field");
        }
        if mask & 0x0004 != 0 {
            // The extended bolus field: the driver core takes it out, as Kotlin does, so its
            // bytes are looked at here. It follows the bolus field.
            assert_eq!(&bytes[12..15], [0x80, 0, 0], "synchronize: the extended bolus field tells done and nothing given");
            assert!(fields.basal().is_some(), "synchronize: an active patch runs a basal");
        }
        self.verified_syncs += 1;
    }

    /// One record that was read, against the record that the emulated patch holds.
    pub fn verify_record(&mut self, answer: &RecordAnswer, raw: &[u8]) {
        let patch = self.emu.patch();
        let truth = patch.records()[usize::from(answer.sequence()) - 1];
        assert_eq!(answer.header(), 170, "a record: the header byte");
        assert_eq!(usize::from(raw[7]), raw.len() - 7, "a record: the length byte");
        assert_eq!(raw[9], 0xff, "a record: byte 9");
        assert_eq!(answer.serial(), patch.config().serial, "a record: the serial number");
        assert_eq!(Some(answer.patch_id()), patch.patch_id(), "a record: the patch id");
        // The joined answer is 18 bytes up to the record, the record, and one checksum byte.
        let data_len = raw.len() - 19;
        assert_eq!(Some(data_len), patch.config().firmware.record_len(answer.record_type()), "a record: the length of its data for this firmware");
        match (answer.record(), truth) {
            (Record::Bolus(read), PatchRecord::Bolus { start_seconds, amount_steps, delivered_steps }) => {
                assert_eq!(answer.record_type(), 1);
                assert_eq!(read.start_seconds(), start_seconds, "a bolus record: the start");
                assert_eq!(read.normal_amount_steps(), amount_steps, "a bolus record: the steps asked");
                assert_eq!(read.normal_delivered_steps(), delivered_steps, "a bolus record: the steps given");
                assert_eq!(read.bolus_type(), BolusType::Normal, "a bolus record: the type");
                assert!(!read.wizard());
                assert_eq!((read.extended_amount_steps(), read.extended_duration_minutes(), read.extended_delivered_steps()), (0, 0, 0));
            }
            (Record::Basal(read), PatchRecord::Basal { basal_type, rate_steps, start_seconds, end_seconds, end_reason, delivered_steps }) => {
                assert_eq!(answer.record_type(), 2);
                assert_eq!(read.basal_type().index(), basal_type, "a basal record: the type");
                assert_eq!(read.rate_steps(), rate_steps, "a basal record: the rate");
                assert_eq!(read.start_seconds(), start_seconds, "a basal record: the start");
                assert_eq!(read.end_seconds(), end_seconds, "a basal record: the end");
                assert_eq!(read.end_reason_raw(), end_reason, "a basal record: the end reason");
                assert_eq!(read.delivered_steps(), delivered_steps, "a basal record: the steps given");
                assert_eq!(read.percent(), if basal_type == 6 { rate_steps } else { 0 }, "a basal record: the percent field");
                assert_eq!(read.sequence(), answer.sequence());
            }
            (Record::Tdd(read), PatchRecord::Tdd { seconds, total_units, basal_units }) => {
                assert_eq!(answer.record_type(), 9);
                assert_eq!(read.pump_seconds(), seconds, "a daily total: the time");
                assert_eq!((read.tdd().to_bits(), read.basal_tdd().to_bits()), (total_units.to_bits(), basal_units.to_bits()), "a daily total: the two amounts");
            }
            // A record of another kind: the transcript has a `passed` line for it.
            (Record::NotRead, PatchRecord::Other { kind }) => {
                assert_eq!(answer.record_type(), kind, "a record of another kind: its type byte");
                assert_eq!(&raw[18..raw.len() - 1], vec![0; data_len], "a record of another kind: its bytes");
            }
            (read, truth) => panic!("the record that was read is {read:?}, the patch holds {truth:?}"),
        }
        self.verified_records += 1;
    }

    /// The line of the transcript for one record, from what the emulated patch holds. The
    /// Kotlin test compares it with the record that the Kotlin reader hands on. For a record of
    /// another kind, it is a `passed` line.
    fn record_line(&self, sequence: u16) -> String {
        let patch = self.emu.patch();
        let millis = pump_seconds_to_unix_millis;
        match patch.records()[usize::from(sequence) - 1] {
            PatchRecord::Bolus { start_seconds, amount_steps, delivered_steps } => {
                format!("record bolus start={} asked={amount_steps} given={delivered_steps}", millis(start_seconds))
            }
            PatchRecord::Basal { basal_type, rate_steps, start_seconds, end_seconds, end_reason, delivered_steps } => format!(
                "record basal seq={sequence} type={basal_type} rate={rate_steps} start={} end={} reason={end_reason} given={delivered_steps} percent={}",
                millis(start_seconds),
                millis(end_seconds),
                if basal_type == 6 { rate_steps } else { 0 },
            ),
            PatchRecord::Tdd { seconds, total_units, basal_units } => {
                format!("record tdd time={} total={:08x} basal={:08x}", millis(seconds), total_units.to_bits(), basal_units.to_bits())
            }
            PatchRecord::Other { kind } => format!("passed seq={sequence} kind={kind}"),
        }
    }

    // ---- what comes from the patch ----

    fn take_notification(&mut self, bytes: &[u8], at_ms: u64, last_word: bool) {
        self.notifications += 1;
        let one_byte_basal = Self::one_byte_basal_shape(bytes).is_some();
        // The patch makes a notification with a basal field of one byte after everything else
        // it did at that moment, so its bytes are compared also when another one follows.
        if (last_word || one_byte_basal) && at_ms == self.now_ms() {
            self.verify_notification(bytes);
        }
        match self.state.apply_notification(bytes, self.unix_at(at_ms), self.context_at(at_ms)) {
            Ok(effects) => {
                assert!(!one_byte_basal, "the reader took a notification with a basal field of one byte");
                self.take_effects(effects.iter());
            }
            // The transcript gets a `refused` line, and the Kotlin test checks the same for
            // the Kotlin reader.
            Err(ApplyError::Status(_)) if one_byte_basal => {
                self.log.push("refused".into());
                self.refused_shapes += 1;
            }
            Err(_) => self.refused_notifications += 1,
        }
    }

    fn take_effects(&mut self, effects: impl Iterator<Item = Effect>) {
        for effect in effects {
            if effect == Effect::BolusUpdate {
                self.bolus_done = self.state.bolus_progress().done;
                self.bolus_delivered = self.state.bolus_progress().delivered.get();
            }
            self.effects.push(effect);
        }
    }

    /// True when no other notification follows `event` at the same moment in `rest`: then it
    /// tells what the patch holds after everything it did at that moment.
    fn is_last_word(event: &Event, rest: &VecDeque<Event>) -> bool {
        !rest.iter().any(|later| later.at_millis == event.at_millis && matches!(later.out, Out::Notification(_)))
    }

    /// Handles what the emulator sent outside a command.
    fn take_events(&mut self, events: Vec<Event>) {
        let mut queue: VecDeque<Event> = events.into();
        while let Some(event) = queue.pop_front() {
            self.log_time(event.at_millis);
            let last_word = Self::is_last_word(&event, &queue);
            match event.out {
                Out::Notification(bytes) => {
                    self.log.push(format!("n {}", hex(&bytes)));
                    self.take_notification(&bytes, event.at_millis, last_word);
                }
                // An answer with no command waiting. The Kotlin session logs it and drops it.
                Out::Indication(packet) => self.log.push(format!("i {}", hex(&packet))),
                Out::LinkDown => {
                    self.log.push("x".into());
                    self.connected = false;
                }
            }
        }
    }

    /// Lets the time go on.
    pub fn wait(&mut self, millis: u64) {
        let events = self.emu.advance(millis);
        self.take_events(events);
    }

    /// Something that the test did to the patch (a suspend, a fault, an alarm).
    pub fn happened(&mut self, events: Option<Vec<Event>>) {
        self.take_events(events.expect("the emulator can do this now"));
    }

    fn drop_link(&mut self) {
        self.emu.disconnect();
        self.connected = false;
    }

    /// Sends one command and reads its answer with `read`, which also stores it.
    pub fn exchange<A, T>(
        &mut self,
        request: Request<A>,
        patience_ms: u64,
        read: impl Fn(&mut Driver, &Expected<A>, Message<'_>) -> Result<T, AnswerError>,
    ) -> Got<T> {
        if !self.emu.link_up() {
            return Got::NotSent;
        }
        let mut sent = self.link.send(request);
        let mut queue: VecDeque<Event> = VecDeque::new();
        while let Some(packet) = sent.packets.next_packet() {
            self.log_time(self.now_ms());
            self.log.push(format!("w {}", hex(packet.as_bytes())));
            queue.extend(self.emu.write(packet.as_bytes()));
        }
        let deadline = self.now_ms() + patience_ms;
        let mut data: Option<ReadData> = None;
        let mut result: Option<Got<T>> = None;
        loop {
            while let Some(event) = queue.pop_front() {
                self.log_time(event.at_millis);
                let last_word = Self::is_last_word(&event, &queue);
                match event.out {
                    Out::Notification(bytes) => {
                        self.log.push(format!("n {}", hex(&bytes)));
                        self.take_notification(&bytes, event.at_millis, last_word);
                    }
                    Out::LinkDown => {
                        self.log.push("x".into());
                        self.connected = false;
                        result.get_or_insert(Got::LinkDown);
                    }
                    Out::Indication(packet) => {
                        self.log.push(format!("i {}", hex(&packet)));
                        if result.is_some() {
                            continue;
                        }
                        // As the Kotlin transports: the first packet starts a message, each
                        // next one is added, and the message is handed on when all is there.
                        match data.as_mut() {
                            None => data = ReadData::new(&packet).ok(),
                            Some(joined) => {
                                let _ = joined.add_data(&packet);
                            }
                        }
                        let Some(joined) = data.as_ref().filter(|joined| joined.all_data_received()) else {
                            continue;
                        };
                        match joined.message() {
                            Err(_) => result = Some(Got::BadAnswer),
                            Ok(message) => {
                                self.last_answer = message.as_bytes().to_vec();
                                match read(self, &sent.expected, message) {
                                    Ok(value) => result = Some(Got::Answer(value)),
                                    Err(AnswerError::Waiting) => {}
                                    Err(error) => result = Some(Got::Refused(error)),
                                }
                            }
                        }
                        data = None;
                    }
                }
            }
            if let Some(result) = result {
                if matches!(result, Got::BadAnswer) {
                    self.drop_link();
                }
                return result;
            }
            let now = self.now_ms();
            if now >= deadline {
                self.drop_link();
                return Got::NoAnswer;
            }
            // In steps of 10 ms: every time of the emulator is a multiple of 10 ms, so the
            // driver sees an answer at the moment it comes.
            queue.extend(self.emu.advance((deadline - now).min(10)));
        }
    }

    fn ack<A>(&mut self, request: Request<A>, patience_ms: u64, read: impl Fn(&Expected<A>, Message<'_>) -> Result<(), AnswerError>) -> bool {
        self.exchange(request, patience_ms, |_, expected, message| read(expected, message)).is_answer()
    }

    /// Sends any bytes as one command, framed with good checksums, and gives the response code
    /// of the answer. For commands that the driver core does not build. `None` when no whole
    /// answer came at once. Not a part of the transcript scenarios.
    pub fn raw_command(&mut self, op_code: u8, parameters: &[u8]) -> Option<u16> {
        let packets = cut_answer(op_code, 0xee, parameters).expect("a short test command");
        let mut data: Option<ReadData> = None;
        let mut events = Vec::new();
        for packet in packets {
            events.extend(self.emu.write(&packet));
        }
        // The answer may come a moment later: up to 5 seconds are given to it.
        for _ in 0..=500 {
            let mut other = Vec::new();
            for event in events.drain(..) {
                match event.out {
                    Out::Indication(answer) => match data.as_mut() {
                        None => data = ReadData::new(&answer).ok(),
                        Some(joined) => {
                            let _ = joined.add_data(&answer);
                        }
                    },
                    _ => other.push(event),
                }
            }
            self.take_events(other);
            if data.as_ref().is_some_and(|joined| joined.all_data_received()) {
                break;
            }
            events = self.emu.advance(10);
        }
        let message = data.as_ref()?.message().ok()?;
        self.last_answer = message.as_bytes().to_vec();
        Some(u16::from_le_bytes([self.last_answer[4], self.last_answer[5]]))
    }

    // ---- the calls of the Kotlin session ----

    /// Kotlin: `MedtrumSession.connect`, with the handshake of `runAuthFlow`.
    pub fn connect(&mut self) -> bool {
        let line = self.call("connect");
        let ok = self.handshake();
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    fn handshake(&mut self) -> bool {
        if self.connected {
            return true;
        }
        if !self.emu.connect() {
            return false;
        }
        // What the patch tells at once on a new link comes before the first command.
        self.wait(0);
        self.link = Link::new();
        let ok = self.auth_flow();
        if !ok {
            self.drop_link();
        }
        self.connected = ok;
        ok
    }

    fn auth_flow(&mut self) -> bool {
        let patience = CONNECT_PATIENCE_MS;
        let authorize = self.state.authorize();
        if !self.exchange(authorize, patience, |driver, expected, message| expected.decode(message).map(|answer| driver.state.apply_authorize(&answer))).is_answer() {
            return false;
        }
        let device = self.exchange(get_device_type(), patience, |driver, expected, message| {
            let answer = expected.decode(message)?;
            let config = driver.emu.patch().config();
            assert_eq!((answer.device_type(), answer.serial()), (config.device_type, config.serial), "get device type: the type and the serial number");
            Ok(())
        });
        if !device.is_answer() {
            return false;
        }
        if !self.exchange(get_time(), patience, |driver, expected, message| expected.decode(message).map(|answer| driver.state.apply_time(&answer))).is_answer() {
            return false;
        }
        let now = self.unix_at(self.now_ms()).get();
        if (self.state.last_time_from_pump().get() - now).abs() > 10_000 {
            let seconds = pump_seconds_from_unix_millis(now).expect("a test time after 2014");
            if !self.ack(set_time(seconds), patience, |expected, message| expected.decode(message).map(|_| ())) {
                return false;
            }
            let now = self.unix_at(self.now_ms()).get();
            let seconds = pump_seconds_from_unix_millis(now).expect("a test time after 2014");
            let zone = set_time_zone(self.tz, seconds).expect("a real offset");
            if !self.exchange(zone, patience, |driver, expected, message| expected.decode(message).map(|ack| driver.state.apply_time_zone(ack))).is_answer() {
                return false;
            }
        }
        if !self.send_synchronize(patience) {
            return false;
        }
        self.ack(subscribe(), patience, |expected, message| expected.decode(message).map(|_| ()))
    }

    fn send_synchronize(&mut self, patience: u64) -> bool {
        self.exchange(synchronize(), patience, |driver, expected, message| {
            driver.verify_sync(expected, message);
            let now = driver.now_ms();
            match driver.state.apply_synchronize(expected, message, driver.unix_at(now), driver.context_at(now)) {
                Ok(effects) => {
                    driver.take_effects(effects.iter());
                    Ok(())
                }
                Err(ApplyError::Answer(error)) => Err(error),
                // Kotlin: a status that is refused gives false with `failed` false, which the
                // session takes as "wait".
                Err(_) => Err(AnswerError::Waiting),
            }
        })
        .is_answer()
    }

    /// Reads the status once more, outside a handshake. The Kotlin session has no such call, so
    /// this is not a part of the transcript scenarios.
    pub fn read_status(&mut self) -> bool {
        self.connected && self.send_synchronize(COMMAND_PATIENCE_MS)
    }

    /// Kotlin: `MedtrumSession.disconnect`.
    pub fn disconnect(&mut self) {
        self.call("disconnect");
        self.drop_link();
    }

    /// The driver gets another session token, as a phone that lost its pairing.
    pub fn set_token(&mut self, token: u32) {
        self.call(&format!("token {token}"));
        self.state.set_session_token(SessionToken::new(token));
    }

    /// Kotlin: `MedtrumSession.prime`.
    pub fn prime(&mut self) -> bool {
        let line = self.call("prime");
        let ok = self.connected && self.ack(prime(), COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ()));
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// The patch settings that a new Kotlin state holds (`MedtrumSettingsDefaults`).
    pub fn settings() -> PatchSettings {
        PatchSettings { expiration: true, alarm_setting: AlarmSetting::BeepOnly, hourly_max: Steps::new(500), daily_max: Steps::new(1600) }
    }

    /// Kotlin: `MedtrumSession.activate`.
    pub fn activate(&mut self, basal: &BasalProfile) -> bool {
        let line = self.call(&format!("activate {}", hex(basal.as_bytes())));
        let request = activate(&Self::settings(), Steps::new(0), basal).expect("a profile that fits");
        let ok = self.connected
            && self
                .exchange(request, COMMAND_PATIENCE_MS, |driver, expected, message| {
                    let answer = expected.decode(message)?;
                    let now = driver.now_ms();
                    let effects = driver.state.apply_activate(&answer, basal, driver.unix_at(now), driver.context_at(now)).expect("a whole profile");
                    driver.take_effects(effects.iter());
                    Ok(())
                })
                .is_answer();
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.setUserSettings`.
    pub fn user_settings(&mut self) -> bool {
        let line = self.call("user_settings");
        let request = set_patch(&Self::settings()).expect("limits above 0");
        let ok = self.connected && self.ack(request, COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ()));
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    fn send_cancel_temp_basal(&mut self) -> bool {
        self.connected
            && self
                .exchange(cancel_temp_basal(), COMMAND_PATIENCE_MS, |driver, expected, message| {
                    let answer = expected.decode(message)?;
                    let effects = driver.state.apply_temp_basal(&answer, driver.context_at(driver.now_ms())).expect("a whole profile");
                    driver.take_effects(effects.iter());
                    Ok(())
                })
                .is_answer()
    }

    /// Kotlin: `MedtrumSession.setTempBasal`: a temporary basal that runs is cancelled first.
    pub fn temp_basal(&mut self, rate_steps: u16, minutes: u16) -> bool {
        let line = self.call(&format!("temp_basal {rate_steps} {minutes}"));
        let mut ok = true;
        if self.state.temp_basal_in_progress() {
            ok = self.send_cancel_temp_basal();
        }
        if ok {
            let request = set_temp_basal(StepsPerHour::new(rate_steps), Minutes::new(minutes)).expect("a length above 0");
            ok = self.connected
                && self
                    .exchange(request, COMMAND_PATIENCE_MS, |driver, expected, message| {
                        let answer = expected.decode(message)?;
                        let effects = driver.state.apply_temp_basal(&answer, driver.context_at(driver.now_ms())).expect("a whole profile");
                        driver.take_effects(effects.iter());
                        Ok(())
                    })
                    .is_answer();
        }
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.cancelTempBasal`.
    pub fn cancel_temp_basal(&mut self) -> bool {
        let line = self.call("cancel_temp_basal");
        let ok = self.send_cancel_temp_basal();
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Sends set basal profile with no cancel before it. The Kotlin session never does that, so
    /// this is not a part of the transcript scenarios.
    pub fn send_basal_profile(&mut self, basal: &BasalProfile) -> bool {
        let request = set_basal_profile(basal).expect("a profile that fits");
        self.connected
            && self
                .exchange(request, COMMAND_PATIENCE_MS, |driver, expected, message| {
                    let answer = expected.decode(message)?;
                    let effects = driver.state.apply_basal_profile(&answer, basal, driver.context_at(driver.now_ms())).expect("a whole profile");
                    driver.take_effects(effects.iter());
                    Ok(())
                })
                .is_answer()
    }

    /// Kotlin: `MedtrumSession.updateBasalProfile`.
    pub fn basal_profile(&mut self, basal: &BasalProfile) -> bool {
        let line = self.call(&format!("profile {}", hex(basal.as_bytes())));
        let mut ok = true;
        if self.state.temp_basal_in_progress() {
            ok = self.send_cancel_temp_basal();
        }
        if ok {
            ok = self.send_basal_profile(basal);
        }
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.clearAlarm`.
    pub fn clear_alarm(&mut self, clear_type: u16) -> bool {
        let line = self.call(&format!("clear_alarm {clear_type}"));
        let ok = self.connected && self.ack(clear_alarm(clear_type), COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ()));
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.resumePump`.
    pub fn resume(&mut self) -> bool {
        let line = self.call("resume");
        let ok = self.connected && self.ack(resume_pump(), COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ()));
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    fn read_records(&mut self) -> bool {
        let synced = self.state.synced_sequence().get();
        let current = self.state.current_sequence().get();
        let mut result = true;
        let mut failures = 0;
        if synced < current {
            for sequence in synced + 1..=current {
                if !self.connected {
                    return false;
                }
                let request = self.state.get_record(RecordIndex::new(sequence));
                let got = self.exchange(request, RECORD_PATIENCE_MS, |driver, expected, message| {
                    let answer = expected.decode(message)?;
                    driver.verify_record(&answer, message.as_bytes());
                    let line = driver.record_line(answer.sequence());
                    driver.log.push(line);
                    let effects = driver.state.apply_record(&answer, true, driver.context_at(driver.now_ms())).expect("a whole profile");
                    driver.take_effects(effects.iter());
                    driver.records.push(answer);
                    Ok(())
                });
                result = got.is_answer();
                match got {
                    Got::Answer(()) => {}
                    // Kotlin: `packet.failed`: one broken record is passed over, a second one
                    // ends the loop.
                    Got::Refused(_) => {
                        failures += 1;
                        if failures >= 2 {
                            break;
                        }
                    }
                    _ => break,
                }
            }
        }
        result
    }

    /// Kotlin: `MedtrumSession.syncRecords`.
    pub fn sync_records(&mut self) -> bool {
        let line = self.call("sync_records");
        let ok = self.read_records();
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.deactivatePatch`.
    pub fn deactivate(&mut self) -> bool {
        let line = self.call("deactivate");
        let mut ok = true;
        if self.state.temp_basal_in_progress() {
            ok = self.send_cancel_temp_basal();
        }
        if ok {
            ok = self.read_records();
        }
        if ok {
            ok = self.connected
                && self
                    .exchange(stop_patch(), COMMAND_PATIENCE_MS, |driver, expected, message| {
                        let answer = expected.decode(message)?;
                        let effects = driver.state.apply_stop_patch(&answer);
                        driver.take_effects(effects.iter());
                        Ok(())
                    })
                    .is_answer();
        }
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    /// Kotlin: `MedtrumSession.setBolus` with `waitForBolusProgress`. The result is the name of
    /// the Kotlin `BolusResult`.
    ///
    /// `stop_after_ms`: the user presses stop that long after the command was answered (Kotlin:
    /// `stopBolus` from another coroutine).
    pub fn bolus(&mut self, steps: u16, stop_after_ms: Option<u64>) -> &'static str {
        let line = self.call(&format!("bolus {steps}"));
        let result = self.run_bolus(steps, stop_after_ms, None);
        self.result(line, result);
        result
    }

    /// A bolus during which the link is lost `lose_link_after_ms` after the answer of the
    /// command. The driver then follows the Kotlin rule: 20 seconds with no progress, and it
    /// connects again. The Kotlin replay cannot play a connect inside a bolus call, so this is
    /// not a part of the transcript scenarios.
    pub fn bolus_with_link_loss(&mut self, steps: u16, lose_link_after_ms: u64) -> &'static str {
        self.run_bolus(steps, None, Some(lose_link_after_ms))
    }

    fn run_bolus(&mut self, steps: u16, stop_after_ms: Option<u64>, lose_link_after_ms: Option<u64>) -> &'static str {
        // Kotlin sets these two before its checks.
        self.bolus_delivered = 0;
        self.bolus_stopped = false;
        if !self.connected {
            return "NOT_CONNECTED";
        }
        if !self.bolus_done {
            return "ALREADY_IN_PROGRESS";
        }
        self.bolus_done = false;
        let start = self.now_ms();
        // Kotlin: `bolusProgressLastTimeStamp = bolusStartTime`.
        let mut progress_at = self.unix_at(start).get();
        let request = set_bolus(Steps::new(steps)).expect("a bolus above 0");
        if !self.ack(request, COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ())) {
            self.bolus_done = true;
            return "SEND_FAILED";
        }
        let answered = self.now_ms();
        let mut check = progress_at;
        let mut retries = 0;
        let mut lost = false;
        let mut link_was_lost = false;
        while !self.bolus_stopped && !self.bolus_done && !lost {
            self.wait(100);
            if stop_after_ms.is_some_and(|after| self.now_ms() >= answered + after) && !self.bolus_stopped {
                self.stop_bolus();
            }
            if lose_link_after_ms.is_some_and(|after| self.now_ms() >= answered + after) && !link_was_lost {
                link_was_lost = true;
                self.drop_link();
            }
            progress_at = progress_at.max(self.state.bolus_progress().last_time.get());
            if progress_at > check {
                check = progress_at;
                retries = 0;
            }
            let now = self.unix_at(self.now_ms()).get();
            if now - check > 20_000 {
                if retries < 3 {
                    // Kotlin: `connect("retrying connection")`, which does nothing on a link
                    // that is up.
                    self.handshake();
                    check = self.unix_at(self.now_ms()).get();
                    retries += 1;
                } else {
                    lost = true;
                    self.drop_link();
                }
            }
        }
        if lost {
            return "TIMEOUT";
        }
        let expected_end = start + u64::from(steps) * 3_000 + 1_000;
        while self.now_ms() < expected_end && !self.bolus_done && !self.bolus_stopped {
            self.wait(1_000);
        }
        self.wait(2_000);
        if self.bolus_stopped {
            "STOPPED"
        } else if self.bolus_done {
            "DELIVERED"
        } else {
            "TIMEOUT"
        }
    }

    /// Kotlin: `MedtrumSession.stopBolus`.
    pub fn stop_bolus(&mut self) -> bool {
        let line = self.call("stop_bolus");
        let ok = self.connected && self.ack(cancel_bolus(), COMMAND_PATIENCE_MS, |expected, message| expected.decode(message).map(|_| ()));
        self.bolus_stopped = true;
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    // ---- the check against the truth of the emulator ----

    /// For each name: what the emulated patch holds, and what the state of the driver holds.
    fn values(&self, names: &[&str]) -> Vec<(i64, i64)> {
        let patch = self.emu.patch();
        let basal = patch.basal();
        let last_bolus_record = patch.records().iter().rev().find_map(|record| match record {
            PatchRecord::Bolus { delivered_steps, .. } => Some(i64::from(*delivered_steps)),
            _ => None,
        });
        let version = |[a, b, c]: [u8; 3]| i64::from(a) << 16 | i64::from(b) << 8 | i64::from(c);
        let stopped = patch.pump_state() == PumpState::Stopped;
        let mut pairs = Vec::new();
        for &name in names {
            let (truth, held): (i64, i64) = match name {
                "pump" => (patch.pump_state().byte().into(), self.state.pump_state().byte().into()),
                "patch" => (patch.patch_id().unwrap_or(0).into(), self.state.patch_id().get().into()),
                "seq" => (patch.sequence().into(), self.state.current_sequence().get().into()),
                "synced" => (patch.sequence().into(), self.state.synced_sequence().get().into()),
                "reservoir" => (patch.reservoir_steps().into(), self.state.reservoir().get().into()),
                "basal_type" => (basal.map_or(0, |basal| basal.basal_type).into(), self.state.last_basal().basal_type.index().into()),
                "basal_rate" => (basal.map_or(0, |basal| basal.rate_steps).into(), self.state.last_basal().rate.get().into()),
                "basal_seq" => (basal.map_or(0, |basal| basal.sequence).into(), self.state.last_basal().sequence.get().into()),
                "basal_start" => (basal.map_or(0, |basal| pump_seconds_to_unix_millis(basal.start_seconds)), self.state.last_basal().start_time.get()),
                "tbr" => (patch.temp_basal_runs().into(), self.state.temp_basal_in_progress().into()),
                "bolus_done" => (patch.bolus().is_none().into(), self.bolus_done.into()),
                "delivered" => (patch.bolus().map_or(patch.last_bolus().1, |bolus| bolus.delivered_steps).into(), self.bolus_delivered.into()),
                "last_bolus" => (last_bolus_record.unwrap_or(-1), self.state.last_bolus().units.map_or(-1, |units| (units / 0.05).round() as i64)),
                "tz" => (patch.tz_offset_minutes().into(), self.state.time_zone_offset_minutes().into()),
                "battery_a" => (patch.battery_raw().0.into(), self.state.battery_a_raw().into()),
                "battery_b" => (patch.battery_raw().1.into(), self.state.battery_b_raw().into()),
                "patch_start" => (pump_seconds_to_unix_millis(patch.patch_start_seconds()), self.state.patch_start_time().get()),
                "age" => (patch.patch_age().into(), self.state.patch_age().into()),
                "suspend" => (
                    pump_seconds_to_unix_millis(patch.suspend_seconds().expect("'suspend' is compared while the patch is suspended")),
                    self.state.suspend_time().get(),
                ),
                "prime" => (patch.prime_progress().into(), self.state.prime_progress().into()),
                "alarms" => ((patch.alarm_flags() & 0x0f).into(), self.state.active_alarms().bits().into()),
                "stop_seq" => {
                    assert!(stopped, "'stop_seq' is compared after a stop");
                    (patch.sequence().into(), self.state.last_stop_sequence().get().into())
                }
                "stop_patch" => {
                    assert!(stopped, "'stop_patch' is compared after a stop");
                    (patch.patch_id().unwrap_or(0).into(), self.state.last_stop_patch_id().into())
                }
                "device" => (patch.config().device_type.into(), self.state.device_type().into()),
                "sw" => (version(patch.config().sw_version), self.state.sw_version().map_or(-1, version)),
                other => panic!("no value named '{other}'"),
            };
            pairs.push((truth, held));
        }
        pairs
    }

    /// Compares the named values of the state of the driver with what the emulated patch holds,
    /// and writes the line that the Kotlin test compares its own state with.
    pub fn check(&mut self, names: &[&str]) {
        let mut parts = Vec::new();
        for (&name, (truth, held)) in names.iter().zip(self.values(names)) {
            assert_eq!(held, truth, "'{name}': the state of the driver holds {held}, the emulated patch holds {truth}\n{}", self.log.join("\n"));
            parts.push(format!("{name}={truth}"));
        }
        self.log.push(format!("state {}", parts.join(",")));
    }

    /// A `differs` line: for each name, the state of the driver holds the given value and the
    /// emulated patch holds another one. The line of the transcript is
    /// `differs name=<patch>/<driver>`, and the Kotlin test checks that the Kotlin state holds the
    /// driver value too.
    pub fn differs(&mut self, expected: &[(&str, i64)]) {
        let names: Vec<&str> = expected.iter().map(|&(name, _)| name).collect();
        let mut parts = Vec::new();
        for (&(name, wanted), (truth, held)) in expected.iter().zip(self.values(&names)) {
            assert_eq!(held, wanted, "'{name}': the state of the driver holds {held}, the test expects {wanted}\n{}", self.log.join("\n"));
            assert_ne!(held, truth, "'{name}': no difference, both hold {held}: use `check` for it");
            parts.push(format!("{name}={truth}/{held}"));
        }
        self.log.push(format!("differs {}", parts.join(",")));
    }

    /// The bolus records that the driver read, as `(asked, given)` steps.
    pub fn bolus_records(&self) -> Vec<(u16, u16)> {
        self.records
            .iter()
            .filter_map(|answer| match answer.record() {
                Record::Bolus(bolus) => Some((bolus.normal_amount_steps(), bolus.normal_delivered_steps())),
                _ => None,
            })
            .collect()
    }
}
