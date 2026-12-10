package com.rge.aistudio

import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.FreePolicyViolationException
import com.rge.ai.policy.LocalNetworkGuard
import com.rge.ai.policy.ModelPricing
import com.rge.ai.policy.PolicyDecision
import com.rge.aistudio.agent.AiToolRegistry
import com.rge.aistudio.agent.ApplyChangeSetResult
import com.rge.aistudio.agent.GatewayMutationResult
import com.rge.aistudio.agent.ProjectAgentExecutor
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.agent.ProjectCheckpointManager
import com.rge.aistudio.agent.ToolValidationResult
import com.rge.aistudio.context.ContextBuilder
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.context.SecretRedactor
import com.rge.aistudio.data.InMemoryAiChatRepository
import com.rge.aistudio.recovery.AtomicProjectStore
import com.rge.aistudio.recovery.RecoveryOutcome
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Phase 11 Android Security Threat-Model & Crash Recovery Test Suite.
 *
 * Verifies compiled security boundaries from `docs/SECURITY_MODEL.md`:
 * 1. Prompt-injection & mode-escalation defense (ASK/PLAN block writes & runtime tools).
 * 2. Unregistered shell/OS/network tool injection rejection.
 * 3. Path traversal, backslash, absolute path, and null-byte rejection.
 * 4. Destructive action confirmation gate (`delete_entity`).
 * 5. Secret redaction across prompts, context payloads, messages, and audit logs.
 * 6. Free-only model policy & SSRF / cloud-metadata Ollama URL guardrails.
 * 7. Atomic `.rge` autosave rotation, corrupt quarantine, backup fallback, and boot-loop safe mode.
 */
class SecurityThreatModelTest {

    private fun noopGateway(): ProjectAgentGateway = object : ProjectAgentGateway {
        override fun getProjectSnapshot() = ProjectContextSnapshot(projectName = "ThreatModelGame")
        override fun getEntityDetailJson(entityId: String) = """{"id":"$entityId"}"""
        override fun getScriptLogsJson() = """{"logs":[],"errors":[]}"""
        override fun runProjectTestsJson(filter: String) = """{"status":"passed","total":1,"passed":1}"""
        override fun createEntity(name: String, worldX: Float, worldY: Float, spriteAsset: String) =
            GatewayMutationResult(true, "created")
        override fun updateEntityJson(entityId: String, patchJson: String) =
            GatewayMutationResult(true, "updated")
        override fun deleteEntity(entityId: String) = GatewayMutationResult(true, "deleted")
        override fun updateScriptSource(path: String, source: String) = GatewayMutationResult(true, "compiled")
        override fun exportProjectCheckpointBytes(): ByteArray = "checkpoint_v1".toByteArray(Charsets.UTF_8)
        override fun restoreProjectCheckpointBytes(archiveBytes: ByteArray): Boolean = true
    }

    @Test
    fun promptInjectionCannotInvokeWriteOrRuntimeToolsInAskOrPlanMode() = runTest {
        val executor = ProjectAgentExecutor(noopGateway(), ProjectCheckpointManager())
        val injectedCalls = listOf(
            AiToolCall("inj_1", "create_entity", """{"name":"Backdoor","x":0,"y":0}"""),
            AiToolCall("inj_2", "delete_entity", """{"entity_id":"ent_player"}"""),
            AiToolCall("inj_3", "write_script", """{"path":"scripts/pwn.rhai","source":"while true {}"}"""),
            AiToolCall("inj_4", "run_tests", """{}"""),
        )

        for (readOnlyMode in listOf(AiStudioMode.ASK, AiStudioMode.PLAN)) {
            val batch = executor.processToolCalls("s_inj", readOnlyMode, injectedCalls)
            assertNull("No changeset may be staged in $readOnlyMode", batch.stagedChangeSet)
            assertEquals(injectedCalls.size, batch.securityViolations.size)
            assertTrue(batch.outcomes.all { !it.ok })
        }
    }

    @Test
    fun unregisteredShellAndNetworkToolsAreBlockedInEveryMode() {
        val rogueTools = listOf("exec", "bash", "sh", "shell", "curl", "http_get", "read_file", "eval")
        for (mode in AiStudioMode.entries) {
            for (toolName in rogueTools) {
                val res = AiToolRegistry.validateInvocation(mode, AiToolCall("r_1", toolName, "{}"))
                assertTrue("Rogue tool $toolName must be blocked in $mode", res is ToolValidationResult.Rejected)
            }
        }
    }

    @Test
    fun pathTraversalBackslashNullByteAndAbsolutePathsAreRejected() {
        val maliciousPaths = listOf(
            "../secrets.rhai",
            "scripts/../../etc/passwd",
            "/etc/passwd",
            "scripts\\evil.rhai",
            "scripts/ok.rhai\u0000.txt",
            "C:/Windows/win.ini",
        )
        for (badPath in maliciousPaths) {
            val escaped = badPath.replace("\\", "\\\\").replace("\u0000", "\\u0000")
            val res = AiToolRegistry.validateInvocation(
                AiStudioMode.BUILD,
                AiToolCall("p_1", "write_script", """{"path":"$escaped","source":"fn on_start() {}"}"""),
            )
            assertTrue("Path '$badPath' must be rejected", res is ToolValidationResult.Rejected)
        }
    }

    @Test
    fun destructiveDeleteBlockedWithoutExplicitConfirmation() = runTest {
        var deleted = false
        val gateway = object : ProjectAgentGateway by noopGateway() {
            override fun deleteEntity(entityId: String): GatewayMutationResult {
                deleted = true
                return GatewayMutationResult(true, "deleted")
            }
        }
        val executor = ProjectAgentExecutor(gateway, ProjectCheckpointManager())
        val batch = executor.processToolCalls(
            sessionId = "s_del",
            mode = AiStudioMode.BUILD,
            toolCalls = listOf(AiToolCall("d_1", "delete_entity", """{"entity_id":"ent_player"}""")),
        )
        val cs = batch.stagedChangeSet
        assertNotNull(cs)
        assertTrue(cs!!.hasDestructiveOperations)

        val blocked = executor.applyChangeSet(cs, confirmDestructive = false)
        assertTrue(blocked is ApplyChangeSetResult.RequiresDestructiveConfirmation)
        assertFalse("Entity must not be deleted without explicit confirmation", deleted)
    }

    @Test
    fun secretsAreRedactedAcrossPromptsContextAndRepositoryAuditTrail() = runTest {
        val leaked = "Use key sk-or-v1-secretkey1234567890 and Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9 and api_key=supersecretapikey12345"
        val redacted = SecretRedactor.redact(leaked)
        assertFalse(redacted.contains("secretkey1234567890"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertFalse(redacted.contains("supersecretapikey12345"))

        val messages = ContextBuilder.buildMessages(
            mode = AiStudioMode.ASK,
            snapshot = ProjectContextSnapshot(projectName = "Demo", scriptLogsJson = leaked),
            history = emptyList(),
            userPrompt = leaked,
        )
        assertTrue(messages.none { it.content.contains("secretkey1234567890") })
        assertTrue(messages.none { it.content.contains("supersecretapikey12345") })

        val repo = InMemoryAiChatRepository()
        val session = repo.getOrCreateDefaultSession("Demo", "ASK", "OPENROUTER_FREE", "qwen:free")
        repo.appendMessage(session.id, "USER", leaked)
        repo.recordAuditEvent(session.id, "TEST", leaked)

        val storedMsg = repo.getMessagesOnce(session.id).single()
        assertFalse(storedMsg.content.contains("secretkey1234567890"))
        assertFalse(repo.auditEvents.value.single().detail.contains("secretkey1234567890"))
    }

    @Test
    fun freeModelPolicyAndSsrfGuardRejectPaidModelsAndMetadataUrls() {
        val now = 1_700_000_000_000L
        val paidModel = AiModelDescriptor(
            id = "openai/gpt-4o",
            name = "Paid Model",
            provider = AiProviderKind.OPENROUTER_FREE,
            pricing = ModelPricing(prompt = "0.000005", completion = "0.000015"),
            fetchedAtEpochMs = now,
            expiresAtEpochMs = now + 60_000L,
        )
        assertTrue(FreeModelPolicy.verify(paidModel, nowEpochMs = now) is PolicyDecision.Blocked)

        val conditionalFree = paidModel.copy(
            id = "vendor/trick:free",
            pricing = ModelPricing(prompt = "0", completion = "0", hasConditionalOverrides = true),
        )
        assertTrue(FreeModelPolicy.verify(conditionalFree, nowEpochMs = now) is PolicyDecision.Blocked)

        val staleFree = paidModel.copy(
            id = "qwen/qwen3:free",
            pricing = ModelPricing(prompt = "0", completion = "0"),
            expiresAtEpochMs = now - 1L,
        )
        assertTrue(FreeModelPolicy.verify(staleFree, nowEpochMs = now) is PolicyDecision.Blocked)

        val ssrfUrls = listOf(
            "http://169.254.169.254/latest/meta-data/",
            "http://8.8.8.8:11434",
            "http://127.0.0.1@evil.com:11434",
            "file:///etc/passwd",
            "https://openrouter.ai/api/v1",
        )
        for (url in ssrfUrls) {
            try {
                LocalNetworkGuard.requireAllowedOllamaUrl(url)
                fail("SSRF/public URL '$url' should have been rejected")
            } catch (_: FreePolicyViolationException) {
                // Expected fail-closed rejection
            }
        }
    }

    @Test
    fun atomicProjectStoreRecoversBackupQuarantinesCorruptAndBreaksBootLoops() {
        val tmpDir: File = Files.createTempDirectory("rge_recovery_test_").toFile()
        try {
            var fakeNow = 10_000L
            val store = AtomicProjectStore(
                rootDir = tmpDir,
                maxBootLoopCrashes = 3,
                clockMs = {
                    fakeNow += 100L
                    fakeNow
                },
            )

            // 1. Clean save + second save rotates primary -> backup.
            val v1 = "VALID_RGE_V1".toByteArray()
            val v2 = "VALID_RGE_V2".toByteArray()
            assertTrue(store.saveAtomic(v1))
            assertTrue(store.saveAtomic(v2))
            assertTrue(store.primaryFile.exists())
            assertTrue(store.backupFile.exists())

            // 2. Corrupt primary -> falls back to backup (v1) and quarantines corrupt primary.
            store.primaryFile.writeBytes("CORRUPT_TRUNCATED".toByteArray())
            val s1 = store.beginSession()
            assertFalse(s1.uncleanPreviousShutdown)

            var loadedPayload: String? = null
            val outcome1 = store.recoverProject(s1) { bytes ->
                val text = bytes.toString(Charsets.UTF_8)
                if (text.startsWith("VALID_RGE_")) {
                    loadedPayload = text
                    true
                } else {
                    false
                }
            }
            assertTrue("Expected backup recovery, got $outcome1", outcome1 is RecoveryOutcome.RecoveredBackup)
            assertEquals("VALID_RGE_V1", loadedPayload)
            assertNotNull((outcome1 as RecoveryOutcome.RecoveredBackup).quarantinedFile)

            // 3. Simulate 3 consecutive unclean crashes -> boot-loop guard trips safe-mode starter fallback.
            val c1 = store.beginSession()
            assertTrue(c1.uncleanPreviousShutdown)
            assertEquals(1, c1.consecutiveCrashes)
            assertFalse(c1.safeModeBootLoopGuard)

            val c2 = store.beginSession()
            assertEquals(2, c2.consecutiveCrashes)
            assertFalse(c2.safeModeBootLoopGuard)

            val c3 = store.beginSession()
            assertEquals(3, c3.consecutiveCrashes)
            assertTrue(c3.safeModeBootLoopGuard)

            val outcomeSafe = store.recoverProject(c3) { true }
            assertTrue(outcomeSafe is RecoveryOutcome.SafeModeStarterFallback)

            // 4. Clean shutdown clears sentinel and resets crash counter.
            store.markCleanShutdown()
            val cleanNext = store.beginSession()
            assertFalse(cleanNext.uncleanPreviousShutdown)
            assertEquals(0, cleanNext.consecutiveCrashes)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
