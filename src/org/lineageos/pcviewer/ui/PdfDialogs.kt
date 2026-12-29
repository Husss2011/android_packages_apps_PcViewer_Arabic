package org.lineageos.pcviewer.ui

import android.graphics.pdf.models.FormWidgetInfo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lineageos.pcui.scroll.desktopScroll
import org.lineageos.pcviewer.PdfDialog
import org.lineageos.pcviewer.PdfEditor
import org.lineageos.pcviewer.PdfMarkup
import org.lineageos.pcviewer.R
import org.lineageos.pcviewer.SignatureField
import org.lineageos.pcviewer.core.PagePoint

private const val SIGNATURE_STROKE_DP = 3f

/** Shows the dialog PDF editing asks for. */
@Composable
fun PdfDialogs(editor: PdfEditor) {
    when (val dialog = editor.dialog) {
        is PdfDialog.TextField -> TextFieldDialog(dialog.field, { editor.fillText(dialog.page, dialog.field, it) }, editor::dismissDialog)
        is PdfDialog.Choice -> ChoiceDialog(dialog.field, { editor.choose(dialog.page, dialog.field, it) }, { editor.fillText(dialog.page, dialog.field, it) }, editor::dismissDialog)
        is PdfDialog.Note -> NoteDialog({ editor.addNote(dialog.page, dialog.at, it) }, editor::dismissDialog)
        is PdfDialog.Signature -> SignatureDialog(editor, dialog.field)
        null -> Unit
    }
}

/** The field's own name when the form gives one. */
@Composable
private fun titleOf(field: FormWidgetInfo, fallback: Int): String =
    field.accessibilityLabel?.takeIf { it.isNotBlank() } ?: stringResource(fallback)

@Composable
private fun TextFieldDialog(field: FormWidgetInfo, onFill: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(field.textValue.orEmpty()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val limit = field.maxLength.takeIf { it > 0 }
    val counter: @Composable () -> Unit = { Text(stringResource(R.string.match_count, text.length, limit ?: 0)) }
    ViewerAlert(
        Icons.Outlined.TextFields,
        Accent.PRIMARY,
        titleOf(field, R.string.pdf_field_text),
        onDismiss,
        confirm = { Button(onClick = { onFill(text) }) { Text(stringResource(R.string.ok)) } },
        dismiss = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { next -> text = limit?.let { next.take(it) } ?: next },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = !field.isMultiLineText,
            minLines = 4.takeIf { field.isMultiLineText } ?: 1,
            shape = ROW_SHAPE,
            supportingText = counter.takeIf { limit != null },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done.takeIf { !field.isMultiLineText } ?: ImeAction.Default),
            keyboardActions = KeyboardActions(onDone = { onFill(text) }),
        )
    }
}

/**
 * A list or combo box: one option (radio buttons) or several (check boxes, for multiple choice lists). An
 * editable combo box also takes a typed answer.
 */
@Composable
private fun ChoiceDialog(field: FormWidgetInfo, onChoose: (List<Int>) -> Unit, onType: (String) -> Unit, onDismiss: () -> Unit) {
    val items = field.listItems
    val chosen = remember { mutableStateListOf<Int>().apply { addAll(items.indices.filter { items[it].isSelected }) } }
    var typed by remember { mutableStateOf("") }
    val isMulti = field.isMultiSelect
    // A multiple choice list toggles each option; the others keep one option.
    val pickers: Map<Boolean, (Int) -> Unit> = mapOf(
        true to { i -> chosen.remove(i).takeIf { it } ?: chosen.add(i) },
        false to { i ->
            chosen.clear()
            chosen.add(i)
        },
    )
    val toggle = pickers.getValue(isMulti)
    val confirm = { typed.takeIf { it.isNotBlank() }?.let(onType) ?: onChoose(chosen.sorted()) }
    ViewerAlert(
        Icons.Outlined.Checklist,
        Accent.PRIMARY,
        titleOf(field, R.string.pdf_field_choice),
        onDismiss,
        confirm = { Button(onClick = { confirm() }) { Text(stringResource(R.string.ok)) } },
        dismiss = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val choiceList = rememberLazyListState()
            LazyColumn(Modifier.heightIn(max = 320.dp).desktopScroll(choiceList), state = choiceList) {
                itemsIndexed(items) { i, item ->
                    Row(Modifier.fillMaxWidth().clip(ROW_SHAPE).clickable { toggle(i) }, verticalAlignment = Alignment.CenterVertically) {
                        if (isMulti) Checkbox(checked = i in chosen, onCheckedChange = { toggle(i) })
                        if (!isMulti) RadioButton(selected = i in chosen, onClick = { toggle(i) })
                        Text(item.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            if (field.isEditableText) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.pdf_field_other)) },
                    singleLine = true,
                    shape = ROW_SHAPE,
                )
            }
        }
    }
}

@Composable
private fun NoteDialog(onAdd: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    ViewerAlert(
        Icons.AutoMirrored.Outlined.StickyNote2,
        Accent.TERTIARY,
        stringResource(R.string.pdf_note_title),
        onDismiss,
        confirm = { Button(onClick = { onAdd(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismiss = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text(stringResource(R.string.pdf_note_hint)) },
            minLines = 3,
            shape = ROW_SHAPE,
        )
    }
}

/** How a signature is made: drawn with the pointer, or typed and set in a handwriting style font. */
private enum class SignatureMode { DRAW, TYPE }

/** Draw or type a signature, in one of the pen colours; [field] is the signature field it goes into, if any. */
@Composable
private fun SignatureDialog(editor: PdfEditor, field: SignatureField?) {
    var mode by remember { mutableStateOf(SignatureMode.DRAW) }
    val strokes = remember { mutableStateListOf<List<PagePoint>>() }
    var name by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(PdfEditor.INK_COLORS[1]) }
    val pictures = mapOf(
        SignatureMode.DRAW to { PdfMarkup.drawnSignature(strokes.toList(), color) },
        SignatureMode.TYPE to { PdfMarkup.typedSignature(name, color) },
    )
    val isReady = strokes.isNotEmpty().takeIf { mode == SignatureMode.DRAW } ?: name.isNotBlank()
    ViewerAlert(
        Icons.Outlined.Draw,
        Accent.PRIMARY,
        stringResource(R.string.pdf_signature_title),
        editor::dismissDialog,
        confirm = {
            Button(onClick = { pictures.getValue(mode)()?.let { editor.useSignature(it, field) } }, enabled = isReady) {
                Text(stringResource(R.string.pdf_signature_use))
            }
        },
        dismiss = { TextButton(onClick = editor::dismissDialog) { Text(stringResource(R.string.cancel)) } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = mode == SignatureMode.DRAW, onClick = { mode = SignatureMode.DRAW }, label = { Text(stringResource(R.string.pdf_signature_draw)) })
                FilterChip(selected = mode == SignatureMode.TYPE, onClick = { mode = SignatureMode.TYPE }, label = { Text(stringResource(R.string.pdf_signature_type)) })
                Box(Modifier.weight(1f))
                PdfEditor.INK_COLORS.take(2).forEachIndexed { i, ink ->
                    ColorSwatch(Color(ink), SIGNATURE_COLOR_NAMES[i], color == ink) { color = ink }
                }
            }
            if (mode == SignatureMode.DRAW) SignaturePad(strokes, Color(color))
            if (mode == SignatureMode.TYPE) TypedSignature(name, Color(color)) { name = it }
        }
    }
}

private val SIGNATURE_COLOR_NAMES = listOf(R.string.pdf_color_black, R.string.pdf_color_blue)

/** A white pad to sign on; each drag is one stroke. */
@Composable
private fun SignaturePad(strokes: MutableList<List<PagePoint>>, color: Color) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(170.dp).clip(ROW_SHAPE).background(Color.White).border(BorderStroke(1.dp, outline), ROW_SHAPE)
                .pointerInput(Unit) { drawStrokes(strokes) },
        ) {
            val width = SIGNATURE_STROKE_DP.dp.toPx()
            strokes.filter { it.size > 1 }.forEach { stroke ->
                val path = Path().apply {
                    moveTo(stroke.first().x, stroke.first().y)
                    stroke.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(path, color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.pdf_signature_draw_hint),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { strokes.clear() }, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.pdf_signature_clear)) }
        }
    }
}

/** Each drag on the pad adds a stroke, in pad pixels; the picture is cropped to the ink later. */
private suspend fun PointerInputScope.drawStrokes(strokes: MutableList<List<PagePoint>>) {
    detectDragGestures(
        onDragStart = { at -> strokes.add(listOf(PagePoint(at.x, at.y))) },
        onDrag = { change, _ ->
            change.consume()
            val last = strokes.removeAt(strokes.lastIndex)
            strokes.add(last + PagePoint(change.position.x, change.position.y))
        },
    )
}

@Composable
private fun TypedSignature(name: String, color: Color, onName: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            label = { Text(stringResource(R.string.pdf_signature_name)) },
            singleLine = true,
            shape = ROW_SHAPE,
        )
        Box(
            Modifier.fillMaxWidth().height(110.dp).clip(ROW_SHAPE).background(Color.White).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(name, color = color, fontFamily = FontFamily.Cursive, fontSize = 44.sp, maxLines = 1, textAlign = TextAlign.Center)
        }
    }
}
