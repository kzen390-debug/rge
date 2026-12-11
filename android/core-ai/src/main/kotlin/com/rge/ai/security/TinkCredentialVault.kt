package com.rge.ai.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.rge.ai.policy.AiProviderKind
import com.rge.ai.policy.LocalNetworkGuard
import kotlinx.coroutines.flow.first
import java.nio.charset.StandardCharsets
import java.util.Base64

private val Context.rgeAiVaultDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "rge_ai_credential_vault",
)

/**
 * Production Android credential store using Jetpack DataStore + Google Tink (`AES256_GCM`)
 * wrapped by an Android Keystore master key (`android-keystore://rge_ai_master_key`).
 *
 * Replaces deprecated `EncryptedSharedPreferences` per ADR-003.
 */
class TinkCredentialVault(
    context: Context,
) : CredentialVault {

    private val appContext = context.applicationContext
    private val dataStore = appContext.rgeAiVaultDataStore

    private val aead: Aead by lazy {
        AeadConfig.register()
        val keysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_NAME, KEYSET_PREF_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        @Suppress("DEPRECATION")
        keysetHandle.getPrimitive(Aead::class.java)
    }

    override suspend fun saveOpenRouterApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            clearOpenRouterApiKey()
            return
        }
        val encrypted = aead.encrypt(
            trimmed.toByteArray(StandardCharsets.UTF_8),
            AAD_OPENROUTER_KEY,
        )
        val encoded = Base64.getEncoder().encodeToString(encrypted)
        dataStore.edit { prefs ->
            prefs[KEY_OPENROUTER_CIPHERTEXT] = encoded
        }
    }

    override suspend fun getOpenRouterApiKey(): String? {
        val prefs = dataStore.data.first()
        val encoded = prefs[KEY_OPENROUTER_CIPHERTEXT] ?: return null
        return runCatching {
            val ciphertext = Base64.getDecoder().decode(encoded)
            val plaintext = aead.decrypt(ciphertext, AAD_OPENROUTER_KEY)
            String(plaintext, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    override suspend fun clearOpenRouterApiKey() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_OPENROUTER_CIPHERTEXT)
        }
    }

    override suspend fun saveOpenCodeApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            clearOpenCodeApiKey()
            return
        }
        val encrypted = aead.encrypt(
            trimmed.toByteArray(StandardCharsets.UTF_8),
            AAD_OPENCODE_KEY,
        )
        val encoded = Base64.getEncoder().encodeToString(encrypted)
        dataStore.edit { prefs ->
            prefs[KEY_OPENCODE_CIPHERTEXT] = encoded
        }
    }

    override suspend fun getOpenCodeApiKey(): String? {
        val prefs = dataStore.data.first()
        val encoded = prefs[KEY_OPENCODE_CIPHERTEXT] ?: return null
        return runCatching {
            val ciphertext = Base64.getDecoder().decode(encoded)
            val plaintext = aead.decrypt(ciphertext, AAD_OPENCODE_KEY)
            String(plaintext, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    override suspend fun clearOpenCodeApiKey() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_OPENCODE_CIPHERTEXT)
        }
    }

    override suspend fun saveOllamaBaseUrl(url: String) {
        val validated = LocalNetworkGuard.requireAllowedOllamaUrl(url)
        dataStore.edit { prefs ->
            prefs[KEY_OLLAMA_BASE_URL] = validated
        }
    }

    override suspend fun getOllamaBaseUrl(): String {
        val prefs = dataStore.data.first()
        val stored = prefs[KEY_OLLAMA_BASE_URL] ?: LocalNetworkGuard.DEFAULT_OLLAMA_URL
        return if (LocalNetworkGuard.isAllowedOllamaUrl(stored)) {
            stored
        } else {
            LocalNetworkGuard.DEFAULT_OLLAMA_URL
        }
    }

    override suspend fun getActiveProvider(): AiProviderKind {
        val prefs = dataStore.data.first()
        val raw = prefs[KEY_ACTIVE_PROVIDER] ?: AiProviderKind.OPENROUTER_FREE.name
        return runCatching { AiProviderKind.valueOf(raw) }.getOrDefault(AiProviderKind.OPENROUTER_FREE)
    }

    override suspend fun setActiveProvider(provider: AiProviderKind) {
        dataStore.edit { prefs ->
            prefs[KEY_ACTIVE_PROVIDER] = provider.name
        }
    }

    override suspend fun hasCloudPrivacyConsent(): Boolean {
        val prefs = dataStore.data.first()
        return prefs[KEY_CLOUD_PRIVACY_CONSENT] ?: false
    }

    override suspend fun setCloudPrivacyConsent(granted: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CLOUD_PRIVACY_CONSENT] = granted
        }
    }

    override suspend fun redactedSummary(): String {
        val prefs = dataStore.data.first()
        val hasKey = !prefs[KEY_OPENROUTER_CIPHERTEXT].isNullOrBlank()
        val provider = getActiveProvider()
        val ollamaUrl = getOllamaBaseUrl()
        val consent = hasCloudPrivacyConsent()
        return "provider=$provider, openrouter_key=${if (hasKey) "encrypted" else "unset"}, ollama_url=$ollamaUrl, consent=$consent"
    }

    override fun toString(): String = "TinkCredentialVault(redacted)"

    companion object {
        private const val KEYSET_NAME = "rge_ai_aead_keyset"
        private const val KEYSET_PREF_FILE = "rge_ai_tink_keyset_prefs"
        private const val MASTER_KEY_URI = "android-keystore://rge_ai_master_key"
        private val AAD_OPENROUTER_KEY = "rge.ai.openrouter.api_key.v1".toByteArray(StandardCharsets.UTF_8)
        private val AAD_OPENCODE_KEY = "rge.ai.opencode.api_key.v1".toByteArray(StandardCharsets.UTF_8)

        private val KEY_OPENROUTER_CIPHERTEXT = stringPreferencesKey("openrouter_api_key_enc")
        private val KEY_OPENCODE_CIPHERTEXT = stringPreferencesKey("opencode_api_key_enc")
        private val KEY_OLLAMA_BASE_URL = stringPreferencesKey("ollama_base_url")
        private val KEY_ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        private val KEY_CLOUD_PRIVACY_CONSENT = booleanPreferencesKey("cloud_privacy_consent")
    }
}
