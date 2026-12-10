package com.rge.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Floating left-side thumb-friendly vertical tool rail for Edit Mode.
 */
@Composable
fun EditorToolRail(
    editor: EditorStateHolder,
    modifier: Modifier = Modifier,
) {
    val snap = editor.snapshot
    val hasSelection = snap.selectedEntityId != null

    Column(
        modifier = modifier
            .background(Color(0xCC0F172A), RoundedCornerShape(12.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ToolButton(
            label = "Move",
            selected = editor.activeTool == EditorTool.SELECT_MOVE,
            onClick = { editor.activeTool = EditorTool.SELECT_MOVE },
        )
        ToolButton(
            label = "Pan",
            selected = editor.activeTool == EditorTool.PAN_ZOOM,
            onClick = { editor.activeTool = EditorTool.PAN_ZOOM },
        )
        OutlinedButton(onClick = { editor.createEntity() }) {
            Text("+ Ent")
        }
        OutlinedButton(
            onClick = { editor.duplicateSelected() },
            enabled = hasSelection,
        ) {
            Text("Dup")
        }
        OutlinedButton(
            onClick = { editor.deleteSelected() },
            enabled = hasSelection,
        ) {
            Text("Del")
        }
        OutlinedButton(onClick = { editor.controller.resetCamera() }) {
            Text("Cam")
        }
    }
}

@Composable
private fun ToolButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
        ) {
            Text(label)
        }
    } else {
        OutlinedButton(onClick = onClick) {
            Text(label)
        }
    }
}
