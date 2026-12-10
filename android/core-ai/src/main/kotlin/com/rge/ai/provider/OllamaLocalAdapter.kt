package com.rge.ai.provider

import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.AiToolCall
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.LocalNetworkGuard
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Local / LAN Ollama adapter restricted strictly to loopback and RFC 1918 addresses
 * via [LocalNetworkGuard]. Unmetered and works 100% offline on local networks.
 */
class OllamaLocalAdapter(
    private val baseUrlProvider: suspend () -> String = { LocalNetworkGuard.DEFAULT_OLLAMA_URL },
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val catalogTtlMs: Long = FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
) : AiProviderAdapter {

    override val kind: AiProviderKind = AiProviderKind.OLLAMA_LOCAL

    override suspend fun discoverFreeModels(): List<AiModelDescriptor> = withContext(Dispatchers.IO) {
        val baseUrl = LocalNetworkGuard.requireAllowedOllamaUrl(baseUrlProvider())
        val now = clockMs()

        val req = Request.Builder()
            .url("$baseUrl/api/tags")
            .get()
            .header("Accept", "application/json")
            .build()

        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw AiProviderException(
                    message = "Ollama model discovery failed (HTTP ${resp.code})",
                    httpStatus = resp.code,
                )
            }
            resp.body?.string().orEmpty()
        }

        val root = json.parseToJsonElement(body).jsonObject
        val modelsArray = root["models"]?.jsonArray ?: JsonArray(emptyList())
        val expiresAt = now + catalogTtlMs

        val candidates = modelsArray.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            AiModelDescriptor(
                id = name,
                name = name,
                provider = AiProviderKind.OLLAMA_LOCAL,
                contextLength = 8192,
                supportsTools = true,
                supportsStreaming = true,
                pricing = null,
                fetchedAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
        }

        FreeModelPolicy.filterAllowed(candidates, nowEpochMs = now, endpointUrl = baseUrl)
    }

    override suspend fun fetchQuota(): QuotaSnapshot {
        val baseUrl = LocalNetworkGuard.requireAllowedOllamaUrl(baseUrlProvider())
        return QuotaSnapshot(
            provider = AiProviderKind.OLLAMA_LOCAL,
            isFreeTier = true,
            requestsPerMinuteLimit = null,
            requestsPerDayLimit = null,
            fetchedAtEpochMs = clockMs(),
            note = "Unmetered local/LAN Ollama ($baseUrl)",
        )
    }

    override fun streamChat(model: AiModelDescriptor, request: AiChatRequest): Flow<AiChatChunk> = flow {
        val baseUrl = LocalNetworkGuard.requireAllowedOllamaUrl(baseUrlProvider())
        FreeModelPolicy.requireAllowed(model, nowEpochMs = clockMs(), endpointUrl = baseUrl)

        val payload = buildChatPayload(model.id, request)
        val httpReq = Request.Builder()
            .url("$baseUrl/api/chat")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/x-ndjson")
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(300)
                emit(
                    AiChatChunk.Error(
                        message = "Ollama request failed (HTTP ${resp.code}): $errBody",
                        isQuotaExhausted = false,
                    ),
                )
                return@use
            }

            val source = resp.body?.source() ?: run {
                emit(AiChatChunk.Error("Empty response stream from Ollama"))
                return@use
            }

            var toolIdx = 0
            while (!source.exhausted()) {
                val line = source.readUtf8Line()?.trim() ?: break
                if (line.isEmpty()) continue
                val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()
                    ?: continue

                val msg = obj["message"] as? JsonObject
                val content = msg?.get("content")?.jsonPrimitive?.contentOrNull
                if (!content.isNullOrEmpty()) {
                    emit(AiChatChunk.TextDelta(content))
                }

                val toolCalls = msg?.get("tool_calls") as? JsonArray
                if (toolCalls != null) {
                    for (tcElem in toolCalls) {
                        val fn = (tcElem as? JsonObject)?.get("function") as? JsonObject ?: continue
                        val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: continue
                        val argsElem = fn["arguments"]
                        val argsJson = when (argsElem) {
                            is JsonObject -> json.encodeToString(JsonObject.serializer(), argsElem)
                            null -> "{}"
                            else -> argsElem.jsonPrimitive.contentOrNull ?: "{}"
                        }
                        emit(
                            AiChatChunk.ToolCallDelta(
                                AiToolCall(
                                    id = "ollama_call_${toolIdx++}",
                                    name = name,
                                    argumentsJson = argsJson,
                                ),
                            ),
                        )
                    }
                }

                if (obj["done"]?.jsonPrimitive?.booleanOrNull == true) {
                    val reason = obj["done_reason"]?.jsonPrimitive?.contentOrNull ?: "stop"
                    emit(AiChatChunk.Done(finishReason = reason))
                    break
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun buildChatPayload(modelId: String, request: AiChatRequest): String {
        val obj = buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put(
                "options",
                buildJsonObject {
                    put("temperature", request.temperature)
                    put("num_predict", request.maxTokens)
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

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        private fun AiMessageRole.toWireRole(): String = when (this) {
            AiMessageRole.SYSTEM -> "system"
            AiMessageRole.USER -> "user"
            AiMessageRole.ASSISTANT -> "assistant"
            AiMessageRole.TOOL -> "tool"
        }
    }
}
