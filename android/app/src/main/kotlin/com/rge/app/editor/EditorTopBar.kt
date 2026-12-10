package com.rge.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Compact mobile-first top editor bar with Undo/Redo, Play/Stop, Grid Snap, Colliders,
 * live FPS/backend pill, starter game picker, and project file actions.
 */
@Composable
fun EditorTopBar(
    editor: EditorStateHolder,
    onOpenProject: () -> Unit,
    onExportProject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snap = editor.snapshot
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xE60B1120))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            OutlinedButton(onClick = { menuExpanded = true }) {
                val dirtyMark = if (snap.dirty) " •" else ""
                Text("${snap.projectName}$dirtyMark ▾")
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Open .rge Project...") },
                    onClick = {
                        menuExpanded = false
                        onOpenProject()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Export .rge Archive...") },
                    onClick = {
                        menuExpanded = false
                        onExportProject()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Autosave Now") },
                    onClick = {
                        menuExpanded = false
                        editor.saveAutosaveNow()
                    },
                )
                HorizontalDivider()
                StarterTemplate.entries.forEach { template ->
                    DropdownMenuItem(
                        text = { Text("Starter: ${template.displayName}") },
                        onClick = {
                            menuExpanded = false
                            editor.loadStarterProject(template)
                        },
                    )
                }
            }
        }

        Button(
            onClick = { editor.togglePlayMode() },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (snap.playMode) Color(0xFFDC2626) else Color(0xFF16A34A),
            ),
        ) {
            Text(if (snap.playMode) "■ Stop" else "▶ Play")
        }

        if (!snap.playMode) {
            OutlinedButton(
                onClick = { editor.undo() },
                enabled = snap.canUndo,
            ) {
                Text("↶")
            }
            OutlinedButton(
                onClick = { editor.redo() },
                enabled = snap.canRedo,
            ) {
                Text("↷")
            }
            OutlinedButton(onClick = { editor.cycleGridSnap() }) {
                val label = if (snap.gridSnapPx > 0f) "Grid ${snap.gridSnapPx.toInt()}" else "Grid Off"
                Text(label)
            }
        } else {
            OutlinedButton(onClick = { editor.showVirtualPad = !editor.showVirtualPad }) {
                Text(if (editor.showVirtualPad) "Pad ON" else "Pad OFF")
            }
        }

        OutlinedButton(onClick = { editor.toggleColliders() }) {
            Text(if (editor.showColliders) "Col ON" else "Col OFF")
        }

        Text(
            text = "${editor.backend} • ${editor.fps} FPS • ${editor.spriteCount}s/${editor.bodyCount}b",
            color = Color(0xFF94A3B8),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .background(Color(0x991E293B), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}
