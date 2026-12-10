# RGE — Rust Game Engine & RGE AI Studio

A native Android 2D game-development environment built with a **Rust core runtime** (`wgpu`, `rapier2d`, `rhai`, AAudio) and a **mobile-first Kotlin + Jetpack Compose visual editor**, paired with **RGE AI Studio**—an embedded, strictly zero-cost conversational AI coding agent.

## Core Principles
1. **Offline-First Engine Independence:** Create, edit, playtest, and export portable `.rge` games completely offline with zero AI or network dependencies.
2. **Transparent `.rge` Project Format:** ZIP-based container with strict JSON schemas and sandboxed `.rhai` scripts readable by both humans and AI tools.
3. **Strict Free-Only AI Policy:** Paid models, paid fallbacks, credit purchases, and automatic billing are technically blocked by `FreeModelPolicy`.
4. **Deterministic Verification:** Built-in headless test runner (`rge-testkit`) validates gameplay, physics, collisions, and scripts with bounded 3-attempt AI self-repair.

## Repository Layout
- `docs/` — Architecture, schemas, API contracts, security model, ADRs, and phase handoffs.
- `schemas/` — Machine-validated JSON Schema Draft 2020-12 definitions for `.rge` v1.
- `fixtures/` — Valid, invalid, and adversarial security test fixtures.
- `rust/` — Modular Rust workspace (`rge-format`, `rge-core`, `rge-renderer`, `rge-physics`, `rge-scripting`, `rge-audio`, `rge-animation`, `rge-input`, `rge-testkit`, `rge-android`, `rge-cli`).
- `android/` — Kotlin + Jetpack Compose application modules (`app`, `core-bridge`, `feature-editor`, `feature-ai-studio`, `core-storage`).
- `scripts/` — CI validation and repository tooling.

## Current Phase
- **Phase 0 (Requirements, Schemas & Workspace Skeleton):** Complete. See `docs/ROADMAP.md` and `docs/handoffs/phase_00_handoff.md`.
