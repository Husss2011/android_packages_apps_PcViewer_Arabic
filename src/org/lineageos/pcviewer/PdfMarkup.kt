package org.lineageos.pcviewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.component.FreeTextAnnotation
import android.graphics.pdf.component.HighlightAnnotation
import android.graphics.pdf.component.PdfAnnotation
import android.graphics.pdf.component.PdfPageImageObject
import android.graphics.pdf.component.PdfPagePathObject
import android.graphics.pdf.component.StampAnnotation
import kotlin.math.ceil
import kotlin.math.max
import org.lineageos.pcviewer.core.Box
import org.lineageos.pcviewer.core.PagePoint
import org.lineageos.pcviewer.core.PdfMarks

/**
 * Turns the marks drawn in the viewer into the platform's PDF objects (android.graphics.pdf.component): a
 * highlight annotation, stamp annotations holding vector paths (underline and ink), a free text annotation
 * (note) and an image object in the page content (signature). Coordinates are page points from the top left;
 * the platform turns them into PDF space.
 */
object PdfMarkup {
    /** Highlighter yellow; the platform draws highlights multiplied over the text, so it stays readable. */
    const val HIGHLIGHT_COLOR = 0xFFFFE45C.toInt()
    private const val NOTE_BACKGROUND = 0xFFFFF4B0.toInt()
    private const val NOTE_TEXT = 0xFF202124.toInt()

    /** Signature pictures are drawn this many pixels per point, sharp when printed. */
    private const val SIGNATURE_PIXELS_PER_POINT = 4f
    private const val TYPED_TEXT_SIZE = 160f
    private const val SIGNATURE_MARGIN = 0.08f

    fun highlight(lines: List<Box>): HighlightAnnotation =
        HighlightAnnotation(lines.map(::rectOf)).apply { color = HIGHLIGHT_COLOR }

    fun underline(lines: List<Box>, color: Int): StampAnnotation {
        val path = Path().apply {
            PdfMarks.underlinesOf(lines).forEach { (start, end) ->
                moveTo(start.x, start.y)
                lineTo(end.x, end.y)
            }
        }
        val ends = PdfMarks.underlinesOf(lines).flatMap { listOf(it.first, it.second) }
        return stampOf(path, PdfMarks.boundsOf(ends, PdfMarks.UNDERLINE_WIDTH), color, PdfMarks.UNDERLINE_WIDTH)
    }

    fun ink(points: List<PagePoint>, color: Int): StampAnnotation =
        stampOf(pathOf(points), PdfMarks.boundsOf(points, PdfMarks.INK_WIDTH), color, PdfMarks.INK_WIDTH)

    fun note(box: Box, text: String): FreeTextAnnotation = FreeTextAnnotation(rectOf(box), text).apply {
        backgroundColor = NOTE_BACKGROUND
        textColor = NOTE_TEXT
    }

    /** The signature picture stretched over [box]: the image's unit square is mapped onto the box. */
    fun signature(picture: Bitmap, box: Box): PdfPageImageObject = PdfPageImageObject(picture).apply {
        setMatrix(Matrix().apply {
            setScale(box.right - box.left, box.bottom - box.top)
            postTranslate(box.left, box.top)
        })
    }

    /** Where an annotation lies on its page, to find the one under the eraser. */
    fun boxesOf(annotation: PdfAnnotation): List<Box> = when (annotation) {
        is HighlightAnnotation -> annotation.boundsList.map(::boxOf)
        is StampAnnotation -> listOf(boxOf(annotation.bounds))
        is FreeTextAnnotation -> listOf(boxOf(annotation.bounds))
        else -> emptyList()
    }

    fun boxOf(rect: Rect) = Box(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())

    /** A drawn signature: [strokes] in any unit, cropped to their ink and drawn on a transparent picture. */
    fun drawnSignature(strokes: List<List<PagePoint>>, color: Int): Bitmap? {
        val points = strokes.flatten().takeIf { it.isNotEmpty() } ?: return null
        val bounds = PdfMarks.boundsOf(points, 0f)
        val inkWidth = max(bounds.right - bounds.left, bounds.bottom - bounds.top) * 0.02f + 1f
        val margin = inkWidth * 2
        val scale = SIGNATURE_PIXELS_PER_POINT * PdfMarks.SIGNATURE_WIDTH / max(1f, bounds.right - bounds.left + margin * 2)
        val width = ceil((bounds.right - bounds.left + margin * 2) * scale).toInt().coerceAtLeast(1)
        val height = ceil((bounds.bottom - bounds.top + margin * 2) * scale).toInt().coerceAtLeast(1)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = inkWidth * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        return pictureOf(width, height) { canvas ->
            canvas.scale(scale, scale)
            canvas.translate(margin - bounds.left, margin - bounds.top)
            strokes.filter { it.isNotEmpty() }.forEach { stroke -> canvas.drawPath(pathOf(stroke), paint) }
        }
    }

    /** A typed signature: [name] in a handwriting style font, on a transparent picture. */
    fun typedSignature(name: String, color: Int): Bitmap? {
        val text = name.trim().takeIf { it.isNotEmpty() } ?: return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = TYPED_TEXT_SIZE
            typeface = Typeface.create("cursive", Typeface.NORMAL)
        }
        val bounds = Rect().also { paint.getTextBounds(text, 0, text.length, it) }
        val margin = (TYPED_TEXT_SIZE * SIGNATURE_MARGIN).toInt()
        return pictureOf(bounds.width() + margin * 2, bounds.height() + margin * 2) { canvas ->
            canvas.drawText(text, (margin - bounds.left).toFloat(), (margin - bounds.top).toFloat(), paint)
        }
    }

    /**
     * A transparent picture drawn by [draw], its pixels stored without premultiplied alpha: pdfium reads the
     * colour channels as they are, so premultiplied edges would turn dark.
     */
    private fun pictureOf(width: Int, height: Int, draw: (Canvas) -> Unit): Bitmap {
        val drawn = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
        val pixels = IntArray(width * height).also { drawn.getPixels(it, 0, width, 0, 0, width, height) }
        drawn.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            isPremultiplied = false
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun pathOf(stroke: List<PagePoint>) = Path().apply {
        moveTo(stroke.first().x, stroke.first().y)
        stroke.drop(1).forEach { lineTo(it.x, it.y) }
        // A single click still leaves a dot.
        stroke.singleOrNull()?.let { lineTo(it.x + 0.1f, it.y) }
    }

    private fun stampOf(path: Path, bounds: Box, color: Int, width: Float): StampAnnotation =
        StampAnnotation(rectOf(bounds)).apply {
            addObject(PdfPagePathObject(path).apply {
                renderMode = PdfPagePathObject.RENDER_MODE_STROKE
                strokeColor = color
                strokeWidth = width
            })
        }

    private fun rectOf(box: Box) = RectF(box.left, box.top, box.right, box.bottom)

    private fun boxOf(rect: RectF) = Box(rect.left, rect.top, rect.right, rect.bottom)
}
