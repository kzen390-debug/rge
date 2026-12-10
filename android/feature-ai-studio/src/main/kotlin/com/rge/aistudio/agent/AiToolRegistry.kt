package com.rge.aistudio.agent

import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.AiToolDefinition
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class ToolPermission {
    READ,
    WRITE_STAGED,
    RUNTIME,
}

data class RegisteredAiTool(
    val name: String,
    val permission: ToolPermission,
    val description: String,
    val requiresExplicitConfirmation: Boolean = false,
    val requiredArgs: Set<String> = emptySet(),
    val pathArgs: Set<String> = emptySet(),
    val parametersSchema: JsonObject,
) {
    fun toDefinition(): AiToolDefinition = AiToolDefinition(
        name = name,
        description = description,
        parametersSchema = parametersSchema,
    )
}

sealed interface ToolValidationResult {
    data class Valid(
        val tool: RegisteredAiTool,
        val arguments: JsonObject,
    ) : ToolValidationResult

    data class Rejected(
        val reason: String,
        val isSecurityBlock: Boolean = false,
    ) : ToolValidationResult
}

/**
 * Statically registered, mode-gated, JSON-validated tool registry implementing
 * `docs/AI_AGENT_TOOLS.md` and `docs/SECURITY_MODEL.md`.
 *
 * Arbitrary shell execution and unrestricted filesystem access are strictly prohibited;
 * any unregistered tool name or path traversal attempt is rejected in compiled Kotlin code.
 */
object AiToolRegistry {

    private val json = Json { ignoreUnknownKeys = true }

    private val allowedPathPrefixes = listOf(
        "scripts/",
        "scenes/",
        "assets/",
        "tests/",
        "project.rge.json",
    )

    val allTools: List<RegisteredAiTool> = listOf(
        // --- Read-Only Tools (11) ---
        tool(
            name = "inspect_project",
            permission = ToolPermission.READ,
            description = "Inspect the active .rge project summary, active scene, and entity list.",
        ),
        tool(
            name = "list_scenes",
            permission = ToolPermission.READ,
            description = "List all scene files registered in the current .rge project.",
        ),
        tool(
            name = "inspect_scene",
            permission = ToolPermission.READ,
            description = "Inspect entities and settings in the active scene.",
            properties = mapOf("scene_path" to "string"),
            pathArgs = setOf("scene_path"),
        ),
        tool(
            name = "inspect_entity",
            permission = ToolPermission.READ,
            description = "Inspect full transform, sprite, physics, and script components of an entity.",
            properties = mapOf("entity_id" to "string"),
            requiredArgs = setOf("entity_id"),
        ),
        tool(
            name = "list_assets",
            permission = ToolPermission.READ,
            description = "List all sprite, audio, and script assets in the project.",
        ),
        tool(
            name = "read_script",
            permission = ToolPermission.READ,
            description = "Read the Rhai source code of a project script.",
            properties = mapOf("path" to "string"),
            requiredArgs = setOf("path"),
            pathArgs = setOf("path"),
        ),
        tool(
            name = "read_project_file",
            permission = ToolPermission.READ,
            description = "Read a text/JSON file inside the project sandbox.",
            properties = mapOf("path" to "string"),
            requiredArgs = setOf("path"),
            pathArgs = setOf("path"),
        ),
        tool(
            name = "get_engine_api_docs",
            permission = ToolPermission.READ,
            description = "Return the RGE Rhai scripting hooks and deterministic engine API reference.",
        ),
        tool(
            name = "get_runtime_logs",
            permission = ToolPermission.READ,
            description = "Read recent Rhai script print logs and runtime errors.",
        ),
        tool(
            name = "get_test_results",
            permission = ToolPermission.READ,
            description = "Read the latest deterministic .rgetest.json test results.",
        ),
        tool(
            name = "capture_game_frame",
            permission = ToolPermission.READ,
            description = "Inspect current engine frame statistics and viewport telemetry.",
        ),

        // --- Staged Modification Tools (8) ---
        tool(
            name = "create_entity",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage creating a new 2D entity in the active scene.",
            properties = mapOf(
                "name" to "string",
                "x" to "number",
                "y" to "number",
                "sprite_asset" to "string",
            ),
            requiredArgs = setOf("name"),
            pathArgs = setOf("sprite_asset"),
        ),
        tool(
            name = "update_entity",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage patching an existing entity's transform, sprite, physics, or script fields.",
            properties = mapOf(
                "entity_id" to "string",
                "patch" to "object",
            ),
            requiredArgs = setOf("entity_id", "patch"),
        ),
        tool(
            name = "delete_entity",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage deleting an entity from the active scene (requires explicit destructive confirmation).",
            requiresExplicitConfirmation = true,
            properties = mapOf("entity_id" to "string"),
            requiredArgs = setOf("entity_id"),
        ),
        tool(
            name = "create_script",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage creating a new sandboxed Rhai script under scripts/.",
            properties = mapOf(
                "path" to "string",
                "source" to "string",
            ),
            requiredArgs = setOf("path", "source"),
            pathArgs = setOf("path"),
        ),
        tool(
            name = "update_script",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage updating an existing sandboxed Rhai script under scripts/.",
            properties = mapOf(
                "path" to "string",
                "source" to "string",
            ),
            requiredArgs = setOf("path", "source"),
            pathArgs = setOf("path"),
        ),
        tool(
            name = "attach_script",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage attaching a Rhai script path to an existing entity.",
            properties = mapOf(
                "entity_id" to "string",
                "script_path" to "string",
            ),
            requiredArgs = setOf("entity_id", "script_path"),
            pathArgs = setOf("script_path"),
        ),
        tool(
            name = "add_asset_reference",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage binding an existing sprite asset path to an entity.",
            properties = mapOf(
                "entity_id" to "string",
                "asset_path" to "string",
            ),
            requiredArgs = setOf("entity_id", "asset_path"),
            pathArgs = setOf("asset_path"),
        ),
        tool(
            name = "update_scene_settings",
            permission = ToolPermission.WRITE_STAGED,
            description = "Stage updating scene-level settings such as gravity or background color.",
            properties = mapOf("settings" to "object"),
            requiredArgs = setOf("settings"),
        ),

        // --- Runtime & Testing Tools (11) ---
        tool(
            name = "validate_project",
            permission = ToolPermission.RUNTIME,
            description = "Validate the loaded .rge project schema and references.",
        ),
        tool(
            name = "compile_scripts",
            permission = ToolPermission.RUNTIME,
            description = "Compile all Rhai scripts and report syntax/sandbox errors.",
        ),
        tool(
            name = "start_preview",
            permission = ToolPermission.RUNTIME,
            description = "Start live play-mode preview in the engine.",
        ),
        tool(
            name = "stop_preview",
            permission = ToolPermission.RUNTIME,
            description = "Stop live play-mode preview and restore the authored scene.",
        ),
        tool(
            name = "reset_scene",
            permission = ToolPermission.RUNTIME,
            description = "Reset the active scene simulation to its authored state.",
        ),
        tool(
            name = "simulate_input",
            permission = ToolPermission.RUNTIME,
            description = "Simulate a named virtual input action during preview/testing.",
            properties = mapOf("action" to "string", "pressed" to "boolean"),
            requiredArgs = setOf("action", "pressed"),
        ),
        tool(
            name = "advance_simulation",
            permission = ToolPermission.RUNTIME,
            description = "Advance deterministic simulation by a bounded number of fixed frames.",
            properties = mapOf("frames" to "integer"),
            requiredArgs = setOf("frames"),
        ),
        tool(
            name = "assert_entity_state",
            permission = ToolPermission.RUNTIME,
            description = "Run deterministic tests asserting entity state.",
            properties = mapOf("entity_id" to "string"),
            requiredArgs = setOf("entity_id"),
        ),
        tool(
            name = "assert_collision",
            permission = ToolPermission.RUNTIME,
            description = "Run deterministic tests asserting a collision between two entities.",
            properties = mapOf("entity_a" to "string", "entity_b" to "string"),
            requiredArgs = setOf("entity_a", "entity_b"),
        ),
        tool(
            name = "capture_frame",
            permission = ToolPermission.RUNTIME,
            description = "Capture frame telemetry for deterministic visual verification.",
        ),
        tool(
            name = "collect_runtime_logs",
            permission = ToolPermission.RUNTIME,
            description = "Collect runtime script logs and physics diagnostics.",
        ),
    )

    private val toolsByName: Map<String, RegisteredAiTool> = allTools.associateBy { it.name }

    fun find(name: String): RegisteredAiTool? = toolsByName[name]

    fun allowedPermissions(mode: AiStudioMode): Set<ToolPermission> = when (mode) {
        AiStudioMode.ASK, AiStudioMode.PLAN -> setOf(ToolPermission.READ)
        AiStudioMode.BUILD -> setOf(ToolPermission.READ, ToolPermission.WRITE_STAGED, ToolPermission.RUNTIME)
        AiStudioMode.TEST -> setOf(ToolPermission.READ, ToolPermission.RUNTIME)
    }

    fun toolsForMode(mode: AiStudioMode): List<AiToolDefinition> {
        val perms = allowedPermissions(mode)
        return allTools.filter { it.permission in perms }.map { it.toDefinition() }
    }

    fun validateInvocation(mode: AiStudioMode, call: AiToolCall): ToolValidationResult {
        val registered = toolsByName[call.name]
            ?: return ToolValidationResult.Rejected(
                reason = "Blocked unregistered tool '${call.name}'. Only statically registered RGE tools are permitted.",
                isSecurityBlock = true,
            )

        val allowed = allowedPermissions(mode)
        if (registered.permission !in allowed) {
            return ToolValidationResult.Rejected(
                reason = "Tool '${registered.name}' (${registered.permission}) is blocked in ${mode.displayName} mode (${mode.permissionBadge}).",
                isSecurityBlock = true,
            )
        }

        val parsed = runCatching {
            val raw = call.argumentsJson.trim().ifEmpty { "{}" }
            json.parseToJsonElement(raw) as? JsonObject
        }.getOrNull() ?: return ToolValidationResult.Rejected(
            reason = "Tool '${registered.name}' arguments must be a valid JSON object.",
            isSecurityBlock = false,
        )

        for (req in registered.requiredArgs) {
            val elem = parsed[req]
            if (elem == null) {
                return ToolValidationResult.Rejected(
                    reason = "Tool '${registered.name}' is missing required argument '$req'.",
                )
            }
            if (elem is JsonPrimitive && elem.isString && elem.contentOrNull.isNullOrBlank()) {
                return ToolValidationResult.Rejected(
                    reason = "Tool '${registered.name}' required string argument '$req' cannot be blank.",
                )
            }
        }

        for (pathArg in registered.pathArgs) {
            val rawPath = parsed[pathArg]?.jsonPrimitive?.contentOrNull
            if (!rawPath.isNullOrEmpty() && !isSafeProjectPath(rawPath)) {
                return ToolValidationResult.Rejected(
                    reason = "Blocked unsafe path '$rawPath' in '${registered.name}.$pathArg'. Path must stay inside project sandbox directories.",
                    isSecurityBlock = true,
                )
            }
        }

        return ToolValidationResult.Valid(tool = registered, arguments = parsed)
    }

    /**
     * Rejects absolute paths, path traversal (`..`), backslashes, null bytes, and paths
     * outside the `.rge` project sandbox directories.
     */
    fun isSafeProjectPath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) return false
        if (trimmed.contains("..") || trimmed.contains("\\") || trimmed.contains('\u0000')) return false
        if (trimmed.contains(":")) return false
        return allowedPathPrefixes.any { prefix ->
            trimmed == prefix || trimmed.startsWith(prefix)
        }
    }

    private fun tool(
        name: String,
        permission: ToolPermission,
        description: String,
        requiresExplicitConfirmation: Boolean = false,
        properties: Map<String, String> = emptyMap(),
        requiredArgs: Set<String> = emptySet(),
        pathArgs: Set<String> = emptySet(),
    ): RegisteredAiTool {
        val schema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    for ((propName, propType) in properties) {
                        put(
                            propName,
                            buildJsonObject {
                                put("type", propType)
                            },
                        )
                    }
                },
            )
            if (requiredArgs.isNotEmpty()) {
                put(
                    "required",
                    buildJsonArray {
                        for (req in requiredArgs) {
                            add(JsonPrimitive(req))
                        }
                    },
                )
            }
        }
        return RegisteredAiTool(
            name = name,
            permission = permission,
            description = description,
            requiresExplicitConfirmation = requiresExplicitConfirmation,
            requiredArgs = requiredArgs,
            pathArgs = pathArgs,
            parametersSchema = schema,
        )
    }
}
