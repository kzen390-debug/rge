# ADR-002: ZIP-Based `.rge` Container with JSON Scenes and Sandboxed Rhai Scripts

- **Status:** Accepted
- **Context:** Games must be single-file portable on Android, fast for Rust to parse, and inspectable/editable by AI agents without recompiling Android native libraries on-device.
- **Decision:** Package projects as `.rge` ZIP archives containing versioned JSON schemas (`manifest.json`, `project.json`, `scenes/*.json`), embedded `.rhai` scripts, and `STORED` media assets. Unpack internally during editing for fast atomic autosaves and repack on save/export.
- **Consequences:** Zero on-device Rust compilation needed for gameplay logic; requires strict ZIP bomb/traversal validation in `rge-format`.
