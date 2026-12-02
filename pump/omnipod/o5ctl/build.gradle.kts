plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
    // NOT com.android.library: the multiplatform plugin owns the Android target, as in
    // :pump:omnipod:dashctl.
    alias(libs.plugins.android.kmp.library)
}

// Omnipod 5 on top of :pump:omnipod:dashctl, ported from the upstream branch milos/o5 (the AAPS O5
// driver by MilosKozak, olorinmaia and nl-ruud, itself ported from OmnipodKit by loopandlearn).
// The port plan is docs/o5-kmp/PLAN.md. Step 1: the pairing crypto (P-256, certificates, key
// exchange, LTK exchange), with no BLE.
//
// The Android app does not use this module (Android Dash runs on :pump:omnipod:common). The Android
// target is here so the common code is compiled and tested for Android too.
kotlin {
    android {
        namespace = "app.aaps.pump.omnipod.o5ctl"
        compileSdk { version = release(Versions.compileSdk) { minorApiLevel = Versions.compileSdkMinor } }
        minSdk = Versions.minSdk
        compilerOptions { jvmTarget.set(Versions.jvmTarget) }
    }

    iosArm64()
    iosSimulatorArm64()

    jvm()

    // Needed because jvmSharedMain below is wired by hand. Without this call the default
    // hierarchy is switched off and iosMain is unwired.
    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":pump:omnipod:dashctl"))
                implementation(project(":core:interfaces"))
                // SHA-256 (platformCryptoPrimitives) for the O5 key derivation.
                implementation(project(":core:objects"))
            }
        }

        // Shared by android and jvm: P-256 on java.security, as upstream does on Android.
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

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
