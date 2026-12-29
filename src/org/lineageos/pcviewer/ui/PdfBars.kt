package org.lineageos.pcviewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.HighlightAlt
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.lineageos.pcviewer.PdfEditor
import org.lineageos.pcviewer.R
import org.lineageos.pcviewer.core.PdfTool

/** Each markup tool's icon and name, in the order of the bar. */
private val TOOLS = listOf(
    Triple(PdfTool.SELECT, Icons.Outlined.HighlightAlt, R.string.pdf_tool_select),
    Triple(PdfTool.HIGHLIGHT, Icons.Outlined.BorderColor, R.string.pdf_tool_highlight),
    Triple(PdfTool.UNDERLINE, Icons.Outlined.FormatUnderlined, R.string.pdf_tool_underline),
    Triple(PdfTool.INK, Icons.Outlined.Gesture, R.string.pdf_tool_ink),
    Triple(PdfTool.NOTE, Icons.AutoMirrored.Outlined.StickyNote2, R.string.pdf_tool_note),
    Triple(PdfTool.SIGN, Icons.Outlined.Draw, R.string.pdf_tool_sign),
    Triple(PdfTool.ERASE, Icons.Outlined.LayersClear, R.string.pdf_tool_erase),
)

private val COLOR_NAMES = listOf(R.string.pdf_color_black, R.string.pdf_color_blue, R.string.pdf_color_red, R.string.pdf_color_green)

/** Tools that draw with the pen colour. */
private val COLORED_TOOLS = setOf(PdfTool.UNDERLINE, PdfTool.INK)

/** The bars over the bottom of a PDF: what to do with selected text, and the markup tools when open. */
@Composable
fun PdfBars(editor: PdfEditor, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        editor.selection?.let { SelectionBar(editor) }
        if (editor.isMarkupOpen) MarkupBar(editor)
    }
}

/** Copy, highlight or underline the selected text. */
@Composable
private fun SelectionBar(editor: PdfEditor) {
    ChromePill {
        TextButton(onClick = editor::copySelection) { BarLabel(Icons.Outlined.ContentCopy, R.string.pdf_copy) }
        TextButton(onClick = editor::highlightSelection) { BarLabel(Icons.Outlined.BorderColor, R.string.pdf_tool_highlight) }
        TextButton(onClick = editor::underlineSelection) { BarLabel(Icons.Outlined.FormatUnderlined, R.string.pdf_tool_underline) }
        IconButton(onClick = { editor.escape() }) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.pdf_clear_selection)) }
    }
}

@Composable
private fun BarLabel(icon: ImageVector, label: Int) {
    Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
    Text(stringResource(label))
}

/** The tools, the pen colours (for the tools that use them), a new signature (while signing) and undo. */
@Composable
private fun MarkupBar(editor: PdfEditor) {
    ChromePill {
        TOOLS.forEach { (tool, icon, label) ->
            FilledTonalIconToggleButton(checked = editor.tool == tool, onCheckedChange = { editor.chooseTool(tool) }) {
                Icon(icon, contentDescription = stringResource(label))
            }
        }
        if (editor.tool in COLORED_TOOLS) {
            PillDivider()
            PdfEditor.INK_COLORS.forEachIndexed { i, color -> ColorSwatch(Color(color), COLOR_NAMES[i], editor.color == color) { editor.chooseColor(color) } }
        }
        if (editor.tool == PdfTool.SIGN) {
            PillDivider()
            TextButton(onClick = editor::newSignature) { Text(stringResource(R.string.pdf_new_signature)) }
        }
        PillDivider()
        IconButton(onClick = editor::undo, enabled = editor.canUndo) {
            Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.pdf_undo))
        }
    }
}

@Composable
fun ColorSwatch(color: Color, name: Int, isSelected: Boolean, onClick: () -> Unit) {
    val ring = MaterialTheme.colorScheme.primary.takeIf { isSelected } ?: Color.Transparent
    val label = stringResource(name)
    Box(
        Modifier.padding(horizontal = 4.dp).size(28.dp).border(BorderStroke(2.dp, ring), CircleShape).padding(4.dp)
            .clip(CircleShape).background(color).clickable(onClick = onClick).semantics { contentDescription = label },
    )
}
