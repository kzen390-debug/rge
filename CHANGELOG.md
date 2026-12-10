# Changelog

All notable changes to RGE are documented in this file.

## [Unreleased]
### Added
- Phase 0 repository skeleton, 13 core architecture documents, and 4 Architecture Decision Records (`ADR-001`–`ADR-004`).
- Machine-validated JSON Schemas (Draft 2020-12) for `.rge` v1 (`manifest`, `project`, `scene`, `rgetest`) with valid and invalid test fixtures.
- Rust workspace configuration (`rust/Cargo.toml`, `rust-toolchain.toml`, 16 KB ELF page-alignment `.cargo/config.toml`).
- GitHub Actions CI workflow (`.github/workflows/ci.yml`) validating JSON schemas, formatting, Clippy, and Rust tests.
