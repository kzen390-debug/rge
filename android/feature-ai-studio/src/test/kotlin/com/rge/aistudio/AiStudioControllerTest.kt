package com.rge.aistudio

import com.rge.ai.AiRouterService
import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.ModelPricing
import com.rge.ai.policy.QuotaSnapshot
import com.rge.ai.provider.AiProviderAdapter
import com.rge.ai.security.InMemoryCredentialVault
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.data.InMemoryAiChatRepository
import com.rge.aistudio.ui.AiStudioController
import com.rge.aistudio.ui.AiStudioMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AiStudioControllerTest {

    private val fixedNow = 1_700_000_000_000L

    private fun fakeAdapter(
        provider: AiProviderKind,
        modelId: String,
        replyChunks: List<AiChatChunk>,
    ): AiProviderAdapter = object : AiProviderAdapter {
        override val kind: AiProviderKind = provider

        override suspend fun discoverFreeModels(): List<AiModelDescriptor> = listOf(
            AiModelDescriptor(
                id = modelId,
                name = modelId,
                provider = provider,
                pricing = if (provider == AiProviderKind.OPENROUTER_FREE) {
                    ModelPricing("0", "0", "0", "0", "0", false)
                } else {
                    null
                },
                fetchedAtEpochMs = fixedNow,
                expiresAtEpochMs = fixedNow + FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
            ),
        )

        override suspend fun fetchQuota(): QuotaSnapshot = QuotaSnapshot(
            provider = provider,
            isFreeTier = true,
            requestsPerMinuteLimit = if (provider == AiProviderKind.OPENROUTER_FREE) 20 else null,
            requestsPerDayLimit = if (provider == AiProviderKind.OPENROUTER_FREE) 50 else null,
            fetchedAtEpochMs = fixedNow,
        )

        override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> =
            flowOf(*replyChunks.toTypedArray())
    }

    @Test
    fun requiresCloudPrivacyConsentBeforeSendingToOpenRouterAndPersistsReply() = runTest {
        val vault = InMemoryCredentialVault(
            openRouterKey = "sk-or-test-key-1234567890",
            activeProvider = AiProviderKind.OPENROUTER_FREE,
            privacyConsent = false,
        )
        val router = AiRouterService(
            vault = vault,
            openRouterAdapter = fakeAdapter(
                provider = AiProviderKind.OPENROUTER_FREE,
                modelId = "qwen/qwen3:free",
                replyChunks = listOf(
                    AiChatChunk.TextDelta("Add a sensor "),
                    AiChatChunk.TextDelta("to ent_coin."),
                    AiChatChunk.Done("stop"),
                ),
            ),
            ollamaAdapter = fakeAdapter(
                provider = AiProviderKind.OLLAMA_LOCAL,
                modelId = "qwen2.5-coder:7b",
                replyChunks = emptyList(),
            ),
            clockMs = { fixedNow },
        )
        val repo = InMemoryAiChatRepository(clockMs = { fixedNow })
        val controller = AiStudioController(
            router = router,
            repository = repo,
            scope = backgroundScope,
            snapshotProvider = { ProjectContextSnapshot(projectName = "Starter Platformer") },
        )

        controller.initialize("Starter Platformer")
        advanceUntilIdle()

        // Sending before consent opens the privacy consent dialog and persists nothing yet.
        controller.sendPrompt("How do I add a coin? key=sk-or-v1-leakedkey1234567890")
        advanceUntilIdle()
        assertTrue(controller.uiState.value.showPrivacyConsentDialog)
        assertTrue(controller.uiState.value.messages.isEmpty())

        // Granting consent automatically resumes the pending prompt, redacts secrets, and streams reply.
        controller.grantCloudPrivacyConsentAndResume()
        advanceUntilIdle()

        val state = controller.uiState.value
        assertFalse(state.showPrivacyConsentDialog)
        assertTrue(state.hasCloudPrivacyConsent)
        assertEquals(2, state.messages.size)
        assertTrue(state.messages[0].content.contains("[REDACTED_OPENROUTER_KEY]"))
        assertEquals("Add a sensor to ent_coin.", state.messages[1].content)
    }

    @Test
    fun localOllamaStreamsOfflineWithoutCloudConsentAndSupportsModeSwitching() = runTest {
        val vault = InMemoryCredentialVault(
            activeProvider = AiProviderKind.OLLAMA_LOCAL,
            privacyConsent = false,
        )
        val router = AiRouterService(
            vault = vault,
            openRouterAdapter = fakeAdapter(AiProviderKind.OPENROUTER_FREE, "free", emptyList()),
            ollamaAdapter = fakeAdapter(
                provider = AiProviderKind.OLLAMA_LOCAL,
                modelId = "qwen2.5-coder:7b",
                replyChunks = listOf(
                    AiChatChunk.TextDelta("Plan ready."),
                    AiChatChunk.Done("stop"),
                ),
            ),
            clockMs = { fixedNow },
        )
        val repo = InMemoryAiChatRepository(clockMs = { fixedNow })
        val controller = AiStudioController(
            router = router,
            repository = repo,
            scope = backgroundScope,
            snapshotProvider = { ProjectContextSnapshot(projectName = "Offline Game") },
        )

        controller.initialize("Offline Game")
        advanceUntilIdle()

        controller.setMode(AiStudioMode.PLAN)
        controller.sendPrompt("Plan jump physics")
        advanceUntilIdle()

        val state = controller.uiState.value
        assertEquals(AiStudioMode.PLAN, state.mode)
        assertFalse(state.showPrivacyConsentDialog)
        assertEquals(2, state.messages.size)
        assertEquals("Plan ready.", state.messages[1].content)
    }
}
