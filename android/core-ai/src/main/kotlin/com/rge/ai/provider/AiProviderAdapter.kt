package com.rge.ai.provider

import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiChatResponse
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.QuotaSnapshot
import kotlinx.coroutines.flow.Flow

/**
 * Provider-neutral interface for strictly free AI inference backends.
 */
interface AiProviderAdapter {
    val kind: AiProviderKind

    /**
     * Dynamically discovers currently available models and filters them through
     * [com.rge.ai.policy.FreeModelPolicy].
     */
    suspend fun discoverFreeModels(): List<AiModelDescriptor>

    /**
     * Returns current free-tier quota or unmetered local status.
     */
    suspend fun fetchQuota(): QuotaSnapshot

    /**
     * Streams chat completions after enforcing [com.rge.ai.policy.FreeModelPolicy.requireAllowed].
     */
    fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk>

    /**
     * Convenience helper that aggregates [streamChat] into a single [AiChatResponse].
     */
    suspend fun completeChat(model: AiModelDescriptor, request: AiChatRequest): AiChatResponse {
        val text = StringBuilder()
        val toolCalls = mutableListOf<AiToolCall>()
        var finishReason: String? = null

        streamChat(model, request).collect { chunk ->
            when (chunk) {
                is AiChatChunk.TextDelta -> text.append(chunk.text)
                is AiChatChunk.ToolCallDelta -> toolCalls.add(chunk.toolCall)
                is AiChatChunk.Done -> finishReason = chunk.finishReason
                is AiChatChunk.Error -> throw AiProviderException(
                    message = chunk.message,
                    isQuotaExhausted = chunk.isQuotaExhausted,
                )
            }
        }
        return AiChatResponse(
            content = text.toString(),
            toolCalls = toolCalls,
            finishReason = finishReason,
        )
    }
}

class AiProviderException(
    message: String,
    val httpStatus: Int? = null,
    val isQuotaExhausted: Boolean = false,
) : RuntimeException(message)
