# ADR-003: Strict Zero-Cost AI Policy with Dynamic Discovery & Fail-Closed Gate

- **Status:** Accepted
- **Context:** Users must never incur accidental API charges, paid model fallbacks, or subscription prompts.
- **Decision:** Enforce a non-bypassable `FreeModelPolicy` gate requiring verifiable zero pricing across all token/request fields, zero conditional pricing overrides, and fresh catalog TTL (6 hours). Ship v1 with OpenRouter verified-free models and local LAN Ollama; store keys via Jetpack DataStore + Google Tink + Android Keystore (replacing deprecated `EncryptedSharedPreferences`).
- **Consequences:** Free cloud quotas (e.g., OpenRouter 50 RPD without credits) can be exhausted mid-session; mitigated via transparent quota tracking, compact context, bounded 3-attempt repair, and local Ollama support.
