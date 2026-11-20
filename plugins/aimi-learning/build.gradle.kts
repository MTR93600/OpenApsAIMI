// Plugin ML AIMI - MTRDIAB
//
// The pure part of the ML plugin: feature schema, sample buffer, cap, the sample rules (TDD,
// context, filters, corpus) and the bootstrap readers of the stored APS results. Later the
// registry rules. No platform, no database, no coroutines (aimi-domain-import-check below). The AAPS side of the plugin lives in :plugins:ml, which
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
                // Bootstrap (lot L7): the stored APS result JSON is read as a plain JSON tree, so a
                // field that is missing in an old row is "absent", never a failed decode.
                implementation(project.dependencies.platform(libs.kotlinx.serialization.bom))
                implementation(libs.kotlinx.serialization.json)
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
