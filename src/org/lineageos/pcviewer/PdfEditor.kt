package org.lineageos.pcviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.pdf.component.PdfAnnotation
import android.graphics.pdf.component.PdfPageObject
import android.graphics.pdf.models.FormEditRecord
import android.graphics.pdf.models.FormWidgetInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.lineageos.pcviewer.core.Box
import org.lineageos.pcviewer.core.MarkHistory
import org.lineageos.pcviewer.core.MarkKind
import org.lineageos.pcviewer.core.MarkRef
import org.lineageos.pcviewer.core.MarkStep
import org.lineageos.pcviewer.core.PagePoint
import org.lineageos.pcviewer.core.PdfMarks
import org.lineageos.pcviewer.core.PdfTool
import org.lineageos.pcviewer.core.Size2

/** The dialogs of PDF editing. */
sealed interface PdfDialog {
    data class TextField(val page: Int, val field: FormWidgetInfo) : PdfDialog

    data class Choice(val page: Int, val field: FormWidgetInfo) : PdfDialog

    data class Note(val page: Int, val at: PagePoint) : PdfDialog

    /** Draw or type a signature; with [field] it goes straight into that signature field. */
    data class Signature(val field: SignatureField?) : PdfDialog
}

data class SignatureField(val page: Int, val box: Box)

/**
 * A signature picture ready to be placed; [aspect] is its height over its width. [bitmap] keeps unpremultiplied alpha
 * for pdfium, and a Canvas refuses to draw that, so the screen draws [preview], the same pixels premultiplied.
 */
class SignaturePicture(val bitmap: Bitmap) {
    val aspect: Float get() = bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)

    // getPixels gives unpremultiplied colours whatever the bitmap holds; createBitmap from colours premultiplies them.
    val preview: Bitmap by lazy {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        Bitmap.createBitmap(pixels, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    }
}

/** A removed mark, kept by the undo history so it can be put back. */
sealed interface RemovedMark {
    class Annotation(val annotation: PdfAnnotation) : RemovedMark

    class Content(val pageObject: PdfPageObject) : RemovedMark
}

/**
 * Filling, marking up and signing the PDF on screen, through the platform's PdfRenderer editing APIs: form
 * fields (FormWidgetInfo, FormEditRecord), text selection (selectContent), annotations and page objects. The
 * changes live in the open document until the view model saves it.
 */
class PdfEditor(private val context: Context, private val scope: CoroutineScope, private val message: (Int) -> Unit) {
    private var document: PdfDocument? = null
    private val history = MarkHistory<RemovedMark>()
    private var selectJob: Job? = null
    private var formsChanged = false

    var isMarkupOpen by mutableStateOf(false)
        private set
    var tool by mutableStateOf(PdfTool.SELECT)
        private set
    var color by mutableIntStateOf(INK_COLORS.first())
        private set
    var selection by mutableStateOf<PdfSelection?>(null)
        private set
    var isDirty by mutableStateOf(false)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var signature by mutableStateOf<SignaturePicture?>(null)
        private set
    var dialog by mutableStateOf<PdfDialog?>(null)
        private set

    /** What a click on the page does with each tool; SELECT clicks are fields and links, handled by the pane. */
    private val taps: Map<PdfTool, (Int, PagePoint) -> Unit> = mapOf(
        PdfTool.SELECT to { _, _ -> selection = null },
        PdfTool.INK to { page, at -> addInk(page, listOf(at)) },
        PdfTool.NOTE to { page, at -> dialog = PdfDialog.Note(page, at) },
        PdfTool.SIGN to { page, at -> placeSignature(page, at, at) },
        PdfTool.ERASE to ::erase,
    )

    /** What the end of a drag does with each tool; the selection was already made while dragging. */
    private val drags: Map<PdfTool, (Int, PagePoint, PagePoint, List<PagePoint>) -> Unit> = mapOf(
        PdfTool.HIGHLIGHT to { _, _, _, _ -> highlightSelection() },
        PdfTool.UNDERLINE to { _, _, _, _ -> underlineSelection() },
        PdfTool.INK to { page, _, _, points -> addInk(page, points) },
        PdfTool.SIGN to { page, start, end, _ -> placeSignature(page, start, end) },
    )

    /** What a click on each kind of form field does. */
    private val fieldActions: Map<Int, (Int, FormWidgetInfo) -> Unit> = mapOf(
        FormWidgetInfo.WIDGET_TYPE_TEXTFIELD to { page, field -> dialog = PdfDialog.TextField(page, field) },
        FormWidgetInfo.WIDGET_TYPE_COMBOBOX to { page, field -> dialog = PdfDialog.Choice(page, field) },
        FormWidgetInfo.WIDGET_TYPE_LISTBOX to { page, field -> dialog = PdfDialog.Choice(page, field) },
        FormWidgetInfo.WIDGET_TYPE_CHECKBOX to ::click,
        FormWidgetInfo.WIDGET_TYPE_RADIOBUTTON to ::click,
        FormWidgetInfo.WIDGET_TYPE_PUSHBUTTON to ::click,
        FormWidgetInfo.WIDGET_TYPE_SIGNATURE to { page, field ->
            dialog = PdfDialog.Signature(SignatureField(page, PdfMarkup.boxOf(field.widgetRect)))
        },
    )

    /** Tools that select text while dragging. */
    private val selectingTools = setOf(PdfTool.SELECT, PdfTool.HIGHLIGHT, PdfTool.UNDERLINE)

    /** A new document on screen: nothing is selected, changed or undoable. */
    fun reset(next: PdfDocument?) {
        selectJob?.cancel()
        document = next
        selection = null
        dialog = null
        tool = PdfTool.SELECT
        markClean()
    }

    /** The changes were saved (or dropped): leaving no longer asks, and undo starts over. */
    fun markClean() {
        history.clear()
        formsChanged = false
        isDirty = false
        canUndo = false
    }

    fun toggleMarkup() {
        isMarkupOpen = !isMarkupOpen
        tool = PdfTool.SELECT
    }

    /** Signing without a signature first asks for one. */
    fun chooseTool(next: PdfTool) {
        tool = next
        if (next == PdfTool.SIGN && signature == null) dialog = PdfDialog.Signature(null)
    }

    fun chooseColor(next: Int) {
        color = next
    }

    fun newSignature() {
        dialog = PdfDialog.Signature(null)
    }

    fun dismissDialog() {
        dialog = null
    }

    /** Escape: closes the selection, then the tool, then the markup bar. True when it closed something. */
    fun escape(): Boolean {
        selection?.let {
            selection = null
            return true
        }
        if (tool != PdfTool.SELECT) {
            tool = PdfTool.SELECT
            return true
        }
        if (!isMarkupOpen) return false
        isMarkupOpen = false
        return true
    }

    // Pointer input from the pages

    fun onTap(page: Int, at: PagePoint) {
        taps[tool]?.invoke(page, at)
    }

    fun onField(page: Int, field: FormWidgetInfo) {
        if (field.isReadOnly) return message(R.string.pdf_field_read_only)
        fieldActions[field.widgetType]?.invoke(page, field)
    }

    /** A drag in progress: tools that select text follow it. */
    fun onDrag(page: Int, start: PagePoint, end: PagePoint) {
        if (tool !in selectingTools) return
        val shown = document ?: return
        selectJob?.cancel()
        selectJob = scope.launch { selection = shown.select(page, start, end) }
    }

    fun onDragEnd(page: Int, start: PagePoint, end: PagePoint, points: List<PagePoint>) {
        val pending = selectJob
        scope.launch {
            pending?.join()
            drags[tool]?.invoke(page, start, end, points)
        }
    }

    // Text

    fun copySelection() {
        val text = selection?.text ?: return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
        message(R.string.pdf_copied)
    }

    fun highlightSelection() {
        val selected = selection?.takeIf { it.boxes.isNotEmpty() } ?: return
        selection = null
        addAnnotation(selected.page, PdfMarkup.highlight(selected.boxes))
    }

    fun underlineSelection() {
        val selected = selection?.takeIf { it.boxes.isNotEmpty() } ?: return
        selection = null
        addAnnotation(selected.page, PdfMarkup.underline(selected.boxes, color))
    }

    // Forms

    fun fillText(page: Int, field: FormWidgetInfo, text: String) {
        dialog = null
        edit(FormEditRecord.Builder(FormEditRecord.EDIT_TYPE_SET_TEXT, page, field.widgetIndex).setText(text).build())
    }

    fun choose(page: Int, field: FormWidgetInfo, indices: List<Int>) {
        dialog = null
        edit(FormEditRecord.Builder(FormEditRecord.EDIT_TYPE_SET_INDICES, page, field.widgetIndex).setSelectedIndices(indices.toIntArray()).build())
    }

    private fun click(page: Int, field: FormWidgetInfo) {
        val rect = field.widgetRect
        val center = Point(rect.centerX(), rect.centerY())
        edit(FormEditRecord.Builder(FormEditRecord.EDIT_TYPE_CLICK, page, field.widgetIndex).setClickPoint(center).build())
    }

    private fun edit(record: FormEditRecord) {
        val shown = document ?: return
        scope.launch {
            if (!shown.editForm(record)) return@launch message(R.string.pdf_field_failed)
            formsChanged = true
            changed()
        }
    }

    // Notes, ink and signatures

    fun addNote(page: Int, at: PagePoint, text: String) {
        dialog = null
        val size = pageSize(page) ?: return
        text.takeIf { it.isNotBlank() }?.let { addAnnotation(page, PdfMarkup.note(PdfMarks.noteBox(at, it, size), it)) }
    }

    /** A new signature from the dialog: into the field it was asked for, or ready to place with a click. */
    fun useSignature(picture: Bitmap, field: SignatureField?) {
        dialog = null
        val ready = SignaturePicture(picture)
        signature = ready
        field?.let { return addSignature(it.page, PdfMarks.fitInto(it.box, ready.aspect), ready) }
        tool = PdfTool.SIGN
        message(R.string.pdf_place_signature)
    }

    private fun placeSignature(page: Int, start: PagePoint, end: PagePoint) {
        val ready = signature ?: return newSignature()
        val size = pageSize(page) ?: return
        addSignature(page, PdfMarks.placeSignature(start, end, ready.aspect, size), ready)
        tool = PdfTool.SELECT
    }

    private fun addSignature(page: Int, box: Box, picture: SignaturePicture) {
        val shown = document ?: return
        scope.launch {
            val id = shown.addObject(page, PdfMarkup.signature(picture.bitmap, box))
            if (id < 0) return@launch message(R.string.pdf_mark_failed)
            history.added(MarkRef(page, MarkKind.OBJECT, id), box)
            changed()
        }
    }

    private fun addInk(page: Int, points: List<PagePoint>) {
        points.takeIf { it.isNotEmpty() }?.let { addAnnotation(page, PdfMarkup.ink(it, color)) }
    }

    private fun addAnnotation(page: Int, annotation: PdfAnnotation) {
        val shown = document ?: return
        scope.launch {
            val id = shown.addAnnotation(page, annotation)
            if (id < 0) return@launch message(R.string.pdf_mark_failed)
            history.added(MarkRef(page, MarkKind.ANNOTATION, id))
            changed()
        }
    }

    // Erase and undo

    /** Removes the annotation under the eraser, or a signature this session placed there. */
    private fun erase(page: Int, at: PagePoint) {
        val shown = document ?: return
        scope.launch {
            val hit = shown.annotations(page).lastOrNull { (_, annotation) ->
                PdfMarkup.boxesOf(annotation).any { it.contains(at.x, at.y) }
            }
            hit?.let { (id, annotation) -> return@launch eraseMark(shown, MarkRef(page, MarkKind.ANNOTATION, id), RemovedMark.Annotation(annotation)) }
            val placed = history.signatureAt(page, at.x, at.y) ?: return@launch
            val content = shown.pageObject(page, placed.id) ?: return@launch
            eraseMark(shown, placed, RemovedMark.Content(content))
        }
    }

    private suspend fun eraseMark(shown: PdfDocument, ref: MarkRef, mark: RemovedMark) {
        if (!remove(shown, ref)) return message(R.string.pdf_mark_failed)
        history.erased(ref, mark)
        changed()
    }

    fun undo() {
        val shown = document ?: return
        val step = history.takeLast() ?: return
        scope.launch {
            when (step) {
                is MarkStep.Added -> if (remove(shown, step.ref)) history.forget(step.ref)
                is MarkStep.Removed -> restore(shown, step)
            }
            changed()
        }
    }

    private suspend fun restore(shown: PdfDocument, step: MarkStep.Removed<RemovedMark>) {
        val id = when (val mark = step.mark) {
            is RemovedMark.Annotation -> shown.addAnnotation(step.page, mark.annotation)
            is RemovedMark.Content -> shown.addObject(step.page, mark.pageObject)
        }
        if (id >= 0) history.restored(MarkRef(step.page, step.kind, id), step.box)
    }

    private suspend fun remove(shown: PdfDocument, ref: MarkRef): Boolean = when (ref.kind) {
        MarkKind.ANNOTATION -> shown.removeAnnotation(ref.page, ref.id)
        MarkKind.OBJECT -> shown.removeObject(ref.page, ref.id)
    }

    /** Undoing every mark leaves the file as it was, unless a form field was filled. */
    private fun changed() {
        canUndo = history.canUndo
        isDirty = formsChanged || canUndo
    }

    private fun pageSize(page: Int): Size2? =
        document?.pageSizes?.getOrNull(page)?.let { Size2(it.width.toFloat(), it.height.toFloat()) }

    companion object {
        private const val CLIP_LABEL = "PDF"

        /** Pen colours for ink, underlines and signatures: black, blue, red, green. */
        val INK_COLORS = listOf(0xFF202124.toInt(), 0xFF1A56DB.toInt(), 0xFFD93025.toInt(), 0xFF188038.toInt())
    }
}
