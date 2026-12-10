# RGE AI Studio Tool Specifications (v1)

All AI tools are statically registered, JSON-validated, and mode-gated. Arbitrary shell execution and unrestricted filesystem access are strictly prohibited.

## Modes
- **Ask Mode / Plan Mode:** Read-only tools only (`PERMISSION: READ`).
- **Build Mode:** Read-only + Staged Modification + Runtime/Test tools (`PERMISSION: WRITE_STAGED | RUNTIME`). Requires automatic pre-change checkpoint and explicit user approval via diff preview.
- **Test Mode:** Read-only + Runtime/Test tools (`PERMISSION: RUNTIME`).

## Tool Groups
- **Read-Only (11):** `inspect_project`, `list_scenes`, `inspect_scene`, `inspect_entity`, `list_assets`, `read_script`, `read_project_file`, `get_engine_api_docs`, `get_runtime_logs`, `get_test_results`, `capture_game_frame`.
- **Staged Modification (8):** `create_entity`, `update_entity`, `delete_entity` (explicit confirmation), `create_script`, `update_script`, `attach_script`, `add_asset_reference`, `update_scene_settings`.
- **Runtime & Testing (11):** `validate_project`, `compile_scripts`, `start_preview`, `stop_preview`, `reset_scene`, `simulate_input`, `advance_simulation`, `assert_entity_state`, `assert_collision`, `capture_frame`, `collect_runtime_logs`.
