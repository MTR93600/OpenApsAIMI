# Omnipod 5 on Kotlin Multiplatform: port plan onto `dashctl`

Branch `kmp-aimi-o5`. Source of the port: upstream branch `milos/o5` (AAPS Omnipod 5 driver by
MilosKozak, olorinmaia, nl-ruud and other contributors, itself ported from OmnipodKit by
loopandlearn). Base for every upstream diff below: `git merge-base milos/o5 milos/dev`.

This is a plan. Nothing in it is implemented yet. Nothing in it "works": a step is done when its
tests pass on the JVM and on the iOS simulator, and the owner has reviewed it.

## 0. Owner decisions (2026-12-02)

- **Q1 = B.** One KMP driver (`dashctl` + `o5ctl`) for Android AND iOS. An Android `BleCentral`
  comes in a later piece of work. Every platform part stays behind a seam, with the iOS
  implementation now and a place for the Android one. Where this plan says "under Q1 = A", read B.
- **Q2.** Keep porting from the pinned upstream commit (`milos/o5` `b6aedf874b`), catch up later.
- **Q3.** Use the `dashctl` Dash dose recovery if it covers every upstream O5 recovery case, proven
  by one test per upstream case; otherwise adapt it and say what changed (step 7).
- **Q4 = yes.** For every pod: the 2-byte length is `(b0 shl 8) or b1`, and the message type is read
  from flag byte 2. Done in step 2, with tests.
- **Q7.** Later; credit by handle only.

Step 2 notes (what differs from the text below):
- PAIR_STATUS (0x08) is a constant (`BleCommandType.PAIR_STATUS_VALUE`), not an enum value, and only
  the O5 profile skips it: as an enum value it would change how a Dash link parses 0x08 (Q5).
- The O5 DATA characteristic and notify-or-indicate (`BleIOTest` upstream) stay in step 4.
- The O5 pairing runs over a real `MessageIO` in `o5ctl` commonTest (`O5PacketPod`, a packet-level
  pod in front of the step 1 fake pod), not behind `FakeDashPodCentral`, which needs the O5 DATA
  characteristic of step 4.
- The step 1 copy `O5StringLengthPrefixEncoding` is gone: after Q4 the `dashctl` parser reads the
  same lengths.

Step 3 notes (what differs from the text below):
- No `ActivationProgress.AID_SETUP`. `DashPodStateCodec` stores the activation progress by its
  ordinal, so a value in the middle would read every stored Dash state one step wrong. The O5 part of
  the state (`DashO5State`: controller id, pod id, next pod id, `aidSetupDone`) is added at the end of
  the codec bytes behind a new flag bit, so a Dash state keeps its bytes. `aidSetupDone` gives the
  same order as upstream (after GetVersion, before SetUniqueId).
- `O5IdRotation` moved from `o5ctl` to `dashctl` (`comm/`): the reset of the pod state needs it, as
  upstream `O5PodStateManager.reset`. Pod id choice and reset follow upstream `pairNewPod` and `reset`
  (`DashPodStateManager.o5PodIdForPairing`, `startO5Pairing`).
- After an O5 pairing the command sequence starts at the message counter of the pairing, as upstream
  (`msgSequenceNumber = pairResult.msgSeq`). Dash is unchanged.
- The activation is `dashctl` `DashActivation` with an optional `DashO5ActivationSteps`; `o5ctl`
  gives `O5ActivationSteps` (AID setup batch, O5 expiration alerts) and `o5Activation(...)`. One
  deliberate difference, fail closed: an O5 pod with no prime values from SetUniqueId stops; the
  fixed Dash values are never used for O5.
- Status pages 1 and 5 are parsed (`PodInfoTriggeredAlertsResponse`, `PodInfoActivationTimeResponse`);
  their values are not stored in the pod state yet (upstream uses them for the overview, step 7).
- `O5Protocol.kt` (`O5_FIXED_NONCE`) is not ported: it is `DashActivation.NONCE`, same value.
- Not ported here, for step 4 or 7: upstream "a pod that is paired but took no command yet is paired
  again" (`O5PodActivation.initializePod`), the activation-running mark of the plugin, and the
  upstream automatic DST handling of the plugin.

### Q3 verdict (step 3)

The `dashctl` recovery (one open command in the pod state, decided by the sequence and delivery
status of a later status read, the last bolus, the `PumpSync` recorder) covers the dose recovery
cases of upstream `O5DoseRecoveryTest`, after three changes to it. Each case has one test in
`dashctl` iosTest `O5DoseRecoveryCasesTest` (named `milos o5 <case>`), on the real iOS driver against
the simulated pod; all pass on the iOS simulator. The pod there is a Dash pod: the recovery only reads
the sequence of the last programming command and the delivery status, which both pods report the
same way.

The main difference in the mechanism: upstream may send a stop while a bolus is not confirmed, so its
later status can carry the stop's sequence and say nothing about the bolus; upstream then keeps the
dose open. Here nothing that programs the pod is sent while a command is open (a status is read
first), so the sequence in a status always belongs to the last command sent and these cases end in a
decided outcome. When no status can be read, the stop is not sent blind; the bolus is counted at the
asked amount until a status decides it.

Changes made to the Dash mechanism (they apply to Dash too):
1. `IosDashPump` bolus wait: a status whose delivery status is UNKNOWN or PRIMING counts as no status.
   Before, the wait ended the bolus with the pulses that status reported left, so a bolus the pod
   still gave could be counted too low (upstream `deliveredBolusPulses` refuses it the same way).
2. `DashPumpSyncRecorder`: an outcome whose `PumpSync` write threw is kept (in memory) and written
   again before the next command, the next outcome, and after each command and status read
   (`IosDashPluginPump.afterCommand`), with the bolus or temp basal type of its call. Before, it was
   logged and lost, and the check after the command then stopped a low temp basal on the pod because
   AAPS did not know it.
3. `DashPodStateManager.resolveActiveCommand`: a BASAL_PROGRAM or RESUME_DELIVERY decided SUCCESS also
   stores the phone time zone at the command time (the program set the pod clock when sent). Before,
   only a program whose answer was read did, so a program decided late left the old time zone.

| Upstream case | Upstream handling | Here | Test |
|---|---|---|---|
| lost temp response restores original type and delivery once | pending temp confirmed by sequence, recorded once with its saved type | open TEMP_BASAL decided SUCCESS by sequence; a temp below the schedule is written then, once, at the send time, with the type kept for the open command | `milos o5 lost temp response restores original type and delivery once` |
| accepted expired temp is recorded without a running temp | recorded at its start, no active temp | same: record at the send time, `tempBasalActive()` false | `milos o5 accepted expired temp is recorded without a running temp` |
| lost profile response restores exact program and ends suspension once | program and time zone restored, suspend ended once | program of the command stored, suspend stopped once; time zone stored (change 3) | `milos o5 lost profile response restores exact program and ends suspension once` |
| old active basal does not confirm a rejected new profile | DENIED, old program kept, no stop record | DENIED by sequence (a running basal is no evidence for a program), old program kept, no stop record | `milos o5 old active basal does not confirm a rejected new profile` |
| old active basal alone leaves a profile with no acceptance evidence pending | stays pending | stays open with no status; nothing new is sent | `milos o5 old active basal alone leaves a profile with no acceptance evidence pending` |
| rejected temp does not create a delivery record | no temp record | DENIED; a temp below the schedule is never written | `milos o5 rejected temp does not create a delivery record` |
| cancel sequence alone cannot settle an unaccepted bolus or zero its record | stays pending, never 0 U, next bolus refused | no stop is sent while the bolus is open and no status can be read; record stays at the asked amount; next bolus refused | `milos o5 cancel sequence alone cannot settle an unaccepted bolus or zero its record` |
| older pending bolus without saved cancel intent cannot be rejected from another sequence | stays pending | cannot happen: nothing else is sent while the bolus is open, so another sequence means "not taken": DENIED, record 0 U | `milos o5 older pending bolus without saved cancel intent cannot be rejected from another sequence` |
| accepted bolus survives a later cancel sequence and accounts partial delivery once | partial delivery counted once | the open stop is decided SUCCESS, the bolus ends at asked - left, the record is corrected once | `milos o5 accepted bolus survives a later cancel sequence and accounts partial delivery once` |
| a running accepted bolus cannot be finalized from its remaining pulses | not finalized | last bolus not ended while it runs, no correction | `milos o5 a running accepted bolus cannot be finalized from its remaining pulses` |
| saved acceptance cannot finalize from an unrelated inactive status | stays pending (record stays at the asked amount) | no bolus running and 0 left: ended with all of it given; same insulin counted, nothing blocked | `milos o5 saved acceptance cannot finalize from an unrelated inactive status` |
| unknown delivery status cannot finalize or account a requested bolus | not finalized | not ended, counted at the asked amount (change 1) | `milos o5 unknown delivery status cannot finalize or account a requested bolus` |
| failed finalization retains accounted progress and retry adds no pulses | pending kept, retry adds nothing | correction kept and written again once (change 2) | `milos o5 failed finalization retains accounted progress and retry adds no pulses` |
| normal response saves acceptance before cancellation with lost stop responses (NORMAL, SMB) | acceptance saved, partial counted, never 0 U | bolus SUCCESS from its answer, lost stop decided later, partial counted with the type kept | `milos o5 normal response saves acceptance before cancellation with lost stop responses NORMAL` and `... SMB` |
| successful write without response keeps SMB unknown rather than accepted | unknown, SMB notice, later status decides | open, SMB notice, decided by the later status | `milos o5 successful write without response keeps SMB unknown rather than accepted` |
| cancel requested during lost program response sends a stop but does not invent acceptance | stop sent at once, no acceptance invented | a status decides the bolus first, then the stop goes; never 0 U | `milos o5 cancel requested during lost program response sends a stop but does not invent acceptance` |
| normal temp and profile responses use the same confirmation state | both confirmed by their answers | the same | `milos o5 normal temp and profile responses use the same confirmation state` |
| failed accounting leaves accepted temp pending until it can be saved | pending kept until written | written again before the checks, with its type (change 2) | `milos o5 failed accounting leaves accepted temp pending until it can be saved`, `a failed write of a late SUCCESS is written again before the checks with the type of its call` |
| restart after accepted bolus and lost stop response keeps partial accounting once | partial counted once after a restart | open stop and bolus are in the stored state; decided after the restart, corrected once | `milos o5 restart after accepted bolus and lost stop response keeps partial accounting once` |
| estimated delivery stays unconfirmed when final status cannot be read | outcome unknown, not finalized | asked amount reported (as Android), bolus not ended, never sent again | `milos o5 estimated delivery stays unconfirmed when final status cannot be read` |
| cancellation stops the estimate and confirms the partial delivery | partial from the stop answer, no status read | the same | `milos o5 cancellation stops the estimate and confirms the partial delivery` |
| bolus cancellation returns while the dose lock is held and sends a stop command | stop returns at once, the bolus sends the stop | the same (the stop only sets a flag) | `milos o5 bolus cancellation returns while the dose lock is held and sends a stop command` |

Upstream tests in `O5DoseRecoveryTest` that are not dose recovery, left to step 7 with the plugin:
the dose lock tests (status read waits for the lock, hung command, BLE callback dead lock, queued
basal correction; here one command lock, `IosDashPluginPumpTest` "the basal correction check and
cooldown wait for the command lock"), the bolus progress tests (UI), the basal correction timing
(here `IosDashPluginPumpTest` "the basal correction is one 0_05 U bolus ..."), and the 8 automatic
time change tests (Dash iOS has no automatic DST handling: `canHandleDST` false; to decide in step 7).

One known gap, not changed: the type of an open bolus or temp basal is kept in memory only. After an
app restart a temp basal below the schedule decided late is written as NORMAL (upstream
`PersistedO5PodStateManagerTest` keeps its type). The amount and time are right. Fixing it needs the
type in the stored open command (a codec change); owner to decide.

Steps 4 and 5 notes (iOS first; what differs from the text below):
- `dashctl`: `PodProfile` gets the DATA characteristic (`CharacteristicType.DATA_O5`), notify or
  indicate by the property (O5 only; Dash always indicates as before, and CoreBluetooth picks by itself
  anyway), the scan filter and a minimum write length. `DashBleLink`, `DashPodConnection`,
  `DashHeldConnection` and `IosDashBleHost` take the profile and a HELLO controller id. The fault watch
  scan stays Dash only (O5 has no known fault advertisement).
- Risk R6: `BleCentral.maximumWriteValueLength` (new, default null) is
  `CBPeripheral.maximumWriteValueLength(for: .withoutResponse)` on iOS. Since 2026-12-03 a smaller
  value is only logged, as upstream does: the commands are written with response, so the platform
  splits a longer write itself. (Before, such a link was refused at set up.)
- The O5 scan is `DashPodScanner.scanForNewPod(profile)`, with `PodAdvertisement` (port of upstream,
  UUIDs as text). `O5PairingCoordinator` is not ported as a class: its rules are `O5PodLink`.
- `O5PodLink` (o5ctl) is the O5 side of a new seam in `dashctl`, `PodSessionRules`: `IosDashPump` takes
  one (null = Dash, unchanged) and then pairs with `O5LTKExchanger`, uses `Ids.forController` and signs.
  The pump is not built with it yet (plugin, step 7). `O5Radio` is the radio host seam; `IosO5Radio` is
  `IosDashBleHost` with the O5 profile and its own restore identifier
  (`BleRestoreIdentifier.OMNIPOD_5`). An Android radio implements `O5Radio` later (Q1 = B).
- Step 5: `O5RegistrationStore` on a seam `O5RegistrationVault`; iOS `IosKeychainO5RegistrationVault`.
  No Android vault yet (documented on the interface). Deliberate difference, fail closed: a stored text
  that cannot be read now is never written over (upstream reads it as empty and overwrites).
- The certificate screens are Compose MP in o5ctl (Compose plugins and `:core:ui` are added now, not in
  step 7; strings in `src/androidMain/res/values/strings.xml`, generated `O5Strings`). One screen for
  paste, file and the web page; the iOS web page is `O5CertificateWebView` (WKWebView, the bridge rules
  in `O5CertificateBridge`). Not wired into the app yet.

Steps 6 and 7 notes (iOS first; what differs from the text below):
- Step 6: `PumpType.OMNIPOD_5`, `Sources.Omnipod5`, `UserEntry.Sources.Omnipod5`,
  `InterfaceIDs.PumpType.OMNIPOD_5`, the two converters and the user entry icon and colour, the same
  values and places as upstream. No preference key and no root graph accessor was added, so
  `prefs-schema.txt` and `GraphScopeStabilityTest` are unchanged. `ExternalOptions.EMULATE_OMNIPOD_*`
  is left for step 8 (emulator). The pod history is `DashPodHistory` with its own store
  (`IosDashHistoryStore(key = "app.aaps.pump.omnipod.o5.history")`); upstream `O5HistoryTest` and
  `ConvertersTest` test Room, so each case is mapped onto the shared history (`O5PodHistoryTest`).
- Step 7 is the shortest path to a pod on the iPhone, not the full port of `O5PumpPlugin`:
  - `dashctl` iOS plugin code is shared: `DashFamilyDriverHost` (was the body of `IosDashDriverHost`)
    and `DashFamilyIosPlugin` (was the body of `IosOmnipodDashPlugin`). Both Dash classes are now thin
    subclasses with the same Metro keys; Dash behaviour is unchanged (default of every new parameter).
  - New parameters, Dash by default: the pump type in `IosDashPump`, `IosDashPluginPump`,
    `DashPluginRules`, `DashPumpSyncRecorder`; the serial while no pod is paired (O5: upstream
    `O5-unpaired`); the user entry source of `DashWizardAppHost`; extra management screens of
    `DashOverviewContent` (`DashExtraScreen`, O5: "Certificates").
  - `PodSessionRules` gets `helloControllerId`, `activationSteps` (the AID setup batch on the pump
    session, O5 expiration alerts), `usesO5BolusFormat` (upstream `O5PumpPlugin`: every bolus with
    `setO5BolusInfo(0, units)` and a fixed pulse interval of 16 eighths of a second) and
    `alertConfigurations` (upstream `O5PumpPlugin.updateAlertConfiguration`: a changed alert setting
    sends `buildO5ExpirationAlerts` + the low reservoir alert, not the four Dash alerts).
  - `o5ctl` iosMain: `IosOmnipod5Plugin` (Metro key 1085 as upstream), `IosO5DriverHost`
    (`O5PodLink`, `PumpType.OMNIPOD_5`), `IosO5Platform` / `CoreBluetoothO5Platform` (own Keychain
    service `app.aaps.pump.omnipod.o5`, own history key, `IosO5Radio`). The certificates are read
    from the Keychain when the plugin starts.
  - The queue rules, notices, status checker and dose recovery are the iOS Dash ones (Q3). The O5
    plugin is `OmnipodDash` (marker) so the setup wizard lets the user pass with no pod; upstream is
    not. A certificate cannot be removed while a pod is paired (upstream: once activation is complete).
  - Done on 2026-12-03 (`PodSessionRules.pairsAgainBeforeFirstCommand`, O5 only): a paired pod that
    took no command is paired again at the start of part 1, and a failed pairing is tried once more
    after 3 s, as upstream `initializePod` and `pairNewPod`.
  - Not done: automatic DST, page 1 and page 5 values in the overview, O5-specific wizard texts, the Android
    side (Q1 = B, later).

---

## 1. What we checked (facts, re-checked on the branch, not taken from the summary)

### 1.1 Upstream `pump/omnipod/omnipod5`

- 55 main files, about 9 000 lines with tests (main code about 7 000). Biggest pieces:
  `O5PumpPlugin` (about 2 170 lines), `O5PodStateManager` + `PersistedO5PodStateManager` (about
  1 300), `O5LTKExchanger` (about 420), `O5CertificateStore` (about 320), `O5PodActivation`
  (about 310).
- O5 runs as a manual pod, like Dash: bolus, temp basal, basal program. The pod's own automated
  mode is never switched on. `O5AidSetupCommands` still sends the AID setup data the pod needs
  before activation (fixed values, only the UTC time is real).
- Upstream also changed `pump/omnipod/common` (49 main files, +1 517 / -236 lines) and
  `pump/omnipod/dash`, and added the Android pod emulator `pump/omnipod/emulator`, which already
  has an O5 pod side (`o5Pairing`, a pod key exchange, `ENCRYPTED_SIGNED` commands).
- Upstream core changes O5 needs: `PumpType.OMNIPOD_5`, `Sources.Omnipod5`,
  `UserEntry.Sources.Omnipod5`, `InterfaceIDs.PumpType.OMNIPOD_5`, the two converters in
  `database/persistence`, and the `EMULATE_OMNIPOD_5` config flag.
- Upstream does NOT ship any real key or certificate. `O5RegistrationData` is a registry filled at
  run time (packed string, JSON, or the web page). The upstream tests make their keys at run time.
  We copy no key material. Our tests also make theirs at run time, or use public RFC/NIST vectors.
- The upstream branch still moves: last commit 2026-12-01, 158 commits since the merge base.

### 1.2 Our `pump/omnipod/dashctl`

- A KMP module: `android`, `iosArm64`, `iosSimulatorArm64`, `jvm`, plus a hand-wired
  `jvmSharedMain`. It has the full Dash stack in commonMain: packets, `MessageIO`, `Session`,
  `SessionEstablisher`, `LTKExchanger`, commands and responses, `DashPodStateManager`,
  `DashActivation`, `DashBolusWait`, `DashPodHistory`, the Compose Multiplatform screens. The iOS
  plugin, pump, keychain store and history store are in iosMain. A test-only module
  `:pump:omnipod:dashctl:emulator` has the simulated pod (`FakeDashPod`, `FakeDashPodCentral`,
  `HeldPodCentral`).
- **The Android app does not use `dashctl`.** Its build file says so, and there is no Android
  `BleCentral` in the repo: the only one is `CoreBluetoothCentral` (iOS). Android Dash runs on
  `pump/omnipod/common` + `pump/omnipod/dash`. So today "built on dashctl" means "runs on iOS".
- Crypto seams in `dashctl` (`CryptoSeams.kt`): `AesCcmCipher`, `AesCmac`, `AesEcbBlockCipher`,
  `X25519Dh`, `SecureRandomBytes`. No P-256.
- `dashctl.Session` already checks that the pod answer has the sequence number of the command
  plus one and the same unique id (`checkAnswerBelongsToLastCommand`). Upstream O5 added the same
  sequence check, plus a CRC check, for O5 only.
- `dashctl.MessagePacket.parse` reads the message type from flag byte 1, as upstream did before
  O5. Upstream O5 fixed it to read flag byte 2 (where `asByteArray` writes it), for every pod
  type. See open question Q4.

### 1.3 Crypto available for P-256

- `cryptography-kotlin` 0.6.0 is in `gradle/libs.versions.toml` and used by `:core:objects`
  (`IosLinkCrypto`, `JvmLinkCrypto`), which already has `ecdhP256Shared` and
  `ecdsaP256VerifySha256` for both platforms.
- CryptoKit provider (iOS): P-256 key generation, private key from RAW, public key from private
  key (native), ECDH, ECDSA sign and verify in RAW (r || s) or DER format.
- JDK provider (JVM and Android): key generation, ECDH, ECDSA sign and verify work. **Public key
  from private key does not**: the provider needs BouncyCastle classes (`BouncyCastleBridge`) and
  fails without them. Android has no `org.bouncycastle` package. Upstream solved the same problem
  with its own affine point multiply in `P256KeyGenerator.publicFromPrivate` (and avoids
  `BigInteger.TWO`, missing before Android API 33).
- Public key formats differ: upstream O5 uses 64 raw bytes (X || Y, no `0x04`), like CryptoKit's
  `rawRepresentation`. `cryptography-kotlin` `EC.PublicKey.Format.RAW` is the uncompressed 65-byte
  form on the JDK provider. The seam must convert, and a test must pin the size on both platforms.
- SHA-256 on both platforms: `:core:objects` `platformCryptoPrimitives().sha256Bytes`.
- AES-CCM on both platforms: `dashctl` `AesCcmCipher` (SpongyCastle on JVM/Android,
  `IosAesCcmCipher` on iOS), or `:core:objects` `platformLinkCrypto().aesCcmEncrypt`.

---

## 2. Decision: module layout

```
:pump:omnipod:dashctl            (exists)  Dash stack, gets O5 extension points (default = Dash, unchanged)
:pump:omnipod:dashctl:emulator   (exists)  simulated Dash pod, test only
:pump:omnipod:o5ctl              (new)     O5 on top of dashctl: crypto, pairing, AID setup, state, plugin, UI
:pump:omnipod:o5ctl:emulator     (new)     simulated O5 pod, test only (on top of dashctl:emulator)
```

`o5ctl` copies the build setup of `dashctl`: `kmp-test-defaults`, `kotlin("multiplatform")`,
`android.kmp.library`, the same targets, `applyDefaultHierarchyTemplate()`, a hand-wired
`jvmSharedMain` for android + jvm. Metro and Compose plugins are added only in the step that
needs them (step 7), so steps 1 to 6 build fast.

Why a new module and not more code in `dashctl`:
- Dash users get no O5 code, no O5 strings and no O5 crypto in their iOS plugin. O5 can be left
  out of the iOS framework with one line.
- The O5 parts that are not Dash (certificates, P-256, AID setup, id rotation, credential import)
  are about 60 % of upstream. They do not belong in the Dash module.
- The O5 parts that ARE the shared legacy protocol (packet layout, signed messages, session CRC,
  pod type) go into `dashctl` as extension points, exactly where upstream put them into
  `pump/omnipod/common`. With the Dash default, Dash behaviour does not change.

Why not reuse upstream `pump/omnipod/common`: it is an Android library (Android BLE, RxJava,
Room, `java.nio`, `java.security`). That is the reason `dashctl` exists.

### 2.1 Android: owner decision needed (Q1)

`dashctl` has no Android radio, so `o5ctl` cannot run on Android by itself. Two ways:

- **A (recommended).** Android keeps the upstream Android O5 driver: merge `milos/o5` into our
  Android modules when it lands in `dev` (the same way Android Dash stays on
  `pump/omnipod/common`). `o5ctl` still has an Android target, so its commonMain compiles for
  Android and its pure logic (crypto, pairing, AID bytes, lot decode) is checked against the
  upstream Android code with parity vectors (like `AndroidCryptoParityTest` in `dashctl`).
  iOS gets O5 from `o5ctl`. Two runtime stacks, one protocol, parity tests between them.
- **B.** Write an Android `BleCentral` and run both Dash and O5 on Android through
  `dashctl`/`o5ctl`. One stack for both phones, but a new Android BLE layer for an insulin pump,
  never tested on a real pod, and it would move Android Dash too. Much bigger, not in this plan.

Under A, the steps below that say "Android" mean: the Android implementation of a commonMain
seam that the JVM tests need (crypto in `jvmSharedMain`). The Android Keystore cipher and the
Android WebView screen stay in the upstream Android module. Under B they move into
`o5ctl/androidMain`. The plan marks those items.

### 2.2 New inter-module dependencies

| From | To | Why | Step |
|---|---|---|---|
| `:pump:omnipod:o5ctl` | `:pump:omnipod:dashctl` | session, messages, commands, state, plugin | 1 |
| `:pump:omnipod:o5ctl` | `:core:interfaces` | `AAPSLogger`, `AapsLock`, `BleCentral` | 1 |
| `:pump:omnipod:o5ctl` | `:core:objects` | `platformCryptoPrimitives` (SHA-256), `platformLinkCrypto` | 1 |
| `:pump:omnipod:o5ctl` | `:core:data` | `PumpType.OMNIPOD_5`, `Sources.Omnipod5` | 6 |
| `:pump:omnipod:o5ctl` | `:core:ui` | shared pump screens and theme (as `dashctl`) | 7 |
| `:pump:omnipod:o5ctl:emulator` | `:pump:omnipod:o5ctl`, `:pump:omnipod:dashctl:emulator` | simulated O5 pod | 8 (a small pod side in step 1 tests) |
| `:ios:shell` | `:pump:omnipod:o5ctl` | the iOS app links the O5 plugin | 7 |
| `o5ctl` commonTest | `:pump:omnipod:o5ctl:emulator` | end-to-end tests | 8 |

External libraries (allowed by the project rules): `libs.cryptography.core` and
`libs.cryptography.provider.optimal` for `o5ctl` (step 1). `kotlinx.serialization` only if step 5
needs JSON (to decide in that step; upstream uses Gson and `org.json`).

No new dependency into `dashctl`, `:core:*` or the Android app, except the enum values of step 6.

---

## 3. Extension points `dashctl` needs (default keeps Dash as it is)

Each row is an upstream change in `pump/omnipod/common` and where it lands in `dashctl`.

| Upstream change (symbol) | Needed for O5 | In `dashctl` |
|---|---|---|
| `CommandSigner` (new interface) | yes | `comm/pair/CommandSigner` (step 1, used by `O5CertificateStore`) |
| `MessageType.ENCRYPTED_SIGNED`, `MessagePacket.signatureData`, tag size for type 4 | yes | `comm/message` (step 2) |
| `MessagePacket.parse` reads type from flag byte 2 | yes for O5 | step 2, O5 only unless Q4 says "everywhere" |
| `BlePacketLayout` (20 vs 244 bytes, no padding on O5), `PayloadSplitter`/`PayloadJoiner`/`BlePacket` take a layout | yes | `comm/packet` (step 2) |
| `MessageIO`: no RTS/CTS for O5, longer read timeout | yes | `comm/message/MessageIO` (step 2) |
| `CmdBleIO.hello(controllerId)`, skip a `PAIR_STATUS` packet while waiting | yes | `comm/io/CmdBleIO` (step 2) |
| `CharacteristicType.DATA_O5`, `ServiceDiscoverer` picks the DATA characteristic by pod type, notify or indicate | yes | `comm/io/DashBleLink.prepare` (step 4) |
| `Session`: sign the 6 insulin/deactivate command types, response CRC check (O5 only), `CommandReceiveError` keeps the pod reply (NAK, O5 alarm), `sendAidSetupCommand` | yes | `comm/session/Session` (step 2) |
| `Ids.forController(myId, podId)` | yes | `comm/Ids` (step 2) |
| `PodType`, `BluetoothServiceUuids` | yes | `pod/definition` (step 2) |
| `ProgramBolusCommand` O5 bolus info (meal / correction tenth pulses, length 20) | yes | `pod/command` (step 3) |
| `ActivationProgress.AID_SETUP` | yes | `pod/definition` (step 3) |
| `PodInfoTriggeredAlertsResponse`, `PodInfoActivationTimeResponse`, `ResponseUtil` pages 1 and activation time | yes (O5 imports them) | `pod/response` (step 3) |
| Pulse log responses, `PulseLogEntry`, `OmnipodTimeChange`, `BasalProgram` JSON rename, `ProgramBasalUtil` slot index, Dash plugin changes | not for O5 | listed in Q5, not part of this port |

How the extension is passed: one small value object in `dashctl` commonMain, a "pod profile"
(packet layout, DATA characteristic UUID, RTS/CTS on or off, read timeout, type-from-flag-2, CRC
check on or off, hello id), with `DASH` as the default everywhere. `Session` gets an optional
`CommandSigner` (null = Dash). This is the same shape as upstream (`podType` default `DASH`,
`commandSigner` default null), so the diff stays easy to compare.

Rule for every `dashctl` change: all existing `dashctl` tests stay green with no edit, and each
change gets a test that shows the Dash bytes are the same as before.

---

## 4. Classification of every upstream O5 file

C = pure logic, commonMain. S = platform seam: interface in commonMain, implementation per
platform. A = Android-only glue, not ported (iOS gets its own glue). R = rewritten on a `dashctl`
part that already does the job.

| Upstream file | Kind | Target in `o5ctl` | Step |
|---|---|---|---|
| `pod/util/P256KeyGenerator` | S | `crypto/P256Crypto` (+ `jvmSharedMain`, `iosMain`) | 1 |
| `pod/util/P256Codec` | C (no `BigInteger`) | `crypto/P256Codec` | 1 |
| `comm/pair/O5CertificateStore` | C | `comm/pair/O5CertificateStore` | 1 |
| `comm/pair/O5RegistrationData` | C (no `ServiceLoader`, see 6.1) | `comm/pair/O5RegistrationData` | 1 |
| `comm/pair/O5KeyExchange` | C | `comm/pair/O5KeyExchange` | 1 |
| `comm/pair/O5LTKExchanger` | C | `comm/pair/O5LTKExchanger` | 1 |
| `comm/O5IdRotation` | C | `comm/O5IdRotation` | 2 |
| `pod/definition/O5Protocol` | C | `pod/definition/O5Protocol` | 3 |
| `pod/command/aid/O5AidSetupCommands` | C (clock passed in) | `pod/command/aid/O5AidSetupCommands` | 3 |
| `pod/util/O5AlertConfigBuilder` | C (`kotlinx-datetime`) | `pod/util/O5AlertConfigBuilder` | 3 |
| `pod/util/LotDecode` | C (`kotlinx-datetime` for the day of year) | `pod/util/LotDecode` | 3 |
| `pod/state/O5PodStateManager`, `...Extensions`, `PersistedO5PodStateManager` | C, R | O5 fields on top of `DashPodStateManager` (Q3) | 3 |
| `O5PodActivation` | C, R | `driver/O5Activation` on the `DashActivation` pattern | 3 |
| `pod/util/PodAdvertisement` | C | O5 branch in `dashctl` `DashPodScanner` / `DashAdvertisement` | 4 |
| `pod/util/PodTypeAwarePodScanner` | A, R | `dashctl` `DashPodScanner` with a pod type | 4 |
| `comm/O5Radio` | S | `comm/O5Radio` (iOS: `BleCentral`; tests: emulator) | 4 |
| `comm/O5BleManager`, `O5BleManagerImpl` | C, R | `comm/O5PodLink` on `DashPodConnection` / `DashHeldConnection` | 4 |
| `comm/O5PairingCoordinator` | C | `comm/O5Pairing` | 4 |
| `comm/legacy/O5BleConnectionFactory`, `legacy/session/O5Connection` | A | replaced by `DashBleLink` + O5 profile; MTU: see risk R6 | 4 |
| `pod/security/SecureO5RegistrationStorage` | C | `store/O5RegistrationStore` | 5 |
| `pod/security/AndroidKeystoreAesCipher` (+ `O5RegistrationCipher`) | S | iOS Keychain in `iosMain`; Android only under Q1 = B | 5 |
| `keys/O5IntentKey`, `keys/O5StringNonPreferenceKey` | C | `keys/` | 5 |
| `ui/O5CredentialImportViewModel` | C | `ui/O5CredentialImportModel` (no `org.json`) | 5 |
| `ui/O5CredentialWebViewScreen` | S | `ui/O5CertificatePage` expect; `iosMain` WKWebView; Android only under B | 5 |
| `ui/O5CredentialManualImportScreen`, `O5CredentialListScreen`, `O5CertificateStoreScreen`, `O5CredentialImportWebViewScreen` | C (Compose MP) | `ui/` | 5 |
| `history/O5History`, `HistoryMapper` | C, R | on `dashctl` `DashPodHistory` and its codec | 6 |
| `history/database/*` (Room) | A, R | `iosMain` store, like `IosDashHistoryStore` | 6 |
| `O5PumpPlugin` | C + A | rules in commonMain, plugin in `iosMain` on the `IosOmnipodDashPlugin` / `IosDashPump` pattern | 7 |
| `queue/command/CommandPairNewPod` | C | `queue/command/` (as `DashCustomCommands`) | 7 |
| `ui/compose/O5OverviewViewModel`, `O5PodHistoryViewModel`, `OmnipodO5ComposeContent`, `PodFaultText` | C (Compose MP) | `ui/` on `DashOverview` | 7 |
| `ui/wizard/compose/O5OmnipodWizardViewModel` | C (Compose MP) | `ui/` on `DashPodWizardModel` | 7 |
| `util/I8n`, `res/values/strings.xml` | C | `src/androidMain/res/values/strings.xml` + generated `O5Strings` (as `DashStrings`) | 5 to 7 |
| `di/O5Accessors`, `di/O5HistoryBindings`, `di/O5RadioBindings` | A | Metro contributions in `iosMain` (as `IosOmnipodDashPlugin`) | 7 |
| `AndroidManifest.xml`, `proguard-rules.pro`, `consumer-rules.pro` | A | not ported | - |

Upstream tests: the pure ones go to `commonTest` (run on the JVM and on the iOS simulator). The
Mockito ones are rewritten with fakes (no Mockito in commonTest), keeping the same cases. Device
tests (`AndroidKeystoreAesCipherTest`) are not ported.

---

## 5. Steps

Every step ends with all of these green, run one after the other, never two gradle builds at
once, output to a log file and grepped (`^e: |BUILD FAILED|BUILD SUCCESSFUL|FAILED`):

```
./gradlew -p <worktree> --no-daemon :pump:omnipod:o5ctl:jvmTest :pump:omnipod:o5ctl:iosSimulatorArm64Test
./gradlew -p <worktree> --no-daemon :pump:omnipod:dashctl:jvmTest :pump:omnipod:dashctl:iosSimulatorArm64Test
./gradlew -p <worktree> --no-daemon :pump:omnipod:o5ctl:compileAndroidMain
```

From step 7 on, also `:ios:shell:iosSimulatorArm64Test` and an `xcodebuild` of the app (a static
framework hides undefined symbols until the app links). Before any merge: the full CI suite from
`.github/workflows/unit-tests.yml` with `--continue`.

Each step is one or more commits. Each commit is reviewed before the next step starts.

### Step 1. P-256 seam and the pairing crypto (no BLE)

Goal: everything O5 needs to pair, as pure code, proven equal on both platforms.

1. **P-256 seam** (`crypto/P256Crypto`): `generatePrivateKey()` (32 bytes),
   `publicFromPrivate(private)` (64 raw bytes), `computeSharedSecret(private, public64)` (32
   bytes, the X coordinate, no hash), `signRaw(private, data)` (64 bytes r || s, ECDSA SHA-256),
   `verifyRaw(public64, data, signature64)`. `expect fun platformP256Crypto(): P256Crypto`.
   - iOS: `cryptography-kotlin` CryptoKit provider for all five.
   - JVM and Android (`jvmSharedMain`): `cryptography-kotlin` JDK provider for key generation,
     ECDH, sign and verify. `publicFromPrivate` is the upstream `P256KeyGenerator` point multiply,
     kept as it is (it is `jvmSharedMain`, so `BigInteger` is fine there), because the JDK
     provider cannot do it without BouncyCastle. Said in the KDoc.
   - The seam turns the library's 65-byte uncompressed key into the 64 raw bytes upstream uses,
     and back.
2. **`P256Codec`** (commonMain): raw/uncompressed conversion, DER <-> raw signature (port of
   `O5CertificateStore.derSignatureToRaw` / `rawSignatureToDer` and the DER length and integer
   helpers) written on bytes, with no `BigInteger`. The byte rules must give exactly what
   `BigInteger.toByteArray()` gives upstream: strip leading zero bytes, add one `0x00` when the
   top bit is set, and a zero value is the single byte `0x00`.
3. **`O5RegistrationData`** (commonMain): the data class, `toJsonMap` / `fromJsonMap`,
   `installPacked` / `toPacked`, and the registry (install, get, remove, source, random pick,
   `isEmpty`). Differences required by KMP, said in the KDoc: `AapsLock` instead of
   `ConcurrentHashMap` + `synchronized`; `kotlin.random.Random`; `kotlin.io.encoding.Base64` set to
   accept missing padding like `java.util.Base64.getDecoder()` (and a test that pins which inputs
   are accepted and refused, the same as upstream); no `ServiceLoader` (see 6.1).
4. **`O5CertificateStore`** (commonMain, implements `dashctl` `CommandSigner`): the key match check
   at start, `signRaw`, `verifySignature` (DER first, then raw 64 bytes, as upstream),
   `extractP256PublicKey` (SPKI header search), `extractSerialNumber` (v3 and v1). Logging stays,
   with `toCommLogHex`-style hex instead of `String.format`.
5. **`O5KeyExchange`** (commonMain): random nonce through `dashctl` `SecureRandomBytes`, keys
   through `P256Crypto`, SHA-256 through `platformCryptoPrimitives().sha256Bytes`. The
   little-endian nonce counter and the 8-byte big-endian length fields are written by hand
   instead of `ByteBuffer`.
6. **`O5LTKExchanger`** (commonMain): the same message order (SP1+SP2, SPS0, SPS1, SPS2.1, SPS2,
   SP0GP0, P0), the same CRCs (`classicCrc16` with its table, `crc16XMODEM`), AES-CCM with an
   8-byte tag through `dashctl` `AesCcmCipher`. It talks to the pod through a small interface
   `MessageChannel` (send one message, read one message) that `dashctl` `MessageIO` implements
   (additive, no change in `MessageIO` behaviour). Upstream takes `MessageIO` and the tests mock
   it; the interface lets commonTest drive it with a fake pod.

Tests (all in commonTest unless said, so they run on the JVM and on the iOS simulator):
- Public vectors: RFC 6979 A.2.5 P-256 key (public key from the private key), the RFC 6979
  SHA-256 signature of "sample" must verify, a NIST CAVS P-256 ECDH vector. Sign then verify on
  each platform; a signature made on the JVM verifies on iOS (fixed vector recorded in the test).
- Size checks: 32 / 64 / 64 bytes on both platforms (this pins the format difference of 1.3).
- `P256Codec`: high bit, leading zeros, r or s of 31 bytes, long-form DER length, malformed input.
  `jvmTest` also checks the byte rules against `BigInteger` on many random signatures.
- Port of upstream `O5CertificateStoreTest`, `O5KeyExchangeTest`, `O5LTKExchangerTest` (Mockito
  replaced by a scripted fake pod built from `P256Crypto` + AES-CCM; certificate DER bytes built by
  a small DER writer in the test, never a real certificate).
- A fixed-key known-answer test for `O5KeyExchange` (fixed private keys and nonces, expected
  `conf` and `ltk` pinned), so a change on one platform shows up on the other.

Done when: the test commands of this section are green and the files below exist. Exact file list
in section 7.

### Step 2. Legacy layer in `dashctl`: signing, id rotation, O5 packets

- `dashctl` changes of section 3 marked step 2: pod profile, `PodType`, `BluetoothServiceUuids`,
  `BlePacketLayout` and the splitter/joiner, `MessageType.ENCRYPTED_SIGNED` and
  `MessagePacket.signatureData`, the type-from-flag-2 parse for O5, `MessageIO` without RTS/CTS
  for O5, `CmdBleIO.hello(controllerId)` and the `PAIR_STATUS` skip, `Ids.forController`,
  `Session` with `CommandSigner` (the 6 signed command types), the O5 response CRC check,
  `CommandReceiveError` with the pod reply, `sendAidSetupCommand`.
- `o5ctl`: `O5IdRotation`.
- Tests: port of upstream `MessagePacketTest`, `BlePacketLayoutTest`, `PayloadSplitterJoinerTest`,
  `SessionResponseCrcTest`, `SessionResponseValidationTest`, `SessionAlarmResponseTest`,
  `SessionSigningTest`, `O5IdRotationTest`, the O5 part of `BleIOTest`. Dash bytes unchanged:
  every existing `dashctl` test green with no edit, plus one test per change that encodes a Dash
  message before and after.
- O5 pairing over a real `MessageIO`: the step 1 fake pod moves behind `FakeDashPodCentral` with
  the O5 profile, so `O5LTKExchanger` runs over packets, not only over `MessageChannel`.

### Step 3. AID setup, protocol, alerts, lot decode, state, activation

- `o5ctl`: `O5Protocol`, `O5AidSetupCommands` (the clock is a parameter, for tests),
  `O5AlertConfigBuilder`, `LotDecode`.
- `dashctl`: `ProgramBolusCommand` O5 bolus info, `ActivationProgress.AID_SETUP`,
  `PodInfoTriggeredAlertsResponse`, `PodInfoActivationTimeResponse`, `ResponseUtil` pages.
- O5 pod state: the fields O5 adds to the Dash state (`controllerId`, `podId`, `nextPodId`, pod
  type, the activation step `AID_SETUP`) on top of `DashPodStateManager`, with a new codec
  version in `DashPodStateCodec` (old states still load, test like `DashPodStateCodecVersionsTest`).
  See Q3 for the choice between this and a port of `O5PodStateManager`.
- `O5Activation`: the order of `O5PodActivation` (pair, AID setup, GetVersion, SetUniqueId,
  alerts, prime, status; then basal program, alerts, cannula, status), built like
  `DashActivation`, each step guarded by the activation progress so a failed part can run again.
- Tests: upstream `O5AidSetupCommandsTest` (byte vectors from a recorded pairing),
  `O5AlertConfigBuilderTest`, `O5PodActivationTest`, the pure parts of
  `InMemoryO5PodStateManagerTest`, `O5PodStateManagerExtensionsTest`, `O5BolusAccountingTest`,
  `PersistedO5PodStateManagerTest` (as codec tests), and `LotDecode` vectors.

### Step 4. Scanner and BLE wiring

- `dashctl` `DashPodScanner` / `DashAdvertisement`: the O5 advertisement (one 128-bit UUID with
  the PDM id, `0xFFFFFFFE` when not paired), from `PodAdvertisement`. Dash parsing unchanged.
- `dashctl` `DashBleLink.prepare`: the DATA characteristic by profile (`...2443` for O5), notify
  or indicate.
- `o5ctl`: `O5Radio`, `O5Pairing` (pick a controller id, scan, connect with hello of that id,
  `O5LTKExchanger`, session), `O5PodLink` (send command, AID setup, record answers) on
  `DashPodConnection` / `DashHeldConnection`.
- iOS: the `BleCentral` wiring copies `IosDashBleHost` and `QueuedBleCentral`. Android: nothing
  under Q1 = A.
- Tests: upstream `O5BleManagerImplTest`, `O5PairingCoordinatorTest`, `O5ConnectionTest` (the
  parts that are not Android GATT), `O5EmulatorLinkTest`, over the fake central.

### Step 5. Credential storage and certificate import

- `o5ctl` commonMain: `O5RegistrationStore` (load all at start, save on import, remove; only
  IMPORTED entries are saved, as upstream), a seam `O5RegistrationVault` (store and read one
  encrypted blob), `O5CredentialImportModel` (JSON or packed string, controller id check, list,
  remove, refuse to remove the credential of the running pod).
- iOS: the vault in the Keychain, like `DashKeychainStateStore`
  (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, never synced to iCloud).
- iOS certificate page: `WKWebView` in a Compose `UIKitView`. A `WKScriptMessageHandler` named
  `aapsKeymanagerBridge`, and a `WKUserScript` injected at document start, main frame only, that
  defines `window.aapsKeymanagerBridge.postMessage(s)` and forwards to
  `window.webkit.messageHandlers.aapsKeymanagerBridge.postMessage(s)`. A message is taken only
  when its frame is the main frame and its security origin is exactly `https` +
  `api.osaid-keymanager.org` (the upstream allowed origin). Only strings are taken. Network errors
  of the main frame are shown as upstream does. The start URL is the upstream string resource.
- Manual import screen (paste a packed string or a JSON `o5keypair`) on both platforms: this is
  the fallback if the page does not work in `WKWebView` (risk R2).
- Android: Keystore cipher and WebView only under Q1 = B.
- Tests: upstream `O5CredentialImportViewModelTest` (with a fake vault), `O5CredentialWebViewClientTest`
  (the origin and frame rules as a pure function), a Keychain codec test in iosTest.

### Step 6. Core enums and pod history

- `:core:data` `PumpType.OMNIPOD_5`, `Sources.Omnipod5`; `:database:impl`
  `UserEntry.Sources.Omnipod5`, `InterfaceIDs.PumpType.OMNIPOD_5`; the two converters in
  `:database:persistence`; `prefs-schema.txt` and `GraphScopeStabilityTest` only if a key or an
  accessor is added. Same values as upstream so a later merge of `dev` does not conflict.
- O5 history on `DashPodHistory` and its codec, an iOS store like `IosDashHistoryStore`.
- Tests: upstream `O5HistoryTest`, `ConvertersTest` (as codec tests); the full CI suite, because
  enum changes reach every module.

### Step 7. Plugin, queue, UI, wizard (iOS)

- Rules in commonMain where `dashctl` has them (`DashPluginRules` pattern), the plugin in
  `iosMain` on the `IosOmnipodDashPlugin` / `IosDashPump` / `DashPumpSyncRecorder` pattern, with
  `PumpType.OMNIPOD_5`, its own Keychain keys and its own history store.
- The pending-dose recovery of upstream (`pendingDoseCommand`, `reconcilePendingDose`, the extra
  status read) against what `IosDashPump` already does (`DashActiveCommand`,
  `DashCommandConfirmation`, untracked bolus): see Q3. Every upstream dose-recovery case of
  `O5DoseRecoveryTest` must have a matching test on our side, passing.
- Compose MP screens: overview, pod history, wizard (activation and deactivation), credential
  screens, with strings in `src/androidMain/res/values/strings.xml` and a generated `O5Strings`.
- `:ios:shell`: add `:pump:omnipod:o5ctl` to the modules and to the framework check, keep
  `:pump:omnipod:o5ctl:emulator` out of the framework.
- Tests: ports of `O5PumpPluginTest`, `O5DoseRecoveryTest`, `O5OverviewViewModelTest`,
  `O5OmnipodWizardViewModelTest`, plus the `dashctl` plugin test set run for O5 where it applies.

### Step 8. Emulator in commonMain and scenario tests

- `:pump:omnipod:o5ctl:emulator`: the O5 pod side of upstream `pump/omnipod/emulator`
  (`OmnipodEmulatorTransport.o5Pairing`, the pod key exchange, `ENCRYPTED_SIGNED` check that the
  signature verifies with the controller public key, AID setup answers) on top of `FakeDashPod`.
- Scenario tests through the real command queue (follow the `pump-emulator-scenarios` skill):
  pairing, AID setup, bolus, temp basal, lost command, lost answer, reload, app restart, on the
  JVM and on the iOS simulator. The `:ios:shell` end-to-end test gets an O5 variant.

---

## 6. Notes on details that are easy to get wrong

### 6.1 `ServiceLoader` and the BUILT_IN source

Upstream looks up `O5RegistrationData.Installer` with `ServiceLoader`. Kotlin/Native has no
`ServiceLoader`, and nothing in our repo provides an installer. We keep the `BUILT_IN` enum value
(it is stored with a credential), and drop the lookup. If the owner wants built-in credentials,
that is a decision about the source of credentials (Q6), not a port detail.

### 6.2 Byte-for-byte rules

- Public keys on the wire are 64 bytes, never 65.
- The signed bytes are the 16-byte header, taken from `asByteArray(forEncryption = false)` (so its
  size field does not count the 8-byte tag), then the ciphertext with its tag. The signature goes
  after the tag and is not counted in the size field. Port `Session.sign` exactly and test it
  with a fixed message.
- O5 packets are not padded to 244 bytes; Dash packets stay padded to 20.
- The response sequence check is "command sequence + 1". `dashctl` already does this for Dash.
- The O5 response CRC check must never run on Dash: Dash pod answers do not match that CRC.

### 6.3 Things that must stay O5-only

The CRC check, the signing, the 244-byte layout, no RTS/CTS, the O5 DATA characteristic, the
`PAIR_STATUS` skip in hello (upstream does it for every pod type: see Q5), the AID setup.

---

## 7. Step 1: exact files and source sets

Package `app.aaps.pump.omnipod.o5ctl` unless said. `src/<set>/kotlin/app/aaps/pump/omnipod/o5ctl/`
is left out of the paths.

New module:

| File | Source set |
|---|---|
| `settings.gradle`: `include ':pump:omnipod:o5ctl'` | - |
| `pump/omnipod/o5ctl/build.gradle.kts` | - |
| `crypto/P256Crypto.kt` (interface + `expect fun platformP256Crypto()`) | commonMain |
| `crypto/P256Codec.kt` | commonMain |
| `comm/pair/O5RegistrationData.kt` | commonMain |
| `comm/pair/O5CertificateStore.kt` | commonMain |
| `comm/pair/O5KeyExchange.kt` | commonMain |
| `comm/pair/O5LTKExchanger.kt` | commonMain |
| `crypto/JvmP256Crypto.kt` (+ `actual fun platformP256Crypto()`) | jvmSharedMain |
| `crypto/IosP256Crypto.kt` (+ `actual fun platformP256Crypto()`) | iosMain |
| `crypto/P256CryptoVectorsTest.kt` | commonTest |
| `crypto/P256CodecTest.kt` | commonTest |
| `comm/pair/O5RegistrationDataTest.kt` | commonTest |
| `comm/pair/O5CertificateStoreTest.kt` | commonTest |
| `comm/pair/O5KeyExchangeTest.kt` | commonTest |
| `comm/pair/O5LTKExchangerTest.kt` | commonTest |
| `comm/pair/FakeO5PairingPod.kt` (scripted pod side for the LTK test) | commonTest |
| `comm/pair/TestDer.kt` (tiny DER writer for test certificates) | commonTest |
| `crypto/JvmP256OracleTest.kt` (JCA and `BigInteger` cross-checks) | jvmTest |

Changes in `dashctl` (package `app.aaps.pump.omnipod.dashctl`):

| File | Source set | Change |
|---|---|---|
| `comm/pair/CommandSigner.kt` | commonMain | new interface, `signRaw(data): ByteArray` |
| `comm/message/MessageChannel.kt` | commonMain | new interface: `sendMessage`, `receiveMessage` |
| `comm/message/MessageIO.kt` | commonMain | `class MessageIO : MessageChannel`, no behaviour change |

---

## 8. Risks

- **R1. Dash on iOS has never run on a real pod.** O5 on iOS inherits all of it (BLE timing,
  reconnects, `CoreBluetooth` queueing). Validate Dash iOS on a real pod before an O5 pod is
  ever paired from iOS.
- **R2. The certificate page in `WKWebView` is untested.** The page may check the browser, use
  storage or cookies differently, or call the bridge in a way the shim does not cover. Manual
  import is the fallback. Test on a phone with a test account before relying on it.
- **R3. Upstream still moves.** Daily commits on `milos/o5`, and the next release changes pump
  alerts. Port from a pinned upstream commit, write that commit in each step's commit message,
  and re-diff before each step.
- **R4. Crypto differences between platforms.** Key format (64 vs 65 bytes), DER vs raw
  signatures, Base64 padding rules. Covered by fixed vectors that run on both platforms.
- **R5. JDK point multiply.** `publicFromPrivate` on JVM/Android is upstream's own affine
  multiply, not constant time. It runs only on the stored registration key at start (a check) and
  in tests, never on the ephemeral pairing key (that comes from the key generator). Same as
  upstream.
- **R6. MTU on iOS.** Android asks for MTU 247; iOS negotiates by itself. If an iPhone gives less
  than 244 bytes of payload per write, O5 packets do not fit. Step 4 must read
  `maximumWriteValueLength` and refuse to pair (with a clear error) below the O5 packet size.
- **R7. Testing without hardware.** Only the emulator. The emulator is written by the same people
  as the driver, so it can share their mistakes. Recorded traffic vectors from upstream tests
  (AID setup, CRC captures) are the only outside check.
- **R8. Safety of dose recovery.** The upstream O5 plugin and our iOS Dash pump recover an unknown
  dose outcome in different ways. Picking one is a dosing decision (Q3).

## 9. Open questions for the owner

- **Q1.** Android: A (keep the upstream Android O5 driver, merged from `dev`, with parity tests)
  or B (an Android `BleCentral`, everything on `dashctl`/`o5ctl`)? The plan assumes A.
- **Q2.** Port now from a pinned commit of `milos/o5`, or wait until O5 is merged into upstream
  `dev`? Steps 1 and 2 are low risk to start now; steps 3 and 7 move most with upstream.
- **Q3.** O5 pod state and dose recovery: extend our `DashPodStateManager` and use the `IosDashPump`
  recovery (already tested against our fake pod), or port `O5PodStateManager` and
  `pendingDoseCommand` as they are upstream? The plan proposes the first, with every upstream
  recovery case as a test.
- **Q4.** `MessagePacket.parse` reads the type from the wrong flag byte. Upstream fixed it for
  Dash too. Fix it in `dashctl` for Dash as well, or keep it O5-only?
- **Q5.** Upstream Dash changes found on the way, not needed for O5: NAK returned as an error,
  `PAIR_STATUS` skip on Dash, pulse log responses, time change handling, `ProgramBasalUtil` slot
  index, `BasalProgram` JSON field rename. Review them for `dashctl` in a separate piece of work?
- **Q6.** Credentials: only user import (web page or paste), as upstream, or anything else? The
  choice of key service and its legitimacy is upstream's; we did not evaluate it.
- **Q7.** Credit: the main author of the upstream O5 commits needs to be credited by GitHub handle.
  Their handle is not in the git history; please confirm it.

## 10. Credit

Each ported file gets one line in its KDoc: "Ported from milos/o5 `<upstream path>`". Upstream
authors are named by GitHub handle only: OmnipodKit by loopandlearn; the AAPS O5 driver by
MilosKozak, olorinmaia, nl-ruud (and the handle of Q7 when confirmed).
