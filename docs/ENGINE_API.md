# RGE Native Engine & JNI Bridge Contract

Kotlin communicates with Rust (`rge-android`) through a minimal, batched JNI surface to avoid per-frame JNI overhead:
- `nativeCreateEngine(workspacePath: String): Long`
- `nativeAttachSurface(handle: Long, surface: Surface)`
- `nativeResizeSurface(handle: Long, width: Int, height: Int)`
- `nativeDetachSurface(handle: Long)` — Synchronous teardown barrier releasing `ANativeWindow` before `surfaceDestroyed` returns.
- `nativeDispatchCommands(handle: Long, batchJson: ByteArray): ByteArray`
- `nativeRunTestFixture(handle: Long, fixtureJson: ByteArray): ByteArray`
- `nativeDestroyEngine(handle: Long)`

## Rendering & Physics Contract
- **Renderer:** `wgpu` (`31.0.1`) Vulkan primary with automatic OpenGL ES 3.0 fallback. On-demand redraw in Edit Mode; 60 FPS target in Play Mode.
- **Physics:** `rapier2d` (`0.36.1`) with `enhanced-determinism` and fixed timestep (`1 / fixed_timestep_hz`, max 4 substeps/frame).
