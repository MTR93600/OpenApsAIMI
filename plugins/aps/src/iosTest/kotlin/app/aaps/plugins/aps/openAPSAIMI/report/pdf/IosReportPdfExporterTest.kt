package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSTemporaryDirectory
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseeko
import platform.posix.ftello
import platform.posix.remove
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iOS PDF writer on a real file, on the simulator: the UIKit PDF context, the attributed text and the Core
 * Graphics calls really run here. It does not check how the pages look: that needs a person with the file open.
 * Synthetic data only ([SampleReports]).
 */
@OptIn(ExperimentalForeignApi::class)
class IosReportPdfExporterTest {

    private val exporter = IosReportPdfExporter()
    private val written = mutableListOf<String>()

    @AfterTest
    fun cleanUp() {
        written.forEach { remove(it) }
    }

    @Test
    fun `a report is written as a PDF file of several pages`() {
        var pages = 0
        val path = exporter.write("aimi_report_test.pdf") { painter -> pages = ReportPdfLayout(painter, SampleReports.resolver(null), SampleReports.format).draw(SampleReports.full(hypoCount = 120), 0L) }.value
        written += path
        assertTrue(pages >= 2, "pages: $pages")
        val bytes = assertNotNull(readFile(path))
        assertTrue(bytes.size > 1_000, "size: ${bytes.size}")
        assertEquals("%PDF", bytes.copyOfRange(0, 4).decodeToString())
        assertTrue("%%EOF" in bytes.copyOfRange(bytes.size - 32, bytes.size).decodeToString())
    }

    @Test
    fun `text is measured and wrapped by UIKit`() {
        val style = PdfTextStyle(10f, bold = false, color = PdfColor(0, 0, 0))
        var short = 0f
        var long = 0f
        var drawn = 0f
        val path = exporter.write("aimi_report_measure.pdf") { painter ->
            painter.newPage()
            short = painter.measureText("One line.", 300f, style)
            long = painter.measureText("A sentence that is much too long for one line. ".repeat(10), 300f, style)
            drawn = painter.text(36f, 36f, 300f, "One line.", style, PdfAlign.START)
        }.value
        written += path
        assertTrue(short > 0f)
        assertTrue(long > 3 * short, "short $short, long $long")
        assertEquals(short, drawn)
    }

    @Test
    fun `a failure while drawing removes the file and is passed on`() {
        val name = "aimi_report_failed.pdf"
        assertFailsWith<IllegalStateException> {
            exporter.write(name) { painter ->
                painter.newPage()
                throw IllegalStateException("drawing failed")
            }
        }
        // The file held part of a report: it must not be left behind.
        val folder = NSTemporaryDirectory().trimEnd('/') + "/aimi_report"
        assertNull(readFile("$folder/$name"))
    }

    private fun readFile(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            if (fseeko(file, 0L, SEEK_END) != 0) return null
            val size = ftello(file)
            if (fseeko(file, 0L, SEEK_SET) != 0) return null
            val bytes = ByteArray(size.toInt())
            if (bytes.isEmpty()) return bytes
            val read = bytes.usePinned { fread(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
            return if (read.toLong() == size) bytes else null
        } finally {
            fclose(file)
        }
    }
}
