<!-- Medtrum patch emulator for tests - MTRDIAB -->
# medtrum-emu

A Medtrum patch emulator in Rust, for tests. Slice P6 of the port of the Kotlin driver in
`pump/medtrum` (`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, step M4).

**This is not a patch.** It is a state machine that answers the packets of a driver. Its rules
come from four places: the byte vectors of the Kotlin tests, what the Kotlin driver relies on,
field logs of real patches (rules and counts only, see "The marks"), and guesses. Every rule has
a mark that tells which, and every guess is listed below. Do not take a result of this crate as
a fact about a patch, do not dose from it, and do not link it into the watch firmware.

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
- `suspend_by_patch`, `fault`, `set_alarm_flags`, `set_battery`, `close_day`,
  `write_other_record` make the patch do what no command asks for. A hook that the emulator
  cannot do gives `None`, so a missing hook never looks like a passed test.
- A patch starts as `NoPatch`, `Idle`, `Filled` or `Primed` (`StartState`). A patch that runs is
  not a start state: a test gets one by activating a patch.
- `Config::firmware` picks the lengths of one of three firmware versions, `Config::timing` picks
  when the patch sends what, `Config::bolus_end` picks one of the two ways a bolus end is told.

The modules: `frame.rs` (the packets), `wire.rs` (the bytes of a status, an answer, a record),
`patch.rs` (the patch: its state, the commands, the time), `faults.rs` (the failure switches),
`lib.rs` (the link, the timing and the glue).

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

The Kotlin replay shows, for the 30 scenarios of the transcript file:

- the Rust driver core and the Kotlin session write the same packets (393 packets);
- each of the 174 calls gives the same result on both sides;
- both sides read the same 35 history records, field by field, and both pass over the same 10
  records of the kinds 3, 10 and 12;
- both readers refuse the same 3 notifications (the ones with a basal field of one byte);
- at 91 points, the named values of both driver states are the values that the emulated patch
  holds: 371 values in all. 135 of them are one check of 5 values (pump state, patch id, newest
  sequence number, basal type, basal rate) after the activation that 27 scenarios start with;
- at 9 points, 32 named values of both driver states are equal to each other and are NOT the
  value that the emulated patch holds. See "Lines for values that differ".

The values that a state line can name: pump state, patch id, newest and synced sequence number,
reservoir, the type, rate, sequence number and start of the basal, "a temporary basal runs", the
bolus progress (done, steps given), the amount of the last bolus record, the time zone offset,
the two battery numbers, the patch start, the patch age, the suspend time, the prime progress,
the low four alarm flags, the sequence number and patch id of the answer of stop patch, the
device type and the software version.

The Kotlin replay does not compare: values that the Kotlin session state does not hold (what a
basal gave so far, the settings of the patch, the answer of get device type), the alarm
parameter, the time that get time told, and the state between two points. It compares nothing
for the 29 tests that only the Rust side plays (see "How it is tested").

On the Rust side, more is compared, each time, against what the emulated patch holds: every
field of every answer of synchronize and its field mask, every field of every record that is
read and its length, and every field of a notification that is the last one of its moment.
These bytes are read with the readers of the driver core. The two notifications that the
readers refuse are compared byte by byte in the test driver.

It does not prove:

- that a real patch answers as the emulator does. The `GUESS` rules are not known, the `DRIVER`
  rules are what the Kotlin driver relies on, a `SEEN` rule is one vector of a test, and a
  `FIELD` rule is a shape that was seen a number of times on a few devices (see its limits
  below);
- anything about doses. There is no dose ceiling here (that is slice P8), and the emulator does
  not count insulin against the hourly and daily limits of the patch;
- anything about timing on a radio. Time here is a number that a test moves. The delays of the
  emulator are fixed numbers inside the ranges of the field logs;
- the lengths of the waits of a session. The Rust test driver copies them by hand from the
  Kotlin session (30, 60 and 120 seconds for an answer, 20 seconds without bolus progress, the
  length of a bolus). The Kotlin replay hands the lines of the file over at their moment while
  a call waits, so the order of things is kept; a different length in the session would not
  fail the replay as long as each call still gives the result of the file.

The codecs are proven by the vector files of slices P1 to P5, not here.

## Lines for values that differ

The emulator sends the shapes of the field logs also where the readers of the driver (the Rust
driver core and the Kotlin packet classes, which agree) do not take them. Nothing in the driver
was changed for this slice. The transcript then has three kinds of lines:

- `differs` (9 lines, 32 values): a value with what the emulated patch holds and what the
  driver holds. For a basal, the patch side is 0 when no basal runs;
- `refused` (3 lines): a notification that the reader refused;
- `passed` (10 lines): a record that the reader passed over.

Both sides must agree on each of these lines, as on every other line.

## The marks

Every rule in the code has a mark with a number:

- `SEEN`: a byte vector or a test of the Kotlin driver shows a patch doing it. The vectors of
  the Kotlin tests hold values chosen by hand (the serial number and the times are round
  values), so a `SEEN` rule is a layout or a shape, not a capture;
- `DRIVER`: the Kotlin driver relies on it: its code sends this, waits for this or reads this;
- `FIELD`: it was seen in field logs of real patches, with the count in square brackets;
- `GUESS`: plausible, with nothing that shows it. "Not in the field logs" in a guess means
  that the logs hold no case of it.

**What `FIELD` is, and its limits.** Phone logs of the Android driver hold the raw bytes that
were exchanged with real patches: 21 logs, 68 links, 568 commands, 566 answers, 327
notifications, 142 records. The logs are private. They are not in this repo, and nothing of
them is: no byte, no serial number, no patch id, no time and no dose. Only rules were taken
from them (a mask, a length, a code, an order, a pace) and counts. Every value in this crate,
in its tests and in the transcript file is made up.

A `FIELD` rule is weaker than it looks:

- 3 pump bases of one device type, 12 patches, three firmware versions of one line;
- only two patch states, "active" and "occlusion";
- only 9 op codes: synchronize, subscribe, authorize, get device type, get time, set bolus,
  set temp basal, cancel temp basal and get record. No prime, no activate, no stop patch, no
  suspend, no resume, no cancel bolus, no set basal profile, no set time, no set time zone, no
  clear alarm, no set patch;
- only the Android driver as the other side, so only what that driver asks for;
- no command of more than one packet, no "wait" answer, one error code;
- several counts are small (2 occlusions, 3 temporary basals that ended by themselves, 2
  basals cut at a full hour). A count is given so that a reader can weigh the rule.

The test `tests/marks.rs` checks that every mark of the code is in the tables below and that the
counts are right.

Marks in the code: SEEN 18, DRIVER 20, FIELD 23, GUESS 49.

Retired numbers: D02, G01, G02, G05, G06, G18, G34, G36, G46, G47.

A retired number is not used again. D02 (the pace of a bolus) is now F19. G01 (the checksum of
a whole answer) is F03, G05 (bolus progress every 2 steps) is F04, G34 (the sequence byte) is
F01 and F02, G06 (a temporary basal ends by itself) is F16. The field logs contradicted G02 and
G36 (how the history is numbered, now F05 and F06), G18 (notifications only after subscribe,
now F10), G46 (three kinds of record only, now F23) and G47 (no notification after a basal
command, now F12).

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
| S12 | A notification with the state 67 ("more than the maximum per hour"): its field mask, and 17 bytes after the mask, which is the length of these fields with a basal field of one byte. Seen for this one state only. | `NotificationPacketTest` |
| S13 | The fields of the answer of synchronize of an active patch. | `SynchronizePacketTest` |
| S14 | The answer of set time zone has no fields. | `SetTimeZonePacketTest` |
| S15 | The answer of stop patch: a sequence number and the patch id. | `StopPatchPacketTest` |
| S16 | The answer of authorize: 2, device type, version, and more bytes. | `ReadDataPacketTest` |
| S17 | The answer of activate: patch id, time, a standard basal with sequence number 1. | `ActivatePacketTest` |
| S18 | The answer of the three basal commands: the basal that runs now. | `SetTempBasalPacketTest`, `CancelTempBasalPacketTest`, `SetBasalProfilePacketTest` |

### DRIVER

| Mark | Rule |
|---|---|
| D01 | The frame of a command (`WriteCommandPackets`). |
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
| D21 | The driver sends subscribe at the end of its handshake and waits for an answer with no fields. The emulator answers it and changes nothing. |

### FIELD

Seen in the private field logs. The count is in square brackets. See the limits above.

| Mark | Rule |
|---|---|
| F01 | An answer carries the op code and the sequence byte of its command [566/566]. |
| F02 | A driver counts its commands from 0 on each link, one up per command [68 links, 500 commands]. The highest number seen is 52: a count past 255 is not in the logs. |
| F03 | The last byte of a longer answer is the checksum over the size, the op code, the sequence byte, the index byte taken as 0, and all data [209/209]. An answer of one packet ends with the checksum of the packet and a byte 0 [198]. |
| F04 | A bolus progress notification comes every 2 steps, and a bolus of an odd number of steps ends one step after the last of them [10 boluses]. |
| F05 | A basal that runs has no record. When a basal command answers with the sequence number B, record B is the basal that just ended: its end is the start of the new one, its end reason is 0 [73/73]. The start of a basal record is the end of the one before [102/102]. The numbers have no gap. |
| F06 | The answer of set bolus has 8 field bytes: the number that the bolus record will get (the newest one plus 1), the patch id, the start time. The storage field moves when the bolus ends [10/10]. |
| F07 | The data of a record is longer on the two newer firmware versions: basal 16 or 20 bytes, bolus 28 or 32, alarm 16 or 20, kind 12 has 12 or 16, kind 10 has 24 (one version only) [142 records]. |
| F08 | In the record of a temporary basal the percent field holds the rate in steps [60/60]. |
| F09 | The answer of set bolus comes 20 to 100 ms after the write [10]. 62 of 142 answers of get record took more than 1 second (up to about 4). A notification came between two packets of one answer in 22 cases (21 get record, 1 synchronize). Answers never came out of order or twice. |
| F10 | Notifications come without a subscription. On 21 of 60 links a status came before authorize was written. |
| F11 | A notification with the CGM field alone comes about every 8 seconds, and one with the CGM field and the auto status at second 0 to 1 of each minute of the pump clock [327 notifications on 68 links]. |
| F12 | After the answer of set temp basal a notification with the storage field follows within 0.04 to 1.0 seconds [38/38]. After cancel temp basal it came in 16 of 35 cases. It can come between the next command and its answer [4]. |
| F13 | At an occlusion [2]: the record of the temporary basal that ran ends with the reason 7; no other basal starts; an alarm record (kind 3) follows, and on one firmware a record of kind 10 comes between. The fault is told with the field mask 0x1328, in which the basal field is one byte 0; then the alarm with the mask 0x5200, the flags 0x40 and the parameter 0. |
| F14 | The answer of synchronize of a patch with an occlusion has the field mask 0x0fe0: no bolus and no basal field, and the alarm field [4/4]. An active patch: 0x0dee. |
| F15 | The one error code of the logs is 8: cancel temp basal on a patch with an occlusion, in an answer with no fields [3]. |
| F16 | A temporary basal of 30 minutes ends by itself on time, and the basal of the profile starts with the next sequence number [3]. With the link up the patch tells it with the mask 0x0108 [1]; the record has the end reason 0. With the link down, the next link shows the normal status. |
| F17 | A basal of the profile ends and a new one starts exactly at a full hour of the pump clock, one of the two with no change of rate [2]. A temporary basal runs across a full hour in one piece [6]. |
| F18 | The patch age is in seconds, and is 299 to 604 seconds more than the pump time minus the patch start [67/67]. |
| F19 | A bolus gives 2 steps in 3.6 to 4.2 seconds; the first progress comes 1.1 to 2.8 seconds after the answer [10 boluses]. The end is told with the mask 0x1122 [6], or with 0x002a and the storage field in a notification of its own 1.0 to 1.3 seconds later [4]. |
| F20 | The auto status field always holds 4096 [87/87]. |
| F21 | The answer of authorize has 7 field bytes on the two older firmware versions and 9 on the newest [68 links]. The answer of get time has 2 more bytes after the time, and they are not 0 [68/68]. |
| F22 | A connect to a patch in range always worked [58/58]. It took 2 to 14 seconds. |
| F23 | The history holds records of the kinds 1 (bolus), 2 (basal), 3 (alarm), 10 and 12 [142 records: 15, 121, 2, 1 and 3]. |

How the emulator fills what a `FIELD` rule leaves open: it uses one fixed number inside a range
(an answer after 50 ms, the storage notification 200 ms after the command, 2 seconds per bolus
step with the first two steps in 2 seconds, a patch age that is 300 seconds ahead), it sends
the status at the start of EVERY link of an active patch (mask 0x4028), and it does not merge
notifications. So the masks 0x5100, 0x5022, 0x1008 and 0x0028, which the logs hold too, never
come from the emulator.

### GUESS

Every one of these is unknown. A capture on a real patch should replace them, one by one.

| Mark | Guess |
|---|---|
| G03 | Every refusal for the state of the patch uses the code 8 of F15. The numbers of the other error codes (1, 3, 4, 5) are made up. Not in the field logs. |
| G04 | Priming takes 10 s and its progress goes from 0 to 150 in even steps. Not in the field logs. |
| G07 | The basal of the profile is cut at EVERY full hour, it is cut the same way when the profile changes its rate at another minute, and the patch tells it as it tells the end of a temporary basal (mask 0x0108). |
| G08 | With an empty reservoir the patch stops and tells `ReservoirEmpty`, in the shape of an occlusion. Not in the field logs. |
| G09 | At a suspend by the patch the basal that runs ends with the reason of the suspend and no basal runs after it; a running bolus ends. Not in the field logs. |
| G10 | Every other fault has the shape of the occlusion (F13) with its own end reason; a running bolus ends first with its record; the two notifications come in this order, at once. |
| G11 | An alarm flag that a test sets is told as the alarm of a fault is told. The field logs hold the flags 0x40 only. |
| G12 | When the patch writes a daily total record (here: when a test asks). Not in the field logs. |
| G13 | The prime progress comes in a notification with the setup field alone. Not in the field logs. |
| G14 | A change of state before activation is told with the reservoir and the battery. Not in the field logs. |
| G15 | The status of the answer of synchronize of a patch that is not activated. Not in the field logs. |
| G16 | The answer of synchronize in another fault state, of a stopped patch and of a patch that tells `Ejecting` has the shape of F14; a suspended patch adds the suspend time. |
| G17 | A command on a link that is not authorized gets an error answer. Not in the field logs. |
| G19 | Prime in a state that is not `Filled` gets an error answer. Not in the field logs. |
| G20 | A cancelled bolus ends with a record and a "bolus done" notification; a cancel with no bolus is taken. Not in the field logs. |
| G21 | Cancel temp basal with no temporary basal changes nothing. Not in the field logs. |
| G22 | A new basal profile ends a temporary basal too. Not in the field logs. |
| G23 | Resume in a state that is not a suspend gets an error answer; after a resume the basal of the profile starts and no record is written. Not in the field logs. |
| G24 | Clear alarm is taken with any number and clears the alarm flags. Not in the field logs. |
| G25 | The sequence number of the answer of stop patch is the one of the record of the basal that the stop ended, and that record has the end reason "discard". Not in the field logs. |
| G26 | Get record with another patch id or an index with no record gets an error answer. Not in the field logs. |
| G27 | An op code that is not known gets an error answer. |
| G28 | A wrong key, a wrong token or a wrong role byte in authorize gets an error answer. Not in the field logs. |
| G29 | Activate in a state that is not `Primed` gets an error answer. Not in the field logs. |
| G30 | The patch takes the session token at the moment it is activated. |
| G31 | When a bolus is refused: not active, a bolus runs, amount 0, more than the reservoir holds. Not in the field logs. |
| G32 | When a temporary basal is refused (not active, a length of 0), and that a new one takes the place of a running one. Not in the field logs. |
| G33 | A packet with a wrong checksum or a wrong index is dropped without an answer. |
| G35 | When a patch sends "wait" (here: when a test asks). Not in the field logs. |
| G37 | The patch picks the profile rate by its clock and the offset of set time zone. Not in the field logs. |
| G38 | A notification that no link can carry is lost. |
| G39 | After the answer of prime the patch tells `Priming` at once. |
| G40 | The shape of the notification of state 67 (S12) is used for the other two suspends too. |
| G41 | A patch that primes or is primed, and is not activated, takes stop patch: it is stopped for good, and the answer tells sequence number 0 and patch id 0. |
| G42 | Stop patch gets an error answer in a fault state, in a state up to `Filled`, and on a stopped patch. |
| G43 | What the patch runs goes on when the link is down: a bolus to its end, a basal. No bolus with the link down is in the field logs. |
| G44 | Cancel bolus works at once and between two steps: nothing more is given after it. Not in the field logs. |
| G45 | Which answers are slow. Here every answer comes after 50 ms, and the answer for a record with an even number after 1200 ms with 300 ms between its packets. |
| G48 | The sequence number never wraps: the emulator stops at 65535 records. |
| G49 | A connect works every time, also in the states that the field logs do not hold. |
| G50 | A packet with the index 0 or 1 starts a new command and drops a command that was half joined. No command of more than one packet is in the field logs. |
| G51 | Set patch is taken only by a patch that was activated and is not stopped. Not in the field logs. |
| G52 | Where the 4 bytes more of a record of the newer firmware are, and what they hold: here 4 bytes 0 at the end. What the bytes of a record of kind 3, 10 or 12 hold: here bytes 0. |
| G53 | An active patch with an alarm flag adds the alarm field to the answer of synchronize. Not in the field logs. |
| G54 | When another record is written before a bolus ends, the bolus record gets the next free number, which is then not the number that the answer of set bolus told. |
| G55 | A patch in a fault state sends the fault notification again at the start of each link. The field logs hold such a notification before authorize, and do not show that it comes on every link. |
| G56 | Record 1 of a patch is a basal record of the type "prime" with the rate 0 that starts and ends at the activation. The Kotlin driver never reads record 1. No activation is in the field logs. |
| G57 | When a patch writes a record of kind 12, and what it means (here: when a test asks). |
| G58 | The regular notifications (F11) come in every state. The field logs hold them for two states. |

## Kind assumptions

The emulator is still kinder than a radio and a real device are likely to be. These are guesses
(they have marks above), and a session that only passes against a kind partner is not proven:

- what the patch runs goes on with the link down, exactly as with a link (G43);
- a cancel of a bolus works in the same instant and never in the middle of a step (G44);
- the delays are fixed and short: 50 ms for an answer, 1.2 seconds and 0.3 seconds per packet
  for a slow record answer (G45). The field logs hold record answers of up to about 4 seconds
  and a connect of up to 14 seconds; the emulator has no time for a connect (F22);
- the sequence number never wraps (G48). At 65535 records the emulator stops for good, where a
  test can see it (`Patch::history_full`, error code 5): it gives nothing more and does nothing
  more by itself;
- a connect works every time (G49), and a notification that no link carried is gone (G38).

`Config::timing` picks the timing:

- `Timing::Field` (the default) is the timing of the field logs: an answer comes a moment after
  its command, some record answers come slowly and packet by packet, a notification falls
  between two packets when its time comes there, and the patch sends a status at the start of a
  link and its regular notifications;
- `Timing::Quiet` is the kind timing of the first version of this crate, for a test that wants
  no noise: every answer comes at once and whole, and the patch sends a notification only when
  something changes.

With `Timing::Field` and a link that is up, the patch sends a notification every 8 seconds for
as long as the time goes on. A test that makes one very long step should end the link first or
use `Timing::Quiet`.

Switches that make it less kind: `late_next_answer`, `wait_before_next_answer`,
`notification_in_next_answer` (a notification after the first packet of an answer),
`fail_next_connects`, and the other failure switches below.

## The sequence byte and the checksum of an answer

The driver core does not check byte 2 of an answer. The field logs now show what a patch sends
there: the sequence byte of the command, with the op code [566/566] (F01), and a driver that
counts from 0 on each link [68 links] (F02). The Kotlin test vectors fit this: authorize has 0,
the synchronize of a handshake that does not set the time has 3, the set time zone of one that
does has 4, and no answer of a later command has a number under 5. So the emulator sends the
number back. `Config::echo_sequence` can switch that off, and a test shows that the driver core
reads both forms. What a patch does with a count past 255 is not in the logs (the highest count
is 52), so a check of that byte in a driver should still take 0 to 255 as they come.

The last byte of a longer answer is a checksum of the whole answer (F03): the checksum over
the joined bytes, from the size byte on, with the index byte (byte 3) taken as 0. The emulator
computes it by that rule, and a unit test in `frame.rs` shows that the driver core reads such
answers of every length. The driver core does not check this byte, and the Kotlin reader does
not either: both check the checksum of each packet. This slice does not add the check.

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
- An occlusion by itself. A test asks for the fault (`fault`). The field logs show a bolus that
  got slower before an occlusion; the emulator does not do that.
- The battery going down, the expiry of a patch after 3 days, the low reservoir alarm by itself.
- An extended bolus, the automatic mode, a CGM, and the content of the records of the kinds 3,
  10 and 12.
- The three commands that the Kotlin driver never sends (op codes 30, 34, 36).
- Bluetooth: scanning, pairing, the size of a packet on the air, how long a write or a connect
  takes.
- A way to save the emulator and start it again.
- What comes after 65535 records.

## How it is tested

- `tests/scenarios.rs` (50 tests): the driver core (`Link`, `State`, the command functions,
  `ReadData`) talks to the emulator through whole scenarios. 21 tests play the 30 scenarios of
  the transcript file and add checks of meaning. 29 tests are played by the Rust side only: a
  link lost in the middle of a bolus, a lost answer, a patch out of range, a connect that fails
  once, every refusal, the code 8 on each firmware, a stop while the patch tells `Ejecting`, a
  new profile over a temporary basal, the three kinds of suspend, a fault in a bolus, an empty
  reservoir, the profile through a day, a temporary basal across a full hour, an alarm, the
  answer of set bolus, a record written in a bolus, the storage notification after a basal
  command, the regular notifications, the two timings, the sequence byte, a full history. A test
  name that tells what "the emulator" does names a rule that is a guess.
- `tests/common/mod.rs` is the small driver of these tests. It does what the Kotlin
  `MedtrumSession` does, command by command. It is test code, not the session of slice P7. It
  compares what the emulator sends with what the emulated patch holds, each time (see "What it
  proves").
- `tests/transcript.rs`: plays the 30 scenarios of `tests/common/scenarios.rs` and compares
  every line with the file `pump/medtrum/src/commonTest/vectors/medtrum_emu_p6.txt`.
- The Kotlin test `MedtrumEmuTranscriptTest` (`pump/medtrum`, commonTest; JVM, Android host,
  iOS simulator) replays that file into the real `MedtrumSession`: see "What it proves" for
  what it compares.
- `tests/no_panic.rs`: random packets, framed commands of every op code with random parameters,
  random time steps, hooks and failure switches, from each of the four start states and from an
  activated patch, with each firmware, both timings and both bolus ends; and the largest time
  steps and lengths. No call may panic, and every call must end.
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
