<!-- Medtrum patch emulator for tests - MTRDIAB -->
# medtrum-emu

A Medtrum patch emulator in Rust, for tests. Slice P6 of the port of the Kotlin driver in
`pump/medtrum` (`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, step M4).

**This is not a patch, and it was not made from a patch.** It is a state machine that answers
the packets of a driver the way the Kotlin driver of this repo expects a patch to answer. Where
the repo holds no evidence, it guesses, and every guess is listed below. Nobody has compared it
with a real patch. Do not take a result of this crate as a fact about a patch, do not dose from
it, and do not link it into the watch firmware.

It uses `std`. It has no `unsafe` and no dependency but `medtrum-core`. No other crate may depend
on it, and the build for the watch targets does not name it.

## What it is for

It is the test partner of the driver core now, of the session of slice P7 next, and of the watch
firmware (in QEMU) later. A test gives it what a driver writes and lets the time go on; it gives
back what a patch would send. It has no clock, no thread and no random number: the same calls
always give the same bytes.

```rust
let mut emulator = Emulator::new(Config::default());   // a filled patch, synthetic values
emulator.connect();                                    // a new link
let events = emulator.write(packet);                   // one write packet of a driver
let events = emulator.advance(3_000);                  // 3 seconds pass
for event in events {
    match event.out {                                  // event.at_millis: when it was sent
        Out::Indication(packet) => { /* one packet of an answer */ }
        Out::Notification(bytes) => { /* one notification */ }
        Out::LinkDown => { /* the link dropped */ }
    }
}
let truth = emulator.patch();                          // what the patch "really" holds
```

- `Emulator::patch()` gives the truth of the emulated patch: its state, the reservoir, the basal
  that runs, the bolus that runs, every record. A test compares the state of its driver with it.
- `Emulator::faults()` gives the failure switches (see below).
- `suspend_by_patch`, `fault`, `set_alarm_flags`, `set_battery`, `close_day` make the patch do
  what no command asks for. A hook that the emulator cannot do gives `None`, so a missing hook
  never looks like a passed test.
- A patch starts as `NoPatch`, `Idle`, `Filled` or `Primed` (`StartState`). A patch that runs is
  not a start state: a test gets one by activating a patch.

The modules: `frame.rs` (the packets), `wire.rs` (the bytes of a status, an answer, a record),
`patch.rs` (the patch: its state, the commands, the time), `faults.rs` (the failure switches),
`lib.rs` (the link and the glue).

## The trap of a shared codec

An emulator that writes its answers with the code that the driver reads them with proves nothing
about that code: a wrong field offset would be wrong on both sides and every test would pass.

How this crate handles it:

- **The driver core has one direction only.** `medtrum-core` builds commands and reads answers.
  It has no code that reads a command or writes an answer. So the emulator cannot share those
  codecs, and it does not: `wire.rs` writes every status, answer and record by hand, and
  `patch.rs` reads every command by hand, both from the Kotlin packet classes. A wrong offset on
  one side shows as a failing scenario.
- **What comes from `medtrum-core`:** the checksum (`crc8`, `crc8_update`), the key of authorize
  (`key_gen`), the lists `OpCode` and `PumpState` (the numbers of the op codes and of the
  states), the response code "wait" (`RESPONSE_WAITING`) and the start of the pump clock
  (`PUMP_EPOCH_MILLIS`). The vector files of slices P1 and P2 prove these against Kotlin.
- **One behaviour rule exists on both sides:** which states are "suspended by the patch"
  (`PumpState::is_suspended_by_pump` in the core). The emulator writes it a second time
  (`suspended_by_patch` in `patch.rs`), and a unit test compares the two for every state.
- **The frame is written twice.** The core cuts a command and joins an answer; `frame.rs` joins
  a command and cuts an answer. A unit test compares the cutter here with the cutter of the
  core, which the vector file of P1 proves, packet by packet.
- **The two sides still have one author and one reading of the Kotlin code.** A mistake in that
  reading would be on both sides. That is why the proof is the Kotlin replay (below): the real
  Kotlin packet classes read every answer of the emulator.

## What it proves, and what it does not

The Kotlin replay shows, for the 21 scenarios of the transcript file:

- the Rust driver core and the Kotlin session write the same packets (253 packets);
- each of the 114 calls gives the same result on both sides;
- both sides read the same 16 history records, field by field;
- at 57 points, the named values of both driver states are the values that the emulated patch
  holds: 250 values in all. 90 of them are one check of 5 values (pump state, patch id, newest
  sequence number, basal type, basal rate) after the activation that 18 scenarios start with.

The values that a state line can name: pump state, patch id, newest and synced sequence number,
reservoir, the type, rate, sequence number and start of the basal, "a temporary basal runs", the
bolus progress (done, steps given), the amount of the last bolus record, the time zone offset,
the two battery numbers, the patch start, the patch age, the suspend time, the prime progress,
the low four alarm flags, the sequence number and patch id of the answer of stop patch, the
device type and the software version.

The Kotlin replay does not compare: values that the Kotlin session state does not hold (what a
basal gave so far, the settings of the patch, the answer of get device type), the alarm
parameter, the time that get time told, and the state between two points. It compares nothing
for the 19 tests that only the Rust side plays (see "How it is tested").

On the Rust side, more is compared, each time, against what the emulated patch holds: every
field of every answer of synchronize, every field of every record that is read, and every field
of a notification that is the last one of its moment. These bytes are read with the readers of
the driver core.

It does not prove:

- that a real patch answers as the emulator does. The `GUESS` rules are not known, the `DRIVER`
  rules are what the Kotlin driver relies on, and even a `SEEN` rule is one vector of a test;
- **that a temporary basal ends by itself on a patch.** The emulator ends it (rule G06). That is
  a model. The plan asks to check this on a real patch, and that check is still open;
- anything about doses. There is no dose ceiling here (that is slice P8), and the emulator does
  not count insulin against the hourly and daily limits of the patch;
- anything about timing on a radio. Time here is a number that a test moves;
- the lengths of the waits of a session. The Rust test driver copies them by hand from the
  Kotlin session (30, 60 and 120 seconds for an answer, 20 seconds without bolus progress, the
  length of a bolus). The Kotlin replay hands the lines of the file over at their moment while
  a call waits, so the order of things is kept; a different length in the session would not
  fail the replay as long as each call still gives the result of the file.

The codecs are proven by the vector files of slices P1 to P5, not here.

## The marks

Every rule in the code has a mark with a number:

- `SEEN`: a byte vector or a test of the Kotlin driver shows a patch doing it. The vectors of
  the Kotlin tests hold values chosen by hand (the serial number and the times are round
  values), so a `SEEN` rule is a layout or a shape, not a capture;
- `DRIVER`: the Kotlin driver relies on it: its code sends this, waits for this or reads this;
- `GUESS`: plausible, with nothing in the repo that shows it.

The test `tests/marks.rs` checks that every mark of the code is in the tables below and that the
counts are right.

Marks in the code: SEEN 18, DRIVER 20, GUESS 51.

### SEEN

| Mark | Rule | Where it is seen |
|---|---|---|
| S01 | An answer of one packet: `size, op code, sequence, 0, payload, checksum, 0`. | `ReadDataPacketTest`, `StopPatchPacketTest`, `SetTimeZonePacketTest` |
| S02 | A longer answer: packets with the index 1, 2, ... and one byte after the fields. | `ReadDataPacketTest`, `GetRecordPacketTest`, `ActivatePacketTest`, `SynchronizePacketTest` |
| S03 | The head of a record answer: `170, length, type, 255, serial, patch id, sequence`. | `GetRecordPacketTest` |
| S04 | The layout of a bolus record. | `GetRecordPacketTest` |
| S05 | The layout of a basal record, and its percent field. | `GetRecordPacketTest` |
| S06 | The layout of a daily total record. | `GetRecordPacketTest` |
| S07 | A basal record can end with the reason "more than the maximum per hour". | `GetRecordPacketTest` |
| S08 | The notification while a bolus runs: bolus, reservoir, CGM field. | `NotificationPacketTest` |
| S09 | The notification at the end of a bolus: bolus (done), reservoir, storage, CGM field. | `NotificationPacketTest` |
| S10 | The notification that tells the basal: basal, reservoir, auto status. | `NotificationPacketTest` |
| S11 | A notification with the storage field and the CGM field alone. | `NotificationPacketTest` |
| S12 | The field mask of a notification with the state 67 ("more than the maximum per hour"). Seen for this one state only. | `NotificationPacketTest` |
| S13 | The fields of the answer of synchronize of an active patch. | `SynchronizePacketTest` |
| S14 | The answer of set time zone has no fields. | `SetTimeZonePacketTest` |
| S15 | The answer of stop patch: a sequence number and the patch id. | `StopPatchPacketTest` |
| S16 | The answer of authorize: 2, device type, version, two more bytes. | `ReadDataPacketTest` |
| S17 | The answer of activate: patch id, time, a standard basal with sequence number 1. | `ActivatePacketTest` |
| S18 | The answer of the three basal commands: the basal that runs now. | `SetTempBasalPacketTest`, `CancelTempBasalPacketTest`, `SetBasalProfilePacketTest` |

### DRIVER

| Mark | Rule |
|---|---|
| D01 | The frame of a command (`WriteCommandPackets`). |
| D02 | A bolus runs at about 1 U per minute. |
| D03 | The reservoir goes down with what is given. |
| D04 | After priming the patch tells `Primed`. |
| D05 | A bolus that ended has a record with the amount asked and the amount given. |
| D06 | After activate the patch tells `Active`, with the patch start time and the storage field together. |
| D07 | The answer of get device type. |
| D08 | Get time, set time and set time zone read and set the clock of the patch. |
| D09 | The answer of synchronize is a state byte and a status. |
| D10 | Prime is sent to a filled patch, and the driver takes the state `Priming` as "go on waiting". |
| D11 | Cancel bolus stops the bolus that runs. |
| D12 | After cancel temp basal the basal is not a temporary one. |
| D13 | Resume pump makes a patch that suspended by itself active again. |
| D14 | Stop patch is sent in every state from `Priming` on that is not a fault state; its answer is a sequence number and a patch id. It is not sent in a fault state or in a state up to `Filled`. |
| D15 | After stop patch the patch tells `Stopped`. |
| D16 | The key of authorize comes from the serial number, and an activated patch answers one session token only. |
| D17 | Activate is sent to a primed patch. |
| D18 | After activate the driver waits for `Active` and goes on waiting in `Primed`; `Ejecting` is not a state it waits in. |
| D19 | The answer of set bolus comes when the bolus starts. |
| D20 | After an answer "wait" (16384) the next answer of the same command is the real one. |

### GUESS

Every one of these is unknown. A capture on a real patch should replace them, one by one.

| Mark | Guess |
|---|---|
| G01 | The one byte after the fields of a long answer is a checksum of the whole answer. |
| G02 | The record of a basal that still runs can be read; it tells the moment of the read as its end, with end reason 0. |
| G03 | The numbers of the error codes (1 to 5 here). A real patch has its own. |
| G04 | Priming takes 10 s and its progress goes from 0 to 150 in even steps. |
| G05 | A bolus progress notification comes every 2 steps (0.1 U). |
| G06 | **A temporary basal ends by itself when its time is over, the profile basal starts again, and a notification tells it.** |
| G07 | At a rate change of the profile the basal ends and a new one starts, with a notification. |
| G08 | With an empty reservoir the patch stops and tells `ReservoirEmpty`. |
| G09 | After a suspend by the patch, a basal of the suspend type with rate 0 runs, and a running bolus ends. |
| G10 | What the patch does at a fault. |
| G11 | An alarm is told in a notification with the alarm field alone. |
| G12 | When the patch writes a daily total record (here: when a test asks). |
| G13 | The prime progress comes in a notification with the setup field alone. |
| G14 | A change of state before activation is told with the reservoir and the battery. |
| G15 | The status of the answer of synchronize of a patch that is not activated. |
| G16 | The patch age is in seconds, and the suspend field and the alarm field are in the answer of synchronize when they apply. |
| G17 | A command on a link that is not authorized gets an error answer. |
| G18 | Notifications come only on a link that subscribed. |
| G19 | Prime in a state that is not `Filled` gets an error answer. |
| G20 | A cancelled bolus ends with a record and a "bolus done" notification; a cancel with no bolus is taken. |
| G21 | Cancel temp basal with no temporary basal changes nothing. |
| G22 | A new basal profile ends a temporary basal too. |
| G23 | Resume in a state that is not a suspend gets an error answer; after a resume a new standard basal starts. |
| G24 | Clear alarm is taken with any number and clears the alarm flags. |
| G25 | The sequence number of the answer of stop patch is the one of a new "stop" basal, and the basal before it ends with the reason "discard". |
| G26 | Get record with another patch id or an index with no record gets an error answer. |
| G27 | An op code that is not known gets an error answer. |
| G28 | A wrong key, a wrong token or a wrong role byte in authorize gets an error answer. |
| G29 | Activate in a state that is not `Primed` gets an error answer. |
| G30 | The patch takes the session token at the moment it is activated. |
| G31 | When a bolus is refused: not active, a bolus runs, amount 0, more than the reservoir holds. |
| G32 | When a temporary basal is refused (not active, a length of 0), and that a new one takes the place of a running one. |
| G33 | A packet with a wrong checksum or a wrong index is dropped without an answer. |
| G34 | An answer carries the sequence number of its command (see below). |
| G35 | When a patch sends "wait" (here: when a test asks). |
| G36 | How the history is numbered: a basal when it starts, a bolus when it ends. |
| G37 | The patch picks the profile rate by its clock and the offset of set time zone. |
| G38 | A notification that no link can carry is lost. |
| G39 | After the answer of prime the patch tells `Priming` at once. |
| G40 | The field mask of state 67 (S12) is used for the other two suspends too, and, without the suspend time, for a fault and an empty reservoir. |
| G41 | A patch that primes or is primed, and is not activated, takes stop patch: it is stopped for good, and the answer tells sequence number 0 and patch id 0. |
| G42 | Stop patch gets an error answer in a fault state, in a state up to `Filled`, and on a stopped patch. |
| G43 | What the patch runs goes on when the link is down: a bolus to its end, a basal, the end of a temporary basal. |
| G44 | Cancel bolus works at once and between two steps: nothing more is given after it. |
| G45 | The patch answers at once and in order, and sends nothing between two packets of an answer. |
| G46 | The history holds only bolus, basal and daily total records. |
| G47 | A basal command makes the patch send its answer and no notification. |
| G48 | The sequence number never wraps: the emulator stops at 65535 records. |
| G49 | A connect to a patch in range works at once and every time. |
| G50 | A packet with the index 0 or 1 starts a new command and drops a command that was half joined. |
| G51 | Set patch is taken only by a patch that was activated and is not stopped. |

## Kind assumptions

The emulator is kinder than a radio and a real device are likely to be. These are guesses too
(they have marks above), and a session that only passes against a kind partner is not proven:

- what the patch runs goes on with the link down, exactly as with a link (G43);
- a cancel of a bolus works in the same instant and never in the middle of a step (G44);
- every answer comes at once and whole, answers come in the order of the commands, and no
  notification falls between two packets of an answer (G45);
- the history holds three kinds of record only (G46); a real history may hold alarm records,
  time records and records of the automatic mode, which the Kotlin reader passes over;
- a basal command sends no notification (G47), so the answer is the only word about the new
  basal;
- the sequence number never wraps (G48). At 65535 records the emulator stops for good, where a
  test can see it (`Patch::history_full`, error code 5): it gives nothing more and does nothing
  more by itself;
- a connect works at once (G49), and a notification that no link carried is gone (G38).

Switches that make it less kind: `late_next_answer`, `wait_before_next_answer`,
`notification_in_next_answer` (a notification after the first packet of an answer),
`fail_next_connects`, and the other failure switches below.

## The sequence byte of an answer

The driver core does not check byte 2 of an answer, because what a patch sends there was not
known. The Kotlin tests hold answers with these op codes and sequence bytes:

| Kotlin test | Op code | Sequence byte |
|---|---|---|
| `ReadDataPacketTest.givenCorrectBytesOneChunkExpectPacketNotFailed` | 5 (authorize) | 0 |
| `SynchronizePacketTest.handleResponseContainingSyncDataThenDataSaved` | 3 (synchronize) | 3 |
| `SetTimeZonePacketTest` (the answer vector) | 12 (set time zone) | 4 |
| `ReadDataPacketTest.givenCorrectBytesExpectPacketNotFailed` | 99 (get record) | 10 |
| `GetRecordPacketTest` (12 full answers, in the order of the file) | 99 (get record) | 9, 10, 10, 5, 5, 7, 7, 7, 8, 8, 8, 8 |
| `GetRecordPacketTest` (one answer cut short) | 99 (get record) | 9 |
| `StopPatchPacketTest` | 31 (stop patch) | 10 |
| `SetTempBasalPacketTest` | 24 (set temp basal) | 12 |
| `SetBasalProfilePacketTest` | 21 (set basal profile) | 16 |
| `CancelTempBasalPacketTest` | 25 (cancel temp basal) | 16 |
| `ActivatePacketTest` | 18 (activate) | 19 |

The tests that build an answer in code write 0.

This fits a patch that sends back the sequence number of the command:

- authorize is the first command of a link and has the number 0;
- synchronize is the fourth command of a handshake that does not set the time (authorize, get
  device type, get time, synchronize): number 3;
- set time zone is the fifth command of a handshake that sets the time (authorize, get device
  type, get time, set time, set time zone): number 4;
- no answer of a command that comes after the handshake has a number under 5, which is the
  first number after the shortest handshake.

It is not a proof: no vector holds a command together with its answer, and the vectors hold
values chosen by hand. So the emulator sends the number back (rule G34), `Config::echo_sequence`
can switch that off, and a test shows that the driver core reads both forms. A check of that
byte in a driver must wait for a capture of a real patch.

## The failure switches

All are off in a new emulator. Each fires once (or as often as it was set) and counts when it
fires (`Emulator::faults_fired()`), so a test can check that its fault did happen.

| Switch | What happens |
|---|---|
| `drop_next_writes(n)` | The next `n` write packets never reach the patch. |
| `drop_next_answer()`, `drop_answer_of(op code)` | The patch takes the command, and the answer is never sent, whatever it is: "done" or an error. |
| `lose_bolus_ack()` | The next set bolus that STARTS a bolus gets no answer. A set bolus that the patch refuses is answered and leaves the switch set. `bolus_acks_lost` counts only a bolus that runs. |
| `drop_link_in_answer_after(k)` | The link drops after `k` packets of the next longer answer. |
| `late_next_answer(ms)` | The next answer goes out late. |
| `repeat_next_notification()` | The next notification is sent twice. |
| `corrupt_next_answer()` | The next answer has a wrong checksum. |
| `wait_before_next_answer(ms)` | An answer "wait" (16384) comes first, the real answer after `ms`. |
| `notification_in_next_answer()` | A notification comes after the first packet of the next longer answer. |
| `fail_next_connects(n)` | The next `n` connects fail. |

Also:

- `disconnect()`: the test ends the link.
- `set_out_of_range(true)`: a connect fails from now on, and a link that is up ends (the call
  returns true then). The emulator makes no `Out::LinkDown` for this: it is a call of the test.
  What a session under test sees is silence: its packets get no answer
  (`Emulator::writes_without_link()` counts them) and no notification comes. When a radio would
  tell the session that the link is gone is a choice of the test.
- A command of more than one packet whose last packet is lost stays half joined until the next
  first packet (index 0 or 1) comes; that packet starts a new command (G50).

## What is not in

- The limits of the patch. It does not count the insulin of an hour or a day and never suspends
  by itself for them; a test asks for the suspend (`suspend_by_patch`).
- A notification that comes "regularly". The emulator tells what changes, when it changes.
- The battery going down, the expiry of a patch after 3 days, the low reservoir alarm by itself.
- An extended bolus, the automatic mode, a CGM, alarm records and time records.
- The three commands that the Kotlin driver never sends (op codes 30, 34, 36).
- Bluetooth: scanning, pairing, the size of a packet on the air, how long a write takes.
- A way to save the emulator and start it again.
- What comes after 65535 records.

## How it is tested

- `tests/scenarios.rs` (32 tests): the driver core (`Link`, `State`, the command functions,
  `ReadData`) talks to the emulator through whole scenarios. 13 tests play the 21 scenarios of
  the transcript file and add checks of meaning. 19 tests are played by the Rust side only: a
  link lost in the middle of a bolus, a lost answer, a patch out of range, a connect that fails
  once, every refusal, a stop while the patch tells `Ejecting`, a new profile over a temporary
  basal, the three kinds of suspend, a fault in a bolus, an empty reservoir, the profile through
  a day, an alarm, the two forms of the sequence byte, a full history. A test name that tells
  what "the emulator" does names a rule that is a guess.
- `tests/common/mod.rs` is the small driver of these tests. It does what the Kotlin
  `MedtrumSession` does, command by command. It is test code, not the session of slice P7. It
  compares what the emulator sends with what the emulated patch holds, each time (see "What it
  proves").
- `tests/transcript.rs`: plays the 21 scenarios of `tests/common/scenarios.rs` and compares
  every line with the file `pump/medtrum/src/commonTest/vectors/medtrum_emu_p6.txt`.
- The Kotlin test `MedtrumEmuTranscriptTest` (`pump/medtrum`, commonTest; JVM, Android host,
  iOS simulator) replays that file into the real `MedtrumSession`: see "What it proves" for
  what it compares.
- `tests/no_panic.rs`: random packets, framed commands of every op code with random parameters,
  random time steps, hooks and failure switches, from each of the four start states and from an
  activated patch; and the largest time steps and lengths. No call may panic, and every call
  must end.
- `tests/marks.rs`: the marks of the code against the tables of this file.
- Unit tests in `src/frame.rs`, `src/wire.rs` and `src/patch.rs`.

Each rule of the emulator that a test of meaning covers was broken by hand once, and the unit
and scenario tests were run without the transcript test: see the plan document for the numbers.

To write the transcript file again after a wanted change:

```sh
MEDTRUM_EMU_WRITE=1 ~/.cargo/bin/cargo test --manifest-path rust/aimi-ml/Cargo.toml --locked -p medtrum-emu --test transcript
```

That run fails by design. Run it again without the variable, change the counts in
`tests/transcript.rs` and in `MedtrumEmuTranscriptTest.kt`, and run the Kotlin test:

```sh
./gradlew :pump:medtrum:jvmTest --tests "*MedtrumEmuTranscriptTest*" --no-daemon
```

## Build and test

```sh
~/.cargo/bin/cargo test --manifest-path rust/aimi-ml/Cargo.toml --locked -p medtrum-emu
~/.cargo/bin/cargo clippy --manifest-path rust/aimi-ml/Cargo.toml --locked -p medtrum-emu --all-targets -- -D warnings
```
