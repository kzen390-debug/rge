# Phase 0 Handoff — Requirements, Schemas, Rust Workspace & CI

- **Phase Status:** Complete (RGE-001 through RGE-004)
- **Date:** 2026-12-10
- **Next Phase:** Phase 1 — `rge-format` & `rge-cli` (RGE-005 through RGE-008)

## Completed Deliverables
- **RGE-001:** Monorepo layout, `.gitignore`, `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, `CHANGELOG.md`, `docs/ROADMAP.md`.
- **RGE-002:** Core architecture docs (`ARCHITECTURE.md`, `SCHEMA.md`, `ENGINE_API.md`, `SCRIPTING_API.md`, `AI_PROVIDER_POLICY.md`, `AI_AGENT_TOOLS.md`, `SECURITY_MODEL.md`, `TEST_STRATEGY.md`, `PERFORMANCE_TARGETS.md`) and `ADR-001` through `ADR-004`.
- **RGE-003:** JSON Schema Draft 2020-12 definitions (`manifest`, `project`, `scene`, `rgetest`), 4 valid fixtures, 4 invalid fixtures, and `scripts/validate_schemas.py`.
- **RGE-004:** Rust workspace (`rust/Cargo.toml`, `rust-toolchain.toml` pinned to `1.87.0`, `rust/.cargo/config.toml` with 16 KB ELF alignment, minimal `rge-format` crate) and `.github/workflows/ci.yml`.

## Locked Phase 0 Defaults
- `minSdk = 26` (Android 8.0 Oreo), `targetSdk = 35` (Android 15), primary ABI `arm64-v8a` with 16 KB ELF page alignment.
- Native audio target: `ndk` AAudio (pure Rust) with `oboe` reserved as fallback if device issues arise in Phase 2/4.
- Compose surface host: `SurfaceView` / `AndroidExternalSurface` benchmarked on physical Android 15 in Phase 2.

## Next Tasks (Phase 1)
1. **RGE-005:** Implement full `rge-format` Serde data models matching `schemas/*.schema.json`.
2. **RGE-006:** Implement bounded ZIP reader & atomic writer with path-traversal/ZIP-bomb/duplicate-entry guards and SHA-256 verification.
3. **RGE-007:** Implement referential validator and `ProjectMigrator` trait.
4. **RGE-008:** Implement `rge-cli` (`validate` and `inspect`).
