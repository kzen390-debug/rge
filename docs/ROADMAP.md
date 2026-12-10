# RGE Development Roadmap

- **Phase 0:** Requirements, JSON Schemas, ADRs, Rust Workspace & CI *(Complete)*
- **Phase 1:** `rge-format` Crate, Secure ZIP I/O, Validation, Migrations & `rge-cli`
- **Phase 2:** Native Android Rendering (`wgpu` Vulkan/GLES3, Compose `SurfaceView`/JNI, `cargo-ndk`, 16 KB alignment)
- **Phase 3:** Deterministic 2D Physics (`rapier2d` `enhanced-determinism`, fixed timestep, layers/masks)
- **Phase 4:** Sandboxed Rhai Scripting, Virtual Input & AAudio
- **Phase 5:** Mobile-First Visual Editor (Compose, Touch Gizmos, Inspector, Assets, Undo/Redo, Autosave)
- **Phase 6:** Deterministic Testing Infrastructure (`rge-testkit`, perceptual visual diff, `rge-cli test`)
- **Phase 7:** Free-Only AI Infrastructure (`FreeModelPolicy`, OpenRouter + Ollama adapters, Tink+Keystore)
- **Phase 8:** Conversational AI Studio UI, Room Persistence & Context Builder
- **Phase 9:** AI Project Agent, Staged Tools, Checkpoints & Diff Approval
- **Phase 10:** Automated AI Testing & Bounded 3-Attempt Self-Repair
- **Phase 11:** Security Hardening, Threat-Model Suite & Crash Recovery
- **Phase 12:** Real-Device Performance Validation, Starter Games & Signed v1.0.0 Release
