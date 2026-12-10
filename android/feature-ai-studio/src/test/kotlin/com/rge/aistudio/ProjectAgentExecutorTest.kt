package com.rge.aistudio

import com.rge.ai.policy.AiToolCall
import com.rge.aistudio.agent.ApplyChangeSetResult
import com.rge.aistudio.agent.GatewayMutationResult
import com.rge.aistudio.agent.ProjectAgentExecutor
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.agent.ProjectCheckpointManager
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.ui.AiStudioMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeProjectGateway : ProjectAgentGateway {
    val entities = linkedMapOf("player" to """{"id":"player","name":"Hero"}""")
    val scripts = linkedMapOf("scripts/player.rhai" to "fn on_start() {}")
    var failNextScriptUpdate: Boolean = false
    var mutationCallbacks: Int = 0

    override fun getProjectSnapshot(): ProjectContextSnapshot = ProjectContextSnapshot(
        projectName = "TestGame",
        activeScene = "scenes/main.scene.json",
        editorStateJson = """{"entities":[${entities.keys.joinToString(",") { """{"id":"$it","name":"$it"}""" }}]}""",
    )

    override fun getEntityDetailJson(entityId: String): String = entities[entityId] ?: "null"
    override fun getScriptLogsJson(): String = """{"logs":[],"errors":[]}"""
    override fun readScriptSource(path: String): String? = scripts[path]
    override fun runProjectTestsJson(filter: String): String = """{"status":"passed","total":1,"passed":1,"failed":0}"""

    override fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String): GatewayMutationResult {
        val id = name.lowercase()
        entities[id] = """{"id":"$id","name":"$name","x":$worldX,"y":$worldY}"""
        return GatewayMutationResult(true, "Created $id", createdId = id)
    }

    override fun updateEntityJson(entityId: String, patchJson: String): GatewayMutationResult {
        if (!entities.containsKey(entityId)) return GatewayMutationResult(false, "Entity missing")
        entities[entityId] = patchJson
        return GatewayMutationResult(true, "Updated $entityId")
    }

    override fun deleteEntity(entityId: String): GatewayMutationResult {
        val removed = entities.remove(entityId) != null
        return GatewayMutationResult(removed, if (removed) "Deleted $entityId" else "Not found")
    }

    override fun updateScriptSource(path: String, source: String): GatewayMutationResult {
        if (failNextScriptUpdate) {
            failNextScriptUpdate = false
            return GatewayMutationResult(false, "Rhai syntax error on line 1")
        }
        scripts[path] = source
        return GatewayMutationResult(true, "Compiled $path")
    }

    override fun exportProjectCheckpointBytes(): ByteArray {
        val serialized = buildString {
            appendLine("ENTITIES:" + entities.entries.joinToString("|") { "${it.key}=${it.value}" })
            appendLine("SCRIPTS:" + scripts.entries.joinToString("|") { "${it.key}=${it.value}" })
        }
        return serialized.toByteArray(Charsets.UTF_8)
    }

    override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean {
        val lines = archiveBytes.toString(Charsets.UTF_8).lines()
        entities.clear()
        scripts.clear()
        for (line in lines) {
            if (line.startsWith("ENTITIES:")) {
                line.removePrefix("ENTITIES:").split("|").filter { it.contains("=") }.forEach {
                    val idx = it.indexOf('=')
                    entities[it.substring(0, idx)] = it.substring(idx + 1)
                }
            } else if (line.startsWith("SCRIPTS:")) {
                line.removePrefix("SCRIPTS:").split("|").filter { it.contains("=") }.forEach {
                    val idx = it.indexOf('=')
                    scripts[it.substring(0, idx)] = it.substring(idx + 1)
                }
            }
        }
        return true
    }

    override fun onProjectMutated() {
        mutationCallbacks++
    }
}

class ProjectAgentExecutorTest {

    @Test
    fun stagedWriteDoesNotMutateUntilApprovedAndCreatesCheckpoint() {
        val gw = FakeProjectGateway()
        val executor = ProjectAgentExecutor(gw, ProjectCheckpointManager())

        val batch = executor.processToolCalls(
            sessionId = "s1",
            mode = AiStudioMode.BUILD,
            toolCalls = listOf(
                AiToolCall("c1", "create_entity", """{"name":"Coin","x":120,"y":200}"""),
                AiToolCall("c2", "update_script", """{"path":"scripts/player.rhai","source":"fn on_start() { log(\"hi\"); }"}"""),
            ),
        )

        val cs = batch.stagedChangeSet
        assertNotNull(cs)
        assertEquals(2, cs!!.operations.size)
        // Must NOT mutate before user approval
        assertFalse(gw.entities.containsKey("coin"))
        assertEquals("fn on_start() {}", gw.scripts["scripts/player.rhai"])
        assertTrue(cs.operations[1].diffPreview.contains("+ fn on_start() { log(\"hi\"); }"))

        val applyRes = executor.applyChangeSet(cs)
        assertTrue(applyRes is ApplyChangeSetResult.Applied)
        val applied = applyRes as ApplyChangeSetResult.Applied
        assertNotNull(applied.checkpoint)
        assertTrue(gw.entities.containsKey("coin"))
        assertEquals("fn on_start() { log(\"hi\"); }", gw.scripts["scripts/player.rhai"])
        assertEquals(1, gw.mutationCallbacks)

        // 1-tap rollback restores original state
        val rollback = executor.rollbackToCheckpoint(applied.checkpoint!!.id)
        assertTrue(rollback.isSuccess)
        assertFalse(gw.entities.containsKey("coin"))
        assertEquals("fn on_start() {}", gw.scripts["scripts/player.rhai"])
    }

    @Test
    fun deleteEntityRequiresExplicitDestructiveConfirmation() {
        val gw = FakeProjectGateway()
        val executor = ProjectAgentExecutor(gw)

        val batch = executor.processToolCalls(
            sessionId = "s1",
            mode = AiStudioMode.BUILD,
            toolCalls = listOf(AiToolCall("c1", "delete_entity", """{"entity_id":"player"}""")),
        )
        val cs = batch.stagedChangeSet!!
        assertTrue(cs.hasDestructiveOperations)

        val firstTry = executor.applyChangeSet(cs, confirmDestructive = false)
        assertTrue(firstTry is ApplyChangeSetResult.RequiresDestructiveConfirmation)
        assertTrue(gw.entities.containsKey("player"))

        val confirmed = executor.applyChangeSet(cs, confirmDestructive = true)
        assertTrue(confirmed is ApplyChangeSetResult.Applied)
        assertFalse(gw.entities.containsKey("player"))
    }

    @Test
    fun midBatchFailureAutomaticallyRollsBackToPreChangeCheckpoint() {
        val gw = FakeProjectGateway()
        gw.failNextScriptUpdate = true
        val executor = ProjectAgentExecutor(gw)

        val batch = executor.processToolCalls(
            sessionId = "s1",
            mode = AiStudioMode.BUILD,
            toolCalls = listOf(
                AiToolCall("c1", "create_entity", """{"name":"TempCoin"}"""),
                AiToolCall("c2", "update_script", """{"path":"scripts/player.rhai","source":"broken("}"""),
            ),
        )

        val res = executor.applyChangeSet(batch.stagedChangeSet!!)
        assertTrue(res is ApplyChangeSetResult.FailedAndRolledBack)
        val failed = res as ApplyChangeSetResult.FailedAndRolledBack
        assertNotNull(failed.rolledBackToCheckpoint)
        // TempCoin created in step 1 must be rolled back automatically!
        assertFalse(gw.entities.containsKey("tempcoin"))
    }
}
