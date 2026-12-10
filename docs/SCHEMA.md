# RGE `.rge` File Specification (v1)

A `.rge` file is a portable ZIP container (`STORED` for PNG/WebP/OGG/WAV assets, `DEFLATE` for JSON/Rhai text) with canonical layout:
- `manifest.json` — Format magic (`RGE_ARCHIVE_V1`), `format_version`, `min_engine_version`, `project_id`, and `sha256_entries`.
- `project.json` — Game title, starting scene, orientation, virtual resolution, `y_up_right_handed` coordinates, `pixels_per_meter`, gravity, fixed timestep Hz, collision layers, and input actions.
- `scenes/*.json` — Camera, render layers, and entity list (transform, sprite/animation, Rapier2D physics/collider, audio sources, Rhai scripts).
- `scripts/*.rhai` — Sandboxed Rhai gameplay scripts.
- `assets/{sprites,audio,fonts}/` — Media files.
- `tests/*.rgetest.json` — Deterministic headless test fixtures.
- `metadata/` — Thumbnails and non-runtime editor settings.

## Archive Security Limits
- Max archive size: `100 MB`; max uncompressed bytes: `250 MB`; max compression ratio: `100:1`.
- Max entries: `2,000`; max single asset: `16 MB`; max single text file: `2 MB`.
- Path traversal (`..`, leading `/`, `\`, symlinks, null bytes) and duplicate entry paths are strictly rejected.
