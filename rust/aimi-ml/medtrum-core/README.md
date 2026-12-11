<!-- Medtrum driver core - MTRDIAB -->
# medtrum-core

The Medtrum pump protocol in Rust, without a session, for the watch
(`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, step M4). These are slices P1 to P5 of the
port of the Kotlin driver in `pump/medtrum`.

`no_std`, no `alloc`, no dependency, no `unsafe`. Fixed buffers only.

**Status: a port that gives the same bytes and the same pump state as the Kotlin code on files
of test vectors. It has never talked to a pump. Since slice P6 the tests of the emulator crate
`medtrum-emu` run it through whole scenarios against an emulated patch; that emulator is a test
tool with marked guesses, not a patch (see `../medtrum-emu/README.md`). Nothing else uses this
crate yet.**

## What is in

| Slice | Rust | Kotlin (`pump/medtrum/src/commonMain`) | What it does |
|---|---|---|---|
| P1 | `crc8`, `crc8_update` | `CrcUtils.calcCrc8` | The checksum of every packet. |
| P1 | `key_gen` | `Crypt.keyGen` | The key of the authorize command, from the pump serial number. |
| P1 | `simple_decrypt` | `Crypt.simpleDecrypt` | A serial number decoded to the number that tells the pump model. |
| P1 | `CommandPackets`, `Packet` | `WriteCommandPackets` | One command cut into write packets of at most 20 bytes. |
| P1 | `ReadData`, `Message` | `ReadDataPacket` | The packets of one answer joined, with the checksum and packet index checks. `ReadData::message` is the one checked way out. |
| P2 | one function per command, `Request`, `Command` | `getRequest()` of each class of `comm/packets` | The bytes of a command, from typed values. |
| P2 | `Expected::decode` | `handleResponse()` of each class | What an answer says. |
| P2 | `Units`, `UnitsPerHour`, `Steps`, `StepsPerHour`, `Minutes` | `round(units / 0.05)` in the packet classes | The dose types, and the way from units to pump steps. |
| P2 | `BasalProfile` | `MedtrumSessionState.buildMedtrumProfileArray` | A basal profile in the bytes of the pump. |
| P2 | `pump_seconds_...`, and the hidden modules `num` and `bytes` | `extension/*.kt`, `MedtrumTimeUtil` | The number rules: steps of 0.05 U, lowest byte first, seconds since 2014. |
| P2 | `OpCode`, `PumpState`, `BasalType`, ... | `comm/enums` | The lists of the protocol. |
| P3 | `parse_notification`, `parse_status`, the answer of `synchronize` | `NotificationPacket`, `SynchronizePacket` | The pump status as a plain value. |
| P4 | the answer of `get_record` | `GetRecordPacket` | The history records (bolus, basal, daily total) as plain values. |
| P5 | `State` and its `apply_...` functions, `Effects` | `MedtrumSessionState`, and the lines of the packet classes that write into it | The pump state, and what each answer and each notification changes in it. |
| P5 | `StoredProfile`, `basal_rate_at` | `actualBasalProfile`, `getHourlyBasalFromMedtrumProfileArray` | The basal profile that the state holds, and its rate at a minute of the day. |
| P5 | `Handover`, `State::export_handover`, `State::import_handover` | `MedtrumHandover` | The pairing that one device hands to the next, as a value in memory. |
| P5 | `Link`, `Sent` | `writeSequenceNumber` of the two transports | The counter that gives each command of a Bluetooth link its sequence number. |
| P5 | `AlarmState`, `AlarmSet`, `PatchId`, `SessionToken`, `UnixMillis` | `AlarmState`, and plain `Long` values | Small types for the values of the state. |

A notification goes to `parse_notification` as it came: raw bytes. It has no checksum and no
packet frame, so there is nothing that `ReadData` could check, and the checks of its fields are
all the protection there is.

The modules `num` and `bytes` are public only for the vector tests, and they are hidden in the
documentation (`#[doc(hidden)]`). They are not for a caller: a dose goes through the dose types.

## How a command is used

```rust
// 1. Units become pump steps in a call of its own. It can fail, and its result can be looked at.
let steps = Units::new(0.075).to_steps()?;      // 1 step: the pump will give 0.05 U, not 0.075 U
// 2. A command is built from steps. It comes with the answer that it expects.
let request = set_bolus(steps)?;
// 3. The link of the connection takes the request for good and gives it the next sequence
//    number. The command cannot be copied or sent again.
let mut sent = link.send(request);
while let Some(packet) = sent.packets.next_packet() { /* write packet.as_bytes() */ }
// 4. The packets of the answer are joined. `message()` gives the message only when it is
//    complete and every checksum and packet index was right.
let mut read_data = ReadData::new(first_packet)?;
// ... read_data.add_data(next_packet)? for each next packet ...
let message = match read_data.message() {
    Ok(message) => message,
    Err(NotReady::Incomplete) => { /* wait for the next packet */ }
    Err(NotReady::Failed) => { /* these bytes are wrong: do not read them, do not act on them */ }
};
// 5. The answer is read with the value that came with the command.
let answer = sent.expected.decode(message)?;    // refuses the answer of another command
```

- **An answer is read only after its checks.** `decode` takes a `Message`, and only
  `ReadData::message` makes one. It gives `NotReady::Failed` when a checksum or a packet index
  was wrong, and `NotReady::Incomplete` when the size byte tells that more bytes will come. A
  failure is told first. There is no public way to give `decode` any bytes: an answer of the
  pump that says "error", with one bit flipped on the wire so that it says "good", has a wrong
  checksum and cannot be read at all. `ReadData::unchecked_data` gives the joined bytes without
  any check, for logs and tests only.

- **Doses are pump steps.** `set_bolus`, `set_temp_basal`, the entries of a basal profile, the
  two limits of the patch settings and the insulin of today in `activate` take `Steps` or
  `StepsPerHour` (2 bytes, 0.05 U or 0.05 U/h each), never a floating point number. Bolus steps
  cannot be given as a rate: the two are different types.
- **One command is sent once.** `Command`, `Request`, `CommandPackets` and `Packet` cannot be
  copied or cloned. `CommandPackets::new` takes a `Command` by value and nothing else; there is
  no way to give it raw bytes. To send the same thing again, build it again: that is a decision
  of the caller.
- **An answer belongs to its request.** Each command function gives the `Expected` value of
  its answer. Its `decode` checks the op code of the command first
  (`AnswerError::WrongOpCode`). The sequence number of an answer is not checked, as in Kotlin:
  `Link` gives each command its number, and whether the pump sends that number back is not
  known yet. `decode` takes `&self`, because after the answer "wait" the real answer comes and
  is read with the same value; so nothing here stops a caller from reading and storing one
  good answer twice. That is open for the session slice.
- **An answer can only come from a reader.** No answer type and no status type can be written
  by hand outside the crate, and none can be changed after it was read: `Ack`, `TimeZoneAck`,
  `ProfileAnswer`, `TempBasalAnswer`, `BasalAnswer`, `ActivateAnswer`, `StopPatchAnswer`,
  `TimeAnswer`, `AuthorizeAnswer`, `DeviceTypeAnswer`, `RecordAnswer` with `BolusRecord`,
  `BasalRecord` and `TddRecord`, `SynchronizeAnswer`, `Notification`, and `StatusFields` with
  `BolusStatus`, `BasalStatus`, `BatteryStatus`, `StorageStatus` and `AlarmStatus`. Their
  fields are not public; each value is read with a function of the same name
  (`answer.sequence()`). So what `State::apply_stop_patch`, `apply_time`, `apply_authorize`,
  `apply_record` and the other `apply_...` functions take was read from a checked message with
  the `Expected` value of its command. The answer of set basal profile and the answer of a
  temporary basal command are two types, and the answer of set time zone holds the offset that
  was sent.
- **A known patch id is `Option<NonZeroU16>`.** "No patch id" is `None`. Kotlin uses a `Long`
  where 0 means none. `parse_status`, `parse_notification`, the answer of `synchronize` and
  `get_record` all take this type; for `get_record`, `None` writes 0, which is what Kotlin
  writes when it holds no id. The record index of `get_record` is a type of its own
  (`RecordIndex`), so the two numbers cannot be given in the wrong order.
- **The patch id of a new patch comes from `ActivateAnswer::known_patch_id`.** The answer of
  activate holds the id in 4 bytes; everywhere else it has 2. That function refuses 0 and every
  id over 65535 (`PatchIdError`). Never use a plain cast (`as u16`): it would turn 65536 into
  0, which means "no patch id" and takes the patch check of every status away.
- **A refused status cannot be ignored without a warning.** The status of a notification and
  of the answer of `synchronize` is private. `Notification::status()` and
  `SynchronizeAnswer::status()` give it as a `Result`, and both are `#[must_use]`. The pump
  state byte can be read in both (`pump_state()`), because Kotlin keeps it also when the status
  is refused.

## How the pump state is used

```rust
let mut state = State::new();                   // or: state.import_handover(&handover)?
let mut link = Link::new();                     // one per Bluetooth link; the first number is 0

// A command gets its sequence number from the link, once.
let mut sent = link.send(state.authorize());
while let Some(packet) = sent.packets.next_packet() { /* write packet.as_bytes() */ }
let answer = sent.expected.decode(message)?;
state.apply_authorize(&answer);

// A notification is read with the patch id of the state and stored, in one call.
let basal = BasalContext { minute_of_day, duration_minutes: 0 };
match state.apply_notification(bytes, now, basal) {
    Ok(effects) => for effect in effects.iter() { /* hand on: bolus update, basal status, ... */ }
    Err(ApplyError::Notification(_)) => { /* not a notification: nothing was stored */ }
    Err(error) => { /* only the pump state byte was stored */ }
}
```

- **The state has no clock and no callback.** The time is an argument (`UnixMillis`, and the
  minute of the day in `BasalContext`). What Kotlin does through a callback or writes into its
  error log comes back as `Effects`: a bolus update, a basal status for the history, a new
  patch, and the three cases of a patch id that does not match. What Kotlin gets back from a
  callback is an argument: the length of a temporary basal (`BasalContext::duration_minutes`)
  and `should_sync_pump_suspend` of `apply_record`.
- **A status is read and stored in one call.** `State::apply_notification` takes the bytes of
  a notification, and `State::apply_synchronize` takes the message of the answer. Each reads
  the status with the patch id that the state holds (in its 4 bytes) and stores it, as the
  Kotlin packet class does. There is no public way to store a status that was read elsewhere,
  or read against another patch id. With an id over 65535 (which the answer of activate can
  give) every basal field and every storage field is refused, as in Kotlin.
- **An update is whole or it is refused.** On an error, an `apply_...` function has stored
  nothing, with one exception that is the Kotlin behaviour: a notification and the answer of
  synchronize always store the pump state byte.
- **A handover is taken whole or not at all.** `State::import_handover` checks three things
  before it stores anything: the serial number is above 0, the pump state byte is in the list,
  and the last bolus amount (when there is one) is a number, not under zero and not infinite.
  Nothing else is checked: profile bytes of any shape, a session token of 0 and a synced
  sequence number above the current one are taken, as in Kotlin. The values that a handover
  does not hold stay as they are, as in Kotlin: take a handover into a new state, or the
  alarms, the reservoir and the last basal of the pump before stay in it. How a handover
  travels between two devices (its bytes or its text) is not decided here.
- **The bolus progress has no writer for the start of a bolus.** `BolusProgress::done` is true
  in a new state and is written only by a bolus field of a status. In Kotlin the session also
  writes it when it sends a bolus. Until the session slice adds that writer, nothing may use
  `done` to decide whether a bolus runs.
- **Open points for the session slice.** The `profile` argument of `apply_activate` and
  `apply_basal_profile` is not tied to the command that was sent. A caller that gives
  `BasalContext::duration_minutes` 0 must call `set_last_basal_duration` after it saw the basal
  effect, and nothing forces that call.
- **The link gives each command one number.** `Link::send` takes a `Request` for good and
  gives the packets with the next number: 0, 1, ... 255, 0. The sequence byte of an answer is
  not checked: Kotlin does not look at it, and what the pump sends there is not known yet.
  The link is a help, not a guard: a caller can make two links for one connection, and
  `Request::into_parts` and `CommandPackets::new` are still public (the tests of slices P1 to
  P4 use them; they are hidden in the documentation). The session slice must own the one link
  of a connection.

## No dose ceiling

**This crate has no dose ceiling and no dose decision.** A bolus of 65535 steps (3276.75 U) is
built, because the field holds it. The only limits here are the sizes of the fields (2 bytes,
or 12 bits for a rate of a basal profile). Whether a dose is wanted and how large it may be is
the work of a safety layer above this crate, which does not exist yet. That layer must be
between a caller and this crate before a command built here goes to a pump.

**The two pump limits have no upper bound here either.** The hourly and the daily maximum of
`PatchSettings` are the limits that the pump itself keeps. This crate refuses 0 steps for each
(a limit that was never set), and it builds every other value up to 65535 steps (3276.75 U per
hour or per day). The safety layer must bound the TOP of these two fields: a limit that is far
too high switches the last protection of the pump off.

**Some ranges here are sizes, not pump limits.** `MAX_BASAL_ENTRIES` (82) is what fits in the
buffer of one command. The duration of a temporary basal is 1 to 65535 minutes because the field
has 2 bytes. Neither was shown to be what a pump takes: the pump may refuse less. The safety
layer and the session must know the real limits.

What is refused here is only what the bytes cannot say and what has no sense in itself: see
the tables below.

## What is not in

- The session: which command is sent when, the retry rules, the time limits.
- The check of the sequence byte of an answer against the number of its command.
- The format of a handover between two devices.
- The values of the Kotlin state that the session or the user settings write: the link state,
  the bolus that was asked (start time, amount, "stopped", error text), the settings of the
  patch (they are `PatchSettings`, an argument of the commands).
- The history of the app. The state gives `Effects`; what the app stores is its own work.
- Any decision. This crate never chooses whether a command is sent, and it has no dose ceiling
  (see "No dose ceiling").
- Three commands that the Kotlin driver has as classes and never sends: `SetBolusMotorPacket`,
  `ReadBolusStatePacket` and `PollPatchPacket` (op codes 36, 34 and 30). This crate cannot build
  them and cannot read their answers. They come back when the driver needs them.
- Bluetooth and any other I/O, and the clock: the caller gives the time.
- `Crypt.generateRandomToken`: it needs a random source.
- The few lines of the Kotlin transports that start a new `ReadDataPacket` and give the message
  to the session when `allDataReceived()` is true.

## Sizes

| Constant | Value | Why |
|---|---|---|
| `MAX_PACKET_LEN` | 20 | 4 header bytes + 15 bytes + 1 checksum byte (`WriteCommandPackets`). |
| `MAX_COMMAND_LEN` | 251 | The size byte is `length + 4` and must fit in one byte. |
| `MAX_MESSAGE_LEN` | 255 | The largest size one size byte can tell. |
| `MAX_BASAL_ENTRIES` | 82 | The most basal entries in one set basal profile command. Activate holds 78. A buffer size, not a proven pump limit. |

The Kotlin code has no fixed sizes. Where this crate has a limit that Kotlin does not have, it
gives an error (`ReadError::TooLong`, `ProfileError::TooManyEntries`, `EncodeError::TooLong`)
and changes nothing. A `Command` always has 1 to 251 bytes, so the packet cutter cannot fail.

## Same behaviour as Kotlin, also where it surprises

The port copies the Kotlin behaviour bit for bit. Each place where the sign of a Kotlin `Byte`,
`Int` or `Long` matters has a comment that starts with "Kotlin sign". The main ones:

- `simple_decrypt` can give a negative number.
- `key_gen` takes a 64-bit number, and its first rotation is not a 32-bit rotation for an input
  above 32 bits.
- `ReadData::all_data_received` compares with the size byte as a signed byte.
- Units of insulin become steps with `round(units / 0.05)` in 64-bit floating point, and
  `kotlin.math.round` sends a middle value to the EVEN step: 0.025 U gives 0 steps and 0.125 U
  gives 2. A value that only looks like a middle is not one: 0.075 / 0.05 is 1.4999999999999998
  in 64-bit floating point, so 0.075 U gives 1 step. `num::kotlin_round_to_int` does this by
  hand, without a maths library, and `Units::to_steps` uses it.
- The insulin of today in `activate` is cut, not rounded (`(tddToday / 0.05).toInt()`):
  `Units::to_steps_cut`. The cut loses a step on values that are exact in steps (0.15 U gives
  2 steps, because 0.15 / 0.05 is just under 3 in floating point). A caller should sum the
  insulin of today in `Steps` and give that sum, and not convert a sum of units.
- The last 999 milliseconds before 2014 give the pump time 0 (the Kotlin division goes toward
  zero).
- A status is checked in the Kotlin order (length, bolus amount, patch id and rate of the basal,
  reservoir, patch id of the storage field), so the reason of a refusal is the Kotlin one.
- An answer with the response code 16384 means "wait" and is not a failure
  (`AnswerError::Waiting`).
- The pump state (slice P5) follows the Kotlin state value by value. Some of its rules:
  - `BolusProgress::done` is true in a new state.
  - A basal, a stop or a storage field of another patch than the stored one is told as an
    effect, and the answer of a command is stored all the same.
  - The answer of activate and a storage field with a patch start time (for a state that holds
    no patch) make a new patch: the current sequence number becomes the one of the message, also
    when it is lower, and the synced one becomes 1.
  - A record sets the synced sequence number to its own number, also when that is lower.
  - The basal of a notification is stored only when its rate or its start is new; the basal of
    the answer of a command is always stored.
  - The alarm field looks at bits 0 to 3, and bit `n` is the alarm at position `n` of the Kotlin
    list.
  - `patch_primed` is set by the pump state `Priming` and every later one before `Stopped`, and
    cleared by `Stopped` only.
  - The rate of a basal profile at a minute of the day is 0 for a profile of more than 24
    entries.
  - A handover is exported when the serial number is not 0, and it is taken only when the serial
    number is above 0.

## Where this crate is stricter than Kotlin

A reader gives an error where Kotlin throws an exception (a message cut short, a number that is
not in a list): see `AnswerError`, `StatusError`, `NotificationError`. `kotlin_outcome()` and
`kotlin_throws()` tell what Kotlin does in each case.

The way from units to steps (`Units::to_steps`, `Units::to_steps_cut`,
`UnitsPerHour::to_steps`) gives an error where the Kotlin code writes bytes that do not say
what was asked:

| Input | Kotlin | This crate |
|---|---|---|
| A dose or rate that is NaN | writes 0 steps | `StepsError::NotANumber` |
| A dose or rate under zero, by however little | under -0.025: writes the low bits of a negative number (a bolus of -0.05 U becomes 65535 steps, a profile rate of -0.05 U/h becomes 4095 steps). From -0.025 to 0: writes 0 steps | `StepsError::Negative` |
| A dose or rate over 65535 steps (3276.75 U) | drops the high bits | `StepsError::TooLarge` |

Negative zero (`-0.0`) is equal to zero and gives 0 steps. It is not refused: a zero that some
arithmetic wrote with a sign bit must not stop a zero temporary basal.

A builder gives an error for a command that has no sense, or that its bytes cannot hold:

| Input | Kotlin | This crate |
|---|---|---|
| A bolus of 0 steps (an amount under 0.025 U, and 0.025 U itself) | builds the command | `EncodeError::ZeroBolus` |
| A temporary basal of 0 minutes | builds the command | `EncodeError::ZeroDuration` |
| An hourly or a daily maximum of 0 steps in `set_patch` or `activate` | builds the command | `EncodeError::ZeroHourlyMax`, `ZeroDailyMax` |
| A basal profile without entries | builds a profile of 0 entries | `ProfileError::Empty` |
| A basal profile whose first entry does not start at 00:00 | builds it | `ProfileError::FirstStartNotMidnight` |
| A basal profile entry that starts at 24:00 or later | builds it up to 4095 minutes, `null` above | `ProfileError::StartPastDay` |
| A basal profile entry that does not start after the one before | builds it | `ProfileError::StartNotIncreasing` |
| A basal profile rate over 12 bits (204.75 U/h) | `null` | `ProfileError::RateTooLarge` |
| More basal entries than a profile holds (82) | the count byte wraps after 255 | `ProfileError::TooManyEntries` |
| A profile of 79 to 82 entries in `activate` | builds the bytes, which are more than one command holds here | `EncodeError::TooLong` |
| A time zone offset outside 16 bits with a sign | writes the low 2 bytes | `EncodeError::UtcOffsetTooLow`, `UtcOffsetTooHigh` |
| A time a second or more before 2014, or after the year 2150 | writes the low 4 bytes | `TimeError` |
| A time near the lowest 64-bit number | the subtraction wraps and gives a large positive number | `TimeError::BeforePumpEpoch` |

What stays legal, as in Kotlin: a temporary basal RATE of 0 U/h (a zero temporary basal is a
safety action), a basal profile rate of 0, and an insulin of today of 0 in `activate`.

An answer is stricter too: Kotlin hands the joined bytes on after two calls that a transport
must not forget (`allDataReceived()`, `failed()`); here `ReadData::message` is the only way to
a reader. And the patch id of the activate answer is refused when it is 0 or over 65535
(`ActivateAnswer::known_patch_id`), where Kotlin stores the 4 bytes as they come.

Some inputs are narrower types here than in Kotlin (a duration, a start of a profile entry, a
record index and a patch id of 2 bytes, a session token of 4 bytes), so a value that Kotlin
would cut cannot be given at all.

The pump state and the handover (slice P5):

| Case | Kotlin | This crate |
|---|---|---|
| An unknown basal type in a status | throws | `ApplyError::Status`; only the pump state byte is stored |
| A basal is told, and the stored profile tells more entries than it holds | throws | `ApplyError::ProfileCut`; nothing is stored (in a status: the pump state byte) |
| A profile of more than 247 bytes in a handover | takes it | `ProfileTooLong` |
| A last bolus amount in a handover that is not a number, is under zero or is infinite | takes it | `HandoverError::BadLastBolus` |
| A handover with a sequence number outside 2 bytes, a patch id or a session token outside 4 bytes, a device type outside 1 byte, or a software version that is not three numbers of 1 byte | takes it | the types cannot hold it |

The vector file of slice P5 has 11 lines for the first two cases, where this crate keeps only
the pump state byte, and 21 `limit` lines for the last three. For the profile and the last
bolus amount the Rust test gives the value to the crate, which must refuse it. For the other
fields no crate code can run, and the test only checks that the text of the value does not
parse as the type of the Rust field.

## How it is proven

Five vector files, one copy each in git: `pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt`
to `medtrum_core_p5.txt`.

- The Kotlin test `MedtrumCoreVectorsTest` (`pump/medtrum`, commonTest) builds every line from
  the real Kotlin classes and compares it with the files. It runs on the JVM, in the Android
  host tests and on the iOS simulator.
- The Rust tests `tests/vectors.rs` and `tests/vectors_p2.rs` to `_p5.rs` read the same files
  and must give the same result on every line. The `write` lines of P1 give any bytes to the
  packet cutter; they are checked by a unit test inside the crate (`src/write.rs`), because
  only there a command can be made from raw bytes.
- Both sides also check the number of lines of each kind, so a file cut short fails.
- Where the Kotlin code builds bytes and this crate refuses, the line says so: it holds the
  Kotlin bytes and the word of the refusal (`negative:bolus`, `zero_bolus`, `zero_duration`,
  `zero_hourly_max`, `zero_daily_max`, `first_not_midnight`, ...). The Kotlin generator
  computes that word with the same rule that the Rust code has, so the two sides stay in step.
- 15 lines of P3 hold a known patch id under 0 or over 65535. This crate cannot be given such
  an id; its test counts these lines and does not run them.
- The answers of the files (`dec`, `sync` and `record` lines) are joined messages. The Rust
  tests cannot give them to a reader as raw bytes: that door does not exist. They cut each
  message into packets with good checksums and send it through `ReadData` and
  `ReadData::message` (`tests/common/mod.rs`, `through_read_data`), as a caller gets it. Two
  things follow. The first byte of a message in the files is any byte, and `ReadData` reads it
  as the size: where it would make the message wait for more bytes, the test sets it to the
  true length (no reader looks at that byte). And 89 lines hold a message of fewer than 3
  bytes (77 in P2, 3 in P3, 9 in P4), which no packets can carry: the tests count them, check
  that Kotlin marks each as failed, and do not run them. A unit test in `src/command.rs`
  gives the lengths 0 to 5 to the readers from inside the crate.

- The file of P5 holds scenarios. The Kotlin generator runs the real packet classes, one step
  after the other, over one real `MedtrumSessionState` with a clock that it sets, a history
  sink that keeps what it is told and a logger that keeps the error lines. Each `step` line
  holds the inputs of the step, its outcome, what the Kotlin code told the app, and every value
  of the state that the step changed. The Rust test runs the same steps on one `State` and must
  give the same line. The file also holds the rate of a profile at a minute of the day (`rate`
  lines), the commands of a link with their numbers and packets (`link` lines), and the
  handover values that Kotlin takes and this crate does not (`limit` lines).
- One rule of P5 is not run from Kotlin code but copied into the generator: the command
  counter of a link, `(n + 1) % 256`. It lives in the Android and the iOS transport, which
  shared test code cannot reach. The packets of the `link` lines come from the real
  `WriteCommandPackets`.

Every input is synthetic: fixed edge values, values of a seeded generator, and, in the lines
of kind `fixed` of P3 and P4 and in the scenarios of P5 that are written by hand, messages
built from values chosen by hand (the time 2026-01-01
00:00 UTC, the patch id 0x1234, the serial number 0x0A0B0C0D). No line holds a message, a
serial number, a time or a dose that was taken from a pump or from a person. The formats are
in the headers of the files.

A few values of a status and of a record are read by the Kotlin code and only logged (the alarm
flags, what a basal has given, the patch id of the storage field, the head of a record). The
generator takes them from the log text of the real classes, so a change of such a log text stops
the Kotlin test with a clear message.

To write the files again after a wanted change of the Kotlin code:

```sh
MEDTRUM_VECTORS_WRITE=1 ./gradlew :pump:medtrum:jvmTest --tests "*MedtrumCoreVectorsTest*" --no-daemon
```

That run fails by design. Run it again without the variable, then run the Rust tests. The line
counts are written in `MedtrumCoreVectorsTest` and in the Rust tests; change both.

Other tests:

- `tests/errors.rs`: one case for every variant of every public error list (`StepsError`,
  `EncodeError`, `ProfileError`, `AnswerError`, `StatusError`, `NotificationError`,
  `TimeError`, `ReadError`, `NotReady`, `PatchIdError`, `ApplyError`, `HandoverError`). A new variant does not build until it
  has a case. Also here: the rules of the dose types (every value under zero is refused,
  negative zero is zero, 0.075 U is 1 step, a zero temporary basal is built), that a pump limit
  of 0 is refused and that its top has no bound, that an answer of another command is refused,
  that a refusal of the pump with any one bit flipped gives no message, that an answer that is
  not all there gives no message, the patch id of the activate answer, and that a command and
  its packets cannot be cloned.
- `tests/hand_vectors.rs`: two synthetic answers built in the test from chosen values, with
  checksums computed by `crc8`: a get record answer in four packets and an authorize answer in
  one. They have the shape of the two answers of the Kotlin test `ReadDataPacketTest` and the
  names of its tests, and they are cut and joined the same way, but their bytes are not the
  bytes of the Kotlin test. The three-packet vector of `WriteCommandPacketsTest` is in the
  unit tests of `src/write.rs`. Its one-packet vector and the two tests of `CryptTest` are not
  copied; the shared vector file covers these paths with synthetic numbers.
- `tests/state.rs`: the main rules of the pump state, the handover and the link in plain
  words (a new state, the "primed" rule, a refused status, a patch id of 4 bytes, the most
  effects of one status, a new patch, a handover that is taken whole or not at all, a last
  bolus amount that is refused, the offset of the answer of set time zone, the limit of a
  stored profile, the counter of a link).
- `tests/limits.rs`: the limits and errors of the read side, and a run over random packets
  that must not panic.
- `src/write.rs` (unit tests): the `write` lines of P1 and the limits of the packet cutter,
  with commands made from raw bytes. That constructor exists in test builds only.
- `tests/no_panic.rs`: every reader gets any bytes, messages cut at every length, every field
  mask and every record type; `ReadData::message` gets any packets; every conversion and every
  builder gets the edge values of its input types, and every command that is built goes
  through the packet cutter. The pump state gets any bytes through every reader and every
  update, with any time, any minute of the day and any handover; the rate reader of a profile
  gets every count byte at every length. No call may panic.
- `src/command.rs` (unit test): a message of 0 to 5 bytes is too short for every kind of
  reader. A message can be made from raw bytes in test builds of the crate only.
- `src/lib.rs`: the three tables checked in a second way (the CRC table from its polynomial,
  the two S-boxes against each other).

## Build and test

```sh
~/.cargo/bin/cargo test --manifest-path rust/aimi-ml/Cargo.toml --locked -p medtrum-core
~/.cargo/bin/cargo clippy --manifest-path rust/aimi-ml/Cargo.toml --locked -p medtrum-core --all-targets -- -D warnings
~/.cargo/bin/cargo build --manifest-path rust/aimi-ml/Cargo.toml --locked --release -p medtrum-core --target thumbv8m.main-none-eabi
```

`.github/workflows/rust-ci.yml` runs the tests, clippy, and the build for the three watch
targets.
