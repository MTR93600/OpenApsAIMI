plugins {
    id("kmp-android-library")
    alias(libs.plugins.metro)
}

registerKeyStrings("libre3")

// The FreeStyle Libre 3 / 3 Plus driver in one module, as the Libre 2 driver: the protocol, and later the link, the
// emulator and the AAPS plugin with its screens. The code is in commonMain. What differs per platform is behind
// expect/actual: the log, the curve work and the block cipher (java.security on Android and the desktop,
// cryptography-kotlin on iOS), and where the fixed tables are read from.
kotlin {
    android {
        namespace = "app.aaps.plugins.source.libre3"
        androidResources { enable = true }
        withHostTest { isIncludeAndroidResources = true; isReturnDefaultValues = true }
    }

    // Stated, because the dependsOn below switches the default hierarchy off, and iosMain with it.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // The same on Android and the desktop: the log, java.security and the class path.
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        commonMain.dependencies {
            implementation(project(":core:data"))
            implementation(project(":core:interfaces"))
            implementation(project(":core:keys"))
        }
        jvmSharedMain.dependencies {
            implementation(libs.org.slf4j.api)
        }
        iosMain.dependencies {
            implementation(libs.cryptography.core)
            implementation(libs.cryptography.provider.optimal)
        }
        // Tests that run on every target, iOS too: kotlin.test only, no Truth or JVM classes
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        // Hand written: the test convention plugins apply com.android.library, which a multiplatform module cannot.
        getByName("androidHostTest").dependencies {
            implementation(kotlin("test"))
            implementation(libs.org.junit.jupiter)
            implementation(libs.org.junit.jupiter.api)
            implementation(libs.com.google.truth)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.org.mockito.junit.jupiter)
            implementation(libs.org.mockito.kotlin)
            runtimeOnly(libs.org.junit.platform.launcher)
        }
    }
}
