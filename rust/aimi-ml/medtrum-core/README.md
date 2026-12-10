<!-- Medtrum driver core - MTRDIAB -->
# medtrum-core

The lowest layer of the Medtrum pump protocol in Rust, for the watch
(`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, step M4). This is slice P1 of the port of
the Kotlin driver in `pump/medtrum`.

`no_std`, no `alloc`, no dependency, no `unsafe`. Fixed buffers only.

**Status: a port that gives the same bytes as the Kotlin code on a file of test vectors. It has
never talked to a pump. Nothing uses this crate yet.**

## What is in

| Rust | Kotlin (`pump/medtrum/src/commonMain`) | What it does |
|---|---|---|
| `crc8`, `crc8_update` | `CrcUtils.calcCrc8` | The checksum of every packet. |
| `key_gen` | `Crypt.keyGen` | The key of the authorize command, from the pump serial number. |
| `simple_decrypt` | `Crypt.simpleDecrypt` | A serial number decoded to the number that tells the pump model. |
| `CommandPackets`, `Packet` | `WriteCommandPackets` | One command cut into write packets of at most 20 bytes. |
| `ReadData` | `ReadDataPacket` | The packets of one answer joined, with the checksum and packet index checks. |

## What is not in

- The commands (bolus, basal, time, ...) and the reading of the answers.
- The pump state, the records, the session, the retry rules.
- Bluetooth and any other I/O.
- `Crypt.generateRandomToken`: it needs a random source.
- The few lines of the Kotlin transports that start a new `ReadDataPacket` and give the message
  to the session when `allDataReceived()` is true. They belong to the next slice.

## Sizes

| Constant | Value | Why |
|---|---|---|
| `MAX_PACKET_LEN` | 20 | 4 header bytes + 15 bytes + 1 checksum byte (`WriteCommandPackets`). |
| `MAX_COMMAND_LEN` | 251 | The size byte is `length + 4` and must fit in one byte. |
| `MAX_MESSAGE_LEN` | 255 | The largest size one size byte can tell. |

The Kotlin code has no fixed sizes. Where this crate has a limit that Kotlin does not have, it
gives an error (`WriteError::TooLong`, `ReadError::TooLong`) and changes nothing. With packets of
at most 20 bytes these limits are not reached.

## Same behaviour as Kotlin, also where it surprises

The port copies the Kotlin behaviour bit for bit. Each place where the sign of a Kotlin `Byte`,
`Int` or `Long` matters has a comment that starts with "Kotlin sign". The main ones:

- `simple_decrypt` can give a negative number.
- `key_gen` takes a 64-bit number, and its first rotation is not a 32-bit rotation for an input
  above 32 bits.
- `ReadData::all_data_received` compares with the size byte as a signed byte.
- Where Kotlin throws an exception (a packet too short), this crate gives an error at the same
  place and the message is not changed.

## How it is proven

One vector file, one copy in git:
`pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt`.

- The Kotlin test `MedtrumCoreVectorsTest` (`pump/medtrum`, commonTest) builds every line from
  the real Kotlin code and compares it with the file. It runs on the JVM, in the Android host
  tests and on the iOS simulator.
- The Rust test `tests/vectors.rs` reads the same file and must give the same result on every
  line.
- Both sides also check the number of lines of each kind, so a file cut short fails.

All inputs in the file are synthetic. The format is in the header of the file.

To write the file again after a wanted change of the Kotlin code:

```sh
MEDTRUM_VECTORS_WRITE=1 ./gradlew :pump:medtrum:jvmTest --tests "*MedtrumCoreVectorsTest*" --no-daemon
```

That run fails by design. Run it again without the variable, then run the Rust tests.

Other tests:

- `tests/hand_vectors.rs`: the hand-written vectors of the Kotlin tests
  `WriteCommandPacketsTest` and `ReadDataPacketTest`. The two tests of `CryptTest` are not
  copied; the shared vector file covers `key_gen` and `simple_decrypt` with synthetic numbers.
- `tests/limits.rs`: the limits and errors of this crate, and a run over random packets that
  must not panic.
- `src/lib.rs`: the three tables checked in a second way (the CRC table from its polynomial,
  the two S-boxes against each other).

## Build and test

```sh
~/.cargo/bin/cargo test --manifest-path rust/aimi-ml/Cargo.toml -p medtrum-core
~/.cargo/bin/cargo build --manifest-path rust/aimi-ml/Cargo.toml --release -p medtrum-core --target thumbv8m.main-none-eabi
```

`.github/workflows/rust-ci.yml` runs the tests, clippy, and the build for the three watch
targets.
