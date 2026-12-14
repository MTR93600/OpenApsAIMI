#!/usr/bin/env bash
# Builds the prebuilt iOS package on the maintainer's Mac and, with --publish, publishes it as a
# GitHub release that the TestFlight workflow of every fork can download.
#
# Usage:
#   ios/scripts/package-prebuilt-ios.sh [--publish] [--repo owner/name] [--out DIR]
#
# Why: the Release link of the Kotlin framework needs more than 6 GB of Java heap (measured), and a
# free GitHub macOS runner has about 7 GB in all. So this Mac builds the heavy parts once per
# version, and the runner of a fork only builds the Swift app, signs it with the user's own Apple
# account and uploads it to the user's own TestFlight.
#
# The commit must be on GitHub before --publish: the release tag is made at that commit.
set -euo pipefail

ROOT="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
# shellcheck source=prebuilt-ios-common.sh
source "$ROOT/ios/scripts/prebuilt-ios-common.sh"

PUBLISH=no
REPO="$PREBUILT_DEFAULT_REPO"
OUT="$ROOT/build/prebuilt-ios"
while [ $# -gt 0 ]; do
  case "$1" in
    --publish) PUBLISH=yes ;;
    --repo) REPO="$2"; shift ;;
    --out) OUT="$2"; shift ;;
    *) echo "error: unknown argument $1" >&2; exit 2 ;;
  esac
  shift
done

# A change in a path that goes into the package must be committed: the package is named after the
# commit, and a fork matches it by commit. Changes in excluded paths (the Swift app, docs...) do not
# matter, because they are not in the package.
DIRTY="$(git -C "$ROOT" status --porcelain -- . "${PREBUILT_EXCLUDES[@]}")"
if [ -n "$DIRTY" ]; then
  echo "error: uncommitted changes in files that go into the package:" >&2
  echo "$DIRTY" >&2
  exit 1
fi

SHA="$(git -C "$ROOT" rev-parse HEAD)"
SHORT="${SHA:0:$PREBUILT_SHORT_SHA_LENGTH}"
TAG="$PREBUILT_TAG_PREFIX$SHORT"
echo "Packaging $TAG"

export AIMI_ML_REQUIRE_NATIVE_KERNEL=true
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}"

# 1. TensorFlow Lite C for the device, from the pinned source (same script as the Xcode phase).
if [ ! -f "$ROOT/$PREBUILT_TFLITE" ]; then
  "$ROOT/plugins/aps/src/tfliteParity/build-uam24-device-arm64.sh"
fi

# 2. The Rust kernel and the Release Kotlin framework. The heap is the one the Xcode phase gives the
#    Release link. --rerun-tasks is not used: Gradle's up-to-date checks are what we want here.
"$ROOT/gradlew" -p "$ROOT" --no-daemon --console=plain \
  :plugins:ml:aimiKernelForAppIosArm64 :ios:shell:linkReleaseFrameworkIosArm64 \
  "-Dorg.gradle.jvmargs=-Xmx14g -XX:+UseParallelGC -Xss4m"

for f in "$PREBUILT_FRAMEWORK" "$PREBUILT_KERNEL" "$PREBUILT_TFLITE"; do
  [ -e "$ROOT/$f" ] || { echo "error: $f was not built" >&2; exit 1; }
done

# 3. Stage the files under their build paths, with a manifest, and zip them.
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
for f in "$PREBUILT_FRAMEWORK" "$PREBUILT_KERNEL" "$PREBUILT_TFLITE"; do
  mkdir -p "$STAGE/$(dirname "$f")"
  cp -R "$ROOT/$f" "$STAGE/$f"
done
KOTLIN_VERSION="$(sed -n 's/^kotlin = "\(.*\)"/\1/p' "$ROOT/gradle/libs.versions.toml" | sed -n 1p)"
XCODE_VERSION="$(xcodebuild -version | sed -n 1p)"
mkdir -p "$STAGE/$(dirname "$PREBUILT_MANIFEST")"
cat > "$STAGE/$PREBUILT_MANIFEST" <<EOF
{
  "tag": "$TAG",
  "commit": "$SHA",
  "tree": "$(git -C "$ROOT" rev-parse "HEAD^{tree}")",
  "built": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "kotlin": "$KOTLIN_VERSION",
  "xcode": "$XCODE_VERSION",
  "files": ["$PREBUILT_FRAMEWORK", "$PREBUILT_KERNEL", "$PREBUILT_TFLITE"]
}
EOF
mkdir -p "$OUT"
ZIP="$OUT/aaps-ios-prebuilt-$SHORT.zip"
rm -f "$ZIP" "$ZIP.sha256"
ditto -c -k --norsrc "$STAGE" "$ZIP"
( shasum -a 256 "$ZIP" | sed 's|  .*/|  |' ) > "$ZIP.sha256"
echo "Package:  $ZIP"
echo "SHA-256:  $(cut -d' ' -f1 < "$ZIP.sha256")"

PUBLISH_CMD=(gh release create "$TAG" "$ZIP" "$ZIP.sha256" --repo "$REPO" --target "$SHA" --prerelease
  --title "iOS prebuilt engine $SHORT"
  --notes "Prebuilt Kotlin framework, Rust AIMI ML kernel and TensorFlow Lite for the iOS TestFlight workflow of forks. Commit $SHA. Not an app: it is downloaded and checked by its SHA-256 by the workflow.")
if [ "$PUBLISH" = yes ]; then
  if [ -z "$(git -C "$ROOT" branch -r --contains "$SHA")" ]; then
    echo "error: commit $SHA is not on any remote branch yet - push it first" >&2
    exit 1
  fi
  "${PUBLISH_CMD[@]}"
else
  echo "Not published. To publish, push the commit and run:"
  printf ' %q' "${PUBLISH_CMD[@]}"; echo
fi
