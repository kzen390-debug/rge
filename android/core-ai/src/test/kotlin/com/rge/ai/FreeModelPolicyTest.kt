package com.rge.ai

import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.BlockReason
import com.rge.ai.policy.FreeModelPolicy
import com.rge.ai.policy.FreePolicyViolationException
import com.rge.ai.policy.LocalNetworkGuard
import com.rge.ai.policy.ModelPricing
import com.rge.ai.policy.PolicyDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeModelPolicyTest {

    private val now = 1_700_000_000_000L
    private val validExpires = now + FreeModelPolicy.DEFAULT_CATALOG_TTL_MS

    private fun validOpenRouterModel(
        pricing: ModelPricing? = ModelPricing(
            prompt = "0",
            completion = "0.0",
            request = "0",
            image = "0.000",
            internalReasoning = "0",
            hasConditionalOverrides = false,
        ),
        expiresAt: Long = validExpires,
    ) = AiModelDescriptor(
        id = "qwen/qwen3-coder:free",
        name = "Qwen3 Coder (free)",
        provider = AiProviderKind.OPENROUTER_FREE,
        contextLength = 32768,
        supportsTools = true,
        supportsStreaming = true,
        pricing = pricing,
        fetchedAtEpochMs = now,
        expiresAtEpochMs = expiresAt,
    )

    @Test
    fun allowsVerifiedZeroCostFreshOpenRouterModel() {
        val decision = FreeModelPolicy.verify(validOpenRouterModel(), nowEpochMs = now + 1_000L)
        assertTrue(decision is PolicyDecision.Allowed)
    }

    @Test
    fun blocksNonZeroPriceInAnyField() {
        val cases = listOf(
            ModelPricing("0.000001", "0", "0", "0", "0", false),
            ModelPricing("0", "0.001", "0", "0", "0", false),
            ModelPricing("0", "0", "0.01", "0", "0", false),
            ModelPricing("0", "0", "0", "0.005", "0", false),
            ModelPricing("0", "0", "0", "0", "0.0002", false),
        )
        for (pricing in cases) {
            val decision = FreeModelPolicy.verify(validOpenRouterModel(pricing = pricing), nowEpochMs = now)
            assertTrue("Expected blocked for $pricing", decision is PolicyDecision.Blocked)
            assertEquals(BlockReason.NON_ZERO_PRICE, (decision as PolicyDecision.Blocked).reason)
        }
    }

    @Test
    fun blocksMissingOrNullPricingFailClosed() {
        val nullPricing = FreeModelPolicy.verify(validOpenRouterModel(pricing = null), nowEpochMs = now)
        assertEquals(BlockReason.MISSING_PRICING, (nullPricing as PolicyDecision.Blocked).reason)

        val missingField = FreeModelPolicy.verify(
            validOpenRouterModel(
                pricing = ModelPricing("0", "0", "0", "0", null, false),
            ),
            nowEpochMs = now,
        )
        assertEquals(BlockReason.MISSING_PRICING, (missingField as PolicyDecision.Blocked).reason)
    }

    @Test
    fun blocksUnparseablePricingStrings() {
        val decision = FreeModelPolicy.verify(
            validOpenRouterModel(
                pricing = ModelPricing("free", "0", "0", "0", "0", false),
            ),
            nowEpochMs = now,
        )
        assertEquals(BlockReason.UNPARSEABLE_PRICE, (decision as PolicyDecision.Blocked).reason)
    }

    @Test
    fun blocksConditionalOverrides() {
        val decision = FreeModelPolicy.verify(
            validOpenRouterModel(
                pricing = ModelPricing("0", "0", "0", "0", "0", hasConditionalOverrides = true),
            ),
            nowEpochMs = now,
        )
        assertEquals(BlockReason.CONDITIONAL_OVERRIDES_PRESENT, (decision as PolicyDecision.Blocked).reason)
    }

    @Test
    fun blocksExpiredCatalogMetadata() {
        val decision = FreeModelPolicy.verify(validOpenRouterModel(), nowEpochMs = validExpires)
        assertEquals(BlockReason.STALE_CATALOG, (decision as PolicyDecision.Blocked).reason)
    }

    @Test(expected = FreePolicyViolationException::class)
    fun requireAllowedThrowsForPaidModel() {
        FreeModelPolicy.requireAllowed(
            validOpenRouterModel(pricing = ModelPricing("0.0005", "0.001", "0", "0", "0", false)),
            nowEpochMs = now,
        )
    }

    @Test
    fun localNetworkGuardAllowsLoopbackAndRfc1918Only() {
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://127.0.0.1:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://localhost:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://[::1]:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://10.0.0.25:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://172.16.4.10:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://172.31.255.1:11434"))
        assertTrue(LocalNetworkGuard.isAllowedOllamaUrl("http://192.168.1.42:11434"))

        // Reject public hosts, cloud metadata IPs, non-RFC1918 ranges, userinfo, and octal tricks.
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("https://api.openai.com"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("http://8.8.8.8:11434"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("http://169.254.169.254/latest/meta-data"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("http://172.32.0.1:11434"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("http://user:pass@127.0.0.1:11434"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("http://010.0.0.1:11434"))
        assertFalse(LocalNetworkGuard.isAllowedOllamaUrl("file:///etc/passwd"))
    }
}
