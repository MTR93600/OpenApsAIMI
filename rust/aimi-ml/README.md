<!-- Plugin ML AIMI - MTRDIAB -->
# AIMI ML kernel (Rust)

This is the Rust kernel of the Plugin ML AIMI. It reads model files and runs the model.
It does not decide a dose: the plugin and then the host algorithm put caps on the result,
and with no model, or with a rejected model, the dose is the host's own baseline.

Specs: `docs/aimi-ml-plugin/specifications-plugin-ml-aimi.md` (SPEC 2 section 2 (b), SPEC 3)
and `docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md` (SPEC 6, section 5.3).
Where a spec was not clear, the choice made is written in [SPEC_NOTES.md](SPEC_NOTES.md).

## Crates

| Crate | Kind | What it holds |
|---|---|---|
| `aimi-ml-core` | `no_std` + `alloc` library | Model format reader and validator (SPEC 3), f32 forward pass, z-score, SplitMix64, CRC-32C, the feature registry (`aimi-smb-core-v1` and `aimi-uam-v1` of SPEC 7), the head mode (RESIDUAL / VALUE), a model writer. No I/O, no clock, no threads. |
| `aimi-ml-train` | `std` library | Training pipeline (SPEC 2 section 1, lot L8) for both head modes: corpus and configuration buffers, f64 training, journal, one asynchronous run at a time. Its output is a `.aimi` teacher, read back before it is returned. For a VALUE head on `aimi-uam-v1` it also applies the step rules of SPEC 7 (adaptive STEPS block, step penalty, mandatory "more steps, never more dose" gate): `src/steps.rs`, SPEC_NOTES.md points 24 to 26. |
| `aimi-ml-ffi` | `cdylib` + `staticlib` | The C ABI used by the Kotlin shell. The library file is `libaimi_kernel` (SPEC 5 section 1.3.1). C header: `aimi-ml-ffi/include/aimi_ml.h`. |
| `aimi-uam` | `no_std` library, no `alloc`, no dependency | The UAM model the app ships (`modelUAM.tflite`) as a pure function: 18 floats in, 1 float out, with the bits of TensorFlow Lite 2.4.0 on arm64 for the 67 reference vectors and the 8327 truth lines (`plugins/aps/src/tfliteParity`). The Kotlin twin is `UamPureModel` in `plugins/aps`; the phone apps run that twin since 2026-12-09. It also holds the steps from the inputs to the dose (the Kotlin `AimiUamInference`: a non-finite input becomes 0, the output is cut to 4 decimals, never negative, 0 when not finite), proved with the shared file `uam_dose_steps.txt` of the same folder. The model has no upper limit, and a finite input far outside real life gives a raw answer of thousands of units. Such an answer is not believed: a raw answer above 30 U (`UAM_MAX_PLAUSIBLE_ANSWER_U`; exactly 30 U is still accepted) gives the dose 0, the same as a raw answer that is not finite (a sum inside the model past the largest float32: an input near 1e38, for 5 of the 18 inputs). Why 30: no cap of the loop is above 30 U, and real inputs stay below. This bound is a plausibility check, NOT a safety limit; the safety limits are still the caps of the tick, the max SMB and max IOB caps applied after the model. An input that is infinite or not a number is still replaced by 0, and a row where every input is replaced gives the answer of the all-zero row, about 1.24 U, not 0. TensorFlow Lite gave the same large raw answers for large finite inputs and differed only at that overflow, where it cut the sum to the largest float32. No crate depends on it yet, so it is not in `libaimi_kernel`. |
| `medtrum-core` | `no_std` library, no `alloc`, no dependency | Not ML code: the Medtrum pump protocol for the watch, without a session (CRC8, key from the serial number, packet cutting and joining, commands and answers, pump status, history records, pump state, handover, command counter), with the bytes and the state of the Kotlin driver in `pump/medtrum`. See [medtrum-core/README.md](medtrum-core/README.md). It has never talked to a pump, and only the test tool `medtrum-emu` depends on it. |
| `medtrum-emu` | library with `std`, a test tool | Not ML code and not for the watch: a Medtrum patch emulator for tests. A pure state machine that takes the packets a driver writes and a time step, and gives the packets a patch would send, with failure switches (a lost write, a lost answer, a link that drops in an answer, a late answer, a repeated notification, a wrong checksum). It is NOT a patch: every rule is marked `SEEN`, `DRIVER`, `FIELD` (a shape seen in private field logs of real patches, with its count; the logs are not in the repo) or `GUESS`. See [medtrum-emu/README.md](medtrum-emu/README.md). No crate may depend on it, and the build for the watch targets does not name it. |

The model file has the extension **`.aimi`** (SPEC 3 format, SPEC 7 section 3). Training
writes it; at each tick the host calls `aimi_ml_predict_residual` (OpenAPS SMB, RESIDUAL
model) or `aimi_ml_predict_value` (AIMI, VALUE model) with its bytes. Neither call decides a
dose by itself: the host caps the result, and without an active model the host keeps its own
baseline (for AIMI, the `modelUAM.tflite` output).

Dependency rule: `core <- train <- ffi`. The only outside crate is `libm` (approved maths:
`sqrt` and `exp`), pinned in `Cargo.lock`.

## Build and test on the Mac

Rust is installed with rustup in `~/.cargo` (not with Homebrew).

```sh
cd rust/aimi-ml
~/.cargo/bin/cargo test --workspace
~/.cargo/bin/cargo clippy --workspace --all-targets -- -D warnings
# Proof that the core builds without std (Cortex-M33 target, as on the Pebble watch):
~/.cargo/bin/rustup target add thumbv8m.main-none-eabihf
~/.cargo/bin/cargo build -p aimi-ml-core --target thumbv8m.main-none-eabihf
# Same tests on x86_64 (runs under Rosetta), to compare float results between targets:
~/.cargo/bin/rustup target add x86_64-apple-darwin
~/.cargo/bin/cargo test --workspace --target x86_64-apple-darwin
```

The build output goes to `rust/aimi-ml/target`, which git ignores.

## Determinism

- The forward pass is f32 only, with the z-score done by a division, and each
  multiplication rounded before its addition. Rust never fuses `a * b + c` into an FMA by
  itself (only `mul_add` does, and the kernel never calls it), so no `-C target-feature=-fma`
  flag is needed. The test `no_fma_contraction` would fail if a build fused them.
- Never build with fast-math flags or `-C target-cpu=native`.
- The test `v1_frozen_output_bits_are_the_same_on_every_target` holds a frozen output. It
  passes on aarch64 and on x86_64.

## How the Android and iOS libraries are built (lot L2b)

Gradle builds them: `plugins/ml/build.gradle.kts` runs `cargo rustc --release --locked -p aimi-ml-ffi`
per target. Nobody copies a `.so` or `.a` by hand, and none is committed (`.gitignore`).

Install once on the build machine (no Homebrew, no cargo-ndk needed):

```sh
~/.cargo/bin/rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
~/.cargo/bin/rustup target add aarch64-apple-ios aarch64-apple-ios-sim
```

**Android.** Task `:plugins:ml:buildAimiKernelAndroid`, cargo feature `jni`, crate type `cdylib`,
for arm64-v8a, armeabi-v7a and x86_64. The linker is the clang of the newest NDK of the Android SDK
(`-PaimiMl.ndkVersion=28.2.13676358` to choose one), API level `Versions.minSdk`. The output folder
`plugins/ml/build/aimi-kernel/jniLibs` is given to AGP as generated jniLibs, so it is built only
when an APK or AAR is packaged, never for unit tests. Check: `unzip -l app-full-debug.apk | grep libaimi_kernel`.
16 KB pages: the link adds `-z max-page-size=16384` (`llvm-readelf -l` shows `0x4000`).

**iOS.** Tasks `:plugins:ml:buildAimiKernelIosArm64` and `...IosSimulatorArm64`, crate type
`staticlib`. A cinterop (`plugins/ml/src/nativeInterop/cinterop/aimi_kernel.def`) reads
`aimi_ml.h`; the archive is linked into the test binaries of `:plugins:ml` only. The app framework
(`:ios:shell`) does not link it yet: nothing outside `:plugins:ml` calls the kernel, so the Kotlin
code that calls it is removed from the framework (checked: no undefined `aimi_ml_*` symbol). When
the dose path calls it, the Xcode project must add the archive to `OTHER_LDFLAGS`. The Rust std
archive needs only `-lSystem -lc -lm`.

**Without Rust.** When cargo, a Rust target or the NDK is missing, the build goes on and prints a
`w: AIMI ML kernel: ...` warning: the APK has no `.so` (the Kotlin side then reports "library not
available"), and iOS compiles `src/iosKernelMissing` (a kernel that always reports "not available")
instead of the cinterop code. `-PaimiMl.nativeKernel=false` does the same on purpose. JVM and
Android host unit tests never need the library.

Notes: the release profile keeps `panic = "unwind"` so that the C ABI can turn a panic into the
`INTERNAL` code. Remember the trap first seen with TensorFlow Lite (its build wiring was removed on
2026-12-10): a static framework can hide undefined symbols until the app itself is linked. Build the iOS app with `xcodebuild`, not only the Gradle
link task.
