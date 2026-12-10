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
import com.rge.aistudio.agent.ProjectAgentExecutor
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.testing.BoundedSelfRepairLoop
import com.rge.aistudio.testing.SelfRepairResult
import com.rge.aistudio.testing.VerificationBadge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class ScriptedRepairAdapter(
    private val responsesByCall: List<List<AiToolCall>>,
) : AiProviderAdapter {
    override val kind: AiProviderKind = AiProviderKind.OLLAMA_LOCAL
    var callCount: Int = 0

    val model = AiModelDescriptor(
        id = "qwen2.5-coder:7b",
        name = "Qwen 2.5 Coder 7B (Local)",
        provider = AiProviderKind.OLLAMA_LOCAL,
        supportsTools = true,
        pricing = ModelPricing(prompt = "0", completion = "0"),
        fetchedAtEpochMs = 1_000L,
        expiresAtEpochMs = Long.MAX_VALUE,
    )

    override suspend fun discoverFreeModels(): List<AiModelDescriptor> = listOf(model)
    override suspend fun fetchQuota(): QuotaSnapshot = QuotaSnapshot(
        provider = AiProviderKind.OLLAMA_LOCAL,
        isFreeTier = true,
        fetchedAtEpochMs = 1_000L,
    )

    override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        val idx = callCount++
        val calls = responsesByCall.getOrElse(idx) { responsesByCall.lastOrNull().orEmpty() }
        emit(AiChatChunk.TextDelta("Attempting fix #${idx + 1}"))
        for (c in calls) {
            emit(AiChatChunk.ToolCallDelta(c))
        }
        emit(AiChatChunk.Done("tool_calls"))
    }
}

private class RepairTestGateway(
    var scriptSource: String = "broken",
) : ProjectAgentGateway {
    override fun getProjectSnapshot() = ProjectContextSnapshot(projectName = "RepairDemo")
    override fun getEntityDetailJson(entityId: String) = "null"
    override fun getScriptLogsJson() = """{"logs":[],"errors":[]}"""
    override fun readScriptSource(path: String): String = scriptSource

    override fun runProjectTestsJson(filter: String): String = if (scriptSource.contains("FIXED")) {
        """{"project_name":"RepairDemo","status":"passed","total":1,"passed":1,"failed":0,"errored":0,"duration_ms":10,"results":[{"test_id":"t1","status":"passed","state_hash":"ok123"}]}"""
    } else {
        """{"project_name":"RepairDemo","status":"failed","total":1,"passed":0,"failed":1,"errored":0,"duration_ms":12,"results":[{"test_id":"t1","status":"failed","script_errors":["Expected FIXED"]}]}"""
    }

    override fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String) =
        GatewayMutationResult(true, "created")

    override fun updateEntityJson(entityId: String, patchJson: String) = GatewayMutationResult(true, "updated")
    override fun deleteEntity(entityId: String) = GatewayMutationResult(true, "deleted")

    override fun updateScriptSource(path: String, source: String): GatewayMutationResult {
        scriptSource = source
        return GatewayMutationResult(true, "compiled")
    }

    override fun exportProjectCheckpointBytes(): ByteArray = scriptSource.toByteArray()
    override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean {
        scriptSource = archiveBytes.toString(Charsets.UTF_8)
        return true
    }
}

class BoundedSelfRepairLoopTest {

    @Test
    fun passesImmediatelyWithZeroAiCallsWhenSuiteAlreadyGreen() = runTest {
        val adapter = ScriptedRepairAdapter(emptyList())
        val gw = RepairTestGateway(scriptSource = "// FIXED")
        val router = AiRouterService(InMemoryCredentialVault(), adapter, adapter, clockMs = { 2_000L })
        val loop = BoundedSelfRepairLoop(router, gw, ProjectAgentExecutor(gw))

        val res = loop.run("s1", adapter.model, autoApplyNonDestructive = true)
        assertTrue(res is SelfRepairResult.Passed)
        assertEquals(0, (res as SelfRepairResult.Passed).attemptsUsed)
        assertEquals(0, adapter.callCount)
    }

    @Test
    fun repairsAndPassesOnSecondAttemptWithCheckpoint() = runTest {
        val adapter = ScriptedRepairAdapter(
            listOf(
                listOf(AiToolCall("c1", "update_script", """{"path":"scripts/main.rhai","source":"still_broken"}""")),
                listOf(AiToolCall("c2", "update_script", """{"path":"scripts/main.rhai","source":"// FIXED"}""")),
            ),
        )
        val gw = RepairTestGateway(scriptSource = "broken")
        val router = AiRouterService(InMemoryCredentialVault(), adapter, adapter, clockMs = { 2_000L })
        val loop = BoundedSelfRepairLoop(router, gw, ProjectAgentExecutor(gw))

        val res = loop.run("s1", adapter.model, autoApplyNonDestructive = true)
        assertTrue(res is SelfRepairResult.Passed)
        val passed = res as SelfRepairResult.Passed
        assertEquals(2, passed.attemptsUsed)
        assertEquals(VerificationBadge.TEST_PASSED, passed.evidence.badge)
        assertNotNull(passed.lastCheckpoint)
    }

    @Test
    fun stopsAtHard3AttemptCapWhenTestsNeverPass() = runTest {
        val adapter = ScriptedRepairAdapter(
            listOf(
                listOf(AiToolCall("c1", "update_script", """{"path":"scripts/main.rhai","source":"bad1"}""")),
                listOf(AiToolCall("c2", "update_script", """{"path":"scripts/main.rhai","source":"bad2"}""")),
                listOf(AiToolCall("c3", "update_script", """{"path":"scripts/main.rhai","source":"bad3"}""")),
                listOf(AiToolCall("c4", "update_script", """{"path":"scripts/main.rhai","source":"// FIXED"}""")),
            ),
        )
        val gw = RepairTestGateway(scriptSource = "broken")
        val router = AiRouterService(InMemoryCredentialVault(), adapter, adapter, clockMs = { 2_000L })
        val loop = BoundedSelfRepairLoop(router, gw, ProjectAgentExecutor(gw))

        val res = loop.run("s1", adapter.model, autoApplyNonDestructive = true)
        assertTrue(res is SelfRepairResult.Exhausted)
        val exhausted = res as SelfRepairResult.Exhausted
        assertEquals(BoundedSelfRepairLoop.MAX_REPAIR_ATTEMPTS, exhausted.attemptsUsed)
        assertEquals(3, adapter.callCount)
    }

    @Test
    fun pausesForApprovalInInteractiveModeAndForDestructiveDeletes() = runTest {
        val adapter = ScriptedRepairAdapter(
            listOf(listOf(AiToolCall("c1", "delete_entity", """{"entity_id":"player"}"""))),
        )
        val gw = RepairTestGateway(scriptSource = "broken")
        val router = AiRouterService(InMemoryCredentialVault(), adapter, adapter, clockMs = { 2_000L })
        val loop = BoundedSelfRepairLoop(router, gw, ProjectAgentExecutor(gw))

        // Even with autoApplyNonDestructive = true, delete_entity MUST pause for confirmation
        val res = loop.run("s1", adapter.model, autoApplyNonDestructive = true)
        assertTrue(res is SelfRepairResult.AwaitingApproval)
        val awaiting = res as SelfRepairResult.AwaitingApproval
        assertTrue(awaiting.requiresDestructiveConfirm)
    }
}
