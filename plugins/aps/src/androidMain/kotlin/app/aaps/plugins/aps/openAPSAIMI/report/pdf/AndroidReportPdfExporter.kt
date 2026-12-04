package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil

/**
 * The Android half of [ReportPdfExporter]: `android.graphics.pdf.PdfDocument`, with `StaticLayout` for wrapped text.
 *
 * The file goes to `cache/aimi_report/`, which the app `FileProvider` shares (`cache-path`), like the support package. Older report files in that folder are removed first: they hold health data and nobody needs them
 * after they were shared.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class AndroidReportPdfExporter @Inject constructor(
    private val context: Context,
) : ReportPdfExporter {

    override val isAvailable: Boolean = true

    override fun write(fileName: String, draw: (ReportPainter) -> Unit): AimiPath {
        val folder = File(context.cacheDir, FOLDER)
        if (!folder.isDirectory && !folder.mkdirs()) throw IllegalStateException("cannot create $folder")
        folder.listFiles()?.filter { it.name.endsWith(".pdf") }?.forEach { it.delete() }
        val file = File(folder, fileName)
        val document = PdfDocument()
        try {
            val painter = AndroidReportPainter(document)
            draw(painter)
            painter.finish()
            FileOutputStream(file).use { document.writeTo(it) }
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally {
            document.close()
        }
        return AimiPath(file.absolutePath)
    }

    private companion object {

        const val FOLDER = "aimi_report"
    }
}

/** Draws on the pages of a [PdfDocument]. One page is open at a time; [finish] closes the last one. */
internal class AndroidReportPainter(private val document: PdfDocument) : ReportPainter {

    private var page: PdfDocument.Page? = null
    private var pageNumber = 0

    private val canvas: Canvas
        get() = checkNotNull(page) { "newPage() was not called" }.canvas

    private val dash = DashPathEffect(floatArrayOf(DASH_ON, DASH_OFF), 0f)

    override fun newPage() {
        finish()
        pageNumber++
        val info = PdfDocument.PageInfo.Builder(ReportPage.WIDTH.toInt(), ReportPage.HEIGHT.toInt(), pageNumber).create()
        page = document.startPage(info)
    }

    /** Closes the open page, if any. */
    fun finish() {
        page?.let { document.finishPage(it) }
        page = null
    }

    override fun measureText(text: String, width: Float, style: PdfTextStyle): Float =
        layout(text, width, style, PdfAlign.START).height.toFloat()

    override fun text(x: Float, y: Float, width: Float, text: String, style: PdfTextStyle, align: PdfAlign): Float {
        val layout = layout(text, width, style, align)
        val canvas = canvas
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: PdfColor, width: Float, dashed: Boolean) {
        val paint = strokePaint(color, width)
        if (dashed) paint.pathEffect = dash
        canvas.drawLine(x1, y1, x2, y2, paint)
    }

    override fun rect(x: Float, y: Float, width: Float, height: Float, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        fill?.let { canvas.drawRect(x, y, x + width, y + height, fillPaint(it)) }
        if (stroke != null && strokeWidth > 0f) canvas.drawRect(x, y, x + width, y + height, strokePaint(stroke, strokeWidth))
    }

    override fun path(points: List<ChartPoint>, closed: Boolean, fill: PdfColor?, stroke: PdfColor?, strokeWidth: Float) {
        if (points.isEmpty()) return
        val path = Path()
        points.forEachIndexed { index, point -> if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y) }
        if (closed) path.close()
        if (fill != null && closed) canvas.drawPath(path, fillPaint(fill))
        if (stroke != null && strokeWidth > 0f) canvas.drawPath(path, strokePaint(stroke, strokeWidth).apply { strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
    }

    private fun layout(text: String, width: Float, style: PdfTextStyle, align: PdfAlign): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = style.size
            color = colorOf(style.color)
            typeface = if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val alignment = when (align) {
            PdfAlign.START  -> Layout.Alignment.ALIGN_NORMAL
            PdfAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            PdfAlign.END    -> Layout.Alignment.ALIGN_OPPOSITE
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(width).toInt().coerceAtLeast(1))
            .setAlignment(alignment)
            .setIncludePad(false)
            .build()
    }

    private fun fillPaint(color: PdfColor) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = colorOf(color)
    }

    private fun strokePaint(color: PdfColor, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        this.color = colorOf(color)
    }

    private fun colorOf(color: PdfColor): Int = Color.argb((color.alpha * 255f).toInt().coerceIn(0, 255), color.red, color.green, color.blue)

    private companion object {

        const val DASH_ON = 3f
        const val DASH_OFF = 2f
    }
}
