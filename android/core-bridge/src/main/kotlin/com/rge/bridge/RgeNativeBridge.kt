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
    external fun nativeGetScriptLogsJson(handle: Long): String

    @JvmStatic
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

    fun getScriptLogsJson(): String {
        val h = handle
        if (h == 0L) return """{"logs":[],"errors":[]}"""
        return RgeNativeBridge.nativeGetScriptLogsJson(h)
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
