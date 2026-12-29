package org.lineageos.pcviewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import kotlin.math.roundToInt
import org.lineageos.pcviewer.R
import org.lineageos.pcviewer.TextMode
import org.lineageos.pcviewer.TextSelection
import org.lineageos.pcviewer.core.ImageMapping
import org.lineageos.pcviewer.core.ImageTransform
import org.lineageos.pcviewer.core.Point2

private const val WHEEL_ZOOM_STEP = 1.1f
private const val WORD_ALPHA = 0.16f
private const val SELECTED_ALPHA = 0.42f

/**
 * The words found in the picture, drawn over it with the picture's [transform]: drag across them to select (in
 * reading order), click a word to select it, right-click for Copy. The mouse wheel still zooms, as on the picture.
 */
@Composable
fun TextSelectionLayer(selection: TextSelection, transform: ImageTransform?, onTransform: ((ImageTransform) -> ImageTransform) -> Unit) {
    val ready = selection.mode as? TextMode.Ready ?: return
    transform ?: return
    val current by rememberUpdatedState(transform)
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    val wordColor = ON_CANVAS.copy(alpha = WORD_ALPHA)
    val selectedColor = MaterialTheme.colorScheme.primary.copy(alpha = SELECTED_ALPHA)
    Box(
        Modifier.fillMaxSize()
            .pointerHoverIcon(PointerIcon.Text)
            .pointerInput(selection) { trackSelection(selection, { current }, onMenu = { menuAt = it }) }
            .pointerInput(Unit) { zoomWithWheel(onTransform) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = CornerRadius(3.dp.toPx())
            ready.page.words.forEachIndexed { index, word ->
                val box = ImageMapping.boxToViewport(transform, word.box)
                val isSelected = ready.range?.contains(index) == true
                drawRoundRect(
                    color = selectedColor.takeIf { isSelected } ?: wordColor,
                    topLeft = Offset(box.left + size.width / 2, box.top + size.height / 2),
                    size = Size(box.right - box.left, box.bottom - box.top),
                    cornerRadius = radius,
                )
            }
        }
        menuAt?.let { at -> SelectionMenu(selection, at) { menuAt = null } }
    }
}

/** The top bar while "Select text" is on: reading, or Copy and Copy all; and a button to leave. */
@Composable
fun TextSelectionActions(selection: TextSelection) {
    when (val mode = selection.mode) {
        TextMode.Reading -> {
            CircularProgressIndicator(Modifier.padding(start = 14.dp).size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            Text(stringResource(R.string.ocr_reading), Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.labelLarge)
        }
        is TextMode.Ready -> {
            TextButton(onClick = selection::copySelection, enabled = mode.range != null) { Text(stringResource(R.string.ocr_copy)) }
            TextButton(onClick = selection::copyAll) { Text(stringResource(R.string.ocr_copy_all)) }
        }
        else -> Unit
    }
    IconButton(onClick = selection::close) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.ocr_close)) }
}

/** The question before the language files are downloaded, and the download's progress. */
@Composable
fun TextSelectionDialogs(selection: TextSelection) {
    when (val mode = selection.mode) {
        is TextMode.AskDownload -> ViewerAlert(
            Icons.Outlined.TextFields,
            Accent.PRIMARY,
            stringResource(R.string.ocr_select_text),
            selection::close,
            confirm = { Button(onClick = selection::confirmDownload) { Text(stringResource(R.string.ocr_download)) } },
            dismiss = { TextButton(onClick = selection::close) { Text(stringResource(R.string.cancel)) } },
        ) { Text(stringResource(R.string.ocr_download_message, mode.megabytes)) }
        is TextMode.Downloading -> ViewerAlert(
            Icons.Outlined.Download,
            Accent.PRIMARY,
            stringResource(R.string.ocr_downloading),
            selection::close,
            confirm = { TextButton(onClick = selection::close) { Text(stringResource(R.string.cancel)) } },
        ) { LinearProgressIndicator(progress = { mode.percent / 100f }, modifier = Modifier.fillMaxWidth()) }
        else -> Unit
    }
}

private data class SelectionMenuEntry(val label: Int, val icon: ImageVector, val enabled: Boolean, val onClick: () -> Unit)

@Composable
private fun SelectionMenu(selection: TextSelection, at: Offset, onDismiss: () -> Unit) {
    val entries = listOf(
        SelectionMenuEntry(R.string.ocr_copy, Icons.Outlined.ContentCopy, selection.hasSelection, selection::copySelection),
        SelectionMenuEntry(R.string.ocr_copy_all, Icons.Outlined.ContentCopy, true, selection::copyAll),
        SelectionMenuEntry(R.string.ocr_select_all, Icons.Outlined.SelectAll, true, selection::selectAll),
    )
    Box(Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }) {
        DropdownMenu(expanded = true, onDismissRequest = onDismiss, shape = ROW_SHAPE) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(stringResource(entry.label)) },
                    leadingIcon = { Icon(entry.icon, contentDescription = null) },
                    enabled = entry.enabled,
                    onClick = {
                        onDismiss()
                        entry.onClick()
                    },
                )
            }
        }
    }
}

/** A point of the layer in the picture's pixels. */
private fun imagePointOf(position: Offset, size: IntSize, transform: ImageTransform): Point2 =
    ImageMapping.toImage(transform, Point2(position.x - size.width / 2f, position.y - size.height / 2f))

/**
 * One gesture at a time: a right press opens the menu; a left press that moves selects from where it started to
 * where it is; one that does not move is a click on a word.
 */
private suspend fun PointerInputScope.trackSelection(selection: TextSelection, transform: () -> ImageTransform, onMenu: (Offset) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        if (currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture onMenu(down.position)
        val start = imagePointOf(down.position, size, transform())
        val origin = Point2(down.position.x, down.position.y)
        var isDragging = false
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            change.consume()
            val here = Point2(change.position.x, change.position.y)
            if (!isDragging && ImageMapping.isClick(origin, here, viewConfiguration.touchSlop)) continue
            if (!isDragging) selection.anchorAt(start.x, start.y)
            isDragging = true
            val point = imagePointOf(change.position, size, transform())
            selection.extendTo(point.x, point.y)
        }
        if (!isDragging) selection.clickAt(start.x, start.y)
    }
}

/** The picture pane's wheel zoom, around the pointer: this layer sits on top of the pane and gets the wheel first. */
private suspend fun PointerInputScope.zoomWithWheel(onTransform: ((ImageTransform) -> ImageTransform) -> Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type != PointerEventType.Scroll) continue
            val change = event.changes.first()
            val factor = WHEEL_ZOOM_STEP.pow(-change.scrollDelta.y)
            val focus = Point2(change.position.x - size.width / 2f, change.position.y - size.height / 2f)
            onTransform { it.zoomBy(factor, focus) }
            change.consume()
        }
    }
}
