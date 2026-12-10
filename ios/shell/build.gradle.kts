import org.jetbrains.kotlin.gradle.plugin.mpp.Framework
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable
import java.text.SimpleDateFormat
import java.util.Date

plugins {
    kotlin("multiplatform")
    // Metro, because this module does not only link the migrated code, it builds a graph from it.
    alias(libs.plugins.metro)
    // Compose, because this module also hosts AAPS's UI in a UIViewController. Declaring the
    // dependency transitively through :core:ui is not enough: the declarations resolve at compile
    // time, then `ComposeUIViewController` is missing at link time, which surfaces only when the
    // app runs, as an IrLinkageError.
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

// A framework that links every module already migrated to Kotlin Multiplatform.
//
// This module ships no features. It exists to answer one question that compiling klibs cannot:
// does the migrated code actually LINK into an iOS binary? Compilation only checks each module on
// its own, while linking resolves the whole graph at once, so it is the step that finds a missing
// `actual`, a dependency with no Apple artifact, or a symbol nothing provides.
val migratedModules = listOf(
    ":appshell",
    ":core:data",
    ":core:graph",
    ":core:interfaces",
    ":core:keys",
    ":core:nssdk",
    ":core:objects",
    ":core:ui",
    ":core:utils",
    ":database:impl",
    ":database:persistence",
    ":implementation",
    ":plugins:aimi-contracts",
    ":plugins:aimi-engine",
    ":plugins:aimi-io",
    ":plugins:aimi-learning",
    ":plugins:aimi-testkit",
    ":plugins:aps",
    ":plugins:automation",
    ":plugins:calibration",
    ":plugins:configuration",
    ":plugins:constraints",
    ":plugins:dexcom_oneplus",
    // Vendored KEKS authentication. It builds for iOS now that it is Kotlin, so the guard above
    // requires it here. Nothing on the iOS side calls it yet - wiring the ONE+ handshake to it is
    // the next step - but a module that builds for iOS and is not listed is simply absent from the
    // framework, which is the failure this list exists to stop.
    ":plugins:libkeks",
    ":plugins:libre3",
    ":plugins:main",
    ":plugins:ml",
    ":plugins:sensitivity",
    ":plugins:smoothing",
    ":plugins:source",
    ":plugins:sync",
    // These three build for iOS and were never listed. The guard could not say so, because the
    // `.claude` walk above drowned them among ~47 phantom modules, so the real message was never
    // read. Not listing a module that builds for iOS means its code is simply absent from the
    // framework Swift sees - which for `:pump:medtrum:proto` is the whole iOS Medtrum driver.
    ":pump:medtrum",
    ":pump:omnipod:dashctl",
    // Omnipod 5 on top of :pump:omnipod:dashctl: the iOS O5 plugin (step 7 of the O5 port).
    ":pump:omnipod:o5ctl",
    ":pump:ui",
    ":pump:virtual",
    ":shared:clientbindings",
    ":shared:impl",
    ":ui",
    ":workflow"
)

// Whether the migrated API is written into the framework header for Swift to call.
//
// On. Exporting generates an Objective-C header for every public declaration, which is a stricter
// check than linking: a name that is legal in Kotlin can still be illegal in Objective-C. It caught
// `QuickWizardEntry.YES` and `NO`, since both are macros there, and the header came out as
// `int32_t __objc_no`. Those are now ALWAYS and NEVER.
//
// Swift callers see every exported name at once, so a Kotlin class can shadow a system type. AAPS
// has a `Scene`, which hides SwiftUI's, and the app writes `SwiftUI.Scene` to say which it means. A
// real app would export a smaller, chosen surface instead of every module.
val exportMigratedApi = true

// Fails the build when a module gains iOS targets and is not listed above.
//
// The list is written by hand, which is fine for reviewing but useless for noticing. When
// :implementation became multiplatform, this framework carried on linking fourteen modules and
// reported success, so a passing build quietly meant less than it had the day before. That is the
// failure this catches: not a broken build, a shrinking one.
//
// It reads the sibling build files as text rather than inspecting other Gradle projects, because
// inspecting them would couple this module's configuration to theirs and cost project isolation.
val checkMigratedModules = tasks.register("checkMigratedModules") {
    val listed = migratedModules.toSet()
    val buildFiles = rootProject.projectDir.walkTopDown()
        // `.claude` holds agent worktrees - full copies of this repository. Without skipping it the
        // walk finds every copy's build files and demands that ~47 phantom modules be listed here,
        // so the task can never pass on a machine that has ever run an agent. It is not a module
        // directory and never contains one.
        .onEnter { it.name != "build" && it.name != ".git" && it.name != ".claude" }
        .filter { it.name == "build.gradle.kts" }
        .toList()
    val rootDir = rootProject.projectDir

    doLast {
        val withIosTargets = buildFiles
            // Skip comment lines: a doc line that merely mentions the target used to count as
            // declaring it, which is how a KDoc in :appshell once made this fail.
            // A module builds for iOS when it declares the target itself, or applies
            // kmp-android-library, which declares it for the module.
            .filter { f ->
                f.readLines().any { line ->
                    val t = line.trimStart()
                    !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") &&
                        (t.contains("iosArm64()") || t.contains("id(\"kmp-android-library\")"))
                }
            }
            .map { ":" + it.parentFile.relativeTo(rootDir).invariantSeparatorsPath.replace('/', ':') }
            // :ios:shell is this module. :shared:tests builds for iOS so that shared test fixtures
            // are available to common tests, but it is fixtures, not product - linking it would put
            // test helpers into the framework header Swift sees. :pump:omnipod:dashctl:emulator is the
            // simulated Dash pod, for the same reason: only the tests of this module use it.
            .filterNot {
                it == ":ios:shell" || it == ":shared:tests" || it == ":pump:omnipod:dashctl:emulator"
            }
            .toSet()

        val missing = withIosTargets - listed
        val stale = listed - withIosTargets
        check(missing.isEmpty() && stale.isEmpty()) {
            buildString {
                appendLine("ios/shell no longer covers every module that builds for iOS.")
                if (missing.isNotEmpty()) appendLine("  add to migratedModules:    " + missing.sorted().joinToString())
                if (stale.isNotEmpty()) appendLine("  no longer builds for iOS:  " + stale.sorted().joinToString())
                append("Keep ShellInfo.LINKED_MODULES in step as well.")
            }
        }
    }
}

tasks.matching { it.name.startsWith("linkDebugFramework") }.configureEach { dependsOn(checkMigratedModules) }

/**
 * The same build stamp `:app` puts in BuildConfig.BUILDVERSION: short commit and date.
 *
 * Takes the commit from [gitHead] rather than asking git again, so the stamp and
 * `GeneratedBuildInfo.HEAD` can never disagree about which commit this is. They did: this had its
 * own copy of the call that ignored the exit code, so a build outside a work tree stamped itself
 * "-2026.11.03" with no commit at all while HEAD correctly said the commit was unknown.
 */
fun buildStamp(): String = gitHead() + "-" + SimpleDateFormat("yyyy.MM.dd").format(Date())

/**
 * The short commit, the same shape `:app` puts in BuildConfig.HEAD. From buildSrc `Git.kt`, shared
 * with the other shells, so it excludes the `ios-testflight-*` tags too: such a tag names one past
 * submission, not this build.
 */
fun gitHead(): String = providers.gitDescribe()

/** The version this build reports, from the same constant the Android app uses. */
val generateIosBuildInfo = tasks.register<GenerateBuildInfoTask>("generateIosBuildInfo") {
    version.set(Versions.appVersion)
    buildStamp.set(buildStamp())
    platform.set("iOS")
    packageName.set("app.aaps.ios.shell.config")
    // So a crash report names the commit, the repository and whether the tree was clean - the three
    // things that tell an upstream report from a fork's. Android has sent these since 2019.
    head.set(gitHead())
    gitRemote.set(providers.gitRemoteUrl())
    committed.set(providers.gitAllCommitted())
    outputDir.set(layout.buildDirectory.dir("generated/buildInfo"))
}

/**
 * The version numbers Xcode reads, written where `Signing.xcconfig` includes them.
 *
 * Not committed - it is generated, and a stale committed copy would be a build number that no longer
 * increases. Run this before archiving for TestFlight; `Signing.xcconfig` includes it optionally, so
 * a clone that has never run it still builds with the project's own defaults.
 */
val generateIosVersionXcconfig = tasks.register<GenerateVersionXcconfigTask>("generateIosVersionXcconfig") {
    version.set(Versions.appVersion)
    buildNumber.set(GenerateVersionXcconfigTask.buildNumberFor(System.currentTimeMillis()))
    // Read, not written: the task checks that the version typed into the targets as the fallback
    // still matches this one, because nothing else would notice when they drift apart.
    projectFile.set(layout.projectDirectory.file("../app/AAPS.xcodeproj/project.pbxproj"))
    // Hard failure on CI, a warning on a developer's machine. Every CI provider sets this.
    strict.set(providers.environmentVariable("CI").map { it.isNotBlank() }.orElse(false))
    outputFile.set(layout.projectDirectory.file("../app/Version.xcconfig"))
    outputs.upToDateWhen { false } // the build number is the clock; never reuse a previous run
}

/**
 * Which module owns which strings, generated rather than hand written.
 *
 * The list is `StringOwnerModules.ALL`, shared with `:app` and the desktop shell, so the three
 * platforms cannot drift - which they had: the desktop copy carried five of sixteen modules.
 */
val generateIosStringOwners = tasks.register<GenerateStringOwnerRegistryTask>("generateIosStringOwners") {
    owners.set(StringOwnerModules.ALL)
    packageName.set("app.aaps.ios.shell.di")
    objectName.set("GeneratedStringOwners")
    // Text, not resource ids: there is no AAPT table on Apple.
    useResourceIds.set(false)
    outputDir.set(layout.buildDirectory.dir("generated/stringOwners"))
}

kotlin {
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { target ->
        target.binaries.framework {
            baseName = "AapsShared"
            // Static: nothing here is loaded at runtime by another framework, and a static link
            // reports an unresolved symbol as a build error instead of deferring it to app start.
            isStatic = true

            if (exportMigratedApi) {
                migratedModules.forEach { export(project.dependencies.project(it)) }
            }
        }
    }

    sourceSets {
        iosMain { kotlin.srcDir(generateIosStringOwners); kotlin.srcDir(generateIosBuildInfo) }

        commonMain {
            dependencies {
                // `api`, not `implementation`: a module can only be exported to the framework when
                // it is part of this module's own API, and `exportMigratedApi` turns that on.
                migratedModules.forEach { api(project.dependencies.project(it)) }

                // Named here rather than inherited, so the iOS parts of Compose are in the link.
                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.ui)
                implementation(libs.jetbrains.compose.material3)
            }
        }

        // Runs on the simulator through :ios:shell:iosSimulatorArm64Test. These cover the same
        // ground the on screen checks do, but a machine reads the result instead of a person.
        iosTest {
            dependencies {
                implementation(kotlin("test"))
                // runTest, because everything the repository exposes is a suspend function.
                implementation(libs.kotlinx.coroutines.test)
                // The simulated Omnipod Dash pod, for the end-to-end test through the real command queue.
                implementation(project(":pump:omnipod:dashctl:emulator"))
            }
        }
    }
}

// :plugins:aps has a cinterop of TensorFlow Lite C, so a binary that links the app graph gets the
// same archive as the :plugins:aps tests: here, the test binary. AapsShared itself is a static
// framework, so the app gets the archive from the Xcode project (OTHER_LDFLAGS) instead.
// The archives are built by plugins/aps/src/tfliteParity/build-uam24-*.sh.
// Since 2026-12-09 no app code calls TensorFlow Lite (the UAM model is a pure function). This
// wiring stays until the iOS app is built with Xcode without the archive.
kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val libDir = when (name) {
        "iosArm64" -> "tflite-24-device-arm64"
        "iosSimulatorArm64" -> "tflite-24-sim-arm64"
        else -> return@configureEach
    }
    val staticLib = project(":plugins:aps").layout.buildDirectory.file("$libDir/libtensorflow-lite.a").get().asFile.absolutePath
    binaries.withType<TestExecutable>().configureEach {
        linkerOpts("-force_load", staticLib, "-lc++", "-framework", "CoreFoundation")
    }
}

// The AIMI ML kernel (Rust, :plugins:ml) is in the dose path, so every binary that links the app
// graph needs libaimi_kernel.a, like TensorFlow Lite above. The test binary gets it here. AapsShared
// is static and cannot carry it, so the Xcode project links the archive (OTHER_LDFLAGS); the framework
// link only depends on the task, so the file exists when Xcode links the app. A build without Rust
// gets a placeholder archive and the "not available" kernel (see plugins/ml/build.gradle.kts).
kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    if (name != "iosArm64" && name != "iosSimulatorArm64") return@configureEach
    val kernelTask = ":plugins:ml:aimiKernelForApp${name.replaceFirstChar { it.uppercase() }}"
    val kernelLib = project(":plugins:ml").layout.buildDirectory.file("aimi-kernel/$name/libaimi_kernel.a").get().asFile.absolutePath
    binaries.withType<TestExecutable>().configureEach {
        linkerOpts(kernelLib)
        linkTaskProvider.configure { dependsOn(kernelTask) }
    }
    binaries.withType<Framework>().configureEach {
        linkTaskProvider.configure { dependsOn(kernelTask) }
    }
}
