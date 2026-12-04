package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGContextAddLineToPoint
import platform.CoreGraphics.CGContextBeginPath
import platform.CoreGraphics.CGContextClosePath
import platform.CoreGraphics.CGContextFillPath
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextMoveToPoint
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRestoreGState
import platform.CoreGraphics.CGContextSaveGState
import platform.CoreGraphics.CGContextSetLineDash
import platform.CoreGraphics.CGContextSetLineWidth
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextSetRGBStrokeColor
import platform.CoreGraphics.CGContextStrokePath
import platform.CoreGraphics.CGContextStrokeRect
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSAttributedString
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.create
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.NSLineBreakByWordWrapping
import platform.UIKit.NSMutableParagraphStyle
import platform.UIKit.NSParagraphStyleAttributeName
import platform.UIKit.NSStringDrawingUsesFontLeading
import platform.UIKit.NSStringDrawingUsesLineFragmentOrigin
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.NSTextAlignmentLeft
import platform.UIKit.NSTextAlignmentRight
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIGraphicsBeginPDFContextToFile
import platform.UIKit.UIGraphicsBeginPDFPage
import platform.UIKit.UIGraphicsEndPDFContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.boundingRectWithSize
import platform.UIKit.drawWithRect
import platform.posix.remove
import kotlin.math.ceil

/**
 * The iOS half of [ReportPdfExporter]: a UIKit PDF context (`UIGraphicsBeginPDFContextToFile`), with
 * `NSAttributedString` for measured, wrapped text and Core Graphics for lines and shapes.
 *
 * The C style UIKit PDF functions are used rather than `UIGraphicsPDFRenderer`: the renderer takes an Objective-C
 * block, and the shared layout draws page after page in one plain call. Apple documents these functions as safe on
 * any thread, so the file is written off the main thread like on Android.
 *
 * The file goes to `tmp/aimi_report/`, which the share sheet can read and iOS empties by itself, like the support
 * package. Older report files there are removed first: they hold health data.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class IosReportPdfExporter : ReportPdfExporter {

    override val isAvailable: Boolean = true

    @OptIn(ExperimentalForeignApi::class)
    override fun write(fileName: String, draw: (ReportPainter) -> Unit): AimiPath {
        val manager = NSFileManager.defaultManager
        val folder = NSTemporaryDirectory().trimEnd('/') + "/" + FOLDER
        manager.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)
        manager.contentsOfDirectoryAtPath(folder, error = null)
            ?.filterIsInstance<String>()
            ?.filter { it.endsWith(".pdf") }
            ?.forEach { remove("$folder/$it") }
        val path = "$folder/$fileName"
        // Every exit closes the PDF context exactly once, and a failure removes the half written file.
        // UIGraphicsEndPDFContext does nothing when the current context is not a PDF context.
        var written = false
        UIGraphicsBeginPDFContextToFile(path, CGRectMake(0.0, 0.0, ReportPage.WIDTH.toDouble(), ReportPage.HEIGHT.toDouble()), null)
        try {
            if (UIGraphicsGetCurrentContext() == null) throw IllegalStateException("cannot open a PDF at $path")
            draw(IosReportPainter())
            written = true
        } finally {
            UIGraphicsEndPDFContext()
            if (!written) remove(path)
        }
        val size = (manager.attributesOfItemAtPath(path, error = null)?.get("NSFileSize") as? NSNumber)?.longLongValue ?: 0L
        if (size <= 0L) {
            remove(path)
            throw IllegalStateException("the PDF at $path is empty")
        }
        return AimiPath(path)
    }

    private companion object {

        const val FOLDER = "aimi_report"
    }
}

/** Draws in the current UIKit PDF context. UIKit gives it a top left origin with y going down, as [ReportPainter] wants. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosReportPainter : ReportPainter {

    private var pageOpen = false

    private val context: CGContextRef
        get() {
            check(pageOpen) { "newPage() was not called" }
            return checkNotNull(UIGraphicsGetCurrentContext()) { "no PDF context" }
        }

    override fun newPage() {
        UIGraphicsBeginPDFPage()
        pageOpen = true
    }

    override fun measureText(text: String, width: Float, style: PdfTextStyle): Float =
        measure(attributed(text, style, PdfAlign.START), width)

    override fun text(x: Float, y: Float, width: Float, text: String, style: PdfTextStyle, align: PdfAlign): Float {
        val value = attributed(text, style, align)
        val height = measure(value, width)
        context // a page must be open
        value.drawWithRect(CGRectMake(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble()), DRAWING_OPTIONS, null)
        return height
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: PdfColor, width: Float, dashed: Boolean) {
        val context = context
        CGContextSaveGState(context)
        setStroke(context, color, width)
        if (dashed) CGContextSetLineDash(context, 0.0, DASH.toCValues(), DASH.size.toULong())
        CGContextBeginPath(context)
        CGContextMoveToPoint(context, x1.toDouble(), y1.toDouble())
        CGContextAddLineToPoint(context, x2.toDouble(), y2.toDouble())
        CGContextStrokePath(context)
        CGContextRestoreGState(context)
    }

    override fun rect(x: Float, y: Float, width: Float, height: Float, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        val context = context
        val rect = CGRectMake(x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble())
        CGContextSaveGState(context)
        if (fill != null) {
            CGContextSetRGBFillColor(context, fill.red / 255.0, fill.green / 255.0, fill.blue / 255.0, fill.alpha.toDouble())
            CGContextFillRect(context, rect)
        }
        if (stroke != null && strokeWidth > 0f) {
            setStroke(context, stroke, strokeWidth)
            CGContextStrokeRect(context, rect)
        }
        CGContextRestoreGState(context)
    }

    override fun path(points: List<ChartPoint>, closed: Boolean, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        if (points.isEmpty()) return
        val context = context
        CGContextSaveGState(context)
        if (fill != null && closed) {
            CGContextSetRGBFillColor(context, fill.red / 255.0, fill.green / 255.0, fill.blue / 255.0, fill.alpha.toDouble())
            addPath(context, points, closed = true)
            CGContextFillPath(context)
        }
        if (stroke != null && strokeWidth > 0f) {
            setStroke(context, stroke, strokeWidth)
            addPath(context, points, closed)
            CGContextStrokePath(context)
        }
        CGContextRestoreGState(context)
    }

    private fun addPath(context: CGContextRef, points: List<ChartPoint>, closed: Boolean) {
        CGContextBeginPath(context)
        points.forEachIndexed { index, point ->
            if (index == 0) CGContextMoveToPoint(context, point.x.toDouble(), point.y.toDouble())
            else CGContextAddLineToPoint(context, point.x.toDouble(), point.y.toDouble())
        }
        if (closed) CGContextClosePath(context)
    }

    private fun setStroke(context: CGContextRef, color: PdfColor, width: Float) {
        CGContextSetRGBStrokeColor(context, color.red / 255.0, color.green / 255.0, color.blue / 255.0, color.alpha.toDouble())
        CGContextSetLineWidth(context, width.toDouble())
    }

    private fun attributed(text: String, style: PdfTextStyle, align: PdfAlign): NSAttributedString {
        val paragraph = NSMutableParagraphStyle()
        paragraph.setAlignment(
            when (align) {
                PdfAlign.START  -> NSTextAlignmentLeft
                PdfAlign.CENTER -> NSTextAlignmentCenter
                PdfAlign.END    -> NSTextAlignmentRight
            }
        )
        paragraph.setLineBreakMode(NSLineBreakByWordWrapping)
        val size = style.size.toDouble()
        val font = if (style.bold) UIFont.boldSystemFontOfSize(size) else UIFont.systemFontOfSize(size)
        val color = UIColor(red = style.color.red / 255.0, green = style.color.green / 255.0, blue = style.color.blue / 255.0, alpha = style.color.alpha.toDouble())
        return NSAttributedString.create(
            string = text,
            attributes = mapOf<Any?, Any?>(
                NSFontAttributeName to font,
                NSForegroundColorAttributeName to color,
                NSParagraphStyleAttributeName to paragraph
            )
        )
    }

    private fun measure(value: NSAttributedString, width: Float): Float {
        val height = value.boundingRectWithSize(CGSizeMake(width.toDouble(), UNLIMITED), DRAWING_OPTIONS, null).useContents { size.height }
        return ceil(height).toFloat()
    }

    private companion object {

        val DRAWING_OPTIONS = NSStringDrawingUsesLineFragmentOrigin or NSStringDrawingUsesFontLeading

        /** A height no text of the report reaches, so the measure is never cut. */
        const val UNLIMITED = 100_000.0

        val DASH = doubleArrayOf(3.0, 2.0)
    }
}

