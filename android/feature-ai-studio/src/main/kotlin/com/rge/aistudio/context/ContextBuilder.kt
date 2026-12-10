package com.rge.aistudio.context

import com.rge.ai.policy.AiMessage
import com.rge.ai.policy.AiMessageRole
import com.rge.aistudio.data.AiMessageEntity
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Builds compact, token-budgeted prompts for free-tier cloud models and local Ollama models.
 * Automatically scrubs secrets via [SecretRedactor] and trims conversation history cleanly.
 */
object ContextBuilder {

    const val DEFAULT_MAX_SYSTEM_CHARS: Int = 6_000
    const val DEFAULT_MAX_HISTORY_CHARS: Int = 8_000
    const val DEFAULT_MAX_HISTORY_MESSAGES: Int = 16

    private val json = Json { ignoreUnknownKeys = true }

    fun buildMessages(
        mode: AiStudioMode,
        snapshot: ProjectContextSnapshot,
        history: List<AiMessageEntity>,
        userPrompt: String,
        maxSystemChars: Int = DEFAULT_MAX_SYSTEM_CHARS,
        maxHistoryChars: Int = DEFAULT_MAX_HISTORY_CHARS,
        maxHistoryMessages: Int = DEFAULT_MAX_HISTORY_MESSAGES,
    ): List<AiMessage> {
        val systemPrompt = buildSystemPrompt(mode, snapshot, maxSystemChars)
        val trimmedHistory = trimHistory(history, maxHistoryChars, maxHistoryMessages)
        val sanitizedUserPrompt = SecretRedactor.redact(userPrompt.trim())

        val result = ArrayList<AiMessage>(trimmedHistory.size + 2)
        result.add(AiMessage(role = AiMessageRole.SYSTEM, content = systemPrompt))
        result.addAll(trimmedHistory)
        if (sanitizedUserPrompt.isNotEmpty()) {
            result.add(AiMessage(role = AiMessageRole.USER, content = sanitizedUserPrompt))
        }
        return result
    }

    fun buildSystemPrompt(
        mode: AiStudioMode,
        snapshot: ProjectContextSnapshot,
        maxChars: Int = DEFAULT_MAX_SYSTEM_CHARS,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are RGE AI Studio, an embedded 2D game development assistant for the Rust Game Engine (RGE).")
        sb.appendLine("Engine stack: Rust wgpu 2D renderer, deterministic Rapier2D physics, sandboxed Rhai scripting, .rge ZIP+JSON projects.")
        sb.appendLine("Active Mode: ${mode.displayName} (${mode.permissionBadge}) — ${mode.description}")
        sb.appendLine(modeGuidance(mode))
        sb.appendLine()
        sb.appendLine("### Project Snapshot")
        sb.appendLine("- Project: ${snapshot.projectName}")
        sb.appendLine("- Active Scene: ${snapshot.activeScene}")

        val editorSummary = summarizeEditorState(snapshot.editorStateJson)
        if (editorSummary.isNotBlank()) {
            sb.appendLine(editorSummary)
        }

        val assetsSummary = summarizeAssets(snapshot.projectAssetsJson)
        if (assetsSummary.isNotBlank()) {
            sb.appendLine(assetsSummary)
        }

        if (snapshot.selectedEntityDetailJson.isNotBlank() && snapshot.selectedEntityDetailJson != "null") {
            sb.appendLine("- Selected Entity Detail: ${truncate(snapshot.selectedEntityDetailJson, 900)}")
        }

        val logsSummary = summarizeLogs(snapshot.scriptLogsJson)
        if (logsSummary.isNotBlank()) {
            sb.appendLine(logsSummary)
        }

        if (!snapshot.activeScriptPath.isNullOrBlank() && !snapshot.activeScriptSource.isNullOrBlank()) {
            sb.appendLine()
            sb.appendLine("### Active Script (${snapshot.activeScriptPath})")
            sb.appendLine("```rhai")
            sb.appendLine(truncate(snapshot.activeScriptSource, 1_600))
            sb.appendLine("```")
        }

        val redacted = SecretRedactor.redact(sb.toString().trim())
        return truncate(redacted, maxChars)
    }

    private fun modeGuidance(mode: AiStudioMode): String = when (mode) {
        AiStudioMode.ASK ->
            "Rules: Answer concisely using only verified project facts. Never claim to have modified project files."
        AiStudioMode.PLAN ->
            "Rules: Produce a concise, concrete implementation plan referencing exact entity IDs, asset paths, and Rhai hooks (`on_start`, `on_update`, `on_fixed_update`, `on_collision`, `on_trigger_enter`)."
        AiStudioMode.BUILD ->
            "Rules: Propose deterministic, schema-valid scene patches or sandbox-safe Rhai scripts (no OS/network/FS calls). Changes must be reviewable before applying."
        AiStudioMode.TEST ->
            "Rules: Focus on deterministic `.rgetest.json` assertions (`no_script_errors`, `entity_moved_beyond`, `collision_occurred`, `trigger_occurred`, `entity_destroyed`, `scene_loaded`) and diagnosing runtime errors."
    }

    private fun summarizeEditorState(editorStateJson: String): String {
        val obj = runCatching { json.parseToJsonElement(editorStateJson) as? JsonObject }.getOrNull()
            ?: return ""
        val selected = obj["selected_entity_id"]?.jsonPrimitive?.contentOrNull
        val entities = (obj["entities"] as? JsonArray)?.take(24).orEmpty()
        val sb = StringBuilder()
        if (!selected.isNullOrBlank()) {
            sb.appendLine("- Selected Entity ID: $selected")
        }
        if (entities.isNotEmpty()) {
            val compact = entities.mapNotNull { elem ->
                val e = elem as? JsonObject ?: return@mapNotNull null
                val id = e["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = e["name"]?.jsonPrimitive?.contentOrNull ?: id
                "$id($name)"
            }
            if (compact.isNotEmpty()) {
                sb.appendLine("- Entities (${entities.size}): ${compact.joinToString(", ")}")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun summarizeAssets(projectAssetsJson: String): String {
        val obj = runCatching { json.parseToJsonElement(projectAssetsJson) as? JsonObject }.getOrNull()
            ?: return ""
        val scenes = extractStringList(obj["scenes"] as? JsonArray, 8)
        val scripts = extractStringList(obj["scripts"] as? JsonArray, 12)
        val assets = extractStringList(obj["assets"] as? JsonArray, 12)
        val sb = StringBuilder()
        if (scenes.isNotEmpty()) sb.appendLine("- Scenes: ${scenes.joinToString(", ")}")
        if (scripts.isNotEmpty()) sb.appendLine("- Scripts: ${scripts.joinToString(", ")}")
        if (assets.isNotEmpty()) sb.appendLine("- Assets: ${assets.joinToString(", ")}")
        return sb.toString().trimEnd()
    }

    private fun summarizeLogs(scriptLogsJson: String): String {
        val obj = runCatching { json.parseToJsonElement(scriptLogsJson) as? JsonObject }.getOrNull()
            ?: return ""
        val errors = (obj["errors"] as? JsonArray)?.takeLast(5).orEmpty()
        val logs = (obj["logs"] as? JsonArray)?.takeLast(5).orEmpty()
        val sb = StringBuilder()
        if (errors.isNotEmpty()) {
            sb.appendLine("- Script Errors (${errors.size}): ${truncate(errors.toString(), 600)}")
        }
        if (logs.isNotEmpty()) {
            sb.appendLine("- Recent Script Logs: ${truncate(logs.toString(), 400)}")
        }
        return sb.toString().trimEnd()
    }

    private fun extractStringList(arr: JsonArray?, limit: Int): List<String> {
        if (arr == null) return emptyList()
        return arr.take(limit).mapNotNull { elem ->
            when (elem) {
                is JsonObject -> elem["path"]?.jsonPrimitive?.contentOrNull
                else -> elem.jsonPrimitive.contentOrNull
            }
        }
    }

    private fun trimHistory(
        history: List<AiMessageEntity>,
        maxHistoryChars: Int,
        maxHistoryMessages: Int,
    ): List<AiMessage> {
        if (history.isEmpty() || maxHistoryMessages <= 0 || maxHistoryChars <= 0) return emptyList()

        val selected = ArrayDeque<AiMessage>()
        var totalChars = 0
        for (entity in history.asReversed()) {
            if (selected.size >= maxHistoryMessages) break
            if (entity.isError) continue
            val role = runCatching { AiMessageRole.valueOf(entity.role) }.getOrNull() ?: continue
            if (role == AiMessageRole.SYSTEM) continue
            val clean = SecretRedactor.redact(entity.content)
            if (totalChars + clean.length > maxHistoryChars && selected.isNotEmpty()) break
            val clipped = if (clean.length > maxHistoryChars) truncate(clean, maxHistoryChars) else clean
            selected.addFirst(AiMessage(role = role, content = clipped))
            totalChars += clipped.length
        }
        return selected.toList()
    }

    private fun truncate(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        if (maxChars <= 16) return text.take(maxChars)
        return text.take(maxChars - 14) + "\n...[truncated]"
    }
}
