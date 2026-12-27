import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import java.io.Serializable

/**
 * One module that owns strings.
 *
 * Only the owner and the package are written down. The object names follow from the owner - `sync`
 * gives `SyncStrings` and `SyncStringIds` - so they cannot be spelled two different ways in two places.
 */
data class StringOwnerModule(
    val owner: String,
    val packageName: String,
    /**
     * True for a pump driver module. `:app` puts pump drivers in the `full` and `pumpcontrol`
     * flavors only, so the client flavors must not register it: the import would not resolve.
     */
    val pumpDriver: Boolean = false
) : Serializable {

    /** The generated object of `TextRef` names, for example `SyncStrings`. */
    val objectName: String get() = owner.replaceFirstChar { it.uppercase() } + "Strings"

    /** The generated `name -> R.string id` map, for example `SyncStringIds`. Android only. */
    val idsObjectName: String get() = owner.replaceFirstChar { it.uppercase() } + "StringIds"

    /** The generated `name -> English text` map. Lives in commonMain, so every platform has it. */
    val valuesObjectName: String get() = objectName + "Values"

    companion object {

        // 3: upstream's 2 plus the pumpDriver field of this fork.
        private const val serialVersionUID: Long = 3L
    }
}

/**
 * Every module that owns strings, in one place.
 *
 * ## Why this list exists
 *
 * Each platform has to tell the resolver which module owns which names, and that used to be a hand
 * written list per platform - `MainApp.registerStringOwners()`, its copy in `BaseTestApp`,
 * `IosStringOwners` and `DesktopStringOwners`. Four lists of the same thing, and nothing checked
 * them against each other or against the build.
 *
 * They drifted exactly as you would expect. The desktop one had five of sixteen modules, so the
 * plugin list rendered `objectives_shortname` instead of plugin names - visible only by running it.
 * The Android pair were split across two files for historical reasons, which is its own trap: adding
 * a module meant knowing which of the two to edit.
 *
 * So the list lives here, and each shell gets a registry generated from it rather than a hand written
 * one. A module generates its strings with [registerKeyStrings], which reads its entry from this list,
 * so the two cannot disagree in either direction:
 * - a module that generates strings but is missing here fails the build in [registerKeyStrings];
 * - a module listed here that does not generate strings fails the build in the shells, because the
 *   generated registry imports an object that does not exist.
 *
 * Adding a module with strings means one line here and one [registerKeyStrings] call in its build file.
 */
object StringOwnerModules {

    val ALL: List<StringOwnerModule> = listOf(
        StringOwnerModule("interfaces", "app.aaps.core.interfaces"),
        StringOwnerModule("keys", "app.aaps.core.keys"),
        StringOwnerModule("coreUi", "app.aaps.core.ui"),
        StringOwnerModule("implementation", "app.aaps.implementation"),
        StringOwnerModule("ui", "app.aaps.ui"),
        StringOwnerModule("aps", "app.aaps.plugins.aps"),
        StringOwnerModule("automation", "app.aaps.plugins.automation"),
        StringOwnerModule("calibration", "app.aaps.plugins.calibration"),
        StringOwnerModule("configuration", "app.aaps.plugins.configuration"),
        StringOwnerModule("constraints", "app.aaps.plugins.constraints"),
        StringOwnerModule("main", "app.aaps.plugins.main"),
        StringOwnerModule("ml", "app.aaps.plugins.ml"),
        StringOwnerModule("medtrum", "app.aaps.pump.medtrum", pumpDriver = true),
        StringOwnerModule("sensitivity", "app.aaps.plugins.sensitivity"),
        StringOwnerModule("smoothing", "app.aaps.plugins.smoothing"),
        StringOwnerModule("source", "app.aaps.plugins.source"),
        StringOwnerModule("sync", "app.aaps.plugins.sync"),
        StringOwnerModule("virtual", "app.aaps.pump.virtual")
    )

    /**
     * [ALL] without the pump drivers, for an app built without them (the `aapsclient` flavors).
     * `:pump:virtual` is not a driver in this sense: every flavor has it.
     */
    val WITHOUT_PUMP_DRIVERS: List<StringOwnerModule> = ALL.filterNot { it.pumpDriver }
}

/**
 * Registers [GenerateKeyStringsTask] for this module, with every value taken from the entry for
 * [stringOwner] in [StringOwnerModules.ALL], and adds its output to the source sets that compile it.
 *
 * The strings themselves stay in `src/androidMain/res`, and AAPT keeps resolving them on Android
 * exactly as before. What this adds is a `TextRef` view of them that common code can use.
 */
fun Project.registerKeyStrings(stringOwner: String) {
    val module = StringOwnerModules.ALL.singleOrNull { it.owner == stringOwner }
        ?: throw GradleException(
            "String owner '$stringOwner' of $path is not in StringOwnerModules.ALL (buildSrc). Add it there, " +
                "or no platform shell registers it and its screens show string names instead of text."
        )
    val dirName = module.objectName.replaceFirstChar { it.lowercase() }
    val task = tasks.register<GenerateKeyStringsTask>("generate${module.objectName}") {
        resDir.set(layout.projectDirectory.dir("src/androidMain/res"))
        packageName.set(module.packageName)
        owner.set(module.owner)
        objectName.set(module.objectName)
        idsObjectName.set(module.idsObjectName)
        reportFile.set(layout.buildDirectory.file("reports/$dirName/translations.txt"))
        // Two directories, not one: each half deletes its own directory before it writes, so a shared
        // one would lose the file written first.
        commonOutputDir.set(layout.buildDirectory.dir("generated/$dirName/common"))
        androidOutputDir.set(layout.buildDirectory.dir("generated/$dirName/android"))
    }
    // The names go to commonMain, the R.string id map to androidMain. configureEach rather than a
    // direct lookup, so the order of this call and the module's `kotlin {}` block does not matter.
    extensions.configure<KotlinMultiplatformExtension> {
        sourceSets.matching { it.name == "commonMain" }.configureEach {
            kotlin.srcDir(task.flatMap { it.commonOutputDir })
        }
        sourceSets.matching { it.name == "androidMain" }.configureEach {
            kotlin.srcDir(task.flatMap { it.androidOutputDir })
        }
    }
}

/**
 * Registers [CheckHandTranslationsTask] for this module and makes `check` run it.
 *
 * Only for a module whose own string files are outside Crowdin and are translated by hand. Call it
 * in the module's build file, after [registerKeyStrings]:
 *
 * ```
 * registerKeyStrings("aps")
 * checkHandTranslations()
 * ```
 *
 * It takes no file list. The task asks `crowdin.yml` which of this module's files are already
 * someone else's job and guards the rest, so a new hand-written string file is guarded the day it
 * is added rather than the day somebody remembers to list it.
 *
 * Do NOT call it in a module whose strings nobody translates by hand - the pump drivers, for
 * example. It would fail the build and the only way out would be to translate them.
 */
fun Project.checkHandTranslations(locales: List<String> = listOf("fr-rFR")) {
    val modulePath = path
    val relativeRes = "${modulePath.removePrefix(":").replace(':', '/')}/src/androidMain/res"
    val task = tasks.register<CheckHandTranslationsTask>("checkHandTranslations") {
        resDir.set(layout.projectDirectory.dir("src/androidMain/res"))
        crowdinConfig.set(rootProject.layout.projectDirectory.file("crowdin.yml"))
        valuesPathInCrowdin.set("$relativeRes/values")
        moduleLabel.set(modulePath)
        this.locales.set(locales)
        reportFile.set(layout.buildDirectory.file("reports/handTranslations/report.txt"))
    }
    tasks.matching { it.name == "check" }.configureEach { dependsOn(task) }
}
