#!/usr/bin/env bash
# Finds, downloads, checks and unpacks the prebuilt iOS package that fits this checkout. Used by the
# TestFlight workflow; it can also be run on a Mac.
#
# A package built at commit C fits HEAD when C is an ancestor of HEAD and nothing that goes into
# the package changed since C (see PREBUILT_EXCLUDES). The newest fitting package wins. Packages
# are GitHub releases named ios-prebuilt-<12 hex> on the upstream repository: forks do not copy
# releases, so a fork always reads them from there.
#
# Environment:
#   PREBUILT_REPO   owner/name to read releases from (default: the project repository)
#   GH_TOKEN        token for the GitHub API (optional; the workflow passes its own)
#   GITHUB_OUTPUT, GITHUB_ENV   set by GitHub Actions: found=true|false, AAPS_PREBUILT_IOS=1
#   PREBUILT_RELEASES_JSON      test only: read the release list from this file instead of the API
#
# Exit code: 0 when a package was unpacked, 3 when none fits, other values on errors.
set -euo pipefail

ROOT="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
# shellcheck source=prebuilt-ios-common.sh
source "$ROOT/ios/scripts/prebuilt-ios-common.sh"
REPO="${PREBUILT_REPO:-$PREBUILT_DEFAULT_REPO}"

output() { [ -n "${GITHUB_OUTPUT:-}" ] && echo "$1" >> "$GITHUB_OUTPUT"; return 0; }

api() {
  local auth=()
  [ -n "${GH_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GH_TOKEN")
  curl -fsSL -m 60 "${auth[@]}" -H "Accept: application/vnd.github+json" "$1"
}

# The release list: tag, zip url and sha256 url, one release per line.
RELEASES="$(mktemp)"
trap 'rm -f "$RELEASES"' EXIT
if [ -n "${PREBUILT_RELEASES_JSON:-}" ]; then
  cat "$PREBUILT_RELEASES_JSON" > "$RELEASES.json"
else
  : > "$RELEASES.json"
  echo "[" > "$RELEASES.json"
  for page in 1 2 3; do
    api "https://api.github.com/repos/$REPO/releases?per_page=100&page=$page" >> "$RELEASES.json" || {
      echo "error: cannot read the releases of $REPO" >&2; exit 4; }
    echo "," >> "$RELEASES.json"
  done
  echo "[]]" >> "$RELEASES.json"
fi
python3 - "$RELEASES.json" "$PREBUILT_TAG_PREFIX" > "$RELEASES" <<'EOF'
import json, sys
raw, prefix = open(sys.argv[1]).read(), sys.argv[2]
data = json.loads(raw)
pages = data if data and isinstance(data[0], list) else [data]
for page in pages:
    for rel in page:
        tag = rel.get("tag_name", "")
        if not tag.startswith(prefix):
            continue
        short = tag[len(prefix):]
        urls = {a["name"]: a["browser_download_url"] for a in rel.get("assets", [])}
        zip_name = "aaps-ios-prebuilt-%s.zip" % short
        if zip_name in urls and zip_name + ".sha256" in urls:
            print(tag, short, urls[zip_name], urls[zip_name + ".sha256"])
EOF
rm -f "$RELEASES.json"

BEST=""; BEST_DISTANCE=""
while read -r tag short zip_url sha_url; do
  commit="$(git -C "$ROOT" rev-parse --verify --quiet "$short^{commit}" || true)"
  [ -n "$commit" ] || continue            # not in this history (fork not synced that far)
  prebuilt_fits "$ROOT" "$commit" || continue
  distance="$(git -C "$ROOT" rev-list --count "$commit..HEAD")"
  if [ -z "$BEST_DISTANCE" ] || [ "$distance" -lt "$BEST_DISTANCE" ]; then
    BEST="$tag $commit $zip_url $sha_url"; BEST_DISTANCE="$distance"
  fi
done < "$RELEASES"

if [ -z "$BEST" ]; then
  echo "No prebuilt iOS package fits this commit ($(git -C "$ROOT" rev-parse --short HEAD)) in $REPO."
  output "found=false"
  exit 3
fi

read -r tag commit zip_url sha_url <<< "$BEST"
echo "Using $tag (built at ${commit:0:12}, $BEST_DISTANCE commit(s) before this one, nothing in the package changed since)"
DL="$(mktemp -d)"
ZIP="$DL/aaps-ios-prebuilt-${commit:0:$PREBUILT_SHORT_SHA_LENGTH}.zip"
curl -fsSL -m 600 -o "$ZIP" "$zip_url"
curl -fsSL -m 60 -o "$ZIP.sha256" "$sha_url"
# The .sha256 names the zip without a folder, so check it from the download folder.
( set -e; expected="$(cut -d' ' -f1 < "$ZIP.sha256")"; actual="$(shasum -a 256 "$ZIP" | cut -d' ' -f1)"
  [ "$expected" = "$actual" ] || { echo "error: SHA-256 of the package does not match ($actual, expected $expected)" >&2; exit 5; } )
ditto -x -k "$ZIP" "$ROOT"
rm -rf "$DL"

manifest_commit="$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["commit"])' "$ROOT/$PREBUILT_MANIFEST")"
[ "$manifest_commit" = "$commit" ] || { echo "error: the package says commit $manifest_commit, the release says $commit" >&2; exit 5; }
for f in "$PREBUILT_FRAMEWORK" "$PREBUILT_KERNEL" "$PREBUILT_TFLITE"; do
  [ -e "$ROOT/$f" ] || { echo "error: the package has no $f" >&2; exit 5; }
done
echo "Unpacked: $PREBUILT_FRAMEWORK, $PREBUILT_KERNEL, $PREBUILT_TFLITE"
echo "Built with: $(python3 -c 'import json,sys;m=json.load(open(sys.argv[1]));print(m["xcode"], "/ Kotlin", m["kotlin"])' "$ROOT/$PREBUILT_MANIFEST"); this runner: $(xcodebuild -version | sed -n 1p)"
output "found=true"
output "tag=$tag"
[ -n "${GITHUB_ENV:-}" ] && echo "AAPS_PREBUILT_IOS=1" >> "$GITHUB_ENV"
exit 0
