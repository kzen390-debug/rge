package com.rge.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Collapsible mobile-first bottom drawer hosting Scene Hierarchy, Inspector,
 * Assets browser, inline Rhai Script Editor, and Runtime Console.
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
            .background(Color(0xEE0F172A), RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        // Tab bar + Collapse toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                if (selected) {
                    Button(
                        onClick = {
                            editor.activeTab = tab
                            editor.drawerExpanded = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                    ) {
                        Text("${tab.label}$badge")
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            editor.activeTab = tab
                            editor.drawerExpanded = true
                        },
                    ) {
                        Text("${tab.label}$badge")
                    }
                }
            }
            OutlinedButton(onClick = { editor.drawerExpanded = !editor.drawerExpanded }) {
                Text(if (editor.drawerExpanded) "▾" else "▴")
            }
        }

        if (editor.drawerExpanded) {
            Spacer(modifier = Modifier.height(6.dp))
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

@Composable
private fun SceneHierarchyPanel(editor: EditorStateHolder) {
    val snap = editor.snapshot
    Column(modifier = Modifier.heightIn(max = 220.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Scene: ${snap.activeSceneName.ifEmpty { snap.activeScenePath }}",
                color = Color(0xFFCBD5E1),
                style = MaterialTheme.typography.titleSmall,
            )
            if (!snap.playMode) {
                Button(onClick = { editor.createEntity() }) {
                    Text("+ Add Entity")
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(snap.entities, key = { it.id }) { ent ->
                val isSelected = ent.id == snap.selectedEntityId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (isSelected) Color(0xFF1E3A5F) else Color(0xFF1E293B),
                            RoundedCornerShape(8.dp),
                        )
                        .clickable {
                            editor.selectEntity(ent.id)
                            editor.activeTab = EditorTab.INSPECTOR
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = ent.name,
                            color = if (ent.active) Color.White else Color(0xFF64748B),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "${ent.id}  •  (${ent.x.roundToInt()}, ${ent.y.roundToInt()})  •  z=${ent.zIndex}",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    val tags = buildList {
                        if (ent.hasSprite) add("SPR")
                        if (ent.hasPhysics) add("PHY")
                        if (ent.scriptCount > 0) add("SCR×${ent.scriptCount}")
                    }.joinToString(" ")
                    Text(
                        text = tags,
                        color = Color(0xFF38BDF8),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun InspectorPanel(editor: EditorStateHolder) {
    val detail = editor.selectedDetail
    if (detail == null) {
        Text(
            text = "Tap an entity in the viewport or Scene tab to inspect its properties.",
            color = Color(0xFF94A3B8),
            modifier = Modifier.padding(12.dp),
        )
        return
    }

    var nameInput by remember(detail.id, detail.name) { mutableStateOf(detail.name) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 260.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Name (${detail.id})") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { editor.patchSelectedEntity { put("name", nameInput) } },
                enabled = !editor.snapshot.playMode && nameInput.isNotBlank(),
            ) {
                Text("Set")
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Active", color = Color(0xFF94A3B8), style = MaterialTheme.typography.labelSmall)
                Switch(
                    checked = detail.active,
                    enabled = !editor.snapshot.playMode,
                    onCheckedChange = { checked ->
                        editor.patchSelectedEntity { put("active", checked) }
                    },
                )
            }
        }

        // Transform controls with mobile-friendly step buttons
        Text("Transform", color = Color(0xFF38BDF8), style = MaterialTheme.typography.labelLarge)
        StepperRow(
            label = "Pos X",
            valueText = "${detail.x.roundToInt()}",
            enabled = !editor.snapshot.playMode,
            onMinus = { editor.patchPosition(detail.x - 16f, detail.y) },
            onPlus = { editor.patchPosition(detail.x + 16f, detail.y) },
        )
        StepperRow(
            label = "Pos Y",
            valueText = "${detail.y.roundToInt()}",
            enabled = !editor.snapshot.playMode,
            onMinus = { editor.patchPosition(detail.x, detail.y - 16f) },
            onPlus = { editor.patchPosition(detail.x, detail.y + 16f) },
        )
        StepperRow(
            label = "Rot °",
            valueText = "${detail.rotationDeg.roundToInt()}°",
            enabled = !editor.snapshot.playMode,
            onMinus = { editor.patchSelectedEntity { put("rotation_deg", detail.rotationDeg - 15f) } },
            onPlus = { editor.patchSelectedEntity { put("rotation_deg", detail.rotationDeg + 15f) } },
        )
        StepperRow(
            label = "Scale",
            valueText = "${"%.2f".format(detail.scaleX)}×",
            enabled = !editor.snapshot.playMode,
            onMinus = {
                val next = (detail.scaleX - 0.25f).coerceAtLeast(0.25f)
                editor.patchScale(next, next)
            },
            onPlus = {
                val next = (detail.scaleX + 0.25f).coerceAtMost(8f)
                editor.patchScale(next, next)
            },
        )

        // Sprite controls
        Text("Sprite", color = Color(0xFF38BDF8), style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = detail.spriteAsset ?: "No sprite",
                color = Color(0xFFCBD5E1),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                enabled = !editor.snapshot.playMode && detail.spriteAsset != null,
                onClick = { editor.patchSelectedEntity { put("sprite_flip_x", !detail.spriteFlipX) } },
            ) {
                Text(if (detail.spriteFlipX) "FlipX ✓" else "FlipX")
            }
            OutlinedButton(
                enabled = !editor.snapshot.playMode && detail.spriteAsset != null,
                onClick = { editor.patchSelectedEntity { put("sprite_z_index", detail.spriteZIndex + 1) } },
            ) {
                Text("Z+ (${detail.spriteZIndex})")
            }
        }

        // Physics body type selector
        Text("Physics", color = Color(0xFF38BDF8), style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(null to "None", "static" to "Static", "dynamic" to "Dynamic", "kinematic" to "Kinematic")
                .forEach { (typeKey, label) ->
                    val selected = detail.physicsBodyType == typeKey
                    if (selected) {
                        Button(
                            enabled = !editor.snapshot.playMode,
                            onClick = {},
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        ) { Text(label) }
                    } else {
                        OutlinedButton(
                            enabled = !editor.snapshot.playMode,
                            onClick = {
                                editor.patchSelectedEntity {
                                    if (typeKey == null) {
                                        put("remove_physics", true)
                                    } else {
                                        put("physics_body_type", typeKey)
                                    }
                                }
                            },
                        ) { Text(label) }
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
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color(0xFFCBD5E1), modifier = Modifier.width(64.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onMinus, enabled = enabled) { Text("−") }
            Text(valueText, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onPlus, enabled = enabled) { Text("+") }
        }
    }
}

@Composable
private fun AssetsPanel(
    editor: EditorStateHolder,
    onImportAsset: () -> Unit,
) {
    val assets = editor.assetsSnapshot.assets
    Column(modifier = Modifier.heightIn(max = 220.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Project Assets (${assets.size})",
                color = Color(0xFFCBD5E1),
                style = MaterialTheme.typography.titleSmall,
            )
            if (!editor.snapshot.playMode) {
                Button(onClick = onImportAsset) {
                    Text("+ Import PNG/WAV")
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(assets, key = { it.path }) { asset ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1E293B), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(asset.path, color = Color.White, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "${asset.kind.uppercase()} • ${asset.sizeBytes} bytes",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (!editor.snapshot.playMode && asset.kind == "sprite") {
                        OutlinedButton(onClick = {
                            val baseName = asset.path.substringAfterLast('/').substringBeforeLast('.')
                            editor.createEntity(name = baseName.ifEmpty { "Sprite" }, spriteAsset = asset.path)
                        }) {
                            Text("Spawn")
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
                if (active) {
                    Button(
                        onClick = { selectedPath = script.path },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                    ) { Text(script.path.substringAfterLast('/')) }
                } else {
                    OutlinedButton(onClick = { selectedPath = script.path }) {
                        Text(script.path.substringAfterLast('/'))
                    }
                }
            }
        }

        if (selectedPath.isNotEmpty()) {
            OutlinedTextField(
                value = codeText,
                onValueChange = { codeText = it },
                label = { Text(selectedPath) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 5,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !editor.snapshot.playMode,
                    onClick = { compileErrors = editor.saveScriptSource(selectedPath, codeText) },
                ) {
                    Text("Save & Compile")
                }
                val selEntity = editor.snapshot.selectedEntityId
                if (selEntity != null && !editor.snapshot.playMode) {
                    OutlinedButton(onClick = {
                        editor.patchSelectedEntity { put("attach_script_path", selectedPath) }
                    }) {
                        Text("Attach to $selEntity")
                    }
                }
            }
            compileErrors.forEach { err ->
                Text(err, color = Color(0xFFF87171), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Text("No scripts in project.", color = Color(0xFF94A3B8))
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
                text = "Console clean — press Play to see live Rhai logs and diagnostics.",
                color = Color(0xFF94A3B8),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        console.errors.forEach { err ->
            Text(
                text = "ERR: $err",
                color = Color(0xFFF87171),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
        console.logs.forEach { line ->
            Text(
                text = "LOG: $line",
                color = Color(0xFFE2E8F0),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
    }
}
