package com.rge.bridge

import android.view.Surface

/**
 * Low-level JNI bindings to `librge_android.so`.
 */
object RgeNativeBridge {
    init {
        System.loadLibrary("rge_android")
    }

    @JvmStatic
    external fun nativeCreateEngine(): Long

    @JvmStatic
    external fun nativeDestroyEngine(handle: Long)

    @JvmStatic
    external fun nativeLoadProjectBytes(handle: Long, rgeBytes: ByteArray): String

    @JvmStatic
    external fun nativeOnSurfaceCreated(
        handle: Long,
        surface: Surface,
        width: Int,
        height: Int,
    ): Boolean

    @JvmStatic
    external fun nativeOnSurfaceChanged(handle: Long, width: Int, height: Int)

    @JvmStatic
    external fun nativeOnSurfaceDestroyed(handle: Long)

    @JvmStatic
    external fun nativeTickAndRender(handle: Long, dtSeconds: Float): Boolean

    @JvmStatic
    external fun nativePanCamera(handle: Long, dxPx: Float, dyPx: Float)

    @JvmStatic
    external fun nativeZoomCamera(handle: Long, factor: Float)

    @JvmStatic
    external fun nativeResetCamera(handle: Long)

    @JvmStatic
    external fun nativeSetPhysicsDebug(handle: Long, enabled: Boolean)

    @JvmStatic
    external fun nativeSetInputAction(handle: Long, action: String, pressed: Boolean)

    @JvmStatic
    external fun nativeSetPointerScreen(handle: Long, screenX: Float, screenY: Float)

    @JvmStatic
    external fun nativeSetPlayMode(handle: Long, playing: Boolean): Boolean

    @JvmStatic
    external fun nativePickEntityAtScreen(handle: Long, screenX: Float, screenY: Float): String

    @JvmStatic
    external fun nativeSelectEntity(handle: Long, entityId: String)

    @JvmStatic
    external fun nativeDragSelectedEntity(handle: Long, dxPx: Float, dyPx: Float): Boolean

    @JvmStatic
    external fun nativeCommitEntityDrag(handle: Long)

    @JvmStatic
    external fun nativeSetGridSnap(handle: Long, gridPx: Float)

    @JvmStatic
    external fun nativeCreateEntity(
        handle: Long,
        name: String,
        worldX: Float,
        worldY: Float,
        spriteAsset: String,
    ): String

    @JvmStatic
    external fun nativeDuplicateEntity(handle: Long, entityId: String): String

    @JvmStatic
    external fun nativeDeleteEntity(handle: Long, entityId: String): Boolean

    @JvmStatic
    external fun nativeUpdateEntityJson(
        handle: Long,
        entityId: String,
        patchJson: String,
    ): String

    @JvmStatic
    external fun nativeUndo(handle: Long): Boolean

    @JvmStatic
    external fun nativeRedo(handle: Long): Boolean

    @JvmStatic
    external fun nativeGetEditorStateJson(handle: Long): String

    @JvmStatic
    external fun nativeGetEntityDetailJson(handle: Long, entityId: String): String

    @JvmStatic
    external fun nativeGetProjectAssetsJson(handle: Long): String

    @JvmStatic
    external fun nativeImportAssetBytes(
        handle: Long,
        path: String,
        bytes: ByteArray,
    ): String

    @JvmStatic
    external fun nativeRemoveAsset(handle: Long, path: String): String

    @JvmStatic
    external fun nativeGetAssetBytes(handle: Long, path: String): ByteArray?

    @JvmStatic
    external fun nativeUpdateScriptSource(
        handle: Long,
        path: String,
        source: String,
    ): String

    @JvmStatic
    external fun nativeExportProjectBytes(handle: Long): ByteArray?

    @JvmStatic
    external fun nativeGetScriptLogsJson(handle: Long): String

    @JvmStatic
    external fun nativeRunProjectTestsJson(handle: Long, filter: String): String
    external fun nativeGetStatsJson(handle: Long): String
}

/**
 * Safe lifecycle wrapper around a native RGE engine handle.
 */
class RgeEngineController : AutoCloseable {
    @Volatile
    private var handle: Long = RgeNativeBridge.nativeCreateEngine()

    fun loadProjectBytes(rgeBytes: ByteArray): String {
        val h = handle
        if (h == 0L) return """{"ok":false,"error":"engine closed"}"""
        return RgeNativeBridge.nativeLoadProjectBytes(h, rgeBytes)
    }

    fun onSurfaceCreated(surface: Surface, width: Int, height: Int): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeOnSurfaceCreated(h, surface, width, height)
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeOnSurfaceChanged(h, width, height)
    }

    fun onSurfaceDestroyed() {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeOnSurfaceDestroyed(h)
    }

    fun tickAndRender(dtSeconds: Float): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeTickAndRender(h, dtSeconds)
    }

    fun panCamera(dxPx: Float, dyPx: Float) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativePanCamera(h, dxPx, dyPx)
    }

    fun zoomCamera(factor: Float) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeZoomCamera(h, factor)
    }

    fun resetCamera() {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeResetCamera(h)
    }

    fun setPhysicsDebug(enabled: Boolean) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeSetPhysicsDebug(h, enabled)
    }

    fun setInputAction(action: String, pressed: Boolean) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeSetInputAction(h, action, pressed)
    }

    fun setPointerScreen(screenX: Float, screenY: Float) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeSetPointerScreen(h, screenX, screenY)
    }

    fun setPlayMode(playing: Boolean): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeSetPlayMode(h, playing)
    }

    fun pickEntityAtScreen(screenX: Float, screenY: Float): String {
        val h = handle
        if (h == 0L) return ""
        return RgeNativeBridge.nativePickEntityAtScreen(h, screenX, screenY)
    }

    fun selectEntity(entityId: String) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeSelectEntity(h, entityId)
    }

    fun dragSelectedEntity(dxPx: Float, dyPx: Float): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeDragSelectedEntity(h, dxPx, dyPx)
    }

    fun commitEntityDrag() {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeCommitEntityDrag(h)
    }

    fun setGridSnap(gridPx: Float) {
        val h = handle
        if (h != 0L) RgeNativeBridge.nativeSetGridSnap(h, gridPx)
    }

    fun createEntity(
        name: String,
        worldX: Float,
        worldY: Float,
        spriteAsset: String = "",
    ): String {
        val h = handle
        if (h == 0L) return ""
        return RgeNativeBridge.nativeCreateEntity(h, name, worldX, worldY, spriteAsset)
    }

    fun duplicateEntity(entityId: String): String {
        val h = handle
        if (h == 0L) return ""
        return RgeNativeBridge.nativeDuplicateEntity(h, entityId)
    }

    fun deleteEntity(entityId: String): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeDeleteEntity(h, entityId)
    }

    fun updateEntityJson(entityId: String, patchJson: String): String {
        val h = handle
        if (h == 0L) return """{"ok":false,"error":"engine closed"}"""
        return RgeNativeBridge.nativeUpdateEntityJson(h, entityId, patchJson)
    }

    fun undo(): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeUndo(h)
    }

    fun redo(): Boolean {
        val h = handle
        if (h == 0L) return false
        return RgeNativeBridge.nativeRedo(h)
    }

    fun getEditorStateJson(): String {
        val h = handle
        if (h == 0L) return "{}"
        return RgeNativeBridge.nativeGetEditorStateJson(h)
    }

    fun getEntityDetailJson(entityId: String): String {
        val h = handle
        if (h == 0L) return "null"
        return RgeNativeBridge.nativeGetEntityDetailJson(h, entityId)
    }

    fun getProjectAssetsJson(): String {
        val h = handle
        if (h == 0L) return """{"assets":[],"scripts":[],"scenes":[]}"""
        return RgeNativeBridge.nativeGetProjectAssetsJson(h)
    }

    fun importAssetBytes(path: String, bytes: ByteArray): String {
        val h = handle
        if (h == 0L) return """{"ok":false,"error":"engine closed"}"""
        return RgeNativeBridge.nativeImportAssetBytes(h, path, bytes)
    }

    fun removeAsset(path: String): String {
        val h = handle
        if (h == 0L) return """{"ok":false,"error":"engine closed"}"""
        return RgeNativeBridge.nativeRemoveAsset(h, path)
    }

    fun getAssetBytes(path: String): ByteArray? {
        val h = handle
        if (h == 0L) return null
        return RgeNativeBridge.nativeGetAssetBytes(h, path)
    }

    fun updateScriptSource(path: String, source: String): String {
        val h = handle
        if (h == 0L) return """{"ok":false,"error":"engine closed"}"""
        return RgeNativeBridge.nativeUpdateScriptSource(h, path, source)
    }

    fun exportProjectBytes(): ByteArray? {
        val h = handle
        if (h == 0L) return null
        return RgeNativeBridge.nativeExportProjectBytes(h)
    }

    fun getScriptLogsJson(): String {
        val h = handle
        if (h == 0L) return """{"logs":[],"errors":[]}"""
        return RgeNativeBridge.nativeGetScriptLogsJson(h)
    }

    fun runProjectTestsJson(filter: String = ""): String {
        val h = handle
        if (h == 0L) return """{"status":"error","total":0,"passed":0,"failed":0,"errored":1,"duration_ms":0,"results":[]}"""
        return RgeNativeBridge.nativeRunProjectTestsJson(h, filter)
    }

    fun getStatsJson(): String {
        val h = handle
        if (h == 0L) return "{}"
        return RgeNativeBridge.nativeGetStatsJson(h)
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) {
            RgeNativeBridge.nativeDestroyEngine(h)
        }
    }
}
