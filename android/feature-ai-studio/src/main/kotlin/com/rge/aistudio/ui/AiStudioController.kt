package com.rge.aistudio.ui

import com.rge.ai.AiRouterService
import com.rge.ai.local.DownloadedLocalModel
import com.rge.ai.local.HfGgufFile
import com.rge.ai.local.HfModelSummary
import com.rge.ai.local.HuggingFaceModelRepository
import com.rge.ai.CloudPrivacyConsentRequiredException
import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiMessage
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.FreePolicyViolationException
import com.rge.ai.policy.LocalNetworkGuard
import com.rge.ai.policy.QuotaSnapshot
import com.rge.aistudio.agent.AiToolRegistry
import com.rge.aistudio.agent.ApplyChangeSetResult
import com.rge.aistudio.agent.ProjectAgentExecutor
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.agent.ProjectCheckpointManager
import com.rge.aistudio.agent.ProjectCheckpointSummary
import com.rge.aistudio.agent.ReadOnlySnapshotGateway
import com.rge.aistudio.agent.StagedChangeSet
import com.rge.aistudio.context.ContextBuilder
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.data.AiChatRepository
import com.rge.aistudio.data.AiMessageEntity
import com.rge.aistudio.testing.BoundedSelfRepairLoop
import com.rge.aistudio.testing.SelfRepairResult
import com.rge.aistudio.testing.TestSuiteReportParser
import com.rge.aistudio.testing.VerificationEvidence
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
    val hasOpenCodeKey: Boolean = false,
    val ollamaBaseUrl: String = LocalNetworkGuard.DEFAULT_OLLAMA_URL,
    val hfQuery: String = "",
    val hfResults: List<HfModelSummary> = emptyList(),
    val hfIsSearching: Boolean = false,
    val hfSelectedRepoId: String? = null,
    val hfFiles: List<HfGgufFile> = emptyList(),
    val hfIsLoadingFiles: Boolean = false,
    val hfDownloadingFile: String? = null,
    val hfDownloadProgress: Float = 0f,
    val hfDownloadBytes: Long = 0L,
    val hfTotalBytes: Long = 0L,
    val downloadedLocalModels: List<DownloadedLocalModel> = emptyList(),
    val hfError: String? = null,
    val hasCloudPrivacyConsent: Boolean = false,
    val showPrivacyConsentDialog: Boolean = false,
    val pendingPromptAfterConsent: String? = null,
    val pendingChangeSet: StagedChangeSet? = null,
    val showDestructiveConfirmDialog: Boolean = false,
    val destructiveTargets: List<String> = emptyList(),
    val checkpoints: List<ProjectCheckpointSummary> = emptyList(),
    val verificationEvidence: VerificationEvidence = VerificationEvidence(),
    val isRunningTests: Boolean = false,
    val isRepairing: Boolean = false,
    val repairAttempt: Int = 0,
    val repairToolCallsUsed: Int = 0,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Stateful controller for RGE AI Studio UI, coordinating Room persistence, [ContextBuilder],
 * [AiRouterService], mode-gated [ProjectAgentExecutor], staged diff approval,
 * automatic pre-change `.rge` checkpoints, deterministic testing, and bounded 3-attempt self-repair.
 */
class AiStudioController(
    private val router: AiRouterService,
    private val repository: AiChatRepository,
    private val scope: CoroutineScope,
    private val snapshotProvider: () -> ProjectContextSnapshot,
    private val agentGateway: ProjectAgentGateway = ReadOnlySnapshotGateway(snapshotProvider),
    checkpointManager: ProjectCheckpointManager = ProjectCheckpointManager(),
    private val localModelRepo: HuggingFaceModelRepository? = null,
) {
    private val agentExecutor = ProjectAgentExecutor(
        gateway = agentGateway,
        checkpointManager = checkpointManager,
    )
    private val selfRepairLoop = BoundedSelfRepairLoop(
        router = router,
        gateway = agentGateway,
        executor = agentExecutor,
    )

    private val _uiState = MutableStateFlow(AiStudioUiState())
    val uiState: StateFlow<AiStudioUiState> = _uiState.asStateFlow()

    private var messagesJob: Job? = null
    private var streamingJob: Job? = null
    private var hfDownloadJob: Job? = null

    companion object {
        private const val MAX_TOOL_ROUNDS = 3
    }

    fun initialize(projectKey: String) {
        scope.launch {
            val provider = router.vault.getActiveProvider()
            val hasKey = !router.vault.getOpenRouterApiKey().isNullOrBlank()
            val hasCodeKey = !router.vault.getOpenCodeApiKey().isNullOrBlank()
            val ollamaUrl = router.vault.getOllamaBaseUrl()
            val consent = router.vault.hasCloudPrivacyConsent()
            val downloaded = localModelRepo?.listDownloadedModels().orEmpty()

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
                    hasOpenCodeKey = hasCodeKey,
                    ollamaBaseUrl = ollamaUrl,
                    downloadedLocalModels = downloaded,
                    hasCloudPrivacyConsent = consent,
                    checkpoints = agentExecutor.checkpointManager.listCheckpoints(),
                )
            }

            messagesJob?.cancel()
            messagesJob = scope.launch {
                repository.observeMessages(session.id).collect { persisted ->
                    _uiState.update { it.copy(messages = persisted) }
                }
            }

            refreshCatalogAndQuotaInternal(forceRefresh = false)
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

    fun saveOpenCodeKey(rawKey: String) {
        scope.launch {
            router.vault.saveOpenCodeApiKey(rawKey)
            val hasKey = !router.vault.getOpenCodeApiKey().isNullOrBlank()
            _uiState.update {
                it.copy(
                    hasOpenCodeKey = hasKey,
                    statusMessage = if (hasKey) "OpenCode Zen key encrypted in Keystore" else "OpenCode Zen key cleared",
                    errorMessage = null,
                )
            }
            if (_uiState.value.activeProvider == AiProviderKind.OPENCODE_ZEN) {
                refreshCatalogAndQuota(forceRefresh = true)
            }
        }
    }

    fun searchHuggingFaceModels(query: String = _uiState.value.hfQuery) {
        val repo = localModelRepo ?: return
        scope.launch {
            _uiState.update {
                it.copy(
                    hfQuery = query,
                    hfIsSearching = true,
                    hfError = null,
                    hfSelectedRepoId = null,
                    hfFiles = emptyList(),
                )
            }
            runCatching { repo.searchGgufModels(query = query) }
                .onSuccess { list ->
                    _uiState.update { it.copy(hfResults = list, hfIsSearching = false) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            hfIsSearching = false,
                            hfError = err.message ?: "Hugging Face search failed",
                        )
                    }
                }
        }
    }

    fun selectHuggingFaceRepo(repoId: String) {
        val repo = localModelRepo ?: return
        scope.launch {
            _uiState.update {
                it.copy(
                    hfSelectedRepoId = repoId,
                    hfIsLoadingFiles = true,
                    hfFiles = emptyList(),
                    hfError = null,
                )
            }
            runCatching { repo.fetchGgufFiles(repoId) }
                .onSuccess { files ->
                    _uiState.update { it.copy(hfFiles = files, hfIsLoadingFiles = false) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            hfIsLoadingFiles = false,
                            hfError = err.message ?: "Failed to load GGUF files",
                        )
                    }
                }
        }
    }

    fun downloadHuggingFaceFile(repoId: String, fileName: String) {
        val repo = localModelRepo ?: return
        hfDownloadJob?.cancel()
        hfDownloadJob = scope.launch {
            _uiState.update {
                it.copy(
                    hfDownloadingFile = fileName,
                    hfDownloadProgress = 0f,
                    hfDownloadBytes = 0L,
                    hfTotalBytes = 0L,
                    hfError = null,
                )
            }
            runCatching {
                repo.downloadGgufModel(repoId, fileName) { downloaded, total ->
                    val pct = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    _uiState.update {
                        it.copy(
                            hfDownloadProgress = pct,
                            hfDownloadBytes = downloaded,
                            hfTotalBytes = total,
                        )
                    }
                }
            }.onSuccess { savedFile ->
                _uiState.update {
                    it.copy(
                        hfDownloadingFile = null,
                        hfDownloadProgress = 1f,
                        downloadedLocalModels = repo.listDownloadedModels(),
                        statusMessage = "Downloaded ${savedFile.name}",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        hfDownloadingFile = null,
                        hfError = err.message ?: "Download failed",
                    )
                }
            }
        }
    }

    fun cancelHuggingFaceDownload() {
        hfDownloadJob?.cancel()
        hfDownloadJob = null
        _uiState.update {
            it.copy(
                hfDownloadingFile = null,
                hfDownloadProgress = 0f,
                statusMessage = "Model download cancelled",
            )
        }
    }

    fun deleteDownloadedLocalModel(fileName: String) {
        val repo = localModelRepo ?: return
        if (repo.deleteDownloadedModel(fileName)) {
            _uiState.update {
                it.copy(
                    downloadedLocalModels = repo.listDownloadedModels(),
                    statusMessage = "Deleted $fileName",
                )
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
            refreshCatalogAndQuotaInternal(forceRefresh = forceRefresh)
        }
    }

    private suspend fun refreshCatalogAndQuotaInternal(forceRefresh: Boolean) {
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
        }.getOrNull() ?: return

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

    fun runDeterministicTests(filter: String = "") {
        if (_uiState.value.isRunningTests || _uiState.value.isRepairing) return
        scope.launch {
            _uiState.update { it.copy(isRunningTests = true, errorMessage = null) }
            val rawJson = runCatching { agentGateway.runProjectTestsJson(filter) }
                .getOrElse { """{"status":"error","total":0,"passed":0,"failed":0,"errored":1,"results":[]}""" }
            val evidence = TestSuiteReportParser.toVerificationEvidence(rawJson)

            val sid = _uiState.value.sessionId
            if (sid.isNotEmpty()) {
                repository.recordAuditEvent(sid, "TEST_RUN", "${evidence.badge.label}: ${evidence.summary}")
                val diagBlock = if (evidence.failureDiagnostics.isNotEmpty()) {
                    "\n" + evidence.failureDiagnostics.take(4).joinToString("\n") { "• $it" }
                } else {
                    ""
                }
                repository.appendMessage(
                    sessionId = sid,
                    role = AiMessageRole.ASSISTANT.name,
                    content = "[${evidence.badge.label}] ${evidence.summary}$diagBlock",
                )
            }

            _uiState.update {
                it.copy(
                    verificationEvidence = evidence,
                    isRunningTests = false,
                    statusMessage = "${evidence.badge.label}: ${evidence.summary}",
                )
            }
        }
    }

    fun startBoundedSelfRepair(
        filter: String = "",
        autoApplyNonDestructive: Boolean = false,
    ) {
        if (_uiState.value.isStreaming || _uiState.value.isRepairing) return

        val state = _uiState.value
        if (state.activeProvider != AiProviderKind.OLLAMA_LOCAL && !state.hasCloudPrivacyConsent) {
            _uiState.update { it.copy(showPrivacyConsentDialog = true) }
            return
        }
        val model = state.availableModels.firstOrNull { it.id == state.selectedModelId }
            ?: state.availableModels.firstOrNull()
        if (model == null) {
            _uiState.update { it.copy(errorMessage = "No verified free model available for self-repair.") }
            return
        }

        scope.launch {
            val sid = _uiState.value.sessionId.ifBlank {
                val s = repository.getOrCreateDefaultSession(
                    projectKey = _uiState.value.projectName,
                    mode = AiStudioMode.BUILD.name,
                    provider = _uiState.value.activeProvider.name,
                    modelId = model.id,
                )
                _uiState.update { it.copy(sessionId = s.id) }
                s.id
            }

            _uiState.update {
                it.copy(
                    isRepairing = true,
                    repairAttempt = 0,
                    repairToolCallsUsed = 0,
                    errorMessage = null,
                    statusMessage = "Running bounded self-repair (max ${BoundedSelfRepairLoop.MAX_REPAIR_ATTEMPTS} attempts)...",
                )
            }

            try {
                val result = selfRepairLoop.run(
                    sessionId = sid,
                    model = model,
                    testFilter = filter,
                    autoApplyNonDestructive = autoApplyNonDestructive,
                    onAttemptProgress = { attempt, toolCalls, status ->
                        _uiState.update {
                            it.copy(
                                repairAttempt = attempt,
                                repairToolCallsUsed = toolCalls,
                                statusMessage = status,
                            )
                        }
                    },
                )

                when (result) {
                    is SelfRepairResult.Passed -> {
                        repository.recordAuditEvent(
                            sid,
                            "SELF_REPAIR_PASSED",
                            "Passed in ${result.attemptsUsed} attempt(s), ${result.toolCallsUsed} tool call(s).",
                        )
                        repository.appendMessage(
                            sid,
                            AiMessageRole.ASSISTANT.name,
                            "[${result.evidence.badge.label}] Self-repair succeeded in ${result.attemptsUsed} attempt(s): ${result.evidence.summary}",
                        )
                        _uiState.update {
                            it.copy(
                                verificationEvidence = result.evidence,
                                checkpoints = agentExecutor.checkpointManager.listCheckpoints(),
                                statusMessage = "Tests passed after ${result.attemptsUsed} repair attempt(s).",
                            )
                        }
                    }

                    is SelfRepairResult.AwaitingApproval -> {
                        repository.recordAuditEvent(
                            sid,
                            "SELF_REPAIR_STAGED",
                            "Attempt ${result.attemptNumber} staged ${result.changeSet.operations.size} fix(es).",
                        )
                        repository.appendMessage(
                            sid,
                            AiMessageRole.ASSISTANT.name,
                            "Repair attempt ${result.attemptNumber}/${BoundedSelfRepairLoop.MAX_REPAIR_ATTEMPTS}: ${result.assistantSummary}",
                        )
                        _uiState.update {
                            it.copy(
                                verificationEvidence = result.evidence,
                                pendingChangeSet = result.changeSet,
                                statusMessage = "Review staged repair diff (attempt ${result.attemptNumber}/${BoundedSelfRepairLoop.MAX_REPAIR_ATTEMPTS}).",
                            )
                        }
                    }

                    is SelfRepairResult.Exhausted -> {
                        repository.recordAuditEvent(sid, "SELF_REPAIR_EXHAUSTED", result.reason)
                        repository.appendMessage(
                            sid,
                            AiMessageRole.ASSISTANT.name,
                            "[${result.latestEvidence.badge.label}] Self-repair stopped: ${result.reason}",
                        )
                        _uiState.update {
                            it.copy(
                                verificationEvidence = result.latestEvidence,
                                checkpoints = agentExecutor.checkpointManager.listCheckpoints(),
                                errorMessage = result.reason,
                            )
                        }
                    }
                }
            } catch (ex: Exception) {
                _uiState.update { it.copy(errorMessage = ex.message ?: "Self-repair failed") }
            } finally {
                _uiState.update { it.copy(isRepairing = false) }
            }
        }
    }

    fun sendPrompt(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _uiState.value.isStreaming) return

        val state = _uiState.value
        if (state.activeProvider != AiProviderKind.OLLAMA_LOCAL && !state.hasCloudPrivacyConsent) {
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
                it.copy(errorMessage = "No verified free model available. Tap Refresh or switch to OpenCode Zen / Local Ollama.")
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

            val activeMode = _uiState.value.mode
            val priorHistory = repository.getMessagesOnce(sessionId)
            repository.appendMessage(sessionId, AiMessageRole.USER.name, prompt)
            val assistantMsgId = repository.appendMessage(sessionId, AiMessageRole.ASSISTANT.name, "")

            _uiState.update { it.copy(isStreaming = true, errorMessage = null) }

            val conversation = ContextBuilder.buildMessages(
                mode = activeMode,
                snapshot = agentGateway.getProjectSnapshot(),
                history = priorHistory,
                userPrompt = prompt,
            ).toMutableList()

            val modeTools = if (model.supportsTools) AiToolRegistry.toolsForMode(activeMode) else emptyList()
            val buffer = StringBuilder()

            try {
                for (round in 1..MAX_TOOL_ROUNDS) {
                    val roundText = StringBuilder()
                    val roundToolCalls = mutableListOf<AiToolCall>()
                    var hitError = false

                    router.streamChat(
                        model = model,
                        request = AiChatRequest(
                            messages = conversation.toList(),
                            tools = modeTools,
                        ),
                    ).collect { chunk ->
                        when (chunk) {
                            is AiChatChunk.TextDelta -> {
                                roundText.append(chunk.text)
                                buffer.append(chunk.text)
                                repository.updateMessage(assistantMsgId, buffer.toString(), isError = false)
                            }
                            is AiChatChunk.ToolCallDelta -> {
                                roundToolCalls.add(chunk.toolCall)
                            }
                            is AiChatChunk.Done -> Unit
                            is AiChatChunk.Error -> {
                                hitError = true
                                repository.updateMessage(assistantMsgId, chunk.message, isError = true)
                                _uiState.update { it.copy(errorMessage = chunk.message) }
                                if (chunk.isQuotaExhausted) {
                                    repository.recordAuditEvent(sessionId, "QUOTA_WARNING", chunk.message)
                                }
                            }
                        }
                    }

                    if (hitError) break

                    if (roundToolCalls.isEmpty()) {
                        if (buffer.isEmpty()) {
                            repository.updateMessage(assistantMsgId, "(No text output)", isError = false)
                        }
                        break
                    }

                    val batch = agentExecutor.processToolCalls(
                        sessionId = sessionId,
                        mode = activeMode,
                        toolCalls = roundToolCalls,
                    )

                    for (violation in batch.securityViolations) {
                        repository.recordAuditEvent(sessionId, "TOOL_BLOCKED", violation)
                    }

                    if (batch.stagedChangeSet != null) {
                        val cs = batch.stagedChangeSet
                        val summaryLines = cs.operations.joinToString("\n") { "• [${it.kind.badge}] ${it.summary}" }
                        if (buffer.isNotEmpty()) buffer.append("\n\n")
                        buffer.append("Staged ${cs.operations.size} change(s) for your review:\n$summaryLines")
                        repository.updateMessage(assistantMsgId, buffer.toString(), isError = false)
                        _uiState.update {
                            it.copy(
                                pendingChangeSet = cs,
                                statusMessage = "Review staged diff before applying.",
                            )
                        }
                        break
                    }

                    // Pure read/runtime/blocked tool round: feed outputs back to the model for synthesis.
                    conversation.add(
                        AiMessage(
                            role = AiMessageRole.ASSISTANT,
                            content = roundText.toString(),
                            toolCalls = roundToolCalls,
                        ),
                    )
                    for (outcome in batch.outcomes) {
                        conversation.add(
                            AiMessage(
                                role = AiMessageRole.TOOL,
                                content = outcome.outputJson,
                                toolCallId = outcome.toolCallId,
                            ),
                        )
                    }

                    if (round == MAX_TOOL_ROUNDS && buffer.isEmpty()) {
                        val summary = batch.outcomes.joinToString("\n") { "${it.toolName}: ${it.outputJson.take(200)}" }
                        repository.updateMessage(assistantMsgId, summary, isError = false)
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

    fun approvePendingChanges(confirmDestructive: Boolean = false) {
        val pending = _uiState.value.pendingChangeSet ?: return
        scope.launch {
            when (val result = agentExecutor.applyChangeSet(pending, confirmDestructive = confirmDestructive)) {
                is ApplyChangeSetResult.RequiresDestructiveConfirmation -> {
                    _uiState.update {
                        it.copy(
                            showDestructiveConfirmDialog = true,
                            destructiveTargets = result.destructiveTargets,
                        )
                    }
                }

                is ApplyChangeSetResult.Applied -> {
                    val sid = _uiState.value.sessionId
                    if (sid.isNotEmpty()) {
                        repository.recordAuditEvent(
                            sessionId = sid,
                            eventType = "STAGED_APPLIED",
                            detail = "Applied ${result.changeSet.operations.size} change(s); checkpoint=${result.checkpoint?.id ?: "none"}",
                        )
                        repository.appendMessage(
                            sessionId = sid,
                            role = AiMessageRole.ASSISTANT.name,
                            content = "Applied ${result.changeSet.operations.size} approved change(s)." +
                                (result.checkpoint?.let { " Pre-change checkpoint ${it.id} saved." } ?: ""),
                        )
                    }
                    _uiState.update {
                        it.copy(
                            pendingChangeSet = null,
                            showDestructiveConfirmDialog = false,
                            destructiveTargets = emptyList(),
                            checkpoints = agentExecutor.checkpointManager.listCheckpoints(),
                            statusMessage = "Applied ${result.changeSet.operations.size} change(s) (checkpoint saved)",
                            errorMessage = null,
                        )
                    }
                }

                is ApplyChangeSetResult.FailedAndRolledBack -> {
                    val sid = _uiState.value.sessionId
                    if (sid.isNotEmpty()) {
                        repository.recordAuditEvent(sid, "STAGED_FAILED_ROLLBACK", result.error)
                    }
                    _uiState.update {
                        it.copy(
                            showDestructiveConfirmDialog = false,
                            destructiveTargets = emptyList(),
                            checkpoints = agentExecutor.checkpointManager.listCheckpoints(),
                            errorMessage = result.error +
                                (result.rolledBackToCheckpoint?.let { cp -> " (auto-rolled back to ${cp.id})" } ?: ""),
                        )
                    }
                }
            }
        }
    }

    fun dismissDestructiveConfirmDialog() {
        _uiState.update {
            it.copy(
                showDestructiveConfirmDialog = false,
                destructiveTargets = emptyList(),
            )
        }
    }

    fun rejectPendingChanges() {
        val pending = _uiState.value.pendingChangeSet ?: return
        scope.launch {
            val sid = _uiState.value.sessionId
            if (sid.isNotEmpty()) {
                repository.recordAuditEvent(
                    sessionId = sid,
                    eventType = "STAGED_REJECTED",
                    detail = "User rejected ChangeSet ${pending.id} (${pending.operations.size} ops)",
                )
            }
            _uiState.update {
                it.copy(
                    pendingChangeSet = null,
                    showDestructiveConfirmDialog = false,
                    destructiveTargets = emptyList(),
                    statusMessage = "Rejected staged changes — project untouched.",
                )
            }
        }
    }

    fun rollbackToCheckpoint(checkpointId: String) {
        scope.launch {
            val res = agentExecutor.rollbackToCheckpoint(checkpointId)
            res.onSuccess { cp ->
                val sid = _uiState.value.sessionId
                if (sid.isNotEmpty()) {
                    repository.recordAuditEvent(sid, "CHECKPOINT_RESTORED", "Restored ${cp.id} (${cp.label})")
                }
                _uiState.update {
                    it.copy(
                        pendingChangeSet = null,
                        statusMessage = "Rolled back to checkpoint ${cp.id}: ${cp.label}",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorMessage = err.message ?: "Checkpoint rollback failed")
                }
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
            _uiState.update {
                it.copy(
                    pendingChangeSet = null,
                    statusMessage = "Cleared conversation",
                    errorMessage = null,
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun providerLabel(provider: AiProviderKind): String = when (provider) {
        AiProviderKind.OPENROUTER_FREE -> "OpenRouter (Free)"
        AiProviderKind.OPENCODE_ZEN -> "OpenCode Zen (Free)"
        AiProviderKind.OLLAMA_LOCAL -> "Local Ollama (LAN)"
    }
}
