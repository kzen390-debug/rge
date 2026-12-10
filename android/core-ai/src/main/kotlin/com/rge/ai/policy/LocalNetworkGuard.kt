package com.rge.ai.policy

import java.net.URI

/**
 * Enforces that local Ollama endpoints resolve strictly to loopback or RFC 1918 private LAN hosts.
 * Blocks public internet domains, cloud metadata IPs (169.254.169.254), and non-HTTP schemes.
 */
object LocalNetworkGuard {

    const val DEFAULT_OLLAMA_URL: String = "http://127.0.0.1:11434"

    fun isAllowedOllamaUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false

        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (!uri.userInfo.isNullOrEmpty()) return false

        val host = uri.host?.lowercase()?.trim('[', ']') ?: return false
        if (host.isEmpty()) return false

        if (host == "localhost" || host == "localhost.localdomain" || host == "ip6-localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") {
            return true
        }

        val ipv4 = parseIpv4Octets(host) ?: return false
        return isLoopbackOrRfc1918(ipv4)
    }

    fun requireAllowedOllamaUrl(rawUrl: String): String {
        val normalized = rawUrl.trim().trimEnd('/')
        if (!isAllowedOllamaUrl(normalized)) {
            throw FreePolicyViolationException(
                modelId = "ollama",
                reason = BlockReason.UNTRUSTED_LOCAL_HOST,
                detail = "Ollama URL must use loopback or RFC 1918 private LAN address: $rawUrl",
            )
        }
        return normalized
    }

    private fun parseIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            // Reject leading zeros (e.g. 010.0.0.1) to prevent octal-interpretation bypasses.
            if (part.length > 1 && part.startsWith('0')) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }

    private fun isLoopbackOrRfc1918(o: IntArray): Boolean {
        // 127.0.0.0/8 (loopback)
        if (o[0] == 127) return true
        // 10.0.0.0/8 (RFC 1918)
        if (o[0] == 10) return true
        // 172.16.0.0/12 (RFC 1918)
        if (o[0] == 172 && o[1] in 16..31) return true
        // 192.168.0.0/16 (RFC 1918)
        if (o[0] == 192 && o[1] == 168) return true
        return false
    }
}
