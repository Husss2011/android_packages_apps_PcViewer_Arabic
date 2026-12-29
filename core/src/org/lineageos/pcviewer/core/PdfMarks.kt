package org.lineageos.pcviewer.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A point on a PDF page, in points (1/72 inch) from the top left corner. */
data class PagePoint(val x: Float, val y: Float)

/**
 * What a press on a PDF page does. SELECT follows links, fills form fields and (with the mouse) selects text;
 * the others mark the page up.
 */
enum class PdfTool { SELECT, HIGHLIGHT, UNDERLINE, INK, NOTE, SIGN, ERASE }

/** Geometry of the marks drawn on a PDF page. Everything is in page points. */
object PdfMarks {
    const val INK_WIDTH = 2f
    const val UNDERLINE_WIDTH = 1.2f
    const val SIGNATURE_WIDTH = 160f

    /** Pointer moves shorter than this add no point to a stroke. */
    const val MIN_STROKE_STEP = 0.75f

    private const val NOTE_MIN_WIDTH = 72f
    private const val NOTE_MAX_WIDTH = 260f
    private const val NOTE_CHAR_WIDTH = 6.5f
    private const val NOTE_LINE_HEIGHT = 15f
    private const val NOTE_PADDING = 8f

    /** Smaller drags than this place a signature at its default size. */
    private const val MIN_SIGNATURE_DRAG = 12f

    /** The two ends of a drag as a box, whatever the direction. */
    fun boxOf(a: PagePoint, b: PagePoint) = Box(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))

    /** The box around a stroke, grown by [margin] on each side. */
    fun boundsOf(points: List<PagePoint>, margin: Float): Box {
        val first = points.first()
        val start = Box(first.x, first.y, first.x, first.y)
        val tight = points.fold(start) { box, p -> Box(min(box.left, p.x), min(box.top, p.y), max(box.right, p.x), max(box.bottom, p.y)) }
        return Box(tight.left - margin, tight.top - margin, tight.right + margin, tight.bottom + margin)
    }

    /** [points] with [next] added, unless it is too close to the last one to matter. */
    fun extendStroke(points: List<PagePoint>, next: PagePoint): List<PagePoint> {
        val last = points.lastOrNull() ?: return listOf(next)
        if (hypot(next.x - last.x, next.y - last.y) < MIN_STROKE_STEP) return points
        return points + next
    }

    /** One line under each line box of a selection, just above its bottom edge. */
    fun underlinesOf(lines: List<Box>): List<Pair<PagePoint, PagePoint>> = lines.map { line ->
        val y = line.bottom - UNDERLINE_WIDTH
        PagePoint(line.left, y) to PagePoint(line.right, y)
    }

    /**
     * Where a signature [aspect] (height / width) goes: across the drag from [start] to [end], or centred on a
     * click at its default width. The height follows the width; the box stays on the page.
     */
    fun placeSignature(start: PagePoint, end: PagePoint, aspect: Float, page: Size2): Box {
        val isDrag = abs(end.x - start.x) >= MIN_SIGNATURE_DRAG
        if (!isDrag) {
            val height = SIGNATURE_WIDTH * aspect
            val left = start.x - SIGNATURE_WIDTH / 2
            val top = start.y - height / 2
            return keepOnPage(Box(left, top, left + SIGNATURE_WIDTH, top + height), page)
        }
        val width = abs(end.x - start.x)
        val left = min(start.x, end.x)
        val height = width * aspect
        val top = (start.y - height).takeIf { end.y < start.y } ?: start.y
        return keepOnPage(Box(left, top, left + width, top + height), page)
    }

    /** A signature of [aspect] (height / width) as large as fits in [field], centred in it. */
    fun fitInto(field: Box, aspect: Float): Box {
        val fieldWidth = field.right - field.left
        val fieldHeight = field.bottom - field.top
        val width = min(fieldWidth, fieldHeight / aspect)
        val height = width * aspect
        val left = field.left + (fieldWidth - width) / 2
        val top = field.top + (fieldHeight - height) / 2
        return Box(left, top, left + width, top + height)
    }

    /** The box of a note with [text], its top left corner at [at], wide enough for its longest line. */
    fun noteBox(at: PagePoint, text: String, page: Size2): Box {
        val lines = text.lines()
        val longest = lines.maxOf { it.length }
        val width = (longest * NOTE_CHAR_WIDTH + NOTE_PADDING * 2).coerceIn(NOTE_MIN_WIDTH, NOTE_MAX_WIDTH)
        val wrapped = lines.sumOf { line -> max(1, (line.length * NOTE_CHAR_WIDTH / (width - NOTE_PADDING * 2)).toInt() + 1) }
        val height = wrapped * NOTE_LINE_HEIGHT + NOTE_PADDING * 2
        return keepOnPage(Box(at.x, at.y, at.x + width, at.y + height), page)
    }

    /** [box] moved, not resized, so that it lies on the page (when it fits). */
    fun keepOnPage(box: Box, page: Size2): Box {
        val width = box.right - box.left
        val height = box.bottom - box.top
        val left = box.left.coerceIn(0f, max(0f, page.width - width))
        val top = box.top.coerceIn(0f, max(0f, page.height - height))
        return Box(left, top, left + width, top + height)
    }
}

/** Platform lists the marks live in: a page's annotations, or its content objects. */
enum class MarkKind { ANNOTATION, OBJECT }

/** A mark on a page: its list and its position (id) in that list. */
data class MarkRef(val page: Int, val kind: MarkKind, val id: Int)

/** One change to a PDF that undo can take back. [T] is a removed mark, kept so it can be put back. */
sealed interface MarkStep<T> {
    data class Added<T>(val ref: MarkRef) : MarkStep<T>

    /** [box] is where an erased signature was, so it stays erasable once it is back. */
    data class Removed<T>(val page: Int, val kind: MarkKind, val mark: T, val box: Box?) : MarkStep<T>
}

/**
 * The undo history of the marks added to or erased from a PDF, and the signatures placed on it (page content
 * objects that only this session may erase). The platform's ids are positions in a page's list, so removing
 * a mark moves the later ones down: every removal goes through [forget], which shifts the ids kept here.
 */
class MarkHistory<T> {
    private val steps = ArrayDeque<MarkStep<T>>()
    private val placed = mutableListOf<Pair<MarkRef, Box>>()

    val canUndo: Boolean get() = steps.isNotEmpty()

    /** A mark was added; [box] makes it an erasable signature. */
    fun added(ref: MarkRef, box: Box? = null) {
        steps.addLast(MarkStep.Added(ref))
        box?.let { placed += ref to it }
    }

    /** A mark was erased; [mark] lets undo put it back. */
    fun erased(ref: MarkRef, mark: T) {
        val box = placed.firstOrNull { it.first == ref }?.second
        forget(ref)
        steps.addLast(MarkStep.Removed(ref.page, ref.kind, mark, box))
    }

    /** The last change, taken off the history; the caller reverses it. */
    fun takeLast(): MarkStep<T>? = steps.removeLastOrNull()

    /** A mark put back by undo, now at [ref]. */
    fun restored(ref: MarkRef, box: Box?) {
        box?.let { placed += ref to it }
    }

    /** The mark at [ref] is gone: steps about it are dropped and the later ids on its list move down by one. */
    fun forget(ref: MarkRef) {
        val kept = steps.filterNot { it is MarkStep.Added && it.ref == ref }.map { step -> shifted(step, ref) }
        steps.clear()
        steps.addAll(kept)
        val keptPlaced = placed.filterNot { it.first == ref }.map { (other, box) -> shiftedRef(other, ref) to box }
        placed.clear()
        placed.addAll(keptPlaced)
    }

    /** The signature placed by this session under ([x], [y]) on [page], the last placed first. */
    fun signatureAt(page: Int, x: Float, y: Float): MarkRef? =
        placed.lastOrNull { (ref, box) -> ref.page == page && box.contains(x, y) }?.first

    fun clear() {
        steps.clear()
        placed.clear()
    }

    private fun shifted(step: MarkStep<T>, removed: MarkRef): MarkStep<T> = when (step) {
        is MarkStep.Added -> MarkStep.Added(shiftedRef(step.ref, removed))
        is MarkStep.Removed -> step
    }

    private fun shiftedRef(ref: MarkRef, removed: MarkRef): MarkRef {
        val isAfter = ref.page == removed.page && ref.kind == removed.kind && ref.id > removed.id
        return ref.copy(id = ref.id - 1).takeIf { isAfter } ?: ref
    }
}
