package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint

/** A color of the PDF, with each part from 0 to 255 and [alpha] from 0 to 1. */
data class PdfColor(val red: Int, val green: Int, val blue: Int, val alpha: Float = 1f)

/** How a text of the PDF looks. [size] is in points. */
data class PdfTextStyle(val size: Float, val bold: Boolean, val color: PdfColor)

/** Where a text sits in its box. */
enum class PdfAlign { START, CENTER, END }

/**
 * Draws one PDF document, page after page. The report layout (`ReportPdfLayout`) is shared code and only talks to
 * this interface; each platform draws with its own PDF API (`PdfDocument` on Android, UIKit on iOS).
 *
 * Units are PDF points (1/72 inch). The origin is the top left corner of the page and y goes down, as on a screen.
 * The page is A4, see [ReportPage].
 *
 * Text is measured by the platform, because only the platform knows its fonts: the layout asks [measureText] before it
 * decides where a page ends, and [text] must use the same height.
 */
interface ReportPainter {

    /** The height of [text] wrapped to [width], in points. Never less than one line. */
    fun measureText(text: String, width: Float, style: PdfTextStyle): Float

    /**
     * Draws [text] wrapped to [width], with its top left corner at ([x], [y]). Answers the height used, which is the
     * same as [measureText] for the same text, width and style.
     */
    fun text(x: Float, y: Float, width: Float, text: String, style: PdfTextStyle, align: PdfAlign): Float

    /** A straight line, [width] points thick. A [dashed] line is used for guides and targets. */
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: PdfColor, width: Float, dashed: Boolean)

    /** A rectangle, filled with [fill] when not null and outlined with [stroke] when not null. */
    fun rect(x: Float, y: Float, width: Float, height: Float, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float)

    /**
     * A line through [points] in their order, or a polygon when [closed]. Filled with [fill] when not null (only for a
     * closed path) and outlined with [stroke] when not null.
     */
    fun path(points: List<ChartPoint>, closed: Boolean, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float)

    /** Starts a new page. The first call starts the first page: nothing may be drawn before it. */
    fun newPage()
}

/** The page of the PDF: A4 in points, with the same margin on every side. */
object ReportPage {

    const val WIDTH = 595f
    const val HEIGHT = 842f
    const val MARGIN = 36f

    const val CONTENT_WIDTH = WIDTH - 2 * MARGIN
}
