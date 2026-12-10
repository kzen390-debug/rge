# RGE System Architecture

RGE consists of two strictly decoupled subsystems:
1. **RGE Game Engine** — Offline-capable native Rust 2D runtime (`wgpu` + `rapier2d` + `rhai` + AAudio) hosted inside a Kotlin + Jetpack Compose mobile visual editor via a batched JNI command bridge.
2. **RGE AI Studio** — Provider-neutral conversational coding agent enforcing a strict zero-cost `FreeModelPolicy`, operating exclusively through staged project checkpoints, validated tools, and the headless `rge-testkit` runner.

## Subsystem Boundaries
- `rge-core` has zero dependency on Android JNI, Compose UI, or AI providers.
- `feature-editor` never imports `feature-ai-studio` internals.
- All project mutations—whether from touch gestures or AI tools—validate against `rge-format` and `schemas/*.schema.json`.
- Target Android baseline: `minSdk = 26` (Android 8.0 Oreo), `targetSdk = 35` (Android 15), `arm64-v8a` primary ABI with 16 KB ELF page alignment.
