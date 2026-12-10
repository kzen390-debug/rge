# RGE Security Model & Threat-Model Matrix

All imported `.rge` archives, `.rhai` scripts, asset binaries, and LLM responses/tool calls are **untrusted input**. Every security boundary is enforced in compiled Rust and Kotlin code — never solely via LLM prompts.

## Core Security Pillars

1. **Archive Safety (`rge-format`)**
   - Path canonicalization rejecting `..`, `.`, leading `/`, backslashes (`\`), drive prefixes (`C:`), null bytes (`\0`), and unrecognized top-level directories.
   - POSIX symlink (`S_IFLNK`) rejection and raw ZIP central-directory duplicate-entry scanning.
   - Streaming decompression caps: 100 MB archive, 250 MB total uncompressed, 16 MB per asset, 2 MB per text entry, 2,000 max entries, and 100:1 deflate compression ratio cap.
   - Mandatory 1-to-1 SHA-256 verification for every non-manifest entry.

2. **Script Sandboxing (`rge-scripting`)**
   - Strict Rhai execution limits: `25,000` operations/hook (live), `32` call levels, `32/16` expression depth, `64 KiB` max string, `1,024` max array, `256` max map.
   - Zero OS, filesystem, shell, network, or `eval` bindings; stdout/stderr suppressed.
   - Per-entity fault quarantine: a misbehaving or malicious script faults in isolation without affecting sibling entities or crashing the frame loop.

3. **JNI FFI Panic Containment (`rge-android`)**
   - All `extern "system"` JNI entrypoints route through `with_handle` wrapped in `std::panic::catch_unwind`, preventing undefined behavior (UB) from Rust panics unwinding across FFI.

4. **Prompt Injection, Tool Gating & Free-Only AI Policy (`:core-ai`, `:feature-ai-studio`)**
   - Mode-enforced `AiToolRegistry`: `ASK` and `PLAN` strictly block all write and runtime tools; unregistered shell/OS/network tools (`exec`, `bash`, `curl`, `read_file`) are rejected in every mode.
   - Staged-only writes via `ProjectAgentExecutor`, automatic pre-change `.rge` checkpoints, and mandatory explicit confirmation for destructive actions (`delete_entity`).
   - Fail-closed `FreeModelPolicy` (zero pricing, no conditional pricing, 6-hour catalog TTL) and `LocalNetworkGuard` SSRF protection (blocks cloud metadata `169.254.169.254`, public IPs, userinfo bypasses, and non-HTTP schemes).
   - `SecretRedactor` scrubs API keys and bearer tokens across prompts, context snapshots, chat messages, and audit logs.

5. **Privacy, Offline Guarantee & Crash Recovery (`AtomicProjectStore`)**
   - Full game engine runs 100% offline; cloud AI requires explicit privacy consent before first send.
   - API keys (Android Keystore / Tink) and Room chat logs are excluded from `.rge` exports.
   - Atomic `fsync` + temp-file rename autosaves (`autosave.rge.tmp` -> `autosave.rge`) with rotating `autosave.prev.rge` backup, `crash_quarantine/` preservation of corrupt archives, `session.lock` unclean-shutdown detection, and 3-crash boot-loop safe-mode fallback.

## Automated Threat-Model Test Coverage

| Threat Category | Compiled Mitigation | Automated Test Suite |
| --- | --- | --- |
| ZIP slip, backslash, null-byte, symlink, zip-bomb, SHA-256 tamper | `rge-format::RgeArchive::read_and_validate` | `rust/crates/rge-format/tests/threat_model.rs` |
| Infinite loop, recursion overflow, memory exhaustion, OS/eval escape | `rge-scripting::ScriptEngine` + `SandboxLimits` | `rust/crates/rge-scripting/tests/sandbox_threat_model.rs` |
| Rust panic unwinding across Android JNI FFI | `rge-android::with_handle` (`catch_unwind`) | `rust/crates/rge-android/src/lib.rs` (`jni_handle_catches_panic_...`) |
| Prompt injection, rogue shell tools, path traversal, destructive delete | `AiToolRegistry` + `ProjectAgentExecutor` | `android/feature-ai-studio/.../SecurityThreatModelTest.kt` |
| Secret leakage, paid-model bypass, SSRF (`169.254.169.254`) | `SecretRedactor`, `FreeModelPolicy`, `LocalNetworkGuard` | `android/feature-ai-studio/.../SecurityThreatModelTest.kt` |
| Corrupt autosave, power-loss truncation, crash boot-loop | `AtomicProjectStore` (`fsync` + backup + quarantine) | `android/feature-ai-studio/.../SecurityThreatModelTest.kt` |
