// Medtrum patch emulator for tests - MTRDIAB
//! A small driver for the tests of the emulator, built from the driver core: one `Link`, one
//! `State`, the command functions and `ReadData`.
//!
//! It is test code and not the session of slice P7. It does what the Kotlin `MedtrumSession`
//! does, command by command, so that the same scenario can be played by the real Kotlin session
//! (see `tests/transcript.rs`): the handshake, the cancel before a temporary basal, the wait of
//! a bolus, the record loop.
//!
//! While it runs it writes down every packet and every time step. That text is the transcript
//! file of slice P6.

// Each test file uses a part of this module.
#![allow(dead_code)]

pub mod scenarios;

use medtrum_core::{
    activate, cancel_bolus, cancel_temp_basal, clear_alarm, get_device_type, get_time, prime, pump_seconds_from_unix_millis, resume_pump,
    set_basal_profile, set_bolus, set_patch, set_temp_basal, set_time, set_time_zone, stop_patch, subscribe, synchronize, AlarmSetting,
    AnswerError, ApplyError, BasalContext, BasalEntry, BasalProfile, Effect, Expected, Link, Message, Minutes, PatchSettings, ReadData, Record,
    RecordAnswer, RecordIndex, Request, SessionToken, State, Steps, StepsPerHour, UnixMillis,
};
use medtrum_emu::{Config, Emulator, Event, Out};
use std::collections::VecDeque;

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
    /// Kotlin `bolusDone`, with the write of `MedtrumSession.setBolus` at the start of a bolus.
    /// The pump state of the driver core has no writer for that start (an open point of slice
    /// P5), so the test driver keeps the value.
    pub bolus_done: bool,
    bolus_stopped: bool,
    /// The offset from UTC of the phone, in minutes.
    pub tz: i32,
    pub effects: Vec<Effect>,
    /// Notifications that the state refused.
    pub refused_notifications: usize,
    pub notifications: usize,
    pub records: Vec<RecordAnswer>,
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
            bolus_stopped: false,
            tz,
            effects: Vec::new(),
            refused_notifications: 0,
            notifications: 0,
            records: Vec::new(),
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

    fn done(&mut self, text: &str, ok: bool) -> bool {
        let line = self.call(text);
        self.result(line, if ok { "true" } else { "false" });
        ok
    }

    // ---- what comes from the patch ----

    fn take_notification(&mut self, bytes: &[u8], at_ms: u64) {
        self.notifications += 1;
        match self.state.apply_notification(bytes, self.unix_at(at_ms), self.context_at(at_ms)) {
            Ok(effects) => self.take_effects(effects.iter()),
            Err(_) => self.refused_notifications += 1,
        }
    }

    fn take_effects(&mut self, effects: impl Iterator<Item = Effect>) {
        for effect in effects {
            if effect == Effect::BolusUpdate {
                self.bolus_done = self.state.bolus_progress().done;
            }
            self.effects.push(effect);
        }
    }

    /// Handles what the emulator sent outside a command.
    fn take_events(&mut self, events: Vec<Event>) {
        for event in events {
            self.log_time(event.at_millis);
            match event.out {
                Out::Notification(bytes) => {
                    self.log.push(format!("n {}", hex(&bytes)));
                    self.take_notification(&bytes, event.at_millis);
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
                match event.out {
                    Out::Notification(bytes) => {
                        self.log.push(format!("n {}", hex(&bytes)));
                        self.take_notification(&bytes, event.at_millis);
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
                            Ok(message) => match read(self, &sent.expected, message) {
                                Ok(value) => result = Some(Got::Answer(value)),
                                Err(AnswerError::Waiting) => {}
                                Err(error) => result = Some(Got::Refused(error)),
                            },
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
            queue.extend(self.emu.advance((deadline - now).min(100)));
        }
    }

    fn ack<A>(&mut self, request: Request<A>, patience_ms: u64, read: impl Fn(&Expected<A>, Message<'_>) -> Result<(), AnswerError>) -> bool {
        self.exchange(request, patience_ms, |_, expected, message| read(expected, message)).is_answer()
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
        if !self.exchange(get_device_type(), patience, |_, expected, message| expected.decode(message).map(|_| ())).is_answer() {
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
        let synchronized = self.exchange(synchronize(), patience, |driver, expected, message| {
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
        });
        if !synchronized.is_answer() {
            return false;
        }
        self.ack(subscribe(), patience, |expected, message| expected.decode(message).map(|_| ()))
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

    /// Kotlin: `MedtrumSession.updateBasalProfile`.
    pub fn basal_profile(&mut self, basal: &BasalProfile) -> bool {
        let line = self.call(&format!("profile {}", hex(basal.as_bytes())));
        let mut ok = true;
        if self.state.temp_basal_in_progress() {
            ok = self.send_cancel_temp_basal();
        }
        if ok {
            let request = set_basal_profile(basal).expect("a profile that fits");
            ok = self.connected
                && self
                    .exchange(request, COMMAND_PATIENCE_MS, |driver, expected, message| {
                        let answer = expected.decode(message)?;
                        let effects = driver.state.apply_basal_profile(&answer, basal, driver.context_at(driver.now_ms())).expect("a whole profile");
                        driver.take_effects(effects.iter());
                        Ok(())
                    })
                    .is_answer();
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
        let result = self.run_bolus(steps, stop_after_ms);
        self.result(line, result);
        result
    }

    fn run_bolus(&mut self, steps: u16, stop_after_ms: Option<u64>) -> &'static str {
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
        while !self.bolus_stopped && !self.bolus_done && !lost {
            self.wait(100);
            if stop_after_ms.is_some_and(|after| self.now_ms() >= answered + after) && !self.bolus_stopped {
                self.stop_bolus();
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

    /// Compares the named values of the state of the driver with what the emulated patch holds,
    /// and writes the line that the Kotlin test compares its own state with.
    pub fn check(&mut self, names: &[&str]) {
        let patch = self.emu.patch();
        let basal = patch.basal();
        let last_bolus_record = patch.records().iter().rev().find_map(|record| match record {
            medtrum_emu::Record::Bolus { delivered_steps, .. } => Some(i64::from(*delivered_steps)),
            _ => None,
        });
        let mut parts = Vec::new();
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
                "basal_start" => (
                    basal.map_or(0, |basal| medtrum_core::pump_seconds_to_unix_millis(basal.start_seconds)),
                    self.state.last_basal().start_time.get(),
                ),
                "tbr" => (patch.temp_basal_runs().into(), self.state.temp_basal_in_progress().into()),
                "bolus_done" => (patch.bolus().is_none().into(), self.bolus_done.into()),
                "delivered" => (
                    patch.bolus().map_or(patch.last_bolus().1, |bolus| bolus.delivered_steps).into(),
                    self.state.bolus_progress().delivered.get().into(),
                ),
                "last_bolus" => (
                    last_bolus_record.unwrap_or(-1),
                    self.state.last_bolus().units.map_or(-1, |units| (units / 0.05).round() as i64),
                ),
                "tz" => (patch.tz_offset_minutes().into(), self.state.time_zone_offset_minutes().into()),
                "battery_b" => (patch.battery_raw().1.into(), self.state.battery_b_raw().into()),
                "patch_start" => (
                    medtrum_core::pump_seconds_to_unix_millis(patch.patch_start_seconds()),
                    self.state.patch_start_time().get(),
                ),
                other => panic!("no value named '{other}'"),
            };
            assert_eq!(held, truth, "'{name}': the state of the driver holds {held}, the emulated patch holds {truth}\n{}", self.log.join("\n"));
            parts.push(format!("{name}={truth}"));
        }
        self.log.push(format!("state {}", parts.join(",")));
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
