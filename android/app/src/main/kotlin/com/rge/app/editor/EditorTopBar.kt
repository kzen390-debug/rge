package com.rge.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Production single-row dark IDE top toolbar with project menu, Play/Stop,
 * segmented Undo/Redo, Grid Snap, Collider debug toggle, and live FPS/backend badge.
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
            .background(RgeIdeColors.BgSurface)
            .border(width = 1.dp, color = RgeIdeColors.BorderSubtle)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Project Selector Pill
        Box {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(RgeIdeColors.BgCard)
                    .border(1.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(8.dp))
                    .clickable { menuExpanded = true }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "RGE",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RgeIdeColors.AccentCyanBright,
                    modifier = Modifier
                        .background(RgeIdeColors.AccentCyanMuted, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                val dirtyMark = if (snap.dirty) " •" else ""
                Text(
                    text = "${snap.projectName}$dirtyMark",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = RgeIdeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "▾",
                    fontSize = 11.sp,
                    color = RgeIdeColors.TextSecondary,
                )
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = RgeIdeColors.BgCardElevated,
            ) {
                DropdownMenuItem(
                    text = { Text("Open .rge Project...", color = RgeIdeColors.TextPrimary, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        onOpenProject()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Export .rge Archive...", color = RgeIdeColors.TextPrimary, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        onExportProject()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Autosave Now", color = RgeIdeColors.AccentCyanBright, fontSize = 13.sp) },
                    onClick = {
                        menuExpanded = false
                        editor.saveAutosaveNow()
                    },
                )
                HorizontalDivider(color = RgeIdeColors.BorderSubtle)
                StarterTemplate.entries.forEach { template ->
                    DropdownMenuItem(
                        text = { Text("Starter: ${template.displayName}", color = RgeIdeColors.TextSecondary, fontSize = 12.sp) },
                        onClick = {
                            menuExpanded = false
                            editor.loadStarterProject(template)
                        },
                    )
                }
            }
        }

        // Play / Stop Button
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(30.dp)
                .clip(if (snap.playMode) RoundedCornerShape(8.dp) else CircleShape)
                .background(if (snap.playMode) RgeIdeColors.Danger else RgeIdeColors.Emerald)
                .clickable { editor.togglePlayMode() }
                .padding(horizontal = if (snap.playMode) 10.dp else 9.dp),
        ) {
            Text(
                text = if (snap.playMode) "■ Stop" else "▶",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }

        if (!snap.playMode) {
            // Segmented Undo / Redo
            Row(
                modifier = Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(RgeIdeColors.BgCard)
                    .border(1.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(8.dp)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clickable(enabled = snap.canUndo) { editor.undo() }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "↶",
                        fontSize = 14.sp,
                        color = if (snap.canUndo) RgeIdeColors.TextPrimary else RgeIdeColors.TextMuted,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(16.dp)
                        .background(RgeIdeColors.BorderSubtle),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clickable(enabled = snap.canRedo) { editor.redo() }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "↷",
                        fontSize = 14.sp,
                        color = if (snap.canRedo) RgeIdeColors.TextPrimary else RgeIdeColors.TextMuted,
                    )
                }
            }

            // Grid Snap Chip
            val gridOn = snap.gridSnapPx > 0f
            IdeToolbarChip(
                text = if (gridOn) "# ${snap.gridSnapPx.toInt()}px" else "# Off",
                active = gridOn,
                onClick = { editor.cycleGridSnap() },
            )
        } else {
            IdeToolbarChip(
                text = if (editor.showVirtualPad) "Pad ON" else "Pad OFF",
                active = editor.showVirtualPad,
                onClick = { editor.showVirtualPad = !editor.showVirtualPad },
            )
        }

        // Colliders Debug Chip
        IdeToolbarChip(
            text = if (editor.showColliders) "Col ON" else "Col",
            active = editor.showColliders,
            onClick = { editor.toggleColliders() },
        )

        // Live Telemetry Pill
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(RgeIdeColors.EmeraldMuted.copy(alpha = 0.55f))
                .border(1.dp, RgeIdeColors.Emerald.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                text = "${editor.backend} ${editor.fps}fps",
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = RgeIdeColors.EmeraldBright,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun IdeToolbarChip(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) RgeIdeColors.BgSelected else RgeIdeColors.BgCard)
            .border(
                1.dp,
                if (active) RgeIdeColors.BorderAccent else RgeIdeColors.BorderMuted,
                RoundedCornerShape(8.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) RgeIdeColors.AccentCyanBright else RgeIdeColors.TextSecondary,
            maxLines = 1,
        )
    }
}
