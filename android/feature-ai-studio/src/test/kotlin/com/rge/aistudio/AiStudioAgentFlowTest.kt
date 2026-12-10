package com.rge.aistudio

import com.rge.ai.AiRouterService
import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.ModelPricing
import com.rge.ai.policy.QuotaSnapshot
import com.rge.ai.provider.AiProviderAdapter
import com.rge.ai.security.InMemoryCredentialVault
import com.rge.aistudio.agent.GatewayMutationResult
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.data.InMemoryAiChatRepository
import com.rge.aistudio.ui.AiStudioController
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class ToolEmittingAdapter(
    private val toolCallsToEmit: List<AiToolCall>,
) : AiProviderAdapter {
    override val kind: AiProviderKind = AiProviderKind.OLLAMA_LOCAL

    override suspend fun discoverFreeModels(): List<AiModelDescriptor> = listOf(
        AiModelDescriptor(
            id = "qwen2.5-coder:7b",
            name = "Qwen 2.5 Coder 7B (Local)",
            provider = AiProviderKind.OLLAMA_LOCAL,
            supportsTools = true,
            pricing = ModelPricing(prompt = "0", completion = "0"),
            fetchedAtEpochMs = 1_000L,
            expiresAtEpochMs = Long.MAX_VALUE,
        ),
    )

    override suspend fun fetchQuota(): QuotaSnapshot = QuotaSnapshot(
        provider = AiProviderKind.OLLAMA_LOCAL,
        isFreeTier = true,
        fetchedAtEpochMs = 1_000L,
    )

    override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        emit(AiChatChunk.TextDelta("Preparing staged changes."))
        for (call in toolCallsToEmit) {
            emit(AiChatChunk.ToolCallDelta(call))
        }
        emit(AiChatChunk.Done("tool_calls"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AiStudioAgentFlowTest {

    @Test
    fun buildModeStagesToolCallApprovesWithCheckpointAndRollsBack() = runTest {
        val vault = InMemoryCredentialVault().apply {
            setActiveProvider(AiProviderKind.OLLAMA_LOCAL)
        }
        val adapter = ToolEmittingAdapter(
            listOf(AiToolCall("tc_1", "create_entity", """{"name":"Coin","x":64,"y":96}""")),
        )
        val router = AiRouterService(
            vault = vault,
            openRouterAdapter = adapter,
            ollamaAdapter = adapter,
            clockMs = { 2_000L },
        )
        val repo = InMemoryAiChatRepository()

        var createdEntities = mutableListOf<String>()
        val gateway = object : ProjectAgentGateway {
            override fun getProjectSnapshot() = ProjectContextSnapshot(projectName = "Demo")
            override fun getEntityDetailJson(entityId: String) = "null"
            override fun getScriptLogsJson() = """{"logs":[],"errors":[]}"""
            override fun runProjectTestsJson(filter: String) = """{"status":"passed"}"""
            override fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String): GatewayMutationResult {
                createdEntities.add(name)
                return GatewayMutationResult(true, "Created $name", createdId = name.lowercase())
            }
            override fun updateEntityJson(entityId: String, patchJson: String) = GatewayMutationResult(true, "ok")
            override fun deleteEntity(entityId: String) = GatewayMutationResult(true, "ok")
            override fun updateScriptSource(path: String, source: String) = GatewayMutationResult(true, "ok")
            override fun exportProjectCheckpointBytes(): ByteArray =
                ("entities:" + createdEntities.joinToString(",")).toByteArray(Charsets.UTF_8)
            override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean {
                val raw = archiveBytes.toString(Charsets.UTF_8).removePrefix("entities:")
                createdEntities = if (raw.isEmpty()) mutableListOf() else raw.split(",").toMutableList()
                return true
            }
        }

        val controller = AiStudioController(
            router = router,
            repository = repo,
            scope = backgroundScope,
            snapshotProvider = { gateway.getProjectSnapshot() },
            agentGateway = gateway,
        )

        controller.initialize("Demo")
        advanceUntilIdle()
        controller.setMode(AiStudioMode.BUILD)
        controller.sendPrompt("Add a Coin entity")
        advanceUntilIdle()

        // Staged, not yet applied
        assertNotNull(controller.uiState.value.pendingChangeSet)
        assertTrue(createdEntities.isEmpty())

        // Approve & apply
        controller.approvePendingChanges()
        advanceUntilIdle()
        assertNull(controller.uiState.value.pendingChangeSet)
        assertEquals(listOf("Coin"), createdEntities)
        assertEquals(1, controller.uiState.value.checkpoints.size)

        // Rollback to pre-change checkpoint
        val cpId = controller.uiState.value.checkpoints.first().id
        controller.rollbackToCheckpoint(cpId)
        advanceUntilIdle()
        assertTrue(createdEntities.isEmpty())
    }
}
