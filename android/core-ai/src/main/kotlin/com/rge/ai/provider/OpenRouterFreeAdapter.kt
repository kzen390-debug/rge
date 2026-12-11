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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigDecimal
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * OpenRouter adapter restricted strictly to verified zero-cost models via [FreeModelPolicy].
 *
 * - Dynamic discovery via `GET /api/v1/models`
 * - Quota inspection via `GET /api/v1/key` (20 RPM / 50 RPD free account caps)
 * - Streaming chat via `POST /api/v1/chat/completions` with `provider.allow_fallbacks = false`
 * - Never sends API keys to non-HTTPS remote hosts (HTTP permitted only on loopback for tests).
 */
class OpenRouterFreeAdapter(
    private val apiKeyProvider: suspend () -> String?,
    baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val catalogTtlMs: Long = FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
) : AiProviderAdapter {

    private val normalizedBaseUrl: String = validateBaseUrl(baseUrl)

    override val kind: AiProviderKind = AiProviderKind.OPENROUTER_FREE

    override suspend fun discoverFreeModels(): List<AiModelDescriptor> = withContext(Dispatchers.IO) {
        val now = clockMs()
        val reqBuilder = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/models")
            .get()
            .header("Accept", "application/json")
            .header("HTTP-Referer", APP_REFERER)
            .header("X-Title", APP_TITLE)

        apiKeyProvider()?.takeIf { it.isNotBlank() }?.let { key ->
            reqBuilder.header("Authorization", "Bearer $key")
        }

        val body = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw AiProviderException(
                    message = "OpenRouter catalog discovery failed (HTTP ${resp.code})",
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
            val contextLength = obj["context_length"]?.jsonPrimitive?.intOrNull ?: 8192

            val supportedParams = obj["supported_parameters"]
                ?.let { it as? JsonArray }
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val supportsTools = supportedParams.any { it == "tools" || it == "tool_choice" }

            val pricingObj = obj["pricing"] as? JsonObject
            val hasPerRequestLimits = obj["per_request_limits"] != null && obj["per_request_limits"] !is JsonNull
            val pricing = pricingObj?.let { parsePricing(it, hasPerRequestLimits) }

            AiModelDescriptor(
                id = id,
                name = name,
                provider = AiProviderKind.OPENROUTER_FREE,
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
        val apiKey = apiKeyProvider()?.takeIf { it.isNotBlank() }
            ?: return@withContext QuotaSnapshot(
                provider = AiProviderKind.OPENROUTER_FREE,
                isFreeTier = true,
                requestsPerMinuteLimit = FREE_TIER_RPM,
                requestsPerDayLimit = FREE_TIER_RPD,
                fetchedAtEpochMs = now,
                note = "No OpenRouter API key configured. Free accounts allow 20 RPM / 50 RPD.",
            )

        val request = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/key")
            .get()
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("HTTP-Referer", APP_REFERER)
            .header("X-Title", APP_TITLE)
            .build()

        val body = httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw AiProviderException(
                    message = "OpenRouter key quota check failed (HTTP ${resp.code})",
                    httpStatus = resp.code,
                    isQuotaExhausted = resp.code == 429 || resp.code == 402,
                )
            }
            resp.body?.string().orEmpty()
        }

        val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject ?: JsonObject(emptyMap())
        val isFreeTier = data["is_free_tier"]?.jsonPrimitive?.booleanOrNull ?: true
        val usageDaily = data["usage_daily"]?.jsonPrimitive?.doubleOrNull
        val limitRemaining = data["limit_remaining"]?.jsonPrimitive?.doubleOrNull
        val rateLimitRequests = data["rate_limit"]?.jsonObject?.get("requests")?.jsonPrimitive?.intOrNull

        QuotaSnapshot(
            provider = AiProviderKind.OPENROUTER_FREE,
            isFreeTier = isFreeTier,
            requestsPerMinuteLimit = rateLimitRequests ?: FREE_TIER_RPM,
            requestsPerDayLimit = FREE_TIER_RPD,
            usageDaily = usageDaily,
            limitRemaining = limitRemaining,
            fetchedAtEpochMs = now,
            note = "OpenRouter free tier (20 RPM / 50 RPD without credits). Paid models are blocked.",
        )
    }

    override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        // Mandatory non-bypassable fail-closed gate before any network I/O.
        FreeModelPolicy.requireAllowed(model, nowEpochMs = clockMs())

        val apiKey = apiKeyProvider()?.takeIf { it.isNotBlank() }
            ?: throw AiProviderException("OpenRouter API key is not configured.")

        val payload = buildChatPayload(model.id, request)
        val httpReq = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/chat/completions")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .header("HTTP-Referer", APP_REFERER)
            .header("X-Title", APP_TITLE)
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(300)
                when (resp.code) {
                    429 -> emit(
                        AiChatChunk.Error(
                            message = "OpenRouter free-tier rate limit reached (20 RPM / 50 RPD). Switch to local Ollama or wait for reset.",
                            isQuotaExhausted = true,
                        ),
                    )
                    402 -> emit(
                        AiChatChunk.Error(
                            message = "Provider reported payment required (HTTP 402). Paid models are disabled in RGE; pick a verified free model or local Ollama.",
                            isQuotaExhausted = true,
                        ),
                    )
                    else -> emit(
                        AiChatChunk.Error(
                            message = "OpenRouter request failed (HTTP ${resp.code}): $errBody",
                            isQuotaExhausted = false,
                        ),
                    )
                }
                return@use
            }

            val source = resp.body?.source() ?: run {
                emit(AiChatChunk.Error("Empty response stream from OpenRouter"))
                return@use
            }

            // Accumulate streamed tool call fragments by index until stream completion.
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

    private fun parsePricing(obj: JsonObject, hasPerRequestLimits: Boolean): ModelPricing {
        val knownFields = setOf("prompt", "completion", "request", "image", "internal_reasoning")
        var conditional = hasPerRequestLimits

        for ((key, value) in obj) {
            if (key in knownFields) continue
            if (value is JsonNull) continue
            // Any non-zero extra pricing field or nested conditional/tiered pricing object fails closed.
            if (value is JsonObject || value is JsonArray) {
                conditional = true
            } else if (value is JsonPrimitive) {
                val raw = value.contentOrNull?.trim().orEmpty()
                val num = runCatching { BigDecimal(raw) }.getOrNull()
                if (num == null || num.compareTo(BigDecimal.ZERO) != 0) {
                    conditional = true
                }
            }
        }

        fun optionalZeroField(key: String): String? {
            if (!obj.containsKey(key)) return "0"
            return (obj[key] as? JsonPrimitive)?.contentOrNull
        }

        return ModelPricing(
            prompt = (obj["prompt"] as? JsonPrimitive)?.contentOrNull,
            completion = (obj["completion"] as? JsonPrimitive)?.contentOrNull,
            request = optionalZeroField("request"),
            image = optionalZeroField("image"),
            internalReasoning = optionalZeroField("internal_reasoning"),
            hasConditionalOverrides = conditional,
        )
    }

    private fun buildChatPayload(modelId: String, request: AiChatRequest): String {
        val obj = buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put("temperature", request.temperature)
            put("max_tokens", request.maxTokens)
            // Hard-disable OpenRouter automatic fallback routing so a free model can never spill to a paid route.
            put(
                "provider",
                buildJsonObject {
                    put("allow_fallbacks", false)
                },
            )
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
        const val DEFAULT_BASE_URL: String = "https://openrouter.ai"
        const val FREE_TIER_RPM: Int = 20
        const val FREE_TIER_RPD: Int = 50
        private const val APP_REFERER: String = "https://github.com/kzen390-debug/rge"
        private const val APP_TITLE: String = "RGE AI Studio"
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
            throw IllegalArgumentException("OpenRouter baseUrl must use HTTPS (got: $rawUrl)")
        }

        private fun AiMessageRole.toWireRole(): String = when (this) {
            AiMessageRole.SYSTEM -> "system"
            AiMessageRole.USER -> "user"
            AiMessageRole.ASSISTANT -> "assistant"
            AiMessageRole.TOOL -> "tool"
        }
    }
}
