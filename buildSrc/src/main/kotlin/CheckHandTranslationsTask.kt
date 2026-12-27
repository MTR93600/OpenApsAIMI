import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Fails the build when a string file this fork translates by hand falls behind its English source.
 *
 * ## Why a task, and not lint or Crowdin
 *
 * Most string files of this app are translated through Crowdin: `crowdin.yml` lists them as
 * sources, translators work there, and the result is written back. Those files need no guard here -
 * a missing translation is Crowdin's own report.
 *
 * The AIMI files are not in that list. Nothing sends them to Crowdin and nothing brings a
 * translation back, so their French is written by hand in the repository. That makes them the only
 * string files where a new English string can stay English for ever and no tool says so:
 * `MissingTranslation` and `ExtraTranslation` lint are switched off for every library module, which
 * [GenerateKeyStringsTask] already notes.
 *
 * So this task guards exactly the gap: the files of a module that Crowdin does NOT own.
 *
 * ## It reads crowdin.yml instead of holding its own list
 *
 * A second list of file names would drift from the first one, and drift in the dangerous direction:
 * a file added to Crowdin later would still be guarded here, and somebody would hand-write a French
 * file that Crowdin then overwrites. Reading [crowdinConfig] means the two cannot disagree. Put a
 * file in `crowdin.yml` and this task steps aside by itself.
 *
 * ## What counts as a failure
 *
 * - a name in the English file with no translation, or a translation of a name that English no
 *   longer has (the second one is rot: it renders nowhere and hides a rename);
 * - a format placeholder that does not survive the translation. `%1$s` dropped from a French
 *   string does not show a shorter sentence, it throws when the screen draws, so this is a crash
 *   and not a cosmetic difference.
 *
 * Pure reading: it writes only [reportFile].
 */
abstract class CheckHandTranslationsTask : DefaultTask() {

    /** The module's `src/androidMain/res` directory. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resDir: DirectoryProperty

    /** The repository's `crowdin.yml`, which says which files are NOT guarded here. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val crowdinConfig: RegularFileProperty

    /**
     * This module's `values` directory, written the way `crowdin.yml` writes a source path, for
     * example `plugins/aps/src/androidMain/res/values`.
     *
     * Taken at configuration time rather than read from `project` while the task runs, because a
     * task that touches `project` in its action cannot be cached by the configuration cache.
     */
    @get:Input
    abstract val valuesPathInCrowdin: Property<String>

    /** The module, for the report and the failure message, for example `:plugins:aps`. */
    @get:Input
    abstract val moduleLabel: Property<String>

    /**
     * The locale folders that must be complete, as Android spells them, for example `fr-rFR`.
     *
     * One entry today. A second hand-kept language would be a second entry, and would have to be
     * complete from the day it is added - a half-written language is worse than none, because the
     * screen then mixes two languages in one sentence.
     */
    @get:Input
    abstract val locales: ListProperty<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun check() {
        val res = resDir.get().asFile
        val base = File(res, "values")
        val ownedByCrowdin = crowdinSources()
        val guarded = base.listFiles { f: File -> f.isFile && f.extension.equals("xml", true) }
            ?.sortedBy { it.name }
            .orEmpty()
            .filter { file -> stringsIn(file).isNotEmpty() }
            .filterNot { file -> "${valuesPathInCrowdin.get()}/${file.name}" in ownedByCrowdin }

        val report = StringBuilder("Hand-written translations of ${moduleLabel.get()}\n\n")
        val problems = mutableListOf<String>()

        guarded.forEach { englishFile ->
            val english = stringsIn(englishFile)
            locales.get().forEach { locale ->
                val translatedFile = File(res, "values-$locale/${englishFile.name}")
                val translated = if (translatedFile.isFile) stringsIn(translatedFile) else emptyMap()
                val missing = english.keys - translated.keys
                val extra = translated.keys - english.keys
                val broken = english.keys.intersect(translated.keys)
                    .filter { placeholders(english.getValue(it)) != placeholders(translated.getValue(it)) }

                val state = if (missing.isEmpty() && extra.isEmpty() && broken.isEmpty()) "complete" else "INCOMPLETE"
                report.append("%-34s %-8s %4d/%d  %s\n".format(englishFile.name, locale, translated.size, english.size, state))

                if (!translatedFile.isFile) {
                    problems += "${englishFile.name}: there is no values-$locale/${englishFile.name}. " +
                        "Crowdin does not translate this file, so its ${english.size} strings have to be written by hand."
                    return@forEach
                }
                if (missing.isNotEmpty()) problems += describe(englishFile.name, locale, "has no translation", missing)
                if (extra.isNotEmpty()) problems += describe(englishFile.name, locale, "is translated but English no longer has it", extra)
                if (broken.isNotEmpty()) problems += describe(
                    englishFile.name, locale,
                    "does not keep the same format placeholders, which throws when the screen draws", broken
                )
            }
        }

        reportFile.get().asFile.apply { parentFile.mkdirs() }.writeText(report.toString())
        if (problems.isNotEmpty()) throw GradleException(
            "Hand-written French is behind English in ${moduleLabel.get()}.\n\n" +
                problems.joinToString("\n\n") + "\n\n" +
                "These files are not in crowdin.yml, so nobody else will translate them. " +
                "Edit the values-<locale> file next to the English one, or add the file to crowdin.yml " +
                "and let Crowdin own it.\nFull report: ${reportFile.get().asFile}"
        )
    }

    /** At most eight names, so a failure stays readable when a whole file is missing. */
    private fun describe(file: String, locale: String, what: String, names: Collection<String>): String {
        val shown = names.sorted().take(8)
        val rest = if (names.size > shown.size) ", and ${names.size - shown.size} more" else ""
        return "$file ($locale): ${names.size} string(s) $what:\n  ${shown.joinToString(", ")}$rest"
    }

    /** Every `source:` path of `crowdin.yml`, without the leading slash. */
    private fun crowdinSources(): Set<String> =
        crowdinConfig.get().asFile.readLines()
            .mapNotNull { Regex("""source:\s*(\S+)""").find(it)?.groupValues?.get(1) }
            .map { it.trim().removePrefix("/") }
            .toSet()

    private fun stringsIn(file: File): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(file)
            .getElementsByTagName("string")
        return (0 until nodes.length).mapNotNull { i ->
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: return@mapNotNull null
            name to node.textContent.orEmpty()
        }.toMap()
    }

    /**
     * The format placeholders of a string, as a sorted list so order may change but the set may not.
     *
     * French often needs a different word order from English, and a numbered placeholder (`%1$s`)
     * exists exactly so a translator can move it. What may not change is which placeholders are
     * there and how many: `%1$s` written twice in English must be written twice in French.
     *
     * The space flag of `java.util.Formatter` (`% d`) is deliberately NOT accepted here. French
     * typography puts a space before a per cent sign, so "80 % du temps" would otherwise read as
     * the placeholder `% d` and fail every correctly written French string. No string in this app
     * uses the space flag, and a per cent sign is far more common than one ever would be.
     */
    private fun placeholders(text: String): List<String> =
        Regex("""%(?:\d+\$)?[-+0,(#]*\d*(?:\.\d+)?[a-zA-Z%]""").findAll(text).map { it.value }.sorted().toList()
}
