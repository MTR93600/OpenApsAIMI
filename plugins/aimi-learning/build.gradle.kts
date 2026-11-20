// Plugin ML AIMI - MTRDIAB
//
// The pure part of the ML plugin: feature schema, sample buffer, cap, and the sample rules (TDD,
// context, filters, corpus). Later the registry rules. No platform, no database, no coroutines
// (aimi-domain-import-check below). The AAPS side of the plugin lives in :plugins:ml, which
// depends on this module.
// Android target: needed because :plugins:ml uses this module from commonMain.
plugins {
    id("kmp-android-library")
}

kotlin {
    android {
        namespace = "app.aaps.plugins.aimilearning"
    }

    jvm {
        compilerOptions {
            jvmTarget.set(Versions.jvmTarget)
        }
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "AimiLearning"
            isStatic = true
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                // Local calendar day and local hour for the TDD rules (pure library, no platform).
                implementation(libs.kotlinx.datetime)
            }
        }
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

apply(from = rootProject.file("plugins/aimi-domain-import-check.gradle.kts"))
