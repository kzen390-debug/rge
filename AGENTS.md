# AGENTS.md — RGE Engineering & Continuity Rules

Every AI coding agent working on this repository MUST follow these rules before writing code:

1. **Read the Latest Handoff First:** Inspect `docs/handoffs/` and read the highest-numbered `phase_NN_handoff.md` before planning changes.
2. **Verify, Never Trust Claims:** Never assume a feature or test passes solely because a prior handoff says so. Run `cargo test`, `python3 scripts/validate_schemas.py`, and Gradle checks directly.
3. **Schema Is Source of Truth:** All `.rge` data structures in Rust (`rge-format`) and Kotlin MUST match `schemas/*.schema.json`. Update schemas and fixtures first.
4. **Strict Free-Only AI Mandate:** NEVER introduce paid models, paid fallback routing, credit purchase flows, or fail-open pricing logic. Missing or ambiguous pricing MUST be blocked.
5. **Zero Stubs or Mocks in Production Paths:** Every user-facing feature must be wired end-to-end and backed by real tests. Mocked HTTP responses are allowed ONLY in CI test suites.
6. **16 KB Page Alignment:** All Android Rust builds MUST retain `-C link-arg=-Wl,-z,max-page-size=16384` in `rust/.cargo/config.toml`.
7. **Phase Gate Discipline:** Do not begin tasks from Phase `N+1` until Phase `N`'s acceptance criteria pass and `docs/handoffs/phase_NN_handoff.md` is committed.
