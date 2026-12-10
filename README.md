# RGE — Rust Game Engine & RGE AI Studio (`v1.0.0`)

A native Android 2D game-development environment built with a **Rust core runtime** (`wgpu`, `rapier2d`, `rhai`, AAudio) and a **mobile-first Kotlin + Jetpack Compose visual editor**, paired with **RGE AI Studio**—an embedded, strictly zero-cost conversational AI coding agent.

## Core Principles
1. **Offline-First Engine Independence:** Create, edit, playtest, and export portable `.rge` games completely offline with zero AI or network dependencies.
2. **Transparent `.rge` Project Format:** ZIP-based container with strict JSON schemas, SHA-256 entry digests, and sandboxed `.rhai` scripts readable by both humans and AI tools.
3. **Strict Free-Only AI Policy:** Paid models, paid fallbacks, credit purchases, and automatic billing are technically blocked by `FreeModelPolicy`.
4. **Deterministic Verification:** Built-in headless test runner (`rge-testkit`) validates gameplay, physics, collisions, and scripts with bounded 3-attempt AI self-repair.

## Bundled Starter Games
Switch between any bundled template directly from the editor's project menu (`fixtures/starters/`):
- **Skybound Runner** (`platformer_starter.rge`) — 2D side-scrolling platformer with jump physics, ledges, and collectible star coins.
- **Neon Arena** (`topdown_arena.rge`) — Zero-gravity 4-way top-down action arena with energy core pickups.
- **Stack & Smash** (`physics_sandbox.rge`) — `rapier2d` rigid-body physics tower and wrecking-ball launcher.

## CLI Quickstart (`rge-cli`)
```bash
# Validate a .rge archive
cargo run --manifest-path rust/Cargo.toml -p rge-cli -- validate fixtures/starters/platformer_starter.rge

# Run deterministic headless gameplay tests
cargo run --manifest-path rust/Cargo.toml -p rge-cli -- test fixtures/starters/platformer_starter.rge

# Run the 200-sprite / 100-body performance benchmark
cargo run --manifest-path rust/Cargo.toml -p rge-cli --release -- bench --sprites 200 --bodies 100 --ticks 300 --strict
```

## Signed Release Builds
Push a version tag (`v1.0.0`) or dispatch `.github/workflows/release.yml` with repository secrets `RGE_KEYSTORE_BASE64`, `RGE_KEYSTORE_PASSWORD`, `RGE_KEY_ALIAS`, and `RGE_KEY_PASSWORD` configured to produce a signed, R8-shrunk, 16 KB-aligned `arm64-v8a` release APK (`<= 25 MB`) with `SHA256SUMS.txt`.

## Repository Layout
- `docs/` — Architecture, schemas, API contracts, security model, performance validation, ADRs, and phase handoffs.
- `schemas/` — Machine-validated JSON Schema Draft 2020-12 definitions for `.rge` v1.
- `fixtures/` — Valid, invalid, adversarial security fixtures, and playable starter games (`fixtures/starters/`).
- `rust/` — Modular Rust workspace (`rge-format`, `rge-core`, `rge-renderer`, `rge-physics`, `rge-scripting`, `rge-audio`, `rge-animation`, `rge-testkit`, `rge-android`, `rge-cli`).
- `android/` — Kotlin + Jetpack Compose application modules (`app`, `core-bridge`, `core-ai`, `feature-ai-studio`).
- `scripts/` — CI validation and starter-game builder scripts.

## Release Status
- **v1.0.0 (Phases 0–12 Complete):** See `docs/ROADMAP.md`, `CHANGELOG.md`, and `docs/PERFORMANCE_VALIDATION.md`.
