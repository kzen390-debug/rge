# ADR-001: Hybrid Kotlin/Jetpack Compose UI + Native Rust Core via Batched JNI

- **Status:** Accepted
- **Context:** RGE requires both a smooth 60 FPS 2D game runtime and a touch-friendly Android visual editor + AI chat interface.
- **Decision:** Build the UI, SAF file pickers, Room persistence, and AI provider networking in Kotlin + Jetpack Compose (`minSdk 26`, `targetSdk 35`), and build the 2D renderer, physics, scripting, `.rge` archive format, and test runner in Rust (`cdylib`) bridged via a minimal batched JNI command queue.
- **Consequences:** Native Android touch/IME ergonomics and clean separation of concerns; requires careful synchronous `ANativeWindow` lifecycle teardown in `surfaceDestroyed`.
