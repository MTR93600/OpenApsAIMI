<!-- Medtrum driver core - MTRDIAB -->
# medtrum-core

The Medtrum pump protocol in Rust, without a session, for the watch
(`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, step M4). These are slices P1 to P4 of the
port of the Kotlin driver in `pump/medtrum`.

`no_std`, no `alloc`, no dependency, no `unsafe`. Fixed buffers only.

**Status: a port that gives the same bytes as the Kotlin code on files of test vectors. It has
never talked to a pump or to a pump emulator. Nothing uses this crate yet.**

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
let (command, expected) = set_bolus(steps)?.into_parts();
// 3. The packet cutter takes the command for good. The command cannot be copied or sent again.
let mut packets = CommandPackets::new(command, sequence);
while let Some(packet) = packets.next_packet() { /* write packet.as_bytes() */ }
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
let answer = expected.decode(message)?;         // refuses the answer of another command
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
  that needs the link object, which is not in this crate yet.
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
  state byte is public in both, because Kotlin keeps it also when the status is refused.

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
- The pump state object: what a status changes (the alarms that are active, the last basal, the
  sequence numbers), and the history of the app.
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

## How it is proven

Four vector files, one copy each in git: `pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt`
to `medtrum_core_p4.txt`.

- The Kotlin test `MedtrumCoreVectorsTest` (`pump/medtrum`, commonTest) builds every line from
  the real Kotlin classes and compares it with the files. It runs on the JVM, in the Android
  host tests and on the iOS simulator.
- The Rust tests `tests/vectors.rs` and `tests/vectors_p2.rs` to `_p4.rs` read the same files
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

Every input is synthetic: fixed edge values, values of a seeded generator, and, in the lines
of kind `fixed` of P3 and P4, messages built from values chosen by hand (the time 2026-01-01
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
  `TimeError`, `ReadError`, `NotReady`, `PatchIdError`). A new variant does not build until it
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
- `tests/limits.rs`: the limits and errors of the read side, and a run over random packets
  that must not panic.
- `src/write.rs` (unit tests): the `write` lines of P1 and the limits of the packet cutter,
  with commands made from raw bytes. That constructor exists in test builds only.
- `tests/no_panic.rs`: every reader gets any bytes, messages cut at every length, every field
  mask and every record type; `ReadData::message` gets any packets; every conversion and every
  builder gets the edge values of its input types, and every command that is built goes
  through the packet cutter. No call may panic.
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
