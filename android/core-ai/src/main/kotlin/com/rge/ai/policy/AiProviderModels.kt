package com.rge.ai.policy

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Strictly free-only AI provider categories supported by RGE AI Studio v1.
 * Paid providers, paid fallbacks, and credit upsells are prohibited by ADR-003.
 */
@Serializable
enum class AiProviderKind {
    OPENROUTER_FREE,
    OPENCODE_ZEN,
    OLLAMA_LOCAL,
}

/**
 * Raw pricing metadata reported by a cloud model catalog (e.g. OpenRouter `/api/v1/models`).
 * Every numeric field must be verifiably `"0"` (as a [java.math.BigDecimal]) and
 * [hasConditionalOverrides] must be `false` for the model to pass [FreeModelPolicy].
 */
@Serializable
data class ModelPricing(
    val prompt: String? = null,
    val completion: String? = null,
    val request: String? = null,
    val image: String? = null,
    val internalReasoning: String? = null,
    val hasConditionalOverrides: Boolean = false,
)

/**
 * Verified catalog entry for a free cloud or local model.
 */
@Serializable
data class AiModelDescriptor(
    val id: String,
    val name: String,
    val provider: AiProviderKind,
    val contextLength: Int = 8192,
    val supportsTools: Boolean = false,
    val supportsStreaming: Boolean = true,
    val pricing: ModelPricing? = null,
    val fetchedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

/**
 * Transparent quota snapshot surfaced to the user (e.g. OpenRouter free-tier 20 RPM / 50 RPD).
 */
@Serializable
data class QuotaSnapshot(
    val provider: AiProviderKind,
    val isFreeTier: Boolean,
    val requestsPerMinuteLimit: Int? = null,
    val requestsPerDayLimit: Int? = null,
    val usageDaily: Double? = null,
    val limitRemaining: Double? = null,
    val fetchedAtEpochMs: Long,
    val note: String? = null,
)

@Serializable
enum class AiMessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

@Serializable
data class AiToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

@Serializable
data class AiMessage(
    val role: AiMessageRole,
    val content: String = "",
    val toolCallId: String? = null,
    val toolCalls: List<AiToolCall> = emptyList(),
)

@Serializable
data class AiToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject,
)

data class AiChatRequest(
    val messages: List<AiMessage>,
    val tools: List<AiToolDefinition> = emptyList(),
    val temperature: Double = 0.2,
    val maxTokens: Int = 2048,
)

sealed interface AiChatChunk {
    data class TextDelta(val text: String) : AiChatChunk
    data class ToolCallDelta(val toolCall: AiToolCall) : AiChatChunk
    data class Done(val finishReason: String? = null) : AiChatChunk
    data class Error(val message: String, val isQuotaExhausted: Boolean = false) : AiChatChunk
}

data class AiChatResponse(
    val content: String,
    val toolCalls: List<AiToolCall> = emptyList(),
    val finishReason: String? = null,
)
