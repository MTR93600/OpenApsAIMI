plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
    // NOT com.android.library. AGP 9 refuses that plugin together with the multiplatform plugin.
    // Same reason as :plugins:dexcom_oneplus and :plugins:libre3.
    alias(libs.plugins.android.kmp.library)
    // No KSP and no Metro. Lot 1 is the shared protocol. Lot 2 adds the radio.
    // Lot 3 is what registers the driver.
}

kotlin {
    android {
        namespace = "app.aaps.plugins.dexcomg6"
        // 37.1 like the convention plugins: Compose 1.13 AARs refuse 37.0 (checkAarMetadata).
        compileSdk { version = release(Versions.compileSdk) { minorApiLevel = Versions.compileSdkMinor } }
        minSdk = Versions.minSdk
        withHostTest {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
        compilerOptions { jvmTarget.set(Versions.jvmTarget) }
        lint {
            checkReleaseBuilds = false
            disable += "MissingTranslation"
            disable += "ExtraTranslation"
        }
    }

    // These are what stop an android-only import from quietly reaching the shared protocol code.
    iosArm64()
    iosSimulatorArm64()

    // The shared tests run here. :core:objects already has this target, and it is where the
    // AES-128 ECB actual the auth hash uses is exercised without an Android SDK.
    jvm()

    sourceSets {
        commonMain {
            dependencies {
                // AES-128 ECB is the shared KMP block in :core:objects. The G6 auth hash uses
                // that one block. :core:objects also publishes :core:interfaces, which this log
                // uses for its lock, the same lock as OnePlusCommLog.
                implementation(project(":core:objects"))
            }
        }

        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }

        androidMain {
            dependencies {
                // AAPS copies slf4j into AndroidAPS.log. The logger name is DEXCOM_G6, which is
                // what Lot 3's DriverLogFilter matches. slf4j is Android-only, so the sink is an actual.
                implementation(libs.org.slf4j.api)
            }
        }

        // JUnit Platform is what kmp-test-defaults runs. The launcher has to be on the host
        // test runtime or the shared kotlin.test cases are not discovered.
        getByName("androidHostTest") {
            dependencies {
                implementation(libs.org.junit.jupiter)
                implementation(libs.org.junit.jupiter.api)
                runtimeOnly(libs.org.junit.platform.launcher)
            }
        }
    }
}
