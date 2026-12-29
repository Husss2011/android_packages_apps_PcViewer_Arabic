package org.lineageos.pcviewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.graphics.pdf.component.PdfAnnotation
import android.graphics.pdf.component.PdfPageObject
import android.graphics.pdf.models.FormEditRecord
import android.graphics.pdf.models.FormWidgetInfo
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lineageos.pcviewer.core.Box
import org.lineageos.pcviewer.core.LinkTarget
import org.lineageos.pcviewer.core.PageLink
import org.lineageos.pcviewer.core.PagePoint
import org.lineageos.pcviewer.core.PixelSize
import org.lineageos.pcviewer.core.RenderSizes

/** Text selected on one page: what it says and the boxes of its lines, in points. */
data class PdfSelection(val page: Int, val text: String, val boxes: List<Box>)

/**
 * A PDF opened with the platform's PdfRenderer (framework-pdf, backed by pdfium). The renderer allows one open
 * page at a time and is not thread safe, so every page goes through [lock]. Page sizes, search boxes, link
 * boxes, form fields and marks are in points (1/72 inch) from the page's top left corner.
 *
 * Form edits, annotations and page objects change the document in memory; [save] writes it out. Each change
 * bumps the page's [revisionOf], so the page is drawn again.
 */
class PdfDocument private constructor(
    private val renderer: PdfRenderer,
    private val descriptor: ParcelFileDescriptor,
    val pageSizes: List<PixelSize>,
    val hasForm: Boolean,
) {
    private val lock = Mutex()
    private var closed = false
    private val revisions = mutableStateListOf<Int>().apply { repeat(pageSizes.size) { add(0) } }

    val pageCount: Int get() = pageSizes.size

    /** Changes each time the page is edited; read it to draw the page again. */
    fun revisionOf(index: Int): Int = revisions[index]

    /** The page drawn [targetWidth] pixels wide on white, with its form fields and markup, or null once closed. */
    suspend fun render(index: Int, targetWidth: Int): Bitmap? = onPage(index) { page ->
        val size = RenderSizes.pageSize(page.width, page.height, targetWidth, RenderSizes.MAX_PAGE_PIXELS)
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, DISPLAY)
        }
    }

    /** Each page's matches, each match as the boxes of its lines. */
    suspend fun search(query: String): List<List<List<Box>>> = (0 until pageCount).map { index ->
        onPage(index) { page -> page.searchText(query).map { match -> match.bounds.map(::boxOf) } }.orEmpty()
    }

    /** Web links and links to other pages of the document. */
    suspend fun links(index: Int): List<PageLink> = onPage(index) { page ->
        val web = page.linkContents.map { link -> PageLink(link.bounds.map(::boxOf), LinkTarget.Web(link.uri.toString())) }
        val internal = page.gotoLinks.map { link ->
            PageLink(link.bounds.map(::boxOf), LinkTarget.Page(link.destination.pageNumber, link.destination.yCoordinate))
        }
        web + internal
    }.orEmpty()

    /** The page's AcroForm fields (text, check boxes, radio buttons, lists, signatures). */
    suspend fun formFields(index: Int): List<FormWidgetInfo> {
        if (!hasForm) return emptyList()
        return onPage(index) { page -> page.formWidgetInfos }.orEmpty()
    }

    /** Fills a form field; false when the field refused the edit. */
    suspend fun editForm(record: FormEditRecord): Boolean {
        val done = onPage(record.pageNumber) { page -> runCatching { page.applyEdit(record) }.isSuccess } ?: false
        touch(record.pageNumber, done)
        return done
    }

    /** The text between two points of a page, or null when there is none. */
    suspend fun select(index: Int, from: PagePoint, to: PagePoint): PdfSelection? = onPage(index) { page ->
        val contents = page.selectContent(boundaryOf(from), boundaryOf(to))?.selectedTextContents.orEmpty()
        val text = contents.joinToString("") { it.text }
        PdfSelection(index, text, contents.flatMap { content -> content.bounds.map(::boxOf) }).takeIf { text.isNotEmpty() }
    }

    /** The page's highlight, stamp and free text annotations, with their ids. */
    suspend fun annotations(index: Int): List<Pair<Int, PdfAnnotation>> = onPage(index) { page ->
        page.pageAnnotations.map { it.first to it.second }
    }.orEmpty()

    /** The new annotation's id, or -1 when the page refused it. */
    suspend fun addAnnotation(index: Int, annotation: PdfAnnotation): Int {
        val id = onPage(index) { page -> runCatching { page.addPageAnnotation(annotation) }.getOrDefault(-1) } ?: -1
        touch(index, id >= 0)
        return id
    }

    suspend fun removeAnnotation(index: Int, id: Int): Boolean {
        val done = onPage(index) { page -> runCatching { page.removePageAnnotation(id) }.isSuccess } ?: false
        touch(index, done)
        return done
    }

    /** Adds [pageObject] to the page's content; its id, or -1 when the page refused it. */
    suspend fun addObject(index: Int, pageObject: PdfPageObject): Int {
        val id = onPage(index) { page -> runCatching { page.addPageObject(pageObject) }.getOrDefault(-1) } ?: -1
        touch(index, id >= 0)
        return id
    }

    /** The content object [id] of the page, kept so undo can put it back after it is removed. */
    suspend fun pageObject(index: Int, id: Int): PdfPageObject? = onPage(index) { page ->
        page.pageObjects.firstOrNull { it.first == id }?.second
    }

    suspend fun removeObject(index: Int, id: Int): Boolean {
        val done = onPage(index) { page -> runCatching { page.removePageObject(id) }.isSuccess } ?: false
        touch(index, done)
        return done
    }

    /**
     * Writes the document with its changes to [temp], then hands it to [deliver] while no page is drawn. With
     * [closeAfter] the document closes once delivered: the file it was read from has just been replaced.
     */
    suspend fun save(temp: File, closeAfter: Boolean, deliver: (File) -> Unit) = lock.withLock {
        withContext(Dispatchers.IO) {
            check(!closed) { "document closed" }
            // PdfRenderer.write closes the descriptor it gets.
            renderer.write(ParcelFileDescriptor.open(temp, WRITE_MODE), false)
            deliver(temp)
            if (closeAfter) closeNow()
        }
    }

    fun close() {
        CLOSER.launch(NonCancellable) { lock.withLock { closeNow() } }
    }

    private fun closeNow() {
        if (closed) return
        closed = true
        renderer.close()
        descriptor.close()
    }

    /** Runs on the caller's thread (the main one), after the page work: the page is drawn again. */
    private fun touch(index: Int, changed: Boolean) {
        if (changed) revisions[index] = revisions[index] + 1
    }

    private suspend fun <T> onPage(index: Int, work: (PdfRenderer.Page) -> T): T? = lock.withLock {
        withContext(Dispatchers.IO) {
            renderer.takeUnless { closed }?.openPage(index)?.use(work)
        }
    }

    private fun boundaryOf(point: PagePoint) = SelectionBoundary(Point(point.x.toInt(), point.y.toInt()))

    private fun boxOf(rect: RectF) = Box(rect.left, rect.top, rect.right, rect.bottom)

    companion object {
        private val CLOSER = CoroutineScope(Dispatchers.IO)
        private const val WRITE_MODE =
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE

        /** Form fields and every kind of markup the platform draws (highlights, stamps, free text, notes). */
        private val DISPLAY = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
            .setRenderFlags(
                RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                    RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS,
            )
            .setRenderFormContentMode(RenderParams.RENDER_FORM_CONTENT_ENABLED)
            .build()

        /**
         * Reads every page's size up front so the page list can be laid out before any page is drawn. A
         * protected PDF opened without its [password], or with a wrong one, throws SecurityException.
         */
        fun open(descriptor: ParcelFileDescriptor, password: String? = null): PdfDocument {
            val params = password?.let { LoadParams.Builder().setPassword(it).build() }
            val renderer = params?.let { PdfRenderer(descriptor, it) } ?: PdfRenderer(descriptor)
            val sizes = (0 until renderer.pageCount).map { index ->
                renderer.openPage(index).use { PixelSize(it.width, it.height) }
            }
            return PdfDocument(renderer, descriptor, sizes, renderer.pdfFormType == PdfRenderer.PDF_FORM_TYPE_ACRO_FORM)
        }
    }
}
