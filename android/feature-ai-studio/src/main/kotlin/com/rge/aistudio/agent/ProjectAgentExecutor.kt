package com.rge.aistudio.agent

import com.rge.ai.policy.AiToolCall
import com.rge.aistudio.context.SecretRedactor
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

data class ToolExecutionOutcome(
    val toolCallId: String,
    val toolName: String,
    val ok: Boolean,
    val outputJson: String,
    val isSecurityBlock: Boolean = false,
    val stagedOperation: StagedOperation? = null,
)

data class ToolBatchResult(
    val outcomes: List<ToolExecutionOutcome>,
    val stagedChangeSet: StagedChangeSet?,
    val securityViolations: List<String>,
)

sealed interface ApplyChangeSetResult {
    data class Applied(
        val changeSet: StagedChangeSet,
        val checkpoint: ProjectCheckpointSummary?,
        val appliedDetails: List<String>,
    ) : ApplyChangeSetResult

    data class RequiresDestructiveConfirmation(
        val changeSet: StagedChangeSet,
        val destructiveTargets: List<String>,
    ) : ApplyChangeSetResult

    data class FailedAndRolledBack(
        val error: String,
        val rolledBackToCheckpoint: ProjectCheckpointSummary?,
    ) : ApplyChangeSetResult
}

/**
 * Mode-enforced AI Project Agent executor.
 *
 * - Read-only (`READ`) tools execute immediately against [ProjectAgentGateway] with secret redaction.
 * - Staged modification (`WRITE_STAGED`) tools NEVER mutate the project directly; they produce a
 *   [StagedChangeSet] with unified diffs that requires explicit user approval.
 * - Destructive operations (`delete_entity`) additionally require `confirmDestructive = true`.
 * - Applying any [StagedChangeSet] automatically captures a pre-change `.rge` checkpoint via
 *   [ProjectCheckpointManager] and rolls back atomically if any step fails.
 */
class ProjectAgentExecutor(
    private val gateway: ProjectAgentGateway,
    val checkpointManager: ProjectCheckpointManager = ProjectCheckpointManager(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    fun processToolCalls(
        sessionId: String,
        mode: AiStudioMode,
        toolCalls: List<AiToolCall>,
    ): ToolBatchResult {
        val outcomes = mutableListOf<ToolExecutionOutcome>()
        val stagedOps = mutableListOf<StagedOperation>()
        val securityViolations = mutableListOf<String>()

        for (call in toolCalls) {
            when (val validation = AiToolRegistry.validateInvocation(mode, call)) {
                is ToolValidationResult.Rejected -> {
                    if (validation.isSecurityBlock) {
                        securityViolations.add(validation.reason)
                    }
                    outcomes.add(
                        ToolExecutionOutcome(
                            toolCallId = call.id,
                            toolName = call.name,
                            ok = false,
                            outputJson = buildJsonObject {
                                put("ok", false)
                                put("error", validation.reason)
                                put("blocked", validation.isSecurityBlock)
                            }.toString(),
                            isSecurityBlock = validation.isSecurityBlock,
                        ),
                    )
                }

                is ToolValidationResult.Valid -> {
                    when (validation.tool.permission) {
                        ToolPermission.READ -> {
                            val output = executeReadTool(validation.tool.name, validation.arguments)
                            outcomes.add(
                                ToolExecutionOutcome(
                                    toolCallId = call.id,
                                    toolName = validation.tool.name,
                                    ok = true,
                                    outputJson = SecretRedactor.redact(output),
                                ),
                            )
                        }

                        ToolPermission.RUNTIME -> {
                            val output = executeRuntimeTool(validation.tool.name, validation.arguments)
                            outcomes.add(
                                ToolExecutionOutcome(
                                    toolCallId = call.id,
                                    toolName = validation.tool.name,
                                    ok = true,
                                    outputJson = SecretRedactor.redact(output),
                                ),
                            )
                        }

                        ToolPermission.WRITE_STAGED -> {
                            val staged = stageWriteTool(call.id, validation.tool.name, validation.arguments)
                            stagedOps.add(staged)
                            outcomes.add(
                                ToolExecutionOutcome(
                                    toolCallId = call.id,
                                    toolName = validation.tool.name,
                                    ok = true,
                                    outputJson = buildJsonObject {
                                        put("ok", true)
                                        put("staged", true)
                                        put("requires_approval", true)
                                        put("destructive", staged.isDestructive)
                                        put("summary", staged.summary)
                                    }.toString(),
                                    stagedOperation = staged,
                                ),
                            )
                        }
                    }
                }
            }
        }

        val changeSet = if (stagedOps.isNotEmpty()) {
            StagedChangeSet(
                id = "cs_${UUID.randomUUID().toString().take(8)}",
                sessionId = sessionId,
                createdAtEpochMs = clockMs(),
                operations = stagedOps,
                status = StagedChangeStatus.PENDING_APPROVAL,
            )
        } else {
            null
        }

        return ToolBatchResult(
            outcomes = outcomes,
            stagedChangeSet = changeSet,
            securityViolations = securityViolations,
        )
    }

    fun applyChangeSet(
        changeSet: StagedChangeSet,
        confirmDestructive: Boolean = false,
    ): ApplyChangeSetResult {
        if (changeSet.status != StagedChangeStatus.PENDING_APPROVAL) {
            return ApplyChangeSetResult.FailedAndRolledBack(
                error = "ChangeSet '${changeSet.id}' is not pending approval (status=${changeSet.status}).",
                rolledBackToCheckpoint = null,
            )
        }

        if (changeSet.hasDestructiveOperations && !confirmDestructive) {
            val targets = changeSet.operations.filter { it.isDestructive }.map { it.target }
            return ApplyChangeSetResult.RequiresDestructiveConfirmation(
                changeSet = changeSet,
                destructiveTargets = targets,
            )
        }

        val label = changeSet.operations.firstOrNull()?.summary ?: "AI staged changes"
        val checkpoint = checkpointManager.captureCheckpoint(label = label, gateway = gateway)

        val appliedDetails = mutableListOf<String>()
        for (op in changeSet.operations) {
            val res = executeStagedOp(op)
            if (!res.ok) {
                val rolledBack = if (checkpoint != null) {
                    checkpointManager.restoreCheckpoint(checkpoint.id, gateway).getOrNull()
                } else {
                    null
                }
                return ApplyChangeSetResult.FailedAndRolledBack(
                    error = "Failed applying '${op.summary}': ${res.detail}",
                    rolledBackToCheckpoint = rolledBack,
                )
            }
            appliedDetails.add(res.detail)
        }

        gateway.onProjectMutated()
        val applied = changeSet.copy(
            status = StagedChangeStatus.APPLIED,
            appliedCheckpointId = checkpoint?.id,
        )
        return ApplyChangeSetResult.Applied(
            changeSet = applied,
            checkpoint = checkpoint,
            appliedDetails = appliedDetails,
        )
    }

    fun rollbackToCheckpoint(checkpointId: String): Result<ProjectCheckpointSummary> =
        checkpointManager.restoreCheckpoint(checkpointId, gateway)

    private fun executeReadTool(name: String, args: JsonObject): String {
        val snap = gateway.getProjectSnapshot()
        return when (name) {
            "inspect_project", "inspect_scene" -> buildJsonObject {
                put("project_name", snap.projectName)
                put("active_scene", snap.activeScene)
                put("editor_state", snap.editorStateJson)
            }.toString()

            "list_scenes", "list_assets" -> snap.projectAssetsJson

            "inspect_entity" -> {
                val id = args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                gateway.getEntityDetailJson(id)
            }

            "read_script", "read_project_file" -> {
                val path = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val content = gateway.readScriptSource(path)
                buildJsonObject {
                    put("path", path)
                    put("found", content != null)
                    put("content", content ?: "")
                }.toString()
            }

            "get_engine_api_docs" -> buildJsonObject {
                put("hooks", "on_start, on_update(dt), on_fixed_update(dt), on_collision(other_id), on_trigger_enter(other_id)")
                put("sandbox", "Pure Rhai only; no OS, filesystem, or network calls. Deterministic fixed timestep.")
            }.toString()

            "get_runtime_logs" -> gateway.getScriptLogsJson()
            "get_test_results" -> gateway.runProjectTestsJson("")
            "capture_game_frame" -> snap.engineStatsJson
            else -> """{"ok":false,"error":"Unsupported read tool: $name"}"""
        }
    }

    private fun executeRuntimeTool(name: String, args: JsonObject): String = when (name) {
        "validate_project", "compile_scripts", "assert_entity_state", "assert_collision" ->
            gateway.runProjectTestsJson(args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty())

        "collect_runtime_logs" -> gateway.getScriptLogsJson()
        "capture_frame" -> gateway.getProjectSnapshot().engineStatsJson
        else -> buildJsonObject {
            put("ok", true)
            put("tool", name)
            put("note", "Runtime tool queued for preview harness.")
        }.toString()
    }

    private fun stageWriteTool(callId: String, name: String, args: JsonObject): StagedOperation = when (name) {
        "create_entity" -> {
            val entityName = args["name"]?.jsonPrimitive?.contentOrNull ?: "Entity"
            val x = args["x"]?.jsonPrimitive?.floatOrNull ?: 160f
            val y = args["y"]?.jsonPrimitive?.floatOrNull ?: 220f
            val sprite = args["sprite_asset"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val diff = DiffPreviewBuilder.buildTextDiff(
                path = "scenes/active.scene.json",
                before = null,
                after = """{"entity":"$entityName","position":[$x,$y],"sprite":"$sprite"}""",
            )
            StagedOperation.CreateEntity(
                toolCallId = callId,
                name = entityName,
                worldX = x,
                worldY = y,
                spriteAsset = sprite,
                diffPreview = diff,
            )
        }

        "update_entity" -> {
            val entityId = args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val patchObj = args["patch"]?.jsonObject ?: buildJsonObject {}
            val patchJson = patchObj.toString()
            val before = gateway.getEntityDetailJson(entityId)
            StagedOperation.UpdateEntity(
                toolCallId = callId,
                entityId = entityId,
                patchJson = patchJson,
                diffPreview = DiffPreviewBuilder.buildEntityPatchDiff(entityId, before, patchJson),
            )
        }

        "delete_entity" -> {
            val entityId = args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val before = gateway.getEntityDetailJson(entityId)
            val diff = "--- entity/$entityId\n- ${before.take(240)}\n+++ /dev/null (DELETED)"
            StagedOperation.DeleteEntity(
                toolCallId = callId,
                entityId = entityId,
                diffPreview = diff,
            )
        }

        "create_script", "update_script" -> {
            val path = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val source = args["source"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val existing = gateway.readScriptSource(path)
            val isNew = name == "create_script" && existing == null
            StagedOperation.UpsertScript(
                toolCallId = callId,
                toolName = name,
                path = path,
                source = source,
                isNew = isNew,
                diffPreview = DiffPreviewBuilder.buildTextDiff(path, existing, source),
            )
        }

        "attach_script" -> {
            val entityId = args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val scriptPath = args["script_path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val patchJson = buildJsonObject { put("script", scriptPath) }.toString()
            val before = gateway.getEntityDetailJson(entityId)
            StagedOperation.UpdateEntity(
                toolCallId = callId,
                entityId = entityId,
                patchJson = patchJson,
                toolName = "attach_script",
                summary = "Attach script '$scriptPath' to '$entityId'",
                diffPreview = DiffPreviewBuilder.buildEntityPatchDiff(entityId, before, patchJson),
            )
        }

        "add_asset_reference" -> {
            val entityId = args["entity_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val assetPath = args["asset_path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val patchJson = buildJsonObject { put("sprite_asset", assetPath) }.toString()
            val before = gateway.getEntityDetailJson(entityId)
            StagedOperation.UpdateEntity(
                toolCallId = callId,
                entityId = entityId,
                patchJson = patchJson,
                toolName = "add_asset_reference",
                summary = "Bind sprite '$assetPath' to '$entityId'",
                diffPreview = DiffPreviewBuilder.buildEntityPatchDiff(entityId, before, patchJson),
            )
        }

        "update_scene_settings" -> {
            val settingsJson = args["settings"]?.jsonObject?.toString() ?: "{}"
            StagedOperation.UpdateEntity(
                toolCallId = callId,
                entityId = "__scene__",
                patchJson = settingsJson,
                toolName = "update_scene_settings",
                summary = "Update scene settings",
                diffPreview = DiffPreviewBuilder.buildEntityPatchDiff("__scene__", null, settingsJson),
            )
        }

        else -> throw IllegalArgumentException("Unsupported staged write tool: $name")
    }

    private fun executeStagedOp(op: StagedOperation): GatewayMutationResult = when (op) {
        is StagedOperation.CreateEntity -> gateway.createEntity(op.name, op.worldX, op.worldY, op.spriteAsset)
        is StagedOperation.UpdateEntity -> gateway.updateEntityJson(op.entityId, op.patchJson)
        is StagedOperation.DeleteEntity -> gateway.deleteEntity(op.entityId)
        is StagedOperation.UpsertScript -> gateway.updateScriptSource(op.path, op.source)
    }
}
