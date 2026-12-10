package com.rge.bridge

import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Jetpack Compose viewport hosting a native Rust `wgpu` SurfaceView with
 * synchronous surface teardown, 60 FPS Choreographer loop, and pan/zoom touch gestures.
 */
@Composable
fun RgeViewport(
    controller: RgeEngineController,
    modifier: Modifier = Modifier,
    onStatsUpdated: ((fps: Int, statsJson: String) -> Unit)? = null,
) {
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
                detectTransformGestures { _, pan, zoom, _ ->
                    if (pan.x != 0f || pan.y != 0f) {
                        controller.panCamera(pan.x, pan.y)
                    }
                    if (zoom != 1f) {
                        controller.zoomCamera(zoom)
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
