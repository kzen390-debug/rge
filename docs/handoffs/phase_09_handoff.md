# Phase 9 Handoff Checkpoint (AI Project Agent, Staged Tools, Checkpoints & Diff Approval)

- **Date:** 2026-12-10
- **Status:** Implemented (`android/feature-ai-studio/src/main/kotlin/com/rge/aistudio/agent/`, `AiStudioController`, `AiStudioSheet`, live `ProjectAgentGateway` in `MainActivity.kt`, and unit tests).
- **Unlocks:** Phase 10 (Automated AI Testing & Bounded 3-Attempt Self-Repair)

## Delivered Components
- **Static Mode-Gated Tool Registry (`agent/AiToolRegistry.kt`):**
  - Registers all 30 tools specified in `docs/AI_AGENT_TOOLS.md` (11 `READ`, 8 `WRITE_STAGED`, 11 `RUNTIME`) with JSON-Schema definitions.
  - Enforces mode permissions in compiled Kotlin (`Ask`/`Plan` = `READ` only; `Test` = `READ` + `RUNTIME`; `Build` = `READ` + `WRITE_STAGED` + `RUNTIME`).
  - Blocks unregistered tools (e.g., arbitrary shell/FS) and rejects path traversal (`..`, absolute paths, backslashes, non-sandbox prefixes).
- **Decoupled Engine Bridge & Checkpoints (`agent/ProjectAgentGateway.kt`, `agent/ProjectCheckpointManager.kt`):**
  - Keeps `:feature-ai-studio` decoupled from `:core-bridge` and `:app` editor internals.
  - Captures full `.rge` archive snapshots with SHA-256 fingerprints before applying any approved AI patch, supporting 1-tap rollback and automatic rollback on mid-batch failure.
- **Staged Diff Preview & Approval (`agent/StagedChangeSet.kt`, `agent/ProjectAgentExecutor.kt`):**
  - `WRITE_STAGED` tool calls never mutate the project directly; they produce a `StagedChangeSet` with compact unified diffs (`DiffPreviewBuilder`) awaiting explicit user approval.
  - Destructive operations (`delete_entity`) enforce a secondary confirmation gate (`RequiresDestructiveConfirmation`).
- **UI & Host App Integration (`AiStudioController.kt`, `AiStudioSheet.kt`, `MainActivity.kt`):**
  - Added bounded multi-turn read-only tool loop (max 3 rounds) and staged approval flow to `AiStudioController`.
  - Added `StagedDiffApprovalCard`, `DestructiveActionConfirmDialog`, and `CheckpointsRollbackDialog` (`Rollback (N)` button) to `AiStudioSheet`.
  - Wired live `ProjectAgentGateway` in `MainActivity.kt` backed by `RgeEngineController` + `EditorStateHolder` (and fixed Phase 8 `get*Json()` getter names).
- **Unit Tests:**
  - Added `AiToolRegistryTest.kt`, `ProjectAgentExecutorTest.kt`, and `AiStudioAgentFlowTest.kt`.
