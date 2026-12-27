plugins {
    id("kmp-android-library")
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    // Metro, so this module can wire its own Android entry points.
    alias(libs.plugins.metro)
    // The serialization compiler plugin, for the `@Serializable` types of the AIMI replay capture
    // (openAPSAIMI/parity). The runtime library was on the classpath already.
    id("kotlinx-serialization")
}

registerKeyStrings("aps")
// The AIMI strings of this module are not in crowdin.yml, so their French is written by hand.
// This fails the build when English gains a string that French has not got.
checkHandTranslations()

kotlin {
    android {
        namespace = "app.aaps.plugins.aps"
        androidResources { enable = true }
        // isIncludeAndroidResources is what makes Robolectric work - see :core:ui for the detail.
        withHostTest {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    // The iOS and jvm targets come from the kmp-android-library convention.
    // Explicit: the manual dependsOn below would otherwise switch the automatic hierarchy off
    // and silently unwire iosMain.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // Hold wiring lives here so the Android variant of :plugins:aps does not depend on
        // :plugins:aimi-engine (that module has no Android target, and the Android tick is unchanged).
        val appleJvmMain = create("appleJvmMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation(project(":plugins:aimi-contracts"))
                implementation(project(":plugins:aimi-engine"))
                implementation(project(":database:impl"))
                implementation(project(":database:persistence"))
            }
        }
        jvmMain.get().dependsOn(appleJvmMain)
        iosMain.get().dependsOn(appleJvmMain)

        iosMain {
            dependencies {
                // Darwin runs on NSURLSession, so an iOS build gets the system's own connection
                // handling rather than a second HTTP stack. Same engine :core:nssdk already picked.
                // ktor-client-core itself arrives through :core:nssdk, which exposes it with `api`.
                implementation(libs.io.ktor.client.darwin)
            }
        }

        val appleJvmTest = create("appleJvmTest") {
            dependsOn(commonTest.get())
            dependencies {
                implementation(kotlin("test"))
                implementation(project(":plugins:aimi-testkit"))
            }
        }
        jvmTest.get().dependsOn(appleJvmTest)
        // src/tfliteParity/kotlin: the tests of the UAM model as a pure function (UamPureModelTest,
        // UamTruthVectorsTest) and their reference vectors. The same files run on the JVM, on the
        // Android host and on the iOS simulator. No TensorFlow Lite library is used: the folder keeps
        // its name because the vectors came from TensorFlow Lite 2.4.0.
        // src/tfliteJvm/kotlin: the JVM reader of the files of src/tfliteParity (the iOS one is in iosTest).
        jvmTest {
            kotlin.srcDir("src/tfliteParity/kotlin")
            kotlin.srcDir("src/tfliteJvm/kotlin")
            dependencies {
                implementation(libs.androidx.sqlite.bundled)
            }
        }
        iosTest.get().dependsOn(appleJvmTest)
        iosTest.get().kotlin.srcDir("src/tfliteParity/kotlin")

        commonMain {
            dependencies {
                implementation(project(":core:data"))
                implementation(project(":core:interfaces"))
                implementation(project(":core:keys"))
                implementation(project(":core:nssdk"))
                implementation(project(":core:objects"))
                implementation(project(":core:utils"))
                implementation(project(":core:ui"))
                // Only for AimiParityCaptureBuilder, the one builder of parity captures that both
                // phones share. Not a new module edge for the module: it already depends on this
                // module in appleJvmMain and androidMain. The same build, now seen by commonMain.
                implementation(project(":plugins:aimi-contracts"))
                // The profile viewer of the Autotune screen. Was on androidMain until Autotune moved here.
                implementation(project(":core:graph"))

                implementation(libs.androidx.collection)
                implementation(libs.jetbrains.lifecycle.runtime.compose)
                implementation(libs.com.patrykandpatrick.vico.compose)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.datetime)
                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.ui.tooling.preview)
                api(kotlin("reflect"))
            }
        }

        androidMain {
            dependencies {
                // AimiParityCaptureHook turns the real Android tick into contract types so the run
                // can be replayed against the shared engine. That hook is the thing that proves the
                // two platforms agree, so it has to sit beside the Android tick it captures.
                // :plugins:aimi-contracts has no Android target and does not need one: an Android
                // consumer resolves its jvm variant, the same way :core:data is consumed here.
                implementation(project(":plugins:aimi-contracts"))
                // ONNX Runtime for OrefOnnxScorer's hypo/hyper/bg-change classifiers (assets/oref/*.onnx).
                // Dropped when upstream rewrote this module for KMP, restored here because the exported
                // models stay. Android only.
                implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
                // Health Connect for AIMIPhysioDataRepositoryMTR's HRV/sleep/temperature/steps read path.
                // Same story: dropped in the KMP rewrite, restored for the same reason.
                implementation("androidx.health.connect:connect-client:1.1.0")
                // Compose preview comes from commonMain (jetbrains ui-tooling-preview). The androidx
                // alias is gone from the catalog since dev dropped the androidx Compose BOM.
                implementation(libs.androidx.work.runtime)
                // APS (it should be androidTestImplementation but it doesn't work)
                runtimeOnly(libs.org.mozilla.rhino)
            }
        }

        // Hand written rather than taken from test-module-dependencies, which applies
        // com.android.library and so cannot be used here. Same approach as :plugins:main.
        // Tests of commonMain classes belong here, not in androidHostTest: that source set runs on the
        // JVM only, so code that ships to iOS would be verified on Android alone. Mockito is JVM
        // only, so anything moved here uses hand written fakes instead.
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        getByName("androidHostTest") {
            kotlin.srcDir("src/tfliteParity/kotlin")
            kotlin.srcDir("src/tfliteJvm/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(project(":shared:tests"))
                // AndroidAutotuneFileStore, which AutotuneFSTest runs for real. Already on the test runtime
                // classpath through :shared:tests.
                implementation(project(":implementation"))
                implementation(project(":pump:virtual"))
                implementation(libs.org.junit.jupiter)
                implementation(libs.org.junit.jupiter.api)
                implementation(libs.org.mockito.junit.jupiter)
                implementation(libs.org.mockito.kotlin)
                implementation(libs.com.google.truth)
                implementation(libs.kotlinx.coroutines.test)
                // Compose UI tests (AutotuneScreenTest). Restated from compose-test-module-dependencies,
                // which applies com.android.library and so cannot be used here.
                implementation(libs.jetbrains.compose.ui.test.junit4)
                implementation(libs.androidx.compose.ui.test.manifest)
                implementation(libs.org.robolectric)
                // The real org.json: isReturnDefaultValues makes the platform stub answer null rather
                // than throwing, which NPEs the shared profile fixtures.
                implementation(libs.org.json.android)
                runtimeOnly(libs.org.mozilla.rhino)
                runtimeOnly(libs.org.junit.vintage.engine)
                runtimeOnly(libs.org.junit.platform.launcher)
            }
        }
    }
}

// The tests of src/tfliteParity read these files by their path when they run (JVM, Android host
// and iOS simulator). Gradle must know them as inputs of every test task. Without this, a test run
// after a change of a file only is reported as up to date, or taken from the build cache, and is
// green without having read the new file.
//
// The environment variable that makes UamDoseStepsVectorsTest write its file again is an input
// too. Without this, a write run right after a normal run is reported as up to date and writes
// nothing.
val aimiUamVectorsWrite = providers.environmentVariable("AIMI_UAM_VECTORS_WRITE").orElse("not set")
tasks.withType<AbstractTestTask>().configureEach {
    inputs.files(
        layout.projectDirectory.file("src/tfliteParity/modelUAM.tflite"),
        layout.projectDirectory.file("src/tfliteParity/vectors.txt"),
        layout.projectDirectory.file("src/tfliteParity/uam_truth_vectors.txt"),
        layout.projectDirectory.file("src/tfliteParity/uam_dose_steps.txt"),
    )
        .withPropertyName("uamParityFiles")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("aimiUamVectorsWrite", aimiUamVectorsWrite)
}
