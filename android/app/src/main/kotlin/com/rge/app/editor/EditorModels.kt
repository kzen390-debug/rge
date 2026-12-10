package com.rge.app.editor

import org.json.JSONArray
import org.json.JSONObject

enum class EditorTab(val label: String) {
    SCENE("Scene"),
    INSPECTOR("Inspector"),
    ASSETS("Assets"),
    SCRIPTS("Script"),
    CONSOLE("Console"),
}

enum class EditorTool(val label: String) {
    SELECT_MOVE("Move"),
    PAN_ZOOM("Pan"),
}

data class SpriteTintPreset(
    val label: String,
    val rgba: List<Float>,
)

val DEFAULT_TINT_PRESETS = listOf(
    SpriteTintPreset("Normal", listOf(1f, 1f, 1f, 1f)),
    SpriteTintPreset("Ghost 50%", listOf(1f, 1f, 1f, 0.5f)),
    SpriteTintPreset("Cyan Glow", listOf(0.35f, 0.90f, 1f, 0.78f)),
    SpriteTintPreset("Gold Aura", listOf(1f, 0.84f, 0.30f, 0.78f)),
    SpriteTintPreset("Shadow", listOf(0.18f, 0.22f, 0.32f, 0.65f)),
    SpriteTintPreset("Crimson", listOf(1f, 0.32f, 0.38f, 0.85f)),
)

data class EntityRow(
    val id: String,
    val name: String,
    val parentId: String?,
    val active: Boolean,
    val x: Float,
    val y: Float,
    val zIndex: Int,
    val hasSprite: Boolean,
    val hasPhysics: Boolean,
    val scriptCount: Int,
)

data class EditorSnapshot(
    val projectName: String = "RGE",
    val activeScenePath: String = "",
    val activeSceneName: String = "",
    val playMode: Boolean = false,
    val selectedEntityId: String? = null,
    val gridSnapPx: Float = 0f,
    val dirty: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoLabel: String? = null,
    val redoLabel: String? = null,
    val entities: List<EntityRow> = emptyList(),
)

data class EntityDetail(
    val id: String,
    val name: String,
    val parentId: String?,
    val active: Boolean,
    val x: Float,
    val y: Float,
    val rotationDeg: Float,
    val scaleX: Float,
    val scaleY: Float,
    val spriteAsset: String?,
    val spriteWidth: Float,
    val spriteHeight: Float,
    val spriteTint: List<Float>,
    val spriteZIndex: Int,
    val spriteFlipX: Boolean,
    val spriteFlipY: Boolean,
    val spriteAnimClip: String?,
    val spriteAnimFps: Int,
    val spriteAnimFrames: Int,
    val spriteAnimLoop: Boolean,
    val physicsBodyType: String?,
    val physicsFixedRotation: Boolean,
    val physicsGravityScale: Float,
    val physicsIsSensor: Boolean,
    val attachedScripts: List<String>,
)

data class AssetEntry(
    val path: String,
    val kind: String,
    val sizeBytes: Int,
)

data class ScriptEntry(
    val path: String,
    val source: String,
)

data class ProjectAssetsSnapshot(
    val assets: List<AssetEntry> = emptyList(),
    val scripts: List<ScriptEntry> = emptyList(),
    val scenes: List<String> = emptyList(),
)

data class ConsoleSnapshot(
    val logs: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
)

object EditorJsonParser {
    fun parseEditorSnapshot(raw: String): EditorSnapshot {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return EditorSnapshot()
        val entitiesJson = obj.optJSONArray("entities") ?: JSONArray()
        val entities = buildList {
            for (i in 0 until entitiesJson.length()) {
                val e = entitiesJson.optJSONObject(i) ?: continue
                val pos = e.optJSONArray("position")
                add(
                    EntityRow(
                        id = e.optString("id"),
                        name = e.optString("name"),
                        parentId = e.optString("parent_id").takeIf { it.isNotEmpty() && it != "null" },
                        active = e.optBoolean("active", true),
                        x = pos?.optDouble(0, 0.0)?.toFloat() ?: 0f,
                        y = pos?.optDouble(1, 0.0)?.toFloat() ?: 0f,
                        zIndex = e.optInt("z_index", 0),
                        hasSprite = e.optBoolean("has_sprite", false),
                        hasPhysics = e.optBoolean("has_physics", false),
                        scriptCount = e.optInt("script_count", 0),
                    ),
                )
            }
        }
        return EditorSnapshot(
            projectName = obj.optString("project_name", "RGE"),
            activeScenePath = obj.optString("active_scene_path", ""),
            activeSceneName = obj.optString("active_scene_name", ""),
            playMode = obj.optBoolean("play_mode", false),
            selectedEntityId = obj.optString("selected_entity_id")
                .takeIf { it.isNotEmpty() && it != "null" },
            gridSnapPx = obj.optDouble("grid_snap_px", 0.0).toFloat(),
            dirty = obj.optBoolean("dirty", false),
            canUndo = obj.optBoolean("can_undo", false),
            canRedo = obj.optBoolean("can_redo", false),
            undoLabel = obj.optString("undo_label").takeIf { it.isNotEmpty() && it != "null" },
            redoLabel = obj.optString("redo_label").takeIf { it.isNotEmpty() && it != "null" },
            entities = entities,
        )
    }

    fun parseEntityDetail(raw: String): EntityDetail? {
        if (raw.isBlank() || raw == "null") return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val transform = obj.optJSONObject("transform")
        val pos = transform?.optJSONArray("position")
        val scale = transform?.optJSONArray("scale")
        val sprite = obj.optJSONObject("sprite")
        val spriteSize = sprite?.optJSONArray("size")
        val tintArr = sprite?.optJSONArray("tint")
        val tint = if (tintArr != null && tintArr.length() == 4) {
            listOf(
                tintArr.optDouble(0, 1.0).toFloat(),
                tintArr.optDouble(1, 1.0).toFloat(),
                tintArr.optDouble(2, 1.0).toFloat(),
                tintArr.optDouble(3, 1.0).toFloat(),
            )
        } else {
            listOf(1f, 1f, 1f, 1f)
        }
        val anim = sprite?.optJSONObject("animation")
        val physics = obj.optJSONObject("physics")
        val collider = physics?.optJSONObject("collider")
        val scriptsArr = obj.optJSONArray("scripts") ?: JSONArray()
        val scripts = buildList {
            for (i in 0 until scriptsArr.length()) {
                val s = scriptsArr.optJSONObject(i) ?: continue
                val p = s.optString("path")
                if (p.isNotEmpty()) add(p)
            }
        }

        return EntityDetail(
            id = obj.optString("id"),
            name = obj.optString("name"),
            parentId = obj.optString("parent_id").takeIf { it.isNotEmpty() && it != "null" },
            active = obj.optBoolean("active", true),
            x = pos?.optDouble(0, 0.0)?.toFloat() ?: 0f,
            y = pos?.optDouble(1, 0.0)?.toFloat() ?: 0f,
            rotationDeg = transform?.optDouble("rotation_deg", 0.0)?.toFloat() ?: 0f,
            scaleX = scale?.optDouble(0, 1.0)?.toFloat() ?: 1f,
            scaleY = scale?.optDouble(1, 1.0)?.toFloat() ?: 1f,
            spriteAsset = sprite?.optString("asset_path")?.takeIf { it.isNotEmpty() },
            spriteWidth = spriteSize?.optDouble(0, 48.0)?.toFloat() ?: 48f,
            spriteHeight = spriteSize?.optDouble(1, 48.0)?.toFloat() ?: 48f,
            spriteTint = tint,
            spriteZIndex = sprite?.optInt("z_index", 0) ?: 0,
            spriteFlipX = sprite?.optBoolean("flip_x", false) ?: false,
            spriteFlipY = sprite?.optBoolean("flip_y", false) ?: false,
            spriteAnimClip = anim?.optString("clip")?.takeIf { it.isNotEmpty() },
            spriteAnimFps = anim?.optInt("fps", 8) ?: 8,
            spriteAnimFrames = anim?.optInt("frames", 4) ?: 4,
            spriteAnimLoop = anim?.optBoolean("loop", true) ?: true,
            physicsBodyType = physics?.optString("body_type")?.takeIf { it.isNotEmpty() },
            physicsFixedRotation = physics?.optBoolean("fixed_rotation", true) ?: true,
            physicsGravityScale = physics?.optDouble("gravity_scale", 1.0)?.toFloat() ?: 1f,
            physicsIsSensor = collider?.optBoolean("is_sensor", false) ?: false,
            attachedScripts = scripts,
        )
    }

    fun parseProjectAssets(raw: String): ProjectAssetsSnapshot {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return ProjectAssetsSnapshot()
        val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
        val assets = buildList {
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(i) ?: continue
                add(
                    AssetEntry(
                        path = a.optString("path"),
                        kind = a.optString("kind", "sprite"),
                        sizeBytes = a.optInt("size_bytes", 0),
                    ),
                )
            }
        }
        val scriptsArr = obj.optJSONArray("scripts") ?: JSONArray()
        val scripts = buildList {
            for (i in 0 until scriptsArr.length()) {
                val s = scriptsArr.optJSONObject(i) ?: continue
                add(
                    ScriptEntry(
                        path = s.optString("path"),
                        source = s.optString("source"),
                    ),
                )
            }
        }
        val scenesArr = obj.optJSONArray("scenes") ?: JSONArray()
        val scenes = buildList {
            for (i in 0 until scenesArr.length()) {
                val sc = scenesArr.optString(i)
                if (sc.isNotEmpty()) add(sc)
            }
        }
        return ProjectAssetsSnapshot(assets = assets, scripts = scripts, scenes = scenes)
    }

    fun parseConsole(raw: String): ConsoleSnapshot {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return ConsoleSnapshot()
        val logsArr = obj.optJSONArray("logs") ?: JSONArray()
        val logs = buildList {
            for (i in 0 until logsArr.length()) {
                add(logsArr.optString(i))
            }
        }
        val errorsArr = obj.optJSONArray("errors") ?: JSONArray()
        val errors = buildList {
            for (i in 0 until errorsArr.length()) {
                val errObj = errorsArr.optJSONObject(i)
                if (errObj != null) {
                    val path = errObj.optString("script_path")
                    val hook = errObj.optString("hook")
                    val msg = errObj.optString("message")
                    add("[$path::$hook] $msg")
                } else {
                    add(errorsArr.optString(i))
                }
            }
        }
        return ConsoleSnapshot(logs = logs, errors = errors)
    }
}
