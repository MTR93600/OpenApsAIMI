// Medtrum patch emulator for tests - MTRDIAB
//! A Medtrum patch emulator, for tests only.
//!
//! **This is not a patch.** It is a state machine that answers the packets of a driver. Its
//! rules come from the Kotlin driver of this repo and its test vectors, and from shapes seen in
//! private field logs of real patches; where nothing shows a rule, it guesses, and each guess is
//! marked. Where the field logs show a shape, the emulator sends it, also when the readers of
//! the driver do not take it. A test that passes against this emulator shows that a driver and
//! this emulator agree. It does not show what a real patch does. Never dose from a result of
//! this crate, and never link it into the watch firmware.
//!
//! It is pure and it has no clock: a test gives it the packets that a driver writes
//! ([`Emulator::write`]) and lets the time go on ([`Emulator::advance`]), and it gives back the
//! packets and notifications that a patch would send, each with the moment it was sent. The same
//! calls always give the same bytes.
//!
//! Every rule in the code has a mark: `SEEN` (a byte vector or a test of the Kotlin driver shows
//! a patch doing it), `DRIVER` (the Kotlin driver relies on it), `FIELD` (seen in private field
//! logs of real patches, with a count) or `GUESS` (nothing shows it). README.md lists them all.
//!
//! From `medtrum-core` come the checksum (`crc8`, `crc8_update`), the key of authorize
//! (`key_gen`), the lists `OpCode` and `PumpState`, the response code "wait" and the start of the
//! pump clock. The frame and the field layouts are written here a second time, in the opposite
//! direction: the core cuts a command and reads an answer, this crate joins a command and writes
//! an answer. See README.md, "The trap of a shared codec", for what that proves and what it does
//! not.

#![forbid(unsafe_code)]

mod faults;
mod frame;
mod patch;
mod wire;

pub use faults::{Faults, Fired};
pub use frame::{cut_answer, BadPacket, CommandJoiner, JoinStep, Joined};
pub use patch::{
    BolusEnd, Config, Patch, RunningBolus, Settings, StartState, Timing, EMU_ERROR_BAD_PARAMETER, EMU_ERROR_HISTORY_FULL,
    EMU_ERROR_NOT_AUTHORIZED, EMU_ERROR_UNKNOWN_COMMAND, ERROR_WRONG_STATE,
};
pub use wire::{BasalNow, Firmware, Profile, Record, StatusFields};

use medtrum_core::{OpCode, PumpState, RESPONSE_WAITING};
use patch::{LinkState, Notes};

/// One thing that the patch sends, or that happens to the link.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Out {
    /// One packet of an answer, on the characteristic that the driver writes to.
    Indication(Vec<u8>),
    /// One notification. It has no frame and no checksum.
    Notification(Vec<u8>),
    /// The link dropped. A driver must connect again.
    LinkDown,
}

/// One [`Out`] with the moment it happened, in milliseconds since the emulator started.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Event {
    pub at_millis: u64,
    pub out: Out,
}

#[derive(Debug)]
struct Pending {
    due_ms: u64,
    out: Out,
}

/// The emulated patch with its radio link and its failure switches.
#[derive(Debug)]
pub struct Emulator {
    patch: Patch,
    link: Option<LinkState>,
    joiner: CommandJoiner,
    faults: Faults,
    pending: Vec<Pending>,
    out_of_range: bool,
    bad_packets: u32,
    notifications_lost: u32,
    writes_without_link: u32,
}

impl Emulator {
    /// A patch as `config` tells, with no link.
    pub fn new(config: Config) -> Self {
        Self {
            patch: Patch::new(config),
            link: None,
            joiner: CommandJoiner::new(),
            faults: Faults::default(),
            pending: Vec::new(),
            out_of_range: false,
            bad_packets: 0,
            notifications_lost: 0,
            writes_without_link: 0,
        }
    }

    /// What the patch holds: the truth that a test compares the state of a driver with.
    pub fn patch(&self) -> &Patch {
        &self.patch
    }

    /// The failure switches.
    pub fn faults(&mut self) -> &mut Faults {
        &mut self.faults
    }

    /// What the failure switches did so far.
    pub fn faults_fired(&self) -> Fired {
        self.faults.fired()
    }

    /// While true, [`Emulator::connect`] gives false. Going out of range ends a link that is
    /// up; the return value is true when it did.
    ///
    /// The emulator makes no [`Out::LinkDown`] for this: it is a call of the test, and the test
    /// knows it made it. What a session under test sees is silence: its packets get no answer
    /// ([`Emulator::writes_without_link`] counts them) and no notification comes. When a radio
    /// would tell the session that the link is gone is a choice of the test.
    pub fn set_out_of_range(&mut self, out_of_range: bool) -> bool {
        self.out_of_range = out_of_range;
        let dropped = out_of_range && self.link.is_some();
        if out_of_range {
            self.disconnect();
        }
        dropped
    }

    /// A driver connects. A new link is not authorized, and what was joined or waiting on the
    /// old link is gone. False when the patch is out of range, or when a test asked for a
    /// connect that fails. With the timing of the field logs the patch tells its status at
    /// once on the new link: it comes out of the next [`Emulator::advance`], also `advance(0)`.
    ///
    /// FIELD F22: a connect to a patch in range always worked [58/58]. It took 2 to 14 seconds;
    /// the emulator has no time for it.
    /// GUESS G49: a connect works every time, also in the states that the field logs do not
    /// hold. A test can make the next ones fail ([`Faults::fail_next_connects`]).
    pub fn connect(&mut self) -> bool {
        self.disconnect();
        if self.out_of_range {
            return false;
        }
        if self.faults.fail_connects > 0 {
            self.faults.fail_connects -= 1;
            self.faults.fired.connects_failed += 1;
            return false;
        }
        self.link = Some(LinkState::default());
        let now = self.patch.now_millis();
        let mut notes = Notes::new();
        self.patch.link_started(&mut notes);
        for note in notes {
            self.pending.push(Pending { due_ms: now, out: Out::Notification(note) });
        }
        true
    }

    /// The link ends. An answer that was not sent yet is lost.
    pub fn disconnect(&mut self) {
        self.link = None;
        self.patch.link_ended();
        self.joiner.reset();
        self.pending.clear();
    }

    /// True while a link is up.
    pub fn link_up(&self) -> bool {
        self.link.is_some()
    }

    /// Write packets that were not a good part of a command, counted.
    pub fn bad_packets(&self) -> u32 {
        self.bad_packets
    }

    /// Notifications that the patch made while no link could carry them, counted.
    pub fn notifications_lost(&self) -> u32 {
        self.notifications_lost
    }

    /// Packets that a driver wrote while no link was up, counted. They reach nothing.
    pub fn writes_without_link(&self) -> u32 {
        self.writes_without_link
    }

    /// A driver writes one packet. With [`Timing::Quiet`] the answer comes back at once, unless
    /// a failure switch holds it. With [`Timing::Field`] it comes a moment later, out of
    /// [`Emulator::advance`].
    pub fn write(&mut self, packet: &[u8]) -> Vec<Event> {
        let now = self.patch.now_millis();
        let Some(mut link) = self.link else {
            self.writes_without_link = self.writes_without_link.saturating_add(1);
            return Vec::new();
        };
        if self.faults.drop_writes > 0 {
            self.faults.drop_writes -= 1;
            self.faults.fired.writes_dropped += 1;
            return Vec::new();
        }
        let joined = match self.joiner.push(packet) {
            JoinStep::More => return Vec::new(),
            JoinStep::Bad(_) => {
                // GUESS G33: the patch drops a packet that is not a good part of a command (a
                // wrong checksum, a wrong packet index) and answers nothing.
                self.bad_packets += 1;
                return Vec::new();
            }
            JoinStep::Done(joined) => joined,
        };
        let mut notes = Notes::new();
        let reply = self.patch.handle(joined.op_code, &joined.parameters, &mut link, &mut notes);
        self.link = Some(link);

        // FIELD F01: an answer carries the op code and the sequence number of its command
        // [566/566].
        // FIELD F02: a driver counts its commands from 0 on each link, one up per command [68
        // links, 500 commands]; a count past 255 is not in the field logs. The emulator sends
        // back the number that came and does not check it.
        let sequence = if self.patch.config().echo_sequence { joined.sequence } else { 0 };
        let mut payload = reply.code.to_le_bytes().to_vec();
        payload.extend_from_slice(&reply.fields);
        let mut packets = cut_answer(joined.op_code, sequence, &payload).unwrap_or_default();

        // FIELD F09: the answer of set bolus comes 20 to 100 ms after the write [10]. 62 of 142
        // answers of get record took more than a second, before the first packet and between
        // two packets, and a notification came between two packets of one answer in 22 cases.
        // Answers never came out of order or twice.
        // GUESS G45: which record answers are slow, and how long an answer of another command
        // takes. Here every answer comes 50 ms after its command; the answer for a record with
        // an even number comes after 1200 ms with 300 ms between its packets. A notification
        // falls between two packets when its time comes there.
        let mut outs: Vec<(u64, Out)> = Vec::new();
        let field = self.patch.config().timing == Timing::Field;
        let slow = joined.op_code == OpCode::GetRecord.code() && joined.parameters.first().is_some_and(|low| low % 2 == 0);
        let (delay, gap) = match (field, slow) {
            (false, _) => (0, 0),
            (true, false) => (50, 0),
            (true, true) => (1_200, 300),
        };
        let mut send_at = now.saturating_add(delay);
        let mut link_drops = false;

        let bolus_started = joined.op_code == OpCode::SetBolus.code() && reply.code == 0;
        if bolus_started && self.faults.lose_bolus_acks > 0 {
            self.faults.lose_bolus_acks -= 1;
            self.faults.fired.bolus_acks_lost += 1;
            packets.clear();
        } else if let Some(position) = self.faults.drop_answer_of.iter().position(|&op_code| op_code == joined.op_code) {
            self.faults.drop_answer_of.remove(position);
            self.faults.fired.answers_dropped += 1;
            packets.clear();
        } else if self.faults.drop_answers > 0 {
            self.faults.drop_answers -= 1;
            self.faults.fired.answers_dropped += 1;
            packets.clear();
        }
        if !packets.is_empty() {
            if let Some(millis) = self.faults.wait_before_answer_millis.take() {
                // DRIVER D20: the Kotlin driver keeps waiting after an answer with the response
                // code 16384 and reads the next answer of the same command as the real one.
                // GUESS G35: when a patch sends "wait". Here a test asks for it.
                let wait = cut_answer(joined.op_code, sequence, &RESPONSE_WAITING.to_le_bytes()).unwrap_or_default();
                outs.extend(wait.into_iter().map(|packet| (send_at, Out::Indication(packet))));
                self.faults.fired.waits_sent += 1;
                send_at = send_at.saturating_add(millis);
            }
            if let Some(millis) = self.faults.late_answer_millis.take() {
                self.faults.fired.answers_late += 1;
                send_at = send_at.saturating_add(millis);
            }
            if self.faults.corrupt_answers > 0 {
                self.faults.corrupt_answers -= 1;
                self.faults.fired.answers_corrupted += 1;
                // The checksum is the last byte of a packet of a long answer, and the byte
                // before the last one of an answer of one packet.
                let single = packets.len() == 1;
                if let Some(first) = packets.first_mut() {
                    let at = if single { first.len().saturating_sub(2) } else { first.len().saturating_sub(1) };
                    if let Some(byte) = first.get_mut(at) {
                        *byte ^= 0x01;
                    }
                }
            }
            if let Some(after) = self.faults.drop_link_after_packets.filter(|&after| packets.len() > after) {
                self.faults.drop_link_after_packets = None;
                self.faults.fired.links_dropped += 1;
                packets.truncate(after);
                link_drops = true;
            }
        }
        let inside = packets.len() >= 2 && self.faults.notifications_in_answers > 0;
        for (number, packet) in packets.into_iter().enumerate() {
            if number > 0 {
                send_at = send_at.saturating_add(gap);
            }
            outs.push((send_at, Out::Indication(packet)));
            if inside && number == 0 {
                self.faults.notifications_in_answers -= 1;
                self.faults.fired.notifications_in_answers += 1;
                outs.push((send_at, Out::Notification(self.patch.status_note())));
            }
        }
        if link_drops {
            outs.push((send_at, Out::LinkDown));
        } else {
            // An answer goes out before anything the patch sends after it.
            for note in notes {
                self.push_notification(send_at, note, &mut outs);
            }
        }

        let mut events = Vec::new();
        for (at, out) in outs {
            if at <= now {
                events.push(Event { at_millis: now, out });
            } else {
                self.pending.push(Pending { due_ms: at, out });
            }
        }
        if link_drops && send_at <= now {
            self.disconnect();
        }
        events
    }

    /// The time goes on by `millis`. Gives what the patch sends in that time, in order.
    pub fn advance(&mut self, millis: u64) -> Vec<Event> {
        let target = self.patch.now_millis().saturating_add(millis);
        let mut events = Vec::new();
        loop {
            let next_pending = self.pending.iter().map(|pending| pending.due_ms).min().filter(|&due| due <= target);
            let stop = next_pending.unwrap_or(target);
            let mut timed = Vec::new();
            self.patch.advance_to(stop, &mut timed);
            for (at, note) in timed {
                let mut outs = Vec::new();
                self.push_notification(at, note, &mut outs);
                events.extend(outs.into_iter().map(|(at_millis, out)| Event { at_millis, out }));
            }
            if next_pending.is_none() {
                break;
            }
            let mut link_drops = false;
            let (due, later): (Vec<Pending>, Vec<Pending>) = std::mem::take(&mut self.pending).into_iter().partition(|pending| pending.due_ms <= stop);
            self.pending = later;
            for pending in due {
                link_drops |= pending.out == Out::LinkDown;
                events.push(Event { at_millis: pending.due_ms, out: pending.out });
            }
            if link_drops {
                self.disconnect();
            }
        }
        events
    }

    /// One notification goes out when a link is up, with or without a subscription (F10).
    ///
    /// GUESS G38: a notification that no link can carry is lost: the patch does not keep it for
    /// the next link. A driver learns what it missed from the answer of synchronize and from
    /// the records.
    fn push_notification(&mut self, at: u64, note: Vec<u8>, outs: &mut Vec<(u64, Out)>) {
        if self.link.is_none() {
            self.notifications_lost += 1;
            return;
        }
        if self.faults.repeat_notifications > 0 {
            self.faults.repeat_notifications -= 1;
            self.faults.fired.notifications_repeated += 1;
            outs.push((at, Out::Notification(note.clone())));
        }
        outs.push((at, Out::Notification(note)));
    }

    fn hook(&mut self, change: impl FnOnce(&mut Patch, &mut Notes) -> bool) -> Option<Vec<Event>> {
        let now = self.patch.now_millis();
        let mut notes = Notes::new();
        if !change(&mut self.patch, &mut notes) {
            return None;
        }
        let mut outs = Vec::new();
        for note in notes {
            self.push_notification(now, note, &mut outs);
        }
        Some(outs.into_iter().map(|(at_millis, out)| Event { at_millis, out }).collect())
    }

    /// The patch suspends by itself now: `HourlyMaxSuspended`, `DailyMaxSuspended` or
    /// `Suspended`. `None`, and nothing changes, for another state or a patch that is not
    /// active. The emulator does not count the insulin against the two limits; a test asks for
    /// the suspend.
    pub fn suspend_by_patch(&mut self, state: PumpState) -> Option<Vec<Event>> {
        self.hook(|patch, notes| patch.suspend_by_patch(state, notes))
    }

    /// The patch stops with a fault now (`Occlusion` to `NoCalibration`). `None`, and nothing
    /// changes, for another state or a patch that is not activated.
    pub fn fault(&mut self, state: PumpState) -> Option<Vec<Event>> {
        self.hook(|patch, notes| patch.fault(state, notes))
    }

    /// The patch tells these alarm flags from now on (bit 1 low battery, bit 2 low reservoir,
    /// bit 3 expires soon, as the Kotlin driver reads them).
    pub fn set_alarm_flags(&mut self, flags: u16) -> Vec<Event> {
        self.hook(|patch, notes| {
            patch.set_alarm_flags(flags, notes);
            true
        })
        .unwrap_or_default()
    }

    /// Sets the two battery numbers of the status (12 bits each). Nothing is sent.
    pub fn set_battery(&mut self, a_raw: u16, b_raw: u16) {
        self.patch.set_battery(a_raw, b_raw);
    }

    /// The patch writes its daily total record now. `None` before the patch is activated.
    pub fn close_day(&mut self) -> Option<Vec<Event>> {
        self.hook(|patch, notes| patch.close_day(notes))
    }

    /// The patch writes a record of the kind 3, 10 or 12 now and tells the new sequence number.
    /// `None` for another kind, and before the patch is activated.
    pub fn write_other_record(&mut self, kind: u8) -> Option<Vec<Event>> {
        self.hook(|patch, notes| patch.write_other_record(kind, notes))
    }
}
