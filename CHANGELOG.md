# Changelog

All notable changes to RGE are documented in this file.

## [1.0.0] - 2026-12-10

### Added
- **Core Engine & `.rge` Format (Phases 0–4):**
  - Portable ZIP-based `.rge` v1 archive format with Draft 2020-12 JSON schemas, SHA-256 entry verification, and Zip-Slip / Zip-Bomb / symlink hardening (`rge-format`).
  - Headless 2D world runtime (`rge-core`), `wgpu` 2D sprite batcher & offscreen PNG renderer (`rge-renderer`), `rapier2d` enhanced-determinism physics (`rge-physics`), WAV mixer (`rge-audio`), sprite animation (`rge-animation`), and sandboxed `rhai` scripting (`rge-scripting`).
  - 16 KB ELF page-size aligned `arm64-v8a` JNI runtime (`rge-android`) with panic-safe FFI boundary.
- **Visual Editor & Automated Testing (Phases 5–6):**
  - Mobile-first Jetpack Compose visual editor (`:app`, `:core-bridge`) with live Play/Stop scene snapshots, touch virtual gamepad, grid snap, collider debug overlay, Undo/Redo, and SAF import/export.
  - Deterministic headless gameplay test runner and SSIM/RMSE/PSNR visual diffing (`rge-testkit`, `rge-cli validate|inspect|test|diff`).
- **RGE AI Studio (Phases 7–10):**
  - Strictly free-only AI provider layer (`:core-ai`) with fail-closed `FreeModelPolicy`, Tink Android Keystore credential vault, and Local Network Guard (SSRF protection).
  - Conversational AI Studio (`:feature-ai-studio`) with Room chat persistence, context builder, typed agent tool registry, staged diff preview, 1-tap checkpoints, and bounded 3-attempt test-driven self-repair with verification badges.
- **Security Hardening & Crash Recovery (Phase 11):**
  - Comprehensive Rust & Kotlin threat-model test suites covering archive attacks, Rhai sandbox escapes, free-only policy bypasses, SSRF, and audit log secret redaction.
  - Atomic `fsync` + rotating backup autosave (`AtomicProjectStore`) with crash-loop Safe Mode fallback.
- **Performance Validation, Starter Games & Signed Release (Phase 12):**
  - `rge-cli bench` performance suite verifying 200-sprite / 100-body stress scenes (`1.63 ms` P95, `1.71 ms` P99, `1.43 ms` load in release mode) and `docs/PERFORMANCE_VALIDATION.md`.
  - Three bundled playable starter games with passing deterministic `.rgetest.json` suites: **Skybound Runner** (`platformer_starter.rge`), **Neon Arena** (`topdown_arena.rge`), and **Stack & Smash** (`physics_sandbox.rge`), selectable directly from the editor project menu.
  - Signed `v1.0.0` Android release build configuration (R8 minification, ProGuard rules, `<= 25 MB` APK size gate, and `.github/workflows/release.yml`).
