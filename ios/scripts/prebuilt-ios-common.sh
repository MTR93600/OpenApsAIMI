#!/usr/bin/env bash
# Shared by package-prebuilt-ios.sh and find-prebuilt-ios.sh. Sourced, not run.
#
# The prebuilt package holds the three heavy parts of the iOS app that a free GitHub macOS runner
# cannot build (the Release link of the Kotlin framework needs more than 6 GB of Java heap, and the
# runner has about 7 GB in all):
#  - the Kotlin framework AapsShared.framework (Release, iosArm64),
#  - the Rust AIMI ML kernel libaimi_kernel.a (iosArm64),
#  - TensorFlow Lite C 2.4.0 libtensorflow-lite.a (device).
# Each file is stored under the same path it has in a build, so unzipping the package at the root
# of a checkout puts everything where the Xcode project looks for it.

PREBUILT_TAG_PREFIX="ios-prebuilt-"
PREBUILT_SHORT_SHA_LENGTH=12
PREBUILT_DEFAULT_REPO="MTR93600/OpenApsAIMI"

PREBUILT_FRAMEWORK="ios/shell/build/bin/iosArm64/releaseFramework/AapsShared.framework"
PREBUILT_KERNEL="plugins/ml/build/aimi-kernel/iosArm64/libaimi_kernel.a"
PREBUILT_TFLITE="plugins/aps/build/tflite-24-device-arm64/libtensorflow-lite.a"
# Written by the package, read by the workflow. In a build folder, so git never sees it.
PREBUILT_MANIFEST="ios/shell/build/prebuilt-ios-manifest.json"

# What a package does NOT depend on. A change only in these paths leaves an older package valid:
# the Swift app, these scripts, the workflows and the docs do not go into the three files above.
# Anything else (Kotlin, Rust, Gradle, the TFLite scripts) makes a new package necessary.
PREBUILT_EXCLUDES=(
  ':(exclude)ios/app'
  ':(exclude)ios/scripts'
  ':(exclude).github'
  ':(exclude)docs'
  ':(exclude)_docs'
  ':(exclude,glob)**/*.md'
)

# True when a package built at commit $1 fits the checkout at $2 (default HEAD): $1 is an ancestor
# and nothing that goes into the package changed between them.
prebuilt_fits() {
  local root="$1" commit="$2" head="${3:-HEAD}"
  git -C "$root" merge-base --is-ancestor "$commit" "$head" 2>/dev/null || return 1
  git -C "$root" diff --quiet "$commit" "$head" -- . "${PREBUILT_EXCLUDES[@]}"
}
