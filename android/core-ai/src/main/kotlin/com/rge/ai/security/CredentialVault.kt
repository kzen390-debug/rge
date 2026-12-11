package com.rge.ai.security

import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.LocalNetworkGuard

/**
 * Secure storage contract for BYOK AI credentials, local Ollama URL, active provider selection,
 * and explicit cloud privacy consent.
 *
 * Keys MUST NEVER be written into `.rge` archives, chat logs, or diagnostic exports.
 */
interface CredentialVault {
    suspend fun saveOpenRouterApiKey(apiKey: String)
    suspend fun getOpenRouterApiKey(): String?
    suspend fun clearOpenRouterApiKey()

    suspend fun saveOpenCodeApiKey(apiKey: String) {}
    suspend fun getOpenCodeApiKey(): String? = null
    suspend fun clearOpenCodeApiKey() {}

    suspend fun saveOllamaBaseUrl(url: String)
    suspend fun getOllamaBaseUrl(): String

    suspend fun getActiveProvider(): AiProviderKind
    suspend fun setActiveProvider(provider: AiProviderKind)

    suspend fun hasCloudPrivacyConsent(): Boolean
    suspend fun setCloudPrivacyConsent(granted: Boolean)

    /**
     * Returns a non-sensitive diagnostic summary (never exposes raw API keys).
     */
    suspend fun redactedSummary(): String
}

/**
 * In-memory implementation for deterministic JVM unit tests and headless tooling.
 */
class InMemoryCredentialVault(
    private var openRouterKey: String? = null,
    private var openCodeKey: String? = null,
    private var ollamaUrl: String = LocalNetworkGuard.DEFAULT_OLLAMA_URL,
    private var activeProvider: AiProviderKind = AiProviderKind.OPENROUTER_FREE,
    private var privacyConsent: Boolean = false,
) : CredentialVault {

    override suspend fun saveOpenRouterApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        openRouterKey = trimmed.ifEmpty { null }
    }

    override suspend fun getOpenRouterApiKey(): String? = openRouterKey

    override suspend fun clearOpenRouterApiKey() {
        openRouterKey = null
    }

    override suspend fun saveOpenCodeApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        openCodeKey = trimmed.ifEmpty { null }
    }

    override suspend fun getOpenCodeApiKey(): String? = openCodeKey

    override suspend fun clearOpenCodeApiKey() {
        openCodeKey = null
    }

    override suspend fun saveOllamaBaseUrl(url: String) {
        ollamaUrl = LocalNetworkGuard.requireAllowedOllamaUrl(url)
    }

    override suspend fun getOllamaBaseUrl(): String = ollamaUrl

    override suspend fun getActiveProvider(): AiProviderKind = activeProvider

    override suspend fun setActiveProvider(provider: AiProviderKind) {
        activeProvider = provider
    }

    override suspend fun hasCloudPrivacyConsent(): Boolean = privacyConsent

    override suspend fun setCloudPrivacyConsent(granted: Boolean) {
        privacyConsent = granted
    }

    override suspend fun redactedSummary(): String {
        val keyStatus = if (openRouterKey.isNullOrBlank()) "unset" else "configured(redacted)"
        return "provider=$activeProvider, openrouter_key=$keyStatus, ollama_url=$ollamaUrl, consent=$privacyConsent"
    }
}
