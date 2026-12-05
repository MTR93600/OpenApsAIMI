package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * A [ReportPainter] for tests: it draws nothing and records every call, with the page it was made on. Text is measured
 * with a fixed width per character ([CHAR_SHARE] of the font size) and a fixed line height ([LINE_SHARE] of it), so a
 * test knows how many lines a text takes.
 */
class RecordingPainter : ReportPainter {

    sealed interface Op {

        /** The page of the call, from 1. */
        val page: Int

        /** The box the call draws in: left, top, right, bottom. */
        val bounds: List<Float>
    }

    data class Text(override val page: Int, val x: Float, val y: Float, val width: Float, val height: Float, val text: String, val style: PdfTextStyle, val align: PdfAlign) : Op {

        override val bounds get() = listOf(x, y, x + width, y + height)
    }

    data class Line(override val page: Int, val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: PdfColor, val dashed: Boolean) : Op {

        override val bounds get() = listOf(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }

    data class Rect(override val page: Int, val x: Float, val y: Float, val width: Float, val height: Float, val fill: PdfColor?) : Op {

        override val bounds get() = listOf(x, y, x + width, y + height)
    }

    data class Path(override val page: Int, val points: List<ChartPoint>, val closed: Boolean, val fill: PdfColor?) : Op {

        override val bounds get() = listOf(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

    val ops = mutableListOf<Op>()

    /** Pages started so far. */
    var pages = 0
        private set

    val texts: List<Text> get() = ops.filterIsInstance<Text>()

    override fun newPage() {
        pages++
    }

    override fun measureText(text: String, width: Float, style: PdfTextStyle): Float {
        val perLine = max(1, floor(width / (style.size * CHAR_SHARE)).toInt())
        val lines = text.split('\n').sumOf { max(1, ceil(it.length / perLine.toDouble()).toInt()) }
        return lines * style.size * LINE_SHARE
    }

    override fun text(x: Float, y: Float, width: Float, text: String, style: PdfTextStyle, align: PdfAlign): Float {
        val height = measureText(text, width, style)
        ops += Text(currentPage(), x, y, width, height, text, style, align)
        return height
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: PdfColor, width: Float, dashed: Boolean) {
        ops += Line(currentPage(), x1, y1, x2, y2, color, dashed)
    }

    override fun rect(x: Float, y: Float, width: Float, height: Float, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        ops += Rect(currentPage(), x, y, width, height, fill)
    }

    override fun path(points: List<ChartPoint>, closed: Boolean, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        ops += Path(currentPage(), points, closed, fill)
    }

    private fun currentPage(): Int {
        check(pages > 0) { "drawn before the first page" }
        return pages
    }

    companion object {

        const val CHAR_SHARE = 0.5f
        const val LINE_SHARE = 1.25f
    }
}
