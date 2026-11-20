// Plugin ML AIMI - MTRDIAB
//
// The AAPS side of the ML plugin: plugin class, MlSmbAdjuster implementation, writing of the
// samples. The pure rules live in :plugins:aimi-learning. Hosts (AIMI, OpenAPS SMB) never depend
// on this module: they only see MlSmbAdjuster in :core:interfaces.
// Not named "aimi-..." on purpose: :appshell skips every :plugins:aimi-* module (engine libraries).
plugins {
    id("kmp-android-library")
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.metro)
}

registerKeyStrings("ml")

kotlin {
    android {
        namespace = "app.aaps.plugins.ml"
        androidResources { enable = true }
        withHostTest {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":core:data"))
                implementation(project(":core:interfaces"))
                implementation(project(":plugins:aimi-learning"))
                // The status screen: AapsCard, AapsSpacing, stringResource, ComposablePluginContent.
                implementation(project(":core:ui"))

                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.ui)
                implementation(libs.jetbrains.compose.material3)
                implementation(libs.jetbrains.compose.material.icons.extended)
                // The multiplatform lifecycle, as in :plugins:calibration: ViewModel, viewModelScope
                // and collectAsStateWithLifecycle, so the screen is not pinned to Android.
                implementation(libs.jetbrains.lifecycle.viewmodel.compose)
                implementation(libs.jetbrains.lifecycle.runtime.compose)
                implementation(libs.kotlinx.datetime)
            }
        }
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}
