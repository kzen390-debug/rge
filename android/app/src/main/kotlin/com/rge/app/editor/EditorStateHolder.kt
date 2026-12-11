package com.rge.app.editor

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rge.aistudio.recovery.AtomicProjectStore
import com.rge.aistudio.recovery.RecoveryOutcome
import com.rge.bridge.RgeEngineController
import org.json.JSONArray
import org.json.JSONObject

/** Bundled offline starter `.rge` templates shipped inside app assets. */
enum class StarterTemplate(val displayName: String, val assetPath: String) {
    PLATFORMER("Skybound Runner (Platformer)", "starters/platformer_starter.rge"),
    TOPDOWN_ARENA("Neon Arena (Top-Down)", "starters/topdown_arena.rge"),
    PHYSICS_SANDBOX("Stack & Smash (Physics)", "starters/physics_sandbox.rge"),
    MINIMAL("Minimal Starter", "minimal.rge"),
}

/**
 * Coordinates Compose editor state, native Rust engine mutations, atomic autosave,
 * multi-layer stacking, and SAF import/export without extra runtime dependencies.
 */
class EditorStateHolder(
    private val context: Context,
    val controller: RgeEngineController,
) {
    private val projectStore = AtomicProjectStore(context.filesDir)
    private val assetThumbnailCache = mutableMapOf<String, ImageBitmap?>()
    var wasUncleanShutdown by mutableStateOf(false)
        private set

    var snapshot by mutableStateOf(EditorSnapshot())
        private set
    var selectedDetail by mutableStateOf<EntityDetail?>(null)
        private set
    var assetsSnapshot by mutableStateOf(ProjectAssetsSnapshot())
        private set
    var consoleSnapshot by mutableStateOf(ConsoleSnapshot())
        private set

    var activeTool by mutableStateOf(EditorTool.SELECT_MOVE)
    var activeTab by mutableStateOf(EditorTab.SCENE)
    var drawerExpanded by mutableStateOf(true)
    var toolRailCollapsed by mutableStateOf(false)
    var collapsedGroupIds by mutableStateOf<Set<String>>(emptySet())
    var showColliders by mutableStateOf(false)
    var showVirtualPad by mutableStateOf(true)

    var fps by mutableIntStateOf(0)
        private set
    var backend by mutableStateOf("Initializing")
        private set
    var spriteCount by mutableIntStateOf(0)
        private set
    var bodyCount by mutableIntStateOf(0)
        private set
    var statusBanner by mutableStateOf<String?>(null)
        private set
    var autosaveCounter by mutableIntStateOf(0)
        private set

    init {
        loadInitialProject()
    }

    private fun loadInitialProject() {
        val sessionStatus = projectStore.beginSession()
        wasUncleanShutdown = sessionStatus.uncleanPreviousShutdown

        val outcome = projectStore.recoverProject(sessionStatus) { bytes ->
            runCatching {
                JSONObject(controller.loadProjectBytes(bytes)).optBoolean("ok", false)
            }.getOrDefault(false)
        }

        when (outcome) {
            is RecoveryOutcome.RecoveredPrimary -> {
                statusBanner = if (outcome.afterUncleanShutdown) {
                    "Recovered autosave after unexpected shutdown"
                } else {
                    "Recovered autosaved project"
                }
                refreshAll()
            }
            is RecoveryOutcome.RecoveredBackup -> {
                statusBanner = "Primary autosave was corrupt (quarantined) — restored previous backup"
                refreshAll()
            }
            is RecoveryOutcome.SafeModeStarterFallback -> {
                loadStarterProject(StarterTemplate.MINIMAL)
                statusBanner = "Safe mode: repeated crashes detected (${outcome.consecutiveCrashes}x) — loaded starter project"
            }
            is RecoveryOutcome.StarterFallback -> {
                loadStarterProject(StarterTemplate.PLATFORMER)
                if (outcome.hadCorruptAutosave) {
                    statusBanner = "Corrupt autosave quarantined — loaded starter project"
                }
            }
        }
    }

    fun loadStarterProject(template: StarterTemplate = StarterTemplate.MINIMAL) {
        val bytes = runCatching {
            context.assets.open(template.assetPath).use { it.readBytes() }
        }.getOrElse {
            context.assets.open(StarterTemplate.MINIMAL.assetPath).use { it.readBytes() }
        }
        controller.loadProjectBytes(bytes)
        assetThumbnailCache.clear()
        collapsedGroupIds = emptySet()
        statusBanner = "Loaded ${template.displayName}"
        refreshAll()
    }

    fun loadProjectFromBytes(bytes: ByteArray, label: String): Boolean {
        val obj = runCatching { JSONObject(controller.loadProjectBytes(bytes)) }.getOrNull()
        val ok = obj?.optBoolean("ok", false) == true
        statusBanner = if (ok) {
            "Opened $label"
        } else {
            "Open failed: ${obj?.optString("error", "invalid .rge")}"
        }
        if (ok) {
            assetThumbnailCache.clear()
        collapsedGroupIds = emptySet()
            refreshAll()
            saveAutosaveNow()
        }
        return ok
    }

    fun onFrameStats(currentFps: Int, statsJson: String) {
        fps = currentFps
        runCatching {
            val obj = JSONObject(statsJson)
            backend = obj.optString("backend", backend)
            spriteCount = obj.optInt("active_sprite_count", spriteCount)
            bodyCount = obj.optInt("physics_body_count", bodyCount)
        }
        if (snapshot.playMode || activeTab == EditorTab.CONSOLE) {
            consoleSnapshot = EditorJsonParser.parseConsole(controller.getScriptLogsJson())
        }
    }

    fun refreshAll() {
        snapshot = EditorJsonParser.parseEditorSnapshot(controller.getEditorStateJson())
        selectedDetail = snapshot.selectedEntityId?.let { id ->
            EditorJsonParser.parseEntityDetail(controller.getEntityDetailJson(id))
        }
        assetsSnapshot = EditorJsonParser.parseProjectAssets(controller.getProjectAssetsJson())
        consoleSnapshot = EditorJsonParser.parseConsole(controller.getScriptLogsJson())
        if (snapshot.dirty) {
            autosaveCounter++
        }
    }

    fun togglePlayMode() {
        val target = !snapshot.playMode
        if (controller.setPlayMode(target)) {
            statusBanner = if (target) "Playing live simulation" else "Stopped — restored authored scene"
            refreshAll()
        }
    }

    fun toggleColliders() {
        showColliders = !showColliders
        controller.setPhysicsDebug(showColliders)
    }

    fun cycleGridSnap() {
        val next = when {
            snapshot.gridSnapPx <= 0f -> 16f
            snapshot.gridSnapPx <= 16f -> 32f
            else -> 0f
        }
        controller.setGridSnap(next)
        statusBanner = if (next > 0f) "Grid snap: ${next.toInt()}px" else "Grid snap: OFF"
        refreshAll()
    }

    fun toggleGroupCollapsed(entityId: String) {
        collapsedGroupIds = if (entityId in collapsedGroupIds) {
            collapsedGroupIds - entityId
        } else {
            collapsedGroupIds + entityId
        }
    }

    fun selectEntity(entityId: String) {
        controller.selectEntity(entityId)
        refreshAll()
    }

    fun createEntity(name: String = "Sprite", spriteAsset: String = "") {
        val created = controller.createEntity(name, 160f, 220f, spriteAsset)
        if (created.isNotEmpty()) {
            statusBanner = "Created $created"
            activeTab = EditorTab.INSPECTOR
            refreshAll()
        }
    }

    /**
     * Stacks a sprite/effect child layer onto [parentId] (or the currently selected entity)
     * using `parent_id`, local `[0, 0]` offset, and incremented `z_index`.
     */
    fun addLayerToEntity(
        parentId: String? = snapshot.selectedEntityId,
        spriteAsset: String,
        layerName: String? = null,
        tintRgba: List<Float>? = null,
    ) {
        val targetParentId = parentId ?: return
        val parentRow = snapshot.entities.firstOrNull { it.id == targetParentId } ?: return
        val rootParentId = parentRow.parentId ?: parentRow.id
        val rootRow = snapshot.entities.firstOrNull { it.id == rootParentId } ?: parentRow
        val siblingLayers = snapshot.entities.filter { it.parentId == rootParentId }
        val nextZ = (listOf(rootRow.zIndex) + siblingLayers.map { it.zIndex }).max() + 1
        val baseName = layerName ?: spriteAsset.substringAfterLast('/').substringBeforeLast('.')
            .ifEmpty { "Layer ${siblingLayers.size + 1}" }

        val createdId = controller.createEntity(baseName, 0f, 0f, spriteAsset)
        if (createdId.isEmpty()) return

        val patch = JSONObject().apply {
            put("parent_id", rootParentId)
            put("position", JSONArray(listOf(0.0, 0.0)))
            put("sprite_z_index", nextZ)
            if (tintRgba != null && tintRgba.size == 4) {
                put("sprite_tint", JSONArray(tintRgba.map { it.toDouble() }))
            }
        }
        controller.updateEntityJson(createdId, patch.toString())
        // Keep the root object selected so the user sees its updated layer stack immediately.
        controller.selectEntity(rootParentId)
        collapsedGroupIds = collapsedGroupIds - rootParentId
        statusBanner = "Stacked layer '$baseName' (z=$nextZ) on ${rootRow.name}"
        activeTab = EditorTab.INSPECTOR
        refreshAll()
    }

    fun duplicateEntity(entityId: String) {
        val dup = controller.duplicateEntity(entityId)
        if (dup.isNotEmpty()) {
            statusBanner = "Duplicated → $dup"
            refreshAll()
        }
    }

    fun duplicateSelected() {
        val sel = snapshot.selectedEntityId ?: return
        duplicateEntity(sel)
    }

    fun deleteEntity(entityId: String, cascadeChildren: Boolean = true) {
        if (snapshot.playMode) {
            statusBanner = "Stop Play mode before deleting entities"
            return
        }
        val children = if (cascadeChildren) {
            snapshot.entities.filter { it.parentId == entityId }.map { it.id }
        } else {
            emptyList()
        }
        for (childId in children) {
            controller.deleteEntity(childId)
        }
        if (controller.deleteEntity(entityId)) {
            statusBanner = if (children.isNotEmpty()) {
                "Deleted $entityId (+${children.size} layers)"
            } else {
                "Deleted $entityId"
            }
            refreshAll()
        } else {
            statusBanner = "Could not delete $entityId"
        }
    }

    fun deleteSelected() {
        val sel = snapshot.selectedEntityId ?: return
        deleteEntity(sel, cascadeChildren = true)
    }

    fun undo() {
        if (controller.undo()) {
            statusBanner = "Undo applied"
            refreshAll()
        }
    }

    fun redo() {
        if (controller.redo()) {
            statusBanner = "Redo applied"
            refreshAll()
        }
    }

    fun patchEntity(entityId: String, builder: JSONObject.() -> Unit) {
        val patch = JSONObject().apply(builder)
        val res = runCatching { JSONObject(controller.updateEntityJson(entityId, patch.toString())) }.getOrNull()
        if (res?.optBoolean("ok", false) != true) {
            statusBanner = res?.optString("error", "Update failed")
        }
        refreshAll()
    }

    fun patchSelectedEntity(builder: JSONObject.() -> Unit) {
        val sel = snapshot.selectedEntityId ?: return
        patchEntity(sel, builder)
    }

    fun fetchEntityDetail(entityId: String): EntityDetail? =
        EditorJsonParser.parseEntityDetail(controller.getEntityDetailJson(entityId))

    fun patchPosition(x: Float, y: Float) {
        patchSelectedEntity {
            put("position", JSONArray(listOf(x.toDouble(), y.toDouble())))
        }
    }

    fun patchScale(sx: Float, sy: Float) {
        patchSelectedEntity {
            put("scale", JSONArray(listOf(sx.toDouble(), sy.toDouble())))
        }
    }

    fun getAssetThumbnail(path: String): ImageBitmap? {
        if (assetThumbnailCache.containsKey(path)) {
            return assetThumbnailCache[path]
        }
        val bytes = controller.getAssetBytes(path)
        val decoded = if (bytes != null && bytes.isNotEmpty()) {
            runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        } else {
            null
        }
        assetThumbnailCache[path] = decoded
        return decoded
    }

    fun importAsset(relativePath: String, bytes: ByteArray): Boolean {
        val res = runCatching { JSONObject(controller.importAssetBytes(relativePath, bytes)) }.getOrNull()
        val ok = res?.optBoolean("ok", false) == true
        statusBanner = if (ok) {
            "Imported $relativePath"
        } else {
            "Import error: ${res?.optString("error", "unknown")}"
        }
        if (ok) {
            assetThumbnailCache.remove(relativePath)
            refreshAll()
        }
        return ok
    }

    fun removeAsset(relativePath: String): Boolean {
        if (snapshot.playMode) {
            statusBanner = "Stop Play mode before removing assets"
            return false
        }
        val res = runCatching { JSONObject(controller.removeAsset(relativePath)) }.getOrNull()
        val ok = res?.optBoolean("ok", false) == true
        statusBanner = if (ok) {
            assetThumbnailCache.remove(relativePath)
            "Removed ${relativePath.substringAfterLast('/')}"
        } else {
            "Remove failed: ${res?.optString("error", "unknown")}"
        }
        if (ok) refreshAll()
        return ok
    }

    fun saveScriptSource(path: String, source: String): List<String> {
        val res = runCatching { JSONObject(controller.updateScriptSource(path, source)) }.getOrNull()
        val errorsArr = res?.optJSONArray("errors") ?: JSONArray()
        val errors = buildList {
            for (i in 0 until errorsArr.length()) add(errorsArr.optString(i))
        }
        statusBanner = when {
            res?.optBoolean("ok", false) == true -> "Compiled $path (0 errors)"
            errors.isNotEmpty() -> "Compile error in $path"
            else -> res?.optString("error", "Script save failed")
        }
        refreshAll()
        return errors
    }

    fun exportProjectBytes(): ByteArray? {
        val bytes = controller.exportProjectBytes()
        if (bytes != null) {
            refreshAll()
        }
        return bytes
    }

    /** Atomically writes the authored project snapshot via `fsync` + rotating backup swap. */
    fun saveAutosaveNow(): Boolean {
        val bytes = controller.exportProjectBytes() ?: return false
        return projectStore.saveAtomic(bytes)
    }

    /** Clears the crash-detection sentinel on clean exit. */
    fun markCleanShutdown() {
        projectStore.markCleanShutdown()
    }

    fun clearStatusBanner() {
        statusBanner = null
    }
}
