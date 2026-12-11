#!/usr/bin/env bash
# Prints the bundle id of the AAPS iOS app for this repository. The second app is the same id with
# "2" added, and the widget extensions add ".LiveActivity" (see ios/app/Signing.xcconfig).
#
# One rule for both iOS workflows (ios-add-identifiers.yml and ios-testflight.yml), so the ids
# registered at Apple are always the ids that are built.
#
#  - nightscout/AndroidAPS: app.aaps.client, registered to the nightscout team.
#  - any other repository: the repository variable AAPS_BUNDLE_ID if set, else
#    org.nightscout.<TEAMID>.aaps - the same pattern as Trio (org.nightscout.<TEAMID>.trio).
#
# Input in the environment: GITHUB_REPOSITORY, TEAMID, and optionally BUNDLE_ID_OVERRIDE.
set -euo pipefail

if [ "${GITHUB_REPOSITORY:-}" = "nightscout/AndroidAPS" ]; then
  echo "app.aaps.client"
elif [ -n "${BUNDLE_ID_OVERRIDE:-}" ]; then
  echo "$BUNDLE_ID_OVERRIDE"
else
  echo "org.nightscout.${TEAMID:?TEAMID is not set}.aaps"
fi
