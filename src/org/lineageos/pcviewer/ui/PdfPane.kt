package org.lineageos.pcviewer.ui

import android.graphics.pdf.models.FormWidgetInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.lineageos.pcui.scroll.desktopHorizontalScroll
import org.lineageos.pcui.scroll.mouseDragScroll
import org.lineageos.pcui.scroll.rememberScrollbarAdapter
import org.lineageos.pcui.scroll.scrollbar
import org.lineageos.pcviewer.PdfDocument
import org.lineageos.pcviewer.PdfEditor
import org.lineageos.pcviewer.PdfMarkup
import org.lineageos.pcviewer.PdfSearch
import org.lineageos.pcviewer.R
import org.lineageos.pcviewer.core.Box
import org.lineageos.pcviewer.core.LinkHits
import org.lineageos.pcviewer.core.LinkTarget
import org.lineageos.pcviewer.core.PageLink
import org.lineageos.pcviewer.core.PagePoint
import org.lineageos.pcviewer.core.PdfMarks
import org.lineageos.pcviewer.core.PdfTool
import org.lineageos.pcviewer.core.PixelSize
import org.lineageos.pcviewer.core.Size2

private val PAGE_SPACING = 12.dp
private val MAX_PAGE_WIDTH = 960.dp
private const val WHEEL_ZOOM_STEP = 1.1f

/** The pointer over a page, by tool: text tools show the text cursor, drawing tools a cross. */
private val TOOL_POINTERS = mapOf(
    PdfTool.HIGHLIGHT to PointerIcon.Text,
    PdfTool.UNDERLINE to PointerIcon.Text,
    PdfTool.INK to PointerIcon.Crosshair,
    PdfTool.NOTE to PointerIcon.Crosshair,
    PdfTool.SIGN to PointerIcon.Crosshair,
    PdfTool.ERASE to PointerIcon.Hand,
)

data class PdfActions(
    val onZoomBy: (Float) -> Unit,
    val onPage: (Int) -> Unit,
    val onWebLink: (String) -> Unit,
)

/**
 * The pages one under the other, [zoom] times the width that fits the window; wider pages scroll sideways.
 * Ctrl + mouse wheel zooms, the wheel alone scrolls. Only the pages in view are drawn. Search matches are
 * highlighted and the selected one is scrolled into view; links open and form fields are filled on click; a
 * mouse drag selects text. The markup tools of [editor] take every press on a page.
 */
@Composable
fun PdfPane(document: PdfDocument, zoom: Float, search: PdfSearch?, editor: PdfEditor, initialPage: Int, actions: PdfActions) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialPage.coerceIn(0, (document.pageCount - 1).coerceAtLeast(0)))
    val scope = rememberCoroutineScope()
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect(actions.onPage) }
    val selected = search?.cursor?.current
    LaunchedEffect(selected) { selected?.let { list.animateScrollToItem(it.page) } }
    val onLink: (PageLink) -> Unit = { link ->
        when (val target = link.target) {
            is LinkTarget.Web -> actions.onWebLink(target.uri)
            is LinkTarget.Page -> scope.launch { list.animateScrollToItem(target.index) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { zoomWithCtrlWheel(actions.onZoomBy) }) {
        val fitWidth = minOf(maxWidth - PAGE_SPACING * 4, MAX_PAGE_WIDTH)
        val pageWidth = fitWidth * zoom
        val listWidth = maxOf(maxWidth, pageWidth + PAGE_SPACING * 4)
        // A mouse drag on a page selects text or marks it up; between the pages it scrolls.
        Box(Modifier.fillMaxSize().scrollbar(rememberScrollbarAdapter(list)).desktopHorizontalScroll(rememberScrollState())) {
            LazyColumn(
                state = list,
                modifier = Modifier.width(listWidth).fillMaxHeight().mouseDragScroll(list),
                contentPadding = PaddingValues(top = TOP_INSET, bottom = BOTTOM_INSET),
                verticalArrangement = Arrangement.spacedBy(PAGE_SPACING),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(document.pageCount) { index ->
                    PdfPage(document, index, pageWidth, matchesOn(search, index), editor, onLink)
                }
            }
        }
    }
}

/** This page's matches: every match's boxes, and which of them is selected. */
private data class PageMatches(val all: List<List<Box>>, val selected: List<Box>?)

private fun matchesOn(search: PdfSearch?, page: Int): PageMatches {
    val cursor = search?.cursor ?: return PageMatches(emptyList(), null)
    val all = cursor.matches.filter { it.page == page }.map { it.match }
    return PageMatches(all, cursor.current?.takeIf { it.page == page }?.match)
}

private suspend fun PointerInputScope.zoomWithCtrlWheel(onZoomBy: (Float) -> Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val isCtrlWheel = event.type == PointerEventType.Scroll && event.keyboardModifiers.isCtrlPressed
            if (!isCtrlWheel) continue
            val change = event.changes.first()
            onZoomBy(WHEEL_ZOOM_STEP.pow(-change.scrollDelta.y))
            change.consume()
        }
    }
}

/** What a press on a page reports, in page points. */
private class PageGestures(
    val onTap: (PagePoint) -> Unit,
    val onDrag: (PagePoint, PagePoint) -> Unit,
    val onDragEnd: (PagePoint, PagePoint) -> Unit,
)

/**
 * Presses on a page. With [isEveryPointer] (a markup tool) every press is taken; otherwise only the mouse's,
 * so a finger still scrolls the pages. A press that does not move is a click.
 */
private suspend fun PointerInputScope.detectPageGestures(isEveryPointer: Boolean, scale: () -> Float, gestures: () -> PageGestures) =
    awaitEachGesture {
        val down = awaitFirstDown()
        val isMouse = down.type == PointerType.Mouse
        if (!isEveryPointer && !isMouse) return@awaitEachGesture
        if (isMouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        down.consume()
        val toPage = { at: Offset -> PagePoint(at.x / scale(), at.y / scale()) }
        val start = toPage(down.position)
        var end = start
        var isDragging = false
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            change.consume()
            end = toPage(change.position)
            if (!change.pressed) break
            isDragging = isDragging || (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            if (isDragging) gestures().onDrag(start, end)
        }
        if (isDragging) gestures().onDragEnd(start, end) else gestures().onTap(start)
    }

/** The pointer resting over the page, for the signature preview; null once it leaves. */
private suspend fun PointerInputScope.trackHover(scale: () -> Float, onHover: (PagePoint?) -> Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val at = event.changes.first().position
            val isInside = event.type != PointerEventType.Exit
            onHover(PagePoint(at.x / scale(), at.y / scale()).takeIf { isInside })
        }
    }
}

@Composable
private fun PdfPage(document: PdfDocument, index: Int, width: Dp, matches: PageMatches, editor: PdfEditor, onLink: (PageLink) -> Unit) {
    val page = document.pageSizes[index]
    val targetWidth = with(LocalDensity.current) { width.toPx().roundToInt() }
    val revision = document.revisionOf(index)
    val bitmap by produceState<ImageBitmap?>(null, document, index, targetWidth, revision) {
        value = document.render(index, targetWidth)?.asImageBitmap()
    }
    val links by produceState(emptyList<PageLink>(), document, index) { value = document.links(index) }
    val fields by produceState(emptyList<FormWidgetInfo>(), document, index, revision) { value = document.formFields(index) }
    var stroke by remember { mutableStateOf(emptyList<PagePoint>()) }
    var dragBox by remember { mutableStateOf<Pair<PagePoint, PagePoint>?>(null) }
    var hover by remember { mutableStateOf<PagePoint?>(null) }
    val tool = editor.tool
    // Pixels per page point: pointer positions are divided by it to land in page points.
    val scale by rememberUpdatedState(targetWidth.toFloat() / page.width.coerceAtLeast(1))
    val currentFields by rememberUpdatedState(fields)
    val currentLinks by rememberUpdatedState(links)
    val onTap: (PagePoint) -> Unit = { at ->
        tapOnPage(editor, index, at, currentFields, currentLinks, onLink)
    }
    val gestures = PageGestures(
        onTap = onTap,
        onDrag = { start, end ->
            editor.onDrag(index, start, end)
            stroke = PdfMarks.extendStroke(stroke.ifEmpty { listOf(start) }, end).takeIf { tool == PdfTool.INK }.orEmpty()
            dragBox = (start to end).takeIf { tool == PdfTool.SIGN }
        },
        onDragEnd = { start, end ->
            editor.onDragEnd(index, start, end, PdfMarks.extendStroke(stroke.ifEmpty { listOf(start) }, end))
            stroke = emptyList()
            dragBox = null
        },
    )
    val currentGestures by rememberUpdatedState(gestures)
    val description = stringResource(R.string.page_indicator, index + 1, document.pageCount)
    val colors = PageColors(
        match = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
        current = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f),
        field = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        selection = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f),
        ink = Color(editor.color),
    )
    Box(
        Modifier.width(width).aspectRatio(page.width.toFloat() / page.height.coerceAtLeast(1))
            .shadow(6.dp, RoundedCornerShape(4.dp)).clip(RoundedCornerShape(4.dp)).background(Color.White).semantics { contentDescription = description }
            .pointerHoverIcon(TOOL_POINTERS[tool] ?: PointerIcon.Default)
            .pointerInput(Unit) { detectTapGestures { at -> currentGestures.onTap(PagePoint(at.x / scale, at.y / scale)) } }
            .pointerInput(tool) { detectPageGestures(tool != PdfTool.SELECT, { scale }, { currentGestures }) }
            .pointerInput(tool) { if (tool == PdfTool.SIGN) trackHover({ scale }) { hover = it } },
    ) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxWidth()) }
        Canvas(Modifier.fillMaxSize()) {
            val scale = size.width / page.width.coerceAtLeast(1)
            fields.filterNot { it.isReadOnly }.forEach { drawBox(colors.field, PdfMarkup.boxOf(it.widgetRect), scale) }
            matches.all.forEach { boxes ->
                val color = colors.current.takeIf { boxes == matches.selected } ?: colors.match
                boxes.forEach { drawBox(color, it, scale) }
            }
            editor.selection?.takeIf { it.page == index }?.boxes?.forEach { drawBox(colors.selection, it, scale) }
            drawStroke(stroke, colors.ink, scale)
        }
        SignaturePreview(editor, page, previewBox(editor, page, tool, dragBox, hover))
    }
}

/** Taps with the select tool fill form fields and follow links; the other tools get every tap. */
private fun tapOnPage(editor: PdfEditor, index: Int, at: PagePoint, fields: List<FormWidgetInfo>, links: List<PageLink>, onLink: (PageLink) -> Unit) {
    if (editor.tool != PdfTool.SELECT) return editor.onTap(index, at)
    fields.lastOrNull { PdfMarkup.boxOf(it.widgetRect).contains(at.x, at.y) }?.let { return editor.onField(index, it) }
    LinkHits.find(links, at.x, at.y)?.let { return onLink(it) }
    editor.onTap(index, at)
}

private data class PageColors(val match: Color, val current: Color, val field: Color, val selection: Color, val ink: Color)

private fun DrawScope.drawBox(color: Color, box: Box, scale: Float) {
    drawRect(color, Offset(box.left * scale, box.top * scale), Size((box.right - box.left) * scale, (box.bottom - box.top) * scale))
}

private fun DrawScope.drawStroke(points: List<PagePoint>, color: Color, scale: Float) {
    if (points.size < 2) return
    val path = Path().apply {
        moveTo(points.first().x * scale, points.first().y * scale)
        points.drop(1).forEach { lineTo(it.x * scale, it.y * scale) }
    }
    drawPath(path, color, style = Stroke(width = PdfMarks.INK_WIDTH * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Where the signature would land: across the drag, or under the resting pointer. */
private fun previewBox(editor: PdfEditor, page: PixelSize, tool: PdfTool, drag: Pair<PagePoint, PagePoint>?, hover: PagePoint?): Box? {
    if (tool != PdfTool.SIGN) return null
    val aspect = editor.signature?.aspect ?: return null
    val (start, end) = drag ?: hover?.let { it to it } ?: return null
    return PdfMarks.placeSignature(start, end, aspect, Size2(page.width.toFloat(), page.height.toFloat()))
}

/** The signature drawn faintly where a click would place it. */
@Composable
private fun SignaturePreview(editor: PdfEditor, page: PixelSize, box: Box?) {
    val picture = editor.signature ?: return
    box ?: return
    val image = remember(picture) { picture.preview.asImageBitmap() }
    Canvas(Modifier.fillMaxSize()) {
        val scale = size.width / page.width.coerceAtLeast(1)
        drawImage(
            image,
            dstOffset = IntOffset((box.left * scale).roundToInt(), (box.top * scale).roundToInt()),
            dstSize = IntSize(((box.right - box.left) * scale).roundToInt(), ((box.bottom - box.top) * scale).roundToInt()),
            alpha = 0.6f,
        )
    }
}
