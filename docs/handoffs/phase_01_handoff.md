# Phase 1 Handoff Checkpoint (`RGE-005` – `RGE-009`)

- **Date:** 2026-12-10
- **Status:** Complete (All local Rust `fmt`, `clippy`, `test`, CLI, and JSON Schema checks passing on `rustc 1.87.0`)
- **Unlocks:** Phase 2 (Native Android Rendering: `wgpu` Vulkan/GLES3, Compose `SurfaceView`/JNI, `cargo-ndk`, 16 KB alignment)

## Completed Tickets
- **RGE-005 (`rge-format` Serde Models):** Implemented `Manifest`, `ProjectConfig`, `Scene`, `Camera`, `Entity`, `Transform`, `Sprite`, `Physics`, `Collider`, `ColliderShape`, `AudioSource`, `ScriptAttachment`, and `RgeTest` in `rust/crates/rge-format/src/model/` with `#[serde(deny_unknown_fields)]` matching `schemas/*.v1.schema.json`.
- **RGE-006 (Secure `.rge` ZIP I/O & Atomic Save):** Implemented `ArchiveLimits`, `RgeArchive::open_and_validate`, `RgeArchive::read_and_validate`, and `RgeArchive::save_atomic` in `rust/crates/rge-format/src/archive.rs`. Enforces 100 MB archive cap, 250 MB streaming decompression cap, 100:1 compression ratio guard, 2,000 entry cap, 16 MB asset / 2 MB text cap, raw ZIP Central Directory duplicate-entry detection (`PK\x01\x02`), POSIX symlink rejection (`S_IFLNK`), ZIP slip path canonicalization, 1-to-1 SHA-256 verification, and sibling `.bak` preservation on atomic overwrite.
- **RGE-007 (Referential Validator & Migrations):** Implemented `validate_project` in `rust/crates/rge-format/src/validate.rs` (unique entity IDs, 3-color DFS parent-cycle detection, finite float invariants, render layer checks, camera follow checks, missing asset/script/scene detection) and `ProjectMigrator` / `MigrationRegistry` in `rust/crates/rge-format/src/migrate.rs`.
- **RGE-008 (`rge-cli` & Minimal Fixture):** Implemented `rge-cli validate [--json]` and `rge-cli inspect [--json]` in `rust/crates/rge-cli/src/main.rs` and generated `fixtures/valid/minimal.rge`.
- **RGE-009 (Handoff & Verification):** Recorded verified test and lint logs below.

## Verification Evidence (`rustc 1.87.0`)
- `cargo fmt --manifest-path rust/Cargo.toml --all -- --check` — **PASS**
- `cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings` — **PASS (0 warnings)**
- `cargo test --manifest-path rust/Cargo.toml --workspace` — **PASS (15/15 tests)**
  - `rge-format` unit tests (`migrate`): 3 passed
  - `rge-format` integration & adversarial security tests (`format_tests`): 9 passed (round-trip, atomic `.bak`, ZIP slip, symlink, deflate bomb, duplicate central-directory entry, tampered SHA-256, referential/cycle/NaN validator)
  - `rge-cli` integration tests (`cli_tests`): 3 passed (`validate` valid, `inspect --json`, `validate` invalid)
- `cargo run --manifest-path rust/Cargo.toml -p rge-cli -- validate fixtures/valid/minimal.rge` — **EXIT 0**
- `python3 scripts/validate_schemas.py` — **PASS (8/8 valid & invalid fixtures)**

## Key Engineering Notes
- **Pure-Rust Deflate on MSRV 1.87.0:** `zip 2.6.1` defaults `deflate` to pull `zopfli 0.8.4` (MSRV 1.88.0). Configured `zip` with `default-features = false, features = ["deflate-flate2", "flate2"]` alongside `flate2 = { version = "1.1", default-features = false, features = ["rust_backend"] }`, eliminating both the MSRV conflict and C/zlib cross-compilation dependencies for Android.
- **Raw Central Directory Duplicate Guard:** Because `zip::ZipArchive::new` silently deduplicates identical filenames in its internal map, `scan_central_directory_for_duplicates` inspects raw `PK\x01\x02` headers prior to opening so ZIP-shadowing attacks are deterministically rejected with `FormatError::DuplicateEntry`.
