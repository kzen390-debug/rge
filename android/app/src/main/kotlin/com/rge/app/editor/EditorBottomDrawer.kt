package com.rge.app.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Production dark-IDE bottom drawer hosting Scene Hierarchy (with collapsible multi-layer groups),
 * Inspector (with Layer Stack, Transform, Sprite Tint & Animation, Physics),
 * Assets Browser (with + Layer & Spawn), Rhai Script Editor, and Console.
 */
@Composable
fun EditorBottomDrawer(
    editor: EditorStateHolder,
    onImportAsset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(RgeIdeColors.BgSurface, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)),
    ) {
        // Drag handle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { editor.drawerExpanded = !editor.drawerExpanded }
                .padding(top = 6.dp, bottom = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 3.dp)
                    .background(RgeIdeColors.BorderMuted, RoundedCornerShape(2.dp)),
            )
        }

        // Full-width 5-tab bar + collapse toggle (no horizontal clipping)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditorTab.entries.forEach { tab ->
                val selected = editor.activeTab == tab
                val badge = when (tab) {
                    EditorTab.SCENE -> " (${editor.snapshot.entities.size})"
                    EditorTab.CONSOLE -> {
                        val errs = editor.consoleSnapshot.errors.size
                        if (errs > 0) " !$errs" else ""
                    }
                    else -> ""
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            editor.activeTab = tab
                            editor.drawerExpanded = true
                        }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "${tab.label}$badge",
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) RgeIdeColors.AccentCyanBright else RgeIdeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(2.dp)
                            .background(
                                if (selected) RgeIdeColors.AccentCyan else Color.Transparent,
                                RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { editor.drawerExpanded = !editor.drawerExpanded },
            ) {
                Text(
                    text = if (editor.drawerExpanded) "▾" else "▴",
                    fontSize = 14.sp,
                    color = RgeIdeColors.TextSecondary,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(RgeIdeColors.BorderSubtle),
        )

        if (editor.drawerExpanded) {
            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                when (editor.activeTab) {
                    EditorTab.SCENE -> SceneHierarchyPanel(editor)
                    EditorTab.INSPECTOR -> InspectorPanel(editor)
                    EditorTab.ASSETS -> AssetsPanel(editor, onImportAsset)
                    EditorTab.SCRIPTS -> ScriptsPanel(editor)
                    EditorTab.CONSOLE -> ConsolePanel(editor)
                }
            }
        }
    }
}

private data class SceneTreeRow(
    val entity: EntityRow,
    val isChild: Boolean,
    val childCount: Int,
)

@Composable
private fun SceneHierarchyPanel(editor: EditorStateHolder) {
    val snap = editor.snapshot
    val byParent = remember(snap.entities) {
        snap.entities.groupBy { it.parentId }
    }
    val entityIds = remember(snap.entities) {
        snap.entities.map { it.id }.toSet()
    }
    val treeRows = remember(snap.entities, editor.collapsedGroupIds) {
        buildList {
            // Root entities (parentId == null or parent not present)
            val roots = snap.entities.filter { it.parentId == null || it.parentId !in entityIds }
            for (root in roots) {
                val children = byParent[root.id].orEmpty().sortedByDescending { it.zIndex }
                add(SceneTreeRow(entity = root, isChild = false, childCount = children.size))
                if (children.isNotEmpty() && root.id !in editor.collapsedGroupIds) {
                    for (child in children) {
                        add(SceneTreeRow(entity = child, isChild = true, childCount = 0))
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.heightIn(max = 230.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = snap.activeSceneName.ifEmpty { snap.activeScenePath.ifEmpty { "Active Scene" } },
                color = RgeIdeColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!snap.playMode) {
                IdeSmallButton(
                    text = "+ Entity",
                    accent = true,
                    onClick = { editor.createEntity() },
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (treeRows.isEmpty()) {
            Text(
                text = "Scene is empty. Tap + Entity or Spawn from Assets.",
                color = RgeIdeColors.TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(treeRows, key = { it.entity.id }) { row ->
                    val ent = row.entity
                    val isSelected = ent.id == snap.selectedEntityId
                    val isCollapsed = ent.id in editor.collapsedGroupIds

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = if (row.isChild) 18.dp else 0.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) RgeIdeColors.BgSelected else RgeIdeColors.BgCard)
                            .border(
                                1.dp,
                                if (isSelected) RgeIdeColors.BorderAccent else RgeIdeColors.BorderSubtle,
                                RoundedCornerShape(8.dp),
                            )
                            .clickable {
                                editor.selectEntity(ent.id)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Collapse/expand chevron for multi-layered parents, or layer indicator for children
                        if (!row.isChild && row.childCount > 0) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(RgeIdeColors.BgCardElevated)
                                    .clickable { editor.toggleGroupCollapsed(ent.id) },
                            ) {
                                Text(
                                    text = if (isCollapsed) "▸" else "▾",
                                    fontSize = 12.sp,
                                    color = RgeIdeColors.AccentCyanBright,
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                        } else if (row.isChild) {
                            Text(
                                text = "└",
                                fontSize = 12.sp,
                                color = RgeIdeColors.AccentCyan,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = ent.name,
                                    color = if (ent.active) RgeIdeColors.TextPrimary else RgeIdeColors.TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (row.childCount > 0) {
                                    IdeTagBadge("${row.childCount + 1}L", RgeIdeColors.AccentCyanBright)
                                } else if (row.isChild) {
                                    IdeTagBadge("LAYER", RgeIdeColors.EmeraldBright)
                                }
                                if (ent.hasSprite) IdeTagBadge("SPR", RgeIdeColors.TextSecondary)
                                if (ent.hasPhysics) IdeTagBadge("PHY", RgeIdeColors.TextSecondary)
                                if (ent.scriptCount > 0) IdeTagBadge("SCR", RgeIdeColors.AmberBright)
                            }
                            Text(
                                text = "${ent.id} • (${ent.x.roundToInt()}, ${ent.y.roundToInt()}) • z=${ent.zIndex}",
                                color = RgeIdeColors.TextMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (!snap.playMode) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Inspect shortcut
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable {
                                            editor.selectEntity(ent.id)
                                            editor.activeTab = EditorTab.INSPECTOR
                                        }
                                        .padding(horizontal = 5.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "Edit",
                                        fontSize = 10.sp,
                                        color = RgeIdeColors.AccentCyanBright,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }

                                // Visibility toggle
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable {
                                            editor.patchEntity(ent.id) { put("active", !ent.active) }
                                        },
                                ) {
                                    IdeEyeIcon(
                                        visible = ent.active,
                                        color = if (ent.active) RgeIdeColors.TextSecondary else RgeIdeColors.TextMuted,
                                        size = 14.dp,
                                    )
                                }

                                // Duplicate
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable { editor.duplicateEntity(ent.id) },
                                ) {
                                    IdeDuplicateIcon(color = RgeIdeColors.TextSecondary, size = 14.dp)
                                }

                                // Direct 1-tap Delete
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable {
                                            editor.deleteEntity(ent.id, cascadeChildren = !row.isChild)
                                        },
                                ) {
                                    IdeTrashIcon(color = RgeIdeColors.DangerBright, size = 14.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorPanel(editor: EditorStateHolder) {
    val detail = editor.selectedDetail
    if (detail == null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "No entity selected",
                color = RgeIdeColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Tap an object in the viewport or pick one from the Scene tab.",
                color = RgeIdeColors.TextSecondary,
                fontSize = 11.sp,
            )
        }
        return
    }

    val readOnly = editor.snapshot.playMode
    var nameInput by remember(detail.id, detail.name) { mutableStateOf(detail.name) }
    val rootId = detail.parentId ?: detail.id
    val childLayers = remember(editor.snapshot.entities, rootId) {
        editor.snapshot.entities
            .filter { it.parentId == rootId }
            .sortedByDescending { it.zIndex }
    }
    val spriteAssets = remember(editor.assetsSnapshot.assets) {
        editor.assetsSnapshot.assets.filter { it.kind == "sprite" }
    }
    var showAddLayerPicker by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 270.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Entity Header + Quick Dup/Del Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text(detail.id, fontSize = 10.sp) },
                singleLine = true,
                enabled = !readOnly,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RgeIdeColors.AccentCyan,
                    unfocusedBorderColor = RgeIdeColors.BorderMuted,
                    focusedTextColor = RgeIdeColors.TextPrimary,
                    unfocusedTextColor = RgeIdeColors.TextPrimary,
                    focusedLabelColor = RgeIdeColors.AccentCyanBright,
                    unfocusedLabelColor = RgeIdeColors.TextSecondary,
                ),
                modifier = Modifier.weight(1f),
            )
            IdeSmallButton(
                text = "Set",
                accent = true,
                enabled = !readOnly && nameInput.isNotBlank(),
                onClick = { editor.patchSelectedEntity { put("name", nameInput) } },
            )
            Switch(
                checked = detail.active,
                enabled = !readOnly,
                onCheckedChange = { checked ->
                    editor.patchSelectedEntity { put("active", checked) }
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = RgeIdeColors.AccentCyan,
                ),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(RgeIdeColors.BgCard)
                    .border(1.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(7.dp))
                    .clickable(enabled = !readOnly) { editor.duplicateSelected() },
            ) {
                IdeDuplicateIcon(color = RgeIdeColors.TextPrimary, size = 15.dp)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(RgeIdeColors.DangerMuted.copy(alpha = 0.7f))
                    .border(1.dp, RgeIdeColors.Danger.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                    .clickable(enabled = !readOnly) { editor.deleteSelected() },
            ) {
                IdeTrashIcon(color = RgeIdeColors.DangerBright, size = 15.dp)
            }
        }

        // Stacked Layers Section (Multi-Layer Object Composition)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(RgeIdeColors.BgCard)
                .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IdeLayersIcon(color = RgeIdeColors.AccentCyanBright, size = 14.dp)
                    Text(
                        text = "Layer Stack (${1 + childLayers.size})",
                        color = RgeIdeColors.AccentCyanBright,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (!readOnly && spriteAssets.isNotEmpty()) {
                    IdeSmallButton(
                        text = if (showAddLayerPicker) "Cancel" else "+ Add Layer",
                        accent = true,
                        onClick = { showAddLayerPicker = !showAddLayerPicker },
                    )
                }
            }

            if (showAddLayerPicker && !readOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    spriteAssets.forEach { asset ->
                        val shortName = asset.path.substringAfterLast('/')
                        IdeSmallButton(
                            text = "+ $shortName",
                            accent = false,
                            onClick = {
                                showAddLayerPicker = false
                                editor.addLayerToEntity(
                                    parentId = rootId,
                                    spriteAsset = asset.path,
                                )
                            },
                        )
                    }
                }
            }

            // Child overlay layers
            for (layer in childLayers) {
                LayerStackItemRow(
                    label = layer.name,
                    zIndex = layer.zIndex,
                    active = layer.active,
                    isBase = false,
                    isSelected = layer.id == detail.id,
                    readOnly = readOnly,
                    onSelect = { editor.selectEntity(layer.id) },
                    onToggleActive = { editor.patchEntity(layer.id) { put("active", !layer.active) } },
                    onZDelta = { delta -> editor.patchEntity(layer.id) { put("sprite_z_index", layer.zIndex + delta) } },
                    onDelete = { editor.deleteEntity(layer.id, cascadeChildren = false) },
                )
            }

            // Root base layer
            val rootRow = editor.snapshot.entities.firstOrNull { it.id == rootId }
            if (rootRow != null) {
                LayerStackItemRow(
                    label = "${rootRow.name} (Base)",
                    zIndex = rootRow.zIndex,
                    active = rootRow.active,
                    isBase = true,
                    isSelected = rootRow.id == detail.id,
                    readOnly = readOnly,
                    onSelect = { editor.selectEntity(rootRow.id) },
                    onToggleActive = { editor.patchEntity(rootRow.id) { put("active", !rootRow.active) } },
                    onZDelta = { delta -> editor.patchEntity(rootRow.id) { put("sprite_z_index", rootRow.zIndex + delta) } },
                    onDelete = {},
                )
            }
        }

        // Transform Section
        IdeSectionLabel("Transform")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                StepperRow(
                    label = "X",
                    valueText = "${detail.x.roundToInt()}",
                    enabled = !readOnly,
                    onMinus = { editor.patchPosition(detail.x - 16f, detail.y) },
                    onPlus = { editor.patchPosition(detail.x + 16f, detail.y) },
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                StepperRow(
                    label = "Y",
                    valueText = "${detail.y.roundToInt()}",
                    enabled = !readOnly,
                    onMinus = { editor.patchPosition(detail.x, detail.y - 16f) },
                    onPlus = { editor.patchPosition(detail.x, detail.y + 16f) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                StepperRow(
                    label = "Rot",
                    valueText = "${detail.rotationDeg.roundToInt()}°",
                    enabled = !readOnly,
                    onMinus = { editor.patchSelectedEntity { put("rotation_deg", detail.rotationDeg - 15f) } },
                    onPlus = { editor.patchSelectedEntity { put("rotation_deg", detail.rotationDeg + 15f) } },
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                StepperRow(
                    label = "Scale",
                    valueText = "${"%.2f".format(detail.scaleX)}×",
                    enabled = !readOnly,
                    onMinus = {
                        val next = (detail.scaleX - 0.25f).coerceAtLeast(0.25f)
                        editor.patchScale(next, next)
                    },
                    onPlus = {
                        val next = (detail.scaleX + 0.25f).coerceAtMost(8f)
                        editor.patchScale(next, next)
                    },
                )
            }
        }

        // Sprite, Tint/Effect & Animation Section
        IdeSectionLabel("Sprite & Animation")
        Text(
            text = detail.spriteAsset ?: "No sprite attached",
            color = RgeIdeColors.TextSecondary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (detail.spriteAsset != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IdeSmallButton(
                    text = if (detail.spriteFlipX) "FlipX ✓" else "FlipX",
                    accent = detail.spriteFlipX,
                    enabled = !readOnly,
                    onClick = { editor.patchSelectedEntity { put("sprite_flip_x", !detail.spriteFlipX) } },
                )
                IdeSmallButton(
                    text = if (detail.spriteFlipY) "FlipY ✓" else "FlipY",
                    accent = detail.spriteFlipY,
                    enabled = !readOnly,
                    onClick = { editor.patchSelectedEntity { put("sprite_flip_y", !detail.spriteFlipY) } },
                )
                IdeSmallButton(
                    text = "Z− (${detail.spriteZIndex})",
                    accent = false,
                    enabled = !readOnly,
                    onClick = { editor.patchSelectedEntity { put("sprite_z_index", detail.spriteZIndex - 1) } },
                )
                IdeSmallButton(
                    text = "Z+",
                    accent = false,
                    enabled = !readOnly,
                    onClick = { editor.patchSelectedEntity { put("sprite_z_index", detail.spriteZIndex + 1) } },
                )
                IdeSmallButton(
                    text = "${detail.spriteWidth.roundToInt()}×${detail.spriteHeight.roundToInt()}",
                    accent = false,
                    enabled = !readOnly,
                    onClick = {
                        val next = if (detail.spriteWidth < 64f) 64f else if (detail.spriteWidth < 96f) 96f else 32f
                        editor.patchSelectedEntity {
                            put("sprite_size", JSONArray(listOf(next.toDouble(), next.toDouble())))
                        }
                    },
                )
            }

            // Layer Tint / Opacity Effect Presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Tint:", color = RgeIdeColors.TextMuted, fontSize = 11.sp)
                DEFAULT_TINT_PRESETS.forEach { preset ->
                    val isMatch = detail.spriteTint.zip(preset.rgba).all { (a, b) ->
                        kotlin.math.abs(a - b) < 0.08f
                    }
                    IdeSmallButton(
                        text = preset.label,
                        accent = isMatch,
                        enabled = !readOnly,
                        onClick = {
                            editor.patchSelectedEntity {
                                put("sprite_tint", JSONArray(preset.rgba.map { it.toDouble() }))
                            }
                        },
                    )
                }
            }

            // Sprite Animation Controls
            var animClip by remember(detail.id, detail.spriteAnimClip) {
                mutableStateOf(detail.spriteAnimClip ?: "")
            }
            var animFps by remember(detail.id, detail.spriteAnimFps) {
                mutableIntStateOf(detail.spriteAnimFps)
            }
            var animFrames by remember(detail.id, detail.spriteAnimFrames) {
                mutableIntStateOf(detail.spriteAnimFrames)
            }
            var animLoop by remember(detail.id, detail.spriteAnimLoop) {
                mutableStateOf(detail.spriteAnimLoop)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(RgeIdeColors.BgCard)
                    .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (detail.spriteAnimClip != null) "Animation: ${detail.spriteAnimClip} (${detail.spriteAnimFps} fps)" else "Animation: None",
                        color = if (detail.spriteAnimClip != null) RgeIdeColors.EmeraldBright else RgeIdeColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (detail.spriteAnimClip != null && !readOnly) {
                        IdeSmallButton(
                            text = "Clear",
                            accent = false,
                            onClick = {
                                editor.patchSelectedEntity { put("clear_sprite_animation", true) }
                            },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("idle", "run", "jump", "attack").forEach { clip ->
                        IdeSmallButton(
                            text = clip,
                            accent = animClip == clip,
                            enabled = !readOnly,
                            onClick = {
                                animClip = clip
                                val animJson = JSONObject().apply {
                                    put("clip", clip)
                                    put("fps", animFps)
                                    put("frames", animFrames)
                                    put("loop", animLoop)
                                }
                                editor.patchSelectedEntity { put("sprite_animation", animJson) }
                            },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IdeSmallButton(
                        text = "FPS: $animFps",
                        accent = false,
                        enabled = !readOnly,
                        onClick = {
                            animFps = when {
                                animFps < 8 -> 8
                                animFps < 12 -> 12
                                animFps < 24 -> 24
                                else -> 4
                            }
                            if (animClip.isNotEmpty()) {
                                val animJson = JSONObject().apply {
                                    put("clip", animClip)
                                    put("fps", animFps)
                                    put("frames", animFrames)
                                    put("loop", animLoop)
                                }
                                editor.patchSelectedEntity { put("sprite_animation", animJson) }
                            }
                        },
                    )
                    IdeSmallButton(
                        text = "Frames: $animFrames",
                        accent = false,
                        enabled = !readOnly,
                        onClick = {
                            animFrames = if (animFrames >= 8) 2 else animFrames + 2
                            if (animClip.isNotEmpty()) {
                                val animJson = JSONObject().apply {
                                    put("clip", animClip)
                                    put("fps", animFps)
                                    put("frames", animFrames)
                                    put("loop", animLoop)
                                }
                                editor.patchSelectedEntity { put("sprite_animation", animJson) }
                            }
                        },
                    )
                    IdeSmallButton(
                        text = if (animLoop) "Loop ✓" else "Once",
                        accent = animLoop,
                        enabled = !readOnly,
                        onClick = {
                            animLoop = !animLoop
                            if (animClip.isNotEmpty()) {
                                val animJson = JSONObject().apply {
                                    put("clip", animClip)
                                    put("fps", animFps)
                                    put("frames", animFrames)
                                    put("loop", animLoop)
                                }
                                editor.patchSelectedEntity { put("sprite_animation", animJson) }
                            }
                        },
                    )
                }
            }
        }

        // Physics body type selector
        IdeSectionLabel("Physics")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(null to "None", "static" to "Static", "dynamic" to "Dynamic", "kinematic" to "Kinematic")
                .forEach { (typeKey, label) ->
                    val selected = detail.physicsBodyType == typeKey
                    IdeSmallButton(
                        text = label,
                        accent = selected,
                        enabled = !readOnly,
                        onClick = {
                            if (!selected) {
                                editor.patchSelectedEntity {
                                    if (typeKey == null) {
                                        put("remove_physics", true)
                                    } else {
                                        put("physics_body_type", typeKey)
                                    }
                                }
                            }
                        },
                    )
                }
            if (detail.physicsBodyType != null) {
                IdeSmallButton(
                    text = if (detail.physicsIsSensor) "Sensor ✓" else "Sensor",
                    accent = detail.physicsIsSensor,
                    enabled = !readOnly,
                    onClick = {
                        editor.patchSelectedEntity { put("physics_is_sensor", !detail.physicsIsSensor) }
                    },
                )
            }
        }
    }
}

@Composable
private fun LayerStackItemRow(
    label: String,
    zIndex: Int,
    active: Boolean,
    isBase: Boolean,
    isSelected: Boolean,
    readOnly: Boolean,
    onSelect: () -> Unit,
    onToggleActive: () -> Unit,
    onZDelta: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (isSelected) RgeIdeColors.BgSelected else RgeIdeColors.BgSurface)
            .border(
                1.dp,
                if (isSelected) RgeIdeColors.BorderAccent else RgeIdeColors.BorderSubtle,
                RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "z$zIndex",
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = RgeIdeColors.AccentCyanBright,
            modifier = Modifier
                .background(RgeIdeColors.BgCardElevated, RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = if (active) RgeIdeColors.TextPrimary else RgeIdeColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!readOnly) {
            Text(
                text = "▲",
                fontSize = 11.sp,
                color = RgeIdeColors.TextSecondary,
                modifier = Modifier
                    .clickable { onZDelta(1) }
                    .padding(horizontal = 3.dp),
            )
            Text(
                text = "▼",
                fontSize = 11.sp,
                color = RgeIdeColors.TextSecondary,
                modifier = Modifier
                    .clickable { onZDelta(-1) }
                    .padding(horizontal = 3.dp),
            )
            Box(modifier = Modifier.clickable(onClick = onToggleActive)) {
                IdeEyeIcon(
                    visible = active,
                    color = if (active) RgeIdeColors.TextSecondary else RgeIdeColors.TextMuted,
                    size = 13.dp,
                )
            }
            if (!isBase) {
                Box(modifier = Modifier.clickable(onClick = onDelete)) {
                    IdeTrashIcon(color = RgeIdeColors.DangerBright, size = 13.dp)
                }
            }
        }
    }
}

@Composable
private fun StepperRow(
    label: String,
    valueText: String,
    enabled: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(RgeIdeColors.BgCard)
            .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = RgeIdeColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(RgeIdeColors.BgCardElevated)
                    .clickable(enabled = enabled, onClick = onMinus),
            ) {
                Text("−", color = RgeIdeColors.TextPrimary, fontSize = 13.sp)
            }
            Text(
                text = valueText,
                color = RgeIdeColors.TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(RgeIdeColors.BgCardElevated)
                    .clickable(enabled = enabled, onClick = onPlus),
            ) {
                Text("+", color = RgeIdeColors.TextPrimary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun AssetsPanel(
    editor: EditorStateHolder,
    onImportAsset: () -> Unit,
) {
    val assets = editor.assetsSnapshot.assets
    val hasSelection = editor.snapshot.selectedEntityId != null
    val readOnly = editor.snapshot.playMode

    Column(modifier = Modifier.heightIn(max = 230.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Assets (${assets.size})",
                color = RgeIdeColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (!readOnly) {
                IdeSmallButton(
                    text = "+ Import PNG/WAV",
                    accent = true,
                    onClick = onImportAsset,
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(assets, key = { it.path }) { asset ->
                val isSprite = asset.kind == "sprite"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(RgeIdeColors.BgCard)
                        .border(1.dp, RgeIdeColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val thumb = if (isSprite) {
                        remember(asset.path, asset.sizeBytes) {
                            editor.getAssetThumbnail(asset.path)
                        }
                    } else {
                        null
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (thumb != null) RgeIdeColors.BgCanvas
                                else if (isSprite) RgeIdeColors.AccentCyanMuted
                                else RgeIdeColors.EmeraldMuted,
                            )
                            .border(1.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(6.dp)),
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = asset.path,
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None,
                                modifier = Modifier
                                    .size(30.dp)
                                    .padding(2.dp),
                            )
                        } else {
                            Text(
                                text = if (isSprite) "IMG" else "WAV",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSprite) RgeIdeColors.AccentCyanBright else RgeIdeColors.EmeraldBright,
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = asset.path.substringAfterLast('/'),
                            color = RgeIdeColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${asset.path} • ${asset.sizeBytes} B",
                            color = RgeIdeColors.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!readOnly) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isSprite) {
                                if (hasSelection) {
                                    IdeSmallButton(
                                        text = "+ Layer",
                                        accent = true,
                                        onClick = {
                                            editor.addLayerToEntity(spriteAsset = asset.path)
                                        },
                                    )
                                }
                                IdeSmallButton(
                                    text = "Spawn",
                                    accent = false,
                                    onClick = {
                                        val baseName = asset.path.substringAfterLast('/').substringBeforeLast('.')
                                        editor.createEntity(name = baseName.ifEmpty { "Sprite" }, spriteAsset = asset.path)
                                    },
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(RgeIdeColors.DangerMuted)
                                    .border(1.dp, RgeIdeColors.Danger.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                    .clickable { editor.removeAsset(asset.path) },
                            ) {
                                IdeTrashIcon(color = RgeIdeColors.DangerBright, size = 13.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScriptsPanel(editor: EditorStateHolder) {
    val scripts = editor.assetsSnapshot.scripts
    var selectedPath by remember(scripts) { mutableStateOf(scripts.firstOrNull()?.path ?: "") }
    val currentScript = scripts.firstOrNull { it.path == selectedPath }
    var codeText by remember(selectedPath, currentScript?.source) {
        mutableStateOf(currentScript?.source ?: "")
    }
    var compileErrors by remember(selectedPath) { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(scripts) {
        if (selectedPath.isEmpty() && scripts.isNotEmpty()) {
            selectedPath = scripts.first().path
            codeText = scripts.first().source
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 260.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            scripts.forEach { script ->
                val active = script.path == selectedPath
                IdeSmallButton(
                    text = script.path.substringAfterLast('/'),
                    accent = active,
                    onClick = { selectedPath = script.path },
                )
            }
        }

        if (selectedPath.isNotEmpty()) {
            OutlinedTextField(
                value = codeText,
                onValueChange = { codeText = it },
                label = { Text(selectedPath, fontSize = 10.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = RgeIdeColors.TextPrimary,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RgeIdeColors.AccentCyan,
                    unfocusedBorderColor = RgeIdeColors.BorderMuted,
                    focusedTextColor = RgeIdeColors.TextPrimary,
                    unfocusedTextColor = RgeIdeColors.TextPrimary,
                ),
                minLines = 5,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IdeSmallButton(
                    text = "Save & Compile",
                    accent = true,
                    enabled = !editor.snapshot.playMode,
                    onClick = { compileErrors = editor.saveScriptSource(selectedPath, codeText) },
                )
                val selEntity = editor.snapshot.selectedEntityId
                if (selEntity != null && !editor.snapshot.playMode) {
                    IdeSmallButton(
                        text = "Attach to $selEntity",
                        accent = false,
                        onClick = {
                            editor.patchSelectedEntity { put("attach_script_path", selectedPath) }
                        },
                    )
                }
            }
            compileErrors.forEach { err ->
                Text(err, color = RgeIdeColors.DangerBright, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        } else {
            Text("No scripts in project.", color = RgeIdeColors.TextSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ConsolePanel(editor: EditorStateHolder) {
    val console = editor.consoleSnapshot
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (console.errors.isEmpty() && console.logs.isEmpty()) {
            Text(
                text = "Console clean — press Play to view Rhai logs and diagnostics.",
                color = RgeIdeColors.TextSecondary,
                fontSize = 12.sp,
            )
        }
        console.errors.forEach { err ->
            Text(
                text = "ERR: $err",
                color = RgeIdeColors.DangerBright,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        console.logs.forEach { line ->
            Text(
                text = "LOG: $line",
                color = RgeIdeColors.TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun IdeSectionLabel(text: String) {
    Text(
        text = text,
        color = RgeIdeColors.AccentCyanBright,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun IdeTagBadge(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(RgeIdeColors.BgCardElevated, RoundedCornerShape(4.dp))
            .border(0.5.dp, RgeIdeColors.BorderMuted, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
private fun IdeSmallButton(
    text: String,
    accent: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (accent) RgeIdeColors.AccentCyanMuted else RgeIdeColors.BgCardElevated)
            .border(
                1.dp,
                if (accent) RgeIdeColors.AccentCyan else RgeIdeColors.BorderMuted,
                RoundedCornerShape(7.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = when {
                !enabled -> RgeIdeColors.TextMuted
                accent -> RgeIdeColors.AccentCyanBright
                else -> RgeIdeColors.TextPrimary
            },
            maxLines = 1,
        )
    }
}
