package com.rge.aistudio.agent

import com.rge.aistudio.context.ProjectContextSnapshot

data class GatewayMutationResult(
    val ok: Boolean,
    val detail: String,
    val createdId: String? = null,
)

/**
 * Decoupled bridge between `:feature-ai-studio`'s AI Project Agent and the host RGE engine/editor.
 * Keeps `:feature-ai-studio` independent of `:core-bridge` and `:app`'s Compose editor internals.
 */
interface ProjectAgentGateway {
    fun getProjectSnapshot(): ProjectContextSnapshot
    fun getEntityDetailJson(entityId: String): String
    fun getScriptLogsJson(): String
    fun readScriptSource(path: String): String? = null
    fun runProjectTestsJson(filter: String = ""): String

    fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String = ""): GatewayMutationResult
    fun updateEntityJson(entityId: String, patchJson: String): GatewayMutationResult
    fun deleteEntity(entityId: String): GatewayMutationResult
    fun updateScriptSource(path: String, source: String): GatewayMutationResult

    fun exportProjectCheckpointBytes(): ByteArray?
    fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean
    fun onProjectMutated() {}
}

/**
 * Read-only fallback gateway used when no live engine mutation bridge is attached.
 */
class ReadOnlySnapshotGateway(
    private val snapshotProvider: () -> ProjectContextSnapshot,
) : ProjectAgentGateway {
    override fun getProjectSnapshot(): ProjectContextSnapshot = snapshotProvider()
    override fun getEntityDetailJson(entityId: String): String = snapshotProvider().selectedEntityDetailJson
    override fun getScriptLogsJson(): String = snapshotProvider().scriptLogsJson
    override fun readScriptSource(path: String): String? {
        val snap = snapshotProvider()
        return if (snap.activeScriptPath == path) snap.activeScriptSource else null
    }
    override fun runProjectTestsJson(filter: String): String =
        """{"status":"unavailable","total":0,"passed":0,"failed":0,"errored":0,"results":[]}"""

    override fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String): GatewayMutationResult =
        GatewayMutationResult(false, "Live engine gateway is not attached.")

    override fun updateEntityJson(entityId: String, patchJson: String): GatewayMutationResult =
        GatewayMutationResult(false, "Live engine gateway is not attached.")

    override fun deleteEntity(entityId: String): GatewayMutationResult =
        GatewayMutationResult(false, "Live engine gateway is not attached.")

    override fun updateScriptSource(path: String, source: String): GatewayMutationResult =
        GatewayMutationResult(false, "Live engine gateway is not attached.")

    override fun exportProjectCheckpointBytes(): ByteArray? = null
    override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean = false
}
