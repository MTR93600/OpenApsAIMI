package app.aaps.plugins.aps.openAPSAIMI.retention

import app.aaps.plugins.aps.openAPSAIMI.utils.aimiLocalFiles
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the overflow archiver does to the months it already wrote when a later month fails.
 *
 * Runs on the simulator against real files, because the behaviour under test is what is left on
 * disk after a partial failure, and an in-memory fake would not reproduce a write that cannot
 * succeed.
 */
@OptIn(ExperimentalForeignApi::class)
class IosRetentionJanitorOverflowTest {

    private val io = aimiLocalFiles()
    private val dir = NSTemporaryDirectory().trimEnd('/') + "/aimi-retention-${NSUUID().UUIDString}"
    private val rule = assertNotNull(AimiRetentionPolicy.ruleFor("AIMI_Decisions.jsonl"))
    private val overflow = "$dir/AIMI_Decisions.jsonl${AimiRetentionPolicy.OVERFLOW_SUFFIX}"
    private val january = "$dir/archive/AIMI_Decisions_2026-01.jsonl.gz"
    private val february = "$dir/archive/AIMI_Decisions_2026-02.jsonl.gz"

    // 2026-01-15 and 2026-02-15, UTC.
    private val januaryLines = """{"timestamp":1768435200000,"n":1}""" + "\n" + """{"timestamp":1768438800000,"n":2}""" + "\n"
    private val februaryLines = """{"timestamp":1771113600000,"n":3}""" + "\n" + """{"timestamp":1771117200000,"n":4}""" + "\n"

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtPath(dir, null)
    }

    /**
     * A failure on the second month must leave the archive exactly as it was.
     *
     * Before the rollback existed, the January member stayed on disk while the overflow was kept
     * for the next pass - and that pass read the same overflow from its start, so January was
     * archived a second time. Nothing in the archive says which copy is the duplicate.
     */
    @Test
    fun aFailureOnTheSecondMonthUndoesTheFirstInsteadOfLeavingItToBeArchivedTwice() {
        assertTrue(io.createDirectories("$dir/archive"))
        assertTrue(io.writeText(overflow, januaryLines + februaryLines))
        // A directory where the February member must be written: every write to it fails, which is
        // the cheapest way to make one month fail while the one before it succeeds.
        assertTrue(io.createDirectories(february))

        val changed = IosRetentionJanitor(dir).consumeOverflow(rule)

        assertEquals(0, changed, "a failed archival reports no change")
        assertEquals(januaryLines + februaryLines, io.readText(overflow), "the overflow is kept for the next pass")
        assertFalse(io.exists(january), "the January member must be rolled back, not left for a second pass to duplicate")
        assertFalse(io.exists("$january.partial"), "its marker must not survive either")
    }

    /** The ordinary path still works: both months land and the overflow goes away. */
    @Test
    fun bothMonthsAreArchivedAndTheOverflowIsRemovedWhenNothingFails() {
        assertTrue(io.createDirectories("$dir/archive"))
        assertTrue(io.writeText(overflow, januaryLines + februaryLines))

        val changed = IosRetentionJanitor(dir).consumeOverflow(rule)

        assertEquals(1, changed)
        assertFalse(io.exists(overflow))
        assertTrue(io.exists(january))
        assertTrue(io.exists(february))
        assertTrue(io.length(january) > 0L)
        assertTrue(io.length(february) > 0L)
    }
}
