package com.rge.ai

import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiMessage
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.FreePolicyViolationException
import com.rge.ai.policy.ModelPricing
import com.rge.ai.provider.OllamaLocalAdapter
import com.rge.ai.provider.OpenCodeZenAdapter
import com.rge.ai.provider.OpenRouterFreeAdapter
import com.rge.ai.security.InMemoryCredentialVault
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.net.InetAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiProvidersAndRouterTest {

    private lateinit var server: MockWebServer
    private var fixedNow = 1_700_000_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun openRouterDiscoveryFiltersOutPaidMissingAndConditionalModels() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": [
                        {
                          "id": "meta-llama/llama-3.3-70b-instruct:free",
                          "name": "Llama 3.3 70B Free",
                          "context_length": 65536,
                          "supported_parameters": ["tools", "temperature"],
                          "pricing": {
                            "prompt": "0",
                            "completion": "0",
                            "request": "0",
                            "image": "0",
                            "internal_reasoning": "0"
                          }
                        },
                        {
                          "id": "paid/model-pro",
                          "name": "Paid Pro",
                          "pricing": {
                            "prompt": "0.000003",
                            "completion": "0.000015",
                            "request": "0",
                            "image": "0",
                            "internal_reasoning": "0"
                          }
                        },
                        {
                          "id": "conditional/model-tiered",
                          "name": "Tiered Model",
                          "per_request_limits": { "prompt_tokens": 4096 },
                          "pricing": {
                            "prompt": "0",
                            "completion": "0",
                            "request": "0",
                            "image": "0",
                            "internal_reasoning": "0"
                          }
                        },
                        {
                          "id": "incomplete/missing-pricing",
                          "name": "No Pricing"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val adapter = OpenRouterFreeAdapter(
            apiKeyProvider = { "sk-or-test" },
            baseUrl = server.url("/").toString(),
            clockMs = { fixedNow },
        )

        val models = adapter.discoverFreeModels()
        assertEquals(1, models.size)
        assertEquals("meta-llama/llama-3.3-70b-instruct:free", models.first().id)
        assertTrue(models.first().supportsTools)
    }

    @Test
    fun openRouterQuotaAndStreamingDisablePaidFallbacksAndParseToolCalls() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": {
                        "is_free_tier": true,
                        "usage_daily": 4.0,
                        "limit_remaining": 46.0,
                        "rate_limit": { "requests": 20, "interval": "1m" }
                      }
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    listOf(
                        """data: {"choices":[{"delta":{"content":"Hello "}}]}""",
                        """data: {"choices":[{"delta":{"content":"RGE!"}}]}""",
                        """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"tc_1","function":{"name":"create_entity","arguments":"{\"name\":"}}]}}]}""",
                        """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"Hero\"}"}}]},"finish_reason":"tool_calls"}]}""",
                        "data: [DONE]",
                        "",
                    ).joinToString("\n"),
                ),
        )

        val adapter = OpenRouterFreeAdapter(
            apiKeyProvider = { "sk-or-test" },
            baseUrl = server.url("/").toString(),
            clockMs = { fixedNow },
        )

        val quota = adapter.fetchQuota()
        assertTrue(quota.isFreeTier)
        assertEquals(20, quota.requestsPerMinuteLimit)
        assertEquals(50, quota.requestsPerDayLimit)

        val freeModel = AiModelDescriptor(
            id = "meta-llama/llama-3.3-70b-instruct:free",
            name = "Llama 3.3 70B Free",
            provider = AiProviderKind.OPENROUTER_FREE,
            pricing = ModelPricing("0", "0", "0", "0", "0", false),
            fetchedAtEpochMs = fixedNow,
            expiresAtEpochMs = fixedNow + FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
        )

        val response = adapter.completeChat(
            freeModel,
            AiChatRequest(messages = listOf(AiMessage(AiMessageRole.USER, "Spawn a hero"))),
        )
        assertEquals("Hello RGE!", response.content)
        assertEquals(1, response.toolCalls.size)
        assertEquals("create_entity", response.toolCalls[0].name)
        assertEquals("""{"name":"Hero"}""", response.toolCalls[0].argumentsJson)

        // Verify the HTTP request body explicitly disabled paid fallbacks.
        server.takeRequest() // consume /api/v1/key
        val chatReq = server.takeRequest()
        val bodyStr = chatReq.body.readUtf8()
        assertTrue(bodyStr.contains("\"allow_fallbacks\":false"))
    }

    @Test
    fun openRouterRateLimitReturnsQuotaExhaustedChunk() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setBody("rate limit exceeded"))
        val adapter = OpenRouterFreeAdapter(
            apiKeyProvider = { "sk-or-test" },
            baseUrl = server.url("/").toString(),
            clockMs = { fixedNow },
        )
        val freeModel = AiModelDescriptor(
            id = "qwen/qwen3:free",
            name = "Qwen3 Free",
            provider = AiProviderKind.OPENROUTER_FREE,
            pricing = ModelPricing("0", "0", "0", "0", "0", false),
            fetchedAtEpochMs = fixedNow,
            expiresAtEpochMs = fixedNow + FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
        )

        val chunks = adapter.streamChat(
            freeModel,
            AiChatRequest(messages = listOf(AiMessage(AiMessageRole.USER, "hi"))),
        ).toList()
        assertEquals(1, chunks.size)
        val err = chunks.first() as AiChatChunk.Error
        assertTrue(err.isQuotaExhausted)
    }

    @Test
    fun ollamaLocalDiscoversAndStreamsNdjsonOfflineWithoutCloudConsent() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"models":[{"name":"qwen2.5-coder:7b"}]}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    listOf(
                        """{"message":{"role":"assistant","content":"Local "},"done":false}""",
                        """{"message":{"role":"assistant","content":"reply"},"done":true,"done_reason":"stop"}""",
                    ).joinToString("\n"),
                ),
        )

        val vault = InMemoryCredentialVault(
            ollamaUrl = server.url("/").toString().trimEnd('/'),
            activeProvider = AiProviderKind.OLLAMA_LOCAL,
            privacyConsent = false, // Local Ollama works offline without cloud consent.
        )
        val router = AiRouterService(
            vault = vault,
            ollamaAdapter = OllamaLocalAdapter(
                baseUrlProvider = { vault.getOllamaBaseUrl() },
                clockMs = { fixedNow },
            ),
            clockMs = { fixedNow },
        )

        val models = router.discoverFreeModels(AiProviderKind.OLLAMA_LOCAL)
        assertEquals(1, models.size)
        assertEquals("qwen2.5-coder:7b", models[0].id)

        val response = router.completeChat(
            models[0],
            AiChatRequest(messages = listOf(AiMessage(AiMessageRole.USER, "ping"))),
        )
        assertEquals("Local reply", response.content)
        assertEquals("stop", response.finishReason)
    }

    @Test(expected = CloudPrivacyConsentRequiredException::class)
    fun routerBlocksCloudChatUntilPrivacyConsentIsGranted() = runTest {
        val vault = InMemoryCredentialVault(
            openRouterKey = "sk-or-test",
            privacyConsent = false,
        )
        val router = AiRouterService(
            vault = vault,
            openRouterAdapter = OpenRouterFreeAdapter(
                apiKeyProvider = { vault.getOpenRouterApiKey() },
                baseUrl = server.url("/").toString(),
                clockMs = { fixedNow },
            ),
            clockMs = { fixedNow },
        )
        val freeModel = AiModelDescriptor(
            id = "qwen/qwen3:free",
            name = "Qwen3 Free",
            provider = AiProviderKind.OPENROUTER_FREE,
            pricing = ModelPricing("0", "0", "0", "0", "0", false),
            fetchedAtEpochMs = fixedNow,
            expiresAtEpochMs = fixedNow + FreeModelPolicy.DEFAULT_CATALOG_TTL_MS,
        )

        router.completeChat(
            freeModel,
            AiChatRequest(messages = listOf(AiMessage(AiMessageRole.USER, "hello"))),
        )
    }

    @Test(expected = FreePolicyViolationException::class)
    fun routerRejectsPublicOllamaEndpoint() = runTest {
        val vault = InMemoryCredentialVault()
        vault.saveOllamaBaseUrl("https://evil.example.com:11434")
    }

    @Test
    fun openRouterAllowsFreeModelsThatOmitOptionalPricingFields() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": [
                        {
                          "id": "meta/muse-ember-1.1:free",
                          "name": "Muse Ember Free",
                          "context_length": 131072,
                          "supported_parameters": ["tools"],
                          "pricing": {"prompt": "0", "completion": "0"}
                        },
                        {
                          "id": "explicit/null-request:free",
                          "name": "Null Request",
                          "pricing": {"prompt": "0", "completion": "0", "request": null}
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val adapter = OpenRouterFreeAdapter(
            apiKeyProvider = { null },
            baseUrl = server.url("/").toString(),
            clockMs = { fixedNow },
        )
        val models = adapter.discoverFreeModels()
        assertEquals(1, models.size)
        assertEquals("meta/muse-ember-1.1:free", models.first().id)
    }

    @Test
    fun openCodeZenDiscoversOnlyVerifiedZeroCostModels() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": [
                        {
                          "id": "big-pickle",
                          "name": "Big Pickle",
                          "limit": {"context": 128000},
                          "tools": {"supported": true},
                          "cost": {"text": {"input": {"price": 0}, "output": {"price": 0}}}
                        },
                        {
                          "id": "paid-pro",
                          "name": "Paid Pro",
                          "cost": {"text": {"input": {"price": 2.5}, "output": {"price": 10.0}}}
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val adapter = OpenCodeZenAdapter(
            apiKeyProvider = { null },
            baseUrl = server.url("/").toString(),
            clockMs = { fixedNow },
        )
        val models = adapter.discoverFreeModels()
        assertEquals(1, models.size)
        assertEquals("big-pickle", models.first().id)
        assertTrue(models.first().supportsTools)
        assertEquals(128000, models.first().contextLength)
    }
}
