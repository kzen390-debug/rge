package com.rge.ai.provider

import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.LocalNetworkGuard
import com.rge.ai.policy.ModelPricing
import com.rge.ai.policy.QuotaSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * OpenCode Zen (`https://opencode.ai/zen/v1`) adapter restricted strictly to verified zero-cost
 * models via [FreeModelPolicy]. Supports optional BYOK API keys and OpenAI-compatible SSE streaming.
 */
class OpenCodeZenAdapter(
    private val apiKeyProvider: suspend () -> String? = { null },
    baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val catalogTtlMs: Long = FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
) : AiProviderAdapter {

    private val normalizedBaseUrl: String = validateBaseUrl(baseUrl)

    override val kind: AiProviderKind = AiProviderKind.OPENCODE_ZEN

    override suspend fun discoverFreeModels(): List<AiModelDescriptor> = withContext(Dispatchers.IO) {
        val now = clockMs()
        val reqBuilder = Request.Builder()
            .url("$normalizedBaseUrl/models")
            .get()
            .header("Accept", "application/json")

        apiKeyProvider()?.takeIf { it.isNotBlank() }?.let { key ->
            reqBuilder.header("Authorization", "Bearer $key")
        }

        val body = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw AiProviderException(
                    message = "OpenCode Zen catalog discovery failed (HTTP ${resp.code})",
                    httpStatus = resp.code,
                )
            }
            resp.body?.string().orEmpty()
        }

        val root = json.parseToJsonElement(body).jsonObject
        val dataArray = root["data"]?.jsonArray ?: JsonArray(emptyList())
        val expiresAt = now + catalogTtlMs

        val candidates = dataArray.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
            val contextLength = obj["limit"]
                ?.let { it as? JsonObject }
                ?.get("context")
                ?.jsonPrimitive
                ?.intOrNull ?: 32768
            val supportsTools = obj["tools"]
                ?.let { it as? JsonObject }
                ?.get("supported")
                ?.jsonPrimitive
                ?.booleanOrNull ?: true

            val costObj = obj["cost"] as? JsonObject
            val pricing = costObj?.let { parseZenCost(it) }

            AiModelDescriptor(
                id = id,
                name = name,
                provider = AiProviderKind.OPENCODE_ZEN,
                contextLength = contextLength,
                supportsTools = supportsTools,
                supportsStreaming = true,
                pricing = pricing,
                fetchedAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
        }

        FreeModelPolicy.filterAllowed(candidates, nowEpochMs = now)
    }

    override suspend fun fetchQuota(): QuotaSnapshot = withContext(Dispatchers.IO) {
        val now = clockMs()
        val hasKey = !apiKeyProvider()?.takeIf { it.isNotBlank() }.isNullOrBlank()
        QuotaSnapshot(
            provider = AiProviderKind.OPENCODE_ZEN,
            isFreeTier = true,
            fetchedAtEpochMs = now,
            note = if (hasKey) {
                "OpenCode Zen (API key configured) • Verified zero-cost models only."
            } else {
                "OpenCode Zen Free • Verified zero-cost models (optional API key)."
            },
        )
    }

    override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        FreeModelPolicy.requireAllowed(model, nowEpochMs = clockMs())

        val payload = buildChatPayload(model.id, request)
        val reqBuilder = Request.Builder()
            .url("$normalizedBaseUrl/chat/completions")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "text/event-stream")

        apiKeyProvider()?.takeIf { it.isNotBlank() }?.let { key ->
            reqBuilder.header("Authorization", "Bearer $key")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(300)
                when (resp.code) {
                    429 -> emit(
                        AiChatChunk.Error(
                            message = "OpenCode Zen rate limit reached (HTTP 429). Try another free model or switch to Local Ollama.",
                            isQuotaExhausted = true,
                        ),
                    )
                    401, 403 -> emit(
                        AiChatChunk.Error(
                            message = "OpenCode Zen rejected the request (HTTP ${resp.code}). Add or update your OpenCode API key in Providers.",
                            isQuotaExhausted = false,
                        ),
                    )
                    402 -> emit(
                        AiChatChunk.Error(
                            message = "Provider reported payment required (HTTP 402). Paid models are disabled in RGE.",
                            isQuotaExhausted = true,
                        ),
                    )
                    else -> emit(
                        AiChatChunk.Error(
                            message = "OpenCode Zen request failed (HTTP ${resp.code}): $errBody",
                            isQuotaExhausted = false,
                        ),
                    )
                }
                return@use
            }

            val source = resp.body?.source() ?: run {
                emit(AiChatChunk.Error("Empty response stream from OpenCode Zen"))
                return@use
            }

            val pendingTools = linkedMapOf<Int, ToolCallAccumulator>()
            var lastFinishReason: String? = null

            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break

                val event = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
                    ?: continue
                val choice = event["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
                val finish = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
                if (!finish.isNullOrBlank()) {
                    lastFinishReason = finish
                }

                val delta = choice["delta"]?.jsonObject ?: continue
                val contentDelta = delta["content"]?.jsonPrimitive?.contentOrNull
                if (!contentDelta.isNullOrEmpty()) {
                    emit(AiChatChunk.TextDelta(contentDelta))
                }

                val tcArray = delta["tool_calls"] as? JsonArray
                if (tcArray != null) {
                    for (tcElem in tcArray) {
                        val tcObj = tcElem as? JsonObject ?: continue
                        val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val acc = pendingTools.getOrPut(idx) { ToolCallAccumulator() }
                        tcObj["id"]?.jsonPrimitive?.contentOrNull?.let { acc.id = it }
                        val fn = tcObj["function"] as? JsonObject
                        fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { acc.name += it }
                        fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                    }
                }
            }

            for ((idx, acc) in pendingTools) {
                if (acc.name.isNotBlank()) {
                    emit(
                        AiChatChunk.ToolCallDelta(
                            AiToolCall(
                                id = acc.id.ifBlank { "call_$idx" },
                                name = acc.name,
                                argumentsJson = acc.args.toString().ifBlank { "{}" },
                            ),
                        ),
                    )
                }
            }
            emit(AiChatChunk.Done(finishReason = lastFinishReason))
        }
    }.flowOn(Dispatchers.IO)

    private fun parseZenCost(costObj: JsonObject): ModelPricing {
        val textObj = costObj["text"] as? JsonObject
        val inputPrice = (textObj?.get("input") as? JsonObject)?.get("price")?.jsonPrimitive?.contentOrNull
        val outputPrice = (textObj?.get("output") as? JsonObject)?.get("price")?.jsonPrimitive?.contentOrNull
        val hasOverrides = (costObj["overrides"] as? JsonObject)?.isNotEmpty() == true ||
            (costObj["multipliers"] as? JsonObject)?.isNotEmpty() == true

        return ModelPricing(
            prompt = inputPrice,
            completion = outputPrice,
            request = "0",
            image = "0",
            internalReasoning = "0",
            hasConditionalOverrides = hasOverrides,
        )
    }

    private fun buildChatPayload(modelId: String, request: AiChatRequest): String {
        val obj = buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put("temperature", request.temperature)
            put("max_tokens", request.maxTokens)
            put(
                "messages",
                buildJsonArray {
                    for (msg in request.messages) {
                        add(
                            buildJsonObject {
                                put("role", msg.role.toWireRole())
                                put("content", msg.content)
                                if (msg.toolCallId != null) {
                                    put("tool_call_id", msg.toolCallId)
                                }
                                if (msg.toolCalls.isNotEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            for (tc in msg.toolCalls) {
                                                add(
                                                    buildJsonObject {
                                                        put("id", tc.id)
                                                        put("type", "function")
                                                        put(
                                                            "function",
                                                            buildJsonObject {
                                                                put("name", tc.name)
                                                                put("arguments", tc.argumentsJson)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    }
                },
            )
            if (request.tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        for (tool in request.tools) {
                            add(
                                buildJsonObject {
                                    put("type", "function")
                                    put(
                                        "function",
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            put("parameters", tool.parametersSchema)
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }
        return json.encodeToString(JsonObject.serializer(), obj)
    }

    private class ToolCallAccumulator {
        var id: String = ""
        var name: String = ""
        val args: StringBuilder = StringBuilder()
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://opencode.ai/zen/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        private fun validateBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            if (scheme == "https") return trimmed
            if (scheme == "http" && LocalNetworkGuard.isAllowedOllamaUrl(trimmed)) {
                return trimmed
            }
            throw IllegalArgumentException("OpenCode Zen baseUrl must use HTTPS (got: $rawUrl)")
        }

        private fun AiMessageRole.toWireRole(): String = when (this) {
            AiMessageRole.SYSTEM -> "system"
            AiMessageRole.USER -> "user"
            AiMessageRole.ASSISTANT -> "assistant"
            AiMessageRole.TOOL -> "tool"
        }
    }
}
