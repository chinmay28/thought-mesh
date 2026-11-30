package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.thoughtmesh.core.mesh.EditorOps
import io.github.chinmay28.thoughtmesh.core.mesh.NoteInfo

/**
 * The note editor (components/Editor.tsx): a plain text field, the
 * formatting toolbar, and `[[` autocomplete as a chip bar the moment `[[` is
 * typed. Every operation is [EditorOps], tested in :core; this only draws.
 */
@Composable
fun EditorView(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, notes: List<NoteInfo>, currentPath: String) {
    val t = LocalTokens.current
    val prefix = remember(value.text, value.selection) {
        if (value.selection.collapsed) EditorOps.linkContext(value.text, value.selection.start) else null
    }
    val suggestions = remember(prefix, notes) { prefix?.let { EditorOps.suggestions(it, notes, currentPath) }.orEmpty() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (tool in EditorOps.Tool.entries) {
                Box(
                    Modifier.size(width = 42.dp, height = 38.dp).clip(RoundedCornerShape(10.dp))
                        .background(t.surface).border(1.dp, t.border, RoundedCornerShape(10.dp))
                        .clickable {
                            val e = EditorOps.apply(tool, value.text, value.selection.min, value.selection.max)
                            onChange(TextFieldValue(e.text, TextRange(e.selectionStart, e.selectionEnd)))
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tool.label, color = t.text, fontSize = 14.sp,
                        fontWeight = if (tool == EditorOps.Tool.BOLD) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (tool == EditorOps.Tool.ITALIC) FontStyle.Italic else FontStyle.Normal,
                        fontFamily = if (tool == EditorOps.Tool.CODE || tool == EditorOps.Tool.LINK) Mono else null,
                    )
                }
            }
        }

        if (suggestions.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.forEachIndexed { i, n ->
                    Chip(n.name, active = i == 0, sub = n.dir.ifEmpty { null }) {
                        val e = EditorOps.insertSuggestion(value.text, value.selection.start, n.name)
                        onChange(TextFieldValue(e.text, TextRange(e.selectionStart)))
                    }
                }
            }
        }

        Box(
            Modifier.fillMaxWidth().heightIn(min = 280.dp).clip(Radius).background(t.surface).border(1.dp, t.border, Radius)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (value.text.isEmpty()) Text("Write in markdown. Link other notes with [[Note name]].", color = t.muted, fontFamily = Mono, fontSize = 14.sp)
            BasicTextField(
                value, onChange,
                textStyle = TextStyle(fontFamily = Mono, fontSize = 14.sp, lineHeight = 22.sp, color = t.text),
                cursorBrush = SolidColor(t.primary), modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
