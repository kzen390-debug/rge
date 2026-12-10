# Phase 7 Handoff Checkpoint (Free-Only AI Infrastructure)

- **Date:** 2026-12-10
- **Status:** Implemented (`android/core-ai` module + unit test suite + `:app` & CI wiring).
- **Unlocks:** Phase 8 (Conversational AI Studio UI, Room Persistence & Context Builder)

## Delivered Components
- **New Android Library Module `android/core-ai` (`com.rge.ai`):**
  - **`policy/FreeModelPolicy.kt` (Fail-Closed Gate — ADR-003):**
    - Verifies that `prompt`, `completion`, `request`, `image`, and `internal_reasoning` are all non-null, parseable `BigDecimal` values equal to `0`, `hasConditionalOverrides == false`, and metadata is within its 6-hour TTL (`now < expiresAtEpochMs`).
    - Missing, null, blank, or unparseable pricing is always blocked; `requireAllowed(...)` throws `FreePolicyViolationException` before any inference call can fire.
  - **`policy/LocalNetworkGuard.kt`:**
    - Restricts Ollama endpoints strictly to loopback (`localhost`, `127.0.0.0/8`, `::1`) and RFC 1918 private LAN (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`); rejects public domains, cloud metadata IPs (`169.254.169.254`), userinfo credentials, and octal IP bypasses.
  - **`provider/OpenRouterFreeAdapter.kt`:**
    - Dynamic verified-free discovery via `GET /api/v1/models`, free-tier quota inspection via `GET /api/v1/key` (20 RPM / 50 RPD without credits), SSE streaming + tool-call accumulation via `POST /api/v1/chat/completions` with `provider.allow_fallbacks = false`, HTTPS enforcement on remote hosts, and zero-cost handling for HTTP `429`/`402`.
  - **`provider/OllamaLocalAdapter.kt`:**
    - Unmetered local/LAN Ollama discovery (`GET /api/tags`) and NDJSON streaming chat + tool calls (`POST /api/chat`) gated by `LocalNetworkGuard` and `FreeModelPolicy`.
  - **`security/TinkCredentialVault.kt` & `security/CredentialVault.kt`:**
    - Jetpack DataStore encrypted with Google Tink (`AndroidKeysetManager` + `AES256_GCM`) backed by Android Keystore (`android-keystore://rge_ai_master_key`), plus `InMemoryCredentialVault` for JVM unit tests.
  - **`AiRouterService.kt`:**
    - Unified router coordinating active provider selection, 6-hour catalog caching, and mandatory explicit cloud privacy consent for OpenRouter while allowing local Ollama offline.
- **Unit Tests & CI:**
  - `FreeModelPolicyTest.kt` & `AiProvidersAndRouterTest.kt` (OkHttp `MockWebServer` + `kotlinx-coroutines-test`).
  - Wired `:core-ai` into `android/settings.gradle.kts`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, and `.github/workflows/android-build.yml` (`gradle :core-ai:testDebugUnitTest :app:assembleDebug`).
