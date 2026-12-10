# RGE Game Engine & RGE AI Studio — Comprehensive Technical Architecture, Research, and Development Masterplan

**Document Status:** Master Development Blueprint (Phase 0 Complete — Ready for Phase 1)  
**Target Platform:** Android (Kotlin + Jetpack Compose + Native Rust via NDK/JNI)  
**Core Mandate:** Offline-capable 2D native game engine + strictly zero-cost, provider-flexible conversational AI coding agent  
**Pre-Design Repository & Workspace Audit (December 10, 2026):**  
- **Local Workspace:** Inspected and confirmed greenfield prior to Phase 0 scaffolding.  
- **Google Drive Audit:** Confirmed no prior RGE repository or handoffs existed (only unrelated `Lanternbound` RPG docs).

---

## 1. Executive Summary

**RGE (Rust Game Engine)** is a native Android 2D game-development environment composed of two strictly decoupled subsystems:

1. **RGE Game Engine:** A lightweight, high-performance 2D game runtime written in Rust (`wgpu` + `rapier2d` + `rhai` + AAudio/Oboe) wrapped in a mobile-first Kotlin + Jetpack Compose visual editor. It stores games in a single, portable, ZIP-based `.rge` archive whose scenes and scripts are human- and AI-readable.
2. **RGE AI Studio:** An embedded, project-aware conversational coding agent that inspects `.rge` projects, generates and attaches Rhai gameplay scripts, edits scenes through validated staged tools, executes deterministic automated gameplay tests inside the Rust engine, diagnoses failures, and performs bounded self-repair—**strictly enforcing a zero-cost AI policy** that technically blocks all paid models, paid fallbacks, and automatic billing.

### Epistemic Clarity: Verified Facts vs. Recommendations vs. Phase 0 Locked Decisions

| Category | Items |
| :--- | :--- |
| **Verified Facts (Primary Sources, Dec 2026)** | `wgpu` `31.0.1` (MSRV 1.87.0, MIT/Apache-2.0) supports Vulkan + OpenGL ES 3 on Android; `rapier2d` `0.36.1` (Apache-2.0) provides `enhanced-determinism`; `rhai` `1.27.0` (MIT/Apache-2.0) provides operation/depth/size sandbox limits; `zip` `9.5.1`, `jni` `0.22.4` (MSRV 1.85.0), `serde_json` `1.0.147`; Android targetSdk 35/36 requires 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`); `EncryptedSharedPreferences` is deprecated in favor of Jetpack DataStore + Google Tink; OpenRouter `/api/v1/models` exposes explicit per-token pricing fields and `overrides`, with free-tier caps of 20 RPM / 50 RPD without credits; Ollama exposes a local OpenAI-compatible API (`/v1/chat/completions`, `/v1/models`, tool calling) with no billing. |
| **Architectural Recommendations** | Use a hybrid Kotlin/Compose UI + Rust core (`cdylib` via JNI); use a ZIP-based `.rge` archive with JSON scenes + Rhai scripts; build a headless deterministic `rge-testkit` sharing `rge-core`/`rge-physics`/`rge-scripting` independently from the Android UI; ship v1 with OpenRouter verified-free models + local Ollama, deferring on-device LLM inference until post-v1. |
| **Phase 0 Locked Defaults & Open Checks** | Locked `minSdk = 26` (Android 8.0+), `targetSdk = 35` (Android 15), primary ABI `arm64-v8a` with 16 KB alignment; `ndk` AAudio primary (`oboe` fallback); benchmark `AndroidExternalSurface` vs. `SurfaceView` on Android 15 in Phase 2; defer optional Gemini API free-tier adapter to v1.1. |

---

## 2. Product Vision

RGE combines Godot's scene tree, Unity's component model, a touch-native Android editor, and closed-loop agentic coding (inspired by OpenCode and Kilo Code) inside a conversational interface. RGE is a purpose-built 2D engine—not a wrapper around Godot, Unity, or Bevy. The Game Engine has zero dependency on AI providers, network connectivity, or credentials and operates 100% offline.

---

## 3. Target Users and User Workflows

```mermaid
flowchart LR
    A["1. Visual Editor (Compose)"] --> B["2. Save Staged .rge Project"]
    B --> C["3. RGE AI Studio Prompt"]
    C --> D["4. FreeModelPolicy Gate"]
    D --> E["5. Context Builder & Tool Calls"]
    E --> F["6. Checkpoint & Staged Edits"]
    F --> G["7. Schema & Rhai Validation"]
    G --> H["8. Deterministic Test Runner"]
    H -->|Pass| I["9. Diff Review & User Approval"]
    H -->|Fail & Attempts <= 3| E
    I --> J["10. Export Portable .rge"]
```

---

## 4. Goals and Non-Goals

| Goals (v1.0) | Non-Goals (Out of Scope for v1.0) |
| :--- | :--- |
| Native Android 2D runtime in Rust (`wgpu`, `rapier2d`, `rhai`). | 3D rendering, 3D physics, or custom shader graph editors. |
| Touch-first visual scene editor in Kotlin + Jetpack Compose. | Compiling arbitrary native Rust code on-device for gameplay scripts. |
| Portable, versioned ZIP-based `.rge` format readable by humans and AI. | Exporting standalone Play Store `.aab`/`.apk` builds directly on-device. |
| Strictly zero-cost AI Studio with dynamic free-model verification. | Paid API keys, paid model fallbacks, subscription billing, or hosted RGE gateways. |
| Real tool-using AI coding agent with checkpoints, diffs, and rollback. | Unrestricted shell execution or arbitrary Android filesystem access for AI. |
| Built-in deterministic test runner with bounded 3-attempt AI self-repair. | Bundling multi-gigabyte local LLMs inside the Android APK. |
| Full offline usability for all game-engine and editor features. | Multiplayer networking, cloud project sync, or asset marketplaces. |

---

## 5. Technical Research Findings

- **Android & Native:** Vulkan primary + OpenGL ES 3.0 fallback ([Android Developers Vulkan Guide](https://developer.android.com/blog/posts/vulkan-high-performance-android-gaming)); 16 KB ELF page alignment via `-Wl,-z,max-page-size=16384` ([cargo-ndk & Gradle Guide](https://medium.com/@ali.alacan/rust-in-android-part-2-one-click-builds-with-cargo-ndk-and-gradle-83a27042cf79)) built with [cargo-ndk](https://github.com/bbqsrc/cargo-ndk); Jetpack DataStore + Google Tink replacing deprecated `EncryptedSharedPreferences` ([Include Security](https://blog.includesecurity.com/2026/08/encryptedsharedpreferences-is-dead-heres-what-you-should-use-instead/)).
- **Rust Crates:** [wgpu 31.0.1](https://crates.io/crates/wgpu), [rapier2d 0.36.1](https://crates.io/crates/rapier2d) ([Rapier Docs](https://rapier.rs/docs/user_guides/rust/getting_started)), [rhai 1.27.0](https://docs.rs/crate/rhai/latest/source/Cargo.toml.orig) ([Rhai Safety](https://rhai.rs/book/safety/max-operations.html)), [zip 9.5.1](https://crates.io/crates/zip/range/%5E9), [jni 0.22.4](https://crates.io/crates/jni), [serde_json 1.0.147](https://crates.io/crates/serde_json/1.0.147), [AAudio / Oboe](https://www.davthecoder.com/blog/low-latency-audio-dsp-rust-android-aaudio-oboe) ([oboe](https://lib.rs/crates/oboe)).
- **AI Providers:** [OpenRouter Models](https://openrouter.ai/docs/guides/overview/models), [OpenRouter Pricing](https://openrouter.ai/pricing), [OpenRouter Rate Limits](https://openrouter.ai/docs/api_reference/limits); [Ollama OpenAI API](https://docs.ollama.com/api/openai-compatibility) & [Tool Calling](https://docs.ollama.com/capabilities/tool-calling); [Gemini API Rate Limits](https://aistudio.google.com/docs/rate-limits); [On-Device Android LLM RAM Benchmarks](https://vdf.ai/blog/local-llm-android-iphone/); [Kilo Code Architecture](https://kilo.ai/docs/contributing/architecture) & [AI Providers](https://kilo.ai/docs/ai-providers).

---

## 6. Technology Decisions and Alternatives

| Domain | Choice | Alternatives | Rationale |
| :--- | :--- | :--- | :--- |
| Android Editor UI | Kotlin + Jetpack Compose | Pure Rust (`egui`/`iced`) | Native touch, sheets, SAF pickers, IME. |
| Native Bridge | `jni 0.22.4` + batched command ring | UniFFI; fine-grained JNI | Low crossing overhead, explicit `ANativeWindow` lifetime. |
| 2D Renderer | `wgpu 31.0.1` (Vulkan + GLES3) | Raw GLES3 (`glow`); Skia | One WGSL pipeline, modern Vulkan speed + safe GLES3 fallback. |
| 2D Physics | `rapier2d 0.36.1` (`enhanced-determinism`) | Box2D C++; custom AABB | Pure Rust, rich shapes/sensors/layers, cross-platform determinism. |
| Scripting | `rhai 1.27.0` | Lua (`mlua`); Wasmtime | Pure Rust, trivial Android cross-compile, built-in sandboxing. |
| Audio | `ndk` AAudio (pure Rust, `minSdk 26+`) | `oboe`; `SoundPool` | Zero C++ NDK friction; `oboe` kept as fallback. |
| Project Format | ZIP `.rge` (JSON + Rhai + raw assets) | SQLite; protobuf | Inspectable, diffable, AI-editable, single-file portable. |
| Credential Vault | Jetpack DataStore + Tink + Keystore | `EncryptedSharedPreferences` | Non-deprecated, coroutine-safe, AEAD AES256-GCM. |

---

## 7. Overall System Architecture

```mermaid
flowchart TB
    subgraph AndroidApp["Android Application (Kotlin + Jetpack Compose)"]
        EditorUI["Visual Scene Editor"]
        AIStudioUI["RGE AI Studio Chat UI"]
        AgentOrch["AI Agent Orchestrator"]
        PolicyGate["FreeModelPolicy & Catalog"]
        Providers["Provider Adapters (OpenRouter / Ollama)"]
        StagedMgr["Checkpoint & Staged Change Manager"]
        KeyVault["Keystore + Tink Credential Vault"]
    end

    subgraph Bridge["JNI Command & Lifecycle Bridge (rge-android)"]
        JniApi["Batched Command Queue + Surface Lifecycle"]
    end

    subgraph RustEngine["Rust Workspace (Native Core)"]
        Format["rge-format (.rge ZIP / Schema / Migration)"]
        Core["rge-core (Scene Graph / Entities / Loop)"]
        Renderer["rge-renderer (wgpu Vulkan / GLES3)"]
        Physics["rge-physics (Rapier2D Deterministic)"]
        Scripting["rge-scripting (Rhai Sandboxed VM)"]
        Audio["rge-audio (AAudio / Mixer)"]
        Anim["rge-animation (Sprite Frames)"]
        Input["rge-input (Touch / Virtual Controls)"]
        TestKit["rge-testkit (Headless Deterministic Runner)"]
    end

    EditorUI --> StagedMgr
    EditorUI --> JniApi
    AIStudioUI --> AgentOrch
    AgentOrch --> PolicyGate
    PolicyGate --> Providers
    Providers --> KeyVault
    AgentOrch --> StagedMgr
    AgentOrch --> JniApi
    StagedMgr --> Format
    JniApi --> Core
    JniApi --> TestKit
    Core --> Format
    Core --> Renderer
    Core --> Physics
    Core --> Scripting
    Core --> Audio
    Core --> Anim
    Core --> Input
    TestKit --> Core
```

---

## 8. Android Architecture
- **Viewport Hosting:** `SurfaceView` / `AndroidExternalSurface` inside Compose; `surfaceCreated` acquires `ANativeWindow`, `surfaceChanged` posts resize, `surfaceDestroyed` executes a synchronous Rust teardown barrier before returning.
- **Lifecycle:** `configChanges="orientation|screenSize|screenLayout|smallestScreenSize"` prevents engine teardown on rotation; `ON_PAUSE` pauses simulation, mutes audio, flushes autosave.
- **Build & Storage:** `cargo-ndk` targets `arm64-v8a` (and `x86_64` for emulator) with `-Wl,-z,max-page-size=16384`; active workspaces unpack to `filesDir/workspaces/<uuid>/`, while import/export uses SAF. Keys live in DataStore + Tink + Android Keystore.

---

## 9. Rust Workspace Architecture
11 acyclic crates: `rge-format`, `rge-core`, `rge-renderer`, `rge-physics`, `rge-scripting`, `rge-audio`, `rge-animation`, `rge-input`, `rge-testkit`, `rge-android`, and `rge-cli`.

---

## 10. RGE File Specification (`.rge`)
ZIP container (`STORED` media, `DEFLATE` text) containing `manifest.json` (`RGE_ARCHIVE_V1`, `format_version: 1`, `sha256_entries`), `project.json` (resolution, `y_up_right_handed`, `pixels_per_meter: 64.0`, gravity, `fixed_timestep_hz: 60`, collision layers, input actions), `scenes/*.json` (camera, render layers, entities), `scripts/*.rhai`, `assets/{sprites,audio,fonts}/`, `tests/*.rgetest.json`, and `metadata/`.
See machine-validated Draft 2020-12 schemas in `schemas/*.schema.json`.
**Archive Security:** Max archive 100 MB, max uncompressed 250 MB, max ratio 100:1, max 2,000 entries, path traversal & duplicate entry rejection, `#[serde(deny_unknown_fields)]`, SHA-256 verification, sequential `ProjectMigrator` migrations, and atomic `.tmp -> fsync -> .bak -> rename` saves.

---

## 11. Rendering Architecture (`rge-renderer`)
`wgpu` Vulkan primary + automatic GLES3 fallback with driver blocklist; `(layer, z_index, texture_id)` instanced 2D sprite batching; async texture decode with 128 MB budget; orthographic camera with follow smoothing and screen-to-world picking; Edit Mode collider wireframes; offscreen PNG capture for `rge-testkit` and AI Studio.

---

## 12. Physics Architecture (`rge-physics`)
`rapier2d 0.36.1` (`enhanced-determinism`) with pixel-to-meter conversion, fixed 60 Hz timestep (max 4 substeps/frame), static/dynamic/kinematic bodies, box/circle/convex-polygon colliders, sensor triggers, 16-bit layer/mask `InteractionGroups`, and deterministic sorted contact/trigger events.

---

## 13. Rhai Scripting Architecture (`rge-scripting`)
Sandboxed `rhai 1.27.0` with zero FS/network/OS access. Hard limits: `max_operations` 25,000 (runtime) / 100,000 (tests), `max_call_levels` 32, `max_string_size` 64 KB, `max_array_size` 1,024, `max_map_size` 256, `max_modules` 0. Lifecycle hooks: `on_start`, `on_update`, `on_fixed_update`, `on_collision`, `on_trigger_enter`, `on_trigger_exit`, `on_destroy`. Versioned `ctx` API queues mutations via `ScriptCommandBuffer` with per-script error isolation and AST hot reload.

---

## 14. Visual Editor Architecture (Kotlin + Jetpack Compose)
- **Responsive Mobile-First Layout:** Portrait mode features a 48dp Top Action Bar (Undo/Redo, Save, Play/Stop, AI Studio), ~70% Rust viewport with floating left-edge gizmo pills (`Select`, `Move`, `Rotate`, `Scale`, `Collider`, `Snap Grid`), and a swipeable bottom sheet (`Hierarchy`, `Inspector`, `Assets`, `Console`). Landscape/tablet mode adds collapsible Left/Right rails with a toggleable Compact AI Studio side panel.
- **Capabilities:** Project Hub + SAF `.rge` import/export; scene hierarchy (create, delete, duplicate, rename, parent/group, multi-select, visibility); touch gestures (tap pick, gizmo drag with 8/16/32/64px grid snap, two-finger pan/pinch-zoom); schema-driven Inspector; Asset Library (PNG, WebP, OGG, WAV, TTF/OTF with thumbnails and missing-asset badges); 100-step Undo/Redo command stack; 30-second debounced autosave journal and crash recovery.
- **JNI Integration:** Batched JSON/CBOR commands via `nativeDispatchCommands`, snapshot-isolated Edit vs. Preview mode switching, and 100ms throttled state readback.

---

## 15. AI Provider Architecture
Provider-neutral Kotlin abstractions (`ProviderTrustClass`, `ModelPricing`, `ModelCapabilities`, `AiModelDescriptor`, `AiProviderAdapter`) decouple the agent from provider wire formats:
- **OpenRouter Adapter (v1 Cloud):** Discovers models via `GET /api/v1/models`, checks free daily quota via `GET /api/v1/key`, streams SSE via `/api/v1/chat/completions`.
- **Local Ollama Adapter (v1 Local):** Calls `/v1/models`, `/api/show`, and `/v1/chat/completions`, restricted strictly to loopback (`127.0.0.1`, `::1`) or RFC 1918 private LAN addresses.
- **Capability Gating:** Models without `supportsToolCalling` are allowed in Ask/Plan Mode and explicitly blocked in Build/Test Mode.

---

## 16. Strict Free-Only Model Policy
Every outbound AI call passes through a non-bypassable `FreeModelPolicy.assertAllowed()` gate. No paid model, paid fallback, credit purchase, or auto-upgrade path exists.
- **Fail-Closed Rule:** Cloud models are allowed ONLY when `prompt`, `completion`, `request`, `image`, and `reasoning` prices are verifiably `0`, `hasConditionalOverrides == false`, and metadata is within its 6-hour TTL. Missing, null, or ambiguous pricing is always blocked.
- **Failure Handling:** HTTP 429 respects short `Retry-After` (max 1 retry) or stops safely preserving staged changes; daily quota exhaustion and HTTP 402 halt cloud calls immediately and offer local Ollama; 5xx/network interruptions preserve drafts cleanly.
- **Credential Vault & BYOK Risks:** Keys are encrypted via Google Tink (`AndroidKeysetManager` + AES256-GCM) in Jetpack DataStore backed by Android Keystore, never exported in `.rge` or logged. RGE discloses inherent mobile BYOK limitations (rooted/instrumented memory risk), enforces TLS 1.2+, and advises setting a $0 spending cap on OpenRouter keys.

---

## 17. AI Studio Interface
Native Compose chat (full-screen portrait + 320dp landscape panel) with always-visible Mode badge (`Ask`, `Plan`, `Build`, `Test`), Verified-Free Model + remaining quota pill, Context Token Meter, streaming Markdown + Rhai/JSON syntax highlighting, expandable Tool Activity Cards, viewport screenshot attachments, inline unified Diff & Test Evidence Review Card (`Approve & Apply` / `Reject & Rollback`), mid-stream Cancel, Retry, and local Room conversation history.

---

## 18. AI Agent Architecture
- **Token-Budgeted Context Builder:** Always includes compact project/scene/selected-entity/error summary + Rhai API card (~800–1,500 tokens); fetches full scenes/scripts/logs on demand via tools; compacts rolling history beyond 60% context limit.
- **Four Modes:** `Ask Mode` (read-only), `Plan Mode` (read-only structured plan), `Build Mode` (read-only + staged writes + runtime/test tools with mandatory checkpoint & user approval), `Test Mode` (read-only + runtime/test tools).

---

## 19. AI Tool System Specifications (30 Versioned Tools)
All tools are statically registered, schema-validated, mode-gated, and restricted to the active project's staged workspace (no shell or arbitrary filesystem access):
- **Read-Only (`PERMISSION: READ`, 11 tools):** `inspect_project`, `list_scenes`, `inspect_scene`, `inspect_entity`, `list_assets`, `read_script`, `read_project_file`, `get_engine_api_docs`, `get_runtime_logs`, `get_test_results`, `capture_game_frame`.
- **Staged Modification (`PERMISSION: WRITE_STAGED`, Build Mode only, 8 tools):** `create_entity`, `update_entity`, `delete_entity` (explicit confirmation), `create_script`, `update_script`, `attach_script`, `add_asset_reference`, `update_scene_settings`.
- **Runtime & Testing (`PERMISSION: RUNTIME`, Build/Test Modes, 11 tools):** `validate_project`, `compile_scripts`, `start_preview`, `stop_preview`, `reset_scene`, `simulate_input`, `advance_simulation`, `assert_entity_state`, `assert_collision`, `capture_frame`, `collect_runtime_logs`.

---

## 20. Project Modification and Rollback Design
Before any staged write executes, `StagedChangeManager` creates an immutable checkpoint snapshot. AI edits write to a copy-on-write staging overlay, pass `rge-format::validate_project` and Rhai AST compilation, and present unified diffs + test evidence. Destructive actions require explicit confirmation. Approve commits atomically as one Editor Undo step; Reject discards the overlay cleanly.

---

## 21. Testing Architecture (`rge-testkit`)
Headless deterministic test runner sharing `rge-core`, `rapier2d` (`enhanced-determinism`), and `rge-scripting`, runnable identically in Android JNI and `rge-cli test` on CI. Supports `.rgetest.json` fixtures and perceptual visual assertions (`SSIM >= 0.97` or normalized `RMSE <= 2.0%`). Normal CI uses `MockWebServer` fixtures (zero free quota consumed); optional manual `workflow_dispatch` runs live provider smoke tests.

---

## 22. Automated Repair Architecture
```mermaid
flowchart TD
    S1["1. Receive User Request"] --> S2["2. Inspect Project & Build Context"]
    S2 --> S3["3. Plan Changes & Create Checkpoint"]
    S3 --> S4["4. Generate Code & Stage Edits"]
    S4 --> S5["5. Validate .rge Schema & Compile Rhai"]
    S5 -->|Validation Error| RCheck{"Repair Attempt < 3?"}
    S5 -->|Valid| S6["6. Run Deterministic Tests"]
    S6 --> S7["7. Collect Logs, Assertions & Frames"]
    S7 -->|All Passed| S8["8. Present Diff + Evidence for Approval"]
    S7 -->|Test Failed| RCheck
    RCheck -->|Yes| S9["9. Diagnose Failure & Generate Fix"]
    S9 --> S4
    RCheck -->|No / Quota Hit| S10["10. Stop Safely & Preserve Staged State"]
```
- **Bounded Limits:** Max **3 automatic repair attempts**, **20 total tool calls**, configurable token cap.
- **7-State Evidence Taxonomy:** `COMPILED_SUCCESSFULLY`, `VALIDATED_SUCCESSFULLY`, `RUNTIME_STARTED`, `TEST_PASSED`, `PARTIALLY_PASSED`, `FAILED`, `NOT_TESTED`.

---

## 23. Security Threat Model
All imported `.rge` archives, `.rhai` scripts, assets, and LLM outputs are untrusted. Defenses enforced in Rust/Kotlin code cover: ZIP slip canonicalization, 250 MB / 100:1 ZIP bomb caps, duplicate ZIP entry rejection, Rhai execution/memory limits, prompt-injection protection via mode gates & staged-only confirmation, image dimension validation (`<= 4096x4096`), fail-closed `FreeModelPolicy`, Tink+Keystore vault & log redaction, bounded repair loops, and closed static tool registries.

---

## 24. Privacy Design
100% offline-capable engine with zero telemetry; explicit provider privacy disclosure and consent before first cloud send; minimal scoped project context; local Room chat storage with one-tap deletion; API keys and chat logs strictly excluded from `.rge` exports.

---

## 25. Performance Targets & Measurement Strategy
Baseline device: mid-range ARM64 Android phone (6 GB RAM, Android 10+, verified on physical Android 15 / API 35).

| Metric | Target | Measurement |
| :--- | :--- | :--- |
| Frame Time (60 FPS Gameplay) | P95 <= 16.6 ms, P99 <= 20.0 ms (200 sprites, 100 physics bodies) | `FrameMetricsAggregator` + Rust stage timers |
| Render CPU Submission | <= 6.0 ms/frame | `rge-renderer` counters |
| Physics Fixed Step (60 Hz) | <= 3.0 ms/step | `rapier2d` benchmark |
| Rhai Script Execution | <= 2.5 ms/frame | `rge-scripting` per-tick timer |
| Project Load Time (10 MB `.rge`) | <= 500 ms | On-device load benchmark |
| Total App Memory (PSS) | <= 200 MB | `dumpsys meminfo` |
| Release APK Size (`arm64-v8a`) | <= 25 MB | CI release artifact check |
| Edit Mode Idle CPU/GPU | < 2% (dirty-flag on-demand redraw) | Perfetto trace |

---

## 26. Repository Organization
Monorepo (`kzen390-debug/rge`) separating root docs (`README.md`, `AGENTS.md`, `CHANGELOG.md`, `CONTRIBUTING.md`), `docs/` (10 specs + `adr/` + `handoffs/`), `schemas/` (4 JSON Schema Draft 2020-12 files), `fixtures/` (`valid/`, `invalid/`, `security/`), `rust/` (workspace root, `rust-toolchain.toml`, `.cargo/config.toml` with 16 KB alignment, 11 crates), `android/` (`app`, `core-bridge`, `feature-editor`, `feature-ai-studio`, `core-storage`), `samples/`, `scripts/`, and `.github/workflows/`.

---

## 27. Documentation Strategy & Development Continuity
All 13 required docs + 4 ADRs (`ADR-001`–`ADR-004`) exist before feature code begins. Every completed phase commits `docs/handoffs/phase_NN_handoff.md` with changed files, verified test outputs, known issues, ADRs, commit SHA, and next tasks. Future AI agents must read `AGENTS.md` and the latest handoff and verify claims directly against fresh test runs.

---

## 28. Detailed Phase-by-Phase Development Roadmap
- **Phase 0 (Complete):** Requirements, 13 docs, 4 ADRs, 4 JSON Schemas + 8 fixtures, Rust workspace (1.87.0, 16 KB alignment), GitHub Actions CI.
- **Phase 1:** `rge-format` Serde models, bounded ZIP I/O, security tests, referential validator, `ProjectMigrator`, `rge-cli`.
- **Phase 2:** Native Android rendering (`wgpu` Vulkan -> GLES3 fallback, Compose `SurfaceView`/JNI barrier, `cargo-ndk`, 16 KB alignment).
- **Phase 3:** Deterministic 2D physics (`rapier2d` `enhanced-determinism`, fixed 60 Hz timestep, layers/masks).
- **Phase 4:** Sandboxed Rhai scripting, `ctx` API v1, virtual touch input, AAudio + silent headless backend.
- **Phase 5:** Mobile-first Compose visual editor (SAF, hierarchy, gizmos, collider editor, inspector, assets, undo/redo, autosave).
- **Phase 6:** Deterministic headless `rge-testkit`, perceptual visual diff, `rge-cli test`, JNI bridge.
- **Phase 7:** Free-only AI infrastructure (`FreeModelPolicy`, OpenRouter + local Ollama adapters, Tink+Keystore vault).
- **Phase 8:** Conversational AI Studio UI, Room history, token-budgeted Context Builder, Ask/Plan/Build/Test modes.
- **Phase 9:** AI project agent, 19 read/write tools, automatic checkpoints, staging overlay, diff approval.
- **Phase 10:** Automated AI testing & bounded 3-attempt self-repair with 7-state evidence badges.
- **Phase 11:** Security hardening, full threat-model suite, offline & crash-recovery drills.
- **Phase 12:** Real-device profiling, starter `.rge` games, signed v1.0.0 APK/AAB release via CI.

---

## 29. Milestones
M1 Technical Prototype (Phase 1) -> M2 First Render on Android (Phase 2) -> M3 First Physics-Based Game (Phase 3) -> M4 First Editable Rhai Gameplay (Phase 4) -> M5 First Complete Visual Editor Workflow (Phase 5) -> M6 First Working AI Conversation (Phase 8) -> M7 First AI-Generated Game Feature (Phase 9) -> M8 First Successful AI Repair Cycle (Phase 10) -> M9 Internal Alpha (Phase 10) -> M10 Public Beta (Phase 11) -> M11 Version 1.0 Stable (Phase 12).

---

## 30. Release-Level Acceptance Criteria
1. 100% offline engine independence verified in airplane mode.
2. Zero-cost AI policy verified across non-zero, null, override, expired-TTL, and paid-fallback test cases.
3. Identical deterministic test pass on Linux CI and Android ARM64.
4. Reversible staged AI edits (byte-identical rollback on reject; single undo entry on approve).
5. Verified 16 KB ELF alignment and 20x rotation/background stability with zero crashes.

---

## 31. Risk Register & Critical Architecture Challenges

| Risk | Severity | Likelihood | Mitigation | Verification |
| :--- | :--- | :--- | :--- | :--- |
| Vulkan driver crash on midrange GPUs | High | Medium | Automatic `wgpu` GLES3 fallback + blocklist | Emulator + physical device matrix |
| OpenRouter 50 RPD free quota hit mid-task | Medium | High | `/api/v1/key` meter, 3-attempt cap, staged preservation, Ollama local option | Mocked 429 quota test |
| Provider changes free model to paid | Critical | Medium | 6-hour TTL + fail-closed `FreeModelPolicy` gate | `FreeModelPolicy` contract tests |
| `ANativeWindow` crash on rotate/background | High | Medium | Synchronous teardown barrier in `surfaceDestroyed` | 20x rotate/pause instrumentation test |
| Malicious `.rge` ZIP bomb / traversal | Critical | Low | Streaming limits + path canonicalization | Adversarial ZIP unit tests |
| Prompt injection attempting deletes | High | Medium | Mode gates + staged overlay + explicit delete confirmation | Agent security unit tests |

---

## 32. Dependency List
- **Rust:** `wgpu 31.0.1`, `rapier2d 0.36.1`, `rhai 1.27.0`, `zip 9.5.1` (`deflate` only), `jni 0.22.4`, `serde 1.0.x`, `serde_json 1.0.147`, `glam`, `image`, `ndk`, `sha2`, `thiserror`.
- **Android:** Kotlin, Jetpack Compose (Material 3), Lifecycle/ViewModel/Navigation, Jetpack DataStore + Google Tink (`tink-android`), Room, OkHttp + Kotlinx Serialization, `cargo-ndk`.

---

## 33. Technical Debt Prevention
Zero stubs/mocks in production paths; strict acyclic crate/module boundaries; CI gates on `fmt`, `clippy -D warnings`, `cargo test`, `ktlint`, and JSON schema checks; keep source files modular (~400–500 lines max).

---

## 34. Release Strategy
Single persistent release signing keystore in GitHub Actions Secrets; automated `android-release.yml` building `arm64-v8a` (and `x86_64`) via `cargo-ndk` with 16 KB ELF alignment, verifying `zipalign`, and publishing signed APK + AAB to GitHub Releases with direct APK download and release page links.

---

## 35. Definition of Done
Matches schema/API/security specs with zero stubs; fresh local/CI tests pass; wired into real UI and verified on physical Android device; `FreeModelPolicy` tests green; docs, ADRs, and phase handoff committed.

---

## 36. First Implementation Tasks (Phase 0 & Phase 1 Kickoff)

| Task ID | Description | Modules | Status / Dependencies | Acceptance Criteria |
| :--- | :--- | :--- | :--- | :--- |
| **RGE-001** | Initialize monorepo layout & root docs | Root, `docs/` | Complete (Phase 0) | All required root docs & directories exist. |
| **RGE-002** | Author 10 core architecture specs & ADR-001..004 | `docs/`, `docs/adr/` | Complete (Phase 0) | Complete internally consistent doc suite. |
| **RGE-003** | Author v1 JSON Schemas, 8 fixtures & validator | `schemas/`, `fixtures/`, `scripts/` | Complete (Phase 0) | 4 valid pass, 4 invalid rejected in CI. |
| **RGE-004** | Configure Rust workspace (1.87.0, 16 KB flag) & CI | `rust/`, `.github/workflows/ci.yml` | Complete (Phase 0) | CI green on schemas, fmt, clippy, test. |
| **RGE-005** | Implement `rge-format` Serde data models | `rust/crates/rge-format/src/model/` | Next (RGE-003, RGE-004) | Valid fixtures round-trip; invalid return `FormatError`. |
| **RGE-006** | Implement secure ZIP reader & atomic writer | `rust/crates/rge-format/src/archive.rs` | Depends on RGE-005 | ZIP slip, bomb, duplicate, hash-tamper tests rejected. |
| **RGE-007** | Implement referential validator & `ProjectMigrator` | `rust/crates/rge-format/src/validate.rs`, `migrate.rs` | Depends on RGE-005 | Duplicate IDs, cycles, NaNs, missing refs caught. |
| **RGE-008** | Implement `rge-cli` (`validate`, `inspect`) | `rust/crates/rge-cli/` | Depends on RGE-006, RGE-007 | CLI exits 0 on valid `.rge`, non-zero with diagnostics on invalid. |
| **RGE-009** | Write `phase_01_handoff.md` with verified CI logs | `docs/handoffs/` | Depends on RGE-008 | Phase 1 gate closed cleanly. |
