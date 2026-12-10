# RGE Strict Free-Only AI Policy

**Mandatory Architectural Rule:** RGE AI Studio supports ONLY genuinely free AI inference. Paid models, paid fallbacks, credit purchases, and auto-upgrades are strictly prohibited.

## `FreeModelPolicy` Verification Gate (Fail-Closed)
A cloud model is allowed ONLY if:
1. `prompt`, `completion`, `request`, `image`, and `internal_reasoning` prices are all verifiably `0`.
2. `hasConditionalOverrides == false` (blocks conditional paid tiers).
3. Metadata is fresh (`now < expiresAtEpochMs`, default 6-hour TTL).
4. Missing, null, or unparseable pricing is ALWAYS blocked.

## v1 Supported Providers
1. **OpenRouter (Verified Free Catalog):** Discovered dynamically via `GET /api/v1/models`; quota checked via `GET /api/v1/key`. Free accounts are capped by OpenRouter at 20 RPM / 50 RPD without credits.
2. **Local Ollama (Unmetered Local/LAN):** Restricted to loopback or RFC 1918 private LAN addresses.

## Credential Security
BYOK keys are stored exclusively in Jetpack DataStore encrypted with Google Tink (`AndroidKeysetManager` + AES256-GCM) backed by Android Keystore. Keys are never written to `.rge` files, chat history, or logs.
