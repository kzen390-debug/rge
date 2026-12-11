package com.rge.ai.policy

import java.math.BigDecimal

/**
 * Reason why [FreeModelPolicy] blocked a model from being discovered or invoked.
 */
enum class BlockReason {
    MISSING_PRICING,
    UNPARSEABLE_PRICE,
    NON_ZERO_PRICE,
    CONDITIONAL_OVERRIDES_PRESENT,
    STALE_CATALOG,
    UNTRUSTED_LOCAL_HOST,
}

/**
 * Result of evaluating a candidate model through [FreeModelPolicy.verify].
 */
sealed interface PolicyDecision {
    data class Allowed(val model: AiModelDescriptor) : PolicyDecision
    data class Blocked(
        val modelId: String,
        val reason: BlockReason,
        val detail: String,
    ) : PolicyDecision
}

/**
 * Thrown whenever an adapter or caller attempts to invoke a model that fails [FreeModelPolicy].
 */
class FreePolicyViolationException(
    val modelId: String,
    val reason: BlockReason,
    val detail: String,
) : SecurityException("FreeModelPolicy blocked '$modelId' ($reason): $detail")

/**
 * Non-bypassable, fail-closed zero-cost verification gate (ADR-003).
 *
 * A cloud model (`OPENROUTER_FREE`) is allowed ONLY if:
 * 1. `prompt`, `completion`, `request`, `image`, and `internalReasoning` are ALL non-null,
 *    parseable as [BigDecimal], and numerically equal to `0`.
 * 2. `hasConditionalOverrides == false`.
 * 3. Catalog metadata is fresh (`nowEpochMs < expiresAtEpochMs`, default 6-hour TTL).
 * 4. Missing, null, blank, or unparseable pricing is ALWAYS blocked.
 *
 * A local model (`OLLAMA_LOCAL`) is allowed ONLY if:
 * 1. Its catalog metadata is fresh (`nowEpochMs < expiresAtEpochMs`).
 * 2. When an endpoint URL is supplied, it passes [LocalNetworkGuard.isAllowedOllamaUrl].
 */
object FreeModelPolicy {

    const val DEFAULT_CATALOG_TTL_MS: Long = 6L * 60L * 60L * 1000L

    fun verify(
        model: AiModelDescriptor,
        nowEpochMs: Long = System.currentTimeMillis(),
        endpointUrl: String? = null,
    ): PolicyDecision {
        if (model.expiresAtEpochMs <= model.fetchedAtEpochMs || nowEpochMs >= model.expiresAtEpochMs) {
            return PolicyDecision.Blocked(
                modelId = model.id,
                reason = BlockReason.STALE_CATALOG,
                detail = "Catalog metadata expired (now=$nowEpochMs, expires=${model.expiresAtEpochMs})",
            )
        }

        return when (model.provider) {
            AiProviderKind.OPENROUTER_FREE -> verifyOpenRouterFree(model)
            AiProviderKind.OPENCODE_ZEN -> verifyOpenRouterFree(model)
            AiProviderKind.OLLAMA_LOCAL -> verifyOllamaLocal(model, endpointUrl)
        }
    }

    fun filterAllowed(
        models: List<AiModelDescriptor>,
        nowEpochMs: Long = System.currentTimeMillis(),
        endpointUrl: String? = null,
    ): List<AiModelDescriptor> = models.mapNotNull { model ->
        when (verify(model, nowEpochMs, endpointUrl)) {
            is PolicyDecision.Allowed -> model
            is PolicyDecision.Blocked -> null
        }
    }

    fun requireAllowed(
        model: AiModelDescriptor,
        nowEpochMs: Long = System.currentTimeMillis(),
        endpointUrl: String? = null,
    ): AiModelDescriptor {
        return when (val decision = verify(model, nowEpochMs, endpointUrl)) {
            is PolicyDecision.Allowed -> decision.model
            is PolicyDecision.Blocked -> throw FreePolicyViolationException(
                modelId = decision.modelId,
                reason = decision.reason,
                detail = decision.detail,
            )
        }
    }

    private fun verifyOpenRouterFree(model: AiModelDescriptor): PolicyDecision {
        val pricing = model.pricing ?: return PolicyDecision.Blocked(
            modelId = model.id,
            reason = BlockReason.MISSING_PRICING,
            detail = "Cloud model pricing metadata is null",
        )

        if (pricing.hasConditionalOverrides) {
            return PolicyDecision.Blocked(
                modelId = model.id,
                reason = BlockReason.CONDITIONAL_OVERRIDES_PRESENT,
                detail = "Model declares conditional or tiered pricing overrides",
            )
        }

        val requiredFields = listOf(
            "prompt" to pricing.prompt,
            "completion" to pricing.completion,
            "request" to pricing.request,
            "image" to pricing.image,
            "internal_reasoning" to pricing.internalReasoning,
        )

        for ((fieldName, rawValue) in requiredFields) {
            if (rawValue.isNullOrBlank()) {
                return PolicyDecision.Blocked(
                    modelId = model.id,
                    reason = BlockReason.MISSING_PRICING,
                    detail = "Missing required pricing field '$fieldName'",
                )
            }
            val parsed = parseStrictDecimal(rawValue) ?: return PolicyDecision.Blocked(
                modelId = model.id,
                reason = BlockReason.UNPARSEABLE_PRICE,
                detail = "Unparseable price '$rawValue' in field '$fieldName'",
            )
            if (parsed.compareTo(BigDecimal.ZERO) != 0) {
                return PolicyDecision.Blocked(
                    modelId = model.id,
                    reason = BlockReason.NON_ZERO_PRICE,
                    detail = "Non-zero price '$rawValue' in field '$fieldName'",
                )
            }
        }

        return PolicyDecision.Allowed(model)
    }

    private fun verifyOllamaLocal(
        model: AiModelDescriptor,
        endpointUrl: String?,
    ): PolicyDecision {
        if (endpointUrl != null && !LocalNetworkGuard.isAllowedOllamaUrl(endpointUrl)) {
            return PolicyDecision.Blocked(
                modelId = model.id,
                reason = BlockReason.UNTRUSTED_LOCAL_HOST,
                detail = "Ollama endpoint '$endpointUrl' is outside loopback / RFC 1918 LAN",
            )
        }
        return PolicyDecision.Allowed(model)
    }

    private fun parseStrictDecimal(raw: String): BigDecimal? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { BigDecimal(trimmed) }.getOrNull()
    }
}
