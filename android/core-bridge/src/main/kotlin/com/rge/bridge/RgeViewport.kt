package com.rge.bridge

import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Touch interaction mode for the native RGE viewport.
 */
enum class ViewportInteractionMode {
    /** Single-finger tap picks an entity; single-finger drag moves it; two-finger pans/zooms. */
    SELECT_AND_MOVE,

    /** Single or multi-finger drag pans the camera; pinch zooms. */
    PAN_AND_ZOOM,

    /** Live Play mode: forwards pointer coordinates to Rhai scripts. */
    PLAY_MODE,
}

/**
 * Jetpack Compose viewport hosting a native Rust `wgpu` SurfaceView with
 * synchronous surface teardown, 60 FPS Choreographer loop, and mode-aware touch gizmos.
 */
@Composable
fun RgeViewport(
    controller: RgeEngineController,
    modifier: Modifier = Modifier,
    interactionMode: ViewportInteractionMode = ViewportInteractionMode.SELECT_AND_MOVE,
    onStatsUpdated: ((fps: Int, statsJson: String) -> Unit)? = null,
    onEditorChanged: (() -> Unit)? = null,
) {
    val currentMode by rememberUpdatedState(interactionMode)
    val currentOnEditorChanged by rememberUpdatedState(onEditorChanged)

    val frameLoop = remember(controller) {
        object : Choreographer.FrameCallback {
            var running: Boolean = false
            var lastFrameNanos: Long = 0L
            var frameCounter: Int = 0
            var fpsWindowStartNanos: Long = 0L

            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return

                val dt = if (lastFrameNanos == 0L) {
                    1f / 60f
                } else {
                    ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat()
                        .coerceIn(0.0001f, 0.1f)
                }
                lastFrameNanos = frameTimeNanos

                controller.tickAndRender(dt)

                frameCounter++
                if (fpsWindowStartNanos == 0L) {
                    fpsWindowStartNanos = frameTimeNanos
                } else if (frameTimeNanos - fpsWindowStartNanos >= 500_000_000L) {
                    val elapsedSec = (frameTimeNanos - fpsWindowStartNanos) / 1_000_000_000.0
                    val fps = (frameCounter / elapsedSec).toInt()
                    onStatsUpdated?.invoke(fps, controller.getStatsJson())
                    frameCounter = 0
                    fpsWindowStartNanos = frameTimeNanos
                }

                Choreographer.getInstance().postFrameCallback(this)
            }

            fun start() {
                if (!running) {
                    running = true
                    lastFrameNanos = 0L
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }

            fun stop() {
                running = false
                Choreographer.getInstance().removeFrameCallback(this)
            }
        }
    }

    DisposableEffect(controller) {
        onDispose {
            frameLoop.stop()
            controller.onSurfaceDestroyed()
        }
    }

    AndroidView(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(controller) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var draggedEntity = false
                    var pickedOnDown = false

                    when (currentMode) {
                        ViewportInteractionMode.SELECT_AND_MOVE -> {
                            val picked = controller.pickEntityAtScreen(down.position.x, down.position.y)
                            pickedOnDown = picked.isNotEmpty()
                            currentOnEditorChanged?.invoke()
                        }
                        ViewportInteractionMode.PLAY_MODE -> {
                            controller.setPointerScreen(down.position.x, down.position.y)
                        }
                        ViewportInteractionMode.PAN_AND_ZOOM -> Unit
                    }

                    do {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        if (pressedChanges.isEmpty()) break

                        when (currentMode) {
                            ViewportInteractionMode.SELECT_AND_MOVE -> {
                                if (pressedChanges.size >= 2) {
                                    if (draggedEntity) {
                                        controller.commitEntityDrag()
                                        draggedEntity = false
                                    }
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    if (pan.x != 0f || pan.y != 0f) {
                                        controller.panCamera(pan.x, pan.y)
                                    }
                                    if (zoom != 1f) {
                                        controller.zoomCamera(zoom)
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else {
                                    val change = pressedChanges.first()
                                    val delta = change.position - change.previousPosition
                                    if (delta.x != 0f || delta.y != 0f) {
                                        if (pickedOnDown) {
                                            if (controller.dragSelectedEntity(delta.x, delta.y)) {
                                                draggedEntity = true
                                            }
                                        } else {
                                            controller.panCamera(delta.x, delta.y)
                                        }
                                        change.consume()
                                    }
                                }
                            }
                            ViewportInteractionMode.PAN_AND_ZOOM -> {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (pan.x != 0f || pan.y != 0f) {
                                    controller.panCamera(pan.x, pan.y)
                                }
                                if (zoom != 1f) {
                                    controller.zoomCamera(zoom)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            ViewportInteractionMode.PLAY_MODE -> {
                                val first = pressedChanges.first()
                                controller.setPointerScreen(first.position.x, first.position.y)
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (draggedEntity) {
                        controller.commitEntityDrag()
                        currentOnEditorChanged?.invoke()
                    }
                }
            },
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        val rect = holder.surfaceFrame
                        val w = rect.width().coerceAtLeast(1)
                        val h = rect.height().coerceAtLeast(1)
                        controller.onSurfaceCreated(holder.surface, w, h)
                        frameLoop.start()
                    }

                    override fun surfaceChanged(
                        holder: SurfaceHolder,
                        format: Int,
                        width: Int,
                        height: Int,
                    ) {
                        controller.onSurfaceChanged(
                            width.coerceAtLeast(1),
                            height.coerceAtLeast(1),
                        )
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        frameLoop.stop()
                        // Synchronous Rust teardown barrier before Android releases ANativeWindow.
                        controller.onSurfaceDestroyed()
                    }
                })
            }
        },
    )
}
