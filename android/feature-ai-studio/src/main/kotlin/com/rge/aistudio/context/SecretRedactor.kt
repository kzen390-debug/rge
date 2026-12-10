package com.rge.aistudio.context

/**
 * Scrubs accidental API keys or bearer tokens from outbound prompts and persisted chat history
 * so credentials can never leak into LLM context, Room logs, or `.rge` exports.
 */
object SecretRedactor {
    private val openRouterKeyRegex = Regex("""sk-or-(?:v1-)?[A-Za-z0-9_-]{12,}""")
    private val genericBearerRegex = Regex("""(?i)Bearer\s+[A-Za-z0-9._-]{16,}""")
    private val genericApiKeyRegex = Regex("""(?i)(api[_-]?key\s*[:=]\s*["']?)[A-Za-z0-9._-]{16,}(["']?)""")

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(openRouterKeyRegex, "[REDACTED_OPENROUTER_KEY]")
            .replace(genericBearerRegex, "Bearer [REDACTED_TOKEN]")
            .replace(genericApiKeyRegex, "$1[REDACTED_KEY]$2")
    }
}
