plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
    // NOT com.android.library: the multiplatform plugin owns the Android target, as in
    // :pump:omnipod:dashctl.
    alias(libs.plugins.android.kmp.library)
    // The certificate screens (manual import, the certificate web page) are Compose Multiplatform in
    // commonMain, as the Dash screens of :pump:omnipod:dashctl.
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    // The iOS Omnipod 5 plugin (iosMain, `ios/plugin`) is contributed to the iOS app graph with
    // `@ContributesIntoMap`, as the iOS Dash plugin of :pump:omnipod:dashctl. Nothing in commonMain or
    // androidMain is annotated.
    alias(libs.plugins.metro)
}

// Omnipod 5 on top of :pump:omnipod:dashctl, ported from the upstream branch milos/o5 (the AAPS O5
// driver by MilosKozak, olorinmaia and nl-ruud, itself ported from OmnipodKit by loopandlearn).
// Step 1 of the O5 port: the pairing crypto (P-256, certificates, key exchange, LTK exchange),
// with no BLE.
//
// Android: the Omnipod 5 plugin (androidMain, `android/plugin`) on the same driver host as the iPhone.
// Android Dash stays the old driver (:pump:omnipod:dash), so only O5 uses this module there.

// Generates O5Strings (commonMain): the English texts of the O5 screens, from
// src/androidMain/res/values/strings.xml, with the generator every other module uses. Registered at
// run time (`registerO5Strings`), for the same reason as DashStrings in :pump:omnipod:dashctl.
val generateO5Strings = tasks.register<GenerateKeyStringsTask>("generateO5Strings") {
    resDir.set(layout.projectDirectory.dir("src/androidMain/res"))
    packageName.set("app.aaps.pump.omnipod.o5ctl")
    owner.set("o5ctl")
    objectName.set("O5Strings")
    idsObjectName.set("O5StringIds")
    reportFile.set(layout.buildDirectory.file("reports/o5Strings/translations.txt"))
    commonOutputDir.set(layout.buildDirectory.dir("generated/o5Strings/common"))
    androidOutputDir.set(layout.buildDirectory.dir("generated/o5Strings/android"))
}

kotlin {
    android {
        namespace = "app.aaps.pump.omnipod.o5ctl"
        compileSdk { version = release(Versions.compileSdk) { minorApiLevel = Versions.compileSdkMinor } }
        minSdk = Versions.minSdk
        compilerOptions { jvmTarget.set(Versions.jvmTarget) }
        // The strings.xml of src/androidMain/res, read by the Android id map (see androidMain below).
        androidResources { enable = true }
    }

    iosArm64()
    iosSimulatorArm64()

    jvm()

    // Needed because jvmSharedMain below is wired by hand. Without this call the default
    // hierarchy is switched off and iosMain is unwired.
    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            kotlin.srcDir(generateO5Strings.flatMap { it.commonOutputDir })
            dependencies {
                implementation(project(":pump:omnipod:dashctl"))
                // PumpType.OMNIPOD_5 and Sources.Omnipod5 (step 6).
                implementation(project(":core:data"))
                implementation(project(":core:interfaces"))
                // SHA-256 (platformCryptoPrimitives) for the O5 key derivation.
                implementation(project(":core:objects"))
                // The theme and stringResource of the certificate screens (as :pump:omnipod:dashctl).
                implementation(project(":core:ui"))

                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.ui)
                implementation(libs.jetbrains.compose.material3)
            }
        }

        // Shared by android and jvm: P-256 on java.security, as upstream does on Android.
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        // Shared by the two phones: the O5 driver host and the plugin base (see :pump:omnipod:dashctl).
        val androidAppleMain = create("androidAppleMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(androidAppleMain)
        iosMain.get().dependsOn(androidAppleMain)

        androidMain {
            // The Android id map of O5Strings, registered at run time by the Android plugin.
            kotlin.srcDir(generateO5Strings.flatMap { it.androidOutputDir })
            dependencies {
                // The certificate web page: the web message listener of milos/o5, limited to the origin
                // of the certificate service.
                implementation(libs.androidx.webkit)
                // The certificate file picker (the system document picker).
                implementation(libs.androidx.activity.compose)
            }
        }

        iosMain {
            dependencies {
                // P-256 through CryptoKit. The same library :core:objects uses on iOS.
                implementation(libs.cryptography.core)
                implementation(libs.cryptography.provider.optimal)
            }
        }

        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }

        iosTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }

        getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(kotlin("test-junit5"))
                runtimeOnly(libs.org.junit.jupiter.engine)
            }
        }
    }
}
