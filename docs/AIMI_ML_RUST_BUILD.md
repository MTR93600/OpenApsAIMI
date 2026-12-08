# Building AIMI with the Rust ML engine

The AIMI ML plugin uses a small engine written in Rust (the library `libaimi_kernel`). You do not
build it by hand: Gradle builds it for you during the normal app build, **but only when Rust is
installed on your computer**.

If Rust is missing, the build does **not** stop. It finishes without the ML engine, and only one
warning line tells you:

```
w: AIMI ML kernel: ... NOT built ...
```

An app built like this works, but the ML model can never answer. So install Rust first.

This guide covers:

1. [Installing Rust for Android Studio (Windows and macOS)](#1-installing-rust-for-android-studio)
2. [Building the iPhone app in Xcode](#2-building-the-iphone-app-in-xcode)
3. [Checking that the engine is in the app](#3-checking-that-the-engine-is-in-the-app)
4. [Common problems](#4-common-problems)

Branch: `dev_OAPSAIMI` of `https://github.com/MTR93600/OpenApsAIMI.git`

> This is not medical advice. You build and run this software yourself, at your own risk. Talk to
> your care team about any change to your treatment.

---

## 1. Installing Rust for Android Studio

The Android build needs three things: Rust, three Rust "targets" (one for each type of phone
processor), and the Android NDK.

### 1.1 Install Rust

**Windows**

1. Download `rustup-init.exe` from <https://rustup.rs> and run it.
2. If it says that the Visual Studio C++ build tools are missing, choose the option that installs
   them (option 1). Rust needs them on Windows.
3. Choose the default installation (option 1 again).

**macOS**

1. Open Terminal and run:

   ```
   curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
   ```

2. Choose the default installation (option 1).

On both systems, **close the terminal and open a new one** when the installation is done, so the
`cargo` and `rustup` commands are found.

### 1.2 Add the Android targets

In a new terminal (PowerShell on Windows, Terminal on macOS):

```
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
```

You need **all three**. If one is missing, no Android engine is built at all.

Check with:

```
rustup target list --installed
```

### 1.3 Install the Android NDK

In Android Studio: **Settings > Languages & Frameworks > Android SDK > SDK Tools**, tick
**NDK (Side by side)**, then **Apply**. The build uses the newest NDK you have.

### 1.4 Restart Android Studio and check

1. Quit Android Studio completely and open it again. Gradle finds Rust in your home folder
   (`~/.cargo/bin`, or `%USERPROFILE%\.cargo\bin` on Windows), even when Android Studio is
   started from the Dock or the Start menu.
2. Open the project and wait for the Gradle sync to finish.
3. Open the **Build** window and look for a line that starts with `w: AIMI ML kernel`.
   - **No such line:** the engine will be built. You are done.
   - **The line is there:** it says what is missing. See [Common problems](#4-common-problems).

Then build your APK as usual (for example `fullRelease`).

To check the APK itself: **Build > Analyze APK**, open `lib/arm64-v8a` and look for
`libaimi_kernel.so`.

---

## 2. Building the iPhone app in Xcode

You need a Mac. A Mac with Apple silicon (M1 or newer) is recommended. The iPhone must run
**iOS 18.5 or newer**.

The first build is long (often more than 30 minutes): it builds TensorFlow Lite, the Rust engine
and all the Kotlin code. It needs an internet connection.

### 2.1 Install the tools (once)

1. **Xcode** from the App Store. Open it once and accept the licence. If Xcode asks for the iOS
   platform, install it (**Xcode > Settings > Components**).
2. **Rust**, as in [1.1](#11-install-rust), then add the iPhone targets:

   ```
   rustup target add aarch64-apple-ios aarch64-apple-ios-sim
   ```

3. **Java JDK 21** (for example Temurin 21). Xcode does not see the Java of Android Studio. Check
   in Terminal:

   ```
   /usr/libexec/java_home -v 21
   ```

   It must print a path.
4. **Android Studio with the Android SDK.** The iPhone build also runs Gradle, and Gradle needs the
   Android SDK. Open the project once in Android Studio: this writes the file `local.properties`
   that says where the SDK is.

### 2.2 Get the code

```
git clone --branch dev_OAPSAIMI https://github.com/MTR93600/OpenApsAIMI.git
```

To update later, run `git pull` in that folder.

### 2.3 Set up signing (once)

1. In **Xcode > Settings > Accounts**, add your Apple ID. Note your **Team ID** (10 characters).
2. Create the file `ios/app/Signing.local.xcconfig`. Git ignores it, so it stays on your Mac:

   ```
   DEVELOPMENT_TEAM = YOURTEAMID
   AAPS_BUNDLE_ID = com.yourname.aaps
   ```

   Always use your own bundle id: the default one belongs to another team.
3. With a **free Apple account**, add these two lines too:

   ```
   AAPS_ENTITLEMENTS = Personal.entitlements
   AAPS_WIDGET_ENTITLEMENTS =
   ```

| | Free Apple account | Paid developer account |
| --- | --- | --- |
| How long the installed app runs | **7 days**, then it does not open any more. Build and install again before that. | 1 year |
| Urgent alarms | A Focus mode (Do Not Disturb, Sleep) can hide them | Get through Focus modes (Time Sensitive) |
| Home screen widgets | Show "---" | Work |
| Health (HealthKit), Live Activity | Work | Work |

> With a free account, the loop stops when the app expires after 7 days. Write the date down.

### 2.4 Open the project in Xcode

Open the file **`ios/app/AAPS.xcodeproj`** in Xcode. Two ways:

- In Finder, go to the `ios/app` folder of the project and double-click `AAPS.xcodeproj`.
- Or in Terminal, from the project folder:

  ```
  open ios/app/AAPS.xcodeproj
  ```

Open the `.xcodeproj` file, not the project root folder.

### 2.5 Build and install on your iPhone

1. Connect the iPhone with a cable.
2. On the iPhone, turn on **Settings > Privacy & Security > Developer Mode**, and restart the
   iPhone if it asks.
3. At the top of the Xcode window:
   - scheme: **AAPS** (the main app; **AAPS2** is the follower app);
   - destination: **your iPhone**.
4. **Product > Run** (or the play button).
5. The first time, the iPhone may block the app. Allow it in **Settings > General > VPN & Device
   Management**, then start the app again.

Xcode runs Gradle by itself during the build. You do not need to run Gradle by hand.

### 2.6 Optional: make the build fail when the engine is missing

When you build an app for other people, add this line to `~/.gradle/gradle.properties` on the Mac:

```
aimiMl.requireNativeKernel=true
```

The iPhone build then **stops with an error** instead of making an app without the ML engine. This
setting checks the iPhone engine only. For Android, check the warning line described in
[1.4](#14-restart-android-studio-and-check).

---

## 3. Checking that the engine is in the app

In the app, open the **AIMI ML** plugin screen and look at the **Model engine** card:

- "The model engine is part of this app build and works on this phone." The Rust engine is there.
- "The model engine is not part of this app build, or it did not start on this phone." The app was
  built without it. Install Rust and the targets, then build again.

Having the engine does not mean a model is ready. The first model needs about 14 days of data.
Until then, and whenever no model is accepted, AIMI uses its usual values.

---

## 4. Common problems

| Message | Cause | Fix |
| --- | --- | --- |
| `w: AIMI ML kernel: ... NOT built ... cargo not found` | Rust is not installed, or not in your home folder | Install Rust ([1.1](#11-install-rust)), then quit and reopen Android Studio or Xcode |
| `w: AIMI ML kernel: ... Missing Rust targets: ...` | A target is missing | Run the `rustup target add` command printed at the end of the message |
| `w: AIMI ML kernel: ... Android NDK not found` | The NDK is not installed | Android Studio > SDK Tools > NDK (Side by side) |
| Rust install fails on Windows with a linker error (`link.exe`) | Visual Studio C++ build tools are missing | Run `rustup-init.exe` again and let it install them |
| `... requires a development team` (Xcode) | No `Signing.local.xcconfig`, or no Team ID in it | Create the file ([2.3](#23-set-up-signing-once)) |
| Xcode says the bundle id "is not available" | Someone already uses that id | Change `AAPS_BUNDLE_ID` to a name of your own |
| `Unable to locate a Java Runtime`, or `java_home` fails | No JDK 21 on the Mac | Install a JDK 21 |
| Every Xcode build fails after an Xcode update | The new licence is not accepted | In Terminal: `sudo xcodebuild -license accept` |
| `w: Eversense: no cloud client secret` | No Eversense cloud key | Normal. Ignore it if you do not use the Eversense cloud |
| The iPhone app does not open after one week | Free Apple account: 7-day limit | Build and install again from Xcode |
