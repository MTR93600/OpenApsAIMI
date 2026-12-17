"""Checks the App Store Connect API key and registers the AAPS bundle ids for this team.

Run by .github/workflows/ios-add-identifiers.yml. It plays the part of Trio's "Validate Secrets"
and "Add Identifiers" workflows, with the same secret names.

It registers four ids: the two apps and their widget extensions. They have to exist before the
user can create the app records in App Store Connect, because the "New App" form only offers ids
that are already registered. Capabilities are added where the API allows it; the archive step
(xcodebuild -allowProvisioningUpdates) adds anything still missing.

Nothing secret is printed. GitHub also masks the team id inside the bundle ids in the log.

Input in the environment: FASTLANE_KEY, FASTLANE_KEY_ID, FASTLANE_ISSUER_ID, TEAMID, BUNDLE_ID.
"""
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import jwt  # PyJWT, installed by the workflow

API = "https://api.appstoreconnect.apple.com/v1"


def fail(message):
    print(f"::error::{message}")
    sys.exit(1)


def token():
    now = int(time.time())
    try:
        return jwt.encode(
            {"iss": os.environ["FASTLANE_ISSUER_ID"], "iat": now, "exp": now + 15 * 60, "aud": "appstoreconnect-v1"},
            os.environ["FASTLANE_KEY"],
            algorithm="ES256",
            headers={"kid": os.environ["FASTLANE_KEY_ID"], "typ": "JWT"},
        )
    except Exception:  # the exception text could quote the key, so it is not printed
        fail("FASTLANE_KEY could not be read as a private key. Paste the whole .p8 file, BEGIN and END lines included.")


TOKEN = None


def call(method, path, body=None):
    request = urllib.request.Request(
        API + path,
        method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Authorization": f"Bearer {TOKEN}", "Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return response.status, json.loads(response.read() or b"{}")
    except urllib.error.HTTPError as error:
        try:
            payload = json.loads(error.read() or b"{}")
        except ValueError:
            payload = {}
        return error.code, payload


def detail(payload):
    errors = payload.get("errors") or []
    return "; ".join(e.get("detail") or e.get("title") or "" for e in errors) or "no detail"


def find_bundle_id(identifier):
    query = urllib.parse.urlencode({"filter[identifier]": identifier, "limit": 200})
    status, payload = call("GET", f"/bundleIds?{query}")
    if status != 200:
        fail(f"Could not list the identifiers (HTTP {status}): {detail(payload)}")
    for item in payload.get("data", []):
        # The filter also returns longer ids that start with this one, so compare exactly.
        if item["attributes"]["identifier"] == identifier:
            return item
    return None


def ensure_bundle_id(identifier, name):
    item = find_bundle_id(identifier)
    if item is not None:
        print(f"exists:  {identifier}")
    else:
        status, payload = call("POST", "/bundleIds", {
            "data": {"type": "bundleIds", "attributes": {"identifier": identifier, "name": name, "platform": "IOS"}},
        })
        if status != 201:
            fail(f"Could not register {identifier} (HTTP {status}): {detail(payload)}")
        item = payload["data"]
        print(f"created: {identifier}")
    seed = item["attributes"].get("seedId")
    if seed and seed != os.environ["TEAMID"]:
        fail("TEAMID is not the team of this API key. Check TEAMID in the secrets.")
    return item["id"]


def ensure_capability(resource_id, identifier, capability):
    status, payload = call("POST", "/bundleIdCapabilities", {
        "data": {
            "type": "bundleIdCapabilities",
            "attributes": {"capabilityType": capability},
            "relationships": {"bundleId": {"data": {"type": "bundleIds", "id": resource_id}}},
        },
    })
    if status in (200, 201):
        print(f"         {identifier}: {capability} on")
    elif status == 409:
        print(f"         {identifier}: {capability} already on")
    else:
        # Not fatal: the archive step turns capabilities on itself when it signs.
        print(f"::warning::{identifier}: could not turn on {capability} (HTTP {status}): {detail(payload)}. The build will try again.")


def main():
    global TOKEN
    for name in ("FASTLANE_KEY", "FASTLANE_KEY_ID", "FASTLANE_ISSUER_ID", "TEAMID", "BUNDLE_ID"):
        if not os.environ.get(name):
            fail(f"Missing secret {name}. Add it under Settings > Secrets and variables > Actions.")
    TOKEN = token()

    status, payload = call("GET", "/bundleIds?limit=1")
    if status == 401:
        fail("Apple refused the API key (401). Check FASTLANE_KEY_ID, FASTLANE_ISSUER_ID and FASTLANE_KEY.")
    if status == 403:
        fail("The API key has no access to identifiers (403). Create the key with the Admin role (needed for cloud signing).")
    if status != 200:
        fail(f"Unexpected answer from Apple (HTTP {status}): {detail(payload)}")
    print("The API key works.")

    base = os.environ["BUNDLE_ID"]
    apps = [(base, "AAPS"), (base + "2", "AAPS2")]
    for app_id, name in apps:
        resource = ensure_bundle_id(app_id, name)
        # NFC_TAG_READING is the Libre 3 sensor scan. A Personal Team cannot have it.
        # The paid team's App ID can. A failure here is a warning: the archive step retries.
        for capability in ("HEALTHKIT", "APP_GROUPS", "USERNOTIFICATIONS_TIMESENSITIVE", "NFC_TAG_READING"):
            ensure_capability(resource, app_id, capability)
        widget_id = app_id + ".LiveActivity"
        widget = ensure_bundle_id(widget_id, name + " LiveActivity")
        ensure_capability(widget, widget_id, "APP_GROUPS")

    print()
    print(f"Done. Now create two apps in App Store Connect, with the bundle ids {base} and {base}2.")


if __name__ == "__main__":
    main()
