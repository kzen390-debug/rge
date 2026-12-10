package com.rge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.rge.bridge.RgeEngineController
import com.rge.bridge.RgeViewport
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    RgeViewportShell()
                }
            }
        }
    }
}

@Composable
private fun RgeViewportShell() {
    val context = LocalContext.current
    val controller = remember {
        RgeEngineController().apply {
            val bytes = context.assets.open("minimal.rge").use { it.readBytes() }
            loadProjectBytes(bytes)
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.close()
        }
    }

    var fps by remember { mutableIntStateOf(0) }
    var backend by remember { mutableStateOf("Initializing") }
    var spriteCount by remember { mutableIntStateOf(0) }
    var bodyCount by remember { mutableIntStateOf(0) }
    var scriptCount by remember { mutableIntStateOf(0) }
    var projectName by remember { mutableStateOf("RGE") }
    var showColliders by remember { mutableStateOf(false) }
    var showVirtualPad by remember { mutableStateOf(true) }

    Box(modifier = Modifier.fillMaxSize()) {
        RgeViewport(
            controller = controller,
            modifier = Modifier.fillMaxSize(),
            onStatsUpdated = { currentFps, statsJson ->
                fps = currentFps
                runCatching {
                    val obj = JSONObject(statsJson)
                    backend = obj.optString("backend", backend)
                    spriteCount = obj.optInt("active_sprite_count", spriteCount)
                    bodyCount = obj.optInt("physics_body_count", bodyCount)
                    scriptCount = obj.optInt("script_count", scriptCount)
                    projectName = obj.optString("project_name", projectName)
                }
            },
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp)
                .background(Color(0xAA0F172A), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$projectName  •  $backend  •  $fps FPS  •  $spriteCount sprites  •  $bodyCount bodies  •  $scriptCount scripts",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
            )
            OutlinedButton(onClick = {
                showColliders = !showColliders
                controller.setPhysicsDebug(showColliders)
            }) {
                Text(if (showColliders) "Colliders: ON" else "Colliders: OFF")
            }
            OutlinedButton(onClick = { showVirtualPad = !showVirtualPad }) {
                Text(if (showVirtualPad) "Pad: ON" else "Pad: OFF")
            }
            Button(onClick = { controller.resetCamera() }) {
                Text("Reset View")
            }
        }

        if (showVirtualPad) {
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
