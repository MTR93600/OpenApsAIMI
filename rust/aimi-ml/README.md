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

## How the Android libraries will be built (next lot, not done yet)

Targets: `aarch64-linux-android` (arm64-v8a) and `armv7-linux-androideabi` (armeabi-v7a).
`x86_64-linux-android` only for the emulator and tests, not shipped.

1. Add the targets: `~/.cargo/bin/rustup target add aarch64-linux-android armv7-linux-androideabi`.
2. Install the cargo-ndk helper: `~/.cargo/bin/cargo install cargo-ndk`.
3. Point it to the NDK of the Android SDK. On this Mac the NDK found is
   `~/Library/Android/sdk/ndk/28.2.13676358` (NDK r28c):
   `export ANDROID_NDK_HOME=~/Library/Android/sdk/ndk/28.2.13676358`.
4. Build:
   ```sh
   ~/.cargo/bin/cargo ndk -t arm64-v8a -t armeabi-v7a --platform 31 \
       -o ../../plugins/aimi-learning/src/androidMain/jniLibs build -p aimi-ml-ffi --release
   ```
   This writes `jniLibs/arm64-v8a/libaimi_kernel.so` and `jniLibs/armeabi-v7a/libaimi_kernel.so`.
   These files are never committed: the root `.gitignore` ignores `jniLibs/**/libaimi_kernel.so`.
   Open question: SPEC 5 puts them in `:plugins:aimi-learning`, but SPEC 6 makes that the pure
   module (no androidMain today). They may belong in `:plugins:ml` instead.
   (`--platform 31` is `Versions.minSdk` in `buildSrc`; keep them equal.)
5. A Gradle task will run this command, so that the `.so` files are never copied or committed
   by hand (SPEC 5 section 1.3.1). The JNI glue is a separate small piece of code, also in the
   next lot.

Notes for Android: the release profile keeps `panic = "unwind"` so that the C ABI can turn a
panic into the `INTERNAL` code. 16 KB page alignment (needed for Android 15+ devices) is the
default with NDK r28, but check it with `llvm-readelf -l` on the result.

## How the iOS framework will be built (next lot, not done yet)

Targets: `aarch64-apple-ios` (devices) and `aarch64-apple-ios-sim` (simulator on Apple
silicon). `x86_64-apple-ios` only if an Intel simulator is needed.

1. `~/.cargo/bin/rustup target add aarch64-apple-ios aarch64-apple-ios-sim`
2. Build the static library for each target:
   ```sh
   ~/.cargo/bin/cargo build -p aimi-ml-ffi --release --target aarch64-apple-ios
   ~/.cargo/bin/cargo build -p aimi-ml-ffi --release --target aarch64-apple-ios-sim
   ```
3. Make the XCFramework from the two `libaimi_kernel.a` files and the header:
   ```sh
   xcodebuild -create-xcframework \
     -library target/aarch64-apple-ios/release/libaimi_kernel.a -headers aimi-ml-ffi/include \
     -library target/aarch64-apple-ios-sim/release/libaimi_kernel.a -headers aimi-ml-ffi/include \
     -output build/AimiKernel.xcframework
   ```
4. Kotlin/Native reads `aimi_ml.h` through a cinterop `.def` file and links the static
   library (SPEC 5 section 1.3.2). A missing framework breaks the build, never the phone.

Remember the trap noted for TFLite: a static framework can hide undefined symbols until the
app itself is linked. Build the iOS app with `xcodebuild`, not only the Gradle link task.
