package app.aaps.plugins.aps.openAPSAIMI.tpo

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * An [AimiStorage] that keeps files in a map, for tests that run on every target.
 *
 * `AndroidAimiStorage` is the real one and is `java.io.File` all the way down, so a test that wants
 * to see what was written cannot use it on iOS. Mockito cannot be used either: `commonTest` runs on
 * Native as well, where it does not exist. Hence this hand written fake, as the module's build file
 * asks for.
 *
 * Only the parts the tests here touch really work - naming a file, writing it, reading it back. The
 * rest answers the way an empty directory would.
 */
internal class InMemoryAimiStorage : AimiStorage {

    /**
     * Written files, keyed by the path string, so a test can assert on what landed.
     *
     * Several writers (the Hormonitor exporter, the CSV writers) write from a background thread while
     * the test thread waits for the file. A plain `HashMap` read during a write is not safe: on the
     * JVM it went unnoticed, on Kotlin/Native it threw a `NullPointerException` in a full run. So every
     * single read and write takes a lock. The views (`keys`, `values`, `entries`) are not guarded: read
     * them only after the writes are done.
     */
    val files: MutableMap<String, String> = LockedMap()

    /**
     * Paths every write answers `false` for, so a test can play a storage permission being denied.
     *
     * The real storage never throws on a failed write, it answers `false`, and the CSV writer's
     * fallback to the app scoped file hangs off exactly that answer. Without this hook that branch
     * could not be reached from a test at all.
     */
    val deniedPaths: MutableSet<String> = mutableSetOf()

    override fun directory(): AimiPath = AimiPath("/aimi")

    override fun file(name: String): AimiPath = AimiPath("/aimi/$name")

    override fun file(subdirectory: String, name: String): AimiPath = AimiPath("/aimi/$subdirectory/$name")

    override fun resolve(directory: AimiPath, name: String): AimiPath = AimiPath("${directory.value}/$name")

    override fun sibling(path: AimiPath, suffix: String): AimiPath = AimiPath("${path.value}$suffix")

    override fun exists(path: AimiPath): Boolean = files.containsKey(path.value)

    override fun canRead(path: AimiPath): Boolean = exists(path)

    override fun canWrite(path: AimiPath): Boolean = true

    override fun createDirectories(path: AimiPath): Boolean = true

    override fun createParentDirectories(path: AimiPath): Boolean = true

    override fun createFile(path: AimiPath): Boolean {
        if (path.value in deniedPaths) return false
        files.getOrPut(path.value) { "" }
        return true
    }

    /**
     * How many times a whole file was read as one piece, by [readText] or [readLines]. A test of a
     * reader that must stream checks that this stays at 0.
     */
    var wholeFileReads = 0
        private set

    override fun readText(path: AimiPath): String? {
        wholeFileReads++
        return files[path.value]
    }

    /**
     * The lines of the file, the way `java.io.File.readLines` reads them.
     *
     * `String.lines()` is not the same thing: for `"a\nb\n"` it answers three items, the last one
     * empty, while the real storage answers two. A test that checks how many rows a CSV holds would
     * count one row too many, so the final line break is dropped here as the real reader drops it.
     */
    override fun readLines(path: AimiPath): List<String> {
        wholeFileReads++
        val text = files[path.value] ?: return emptyList()
        if (text.isEmpty()) return emptyList()
        return text.removeSuffix("\n").split("\n")
    }

    override fun readFirstLine(path: AimiPath): String? =
        files[path.value]?.takeIf { it.isNotEmpty() }?.lineSequence()?.firstOrNull()

    /**
     * The same lines as [readLines], one at a time and without a list: a final line break gives no
     * extra empty line, as with the real storages. Like them, a throw from [action] stops the walk
     * and answers `false`.
     */
    override fun forEachLine(path: AimiPath, action: (String) -> Unit): Boolean {
        val text = files[path.value] ?: return false
        return runCatching {
            var start = 0
            while (start < text.length) {
                val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
                action(text.substring(start, end))
                start = end + 1
            }
            true
        }.getOrDefault(false)
    }

    override fun writeText(path: AimiPath, text: String): Boolean {
        if (path.value in deniedPaths) return false
        files[path.value] = text
        return true
    }

    override fun appendText(path: AimiPath, text: String): Boolean {
        if (path.value in deniedPaths) return false
        files[path.value] = files[path.value].orEmpty() + text
        return true
    }

    override fun displayPath(path: AimiPath): String = path.value

    override fun healthReport(): String = "in memory"

    /**
     * A different place from [file], so a test can tell a fallback write from a primary one.
     *
     * The real storage answers the app scoped external directory here and only lands on [directory]
     * when the platform has none, so the two paths are normally different as well.
     */
    override fun fallbackFile(name: String): AimiPath = AimiPath("/aimi-app-scoped/$name")

    override fun delete(path: AimiPath): Boolean = files.remove(path.value) != null

    override fun replaceText(path: AimiPath, text: String): Boolean = writeText(path, text)

    override fun replaceKeepingBackup(path: AimiPath, text: String): Boolean {
        files[path.value]?.let { files["${path.value}.bak"] = it }
        return writeText(path, text)
    }

    /**
     * Builds the new content in [temporary] and then moves it onto [path], the way the real storage
     * does, so a test can check that no scratch file is left behind.
     */
    override fun rewriteLines(path: AimiPath, temporary: AimiPath, lines: Sequence<String>): Boolean {
        val text = buildString {
            lines.forEach { line ->
                append(line)
                append('\n')
            }
        }
        files[temporary.value] = text
        files[path.value] = text
        files.remove(temporary.value)
        return true
    }

    override fun readTailLines(path: AimiPath, maxLines: Int): List<String> = readLines(path).takeLast(maxLines)

    override fun sizeBytes(path: AimiPath): Long = (files[path.value]?.length ?: 0).toLong()

    /**
     * The last character of the stored text.
     *
     * The real storage answers the last *byte*, which differs from the last character only when the
     * file ends inside a multi byte character. The only caller asks whether that byte is a line
     * break, and neither answer is one in that case, so a fake that works on characters is enough.
     */
    override fun lastChar(path: AimiPath): Char? = files[path.value]?.lastOrNull()

    override fun copy(from: AimiPath, to: AimiPath): Boolean {
        val text = files[from.value] ?: return false
        files[to.value] = text
        return true
    }

    override fun lastModifiedMs(path: AimiPath): Long? = if (exists(path)) 0L else null
}

/** A map where each single read or write holds one lock. See [InMemoryAimiStorage.files]. */
private class LockedMap : MutableMap<String, String> {

    private val lock = AapsLock()
    private val map = LinkedHashMap<String, String>()

    override val size: Int get() = lock.withLock { map.size }
    override fun isEmpty(): Boolean = lock.withLock { map.isEmpty() }
    override fun containsKey(key: String): Boolean = lock.withLock { map.containsKey(key) }
    override fun containsValue(value: String): Boolean = lock.withLock { map.containsValue(value) }
    override fun get(key: String): String? = lock.withLock { map[key] }
    override fun put(key: String, value: String): String? = lock.withLock { map.put(key, value) }
    override fun remove(key: String): String? = lock.withLock { map.remove(key) }
    override fun putAll(from: Map<out String, String>) = lock.withLock { map.putAll(from) }
    override fun clear() = lock.withLock { map.clear() }
    override val keys: MutableSet<String> get() = map.keys
    override val values: MutableCollection<String> get() = map.values
    override val entries: MutableSet<MutableMap.MutableEntry<String, String>> get() = map.entries
    override fun toString(): String = lock.withLock { map.toString() }
}
