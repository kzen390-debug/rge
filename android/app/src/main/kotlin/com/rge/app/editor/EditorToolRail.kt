package com.rge.app.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Slim 44dp floating icon-only vertical tool rail for Edit Mode with a collapse toggle.
 */
@Composable
fun EditorToolRail(
    editor: EditorStateHolder,
    modifier: Modifier = Modifier,
) {
    val snap = editor.snapshot
    val hasSelection = snap.selectedEntityId != null

    if (editor.toolRailCollapsed) {
        // Compact floating expand chip
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(RgeIdeColors.BgSurfaceGlass)
                .border(1.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(10.dp))
                .clickable { editor.toolRailCollapsed = false },
        ) {
            Text(
                text = "›",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = RgeIdeColors.AccentCyanBright,
            )
        }
        return
    }

    AnimatedVisibility(
        visible = !editor.toolRailCollapsed,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .width(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(RgeIdeColors.BgSurfaceGlass)
                .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(12.dp))
                .padding(vertical = 5.dp, horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RailIconButton(
                selected = editor.activeTool == EditorTool.SELECT_MOVE,
                enabled = true,
                onClick = { editor.activeTool = EditorTool.SELECT_MOVE },
            ) { color -> IdeMoveIcon(color = color) }

            RailIconButton(
                selected = editor.activeTool == EditorTool.PAN_ZOOM,
                enabled = true,
                onClick = { editor.activeTool = EditorTool.PAN_ZOOM },
            ) { color -> IdePanIcon(color = color) }

            Box(
                modifier = Modifier
                    .width(24.dp)
                    .padding(vertical = 1.dp)
                    .border(0.5.dp, RgeIdeColors.BorderSubtle),
            )

            RailIconButton(
                selected = false,
                enabled = true,
                onClick = { editor.createEntity() },
            ) { color -> IdePlusIcon(color = color) }

            RailIconButton(
                selected = false,
                enabled = hasSelection,
                onClick = { editor.duplicateSelected() },
            ) { color -> IdeDuplicateIcon(color = color) }

            RailIconButton(
                selected = false,
                enabled = hasSelection,
                destructive = true,
                onClick = { editor.deleteSelected() },
            ) { color -> IdeTrashIcon(color = color) }

            RailIconButton(
                selected = false,
                enabled = true,
                onClick = { editor.controller.resetCamera() },
            ) { color -> IdeCameraResetIcon(color = color) }

            // Collapse rail toggle
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp, 22.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { editor.toolRailCollapsed = true },
            ) {
                Text(
                    text = "‹",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = RgeIdeColors.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun RailIconButton(
    selected: Boolean,
    enabled: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val bgColor = when {
        selected -> RgeIdeColors.BgSelected
        else -> Color.Transparent
    }
    val borderColor = when {
        selected -> RgeIdeColors.BorderAccent
        else -> Color.Transparent
    }
    val iconColor = when {
        !enabled -> RgeIdeColors.TextMuted.copy(alpha = 0.45f)
        selected -> RgeIdeColors.AccentCyanBright
        destructive -> RgeIdeColors.DangerBright
        else -> RgeIdeColors.TextPrimary
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .then(
                if (selected) {
                    Modifier.border(1.dp, borderColor, RoundedCornerShape(8.dp))
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        icon(iconColor)
    }
}
