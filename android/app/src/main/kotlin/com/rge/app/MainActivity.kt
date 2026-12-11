package com.rge.app

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.rge.ai.AiRouterService
import com.rge.ai.local.HuggingFaceModelRepository
import java.io.File
import com.rge.ai.security.TinkCredentialVault
import com.rge.aistudio.agent.GatewayMutationResult
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.data.RoomAiChatRepository
import com.rge.aistudio.ui.AiStudioController
import com.rge.aistudio.ui.AiStudioSheet
import com.rge.app.editor.EditorBottomDrawer
import com.rge.app.editor.EditorStateHolder
import com.rge.app.editor.EditorTool
import com.rge.app.editor.EditorToolRail
import com.rge.app.editor.EditorTopBar
import com.rge.app.editor.IdeSparkleIcon
import com.rge.app.editor.RgeIdeColors
import com.rge.bridge.RgeEngineController
import com.rge.bridge.RgeViewport
import com.rge.bridge.ViewportInteractionMode
import kotlinx.coroutines.delay
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private var activeEditor: EditorStateHolder? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = RgeIdeColors.BgCanvas, surface = RgeIdeColors.BgSurface)) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = RgeIdeColors.BgCanvas,
                ) {
                    RgeVisualEditorScreen(
                        onEditorReady = { activeEditor = it },
                    )
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        activeEditor?.saveAutosaveNow()
    }

    override fun onDestroy() {
        if (isFinishing) {
            activeEditor?.saveAutosaveNow()
            activeEditor?.markCleanShutdown()
        }
        super.onDestroy()
    }
}

@Composable
private fun RgeVisualEditorScreen(
    onEditorReady: (EditorStateHolder) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val controller = remember { RgeEngineController() }
    val editor = remember(controller) { EditorStateHolder(context.applicationContext, controller) }
    var showAiStudio by remember { mutableStateOf(false) }

    val aiStudioController = remember(controller) {
        val vault = TinkCredentialVault(context.applicationContext)
        val router = AiRouterService(vault = vault)
        val repo = RoomAiChatRepository.create(context.applicationContext)

        val snapshotFn: () -> ProjectContextSnapshot = {
            val snap = editor.snapshot
            val selectedId = snap.selectedEntityId
            ProjectContextSnapshot(
                projectName = snap.projectName,
                activeScene = snap.activeScenePath.ifEmpty { snap.activeSceneName },
                editorStateJson = controller.getEditorStateJson(),
                selectedEntityDetailJson = if (selectedId.isNullOrEmpty()) "null" else controller.getEntityDetailJson(selectedId),
                projectAssetsJson = controller.getProjectAssetsJson(),
                scriptLogsJson = controller.getScriptLogsJson(),
                engineStatsJson = controller.getStatsJson(),
            )
        }

        val agentGateway = object : ProjectAgentGateway {
            override fun getProjectSnapshot(): ProjectContextSnapshot = snapshotFn()
            override fun getEntityDetailJson(entityId: String): String = controller.getEntityDetailJson(entityId)
            override fun getScriptLogsJson(): String = controller.getScriptLogsJson()
            override fun runProjectTestsJson(filter: String): String = controller.runProjectTestsJson(filter)

            override fun createEntity(
                name: String,
                worldX: Float,
                worldY: Float,
                spriteAsset: String,
            ): GatewayMutationResult {
                val id = controller.createEntity(name, worldX, worldY, spriteAsset)
                return if (id.isNotEmpty()) {
                    GatewayMutationResult(true, "Created entity '$id'", createdId = id)
                } else {
                    GatewayMutationResult(false, "Engine rejected createEntity('$name')")
                }
            }

            override fun updateEntityJson(entityId: String, patchJson: String): GatewayMutationResult {
                val res = runCatching { JSONObject(controller.updateEntityJson(entityId, patchJson)) }.getOrNull()
                val ok = res?.optBoolean("ok", false) == true
                return GatewayMutationResult(
                    ok = ok,
                    detail = if (ok) "Updated entity '$entityId'" else res?.optString("error", "update failed").orEmpty(),
                )
            }

            override fun deleteEntity(entityId: String): GatewayMutationResult {
                val ok = controller.deleteEntity(entityId)
                return GatewayMutationResult(
                    ok = ok,
                    detail = if (ok) "Deleted entity '$entityId'" else "Entity '$entityId' not found",
                )
            }

            override fun updateScriptSource(path: String, source: String): GatewayMutationResult {
                val res = runCatching { JSONObject(controller.updateScriptSource(path, source)) }.getOrNull()
                val ok = res?.optBoolean("ok", false) == true
                return GatewayMutationResult(
                    ok = ok,
                    detail = if (ok) "Compiled '$path'" else res?.optString("error", "Script compile failed").orEmpty(),
                )
            }

            override fun exportProjectCheckpointBytes(): ByteArray? = controller.exportProjectBytes()

            override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean {
                val res = runCatching { JSONObject(controller.loadProjectBytes(archiveBytes)) }.getOrNull()
                return res?.optBoolean("ok", false) == true
            }

            override fun onProjectMutated() {
                editor.refreshAll()
                editor.saveAutosaveNow()
            }
        }

        AiStudioController(
            router = router,
            repository = repo,
            scope = coroutineScope,
            snapshotProvider = snapshotFn,
            agentGateway = agentGateway,
            localModelRepo = HuggingFaceModelRepository(File(context.applicationContext.filesDir, "models")),
        )
    }

    LaunchedEffect(editor.snapshot.projectName) {
        aiStudioController.initialize(editor.snapshot.projectName.ifBlank { "Untitled" })
    }

    DisposableEffect(editor) {
        onEditorReady(editor)
        onDispose {
            editor.saveAutosaveNow()
            controller.close()
        }
    }

    // Debounced atomic autosave 3 seconds after any edit mutation.
    LaunchedEffect(editor.autosaveCounter) {
        if (editor.autosaveCounter > 0) {
            delay(3_000L)
            editor.saveAutosaveNow()
        }
    }

    // Auto-dismiss transient status banners.
    LaunchedEffect(editor.statusBanner) {
        if (editor.statusBanner != null) {
            delay(2_500L)
            editor.clearStatusBanner()
        }
    }

    // SAF launcher: Open .rge archive
    val openProjectLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null) {
                val label = resolveDisplayName(context, uri) ?: "project.rge"
                editor.loadProjectFromBytes(bytes, label)
            }
        }
    }

    // SAF launcher: Export .rge archive
    val exportProjectLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            val bytes = editor.exportProjectBytes()
            if (bytes != null) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                }
            }
        }
    }

    // SAF launcher: Import PNG/WAV asset into current project
    val importAssetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null) {
                val rawName = (resolveDisplayName(context, uri) ?: "imported.png")
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                val targetPath = if (rawName.lowercase().endsWith(".wav")) {
                    "assets/audio/$rawName"
                } else {
                    "assets/sprites/$rawName"
                }
                editor.importAsset(targetPath, bytes)
            }
        }
    }

    val snap = editor.snapshot
    val viewportMode = when {
        snap.playMode -> ViewportInteractionMode.PLAY_MODE
        editor.activeTool == EditorTool.PAN_ZOOM -> ViewportInteractionMode.PAN_AND_ZOOM
        else -> ViewportInteractionMode.SELECT_AND_MOVE
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RgeIdeColors.BgCanvas),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            EditorTopBar(
                editor = editor,
                onOpenProject = { openProjectLauncher.launch(arrayOf("*/*")) },
                onExportProject = {
                    val safeName = snap.projectName
                        .lowercase()
                        .replace(Regex("[^a-z0-9_-]"), "_")
                        .ifEmpty { "project" }
                    exportProjectLauncher.launch("$safeName.rge")
                },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                RgeViewport(
                    controller = controller,
                    modifier = Modifier.fillMaxSize(),
                    interactionMode = viewportMode,
                    onStatsUpdated = { currentFps, statsJson ->
                        editor.onFrameStats(currentFps, statsJson)
                    },
                    onEditorChanged = {
                        editor.refreshAll()
                    },
                )

                if (!snap.playMode) {
                    EditorToolRail(
                        editor = editor,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp),
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(RgeIdeColors.BgSurfaceGlass)
                            .border(1.dp, RgeIdeColors.BorderAccent, RoundedCornerShape(10.dp))
                            .clickable { showAiStudio = true }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    ) {
                        IdeSparkleIcon(color = RgeIdeColors.AccentCyanBright, size = 15.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "AI Studio",
                            color = RgeIdeColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                editor.statusBanner?.let { banner ->
                    Text(
                        text = banner,
                        color = RgeIdeColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(RgeIdeColors.BgSurfaceGlass)
                            .border(1.dp, RgeIdeColors.BorderAccent, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }

                if (snap.playMode && editor.showVirtualPad) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        VirtualPadButton(label = "◀", action = "move_left", controller = controller)
                        VirtualPadButton(label = "▶", action = "move_right", controller = controller)
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(24.dp),
                    ) {
                        VirtualPadButton(label = "JUMP", action = "jump", controller = controller)
                    }
                }
            }

            if (!snap.playMode) {
                EditorBottomDrawer(
                    editor = editor,
                    onImportAsset = {
                        importAssetLauncher.launch(arrayOf("image/png", "image/webp", "audio/wav", "audio/x-wav"))
                    },
                )
            }
        }

        if (showAiStudio) {
            AiStudioSheet(
                controller = aiStudioController,
                onClose = { showAiStudio = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}

@Composable
private fun VirtualPadButton(
    label: String,
    action: String,
    controller: RgeEngineController,
) {
    var pressed by remember { mutableStateOf(false) }
    val bgColor = if (pressed) Color(0xCC38BDF8) else Color(0x881E293B)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(68.dp)
            .background(bgColor, CircleShape)
            .pointerInput(action) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        controller.setInputAction(action, true)
                        try {
                            tryAwaitRelease()
                        } finally {
                            pressed = false
                            controller.setInputAction(action, false)
                        }
                    },
                )
            },
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
