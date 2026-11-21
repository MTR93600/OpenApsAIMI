// Plugin ML AIMI - MTRDIAB
//
// The AAPS side of the ML plugin: plugin class, MlSmbAdjuster implementation, writing of the
// samples. The pure rules live in :plugins:aimi-learning. Hosts (AIMI, OpenAPS SMB) never depend
// on this module: they only see MlSmbAdjuster in :core:interfaces.
// Not named "aimi-..." on purpose: :appshell skips every :plugins:aimi-* module (engine libraries).
//
// This module also owns the native Rust kernel (rust/aimi-ml, crate aimi-ml-ffi, library
// libaimi_kernel). See "Native kernel" at the end of this file.
import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import java.io.File
import java.util.Locale
import java.util.Properties
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable

plugins {
    id("kmp-android-library")
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.metro)
}

registerKeyStrings("ml")

// ---------------------------------------------------------------------------------------------
// Native kernel: can this machine build it?
//
// The kernel is built by cargo, only when cargo and the Rust target are installed. Otherwise the
// build goes on without it and prints a warning:
// - Android: no libaimi_kernel.so in the APK; the JNI kernel then reports "not available".
// - iOS: the iosMain code that calls the C functions is left out, and a "not available" kernel
//   is compiled in its place (src/iosKernelMissing).
// JVM and Android host unit tests never need the native library.
// Turn it off on purpose with -PaimiMl.nativeKernel=false.
// ---------------------------------------------------------------------------------------------

val rustWorkspace: File = rootProject.layout.projectDirectory.dir("rust/aimi-ml").asFile
val kernelHeaderDir: File = rustWorkspace.resolve("aimi-ml-ffi/include")
val nativeKernelWanted = (findProperty("aimiMl.nativeKernel") as String?)?.toBoolean() ?: true
val isWindows = System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")
val exeSuffix = if (isWindows) ".exe" else ""

/** The cargo program: $CARGO, then ~/.cargo/bin, then the PATH. Null when none is found. */
fun findCargo(): File? {
    val candidates = mutableListOf<File>()
    System.getenv("CARGO")?.let { candidates += File(it) }
    System.getenv("CARGO_HOME")?.let { candidates += File(it, "bin/cargo$exeSuffix") }
    candidates += File(System.getProperty("user.home"), ".cargo/bin/cargo$exeSuffix")
    System.getenv("PATH")?.split(File.pathSeparator)?.forEach { candidates += File(it, "cargo$exeSuffix") }
    return candidates.firstOrNull { it.isFile && it.canExecute() }
}

val cargoExe: File? = if (nativeKernelWanted && rustWorkspace.isDirectory) findCargo() else null

/** The Rust sysroot of the toolchain cargo uses, or null. */
val rustSysroot: File? = cargoExe?.let { cargo ->
    val rustc = File(cargo.parentFile, "rustc$exeSuffix")
    if (!rustc.canExecute()) return@let null
    val result = providers.exec {
        commandLine(rustc.absolutePath, "--print", "sysroot")
        workingDir = rustWorkspace
        isIgnoreExitValue = true
    }
    if (result.result.get().exitValue != 0) null else File(result.standardOutput.asText.get().trim())
}

fun rustTargetInstalled(target: String): Boolean = rustSysroot?.resolve("lib/rustlib/$target/lib")?.isDirectory == true

/** Android ABI folder to Rust target, and the target name of the NDK clang. */
data class AndroidAbi(val abi: String, val rustTarget: String, val clangTarget: String)

val androidAbis = listOf(
    AndroidAbi("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
    AndroidAbi("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"),
    AndroidAbi("x86_64", "x86_64-linux-android", "x86_64-linux-android"),
)

/** The NDK clang folder: -PaimiMl.ndkVersion, else the newest NDK of the Android SDK. */
fun findNdkBin(): File? {
    val localProps = Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.isFile) f.inputStream().use { load(it) }
    }
    val sdk = listOfNotNull(localProps.getProperty("sdk.dir"), System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"))
        .map(::File).firstOrNull { it.isDirectory }
    val ndkRoot = System.getenv("ANDROID_NDK_HOME")?.let(::File)?.takeIf { it.isDirectory }
        ?: sdk?.resolve("ndk")?.let { ndks ->
            val wanted = findProperty("aimiMl.ndkVersion") as String?
            if (wanted != null) ndks.resolve(wanted).takeIf { it.isDirectory }
            else ndks.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
        }
    val os = System.getProperty("os.name").lowercase(Locale.ROOT)
    val host = when {
        os.contains("mac") -> "darwin-x86_64"
        os.contains("windows") -> "windows-x86_64"
        else -> "linux-x86_64"
    }
    return ndkRoot?.resolve("toolchains/llvm/prebuilt/$host/bin")?.takeIf { it.isDirectory }
}

val ndkBin: File? = if (cargoExe != null) findNdkBin() else null
val androidKernel: Boolean = cargoExe != null && ndkBin != null && androidAbis.all { rustTargetInstalled(it.rustTarget) }
val iosRustTargets = mapOf("iosArm64" to "aarch64-apple-ios", "iosSimulatorArm64" to "aarch64-apple-ios-sim")
val iosKernel: Boolean = cargoExe != null && iosRustTargets.values.all { rustTargetInstalled(it) }

if (nativeKernelWanted) {
    val why = when {
        !rustWorkspace.isDirectory -> "rust/aimi-ml is missing"
        cargoExe == null -> "cargo not found (install Rust with rustup)"
        rustSysroot == null -> "rustc --print sysroot failed"
        else -> null
    }
    if (!androidKernel) {
        logger.warn(
            "w: AIMI ML kernel: Android library NOT built, the APK has no libaimi_kernel.so. " +
                (why ?: if (ndkBin == null) "Android NDK not found." else "Missing Rust targets: " +
                    androidAbis.map { it.rustTarget }.filterNot(::rustTargetInstalled).joinToString()) +
                " (rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android)"
        )
    }
    if (!iosKernel) {
        logger.warn(
            "w: AIMI ML kernel: iOS library NOT built, iOS gets the 'not available' kernel. " +
                (why ?: "Missing Rust targets: " + iosRustTargets.values.filterNot(::rustTargetInstalled).joinToString()) +
                " (rustup target add aarch64-apple-ios aarch64-apple-ios-sim)"
        )
    }
}

/**
 * Runs `cargo rustc --release` on aimi-ml-ffi for each Rust target and copies the library to
 * [outputDir]. Cargo keeps its own build cache in rust/aimi-ml/target (git ignores it), so a
 * second run only checks that nothing changed.
 */
abstract class CargoKernelBuild @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {

    @get:Input abstract val cargo: Property<String>

    /** Rust target to the path of the library inside [outputDir]. */
    @get:Input abstract val targets: MapProperty<String, String>

    /** `cdylib` (Android .so) or `staticlib` (iOS .a). */
    @get:Input abstract val crateType: Property<String>

    /** Cargo features, comma separated, maybe empty. */
    @get:Input abstract val features: Property<String>

    @get:Input abstract val cargoEnvironment: MapProperty<String, String>

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val rustSources: ConfigurableFileCollection

    @get:Internal abstract val workspaceDir: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val ws = workspaceDir.get().asFile
        val fileName = if (crateType.get() == "cdylib") "libaimi_kernel.so" else "libaimi_kernel.a"
        val out = outputDir.get().asFile
        out.deleteRecursively()
        for ((rustTarget, relative) in targets.get()) {
            val args = mutableListOf(
                cargo.get(), "rustc", "--locked", "--release", "-p", "aimi-ml-ffi", "--lib",
                "--target", rustTarget, "--crate-type", crateType.get(),
            )
            if (features.get().isNotEmpty()) args += listOf("--features", features.get())
            execOps.exec {
                workingDir = ws
                environment(cargoEnvironment.get())
                commandLine(args)
            }
            ws.resolve("target/$rustTarget/release/$fileName").copyTo(out.resolve(relative), overwrite = true)
        }
    }
}

fun CargoKernelBuild.commonCargoSetup() {
    group = "aimi ml"
    cargo.set(cargoExe!!.absolutePath)
    workspaceDir.set(rustWorkspace)
    rustSources.from(
        fileTree(rustWorkspace) {
            include("Cargo.toml", "Cargo.lock", "*/Cargo.toml", "*/src/**", "*/include/**")
        }
    )
}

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
        // One of the two iOS kernels, chosen above: the cinterop one, or the "not available" one.
        iosMain {
            kotlin.srcDir(if (iosKernel) "src/iosKernelNative/kotlin" else "src/iosKernelMissing/kotlin")
        }
        iosTest {
            kotlin.srcDir(if (iosKernel) "src/iosKernelNativeTest/kotlin" else "src/iosKernelMissingTest/kotlin")
        }
    }

    // iOS: cinterop on aimi_ml.h, and libaimi_kernel.a linked into the test binaries. The iOS app
    // framework (:ios:shell, static) does not link it: nothing outside this module calls the kernel
    // yet. When the dose path uses it, the Xcode project must add the archive (OTHER_LDFLAGS), as it
    // does for TensorFlow Lite.
    targets.withType<KotlinNativeTarget>().configureEach {
        val rustTarget = iosRustTargets[name] ?: return@configureEach
        if (!iosKernel) return@configureEach
        val targetName = name
        val outDir = layout.buildDirectory.dir("aimi-kernel/$targetName")
        val cargoTask = tasks.register<CargoKernelBuild>("buildAimiKernel${targetName.replaceFirstChar { it.uppercase() }}") {
            description = "Builds libaimi_kernel.a for $targetName with cargo"
            commonCargoSetup()
            targets.put(rustTarget, "libaimi_kernel.a")
            crateType.set("staticlib")
            features.set("")
            outputDir.set(outDir)
        }
        compilations.getByName("main").cinterops.create("aimiKernel") {
            definitionFile.set(layout.projectDirectory.file("src/nativeInterop/cinterop/aimi_kernel.def"))
            includeDirs(kernelHeaderDir)
        }
        val staticLib = outDir.get().file("libaimi_kernel.a").asFile.absolutePath
        binaries.withType<TestExecutable>().configureEach {
            linkerOpts(staticLib)
            linkTaskProvider.configure { dependsOn(cargoTask) }
        }
    }
}

// Android: one .so per ABI, given to AGP as generated jniLibs of this library. AGP builds it only
// when a task packages native libraries (an APK or AAR), never for unit tests.
if (androidKernel) {
    val ndk = ndkBin!!
    val clangSuffix = if (isWindows) ".cmd" else ""
    val androidKernelTask = tasks.register<CargoKernelBuild>("buildAimiKernelAndroid") {
        description = "Builds libaimi_kernel.so for each Android ABI with cargo and the NDK"
        commonCargoSetup()
        crateType.set("cdylib")
        features.set("jni")
        for (abi in androidAbis) {
            targets.put(abi.rustTarget, "${abi.abi}/libaimi_kernel.so")
            val envName = abi.rustTarget.uppercase(Locale.ROOT).replace('-', '_')
            cargoEnvironment.put(
                "CARGO_TARGET_${envName}_LINKER",
                ndk.resolve("${abi.clangTarget}${Versions.minSdk}-clang$clangSuffix").absolutePath,
            )
            // 16 KB pages (Android 15 and later). NDK r28 does it already; this keeps it with older NDKs.
            cargoEnvironment.put("CARGO_TARGET_${envName}_RUSTFLAGS", "-C link-arg=-Wl,-z,max-page-size=16384")
        }
        outputDir.set(layout.buildDirectory.dir("aimi-kernel/jniLibs"))
    }
    extensions.configure<KotlinMultiplatformAndroidComponentsExtension> {
        onVariants { variant ->
            val jniLibs = variant.sources.jniLibs
            if (jniLibs == null) {
                logger.warn("w: AIMI ML kernel: AGP gives no jniLibs source for ${variant.name}; libaimi_kernel.so is not packaged")
            } else {
                jniLibs.addGeneratedSourceDirectory(androidKernelTask, CargoKernelBuild::outputDir)
            }
        }
    }
}
