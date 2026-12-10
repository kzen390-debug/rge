# Contributing to RGE

## Quality Gates
All pull requests must pass:
- `python3 scripts/validate_schemas.py`
- `cargo fmt --manifest-path rust/Cargo.toml --all -- --check`
- `cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings`
- `cargo test --manifest-path rust/Cargo.toml --workspace`
- Android unit/lint checks (once `android/` modules are added in Phase 2+)

## Documentation Sync
- Schema changes require updating `schemas/*.schema.json`, `docs/SCHEMA.md`, and `fixtures/`.
- Rhai scripting API changes require updating `docs/SCRIPTING_API.md` and `get_engine_api_docs` in the same commit.
- Major architectural decisions require a new ADR in `docs/adr/`.
