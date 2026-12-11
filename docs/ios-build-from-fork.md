# Build the iOS app from your own fork

This guide shows how to build AAPS for iPhone with GitHub, without a Mac. GitHub builds the app
and sends it to TestFlight, and you install it from TestFlight on your iPhone. If you have
built Trio this way before, it works the same and uses the same secrets.

> **Please read first.** This is do-it-yourself software. You build it and run it yourself, and
> you are responsible for how you use it. Nothing here is medical advice. Talk to your diabetes
> care team before you change how you manage your insulin.

## What you need

- A **paid Apple Developer account** (99 USD per year). A free account cannot use TestFlight.
  The same paid account is required for NFC, which is how the iPhone starts a Libre 3 sensor.
  A build signed with a free account still installs and runs. Libre 3 stays inactive on that
  build, because a Personal Team cannot use NFC Tag Reading.
- A **GitHub account**.
- An **iPhone** with iOS 18.5 or newer, and the **TestFlight** app from the App Store.

## Words used in this guide

- **Fork**: your own copy of the project on GitHub.
- **Secret**: a private value that you store in your fork. GitHub hides it in every log.
- **Workflow**: a job that GitHub runs for you, for example "build the app".
- **Bundle id**: the unique name of an app at Apple, for example `org.nightscout.ABCDE12345.aaps`.

## Step 1 - Make your fork

1. Open the project page on GitHub and press **Fork**.
2. **Untick "Copy the master branch only".** The iOS app is on the `dev_OAPSAIMI` branch.
3. In your fork, open **Settings > General > Default branch** and choose `dev_OAPSAIMI`.
   GitHub only shows the "Run workflow" button for workflows on the default branch.
4. Open the **Actions** tab and press the green button to enable workflows.

Keep your fork **public**. For a public repository, GitHub's Mac build machines are free.
For a private one, a single build can use up the whole free monthly allowance.

## Step 2 - Add the secrets

If you already built Trio, copy the same four values. You do not need `GH_PAT` or
`MATCH_PASSWORD` here, but it does no harm if they are there.

In your fork open **Settings > Secrets and variables > Actions > New repository secret** and add:

| Name | What to put in it |
|---|---|
| `TEAMID` | Your 10 character Team ID. You find it at developer.apple.com > Account > Membership details. |
| `FASTLANE_KEY_ID` | The Key ID of your App Store Connect API key. |
| `FASTLANE_ISSUER_ID` | The Issuer ID, shown above the list of keys. |
| `FASTLANE_KEY` | The whole content of the `.p8` file, including the `-----BEGIN PRIVATE KEY-----` and `-----END PRIVATE KEY-----` lines. |

**If you do not have an API key yet:** open App Store Connect > **Users and Access > Integrations >
App Store Connect API > Team Keys**, press **+**, give it a name, and choose the role **App Manager**
(Admin also works). Download the `.p8` file. Apple lets you download it **only once**, so keep it
in a safe place.

## Step 3 - Run "iOS 1. Validate secrets and add identifiers"

In the **Actions** tab, choose **iOS 1. Validate secrets and add identifiers** and press
**Run workflow**. It takes less than a minute.

- It checks that your secrets work. If one is wrong, the red message tells you which one.
- It registers your app ids at Apple:
  - `org.nightscout.<TEAMID>.aaps` (AAPS) and `org.nightscout.<TEAMID>.aaps2` (AAPS2, the follower
    app shown as AAPSClient);
  - one widget id for each app.

In GitHub logs your Team ID shows as `***`, because it is a secret. Replace `<TEAMID>` with your
own Team ID.

## Step 4 - Create the apps in App Store Connect

Apple does not let a workflow do this part, so you do it once by hand (Trio is the same).

1. Open App Store Connect > **Apps**, press **+** > **New App**.
2. Platform **iOS**. Name: any name that nobody else uses on the App Store, for example
   "AAPS" followed by your initials. Language: your choice. **Bundle ID**: pick
   `org.nightscout.<TEAMID>.aaps`. SKU: any text.
3. Do it again for the follower app with `org.nightscout.<TEAMID>.aaps2`.

If you only want the main app, you can skip the second one. The build of AAPS2 then fails, but
the AAPS build still goes to TestFlight.

## Step 5 - Run "iOS 2. Build and upload to TestFlight"

In the **Actions** tab, choose **iOS 2. Build and upload to TestFlight** and press **Run workflow**.
The first build takes about **two hours**. Later builds are faster.

When it is green, Apple processes the build for a few minutes. Then:

1. In App Store Connect open your app > **TestFlight**.
2. Create an **Internal Testing** group and add yourself.
3. Open TestFlight on your iPhone and install the app.

## Keep it up to date

- **A TestFlight build stops working after 90 days.** Build again before that.
- To get new versions: on your fork's main page, press **Sync fork**, then run step 5 again.

## When something goes wrong

- **"Missing secrets"** or **"TEAMID must be..."**: check the names and values in step 2. The names
  must be exactly as in the table.
- **"Apple refused the API key (401)"**: the Key ID, Issuer ID or `.p8` content is wrong.
- **"(403)"**: the API key needs the App Manager or Admin role. Make a new key.
- **Upload fails with "No suitable application records were found"**: step 4 is missing for that
  bundle id.
- **A signing error about an App Group**: at developer.apple.com > **Identifiers > App Groups**,
  add `group.org.nightscout.<TEAMID>.aaps`. Then run step 5 again.
- **The app has no crash reports**: this is expected for a build from a fork. The app works the same.

## For an advanced user: another bundle id

To use your own bundle id, add a **repository variable** (not a secret) called `AAPS_BUNDLE_ID`
under Settings > Secrets and variables > Actions > Variables. Then run step 3 again.
