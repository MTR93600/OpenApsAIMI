package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.RT
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The behaviour lock of step C2 of the Rust port (`docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`).
 *
 * Every tick of every scenario of [AimiReplayScenarios.allWithNoModelTwins] is run on the real `determine_basal`, and
 * what it gives is compared with two files in `src/androidHostTest/resources/aimi-dose-lock/`:
 * - `numbers.txt`: every field of the result that is not a text for a person, the preference
 *   writes of the tick, its database writes, its calls to notifications, alarms and reports, the
 *   lines it gives to the report journal (as side effects, after the calls), its file writes (the
 *   operation, the file, and the length and a hash of the content), its writes to the key-value
 *   cache and the id of each notification.
 *   A `Double` is written as its raw bits in hex, with the readable value beside it;
 * - `texts.txt`: the text fields of the result (`reason`, `consoleLog`, `consoleError`, `aimilog`
 *   and `learnersInfo`).
 *
 * There is one test for each file. So a run shows at once whether a change touched the numbers
 * or only the texts.
 *
 * **A refactor must not change these files.** Step C2 moves code inside the dose path (database
 * reads, clock reads, learners), and each such move must leave every line here as it is.
 *
 * When a real change of the algorithm changes them, write the files again in the same commit,
 * and note the change in section 13 of `docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, so that
 * it is carried over to the Rust core.
 *
 * To write the files again, run this test with the environment variable `AIMI_DOSE_LOCK_WRITE=1`.
 * Such a run always fails, so that it can never be taken for a green run.
 *
 * Not locked: `RT.aimiAdaptationStatus`. It is not part of the JSON form of the result.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiDoseLockTest {

    @Test
    fun `the numbers and the effects of every tick are the locked ones`() {
        checkAgainstLock(NUMBERS_FILE, "numbers and effects") { session, tick -> numberLines(session, tick) }
    }

    @Test
    fun `the texts of every tick are the locked ones`() {
        checkAgainstLock(TEXTS_FILE, "texts") { session, tick -> textLines(session.session.results[tick]) }
    }

    /** One recorded scenario. */
    private class LockedSession(val scenario: AimiReplayScenario, val session: AimiRigSession)

    /** One line of a lock file: [name] of tick [tick] of the scenario [scenario], and its value as text. */
    private data class LockLine(val scenario: String, val tick: Int, val name: String, val value: String) {

        val place: String
            get() = "scenario '$scenario', tick $tick, field $name"
    }

    private fun checkAgainstLock(fileName: String, what: String, linesOfTick: (LockedSession, Int) -> List<Pair<String, String>>) {
        val now = sessions.flatMap { locked ->
            locked.scenario.ticks.indices.flatMap { tick ->
                linesOfTick(locked, tick).map { (field, value) -> LockLine(locked.scenario.name, tick, field, value) }
            }
        }
        val file = File(LOCK_DIRECTORY, fileName)
        if (System.getenv(WRITE_VARIABLE) == "1") {
            file.parentFile.mkdirs()
            file.writeText(lockText(what, now))
            fail("$WRITE_VARIABLE is set: ${file.path} was written again with ${now.size} lines. This run is not a check. Run the test again without the variable.")
        }
        if (!file.exists()) fail("The lock file ${file.absolutePath} is missing. Run this test once with $WRITE_VARIABLE=1 to write it.")
        val locked = parseLock(file.readLines())
        val lockedByPlace = locked.associateBy { it.place }
        val nowByPlace = now.associateBy { it.place }
        val differences = now.filter { lockedByPlace[it.place]?.value != it.value }.map { line ->
            "${line.place}: locked ${lockedByPlace[line.place]?.value ?: "(no such line)"} | now ${line.value}"
        } + locked.filter { it.place !in nowByPlace }.map { line -> "${line.place}: locked ${line.value} | now (no such line)" }
        // Every difference as a file, for the person who has to explain each changed line.
        val report = File(REPORT_DIRECTORY, "$fileName-differences.txt")
        report.parentFile.mkdirs()
        report.writeText(differences.joinToString("\n"))
        if (differences.isNotEmpty()) {
            fail(
                "The $what of the dose path changed: ${differences.size} of ${now.size} lines differ from ${file.path}.\n" +
                    "First difference: ${differences.first()}\n" +
                    "Next differences:\n" + differences.drop(1).take(SHOWN_DIFFERENCES).joinToString("\n") { "  $it" } + "\n" +
                    "A refactor must not change this. For a wanted change of the algorithm, see the comment of AimiDoseLockTest."
            )
        }
    }

    private fun lockText(what: String, lines: List<LockLine>): String = buildString {
        appendLine("# Dose lock of AIMI: the $what of every tick of the synthetic scenarios.")
        appendLine("# Written by AimiDoseLockTest. Do not edit by hand. See the comment of that test.")
        var header = ""
        for (line in lines) {
            val ownHeader = "[${line.scenario} | tick ${line.tick}]"
            if (ownHeader != header) {
                header = ownHeader
                appendLine()
                appendLine(header)
            }
            appendLine("${line.name} = ${line.value}")
        }
    }

    private fun parseLock(lines: List<String>): List<LockLine> {
        val result = mutableListOf<LockLine>()
        var scenario = ""
        var tick = -1
        for (line in lines) {
            when {
                line.isEmpty() || line.startsWith("#") -> Unit
                line.startsWith("[") -> {
                    scenario = line.substring(1).substringBeforeLast(HEADER_SEPARATOR)
                    tick = line.substringAfterLast(HEADER_SEPARATOR).removeSuffix("]").toInt()
                }

                else                                   -> result += LockLine(scenario, tick, line.substringBefore(FIELD_SEPARATOR), line.substringAfter(FIELD_SEPARATOR))
            }
        }
        return result
    }

    /** A `Double` as its raw bits, with the readable value beside it. */
    private fun bitsText(value: Double): String = "0x" + value.toRawBits().toULong().toString(16).padStart(16, '0') + " ($value)"

    private fun leafText(path: String, descriptor: SerialDescriptor, element: JsonPrimitive, tickTimeMs: Long): String = when {
        element is JsonNull                                                              -> "null"
        path in TIME_FIELDS                                                              -> "tick time + ${RT.TimestampToIsoSerializer.fromISODateString(element.content) - tickTimeMs} ms"
        descriptor.kind == PrimitiveKind.DOUBLE || descriptor.kind == PrimitiveKind.FLOAT -> bitsText(element.content.toDouble())
        else                                                                             -> element.toString()
    }

    /**
     * Adds the lines of [element] to [into]: one line for a single value, one line for a list,
     * and the lines of each field for an object. [descriptor] tells which values are a `Double`.
     */
    private fun valueLines(path: String, descriptor: SerialDescriptor, element: JsonElement, tickTimeMs: Long, into: MutableList<Pair<String, String>>) {
        when (element) {
            is JsonPrimitive -> into += path to leafText(path, descriptor, element, tickTimeMs)
            is JsonArray     -> {
                check(descriptor.kind == StructureKind.LIST) { "$path is a list in the result, but not in its class" }
                val ofItem = descriptor.getElementDescriptor(0)
                into += path to element.joinToString(prefix = "[", postfix = "]") { item -> leafText(path, ofItem, item as JsonPrimitive, tickTimeMs) }
            }

            is JsonObject    -> for (index in 0 until descriptor.elementsCount) {
                val name = descriptor.getElementName(index)
                val child = checkNotNull(element[name]) { "$path.$name is not in the result" }
                valueLines("$path.$name", descriptor.getElementDescriptor(index), child, tickTimeMs, into)
            }
        }
    }

    private fun writeText(value: Any?): String = when (value) {
        null      -> "(removed)"
        is Double -> bitsText(value)
        is Float  -> bitsText(value.toDouble())
        is String -> JsonPrimitive(value).toString()
        else      -> value.toString()
    }

    private fun numberLines(locked: LockedSession, tick: Int): List<Pair<String, String>> {
        val lines = mutableListOf<Pair<String, String>>()
        val result = locked.session.results[tick] as JsonObject
        val descriptor = RT.serializer().descriptor
        val tickTimeMs = locked.scenario.ticks[tick].timeMs
        for (index in 0 until descriptor.elementsCount) {
            val name = descriptor.getElementName(index)
            if (name in LOCKED_TEXT_FIELDS) continue
            valueLines("result.$name", descriptor.getElementDescriptor(index), checkNotNull(result[name]) { "$name is not in the result" }, tickTimeMs, lines)
        }
        val writes = locked.session.preferenceWrites[tick]
        writes.ofTick.forEachIndexed { index, (key, value) -> lines += "preferenceWrite[$index]" to "$key <- ${writeText(value)}" }
        writes.ofOtherThreads.forEachIndexed { index, (key, value) -> lines += "preferenceWriteOfOtherThread[$index]" to "$key <- ${writeText(value)}" }
        locked.session.databaseWrites[tick].forEachIndexed { index, write -> lines += "databaseWrite[$index]" to write }
        locked.session.sideEffects[tick].forEachIndexed { index, call -> lines += "sideEffect[$index]" to call }
        writeLines("fileWrite", locked.session.fileWrites[tick], lines)
        writeLines("keyValueWrite", locked.session.keyValueWrites[tick], lines)
        writeLines("notification", locked.session.notifications[tick], lines)
        return lines
    }

    /** The lines of [writes]: those of the tick thread in order, then those of the other threads, which are sorted. */
    private fun writeLines(name: String, writes: AimiRigWrites, into: MutableList<Pair<String, String>>) {
        writes.ofTick.forEachIndexed { index, text -> into += "$name[$index]" to text }
        writes.ofOtherThreads.forEachIndexed { index, text -> into += "${name}OfOtherThread[$index]" to text }
    }

    private fun textLines(result: JsonElement): List<Pair<String, String>> {
        val lines = mutableListOf<Pair<String, String>>()
        val fields = result as JsonObject
        for (name in LOCKED_TEXT_FIELDS) {
            when (val value = checkNotNull(fields[name]) { "$name is not in the result" }) {
                is JsonArray -> value.forEachIndexed { index, item -> lines += "$name[${index.toString().padStart(3, '0')}]" to item.toString() }
                else         -> lines += name to value.toString()
            }
        }
        return lines
    }

    private companion object {

        const val LOCK_DIRECTORY = "src/androidHostTest/resources/aimi-dose-lock"
        const val REPORT_DIRECTORY = "build/reports/aimi-dose-lock"
        const val NUMBERS_FILE = "numbers.txt"
        const val TEXTS_FILE = "texts.txt"
        const val WRITE_VARIABLE = "AIMI_DOSE_LOCK_WRITE"
        const val HEADER_SEPARATOR = " | tick "
        const val FIELD_SEPARATOR = " = "
        const val SHOWN_DIFFERENCES = 10

        /** The fields of the result that go to the texts file: the text fields of the replay comparison, and the learner line. */
        val LOCKED_TEXT_FIELDS: Set<String> = AimiReplayDiff.TEXT_FIELDS + "learnersInfo"

        /** The fields of the result that hold a time. They are locked as a distance from the time of the tick. */
        val TIME_FIELDS: Set<String> = setOf("result.timestamp", "result.deliverAt")

        /**
         * Every scenario, with the shipped UAM model and then its twin with no model, recorded once for both tests. The database writes come from the database of
         * the scenario. Recording is on, so that the rig also checks them against the effects of the capture.
         */
        val sessions: List<LockedSession> by lazy { AimiReplayScenarios.allWithNoModelTwins.map { LockedSession(it, AimiReplayRig.record(it, recording = true)) } }
    }
}
