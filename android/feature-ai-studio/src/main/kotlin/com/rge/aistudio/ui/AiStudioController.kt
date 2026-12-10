package com.rge.aistudio.ui

import com.rge.ai.AiRouterService
import com.rge.ai.CloudPrivacyConsentRequiredException
import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.FreePolicyViolationException
import com.rge.ai.policy.LocalNetworkGuard
import com.rge.ai.policy.QuotaSnapshot
import com.rge.aistudio.context.ContextBuilder
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.data.AiChatRepository
import com.rge.aistudio.data.AiMessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiStudioUiState(
    val sessionId: String = "",
    val projectName: String = "Untitled",
    val mode: AiStudioMode = AiStudioMode.ASK,
    val activeProvider: AiProviderKind = AiProviderKind.OPENROUTER_FREE,
    val availableModels: List<AiModelDescriptor> = emptyList(),
    val selectedModelId: String = "",
    val messages: List<AiMessageEntity> = emptyList(),
    val quota: QuotaSnapshot? = null,
    val isLoadingModels: Boolean = false,
    val isStreaming: Boolean = false,
    val hasOpenRouterKey: Boolean = false,
    val ollamaBaseUrl: String = LocalNetworkGuard.DEFAULT_OLLAMA_URL,
    val hasCloudPrivacyConsent: Boolean = false,
    val showPrivacyConsentDialog: Boolean = false,
    val pendingPromptAfterConsent: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Stateful controller for RGE AI Studio UI, coordinating Room persistence, [ContextBuilder],
 * [AiRouterService], provider switching, verified-free model selection, and privacy consent.
 */
class AiStudioController(
    private val router: AiRouterService,
    private val repository: AiChatRepository,
    private val scope: CoroutineScope,
    private val snapshotProvider: () -> ProjectContextSnapshot,
) {
    private val _uiState = MutableStateFlow(AiStudioUiState())
    val uiState: StateFlow<AiStudioUiState> = _uiState.asStateFlow()

    private var messagesJob: Job? = null
    private var streamingJob: Job? = null

    fun initialize(projectKey: String) {
        scope.launch {
            val provider = router.vault.getActiveProvider()
            val hasKey = !router.vault.getOpenRouterApiKey().isNullOrBlank()
            val ollamaUrl = router.vault.getOllamaBaseUrl()
            val consent = router.vault.hasCloudPrivacyConsent()

            val session = repository.getOrCreateDefaultSession(
                projectKey = projectKey,
                mode = AiStudioMode.ASK.name,
                provider = provider.name,
                modelId = "",
            )

            _uiState.update {
                it.copy(
                    sessionId = session.id,
                    projectName = projectKey,
                    mode = AiStudioMode.fromWire(session.mode),
                    activeProvider = provider,
                    selectedModelId = session.modelId,
                    hasOpenRouterKey = hasKey,
                    ollamaBaseUrl = ollamaUrl,
                    hasCloudPrivacyConsent = consent,
                )
            }

            messagesJob?.cancel()
            messagesJob = scope.launch {
                repository.observeMessages(session.id).collect { persisted ->
                    _uiState.update { it.copy(messages = persisted) }
                }
            }

            refreshCatalogAndQuota(forceRefresh = false)
        }
    }

    fun setMode(mode: AiStudioMode) {
        _uiState.update { it.copy(mode = mode) }
        val state = _uiState.value
        if (state.sessionId.isNotEmpty()) {
            scope.launch {
                repository.updateSessionMeta(
                    sessionId = state.sessionId,
                    mode = mode.name,
                    provider = state.activeProvider.name,
                    modelId = state.selectedModelId,
                )
            }
        }
    }

    fun selectModel(modelId: String) {
        _uiState.update { it.copy(selectedModelId = modelId, errorMessage = null) }
        val state = _uiState.value
        if (state.sessionId.isNotEmpty()) {
            scope.launch {
                repository.updateSessionMeta(
                    sessionId = state.sessionId,
                    mode = state.mode.name,
                    provider = state.activeProvider.name,
                    modelId = modelId,
                )
                repository.recordAuditEvent(
                    sessionId = state.sessionId,
                    eventType = "MODEL_SWITCH",
                    detail = "Selected verified-free model: $modelId (${state.activeProvider})",
                )
            }
        }
    }

    fun switchProvider(provider: AiProviderKind) {
        scope.launch {
            router.vault.setActiveProvider(provider)
            _uiState.update {
                it.copy(
                    activeProvider = provider,
                    availableModels = emptyList(),
                    selectedModelId = "",
                    errorMessage = null,
                    statusMessage = "Switched to ${providerLabel(provider)}",
                )
            }
            refreshCatalogAndQuota(forceRefresh = true)
        }
    }

    fun saveOpenRouterKey(rawKey: String) {
        scope.launch {
            router.vault.saveOpenRouterApiKey(rawKey)
            val hasKey = !router.vault.getOpenRouterApiKey().isNullOrBlank()
            _uiState.update {
                it.copy(
                    hasOpenRouterKey = hasKey,
                    statusMessage = if (hasKey) "OpenRouter key encrypted in Keystore" else "OpenRouter key cleared",
                    errorMessage = null,
                )
            }
            if (_uiState.value.activeProvider == AiProviderKind.OPENROUTER_FREE) {
                refreshCatalogAndQuota(forceRefresh = true)
            }
        }
    }

    fun saveOllamaUrl(rawUrl: String) {
        scope.launch {
            try {
                router.vault.saveOllamaBaseUrl(rawUrl)
                val normalized = router.vault.getOllamaBaseUrl()
                _uiState.update {
                    it.copy(
                        ollamaBaseUrl = normalized,
                        statusMessage = "Saved LAN Ollama URL: $normalized",
                        errorMessage = null,
                    )
                }
                if (_uiState.value.activeProvider == AiProviderKind.OLLAMA_LOCAL) {
                    refreshCatalogAndQuota(forceRefresh = true)
                }
            } catch (ex: FreePolicyViolationException) {
                _uiState.update { it.copy(errorMessage = ex.detail) }
                val sid = _uiState.value.sessionId
                if (sid.isNotEmpty()) {
                    repository.recordAuditEvent(sid, "POLICY_BLOCK", ex.detail)
                }
            }
        }
    }

    fun refreshCatalogAndQuota(forceRefresh: Boolean = true) {
        scope.launch {
            val provider = _uiState.value.activeProvider
            _uiState.update { it.copy(isLoadingModels = true, errorMessage = null) }
            val models = runCatching {
                router.discoverFreeModels(provider = provider, forceRefresh = forceRefresh)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingModels = false,
                        errorMessage = err.message ?: "Failed to load free model catalog",
                    )
                }
            }.getOrNull() ?: return@launch

            val quota = runCatching { router.fetchQuota(provider = provider) }.getOrNull()
            val currentSelected = _uiState.value.selectedModelId
            val resolvedSelected = if (models.any { it.id == currentSelected }) {
                currentSelected
            } else {
                models.firstOrNull()?.id.orEmpty()
            }

            _uiState.update {
                it.copy(
                    availableModels = models,
                    selectedModelId = resolvedSelected,
                    quota = quota,
                    isLoadingModels = false,
                )
            }
        }
    }

    fun grantCloudPrivacyConsentAndResume() {
        scope.launch {
            router.vault.setCloudPrivacyConsent(true)
            val pending = _uiState.value.pendingPromptAfterConsent
            val sid = _uiState.value.sessionId
            if (sid.isNotEmpty()) {
                repository.recordAuditEvent(sid, "PRIVACY_CONSENT", "User granted cloud AI privacy consent")
            }
            _uiState.update {
                it.copy(
                    hasCloudPrivacyConsent = true,
                    showPrivacyConsentDialog = false,
                    pendingPromptAfterConsent = null,
                    errorMessage = null,
                )
            }
            if (!pending.isNullOrBlank()) {
                sendPrompt(pending)
            }
        }
    }

    fun dismissPrivacyConsentDialog() {
        _uiState.update {
            it.copy(
                showPrivacyConsentDialog = false,
                pendingPromptAfterConsent = null,
            )
        }
    }

    fun sendPrompt(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _uiState.value.isStreaming) return

        val state = _uiState.value
        if (state.activeProvider == AiProviderKind.OPENROUTER_FREE && !state.hasCloudPrivacyConsent) {
            _uiState.update {
                it.copy(
                    showPrivacyConsentDialog = true,
                    pendingPromptAfterConsent = prompt,
                )
            }
            return
        }

        val model = state.availableModels.firstOrNull { it.id == state.selectedModelId }
            ?: state.availableModels.firstOrNull()
        if (model == null) {
            _uiState.update {
                it.copy(errorMessage = "No verified free model available. Refresh catalog or switch to Local Ollama.")
            }
            return
        }

        streamingJob?.cancel()
        streamingJob = scope.launch {
            val sessionId = _uiState.value.sessionId.ifBlank {
                val s = repository.getOrCreateDefaultSession(
                    projectKey = _uiState.value.projectName,
                    mode = _uiState.value.mode.name,
                    provider = _uiState.value.activeProvider.name,
                    modelId = model.id,
                )
                _uiState.update { it.copy(sessionId = s.id) }
                s.id
            }

            val priorHistory = repository.getMessagesOnce(sessionId)
            repository.appendMessage(sessionId, AiMessageRole.USER.name, prompt)
            val assistantMsgId = repository.appendMessage(sessionId, AiMessageRole.ASSISTANT.name, "")

            _uiState.update { it.copy(isStreaming = true, errorMessage = null) }

            val requestMessages = ContextBuilder.buildMessages(
                mode = _uiState.value.mode,
                snapshot = snapshotProvider(),
                history = priorHistory,
                userPrompt = prompt,
            )

            val buffer = StringBuilder()
            try {
                router.streamChat(model, AiChatRequest(messages = requestMessages)).collect { chunk ->
                    when (chunk) {
                        is AiChatChunk.TextDelta -> {
                            buffer.append(chunk.text)
                            repository.updateMessage(assistantMsgId, buffer.toString(), isError = false)
                        }
                        is AiChatChunk.ToolCallDelta -> {
                            buffer.append("\n[Proposed Tool: ${chunk.toolCall.name}(${chunk.toolCall.argumentsJson})]")
                            repository.updateMessage(assistantMsgId, buffer.toString(), isError = false)
                        }
                        is AiChatChunk.Done -> {
                            if (buffer.isEmpty()) {
                                repository.updateMessage(assistantMsgId, "(No text output)", isError = false)
                            }
                        }
                        is AiChatChunk.Error -> {
                            repository.updateMessage(assistantMsgId, chunk.message, isError = true)
                            _uiState.update { it.copy(errorMessage = chunk.message) }
                            if (chunk.isQuotaExhausted) {
                                repository.recordAuditEvent(sessionId, "QUOTA_WARNING", chunk.message)
                            }
                        }
                    }
                }
            } catch (_: CloudPrivacyConsentRequiredException) {
                repository.updateMessage(assistantMsgId, "Cloud privacy consent required.", isError = true)
                _uiState.update {
                    it.copy(
                        showPrivacyConsentDialog = true,
                        pendingPromptAfterConsent = prompt,
                    )
                }
            } catch (ex: FreePolicyViolationException) {
                repository.updateMessage(assistantMsgId, ex.message ?: "Blocked by FreeModelPolicy", isError = true)
                repository.recordAuditEvent(sessionId, "POLICY_BLOCK", ex.detail)
                _uiState.update { it.copy(errorMessage = ex.message) }
            } catch (ex: Exception) {
                val msg = ex.message ?: "AI request failed"
                repository.updateMessage(assistantMsgId, msg, isError = true)
                _uiState.update { it.copy(errorMessage = msg) }
            } finally {
                _uiState.update { it.copy(isStreaming = false) }
            }
        }
    }

    fun cancelStreaming() {
        streamingJob?.cancel()
        streamingJob = null
        _uiState.update { it.copy(isStreaming = false, statusMessage = "Generation cancelled") }
    }

    fun clearConversation() {
        val sid = _uiState.value.sessionId
        if (sid.isEmpty()) return
        scope.launch {
            repository.clearSessionMessages(sid)
            _uiState.update { it.copy(statusMessage = "Cleared conversation", errorMessage = null) }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun providerLabel(provider: AiProviderKind): String = when (provider) {
        AiProviderKind.OPENROUTER_FREE -> "OpenRouter (Free)"
        AiProviderKind.OLLAMA_LOCAL -> "Local Ollama (LAN)"
    }
}
