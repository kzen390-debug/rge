package com.rge.ai

import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiChatResponse
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.QuotaSnapshot
import com.rge.ai.provider.AiProviderAdapter
import com.rge.ai.provider.OllamaLocalAdapter
import com.rge.ai.provider.OpenCodeZenAdapter
import com.rge.ai.provider.OpenRouterFreeAdapter
import com.rge.ai.security.CredentialVault
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thrown when a cloud AI request is attempted before the user has granted explicit privacy consent.
 */
class CloudPrivacyConsentRequiredException :
    SecurityException("Explicit user privacy consent is required before sending project context to cloud AI providers.")

/**
 * Unified AI Studio router coordinating strictly free-only providers ([OpenRouterFreeAdapter] and
 * [OllamaLocalAdapter]), 6-hour catalog caching, [FreeModelPolicy] enforcement, and cloud privacy consent.
 */
class AiRouterService(
    val vault: CredentialVault,
    private val openRouterAdapter: AiProviderAdapter = OpenRouterFreeAdapter(
        apiKeyProvider = { vault.getOpenRouterApiKey() },
    ),
    private val ollamaAdapter: AiProviderAdapter = OllamaLocalAdapter(
        baseUrlProvider = { vault.getOllamaBaseUrl() },
    ),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val openCodeZenAdapter: AiProviderAdapter = OpenCodeZenAdapter(
        apiKeyProvider = { vault.getOpenCodeApiKey() },
    ),
) {
    private val cacheMutex = Mutex()
    private val catalogCache = mutableMapOf<AiProviderKind, List<AiModelDescriptor>>()

    fun adapterFor(provider: AiProviderKind): AiProviderAdapter = when (provider) {
        AiProviderKind.OPENROUTER_FREE -> openRouterAdapter
        AiProviderKind.OPENCODE_ZEN -> openCodeZenAdapter
        AiProviderKind.OLLAMA_LOCAL -> ollamaAdapter
    }

    /**
     * Returns verified free models for [provider], using the in-memory cache while all entries
     * remain fresh under [FreeModelPolicy] (default 6-hour TTL), or refreshing dynamically.
     */
    suspend fun discoverFreeModels(
        provider: AiProviderKind? = null,
        forceRefresh: Boolean = false,
    ): List<AiModelDescriptor> {
        val target = provider ?: vault.getActiveProvider()
        val now = clockMs()
        val endpointUrl = if (target == AiProviderKind.OLLAMA_LOCAL) vault.getOllamaBaseUrl() else null

        if (!forceRefresh) {
            val cached = cacheMutex.withLock { catalogCache[target] }
            if (!cached.isNullOrEmpty()) {
                val stillFresh = FreeModelPolicy.filterAllowed(cached, nowEpochMs = now, endpointUrl = endpointUrl)
                if (stillFresh.size == cached.size) {
                    return stillFresh
                }
            }
        }

        val discovered = adapterFor(target).discoverFreeModels()
        val verified = FreeModelPolicy.filterAllowed(discovered, nowEpochMs = now, endpointUrl = endpointUrl)
        cacheMutex.withLock {
            catalogCache[target] = verified
        }
        return verified
    }

    suspend fun fetchQuota(provider: AiProviderKind? = null): QuotaSnapshot {
        val target = provider ?: vault.getActiveProvider()
        return adapterFor(target).fetchQuota()
    }

    /**
     * Streams chat output after enforcing:
     * 1. Explicit cloud privacy consent for `OPENROUTER_FREE` (not required for local/LAN Ollama).
     * 2. Fail-closed [FreeModelPolicy.requireAllowed] verification.
     */
    fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        if (model.provider != AiProviderKind.OLLAMA_LOCAL && !vault.hasCloudPrivacyConsent()) {
            throw CloudPrivacyConsentRequiredException()
        }
        val endpointUrl = if (model.provider == AiProviderKind.OLLAMA_LOCAL) {
            vault.getOllamaBaseUrl()
        } else {
            null
        }
        FreeModelPolicy.requireAllowed(model, nowEpochMs = clockMs(), endpointUrl = endpointUrl)

        adapterFor(model.provider).streamChat(model, request).collect { chunk ->
            emit(chunk)
        }
    }

    suspend fun completeChat(model: AiModelDescriptor, request: AiChatRequest): AiChatResponse {
        if (model.provider != AiProviderKind.OLLAMA_LOCAL && !vault.hasCloudPrivacyConsent()) {
            throw CloudPrivacyConsentRequiredException()
        }
        val endpointUrl = if (model.provider == AiProviderKind.OLLAMA_LOCAL) {
            vault.getOllamaBaseUrl()
        } else {
            null
        }
        FreeModelPolicy.requireAllowed(model, nowEpochMs = clockMs(), endpointUrl = endpointUrl)
        return adapterFor(model.provider).completeChat(model, request)
    }
}
