# RGE Testing & Verification Strategy

## Layers
1. **Schema & Format Tests:** JSON Schema validation (`scripts/validate_schemas.py`) + Rust `rge-format` round-trip and adversarial ZIP tests.
2. **Deterministic Gameplay Tests (`rge-testkit`):** Fixed-timestep Rapier2D (`enhanced-determinism`) + virtual input playback + entity/collision/trigger assertions + SSIM/RMSE perceptual visual checks. Runs identically via `rge-cli test` and Android JNI.
3. **AI Policy & Agent Contract Tests:** `FreeModelPolicy` fail-closed unit tests + `MockWebServer` OpenRouter/Ollama tests (consuming zero free quota in CI) + optional manual `workflow_dispatch` live smoke test.
4. **Bounded AI Repair Verification:** Max 3 automatic repair attempts, 20 tool calls/task, and 7-state evidence-backed status badges (`COMPILED_SUCCESSFULLY`, `VALIDATED_SUCCESSFULLY`, `RUNTIME_STARTED`, `TEST_PASSED`, `PARTIALLY_PASSED`, `FAILED`, `NOT_TESTED`).
5. **Android Lifecycle & Device Tests:** 20x rotation/background/resume cycles, SAF round-trip export, and on-device performance profiling.
